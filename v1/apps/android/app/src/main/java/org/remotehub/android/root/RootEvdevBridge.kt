package org.remotehub.android.root

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.remotehub.android.core.AndroidRemoteProfile
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

data class RootInputDevice(
    val vendor: Int,
    val product: Int,
    val name: String,
    val transport: String,
    val connected: Boolean,
)

data class RootCheckResult(
    val available: Boolean,
    val suBinary: String? = null,
    val detail: String = "",
)

/**
 * Pure, testable matcher selecting which kernel input device `remotehub-rootd` should exclusively
 * grab for the active remote profile (never blindly grabbing `devices.first()` when multiple
 * keyboards/mice/remotes are attached).
 */
object RootDeviceMatcher {
    private val VID_PID_REGEX = Regex("""(?:^|:)([0-9a-fA-F]{4}):([0-9a-fA-F]{4})$""")

    fun parseVidPid(deviceAddress: String): Pair<Int, Int>? {
        val trimmed = deviceAddress.trim()
        if (trimmed.isEmpty()) return null
        val m = VID_PID_REGEX.find(trimmed) ?: return null
        val vid = m.groupValues[1].toIntOrNull(16) ?: return null
        val pid = m.groupValues[2].toIntOrNull(16) ?: return null
        if (vid == 0 && pid == 0) return null
        return vid to pid
    }

    fun selectTargetDevice(
        activeRemote: AndroidRemoteProfile?,
        devices: List<RootInputDevice>,
    ): RootInputDevice? {
        if (devices.isEmpty()) return null
        if (activeRemote != null) {
            parseVidPid(activeRemote.deviceAddress)?.let { (vid, pid) ->
                devices.firstOrNull { it.vendor == vid && it.product == pid }?.let { return it }
            }
            val wantName = activeRemote.deviceName.trim()
            if (wantName.isNotEmpty()) {
                devices.firstOrNull { it.name.trim().equals(wantName, ignoreCase = true) }
                    ?.let { return it }
                val subMatches = devices.filter {
                    val dn = it.name.trim()
                    dn.isNotEmpty() && (dn.contains(wantName, ignoreCase = true) || wantName.contains(dn, ignoreCase = true))
                }
                if (subMatches.size == 1) return subMatches[0]
            }
            // Active remote specifies an explicit device identity that isn't present in `devices`:
            // refuse to blindly grab an unrelated keyboard/mouse.
            if (wantName.isNotEmpty() || activeRemote.deviceAddress.isNotBlank()) {
                return null
            }
        }
        return if (devices.size == 1) devices[0] else null
    }
}

/**
 * Optional Root enhanced mode bridge.
 *
 * When explicitly enabled on rooted Android devices, spawns the Linux-shared Rust `evdev`
 * (`EVIOCGRAB`) + `uinput` daemon (`libremotehub_rootd.so`, built from
 * `v1/crates/hal-linux/src/bin/remotehub_rootd.rs`) for kernel-level hardware keyboard shortcut
 * injection (`tap_keys`) and optional exclusive capture of the active remote.
 */
object RootEvdevBridge {
    const val DAEMON_NAME = "libremotehub_rootd.so"

    internal val KNOWN_SU_PATHS: List<String> = listOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/su/bin/su",
        "/vendor/bin/su",
        "/data/adb/ksu/bin/su",
        "/data/adb/ap/bin/su",
        "/data/adb/magisk/su",
    )

    @Volatile
    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private val sessionSeq = AtomicLong(0L)

    @Volatile
    private var resolvedSuBinary: String? = null

    @Volatile
    var isRunning: Boolean = false
        private set

    @Volatile
    var uinputAvailable: Boolean = false
        private set

    @Volatile
    var lastDevices: List<RootInputDevice> = emptyList()
        private set

    /**
     * Pure candidate resolver (PATH `"su"` first, followed by existing absolute su paths) so
     * Magisk / KernelSU / APatch / custom ROM PATH differences are handled without blind hangs.
     */
    internal fun resolveSuCandidates(
        preferred: String? = null,
        existsCheck: (String) -> Boolean = { File(it).exists() },
    ): List<String> {
        val out = LinkedHashSet<String>()
        if (!preferred.isNullOrBlank()) {
            out.add(preferred)
        }
        out.add("su")
        for (path in KNOWN_SU_PATHS) {
            if (existsCheck(path)) {
                out.add(path)
            }
        }
        return out.toList()
    }

    internal fun shellQuoteSingle(raw: String): String =
        "'" + raw.replace("'", "'\"'\"'") + "'"

    /**
     * Probes Root availability with multi-path `su` lookup, timeout protection, and actionable
     * diagnostic feedback (never silently swallowing denied/timeout/KernelSU whitelist causes).
     */
    fun checkRoot(timeoutMs: Long = 4_000L): RootCheckResult {
        val candidates = resolveSuCandidates(preferred = resolvedSuBinary)
        var sawBinary = false
        var lastError = ""
        for (suBin in candidates) {
            val probe = runSingleSuIdCheck(suBin, timeoutMs)
            if (probe.available) {
                resolvedSuBinary = suBin
                return probe
            }
            if (probe.suBinary != null) {
                sawBinary = true
                lastError = probe.detail
                // If `su` was found and explicitly timed out or denied permission, stop trying other
                // aliases pointing to the same superuser manager so we don't pop multiple dialogs.
                if (probe.detail.contains("超时") || probe.detail.contains("拒绝") || probe.detail.contains("未通过")) {
                    return probe
                }
            } else if (lastError.isEmpty()) {
                lastError = probe.detail
            }
        }
        val finalDetail = if (sawBinary && lastError.isNotEmpty()) {
            lastError
        } else {
            "未检测到 Root 权限（su）。如未 Root，推荐直接使用上方「Shizuku 免 Root 授权」；如已用 KernelSU / APatch，请先在对应管理器中为 10RemoteHub 开启 Root 权限后再点重试。"
        }
        return RootCheckResult(available = false, suBinary = null, detail = finalDetail)
    }

    fun isRootAvailable(timeoutMs: Long = 4_000L): Boolean = checkRoot(timeoutMs).available

    private fun runSingleSuIdCheck(suBin: String, timeoutMs: Long): RootCheckResult {
        val proc = try {
            ProcessBuilder(suBin, "-c", "id")
                .redirectErrorStream(true)
                .start()
        } catch (e: IOException) {
            return RootCheckResult(available = false, suBinary = null, detail = e.message.orEmpty())
        } catch (e: Exception) {
            return RootCheckResult(available = false, suBinary = null, detail = e.message.orEmpty())
        }

        val outputRef = AtomicReference("")
        val readerThread = thread(isDaemon = true, name = "rh-su-probe") {
            val text = runCatching { proc.inputStream.bufferedReader(Charsets.UTF_8).readText() }.getOrDefault("")
            outputRef.set(text)
        }
        val finished = runCatching { proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!finished) {
            runCatching { proc.destroyForcibly() }
            return RootCheckResult(
                available = false,
                suBinary = suBin,
                detail = "等待 Root 授权弹窗超时，请重试并在 Magisk / KernelSU 弹窗中点击「允许」。",
            )
        }
        runCatching { readerThread.join(300L) }
        val exitCode = runCatching { proc.exitValue() }.getOrDefault(-1)
        val out = outputRef.get().trim()
        if (exitCode == 0 && out.contains("uid=0")) {
            return RootCheckResult(available = true, suBinary = suBin, detail = "已获取 Root 权限（$suBin）")
        }
        val reason = out.lines().firstOrNull { it.isNotBlank() }?.take(120).orEmpty()
        val detail = buildString {
            append("Root 授权未通过（退出码 $exitCode")
            if (reason.isNotEmpty()) append("：$reason")
            append("）。如使用 Magisk 请确认未在排除列表（DenyList）中；如使用 KernelSU / APatch 请先在管理器中允许本应用。")
        }
        return RootCheckResult(available = false, suBinary = suBin, detail = detail)
    }

    fun start(
        context: Context,
        suBinary: String? = resolvedSuBinary,
        onKey: (trigger: String, scanCode: Int, down: Boolean, vendor: Int, product: Int) -> Unit,
        onDevices: (List<RootInputDevice>) -> Unit = {},
        onReady: (uinputAvailable: Boolean) -> Unit = {},
        onError: (String) -> Unit = {},
        onExit: (exitCode: Int?) -> Unit = {},
    ): Boolean {
        stop()
        val bin = File(context.applicationInfo.nativeLibraryDir, DAEMON_NAME)
        if (!bin.exists()) {
            onError("未找到 Root 底层组件：${bin.absolutePath}")
            return false
        }
        val su = suBinary?.takeIf { it.isNotBlank() } ?: "su"
        val mySeq = sessionSeq.incrementAndGet()
        return runCatching {
            val proc = ProcessBuilder(su, "-c", shellQuoteSingle(bin.absolutePath))
                .redirectErrorStream(true)
                .start()
            process = proc
            writer = BufferedWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8))
            isRunning = true

            thread(isDaemon = true, name = "rh-rootd-reader-$mySeq") {
                val reader = BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8))
                val nonJsonLines = ArrayDeque<String>(6)
                var sawReady = false
                while (sessionSeq.get() == mySeq) {
                    val line = runCatching { reader.readLine() }.getOrNull()?.trim() ?: break
                    if (line.isEmpty()) continue
                    if (!line.startsWith("{")) {
                        if (nonJsonLines.size >= 4) nonJsonLines.removeFirst()
                        nonJsonLines.addLast(line.take(160))
                        continue
                    }
                    runCatching {
                        val obj = JSONObject(line)
                        when (obj.optString("event")) {
                            "ready" -> {
                                sawReady = true
                                val avail = obj.optBoolean("uinput_available")
                                uinputAvailable = avail
                                onReady(avail)
                            }
                            "key" -> onKey(
                                obj.optString("trigger"),
                                obj.optInt("code", 0),
                                obj.optBoolean("down"),
                                obj.optInt("vendor"),
                                obj.optInt("product"),
                            )
                            "devices" -> {
                                val arr = obj.optJSONArray("items") ?: JSONArray()
                                val list = List(arr.length()) { i ->
                                    val d = arr.getJSONObject(i)
                                    RootInputDevice(
                                        vendor = d.optInt("vendor"),
                                        product = d.optInt("product"),
                                        name = d.optString("name"),
                                        transport = d.optString("transport"),
                                        connected = d.optBoolean("connected"),
                                    )
                                }
                                lastDevices = list
                                onDevices(list)
                            }
                            "error" -> onError(obj.optString("message"))
                        }
                    }
                }
                val code = runCatching { proc.waitFor() }.getOrNull()
                if (sessionSeq.get() == mySeq) {
                    isRunning = false
                    uinputAvailable = false
                    lastDevices = emptyList()
                    if (!sawReady && nonJsonLines.isNotEmpty()) {
                        onError("Root 组件启动失败：${nonJsonLines.joinToString(" | ")}")
                    }
                    onExit(code)
                }
            }
            requestDeviceList()
            true
        }.getOrElse { err ->
            if (sessionSeq.get() == mySeq) {
                isRunning = false
                uinputAvailable = false
            }
            onError(err.message ?: "启动 Root 底层组件失败")
            false
        }
    }

    fun requestDeviceList(): Boolean = send(JSONObject().put("cmd", "list_devices"))

    fun watch(vendor: Int, product: Int, grab: Boolean = true): Boolean = send(
        JSONObject()
            .put("cmd", "watch")
            .put("vendor", vendor)
            .put("product", product)
            .put("grab", grab),
    )

    fun stopWatch(): Boolean = send(JSONObject().put("cmd", "stop_watch"))

    fun tapKeys(keys: List<String>): Boolean = send(
        JSONObject().put("cmd", "tap_keys").put("keys", JSONArray(keys)),
    )

    fun stop() {
        sessionSeq.incrementAndGet()
        isRunning = false
        uinputAvailable = false
        lastDevices = emptyList()
        runCatching { send(JSONObject().put("cmd", "quit")) }
        runCatching { writer?.close() }
        runCatching { process?.destroy() }
        writer = null
        process = null
    }

    @Synchronized
    private fun send(obj: JSONObject): Boolean {
        val w = writer ?: return false
        return runCatching {
            w.write(obj.toString())
            w.newLine()
            w.flush()
            true
        }.getOrDefault(false)
    }
}
