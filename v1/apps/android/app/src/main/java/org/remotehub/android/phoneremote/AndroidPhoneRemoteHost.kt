package org.remotehub.android.phoneremote

import android.accessibilityservice.AccessibilityService
import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.remotehub.android.asr.VoiceAsrEngine
import org.remotehub.android.core.NavDirection
import org.remotehub.android.service.RemoteAccessibilityService
import org.remotehub.android.service.RemoteImeService
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Bridges [PhoneRemoteServer] protocol commands to real Android & Android TV system actions:
 * - Touchpad / air-mouse -> [RemoteAccessibilityService] virtual cursor + tap/double-tap/drag/scroll
 * - D-pad / Back / Home / Recents -> Accessibility global actions & directional navigation
 * - Volume & Media keys -> [AudioManager]
 * - Text -> [RemoteImeService] / [RemoteAccessibilityService] focused EditText commit (with clipboard fallback)
 * - Launchable apps & PNG icons -> [android.content.pm.PackageManager]
 * - Voice audio -> [VoiceAsrEngine] transcription committed to the active input field
 */
class AndroidPhoneRemoteHost(
    private val context: Context,
    private val asrEngineProvider: () -> VoiceAsrEngine?,
    private val isAsrConfigured: () -> Boolean,
    private val isTvModeProvider: () -> Boolean = { false },
    private val onToggleHud: () -> Boolean = { false },
    private val onExportConfigBackup: () -> String? = { null },
    private val onImportConfigBackup: (rawJson: String, replace: Boolean) -> Result<String> = { _, _ ->
        Result.failure(UnsupportedOperationException("当前设备未开启配置导入接口"))
    },
    private val onConfigStatusSummary: () -> Map<String, Any?> = { emptyMap() },
    private val onSelectRemoteById: (String) -> Boolean = { false },
    private val onSetRemappingEnabled: (Boolean) -> Boolean = { false },
    private val onSetAutoStartOnBoot: (Boolean) -> Boolean = { false },
    private val onWebEnableAccessibilityViaLocalAdb: () -> Map<String, Any?> = {
        linkedMapOf("ok" to false, "code" to "UNSUPPORTED", "message" to "未绑定本机 ADB 开启能力")
    },
    private val onWebRemotesDetail: () -> Map<String, Any?> = { emptyMap() },
    private val onRemotePhotoBytes: (String) -> Pair<ByteArray, String>? = { null },
    private val onWebCreateRemote: (name: String, transport: String, deviceName: String, deviceAddress: String) -> Result<Map<String, Any?>> = { _, _, _, _ ->
        Result.failure(UnsupportedOperationException("未绑定新建遥控器"))
    },
    private val onWebRenameRemote: (remoteId: String, name: String) -> Boolean = { _, _ -> false },
    private val onWebDeleteRemote: (remoteId: String) -> Boolean = { false },
    private val onWebUploadRemotePhoto: (remoteId: String, base64Data: String, mime: String) -> Result<Unit> = { _, _, _ ->
        Result.failure(UnsupportedOperationException("未绑定上传照片"))
    },
    private val onWebStartKeyLearn: () -> Map<String, Any?> = { mapOf("active" to false, "seq" to 0L, "key" to null) },
    private val onWebStopKeyLearn: () -> Unit = {},
    private val onWebPollKeyLearn: () -> Map<String, Any?> = { mapOf("active" to false, "seq" to 0L, "key" to null) },
    private val onWebSaveBinding: (remoteId: String, bindingMap: Map<String, Any?>) -> Result<Map<String, Any?>> = { _, _ ->
        Result.failure(UnsupportedOperationException("未绑定保存按键"))
    },
    private val onWebDeleteBinding: (remoteId: String, bindingId: String) -> Boolean = { _, _ -> false },
    private val onWebSaveAppLayer: (
        remoteId: String,
        packageName: String,
        appName: String,
        enabled: Boolean,
        passthrough: Boolean?,
        copyFromLayerId: String,
        overwrite: Boolean,
    ) -> Result<Map<String, Any?>> = { _, _, _, _, _, _, _ ->
        Result.failure(UnsupportedOperationException("未绑定应用层"))
    },
    private val onWebDeleteAppLayer: (remoteId: String, layerId: String) -> Boolean = { _, _ -> false },
    private val onWebSaveLayerOverride: (remoteId: String, layerId: String, bindingId: String, slotId: String, specMap: Map<String, Any?>?) -> Boolean = { _, _, _, _, _ -> false },
) : PhoneRemoteHost {
    private val appCtx = context.applicationContext
    private val prefs = appCtx.getSharedPreferences("remotehub_phone_remote", Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lowRamDevice: Boolean by lazy {
        runCatching {
            (appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
        }.getOrDefault(false)
    }
    private val iconCacheLock = Any()
    private val iconCache = object : LinkedHashMap<String, String>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > chooseIconCacheLimit(lowRamDevice)
    }

    fun trimMemory() {
        synchronized(iconCacheLock) { iconCache.clear() }
        cachedApps = emptyList()
        lastAppsRefreshMs = 0L
    }

    companion object {
        fun chooseAppIconSizePx(isLowRam: Boolean): Int = if (isLowRam) 64 else 96
        fun chooseIconCacheLimit(isLowRam: Boolean): Int = if (isLowRam) 24 else 96
    }

    @Volatile
    private var cachedApps: List<PhoneRemoteAppItem> = emptyList()

    @Volatile
    private var lastAppsRefreshMs = 0L

    fun loadOrCreateToken(): String {
        val existing = prefs.getString("pair_token", null)
        if (!existing.isNullOrBlank()) return existing
        val created = PhoneRemoteServer.generateToken()
        prefs.edit().putString("pair_token", created).apply()
        return created
    }

    fun persistToken(token: String) {
        prefs.edit().putString("pair_token", token).apply()
    }

    fun hasExplicitAutoStartPref(): Boolean = prefs.contains("enabled")

    fun isAutoStartEnabled(): Boolean = prefs.getBoolean("enabled", false)

    fun setAutoStartEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("enabled", enabled).apply()
    }

    override fun isTelevisionMode(): Boolean = isTvModeProvider()

    override fun deviceName(): String {
        val brand = Build.BRAND.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        return when {
            model.isBlank() -> "Android 设备"
            brand.isNotBlank() && !model.startsWith(brand, ignoreCase = true) -> "$brand $model"
            else -> model
        }
    }

    override fun appVersion(): String = runCatching {
        appCtx.packageManager.getPackageInfo(appCtx.packageName, 0).versionName
    }.getOrNull().orEmpty().ifBlank { "1.0.0" }

    override fun isInputAllowed(): Boolean = RemoteAccessibilityService.instance != null

    override fun isVoiceReady(): Boolean = isAsrConfigured()

    override fun moveCursor(dx: Int, dy: Int) {
        if (dx == 0 && dy == 0) return
        val svc = RemoteAccessibilityService.instance ?: return
        val density = appCtx.resources.displayMetrics.density.coerceAtLeast(1f)
        // Scale relative touchpad deltas smoothly to screen pixels.
        val scale = (density * 0.85f).coerceIn(1.0f, 3.0f)
        svc.moveVirtualCursorBy(dx * scale, dy * scale, fromTouchpad = true)
    }

    override fun clickCursor(button: String, clicks: Int) {
        val svc = RemoteAccessibilityService.instance ?: return
        when (button) {
            "right" -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            "middle" -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            else -> svc.clickVirtualCursor(clicks)
        }
    }

    override fun dragCursor(startX: Float, startY: Float, endX: Float, endY: Float) {
        RemoteAccessibilityService.instance?.performDragPixels(startX, startY, endX, endY)
    }

    override fun cursorPosition(): Pair<Float, Float> =
        RemoteAccessibilityService.instance?.currentVirtualCursorPixels() ?: (0f to 0f)

    override fun scrollWheel(dx: Int, dy: Int) {
        RemoteAccessibilityService.instance?.performWheelSwipe(dx, dy)
    }

    override fun handleKey(key: String, action: String) {
        if (action == "up") return
        val svc = RemoteAccessibilityService.instance
        when (key.trim().lowercase()) {
            "volumeup", "volume_up" -> adjustVolume(AudioManager.ADJUST_RAISE)
            "volumedown", "volume_down" -> adjustVolume(AudioManager.ADJUST_LOWER)
            "volumemute", "volume_mute", "mute" -> adjustVolume(AudioManager.ADJUST_TOGGLE_MUTE)
            "playpause", "play_pause" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "nexttrack", "next_track" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
            "prevtrack", "previous_track" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            "esc", "escape" -> svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            "home" -> svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            "backspace", "back" -> {
                if (svc?.deleteCharInFocusedInput() != true) {
                    svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                }
            }
            "enter", "return" -> {
                if (RemoteAccessibilityService.cursorModeActive) {
                    svc?.clickVirtualCursor(1)
                } else if (RemoteAccessibilityService.boxNavModeActive) {
                    svc?.handleSyntheticBoxNavKey(KeyEvent.KEYCODE_DPAD_CENTER, true)
                    svc?.handleSyntheticBoxNavKey(KeyEvent.KEYCODE_DPAD_CENTER, false)
                } else if (svc?.commitTextToFocusedInput("", sendEnter = true) != true) {
                    svc?.performTapCenter()
                }
            }
            "space", "spacebar", " " -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "up", "arrowup" -> svc?.performDirectionalStep(NavDirection.UP)
            "down", "arrowdown" -> svc?.performDirectionalStep(NavDirection.DOWN)
            "left", "arrowleft" -> svc?.performDirectionalStep(NavDirection.LEFT)
            "right", "arrowright" -> svc?.performDirectionalStep(NavDirection.RIGHT)
            "pageup", "pgup", "page_up" -> svc?.performScroll(up = true)
            "pagedown", "pgdn", "page_down" -> svc?.performScroll(up = false)
            else -> {
                if (key.length == 1) {
                    commitText(key)
                }
            }
        }
    }

    override fun handleCombo(keys: List<String>) {
        val norm = keys.map { it.trim().lowercase() }
        val hasPrimary = norm.any { it in setOf("ctrl", "control", "cmd", "command", "win", "meta") }
        val hasAlt = norm.any { it in setOf("alt", "option", "opt") }
        val last = norm.lastOrNull() ?: return
        when {
            hasPrimary && last == "c" -> handleCommonAction("copy")
            hasPrimary && last == "v" -> handleCommonAction("paste")
            hasPrimary && last == "x" -> handleCommonAction("cut")
            hasPrimary && last == "a" -> handleCommonAction("select_all")
            hasAlt && last == "tab" -> handleCommonAction("overview")
            hasPrimary && last == "tab" -> handleCommonAction("overview")
            norm.size == 1 -> handleKey(last, "press")
            else -> handleKey(last, "press")
        }
    }

    override fun handleMedia(action: String) {
        when (action.lowercase()) {
            "ppt_next" -> RemoteAccessibilityService.instance?.performSwipeHorizontal(toLeft = true)
            "ppt_prev" -> RemoteAccessibilityService.instance?.performSwipeHorizontal(toLeft = false)
            "ppt_end" -> RemoteAccessibilityService.instance?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            "play_pause" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "next_track" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
            "previous_track" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            else -> handleKey(action, "press")
        }
    }

    override fun handleSemanticAction(name: String) {
        val svc = RemoteAccessibilityService.instance
        when (name) {
            "send" -> handleKey("enter", "press")
            "newline" -> commitText("\n")
            "copy" -> handleCommonAction("copy")
            "paste" -> handleCommonAction("paste")
            "cut" -> handleCommonAction("cut")
            "selectAll" -> handleCommonAction("select_all")
            "delete" -> handleKey("backspace", "press")
            "up" -> svc?.performDirectionalStep(NavDirection.UP)
            "down" -> svc?.performDirectionalStep(NavDirection.DOWN)
            "pageUp" -> svc?.performScroll(up = true)
            "pageDown" -> svc?.performScroll(up = false)
            "escape", "stop" -> svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            "space" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "switchApp" -> svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
            "screenshot" -> handleCommonAction("screenshot")
            "lock" -> handleCommonAction("lock_screen")
        }
    }

    override fun handleCommonAction(name: String): Boolean {
        val svc = RemoteAccessibilityService.instance
        return when (name) {
            "back" -> svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) ?: false
            "home", "show_desktop" -> svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) ?: false
            "recents", "overview", "switch_app", "app_switcher" ->
                svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS) ?: false
            "notifications" -> svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS) ?: false
            "quick_settings" -> svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS) ?: false
            "copy" -> svc?.performFocusedNodeAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_COPY) ?: false
            "paste" -> svc?.performFocusedNodeAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_PASTE) ?: false
            "cut" -> svc?.performFocusedNodeAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CUT) ?: false
            "select_all" -> svc?.selectAllInFocusedInput() ?: false
            "scroll_up", "page_up" -> {
                svc?.performScroll(up = true)
                svc != null
            }
            "scroll_down", "page_down" -> {
                svc?.performScroll(up = false)
                svc != null
            }
            "swipe_left" -> {
                svc?.performSwipeHorizontal(toLeft = true)
                svc != null
            }
            "swipe_right" -> {
                svc?.performSwipeHorizontal(toLeft = false)
                svc != null
            }
            "double_tap_like" -> {
                svc?.performDoubleTapCenter()
                svc != null
            }
            "tap_center" -> {
                svc?.performTapCenter()
                svc != null
            }
            "cursor_toggle" -> {
                svc?.toggleCursorMode()
                svc != null
            }
            "box_nav_toggle" -> {
                svc?.toggleBoxNavMode()
                svc != null
            }
            "hud_toggle" -> onToggleHud()
            "volume_up" -> {
                adjustVolume(AudioManager.ADJUST_RAISE)
                true
            }
            "volume_down" -> {
                adjustVolume(AudioManager.ADJUST_LOWER)
                true
            }
            "mute" -> {
                adjustVolume(AudioManager.ADJUST_TOGGLE_MUTE)
                true
            }
            "play_pause" -> {
                dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                true
            }
            "previous_track" -> {
                dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                true
            }
            "next_track" -> {
                dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
                true
            }
            "screenshot" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT) ?: false
            } else false
            "lock_screen" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                svc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN) ?: false
            } else false
            "system_settings" -> runCatching {
                appCtx.startActivity(
                    Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
                true
            }.getOrDefault(false)
            else -> false
        }
    }

    override fun handleWindowOp(op: String) {
        val svc = RemoteAccessibilityService.instance ?: return
        when (op) {
            "close" -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            "minimize", "quit" -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        }
    }

    override fun commitText(text: String) {
        if (text.isEmpty()) return
        if (RemoteImeService.commitDirectText(text, sendEnter = false)) return
        val svc = RemoteAccessibilityService.instance
        if (svc != null && svc.commitTextToFocusedInput(text, sendEnter = false)) return
        // Final fallback: put in clipboard so user can paste immediately.
        clipboardSet(text)
    }

    override fun clipboardGet(): String {
        var result = ""
        runOnMainBlocking {
            val cm = appCtx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = cm?.primaryClip
            if (clip != null && clip.itemCount > 0) {
                result = clip.getItemAt(0)?.coerceToText(appCtx)?.toString().orEmpty()
            }
        }
        return result
    }

    override fun clipboardSet(text: String) {
        runOnMainBlocking {
            val cm = appCtx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("10RemoteHub", text))
        }
    }

    override fun listLaunchableApps(): List<PhoneRemoteAppItem> {
        val now = System.currentTimeMillis()
        if (cachedApps.isNotEmpty() && now - lastAppsRefreshMs < 15_000L) {
            return cachedApps
        }
        val pm = appCtx.packageManager
        val found = LinkedHashMap<String, PhoneRemoteAppItem>()
        val queries = listOf(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER),
        )
        for (intent in queries) {
            runCatching {
                pm.queryIntentActivities(intent, 0).forEach { ri ->
                    val pkg = ri.activityInfo?.packageName ?: return@forEach
                    if (pkg == appCtx.packageName || found.containsKey(pkg)) return@forEach
                    val label = ri.loadLabel(pm)?.toString()?.trim().orEmpty().ifBlank { pkg }
                    found[pkg] = PhoneRemoteAppItem(id = pkg, name = label, packageName = pkg)
                }
            }
        }
        val sorted = found.values.sortedBy { it.name.lowercase() }
        cachedApps = sorted
        lastAppsRefreshMs = now
        return sorted
    }

    override fun appIconPngBase64(appId: String): String? {
        if (appId.isBlank()) return null
        synchronized(iconCacheLock) { iconCache[appId] }?.let { return it }
        return runCatching {
            val drawable = appCtx.packageManager.getApplicationIcon(appId)
            val size = chooseAppIconSizePx(lowRamDevice)
            var ownsBitmap = false
            val bmp = if (drawable is BitmapDrawable && drawable.bitmap != null) {
                val src = drawable.bitmap
                if (src.width == size && src.height == size) {
                    src
                } else {
                    ownsBitmap = true
                    Bitmap.createScaledBitmap(src, size, size, true)
                }
            } else {
                ownsBitmap = true
                Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { canvasBmp ->
                    val canvas = Canvas(canvasBmp)
                    drawable.setBounds(0, 0, size, size)
                    drawable.draw(canvas)
                }
            }
            val encoded = try {
                val baos = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.PNG, 85, baos)
                PhoneRemoteWs.base64Encode(baos.toByteArray())
            } finally {
                if (ownsBitmap && !bmp.isRecycled) {
                    bmp.recycle()
                }
            }
            synchronized(iconCacheLock) { iconCache[appId] = encoded }
            encoded
        }.getOrNull()
    }

    override fun launchApp(appId: String): Result<Unit> {
        if (appId.isBlank()) return Result.failure(IllegalArgumentException("缺少应用包名"))
        val pm = appCtx.packageManager
        val intent = pm.getLeanbackLaunchIntentForPackage(appId)
            ?: pm.getLaunchIntentForPackage(appId)
            ?: return Result.failure(IllegalStateException("找不到应用：$appId"))
        return runCatching {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            appCtx.startActivity(intent)
        }
    }

    override fun loadModesJson(): String? = prefs.getString("modes_json", null)

    override fun saveModesJson(rawJson: String) {
        prefs.edit().putString("modes_json", rawJson).apply()
    }

    override fun onVoicePcmFinished(pcm16kMonoLe: ByteArray) {
        val engine = asrEngineProvider() ?: return
        if (!isAsrConfigured() || pcm16kMonoLe.isEmpty()) return
        ioScope.launch {
            engine.transcribePcm16k(pcm16kMonoLe).onSuccess { text ->
                val clean = text.trim()
                if (clean.isNotEmpty()) {
                    commitText(clean)
                }
            }
        }
    }

    override fun exportConfigBackupJson(): String? = onExportConfigBackup()

    override fun importConfigBackupJson(rawJson: String, replace: Boolean): Result<String> =
        onImportConfigBackup(rawJson, replace)

    override fun configStatusSummary(): Map<String, Any?> {
        val custom = onConfigStatusSummary()
        return if (custom.isNotEmpty()) custom else super.configStatusSummary()
    }

    override fun selectRemoteById(remoteId: String): Boolean = onSelectRemoteById(remoteId)

    override fun setRemappingEnabledFromRemote(enabled: Boolean): Boolean =
        onSetRemappingEnabled(enabled)

    override fun setAutoStartOnBootFromRemote(enabled: Boolean): Boolean =
        onSetAutoStartOnBoot(enabled)

    override fun webEnableAccessibilityViaLocalAdb(): Map<String, Any?> =
        onWebEnableAccessibilityViaLocalAdb()

    override fun webRemotesDetail(): Map<String, Any?> {
        val custom = onWebRemotesDetail()
        return if (custom.isNotEmpty()) custom else super.webRemotesDetail()
    }

    override fun remotePhotoBytes(remoteId: String): Pair<ByteArray, String>? =
        onRemotePhotoBytes(remoteId)

    override fun webCreateRemote(
        name: String,
        transport: String,
        deviceName: String,
        deviceAddress: String,
    ): Result<Map<String, Any?>> =
        onWebCreateRemote(name, transport, deviceName, deviceAddress)

    override fun webRenameRemote(remoteId: String, name: String): Boolean =
        onWebRenameRemote(remoteId, name)

    override fun webDeleteRemote(remoteId: String): Boolean =
        onWebDeleteRemote(remoteId)

    override fun webUploadRemotePhoto(remoteId: String, base64Data: String, mime: String): Result<Unit> =
        onWebUploadRemotePhoto(remoteId, base64Data, mime)

    override fun webStartKeyLearn(): Map<String, Any?> = onWebStartKeyLearn()

    override fun webStopKeyLearn() = onWebStopKeyLearn()

    override fun webPollKeyLearn(): Map<String, Any?> = onWebPollKeyLearn()

    override fun webSaveBinding(remoteId: String, bindingMap: Map<String, Any?>): Result<Map<String, Any?>> =
        onWebSaveBinding(remoteId, bindingMap)

    override fun webDeleteBinding(remoteId: String, bindingId: String): Boolean =
        onWebDeleteBinding(remoteId, bindingId)

    override fun webSaveAppLayer(
        remoteId: String,
        packageName: String,
        appName: String,
        enabled: Boolean,
        passthrough: Boolean?,
        copyFromLayerId: String,
        overwrite: Boolean,
    ): Result<Map<String, Any?>> =
        onWebSaveAppLayer(remoteId, packageName, appName, enabled, passthrough, copyFromLayerId, overwrite)

    override fun webDeleteAppLayer(remoteId: String, layerId: String): Boolean =
        onWebDeleteAppLayer(remoteId, layerId)

    override fun webSaveLayerOverride(
        remoteId: String,
        layerId: String,
        bindingId: String,
        slotId: String,
        specMap: Map<String, Any?>?,
    ): Boolean = onWebSaveLayerOverride(remoteId, layerId, bindingId, slotId, specMap)

    private fun adjustVolume(direction: Int) {
        runCatching {
            val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
        }
    }

    private fun dispatchMediaKey(keyCode: Int) {
        runCatching {
            val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
    }

    private fun runOnMainBlocking(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
            return
        }
        val latch = CountDownLatch(1)
        mainHandler.post {
            try {
                block()
            } finally {
                latch.countDown()
            }
        }
        latch.await(2, TimeUnit.SECONDS)
    }
}
