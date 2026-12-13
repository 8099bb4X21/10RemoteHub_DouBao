package org.remotehub.android.root

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.remotehub.android.core.AndroidRemoteProfile
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

data class RootInputDevice(
    val vendor: Int,
    val product: Int,
    val name: String,
    val transport: String,
    val connected: Boolean,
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

    @Volatile
    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private val sessionSeq = AtomicLong(0L)

    @Volatile
    var isRunning: Boolean = false
        private set

    @Volatile
    var uinputAvailable: Boolean = false
        private set

    @Volatile
    var lastDevices: List<RootInputDevice> = emptyList()
        private set

    fun isRootAvailable(): Boolean =
        runCatching {
            val proc = ProcessBuilder("su", "-c", "id").start()
            val out = proc.inputStream.bufferedReader().readText()
            proc.waitFor() == 0 && out.contains("uid=0")
        }.getOrDefault(false)

    fun start(
        context: Context,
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
        val mySeq = sessionSeq.incrementAndGet()
        return runCatching {
            val proc = ProcessBuilder("su", "-c", bin.absolutePath)
                .redirectErrorStream(true)
                .start()
            process = proc
            writer = BufferedWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8))
            isRunning = true

            thread(isDaemon = true, name = "rh-rootd-reader-$mySeq") {
                val reader = BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8))
                while (sessionSeq.get() == mySeq) {
                    val line = runCatching { reader.readLine() }.getOrNull()?.trim() ?: break
                    if (!line.startsWith("{")) continue
                    runCatching {
                        val obj = JSONObject(line)
                        when (obj.optString("event")) {
                            "ready" -> {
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
