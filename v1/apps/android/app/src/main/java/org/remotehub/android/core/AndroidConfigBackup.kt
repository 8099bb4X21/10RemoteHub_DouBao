package org.remotehub.android.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.remotehub.android.phoneremote.MiniJson
import org.remotehub.android.phoneremote.PhoneRemoteServer
import org.remotehub.android.phoneremote.PhoneRemoteWs
import org.remotehub.android.phoneremote.boolVal
import org.remotehub.android.phoneremote.intVal
import org.remotehub.android.phoneremote.objVal
import org.remotehub.android.phoneremote.str
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

enum class BackupImportMode(val wireValue: String, val label: String) {
    MERGE("merge", "合并导入（保留本机已有遥控器）"),
    REPLACE("replace", "完全覆盖（替换为导入配置）");

    companion object {
        fun fromWire(raw: String?): BackupImportMode =
            if (raw?.trim().equals("replace", ignoreCase = true)) REPLACE else MERGE
    }
}

data class BackupPhotoPayload(
    val bytes: ByteArray,
    val mime: String = "image/jpeg",
)

data class AndroidBackupSnapshot(
    val remotes: List<AndroidRemoteProfile>,
    val activeRemoteId: String?,
    val remappingEnabled: Boolean,
    val cursorSpeedLevel: Int,
    val appVersion: String = "1.0.0",
    val sourceDevice: String = "",
    val exportedAtMs: Long = System.currentTimeMillis(),
)

data class ParsedBackupRemote(
    val profile: AndroidRemoteProfile,
    val photoBytes: ByteArray? = null,
    val photoMime: String = "image/jpeg",
)

data class ParsedAndroidBackup(
    val format: String,
    val appVersion: String,
    val sourceDevice: String,
    val exportedAtMs: Long,
    val activeRemoteId: String?,
    val remappingEnabled: Boolean?,
    val cursorSpeedLevel: Int?,
    val remotes: List<ParsedBackupRemote>,
)

data class AppliedBackupResult(
    val remotes: List<AndroidRemoteProfile>,
    val activeRemoteId: String?,
    val remappingEnabled: Boolean,
    val cursorSpeedLevel: Int,
    val addedCount: Int,
    val updatedCount: Int,
    val totalImported: Int,
    val photosRestored: Int,
) {
    fun summaryMessage(mode: BackupImportMode, sourceDevice: String = ""): String {
        val from = sourceDevice.trim().takeIf { it.isNotEmpty() }?.let { "（来自 $it）" }.orEmpty()
        val photoPart = if (photosRestored > 0) "，含 $photosRestored 张遥控器照片" else ""
        return if (mode == BackupImportMode.REPLACE) {
            "已覆盖导入 $totalImported 只遥控器配置$photoPart$from"
        } else {
            val detail = buildList {
                if (addedCount > 0) add("新增 $addedCount 只")
                if (updatedCount > 0) add("更新 $updatedCount 只")
            }.joinToString("，")
            val suffix = if (detail.isNotEmpty()) "（$detail）" else ""
            "已合并导入 $totalImported 只遥控器配置$suffix$photoPart$from"
        }
    }
}

data class LanPushTarget(
    val host: String,
    val port: Int,
    val token: String,
) {
    val displayAddress: String get() = "$host:$port"
}

/**
 * Self-contained Android configuration backup, migration, and LAN push codec.
 *
 * - Uses pure Kotlin [MiniJson] + [PhoneRemoteWs] Base64 so both Android 7.0+ and JVM unit tests
 *   work identically without `org.json` stub issues.
 * - Embeds compressed remote photos as Base64 so phone-to-TV migration restores button hotspots
 *   and key cheat-sheet HUD photos with zero manual copying.
 * - Strictly excludes ASR API keys, pairing tokens, and other local secrets.
 */
object AndroidConfigBackup {
    const val FORMAT_V1 = "10remotehub.android.backup.v1"
    const val MAX_BACKUP_BYTES = 12 * 1024 * 1024
    private const val MAX_PHOTO_RAW_BYTES = 4 * 1024 * 1024
    private const val MAX_EXPORT_PHOTO_DIM = 1080

    fun suggestedFileName(nowMs: Long = System.currentTimeMillis()): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(Date(nowMs))
        return "10remotehub-android-backup-$stamp.json"
    }

    fun encodeBackupJson(
        snapshot: AndroidBackupSnapshot,
        photoReader: (String?) -> BackupPhotoPayload? = { null },
    ): String {
        val remoteList = snapshot.remotes.map { remote ->
            val payload = photoReader(remote.photoPath)?.takeIf {
                it.bytes.isNotEmpty() && it.bytes.size <= MAX_PHOTO_RAW_BYTES
            }
            val map = LinkedHashMap<String, Any?>()
            map["id"] = remote.id
            map["name"] = remote.name
            map["transport"] = remote.transport
            map["deviceName"] = remote.deviceName
            map["deviceAddress"] = remote.deviceAddress
            map["appLayersEnabled"] = remote.appLayersEnabled
            if (payload != null) {
                map["photoBase64"] = PhoneRemoteWs.base64Encode(payload.bytes)
                map["photoMime"] = payload.mime
            }
            map["bindings"] = remote.bindings.map { bindingToMap(it) }
            map["appLayers"] = remote.appLayers.map { layerToMap(it) }
            map
        }
        val root = LinkedHashMap<String, Any?>()
        root["format"] = FORMAT_V1
        root["appVersion"] = snapshot.appVersion
        root["sourceDevice"] = snapshot.sourceDevice
        root["exportedAtMs"] = snapshot.exportedAtMs
        root["activeRemoteId"] = snapshot.activeRemoteId
        root["remappingEnabled"] = snapshot.remappingEnabled
        root["cursorSpeedLevel"] = snapshot.cursorSpeedLevel.coerceIn(0, 2)
        root["remotes"] = remoteList
        return MiniJson.stringify(root)
    }

    fun parseBackupJson(rawJson: String): Result<ParsedAndroidBackup> {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("备份文件内容为空"))
        }
        if (trimmed.toByteArray(StandardCharsets.UTF_8).size > MAX_BACKUP_BYTES) {
            return Result.failure(IllegalArgumentException("备份文件过大（超过 12 MB 上限）"))
        }
        val root = MiniJson.parseObject(trimmed)
            ?: return Result.failure(IllegalArgumentException("配置文件不是有效的 JSON 格式"))
        val format = root.str("format")
        if (format != FORMAT_V1) {
            return Result.failure(
                IllegalArgumentException(
                    if (format.isBlank()) "不是 10RemoteHub 安卓配置备份文件"
                    else "不支持的备份版本：$format",
                ),
            )
        }
        val rawRemotes = (root["remotes"] as? List<*>)
            ?: return Result.failure(IllegalArgumentException("备份文件缺少遥控器列表"))

        val parsedRemotes = ArrayList<ParsedBackupRemote>(rawRemotes.size)
        for (item in rawRemotes) {
            @Suppress("UNCHECKED_CAST")
            val ro = item as? Map<String, Any?> ?: continue
            val bindings = parseBindings(ro["bindings"] as? List<*>)
            val layers = parseLayers(ro["appLayers"] as? List<*>)
            val id = ro.str("id").trim().ifEmpty { UUID.randomUUID().toString() }
            val name = ro.str("name").trim().ifEmpty { "导入的遥控器" }
            val transport = ro.str("transport").trim().lowercase(Locale.ROOT).let {
                if (it == "usb") "usb" else "bluetooth"
            }
            val photoB64 = ro.str("photoBase64").trim()
            val photoMime = ro.str("photoMime", "image/jpeg").trim().ifEmpty { "image/jpeg" }
            val photoBytes = if (photoB64.isNotEmpty()) {
                runCatching { PhoneRemoteWs.base64Decode(photoB64) }
                    .getOrNull()
                    ?.takeIf { it.isNotEmpty() && it.size <= MAX_PHOTO_RAW_BYTES }
            } else {
                null
            }
            parsedRemotes.add(
                ParsedBackupRemote(
                    profile = AndroidRemoteProfile(
                        id = id,
                        name = name,
                        transport = transport,
                        deviceName = ro.str("deviceName").trim(),
                        deviceAddress = ro.str("deviceAddress").trim(),
                        photoPath = null,
                        bindings = bindings,
                        appLayers = layers,
                        appLayersEnabled = ro.boolVal("appLayersEnabled", true),
                    ),
                    photoBytes = photoBytes,
                    photoMime = photoMime,
                ),
            )
        }
        if (parsedRemotes.isEmpty()) {
            return Result.failure(IllegalArgumentException("备份文件中没有可导入的遥控器配置"))
        }
        val activeId = (root["activeRemoteId"] as? String)?.trim()?.ifEmpty { null }
        val remapping = root["remappingEnabled"] as? Boolean
        val speed = if (root.containsKey("cursorSpeedLevel") && root["cursorSpeedLevel"] is Number) {
            root.intVal("cursorSpeedLevel", 1).coerceIn(0, 2)
        } else {
            null
        }
        return Result.success(
            ParsedAndroidBackup(
                format = format,
                appVersion = root.str("appVersion"),
                sourceDevice = root.str("sourceDevice"),
                exportedAtMs = (root["exportedAtMs"] as? Number)?.toLong() ?: 0L,
                activeRemoteId = activeId,
                remappingEnabled = remapping,
                cursorSpeedLevel = speed,
                remotes = parsedRemotes,
            ),
        )
    }

    fun applyBackup(
        existingRemotes: List<AndroidRemoteProfile>,
        existingActiveId: String?,
        existingRemappingEnabled: Boolean,
        existingCursorSpeedLevel: Int,
        parsed: ParsedAndroidBackup,
        mode: BackupImportMode,
        photoWriter: (remoteId: String, bytes: ByteArray, mime: String) -> String? = { _, _, _ -> null },
    ): AppliedBackupResult {
        var addedCount = 0
        var updatedCount = 0
        var photosRestored = 0

        if (mode == BackupImportMode.REPLACE) {
            val nextRemotes = parsed.remotes.map { item ->
                val restoredPath = item.photoBytes?.let { bytes ->
                    photoWriter(item.profile.id, bytes, item.photoMime)?.also { photosRestored++ }
                }
                item.profile.copy(photoPath = restoredPath)
            }
            val resolvedActive = nextRemotes.firstOrNull { it.id == parsed.activeRemoteId }?.id
                ?: nextRemotes.firstOrNull()?.id
            return AppliedBackupResult(
                remotes = nextRemotes,
                activeRemoteId = resolvedActive,
                remappingEnabled = parsed.remappingEnabled ?: existingRemappingEnabled,
                cursorSpeedLevel = parsed.cursorSpeedLevel ?: existingCursorSpeedLevel,
                addedCount = nextRemotes.size,
                updatedCount = 0,
                totalImported = nextRemotes.size,
                photosRestored = photosRestored,
            )
        }

        val merged = existingRemotes.toMutableList()
        var preferredImportedActiveId: String? = null
        for (item in parsed.remotes) {
            val matchIndex = merged.indexOfFirst { it.id == item.profile.id }.let { idx ->
                if (idx >= 0) idx else merged.indexOfFirst {
                    it.name.trim().equals(item.profile.name.trim(), ignoreCase = true)
                }
            }
            val targetId = if (matchIndex >= 0) merged[matchIndex].id else item.profile.id
            val restoredPath = item.photoBytes?.let { bytes ->
                photoWriter(targetId, bytes, item.photoMime)?.also { photosRestored++ }
            }
            if (matchIndex >= 0) {
                val existing = merged[matchIndex]
                merged[matchIndex] = item.profile.copy(
                    id = existing.id,
                    photoPath = restoredPath ?: existing.photoPath,
                )
                updatedCount++
                if (item.profile.id == parsed.activeRemoteId) {
                    preferredImportedActiveId = existing.id
                }
            } else {
                merged.add(item.profile.copy(photoPath = restoredPath))
                addedCount++
                if (item.profile.id == parsed.activeRemoteId) {
                    preferredImportedActiveId = item.profile.id
                }
            }
        }
        val resolvedActive = preferredImportedActiveId
            ?: merged.firstOrNull { it.id == parsed.activeRemoteId }?.id
            ?: merged.firstOrNull { it.id == existingActiveId }?.id
            ?: merged.firstOrNull()?.id

        return AppliedBackupResult(
            remotes = merged,
            activeRemoteId = resolvedActive,
            remappingEnabled = parsed.remappingEnabled ?: existingRemappingEnabled,
            cursorSpeedLevel = parsed.cursorSpeedLevel ?: existingCursorSpeedLevel,
            addedCount = addedCount,
            updatedCount = updatedCount,
            totalImported = parsed.remotes.size,
            photosRestored = photosRestored,
        )
    }

    /**
     * Parses a LAN transfer destination entered by the user:
     * - `squirrelremote://192.168.1.20:8765?token=xxxx`
     * - `http://192.168.1.20:8765/?token=xxxx`
     * - `192.168.1.20:8765` + separate token
     * - `192.168.1.20` (uses default port 8765) + separate token
     */
    fun parsePushTarget(rawAddress: String, rawToken: String = ""): Result<LanPushTarget> {
        val addr = rawAddress.trim()
        val manualToken = rawToken.trim()
        if (addr.isEmpty()) {
            return Result.failure(IllegalArgumentException("请输入目标设备的局域网地址或配对链接"))
        }
        val normalized = if (addr.contains("://")) addr else "http://$addr"
        val uri = runCatching { URI(normalized) }.getOrNull()
            ?: return Result.failure(IllegalArgumentException("地址格式不正确，请填写如 192.168.1.20:8765"))
        val host = uri.host?.trim().orEmpty()
        if (host.isEmpty()) {
            return Result.failure(IllegalArgumentException("无法识别 IP 地址，请检查格式（如 192.168.1.20:8765）"))
        }
        val port = if (uri.port > 0) uri.port else PhoneRemoteServer.DEFAULT_PORT
        if (port !in 1..65535) {
            return Result.failure(IllegalArgumentException("端口号无效：$port"))
        }
        val queryToken = parseQueryParams(uri.rawQuery)["token"].orEmpty().trim()
        val finalToken = manualToken.ifEmpty { queryToken }
        if (finalToken.isEmpty()) {
            return Result.failure(IllegalArgumentException("请填写目标电视/手机上显示的配对码"))
        }
        return Result.success(LanPushTarget(host = host, port = port, token = finalToken))
    }

    fun pushBackupOverLan(
        target: LanPushTarget,
        backupJson: String,
        mode: BackupImportMode = BackupImportMode.MERGE,
        connectTimeoutMs: Int = 8_000,
        readTimeoutMs: Int = 20_000,
    ): Result<String> = runCatching {
        val encodedToken = URLEncoder.encode(target.token, "UTF-8")
        val endpoint = "http://${target.host}:${target.port}/api/backup?token=$encodedToken&mode=${mode.wireValue}"
        val payloadBytes = backupJson.toByteArray(StandardCharsets.UTF_8)
        if (payloadBytes.size > MAX_BACKUP_BYTES) {
            throw IllegalArgumentException("配置备份超过 12 MB 上限，无法推送")
        }
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("X-Auth-Token", target.token)
            setFixedLengthStreamingMode(payloadBytes.size)
        }
        try {
            conn.outputStream.use { os ->
                os.write(payloadBytes)
                os.flush()
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            val parsed = MiniJson.parseObject(body)
            val msg = parsed?.str("message").orEmpty().trim()
            when {
                code in 200..299 && parsed?.boolVal("ok", true) != false ->
                    msg.ifEmpty { "配置已推送到 ${target.displayAddress}" }
                code == 401 ->
                    throw IllegalStateException(msg.ifEmpty { "配对码不正确，请核对目标设备显示的配对码" })
                code == 413 ->
                    throw IllegalStateException(msg.ifEmpty { "备份体积过大，目标设备已拒收" })
                else ->
                    throw IllegalStateException(msg.ifEmpty { "目标设备返回错误（HTTP $code）" })
            }
        } finally {
            conn.disconnect()
        }
    }.recoverCatching { err ->
        val m = err.message.orEmpty()
        if (err is IllegalStateException || err is IllegalArgumentException) {
            throw err
        }
        throw IllegalStateException(
            "连不上 ${target.displayAddress}（${m.ifBlank { err.javaClass.simpleName }}）。请确认两台设备在同一局域网，且目标设备已开启「手机遥控 / 局域网服务」。",
        )
    }

    fun readPhotoForBackup(photoPath: String?): BackupPhotoPayload? {
        if (photoPath.isNullOrBlank()) return null
        val file = File(photoPath)
        if (!file.exists() || !file.isFile) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val rawW = bounds.outWidth
            val rawH = bounds.outHeight
            if (rawW <= 0 || rawH <= 0) return null
            var sample = 1
            while (maxOf(rawW / sample, rawH / sample) > MAX_EXPORT_PHOTO_DIM * 2) {
                sample *= 2
            }
            val decoded = BitmapFactory.decodeFile(
                file.absolutePath,
                BitmapFactory.Options().apply { inSampleSize = sample },
            ) ?: return null
            val maxSide = maxOf(decoded.width, decoded.height)
            val scaled = if (maxSide > MAX_EXPORT_PHOTO_DIM) {
                val ratio = MAX_EXPORT_PHOTO_DIM.toFloat() / maxSide.toFloat()
                Bitmap.createScaledBitmap(
                    decoded,
                    (decoded.width * ratio).toInt().coerceAtLeast(1),
                    (decoded.height * ratio).toInt().coerceAtLeast(1),
                    true,
                )
            } else {
                decoded
            }
            val keepPng = scaled.hasAlpha() && file.name.endsWith(".png", ignoreCase = true)
            val baos = ByteArrayOutputStream()
            val mime = if (keepPng) {
                scaled.compress(Bitmap.CompressFormat.PNG, 100, baos)
                if (baos.size() > 1_500_000) {
                    baos.reset()
                    scaled.compress(Bitmap.CompressFormat.JPEG, 84, baos)
                    "image/jpeg"
                } else {
                    "image/png"
                }
            } else {
                scaled.compress(Bitmap.CompressFormat.JPEG, 84, baos)
                "image/jpeg"
            }
            if (scaled !== decoded) scaled.recycle()
            decoded.recycle()
            val bytes = baos.toByteArray()
            if (bytes.isEmpty() || bytes.size > MAX_PHOTO_RAW_BYTES) null
            else BackupPhotoPayload(bytes = bytes, mime = mime)
        }.getOrNull()
    }

    fun writeRestoredPhoto(
        context: Context,
        remoteId: String,
        bytes: ByteArray,
        mime: String,
    ): String? {
        if (bytes.isEmpty() || bytes.size > MAX_PHOTO_RAW_BYTES) return null
        return runCatching {
            val outDir = File(context.filesDir, "remotes").apply { mkdirs() }
            val safeId = remoteId.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(36).ifEmpty { "remote" }
            val ext = if (mime.equals("image/png", ignoreCase = true)) "png" else "jpg"
            val outFile = File(outDir, "remote_${safeId}_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(4)}.$ext")
            FileOutputStream(outFile).use { fos ->
                fos.write(bytes)
                fos.flush()
            }
            outFile.absolutePath
        }.getOrNull()
    }

    private fun specToMap(spec: AndroidActionSpec): Map<String, Any?> = linkedMapOf(
        "action" to spec.action.id,
        "param" to spec.param,
        "paramLabel" to spec.paramLabel,
        "sendEnter" to spec.sendEnter,
    )

    private fun mapToSpec(map: Map<String, Any?>?): AndroidActionSpec {
        if (map == null) return AndroidActionSpec()
        return AndroidActionSpec(
            action = AndroidKeyAction.fromId(map.str("action", "none")),
            param = map.str("param"),
            paramLabel = map.str("paramLabel"),
            sendEnter = map.boolVal("sendEnter", false),
        )
    }

    private fun bindingToMap(b: AndroidKeyBinding): Map<String, Any?> {
        val map = LinkedHashMap<String, Any?>()
        map["id"] = b.id
        map["keyCode"] = b.keyCode
        map["scanCode"] = b.scanCode
        map["trigger"] = b.trigger
        map["keyName"] = b.keyName
        map["single"] = specToMap(b.single)
        map["doubleTap"] = specToMap(b.doubleTap)
        map["longPress"] = specToMap(b.longPress)
        if (b.posX != null && b.posY != null) {
            map["posX"] = b.posX.toDouble()
            map["posY"] = b.posY.toDouble()
        }
        return map
    }

    private fun layerToMap(layer: AndroidAppLayer): Map<String, Any?> {
        val ovMap = LinkedHashMap<String, Any?>()
        layer.overrides.forEach { (bindingId, ov) ->
            val item = LinkedHashMap<String, Any?>()
            ov.single?.let { item["single"] = specToMap(it) }
            ov.doubleTap?.let { item["doubleTap"] = specToMap(it) }
            ov.longPress?.let { item["longPress"] = specToMap(it) }
            ovMap[bindingId] = item
        }
        return linkedMapOf(
            "id" to layer.id,
            "packageName" to layer.packageName,
            "appName" to layer.appName,
            "enabled" to layer.enabled,
            "passthrough" to layer.passthrough,
            "overrides" to ovMap,
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun parseBindings(list: List<*>?): List<AndroidKeyBinding> {
        if (list == null) return emptyList()
        return list.mapNotNull { entry ->
            val o = entry as? Map<String, Any?> ?: return@mapNotNull null
            val kc = o.intVal("keyCode", 0)
            val sc = o.intVal("scanCode", 0)
            val trig = o.str("trigger").ifBlank { AndroidKeyCatalog.makeTrigger(kc, sc) }
            val px = (o["posX"] as? Number)?.toFloat()
            val py = (o["posY"] as? Number)?.toFloat()
            AndroidKeyBinding(
                id = o.str("id").trim().ifEmpty { UUID.randomUUID().toString() },
                keyCode = kc,
                scanCode = sc,
                trigger = trig,
                keyName = o.str("keyName").ifBlank { AndroidKeyCatalog.friendlyKeyName(kc, sc, trig) },
                single = mapToSpec(o.objVal("single")),
                doubleTap = mapToSpec(o.objVal("doubleTap")),
                longPress = mapToSpec(o.objVal("longPress")),
                posX = px,
                posY = py,
            )
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun parseLayers(list: List<*>?): List<AndroidAppLayer> {
        if (list == null) return emptyList()
        return list.mapNotNull { entry ->
            val lo = entry as? Map<String, Any?> ?: return@mapNotNull null
            val ovRaw = lo.objVal("overrides") ?: emptyMap()
            val ovMap = LinkedHashMap<String, AndroidLayerOverride>()
            for ((bId, rawVal) in ovRaw) {
                val item = rawVal as? Map<String, Any?> ?: continue
                ovMap[bId] = AndroidLayerOverride(
                    single = if (item.containsKey("single")) mapToSpec(item.objVal("single")) else null,
                    doubleTap = if (item.containsKey("doubleTap")) mapToSpec(item.objVal("doubleTap")) else null,
                    longPress = if (item.containsKey("longPress")) mapToSpec(item.objVal("longPress")) else null,
                )
            }
            AndroidAppLayer(
                id = lo.str("id").trim().ifEmpty { UUID.randomUUID().toString() },
                packageName = lo.str("packageName").trim(),
                appName = lo.str("appName").trim(),
                enabled = lo.boolVal("enabled", true),
                passthrough = lo.boolVal("passthrough", false),
                overrides = ovMap,
            )
        }
    }

    internal fun parseQueryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val rawK = if (eq >= 0) pair.substring(0, eq) else pair
            val rawV = if (eq >= 0) pair.substring(eq + 1) else ""
            val k = runCatching { java.net.URLDecoder.decode(rawK, "UTF-8") }.getOrDefault(rawK)
            val v = runCatching { java.net.URLDecoder.decode(rawV, "UTF-8") }.getOrDefault(rawV)
            if (k.isNotEmpty()) result[k] = v
        }
        return result
    }
}
