package org.remotehub.android.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.DeadObjectException
import android.os.IBinder
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class ShizukuStatus {
    NOT_INSTALLED,
    NOT_RUNNING,
    PERMISSION_REQUIRED,
    CONNECTING,
    READY,
}

data class ShizukuState(
    val status: ShizukuStatus = ShizukuStatus.NOT_INSTALLED,
    val uid: Int = -1,
    val detail: String = "",
) {
    val isReady: Boolean get() = status == ShizukuStatus.READY
    val isRunning: Boolean
        get() = status == ShizukuStatus.PERMISSION_REQUIRED ||
            status == ShizukuStatus.CONNECTING ||
            status == ShizukuStatus.READY

    fun identityLabel(): String = when (uid) {
        0 -> "Root 模式"
        2000 -> "免 Root（ADB Shell）"
        else -> if (isReady) "已授权" else ""
    }
}

/**
 * App-process manager for Shizuku lifecycle, permission negotiation, UserService binding, and
 * non-Root system keyboard shortcut injection.
 */
object ShizukuInputBridge {
    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    const val REQUEST_CODE_PERMISSION = 10421
    private const val SERVICE_SUFFIX = "input_injector"

    private val initialized = AtomicBoolean(false)
    private val bindLock = Any()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var stateListener: ((ShizukuState) -> Unit)? = null

    @Volatile
    private var service: IShizukuInputService? = null

    @Volatile
    private var bindingInFlight: Boolean = false

    @Volatile
    private var connectLatch: CountDownLatch? = null

    @Volatile
    var currentState: ShizukuState = ShizukuState()
        private set

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshState(autoBindIfPermitted = true)
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        synchronized(bindLock) {
            service = null
            bindingInFlight = false
            connectLatch?.countDown()
            connectLatch = null
        }
        refreshState(autoBindIfPermitted = false)
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode != REQUEST_CODE_PERMISSION) return@OnRequestPermissionResultListener
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                publish(ShizukuState(ShizukuStatus.CONNECTING, detail = "已获得 Shizuku 授权，正在连接快捷键服务…"))
                bindServiceInternal()
            } else {
                publish(ShizukuState(ShizukuStatus.PERMISSION_REQUIRED, detail = "Shizuku 授权未通过，可再次点击授权。"))
            }
        }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val stub = runCatching {
                if (binder != null && binder.pingBinder()) {
                    IShizukuInputService.Stub.asInterface(binder)
                } else {
                    null
                }
            }.getOrNull()
            synchronized(bindLock) {
                bindingInFlight = false
                service = stub
                connectLatch?.countDown()
                connectLatch = null
            }
            if (stub != null) {
                val uid = runCatching { stub.uid }.getOrDefault(2000)
                publish(
                    ShizukuState(
                        status = ShizukuStatus.READY,
                        uid = uid,
                        detail = if (uid == 0) "已连接（Shizuku Root 模式）" else "已连接（免 Root 系统快捷键就绪）",
                    ),
                )
            } else {
                publish(
                    ShizukuState(
                        status = ShizukuStatus.PERMISSION_REQUIRED,
                        detail = "Shizuku 快捷键服务连接异常，请点此重连。",
                    ),
                )
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            synchronized(bindLock) {
                service = null
                bindingInFlight = false
                connectLatch?.countDown()
                connectLatch = null
            }
            refreshState(autoBindIfPermitted = false)
        }
    }

    fun init(context: Context, onStateChanged: (ShizukuState) -> Unit) {
        appContext = context.applicationContext
        stateListener = onStateChanged
        if (initialized.compareAndSet(false, true)) {
            runCatching { Shizuku.addBinderReceivedListenerSticky(binderReceivedListener) }
            runCatching { Shizuku.addBinderDeadListener(binderDeadListener) }
            runCatching { Shizuku.addRequestPermissionResultListener(permissionResultListener) }
        }
        refreshState(autoBindIfPermitted = true)
    }

    fun isShizukuInstalled(context: Context? = appContext): Boolean {
        val ctx = context ?: return false
        return runCatching {
            ctx.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
            true
        }.getOrDefault(false)
    }

    fun openShizukuApp(context: Context): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun refreshState(autoBindIfPermitted: Boolean = true): ShizukuState {
        val installed = isShizukuInstalled()
        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!binderAlive) {
            service = null
            bindingInFlight = false
            val st = if (installed) {
                ShizukuState(
                    status = ShizukuStatus.NOT_RUNNING,
                    detail = "已安装 Shizuku，但服务尚未启动（请在 Shizuku 内通过「无线调试」启动）",
                )
            } else {
                ShizukuState(
                    status = ShizukuStatus.NOT_INSTALLED,
                    detail = "未检测到 Shizuku（无需 Root，安装并启动 Shizuku 即可发系统级快捷键）",
                )
            }
            publish(st)
            return st
        }

        val versionOk = runCatching { !Shizuku.isPreV11() }.getOrDefault(false)
        if (!versionOk) {
            val st = ShizukuState(
                status = ShizukuStatus.NOT_RUNNING,
                detail = "当前 Shizuku 版本过旧，请升级至 Shizuku v11 以上版本。",
            )
            publish(st)
            return st
        }

        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

        if (!granted) {
            service = null
            val st = ShizukuState(
                status = ShizukuStatus.PERMISSION_REQUIRED,
                detail = "Shizuku 已运行，点一下即可完成免 Root 快捷键授权。",
            )
            publish(st)
            return st
        }

        val aliveSvc = service?.takeIf { runCatching { it.ping() }.getOrDefault(false) }
        if (aliveSvc != null) {
            val uid = runCatching { aliveSvc.uid }.getOrDefault(2000)
            val st = ShizukuState(
                status = ShizukuStatus.READY,
                uid = uid,
                detail = if (uid == 0) "已连接（Shizuku Root 模式）" else "已连接（免 Root 系统快捷键就绪）",
            )
            publish(st)
            return st
        }

        if (autoBindIfPermitted) {
            val st = ShizukuState(
                status = ShizukuStatus.CONNECTING,
                detail = "Shizuku 已授权，正在连接快捷键服务…",
            )
            publish(st)
            bindServiceInternal()
            return st
        }

        val st = ShizukuState(
            status = ShizukuStatus.CONNECTING,
            detail = "Shizuku 已授权，点此连接快捷键服务。",
        )
        publish(st)
        return st
    }

    /**
     * Triggers Shizuku permission prompt or binds the UserService if already granted.
     * Returns a user-facing status hint string.
     */
    fun requestPermissionOrConnect(): String {
        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!binderAlive) {
            refreshState(autoBindIfPermitted = false)
            return if (isShizukuInstalled()) {
                "请先在 Shizuku App 中启动服务（支持免电脑无线调试），再回来点击授权。"
            } else {
                "未检测到 Shizuku App，请先安装并启动 Shizuku。"
            }
        }
        val versionOk = runCatching { !Shizuku.isPreV11() }.getOrDefault(false)
        if (!versionOk) {
            return "当前 Shizuku 版本过旧，请升级至 Shizuku v11 以上版本。"
        }
        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (granted) {
            publish(ShizukuState(ShizukuStatus.CONNECTING, detail = "正在连接 Shizuku 快捷键服务…"))
            bindServiceInternal()
            return "Shizuku 已授权，正在连接快捷键服务…"
        }
        val refusedBefore = runCatching { Shizuku.shouldShowRequestPermissionRationale() }.getOrDefault(false)
        if (refusedBefore) {
            return "之前在 Shizuku 中选择了拒绝：请打开 Shizuku →「已授权应用」里开启 10RemoteHub。"
        }
        return runCatching {
            Shizuku.requestPermission(REQUEST_CODE_PERMISSION)
            "请在弹出的 Shizuku 窗口中点「始终允许」…"
        }.getOrElse { err ->
            "调起 Shizuku 授权失败：${err.message ?: err.javaClass.simpleName}"
        }
    }

    /**
     * Injects a keyboard shortcut through Shizuku. Must be called off the main thread.
     */
    fun tapKeys(tokens: List<String>): Result<Unit> {
        if (tokens.isEmpty()) return Result.failure(IllegalArgumentException("快捷键为空"))
        val svc = ensureServiceBlocking()
            ?: return Result.failure(IllegalStateException("Shizuku 快捷键服务未就绪"))
        return try {
            val err = svc.tapKeys(tokens.toTypedArray()).orEmpty()
            if (err.isEmpty()) Result.success(Unit)
            else Result.failure(IllegalStateException(err))
        } catch (_: DeadObjectException) {
            service = null
            val retried = ensureServiceBlocking()
                ?: return Result.failure(IllegalStateException("Shizuku 服务连接已断开，请重试或重新启动 Shizuku"))
            runCatching {
                val err = retried.tapKeys(tokens.toTypedArray()).orEmpty()
                if (err.isEmpty()) Unit else throw IllegalStateException(err)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun shutdown() {
        val ctx = appContext
        if (ctx != null) {
            runCatching {
                if (Shizuku.pingBinder()) {
                    Shizuku.unbindUserService(buildServiceArgs(ctx), serviceConnection, true)
                }
            }
        }
        service = null
        bindingInFlight = false
        connectLatch?.countDown()
        if (initialized.compareAndSet(true, false)) {
            runCatching { Shizuku.removeBinderReceivedListener(binderReceivedListener) }
            runCatching { Shizuku.removeBinderDeadListener(binderDeadListener) }
            runCatching { Shizuku.removeRequestPermissionResultListener(permissionResultListener) }
        }
    }

    private fun ensureServiceBlocking(): IShizukuInputService? {
        service?.takeIf { runCatching { it.ping() }.getOrDefault(false) }?.let { return it }
        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!binderAlive) return null
        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (!granted) return null

        val latch = synchronized(bindLock) {
            service?.takeIf { runCatching { it.ping() }.getOrDefault(false) }?.let { return it }
            val existing = connectLatch
            if (existing != null && bindingInFlight) {
                existing
            } else {
                CountDownLatch(1).also { connectLatch = it }
            }
        }
        bindServiceInternal()
        runCatching { latch.await(2_000L, TimeUnit.MILLISECONDS) }
        return service?.takeIf { runCatching { it.ping() }.getOrDefault(false) }
    }

    private fun bindServiceInternal() {
        val ctx = appContext ?: return
        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!binderAlive) return
        synchronized(bindLock) {
            if (bindingInFlight) return
            bindingInFlight = true
            if (connectLatch == null) {
                connectLatch = CountDownLatch(1)
            }
        }
        runCatching {
            Shizuku.bindUserService(buildServiceArgs(ctx), serviceConnection)
        }.onFailure { err ->
            synchronized(bindLock) {
                bindingInFlight = false
                connectLatch?.countDown()
                connectLatch = null
            }
            publish(
                ShizukuState(
                    status = ShizukuStatus.PERMISSION_REQUIRED,
                    detail = "连接 Shizuku 服务失败：${err.message ?: err.javaClass.simpleName}",
                ),
            )
        }
    }

    private fun buildServiceArgs(context: Context): Shizuku.UserServiceArgs {
        val versionCode = runCatching {
            val pi = context.packageManager.getPackageInfo(context.packageName, 0)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                pi.longVersionCode.toInt()
            } else {
                @Suppress("DEPRECATION")
                pi.versionCode
            }
        }.getOrDefault(1)
        return Shizuku.UserServiceArgs(
            ComponentName(context.packageName, ShizukuInputService::class.java.name),
        )
            .daemon(false)
            .processNameSuffix(SERVICE_SUFFIX)
            .debuggable(false)
            .version(versionCode)
    }

    private fun publish(next: ShizukuState) {
        currentState = next
        stateListener?.invoke(next)
    }
}
