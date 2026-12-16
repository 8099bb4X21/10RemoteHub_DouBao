package org.remotehub.android.shizuku

import android.content.Context
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.annotation.Keep
import java.lang.reflect.Method
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Shizuku UserService running inside Shizuku's privileged `shell` (UID 2000) or `root` (UID 0)
 * process so non-Root devices (including Samsung DeX) can inject system-level hardware keyboard
 * shortcuts (`Ctrl+W`, `Alt+Tab`, `Win+D`, all 104 keys) without unlocking bootloader or rooting.
 *
 * Primary path injects [KeyEvent] directly via `InputManagerGlobal` (Android 14+) /
 * `InputManager` (Android 7–13) / `IInputManager` Binder (~25ms total latency, full scanCode +
 * metaState fidelity). Automatic fallback runs `input keycombination` / `input keyevent` inside
 * this same privileged shell process on heavily customized ROMs.
 */
@Keep
class ShizukuInputService : IShizukuInputService.Stub {

    @Keep
    constructor() : super()

    @Keep
    constructor(@Suppress("UNUSED_PARAMETER") context: Context) : super()

    private class InjectorHandle(
        val target: Any,
        val method: Method,
        val argCount: Int,
    ) {
        fun inject(event: KeyEvent, mode: Int): Boolean {
            val res = when (argCount) {
                2 -> method.invoke(target, event, mode)
                3 -> method.invoke(target, event, mode, -1 /* INVALID_UID */)
                else -> return false
            }
            return (res as? Boolean) ?: true
        }
    }

    @Volatile
    private var cachedInjector: InjectorHandle? = null

    @Volatile
    private var injectorProbed: Boolean = false

    override fun destroy() {
        exitProcess(0)
    }

    override fun ping(): Boolean = true

    override fun getUid(): Int = Process.myUid()

    override fun tapKeys(tokens: Array<String>?): String {
        val list = tokens?.toList().orEmpty()
        if (list.isEmpty()) return "组合键为空"
        val plan = ShizukuKeyMapper.buildKeyEventPlan(list)
        if (plan.isEmpty()) return "包含无法识别的按键：${list.joinToString("+")}"

        // Primary path: direct InputManager / IInputManager injection (<30ms, Android 7–16)
        val directErr = tryDirectInject(plan)
        if (directErr == null) return ""

        // Fallback path: `input keycombination` / `input keyevent` in this privileged shell process
        val fallbackErr = tryShellInject(list)
        if (fallbackErr == null) return ""

        return "Shizuku 注入快捷键失败（$directErr；备用通道：$fallbackErr）"
    }

    private fun tryDirectInject(plan: List<KeyEventStep>): String? {
        val injector = resolveInjector() ?: return "未找到系统 InputManager 注入接口"
        val downTimes = HashMap<Int, Long>(plan.size)
        return runCatching {
            for (step in plan) {
                val now = SystemClock.uptimeMillis()
                val downTime = if (step.isDown) {
                    downTimes[step.keyCode] = now
                    now
                } else {
                    downTimes[step.keyCode] ?: now
                }
                val event = KeyEvent(
                    downTime,
                    now,
                    if (step.isDown) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP,
                    step.keyCode,
                    0,
                    step.metaState,
                    KeyCharacterMap.VIRTUAL_KEYBOARD,
                    step.scanCode,
                    0,
                    InputDevice.SOURCE_KEYBOARD,
                )
                val accepted = injector.inject(event, INJECT_INPUT_EVENT_MODE_WAIT_FOR_FINISH)
                if (!accepted) {
                    return "系统拒绝注入按键 ${step.token}（code=${step.keyCode}）"
                }
                if (step.holdAfterMs > 0L) {
                    SystemClock.sleep(step.holdAfterMs)
                }
            }
            null
        }.getOrElse { err ->
            cachedInjector = null
            injectorProbed = false
            val cause = err.cause ?: err
            cause.message ?: cause.javaClass.simpleName
        }
    }

    private fun tryShellInject(tokens: List<String>): String? {
        val argv = ShizukuKeyMapper.buildShellInputArgs(tokens, Build.VERSION.SDK_INT)
            ?: return "当前系统版本不支持 shell 组合键兜底"
        return runCatching {
            val proc = ProcessBuilder(argv)
                .redirectErrorStream(true)
                .start()
            val finished = proc.waitFor(3, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return "shell 命令执行超时"
            }
            val code = proc.exitValue()
            if (code == 0) {
                null
            } else {
                val out = runCatching { proc.inputStream.bufferedReader().readText().trim() }.getOrDefault("")
                "退出码 $code${if (out.isNotEmpty()) " ($out)" else ""}"
            }
        }.getOrElse { err ->
            err.message ?: err.javaClass.simpleName
        }
    }

    private fun resolveInjector(): InjectorHandle? {
        cachedInjector?.let { return it }
        if (injectorProbed) return null
        synchronized(this) {
            cachedInjector?.let { return it }
            injectorProbed = true
            val handle = probeInputManagerGlobal()
                ?: probeInputManagerLegacy()
                ?: probeIInputManagerBinder()
            cachedInjector = handle
            return handle
        }
    }

    private fun probeInputManagerGlobal(): InjectorHandle? = runCatching {
        val cls = Class.forName("android.hardware.input.InputManagerGlobal")
        val instance = cls.getMethod("getInstance").invoke(null) ?: return null
        findInjectMethod(instance, cls)
    }.getOrNull()

    private fun probeInputManagerLegacy(): InjectorHandle? = runCatching {
        val cls = Class.forName("android.hardware.input.InputManager")
        val instance = cls.getMethod("getInstance").invoke(null) ?: return null
        findInjectMethod(instance, cls)
    }.getOrNull()

    private fun probeIInputManagerBinder(): InjectorHandle? = runCatching {
        val smCls = Class.forName("android.os.ServiceManager")
        val binder = smCls.getMethod("getService", String::class.java).invoke(null, "input") as? IBinder
            ?: return null
        val stubCls = Class.forName("android.hardware.input.IInputManager\$Stub")
        val iface = stubCls.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            ?: return null
        findInjectMethod(iface, iface.javaClass)
    }.getOrNull()

    private fun findInjectMethod(target: Any, cls: Class<*>): InjectorHandle? {
        val m2 = runCatching {
            cls.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        }.getOrNull()
        if (m2 != null) {
            m2.isAccessible = true
            return InjectorHandle(target, m2, 2)
        }
        val m3 = runCatching {
            cls.getMethod(
                "injectInputEventToTarget",
                InputEvent::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )
        }.getOrNull()
        if (m3 != null) {
            m3.isAccessible = true
            return InjectorHandle(target, m3, 3)
        }
        return null
    }

    companion object {
        private const val INJECT_INPUT_EVENT_MODE_WAIT_FOR_FINISH = 2
    }
}
