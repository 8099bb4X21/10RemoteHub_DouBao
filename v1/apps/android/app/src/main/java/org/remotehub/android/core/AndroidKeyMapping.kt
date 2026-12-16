package org.remotehub.android.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.view.KeyEvent
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Full set of actions supported natively on Android (aligned with Desktop where Android OS permits).
 */
enum class AndroidKeyAction(val id: String, val label: String, val shortLabel: String, val group: String) {
    NONE("none", "不执行动作（仅拦截原键）", "拦截", "其他"),
    PASSTHROUGH("passthrough", "放行原按键（保持手机默认）", "放行", "其他"),

    // 刷屏与触控手势
    SCROLL_DOWN("scroll_down", "下滑翻页 / 下一条", "下滑", "刷屏与触控"),
    SCROLL_UP("scroll_up", "上滑翻页 / 上一条", "上滑", "刷屏与触控"),
    SWIPE_LEFT("swipe_left", "向左滑屏（下一张）", "左滑", "刷屏与触控"),
    SWIPE_RIGHT("swipe_right", "向右滑屏（上一张）", "右滑", "刷屏与触控"),
    DOUBLE_TAP_LIKE("double_tap_like", "双击屏幕中心（点赞）", "点赞", "刷屏与触控"),
    TAP_CENTER("tap_center", "单击屏幕中心（播停）", "点屏", "刷屏与触控"),
    CLICK_UI_ELEMENT("click_ui_element", "点击界面按钮（自动认控件）", "点按钮", "刷屏与触控"),
    TAP_POINT("tap_point", "点击屏幕指定位置", "定点", "刷屏与触控"),
    HOLD_POINT("hold_point", "按住屏幕指定位置（倍速/语音）", "按住", "刷屏与触控"),
    BOX_NAV_TOGGLE("box_nav_toggle", "开关框选导航（方向键跳格子）", "框选", "刷屏与触控"),
    CURSOR_TOGGLE("cursor_toggle", "开关虚拟鼠标（光标模式）", "鼠标", "刷屏与触控"),

    // 系统控制 (Android Accessibility GLOBAL_ACTION_*)
    BACK("back", "返回上一页", "返回", "系统控制"),
    HOME("home", "回到桌面", "桌面", "系统控制"),
    RECENTS("recents", "切换最近任务", "多任务", "系统控制"),
    NOTIFICATIONS("notifications", "下拉通知栏", "通知", "系统控制"),
    QUICK_SETTINGS("quick_settings", "下拉控制中心", "控中心", "系统控制"),
    SCREENSHOT("screenshot", "系统截屏", "截屏", "系统控制"),
    LOCK_SCREEN("lock_screen", "立即锁屏", "锁屏", "系统控制"),
    HUD_TOGGLE("hud_toggle", "开关按键速查浮层", "速查", "系统控制"),

    // 媒体与音量
    VOLUME_UP("volume_up", "音量 +", "音+", "媒体控制"),
    VOLUME_DOWN("volume_down", "音量 −", "音−", "媒体控制"),
    MUTE("mute", "静音", "静音", "媒体控制"),
    PLAY_PAUSE("play_pause", "播放 / 暂停", "播停", "媒体控制"),
    NEXT_TRACK("next_track", "下一首", "下首", "媒体控制"),
    PREVIOUS_TRACK("previous_track", "上一首", "上首", "媒体控制"),

    // 应用、文件与网址
    LAUNCH_APP("launch_app", "打开指定应用", "应用", "应用与文件"),
    OPEN_FILE("open_file", "打开指定文件", "文件", "应用与文件"),
    OPEN_URL("open_url", "打开指定网页", "网页", "应用与文件"),

    // 文本、语音与动作链
    NINE_KEY_TOGGLE("nine_key_toggle", "开关九键输入法（T9 拼音）", "九键", "进阶动作"),
    TYPE_TEXT("type_text", "输入固定文本", "文本", "进阶动作"),
    KEY_COMBO("key_combo", "模拟键盘快捷键（需 Root）", "快捷键", "进阶动作"),
    VOICE_HOLD("voice_hold", "语音键（按住说话转文字）", "语音", "进阶动作"),
    MACRO("macro", "动作链（连续执行多步）", "宏", "进阶动作");

    companion object {
        fun fromId(id: String): AndroidKeyAction =
            entries.firstOrNull { it.id == id } ?: NONE
    }
}

enum class AndroidGestureSlot(val id: String, val label: String) {
    SINGLE("single", "单击"),
    DOUBLE("double", "双击"),
    LONG_PRESS("long_press", "长按"),
}

data class AndroidMacroStep(
    val action: AndroidKeyAction,
    val param: String = "",
    val delayMs: Int = 180,
)

/**
 * Per-action swipe distance (percentage of screen height/width) and inertia-suppression mode for
 * [AndroidKeyAction.SCROLL_UP], [AndroidKeyAction.SCROLL_DOWN], [AndroidKeyAction.SWIPE_LEFT],
 * and [AndroidKeyAction.SWIPE_RIGHT].
 *
 * Encoded compactly in [AndroidActionSpec.param]:
 * - `""` -> action default (`44%` vertical / `60%` horizontal, fast fling)
 * - `"50"` -> `50%`, fast fling
 * - `"50,steady"` -> `50%`, inertia-free steady drag (pauses briefly before lifting finger)
 */
data class AndroidSwipeConfig(
    val distancePercent: Int,
    val noInertia: Boolean = false,
) {
    fun encode(action: AndroidKeyAction): String {
        val clamped = distancePercent.coerceIn(MIN_PERCENT, MAX_PERCENT)
        val def = defaultPercent(action)
        if (clamped == def && !noInertia) return ""
        return if (noInertia) "$clamped,steady" else "$clamped"
    }

    fun isCustom(action: AndroidKeyAction): Boolean =
        distancePercent.coerceIn(MIN_PERCENT, MAX_PERCENT) != defaultPercent(action) || noInertia

    companion object {
        const val MIN_PERCENT = 15
        const val MAX_PERCENT = 75
        const val DEFAULT_VERTICAL_PERCENT = 44
        const val DEFAULT_HORIZONTAL_PERCENT = 60

        fun isSwipeAction(action: AndroidKeyAction): Boolean =
            action == AndroidKeyAction.SCROLL_UP ||
                action == AndroidKeyAction.SCROLL_DOWN ||
                action == AndroidKeyAction.SWIPE_LEFT ||
                action == AndroidKeyAction.SWIPE_RIGHT

        fun isVertical(action: AndroidKeyAction): Boolean =
            action == AndroidKeyAction.SCROLL_UP || action == AndroidKeyAction.SCROLL_DOWN

        fun defaultPercent(action: AndroidKeyAction): Int =
            if (isVertical(action)) DEFAULT_VERTICAL_PERCENT else DEFAULT_HORIZONTAL_PERCENT

        fun parse(action: AndroidKeyAction, param: String): AndroidSwipeConfig {
            val def = defaultPercent(action)
            if (param.isBlank()) return AndroidSwipeConfig(def, noInertia = false)
            val tokens = param.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            var pct = def
            var steady = false
            for (tok in tokens) {
                val lower = tok.lowercase()
                when {
                    lower == "steady" || lower == "no_inertia" || lower == "1" && tokens.size > 1 -> steady = true
                    lower == "fast" || lower == "fling" -> steady = false
                    lower.startsWith("pct=") -> {
                        lower.removePrefix("pct=").toIntOrNull()?.let { pct = it }
                    }
                    lower.startsWith("steady=") -> {
                        val v = lower.removePrefix("steady=")
                        steady = v == "1" || v == "true"
                    }
                    else -> {
                        lower.removeSuffix("%").toIntOrNull()?.let { pct = it }
                    }
                }
            }
            return AndroidSwipeConfig(
                distancePercent = pct.coerceIn(MIN_PERCENT, MAX_PERCENT),
                noInertia = steady,
            )
        }
    }
}

/** Pure geometry & stroke-timing calculator for customizable Android accessibility swipes. */
object AndroidSwipeGeometry {
    const val FAST_SWIPE_DURATION_MS = 220L
    const val STEADY_SETTLE_DURATION_MS = 110L

    private const val VERTICAL_ANCHOR_FRAC = 0.56f
    private const val VERTICAL_MIN_FRAC = 0.14f
    private const val VERTICAL_MAX_FRAC = 0.88f
    private const val HORIZONTAL_MIN_FRAC = 0.12f
    private const val HORIZONTAL_MAX_FRAC = 0.88f

    data class SwipeTrack(val startPx: Float, val endPx: Float)

    data class SwipeTiming(
        val moveDurationMs: Long,
        /** Non-zero on API 26+ when `noInertia=true`: brief 1 px settle segment before lifting. */
        val settleDurationMs: Long,
    )

    fun verticalTrack(screenHeight: Int, distancePercent: Int, up: Boolean): SwipeTrack {
        val h = screenHeight.coerceAtLeast(1).toFloat()
        val span = (distancePercent.coerceIn(AndroidSwipeConfig.MIN_PERCENT, AndroidSwipeConfig.MAX_PERCENT) / 100f)
            .coerceAtMost(VERTICAL_MAX_FRAC - VERTICAL_MIN_FRAC)
        val half = span / 2f
        // Anchor slightly below exact screen center (0.56) so both full-screen video feeds and
        // bottom-anchored sheets (e.g. Douyin comments occupying ~0.32..0.90) stay safely inside.
        var topFrac = (VERTICAL_ANCHOR_FRAC - half).coerceAtLeast(VERTICAL_MIN_FRAC)
        val bottomFrac = (topFrac + span).coerceAtMost(VERTICAL_MAX_FRAC)
        topFrac = (bottomFrac - span).coerceAtLeast(VERTICAL_MIN_FRAC)
        val startFrac = if (up) topFrac else bottomFrac
        val endFrac = if (up) bottomFrac else topFrac
        return SwipeTrack(startPx = h * startFrac, endPx = h * endFrac)
    }

    fun horizontalTrack(screenWidth: Int, distancePercent: Int, toLeft: Boolean): SwipeTrack {
        val w = screenWidth.coerceAtLeast(1).toFloat()
        val span = (distancePercent.coerceIn(AndroidSwipeConfig.MIN_PERCENT, AndroidSwipeConfig.MAX_PERCENT) / 100f)
            .coerceAtMost(HORIZONTAL_MAX_FRAC - HORIZONTAL_MIN_FRAC)
        val half = span / 2f
        var leftFrac = (0.50f - half).coerceAtLeast(HORIZONTAL_MIN_FRAC)
        val rightFrac = (leftFrac + span).coerceAtMost(HORIZONTAL_MAX_FRAC)
        leftFrac = (rightFrac - span).coerceAtLeast(HORIZONTAL_MIN_FRAC)
        val startFrac = if (toLeft) rightFrac else leftFrac
        val endFrac = if (toLeft) leftFrac else rightFrac
        return SwipeTrack(startPx = w * startFrac, endPx = w * endFrac)
    }

    fun timing(distancePercent: Int, noInertia: Boolean, apiLevel: Int): SwipeTiming {
        if (!noInertia) {
            return SwipeTiming(moveDurationMs = FAST_SWIPE_DURATION_MS, settleDurationMs = 0L)
        }
        val clamped = distancePercent.coerceIn(AndroidSwipeConfig.MIN_PERCENT, AndroidSwipeConfig.MAX_PERCENT)
        return if (apiLevel >= 26) {
            val moveMs = (260L + (clamped - AndroidSwipeConfig.MIN_PERCENT) * 2L).coerceIn(260L, 380L)
            SwipeTiming(moveDurationMs = moveMs, settleDurationMs = STEADY_SETTLE_DURATION_MS)
        } else {
            // Android 7.0/7.1 (API 24-25) lacks continuable strokes; slow down the drag so the
            // release velocity stays low and minimizes fling coasting.
            val moveMs = (480L + (clamped - AndroidSwipeConfig.MIN_PERCENT) * 3L).coerceIn(480L, 660L)
            SwipeTiming(moveDurationMs = moveMs, settleDurationMs = 0L)
        }
    }
}

data class AndroidActionSpec(
    val action: AndroidKeyAction = AndroidKeyAction.NONE,
    /** Primary payload: packageName, file URI, URL, fixed text, "x,y" normalized point, or JSON macro steps. */
    val param: String = "",
    /** Human-readable display label for param (e.g., app name or file name). */
    val paramLabel: String = "",
    /** Optional flag (e.g., auto-send Enter after TYPE_TEXT). */
    val sendEnter: Boolean = false,
) {
    val isAssigned: Boolean get() = action != AndroidKeyAction.NONE && action != AndroidKeyAction.PASSTHROUGH

    fun summaryText(): String = when (action) {
        AndroidKeyAction.NONE -> "已拦截（未设动作）"
        AndroidKeyAction.PASSTHROUGH -> "放行原按键"
        AndroidKeyAction.SCROLL_DOWN,
        AndroidKeyAction.SCROLL_UP,
        AndroidKeyAction.SWIPE_LEFT,
        AndroidKeyAction.SWIPE_RIGHT -> {
            if (param.isBlank()) {
                action.label
            } else {
                val cfg = AndroidSwipeConfig.parse(action, param)
                val mode = if (cfg.noInertia) "（稳滑）" else ""
                "${action.shortLabel} ${cfg.distancePercent}%$mode"
            }
        }
        AndroidKeyAction.LAUNCH_APP -> "打开 ${paramLabel.ifBlank { param.ifBlank { "应用" } }}"
        AndroidKeyAction.OPEN_FILE -> "打开 ${paramLabel.ifBlank { "文件" }}"
        AndroidKeyAction.OPEN_URL -> "网页 ${paramLabel.ifBlank { param.take(20) }}"
        AndroidKeyAction.TYPE_TEXT -> "输入「${param.take(12)}」${if (sendEnter) "+回车" else ""}"
        AndroidKeyAction.KEY_COMBO -> {
            val formatted = AndroidKeyComboCatalog.displayLabel(param)
            if (formatted.isNotBlank()) "按键 $formatted" else "模拟键盘快捷键"
        }
        AndroidKeyAction.CLICK_UI_ELEMENT -> paramLabel.ifBlank {
            UiElementSelector.fromJsonOrNull(param)?.friendlySummaryLabel() ?: "点击界面按钮"
        }
        AndroidKeyAction.TAP_POINT -> "点击屏幕 (${param.ifBlank { "0.50,0.50" }})"
        AndroidKeyAction.HOLD_POINT -> {
            val prefix = if (sendEnter) "按/停 " else "按住 "
            prefix + paramLabel.ifBlank { param.ifBlank { "0.90,0.50" } }
        }
        AndroidKeyAction.BOX_NAV_TOGGLE -> "开关框选导航"
        AndroidKeyAction.CURSOR_TOGGLE -> "开关虚拟鼠标"
        AndroidKeyAction.HUD_TOGGLE -> "开关按键速查浮层"
        AndroidKeyAction.NINE_KEY_TOGGLE -> "开关九键输入法"
        AndroidKeyAction.MACRO -> {
            val count = AndroidKeyCatalog.deserializeMacroSteps(param).size
            "动作链（${count} 步）"
        }
        else -> action.label
    }
}

data class AndroidKeyComboPreset(
    val param: String,
    val label: String,
    val description: String,
)

/**
 * Proportional physical keycap entry matching Desktop's 104-key keyboard layout
 * (0.25u grid units: main block 60 cols = 15u, nav/arrows 12 cols = 3u, numpad 16 cols = 4u).
 */
data class AndroidKeyboard104Key(
    val token: String,
    val label: String,
    val topLabel: String = "",
    val row: Int,
    val colStart: Int,
    val colSpan: Int,
    val rowSpan: Int = 1,
    val isModifier: Boolean = false,
    val isAccent: Boolean = false,
)

/**
 * Canonical 104-key keyboard-shortcut catalog for Android `KEY_COMBO` (executed via Root `uinput`
 * hardware keyboard injection, with Accessibility clipboard fallback for Ctrl+C/V/X/A when non-Root).
 *
 * Every token emitted by [parseTokens] and [KEYBOARD_104_KEYS] maps 1-to-1 to
 * `v1/crates/hal-linux/src/evdev_uinput.rs::key_name_to_evdev`.
 */
object AndroidKeyComboCatalog {
    val MODIFIERS: List<Pair<String, String>> = listOf(
        "ctrl" to "Ctrl",
        "alt" to "Alt",
        "shift" to "Shift",
        "meta" to "Win / Meta",
    )

    private val ALL_MODIFIER_ORDER = listOf(
        "ctrl", "alt", "shift", "meta",
        "rctrl", "ralt", "rshift", "rmeta",
    )

    val PRESETS: List<AndroidKeyComboPreset> = listOf(
        AndroidKeyComboPreset("ctrl+w", "Ctrl + W", "三星 DeX / 镜像模式切换"),
        AndroidKeyComboPreset("ctrl+c", "Ctrl + C", "复制（输入框内免授权也可用）"),
        AndroidKeyComboPreset("ctrl+v", "Ctrl + V", "粘贴（输入框内免授权也可用）"),
        AndroidKeyComboPreset("ctrl+x", "Ctrl + X", "剪切（输入框内免授权也可用）"),
        AndroidKeyComboPreset("ctrl+a", "Ctrl + A", "全选（输入框内免授权也可用）"),
        AndroidKeyComboPreset("ctrl+z", "Ctrl + Z", "撤销"),
        AndroidKeyComboPreset("alt+tab", "Alt + Tab", "切换窗口"),
        AndroidKeyComboPreset("meta+d", "Win + D", "返回桌面"),
    )

    /**
     * Complete 104-key standard physical keyboard layout (Main 74 + Nav/Arrows 13 + Numpad 17 = 104),
     * aligned with Desktop `ShortcutRecorder.tsx::buildKeyboard104Specs`.
     */
    val KEYBOARD_104_KEYS: List<AndroidKeyboard104Key> = buildList {
        // Row 0: Esc + F1..F12 + PrtSc / ScrLk / Pause (16 keys)
        add(AndroidKeyboard104Key("esc", "Esc", row = 0, colStart = 0, colSpan = 4, isAccent = true))
        val fGroups = listOf(8 to (1..4), 26 to (5..8), 44 to (9..12))
        for ((startCol, range) in fGroups) {
            range.forEachIndexed { idx, n ->
                add(
                    AndroidKeyboard104Key(
                        token = "f$n",
                        label = "F$n",
                        row = 0,
                        colStart = startCol + idx * 4,
                        colSpan = 4,
                        isAccent = startCol == 26,
                    ),
                )
            }
        }
        add(AndroidKeyboard104Key("print_screen", "PrtSc", row = 0, colStart = 62, colSpan = 4))
        add(AndroidKeyboard104Key("scroll_lock", "ScrLk", row = 0, colStart = 66, colSpan = 4))
        add(AndroidKeyboard104Key("pause", "Pause", row = 0, colStart = 70, colSpan = 4))

        // Row 1: Number row + Backspace + Ins/Home/PgUp + Numpad top (21 keys)
        val numRow = listOf(
            Triple("`", "~", "`"), Triple("1", "!", "1"), Triple("2", "@", "2"),
            Triple("3", "#", "3"), Triple("4", "$", "4"), Triple("5", "%", "5"),
            Triple("6", "^", "6"), Triple("7", "&", "7"), Triple("8", "*", "8"),
            Triple("9", "(", "9"), Triple("0", ")", "0"), Triple("-", "_", "-"),
            Triple("=", "+", "="),
        )
        numRow.forEachIndexed { idx, (tok, top, lbl) ->
            add(AndroidKeyboard104Key(tok, lbl, topLabel = top, row = 1, colStart = idx * 4, colSpan = 4))
        }
        add(AndroidKeyboard104Key("backspace", "⌫ Back", row = 1, colStart = 52, colSpan = 8, isAccent = true))
        add(AndroidKeyboard104Key("insert", "Ins", row = 1, colStart = 62, colSpan = 4))
        add(AndroidKeyboard104Key("home", "Home", row = 1, colStart = 66, colSpan = 4))
        add(AndroidKeyboard104Key("page_up", "PgUp", row = 1, colStart = 70, colSpan = 4))
        add(AndroidKeyboard104Key("num_lock", "Num", row = 1, colStart = 76, colSpan = 4, isAccent = true))
        add(AndroidKeyboard104Key("num_div", "/", row = 1, colStart = 80, colSpan = 4, isAccent = true))
        add(AndroidKeyboard104Key("num_mul", "*", row = 1, colStart = 84, colSpan = 4, isAccent = true))
        add(AndroidKeyboard104Key("num_sub", "-", row = 1, colStart = 88, colSpan = 4, isAccent = true))

        // Row 2: Tab + QWERTY + [ ] \ + Del/End/PgDn + Numpad 7/8/9/+ (21 keys)
        add(AndroidKeyboard104Key("tab", "Tab ⇥", row = 2, colStart = 0, colSpan = 6, isAccent = true))
        listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p").forEachIndexed { idx, ch ->
            add(AndroidKeyboard104Key(ch, ch.uppercase(), row = 2, colStart = 6 + idx * 4, colSpan = 4))
        }
        add(AndroidKeyboard104Key("[", "[", topLabel = "{", row = 2, colStart = 46, colSpan = 4))
        add(AndroidKeyboard104Key("]", "]", topLabel = "}", row = 2, colStart = 50, colSpan = 4))
        add(AndroidKeyboard104Key("\\", "\\", topLabel = "|", row = 2, colStart = 54, colSpan = 6))
        add(AndroidKeyboard104Key("delete", "Del", row = 2, colStart = 62, colSpan = 4))
        add(AndroidKeyboard104Key("end", "End", row = 2, colStart = 66, colSpan = 4))
        add(AndroidKeyboard104Key("page_down", "PgDn", row = 2, colStart = 70, colSpan = 4))
        add(AndroidKeyboard104Key("num_7", "7", row = 2, colStart = 76, colSpan = 4))
        add(AndroidKeyboard104Key("num_8", "8", row = 2, colStart = 80, colSpan = 4))
        add(AndroidKeyboard104Key("num_9", "9", row = 2, colStart = 84, colSpan = 4))
        add(AndroidKeyboard104Key("num_add", "+", row = 2, colStart = 88, colSpan = 4, rowSpan = 2, isAccent = true))

        // Row 3: Caps + ASDFGHJKL + ; ' Enter + Numpad 4/5/6 (16 keys)
        add(AndroidKeyboard104Key("caps_lock", "Caps", row = 3, colStart = 0, colSpan = 7, isAccent = true))
        listOf("a", "s", "d", "f", "g", "h", "j", "k", "l").forEachIndexed { idx, ch ->
            add(AndroidKeyboard104Key(ch, ch.uppercase(), row = 3, colStart = 7 + idx * 4, colSpan = 4))
        }
        add(AndroidKeyboard104Key(";", ";", topLabel = ":", row = 3, colStart = 43, colSpan = 4))
        add(AndroidKeyboard104Key("'", "'", topLabel = "\"", row = 3, colStart = 47, colSpan = 4))
        add(AndroidKeyboard104Key("enter", "↩ Enter", row = 3, colStart = 51, colSpan = 9, isAccent = true))
        add(AndroidKeyboard104Key("num_4", "4", row = 3, colStart = 76, colSpan = 4))
        add(AndroidKeyboard104Key("num_5", "5", row = 3, colStart = 80, colSpan = 4))
        add(AndroidKeyboard104Key("num_6", "6", row = 3, colStart = 84, colSpan = 4))

        // Row 4: Shift + ZXCVBNM + , . / + RShift + Up + Numpad 1/2/3/Enter (17 keys)
        add(AndroidKeyboard104Key("shift", "Shift", row = 4, colStart = 0, colSpan = 9, isModifier = true, isAccent = true))
        listOf("z", "x", "c", "v", "b", "n", "m").forEachIndexed { idx, ch ->
            add(AndroidKeyboard104Key(ch, ch.uppercase(), row = 4, colStart = 9 + idx * 4, colSpan = 4))
        }
        add(AndroidKeyboard104Key(",", ",", topLabel = "<", row = 4, colStart = 37, colSpan = 4))
        add(AndroidKeyboard104Key(".", ".", topLabel = ">", row = 4, colStart = 41, colSpan = 4))
        add(AndroidKeyboard104Key("/", "/", topLabel = "?", row = 4, colStart = 45, colSpan = 4))
        add(AndroidKeyboard104Key("rshift", "Shift", row = 4, colStart = 49, colSpan = 11, isModifier = true, isAccent = true))
        add(AndroidKeyboard104Key("up", "↑", row = 4, colStart = 66, colSpan = 4, isAccent = true))
        add(AndroidKeyboard104Key("num_1", "1", row = 4, colStart = 76, colSpan = 4))
        add(AndroidKeyboard104Key("num_2", "2", row = 4, colStart = 80, colSpan = 4))
        add(AndroidKeyboard104Key("num_3", "3", row = 4, colStart = 84, colSpan = 4))
        add(AndroidKeyboard104Key("num_enter", "Enter", row = 4, colStart = 88, colSpan = 4, rowSpan = 2, isAccent = true))

        // Row 5: Ctrl/Win/Alt/Space/RAlt/RWin/Menu/RCtrl + Left/Down/Right + Numpad 0/. (13 keys)
        add(AndroidKeyboard104Key("ctrl", "Ctrl", row = 5, colStart = 0, colSpan = 5, isModifier = true, isAccent = true))
        add(AndroidKeyboard104Key("meta", "Win", row = 5, colStart = 5, colSpan = 5, isModifier = true, isAccent = true))
        add(AndroidKeyboard104Key("alt", "Alt", row = 5, colStart = 10, colSpan = 5, isModifier = true, isAccent = true))
        add(AndroidKeyboard104Key("space", "Space", row = 5, colStart = 15, colSpan = 25))
        add(AndroidKeyboard104Key("ralt", "Alt", row = 5, colStart = 40, colSpan = 5, isModifier = true, isAccent = true))
        add(AndroidKeyboard104Key("rmeta", "Win", row = 5, colStart = 45, colSpan = 5, isModifier = true, isAccent = true))
        add(AndroidKeyboard104Key("menu", "Menu", row = 5, colStart = 50, colSpan = 5, isAccent = true))
        add(AndroidKeyboard104Key("rctrl", "Ctrl", row = 5, colStart = 55, colSpan = 5, isModifier = true, isAccent = true))
        add(AndroidKeyboard104Key("left", "←", row = 5, colStart = 62, colSpan = 4, isAccent = true))
        add(AndroidKeyboard104Key("down", "↓", row = 5, colStart = 66, colSpan = 4, isAccent = true))
        add(AndroidKeyboard104Key("right", "→", row = 5, colStart = 70, colSpan = 4, isAccent = true))
        add(AndroidKeyboard104Key("num_0", "0", row = 5, colStart = 76, colSpan = 8))
        add(AndroidKeyboard104Key("num_dec", ".", row = 5, colStart = 84, colSpan = 4))
    }

    private val KEYBOARD_104_TOKEN_ORDER: List<String> = KEYBOARD_104_KEYS.map { it.token }

    private val VALID_NON_MODIFIER_KEYS: Set<String> = buildSet {
        for (c in 'a'..'z') add(c.toString())
        for (d in '0'..'9') add(d.toString())
        for (n in 1..24) add("f$n")
        for (d in 0..9) add("num_$d")
        addAll(
            listOf(
                "-", "=", "[", "]", ";", "'", "`", "\\", ",", ".", "/",
                "esc", "backspace", "tab", "enter", "space", "caps_lock",
                "home", "up", "page_up", "left", "right", "end", "down", "page_down",
                "insert", "delete", "print_screen", "scroll_lock", "pause", "menu",
                "num_lock", "num_div", "num_mul", "num_sub", "num_add", "num_enter", "num_dec",
                "mute", "volume_down", "volume_up", "back", "forward",
                "next_track", "play_pause", "previous_track",
            ),
        )
    }

    private fun canonicalizeToken(raw: String): String? {
        val lower = raw.trim().lowercase()
        if (lower.isEmpty()) return null
        val mapped = when (lower) {
            "ctrl", "control", "lctrl" -> "ctrl"
            "rctrl" -> "rctrl"
            "alt", "option", "lalt" -> "alt"
            "ralt" -> "ralt"
            "shift", "lshift" -> "shift"
            "rshift" -> "rshift"
            "meta", "win", "cmd", "super", "lmeta", "lcmd" -> "meta"
            "rmeta", "rcmd", "rwin" -> "rmeta"
            "escape" -> "esc"
            "return" -> "enter"
            "del" -> "delete"
            "pageup", "pgup" -> "page_up"
            "pagedown", "pgdn" -> "page_down"
            "printscreen", "print", "prtsc" -> "print_screen"
            "scrolllock", "scrlk" -> "scroll_lock"
            "capslock", "caps" -> "caps_lock"
            "minus" -> "-"
            "equal" -> "="
            "comma" -> ","
            "period" -> "."
            "slash" -> "/"
            "backslash" -> "\\"
            "semicolon" -> ";"
            "quote" -> "'"
            "grave" -> "`"
            "leftbracket" -> "["
            "rightbracket" -> "]"
            else -> lower
        }
        return if (mapped in ALL_MODIFIER_ORDER || mapped in VALID_NON_MODIFIER_KEYS) mapped else null
    }

    /**
     * Orders an arbitrary set of picked keys with modifiers first (pressed first, released last),
     * followed by main keys in physical 104-key keyboard order.
     */
    fun orderSelectedKeys(tokens: Iterable<String>): List<String> {
        val unique = LinkedHashSet<String>()
        for (raw in tokens) {
            canonicalizeToken(raw)?.let { unique.add(it) }
        }
        if (unique.isEmpty()) return emptyList()
        val ordered = ArrayList<String>(unique.size)
        for (mod in ALL_MODIFIER_ORDER) {
            if (unique.remove(mod)) ordered.add(mod)
        }
        for (tok in KEYBOARD_104_TOKEN_ORDER) {
            if (unique.remove(tok)) ordered.add(tok)
        }
        ordered.addAll(unique)
        return ordered
    }

    fun parseTokens(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return orderSelectedKeys(raw.split('+', ' ', '\t', '\n', '\r'))
    }

    fun normalize(raw: String): String = parseTokens(raw).joinToString("+")

    fun buildCombo(modifiers: Set<String>, mainKey: String): String {
        val list = ArrayList<String>(modifiers.size + 1)
        list.addAll(modifiers)
        if (mainKey.isNotBlank()) list.add(mainKey)
        return orderSelectedKeys(list).joinToString("+")
    }

    fun displayToken(token: String): String = when (token) {
        "ctrl" -> "Ctrl"
        "rctrl" -> "右 Ctrl"
        "alt" -> "Alt"
        "ralt" -> "右 Alt"
        "shift" -> "Shift"
        "rshift" -> "右 Shift"
        "meta" -> "Win"
        "rmeta" -> "右 Win"
        "esc" -> "Esc"
        "tab" -> "Tab"
        "enter" -> "Enter"
        "space" -> "Space"
        "backspace" -> "Backspace"
        "caps_lock" -> "CapsLock"
        "delete" -> "Delete"
        "insert" -> "Insert"
        "home" -> "Home"
        "end" -> "End"
        "page_up" -> "PgUp"
        "page_down" -> "PgDn"
        "print_screen" -> "PrtSc"
        "scroll_lock" -> "ScrLk"
        "pause" -> "Pause"
        "menu" -> "Menu"
        "num_lock" -> "NumLk"
        "num_div" -> "小键盘 /"
        "num_mul" -> "小键盘 *"
        "num_sub" -> "小键盘 -"
        "num_add" -> "小键盘 +"
        "num_enter" -> "小键盘 Enter"
        "num_dec" -> "小键盘 ."
        "up" -> "↑"
        "down" -> "↓"
        "left" -> "←"
        "right" -> "→"
        else -> if (token.startsWith("num_") && token.length == 5) {
            "小键盘 ${token.last()}"
        } else {
            token.uppercase()
        }
    }

    fun displayLabel(raw: String): String {
        val tokens = parseTokens(raw)
        if (tokens.isEmpty()) return ""
        return tokens.joinToString(" + ") { displayToken(it) }
    }

    fun nonRootClipboardFallback(tokens: List<String>): String? = when (tokens) {
        listOf("ctrl", "c"), listOf("rctrl", "c") -> "copy"
        listOf("ctrl", "v"), listOf("rctrl", "v") -> "paste"
        listOf("ctrl", "x"), listOf("rctrl", "x") -> "cut"
        listOf("ctrl", "a"), listOf("rctrl", "a") -> "select_all"
        else -> null
    }
}

data class AndroidHoldPointPreset(
    val label: String,
    val param: String,
    val toggleMode: Boolean,
)

/**
 * Policy & presets for `HOLD_POINT` (Issue #23: Douyin / video 2x edge-hold + Doubao voice hold).
 *
 * - Physical hold-and-release (`SINGLE` + `sendEnter == false`): holds screen point while the
 *   remote button stays physically down; exclusively owns the button because raw down/up edges
 *   control press/release directly.
 * - Toggle-hold (`sendEnter == true`, or ANY `DOUBLE` / `LONG_PRESS` slot): triggers continuous
 *   hold at the chosen screen coordinate and keeps holding until the user presses the key again,
 *   coexisting cleanly with the button's other gesture slots.
 */
object AndroidHoldPointPolicy {
    val PRESET_RIGHT_EDGE_2X = AndroidHoldPointPreset("右边缘2倍速", "0.90,0.50", toggleMode = true)
    val PRESET_LEFT_EDGE_2X = AndroidHoldPointPreset("左边缘2倍速", "0.10,0.50", toggleMode = true)
    val PRESET_DOUBAO_VOICE = AndroidHoldPointPreset("豆包九键空格", "0.50,0.93", toggleMode = false)

    val ALL_PRESETS: List<AndroidHoldPointPreset> = listOf(
        PRESET_RIGHT_EDGE_2X,
        PRESET_LEFT_EDGE_2X,
        PRESET_DOUBAO_VOICE,
    )

    fun isPhysicalSingleHold(singleSpec: AndroidActionSpec): Boolean =
        singleSpec.action == AndroidKeyAction.HOLD_POINT && !singleSpec.sendEnter

    fun usesToggleHold(slot: AndroidGestureSlot, spec: AndroidActionSpec): Boolean =
        spec.action == AndroidKeyAction.HOLD_POINT &&
            (slot != AndroidGestureSlot.SINGLE || spec.sendEnter)

    fun defaultSpecForSlot(slot: AndroidGestureSlot): AndroidActionSpec {
        val preset = if (slot == AndroidGestureSlot.SINGLE) PRESET_DOUBAO_VOICE else PRESET_RIGHT_EDGE_2X
        return AndroidActionSpec(
            action = AndroidKeyAction.HOLD_POINT,
            param = preset.param,
            paramLabel = preset.label,
            sendEnter = preset.toggleMode,
        )
    }

    fun parseNormalizedPoint(param: String, defaultX: Float = 0.90f, defaultY: Float = 0.50f): Pair<Float, Float> {
        val parts = param.split(",")
        val nx = (parts.getOrNull(0)?.trim()?.toFloatOrNull() ?: defaultX).coerceIn(0.02f, 0.98f)
        val ny = (parts.getOrNull(1)?.trim()?.toFloatOrNull() ?: defaultY).coerceIn(0.02f, 0.98f)
        return nx to ny
    }
}

data class AndroidKeyBinding(
    val id: String = UUID.randomUUID().toString(),
    /** Android `KeyEvent.KEYCODE_*` (>0 for standard keys, 0 for vendor/unmapped keys like YouTube/Netflix). */
    val keyCode: Int,
    /** Hardware Linux evdev `KeyEvent.scanCode` — distinguishes vendor keys whose `keyCode` is 0! */
    val scanCode: Int = 0,
    /** Canonical trigger (`hid:7:82`, `scan:190`, `android:24`, etc.). */
    val trigger: String,
    /** Plain-language key label shown in UI. */
    val keyName: String,
    val single: AndroidActionSpec = AndroidActionSpec(),
    val doubleTap: AndroidActionSpec = AndroidActionSpec(),
    val longPress: AndroidActionSpec = AndroidActionSpec(),
    /** Normalized hotspot position on the remote photograph (0..1), null if learned without photo. */
    val posX: Float? = null,
    val posY: Float? = null,
) {
    val hasAnyAction: Boolean
        get() = single.isAssigned || doubleTap.isAssigned || longPress.isAssigned

    fun specFor(slot: AndroidGestureSlot): AndroidActionSpec = when (slot) {
        AndroidGestureSlot.SINGLE -> single
        AndroidGestureSlot.DOUBLE -> doubleTap
        AndroidGestureSlot.LONG_PRESS -> longPress
    }

    fun withSpec(slot: AndroidGestureSlot, spec: AndroidActionSpec): AndroidKeyBinding = when (slot) {
        AndroidGestureSlot.SINGLE -> copy(single = spec)
        AndroidGestureSlot.DOUBLE -> copy(doubleTap = spec)
        AndroidGestureSlot.LONG_PRESS -> copy(longPress = spec)
    }

    fun matchesKey(kc: Int, sc: Int, trig: String = ""): Boolean {
        if (sc > 0 && scanCode > 0 && kc == 0 && keyCode == 0) {
            return scanCode == sc
        }
        if (sc > 0 && scanCode > 0 && kc == keyCode) {
            return scanCode == sc
        }
        // Root evdev reports hardware Linux scanCode (`kc == 0, sc > 0`): match bindings learned
        // via non-Root Accessibility (`keyCode > 0, scanCode == sc`) seamlessly without re-learning.
        if (kc == 0 && sc > 0 && scanCode > 0 && scanCode == sc) {
            return true
        }
        if (kc > 0 && keyCode > 0 && kc == keyCode) {
            return true
        }
        if (trig.isNotBlank() && trigger.isNotBlank() && trig == trigger) {
            return true
        }
        if (trig.startsWith("ev:") && trigger == "scan:${trig.removePrefix("ev:")}") {
            return true
        }
        if (trigger.startsWith("ev:") && trig == "scan:${trigger.removePrefix("ev:")}") {
            return true
        }
        return false
    }
}

data class AndroidLayerOverride(
    val single: AndroidActionSpec? = null,
    val doubleTap: AndroidActionSpec? = null,
    val longPress: AndroidActionSpec? = null,
) {
    val isEmpty: Boolean get() = single == null && doubleTap == null && longPress == null

    fun specFor(slot: AndroidGestureSlot): AndroidActionSpec? = when (slot) {
        AndroidGestureSlot.SINGLE -> single
        AndroidGestureSlot.DOUBLE -> doubleTap
        AndroidGestureSlot.LONG_PRESS -> longPress
    }

    fun withSpec(slot: AndroidGestureSlot, spec: AndroidActionSpec?): AndroidLayerOverride = when (slot) {
        AndroidGestureSlot.SINGLE -> copy(single = spec)
        AndroidGestureSlot.DOUBLE -> copy(doubleTap = spec)
        AndroidGestureSlot.LONG_PRESS -> copy(longPress = spec)
    }
}

data class AndroidAppLayer(
    val id: String = UUID.randomUUID().toString(),
    val packageName: String,
    val appName: String,
    val enabled: Boolean = true,
    /**
     * When true, 10RemoteHub temporarily pauses key interception and remapping whenever this app
     * is in the foreground, passing every remote key straight through to the app (ideal for TV /
     * remote-native apps like MyDouyin, Kodi, games).
     */
    val passthrough: Boolean = false,
    /** Keyed by `AndroidKeyBinding.id`. */
    val overrides: Map<String, AndroidLayerOverride> = emptyMap(),
)

/**
 * Pure, testable deep-copy helper for duplicating one App Layer's key overrides into another App
 * Layer (like cloning a worksheet tab in Excel), guaranteeing independence and pruning dangling
 * binding references.
 */
object AndroidAppLayerCopier {
    fun copyOverrides(
        source: AndroidAppLayer,
        validBindingIds: Set<String>? = null,
    ): Map<String, AndroidLayerOverride> {
        val out = LinkedHashMap<String, AndroidLayerOverride>(source.overrides.size)
        for ((bindingId, ov) in source.overrides) {
            if (validBindingIds != null && bindingId !in validBindingIds) continue
            if (ov.isEmpty) continue
            out[bindingId] = AndroidLayerOverride(
                single = ov.single?.copy(),
                doubleTap = ov.doubleTap?.copy(),
                longPress = ov.longPress?.copy(),
            )
        }
        return out
    }

    /**
     * Applies creating or copying an app layer onto [remote].
     * Returns `(updatedRemote, targetLayer, copiedCount, existedBefore)`.
     */
    data class ApplyResult(
        val remote: AndroidRemoteProfile,
        val targetLayer: AndroidAppLayer,
        val copiedCount: Int,
        val existedBefore: Boolean,
        val sourceLayerName: String? = null,
    )

    fun upsertLayer(
        remote: AndroidRemoteProfile,
        packageName: String,
        appName: String,
        enabled: Boolean = true,
        passthrough: Boolean? = null,
        copyFromLayerId: String? = null,
        overwriteExisting: Boolean = false,
    ): ApplyResult {
        val pkg = packageName.trim()
        val cleanName = appName.trim().ifEmpty { pkg }
        val existing = remote.appLayers.firstOrNull { it.packageName == pkg }
        val validIds = remote.bindings.map { it.id }.toSet()
        val sourceLayer = copyFromLayerId
            ?.takeIf { it.isNotBlank() }
            ?.let { sid -> remote.appLayers.firstOrNull { it.id == sid } }
            ?.takeIf { existing == null || it.id != existing.id }
        val clonedOverrides = if (sourceLayer != null) {
            copyOverrides(sourceLayer, validBindingIds = if (validIds.isEmpty()) null else validIds)
        } else {
            emptyMap()
        }

        if (existing != null) {
            if (!overwriteExisting || sourceLayer == null) {
                val updated = existing.copy(
                    appName = cleanName.ifEmpty { existing.appName },
                    enabled = enabled,
                    passthrough = passthrough ?: existing.passthrough,
                )
                val nextLayers = remote.appLayers.map { if (it.id == existing.id) updated else it }
                return ApplyResult(
                    remote = remote.copy(appLayers = nextLayers),
                    targetLayer = updated,
                    copiedCount = 0,
                    existedBefore = true,
                    sourceLayerName = null,
                )
            }
            val updated = existing.copy(
                appName = cleanName.ifEmpty { existing.appName },
                enabled = enabled,
                passthrough = passthrough ?: sourceLayer.passthrough,
                overrides = clonedOverrides,
            )
            val nextLayers = remote.appLayers.map { if (it.id == existing.id) updated else it }
            return ApplyResult(
                remote = remote.copy(appLayers = nextLayers),
                targetLayer = updated,
                copiedCount = clonedOverrides.size,
                existedBefore = true,
                sourceLayerName = sourceLayer.appName,
            )
        }

        val created = AndroidAppLayer(
            packageName = pkg,
            appName = cleanName,
            enabled = enabled,
            passthrough = passthrough ?: sourceLayer?.passthrough ?: false,
            overrides = clonedOverrides,
        )
        return ApplyResult(
            remote = remote.copy(appLayers = remote.appLayers + created),
            targetLayer = created,
            copiedCount = clonedOverrides.size,
            existedBefore = false,
            sourceLayerName = sourceLayer?.appName,
        )
    }
}

data class AndroidRemoteProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    /** "bluetooth" or "usb" */
    val transport: String = "bluetooth",
    val deviceName: String = "",
    val deviceAddress: String = "",
    val photoPath: String? = null,
    val bindings: List<AndroidKeyBinding> = emptyList(),
    val appLayers: List<AndroidAppLayer> = emptyList(),
    val appLayersEnabled: Boolean = true,
)

data class InstalledAppInfo(
    val packageName: String,
    val label: String,
)

object AndroidKeyCatalog {
    fun makeTrigger(keyCode: Int, scanCode: Int): String {
        if (keyCode == 0 && scanCode > 0) {
            return "scan:$scanCode"
        }
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> "hid:7:82"
            KeyEvent.KEYCODE_DPAD_DOWN -> "hid:7:81"
            KeyEvent.KEYCODE_DPAD_LEFT -> "hid:7:80"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "hid:7:79"
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> "hid:7:40"
            KeyEvent.KEYCODE_BACK -> "hid:12:548"
            KeyEvent.KEYCODE_FORWARD -> "hid:12:549"
            KeyEvent.KEYCODE_HOME -> "hid:12:547"
            KeyEvent.KEYCODE_MENU -> "hid:12:64"
            KeyEvent.KEYCODE_VOLUME_UP -> "hid:12:233"
            KeyEvent.KEYCODE_VOLUME_DOWN -> "hid:12:234"
            KeyEvent.KEYCODE_VOLUME_MUTE -> "hid:12:226"
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> "hid:12:205"
            KeyEvent.KEYCODE_MEDIA_NEXT -> "hid:12:181"
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> "hid:12:182"
            KeyEvent.KEYCODE_PAGE_UP -> "hid:7:75"
            KeyEvent.KEYCODE_PAGE_DOWN -> "hid:7:78"
            KeyEvent.KEYCODE_CHANNEL_UP -> "hid:12:156"
            KeyEvent.KEYCODE_CHANNEL_DOWN -> "hid:12:157"
            KeyEvent.KEYCODE_ESCAPE -> "hid:7:41"
            KeyEvent.KEYCODE_TV_INPUT -> "hid:12:192"
            KeyEvent.KEYCODE_ASSIST, KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_SEARCH -> "atv:voice"
            else -> if (scanCode > 0) "android:$keyCode:$scanCode" else "android:$keyCode"
        }
    }

    fun keyCodeToTrigger(keyCode: Int): String = makeTrigger(keyCode, 0)

    fun friendlyKeyName(keyCode: Int, scanCode: Int = 0, trigger: String = ""): String = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP -> "方向上"
        KeyEvent.KEYCODE_DPAD_DOWN -> "方向下"
        KeyEvent.KEYCODE_DPAD_LEFT -> "方向左"
        KeyEvent.KEYCODE_DPAD_RIGHT -> "方向右"
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> "确认 / OK"
        KeyEvent.KEYCODE_BACK -> "返回键"
        KeyEvent.KEYCODE_HOME -> "主页键"
        KeyEvent.KEYCODE_MENU -> "菜单键"
        KeyEvent.KEYCODE_VOLUME_UP -> "音量 +"
        KeyEvent.KEYCODE_VOLUME_DOWN -> "音量 −"
        KeyEvent.KEYCODE_VOLUME_MUTE -> "静音键"
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> "播放 / 暂停"
        KeyEvent.KEYCODE_MEDIA_NEXT -> "下一首"
        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> "上一首"
        KeyEvent.KEYCODE_PAGE_UP -> "上翻页"
        KeyEvent.KEYCODE_PAGE_DOWN -> "下翻页"
        KeyEvent.KEYCODE_CHANNEL_UP -> "频道 +"
        KeyEvent.KEYCODE_CHANNEL_DOWN -> "频道 −"
        KeyEvent.KEYCODE_ESCAPE -> "退出 / ESC"
        KeyEvent.KEYCODE_TV_INPUT -> "信号源键"
        KeyEvent.KEYCODE_ASSIST, KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_SEARCH -> "语音键"
        KeyEvent.KEYCODE_BUTTON_1 -> "专属键 1"
        KeyEvent.KEYCODE_BUTTON_2 -> "专属键 2"
        KeyEvent.KEYCODE_BUTTON_3 -> "专属键 3"
        KeyEvent.KEYCODE_BUTTON_4 -> "专属键 4"
        KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_NUMPAD_0 -> "数字 0"
        KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_NUMPAD_1 -> "数字 1"
        KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_NUMPAD_2 -> "数字 2"
        KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_NUMPAD_3 -> "数字 3"
        KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_NUMPAD_4 -> "数字 4"
        KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_NUMPAD_5 -> "数字 5"
        KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_NUMPAD_6 -> "数字 6"
        KeyEvent.KEYCODE_7, KeyEvent.KEYCODE_NUMPAD_7 -> "数字 7"
        KeyEvent.KEYCODE_8, KeyEvent.KEYCODE_NUMPAD_8 -> "数字 8"
        KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_NUMPAD_9 -> "数字 9"
        KeyEvent.KEYCODE_STAR -> "* 键"
        KeyEvent.KEYCODE_POUND -> "# 键"
        KeyEvent.KEYCODE_DEL -> "删除键"
        else -> when (trigger) {
            "hid:7:82", "hid:12:66" -> "方向上"
            "hid:7:81", "hid:12:67" -> "方向下"
            "hid:7:80", "hid:12:68" -> "方向左"
            "hid:7:79", "hid:12:69" -> "方向右"
            "hid:7:40", "hid:12:65" -> "确认 / OK"
            "hid:12:548", "hid:7:41" -> "返回键"
            "hid:12:547", "hid:7:74" -> "主页键"
            "hid:12:64", "hid:7:101" -> "菜单键"
            "hid:12:233" -> "音量 +"
            "hid:12:234" -> "音量 −"
            "hid:12:226" -> "静音键"
            "hid:12:205" -> "播放 / 暂停"
            "hid:12:181" -> "下一首"
            "hid:12:182" -> "上一首"
            "hid:12:48" -> "电源键"
            "hid:12:156" -> "频道 +"
            "hid:12:157" -> "频道 −"
            "hid:12:545" -> "语音 / 搜索键"
            "hid:7:42" -> "删除键"
            "hid:7:43" -> "Tab 键"
            "hid:7:44" -> "空格键"
            "hid:7:75" -> "上翻页"
            "hid:7:78" -> "下翻页"
            "hid:7:62", "atv:voice" -> "语音键"
            "hid:7:204" -> "# 键"
            "hid:7:85" -> "* 键"
            "hid:7:30" -> "数字 1"
            "hid:7:31" -> "数字 2"
            "hid:7:32" -> "数字 3"
            "hid:7:33" -> "数字 4"
            "hid:7:34" -> "数字 5"
            "hid:7:35" -> "数字 6"
            "hid:7:36" -> "数字 7"
            "hid:7:37" -> "数字 8"
            "hid:7:38" -> "数字 9"
            "hid:7:39" -> "数字 0"
            else -> when {
                keyCode == 0 && scanCode > 0 -> "专属按键 #$scanCode"
                trigger.startsWith("ev:") -> "专属按键 #${trigger.removePrefix("ev:")}"
                trigger.startsWith("scan:") -> "专属按键 #${trigger.removePrefix("scan:")}"
                keyCode > 0 -> "按键 #$keyCode"
                else -> trigger.ifBlank { "未知按键" }
            }
        }
    }

    fun serializeMacroSteps(steps: List<AndroidMacroStep>): String {
        val arr = JSONArray()
        steps.forEach { s ->
            arr.put(
                JSONObject()
                    .put("action", s.action.id)
                    .put("param", s.param)
                    .put("delayMs", s.delayMs),
            )
        }
        return arr.toString()
    }

    fun deserializeMacroSteps(raw: String): List<AndroidMacroStep> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                AndroidMacroStep(
                    action = AndroidKeyAction.fromId(o.optString("action", "none")),
                    param = o.optString("param", ""),
                    delayMs = o.optInt("delayMs", 180).coerceIn(0, 5000),
                )
            }.filter { it.action != AndroidKeyAction.NONE && it.action != AndroidKeyAction.MACRO }
        }.getOrDefault(emptyList())
    }

    private fun specToJson(spec: AndroidActionSpec): JSONObject = JSONObject()
        .put("action", spec.action.id)
        .put("param", spec.param)
        .put("paramLabel", spec.paramLabel)
        .put("sendEnter", spec.sendEnter)

    private fun jsonToSpec(obj: JSONObject?): AndroidActionSpec {
        if (obj == null) return AndroidActionSpec()
        return AndroidActionSpec(
            action = AndroidKeyAction.fromId(obj.optString("action", "none")),
            param = obj.optString("param", ""),
            paramLabel = obj.optString("paramLabel", ""),
            sendEnter = obj.optBoolean("sendEnter", false),
        )
    }

    fun serializeRemotes(remotes: List<AndroidRemoteProfile>): String {
        val arr = JSONArray()
        remotes.forEach { remote ->
            val bArr = JSONArray()
            remote.bindings.forEach { b ->
                val obj = JSONObject()
                    .put("id", b.id)
                    .put("keyCode", b.keyCode)
                    .put("scanCode", b.scanCode)
                    .put("trigger", b.trigger)
                    .put("keyName", b.keyName)
                    .put("single", specToJson(b.single))
                    .put("doubleTap", specToJson(b.doubleTap))
                    .put("longPress", specToJson(b.longPress))
                if (b.posX != null && b.posY != null) {
                    obj.put("posX", b.posX.toDouble())
                    obj.put("posY", b.posY.toDouble())
                }
                bArr.put(obj)
            }
            val lArr = JSONArray()
            remote.appLayers.forEach { layer ->
                val ovObj = JSONObject()
                layer.overrides.forEach { (bindingId, ov) ->
                    val o = JSONObject()
                    ov.single?.let { o.put("single", specToJson(it)) }
                    ov.doubleTap?.let { o.put("doubleTap", specToJson(it)) }
                    ov.longPress?.let { o.put("longPress", specToJson(it)) }
                    ovObj.put(bindingId, o)
                }
                lArr.put(
                    JSONObject()
                        .put("id", layer.id)
                        .put("packageName", layer.packageName)
                        .put("appName", layer.appName)
                        .put("enabled", layer.enabled)
                        .put("passthrough", layer.passthrough)
                        .put("overrides", ovObj),
                )
            }
            arr.put(
                JSONObject()
                    .put("id", remote.id)
                    .put("name", remote.name)
                    .put("transport", remote.transport)
                    .put("deviceName", remote.deviceName)
                    .put("deviceAddress", remote.deviceAddress)
                    .put("photoPath", remote.photoPath ?: JSONObject.NULL)
                    .put("bindings", bArr)
                    .put("appLayers", lArr)
                    .put("appLayersEnabled", remote.appLayersEnabled),
            )
        }
        return arr.toString()
    }

    fun deserializeRemotes(raw: String): List<AndroidRemoteProfile> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val ro = arr.getJSONObject(i)
                val bArr = ro.optJSONArray("bindings") ?: JSONArray()
                val bindings = List(bArr.length()) { j ->
                    val o = bArr.getJSONObject(j)
                    val kc = o.optInt("keyCode", 0)
                    val sc = o.optInt("scanCode", 0)
                    val trig = o.optString("trigger", makeTrigger(kc, sc))
                    val px = if (o.has("posX") && !o.isNull("posX")) o.optDouble("posX").toFloat() else null
                    val py = if (o.has("posY") && !o.isNull("posY")) o.optDouble("posY").toFloat() else null
                    // Backward compatible with earlier single-action schema
                    val singleSpec = if (o.has("single")) {
                        jsonToSpec(o.optJSONObject("single"))
                    } else {
                        AndroidActionSpec(
                            action = AndroidKeyAction.fromId(o.optString("action", "none")),
                            param = o.optString("param", ""),
                        )
                    }
                    AndroidKeyBinding(
                        id = o.optString("id", UUID.randomUUID().toString()).ifBlank { UUID.randomUUID().toString() },
                        keyCode = kc,
                        scanCode = sc,
                        trigger = trig,
                        keyName = o.optString("keyName", friendlyKeyName(kc, sc, trig)),
                        single = singleSpec,
                        doubleTap = jsonToSpec(o.optJSONObject("doubleTap")),
                        longPress = jsonToSpec(o.optJSONObject("longPress")),
                        posX = px,
                        posY = py,
                    )
                }
                val lArr = ro.optJSONArray("appLayers") ?: JSONArray()
                val layers = List(lArr.length()) { k ->
                    val lo = lArr.getJSONObject(k)
                    val ovJson = lo.optJSONObject("overrides") ?: JSONObject()
                    val ovMap = mutableMapOf<String, AndroidLayerOverride>()
                    val keys = ovJson.keys()
                    while (keys.hasNext()) {
                        val bId = keys.next()
                        val item = ovJson.optJSONObject(bId) ?: continue
                        ovMap[bId] = AndroidLayerOverride(
                            single = if (item.has("single")) jsonToSpec(item.optJSONObject("single")) else null,
                            doubleTap = if (item.has("doubleTap")) jsonToSpec(item.optJSONObject("doubleTap")) else null,
                            longPress = if (item.has("longPress")) jsonToSpec(item.optJSONObject("longPress")) else null,
                        )
                    }
                    AndroidAppLayer(
                        id = lo.optString("id", UUID.randomUUID().toString()).ifBlank { UUID.randomUUID().toString() },
                        packageName = lo.optString("packageName", ""),
                        appName = lo.optString("appName", ""),
                        enabled = lo.optBoolean("enabled", true),
                        passthrough = lo.optBoolean("passthrough", false),
                        overrides = ovMap,
                    )
                }
                val photoRaw = if (ro.has("photoPath") && !ro.isNull("photoPath")) {
                    ro.optString("photoPath", "").ifBlank { null }
                } else {
                    null
                }
                AndroidRemoteProfile(
                    id = ro.optString("id", UUID.randomUUID().toString()).ifBlank { UUID.randomUUID().toString() },
                    name = ro.optString("name", "我的遥控器").ifBlank { "我的遥控器" },
                    transport = ro.optString("transport", "bluetooth").ifBlank { "bluetooth" },
                    deviceName = ro.optString("deviceName", ""),
                    deviceAddress = ro.optString("deviceAddress", ""),
                    photoPath = photoRaw,
                    bindings = bindings,
                    appLayers = layers,
                    appLayersEnabled = ro.optBoolean("appLayersEnabled", true),
                )
            }
        }.getOrDefault(emptyList())
    }
}

/**
 * Copies, EXIF-rotates, crops, and downscales remote photographs into app-private storage.
 */
object AndroidRemotePhotoStore {
    private const val MAX_DIM_PX = 1600

    fun createTempCaptureUri(context: Context): Pair<Uri, File> {
        val dir = File(context.cacheDir, "captures").apply { mkdirs() }
        val file = File(dir, "capture_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return uri to file
    }

    fun importPhotoUri(context: Context, uri: Uri, remoteId: String): String? = runCatching {
        val resolver = context.contentResolver
        val orientation = resolver.openInputStream(uri)?.use { stream ->
            runCatching {
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) return null

        var sample = 1
        while (maxOf(rawW / sample, rawH / sample) > MAX_DIM_PX * 2) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, decodeOpts)
        } ?: return null

        val oriented = applyExifOrientation(decoded, orientation)
        val finalBmp = scaleDownIfNeeded(oriented, MAX_DIM_PX)
        val outDir = File(context.filesDir, "remotes").apply { mkdirs() }
        val keepPng = finalBmp.hasAlpha()
        val ext = if (keepPng) "png" else "jpg"
        val outFile = File(outDir, "remote_${remoteId}_${System.currentTimeMillis()}.$ext")
        FileOutputStream(outFile).use { fos ->
            if (keepPng) {
                finalBmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
            } else {
                finalBmp.compress(Bitmap.CompressFormat.JPEG, 92, fos)
            }
        }
        if (finalBmp !== oriented) finalBmp.recycle()
        if (oriented !== decoded) oriented.recycle()
        decoded.recycle()
        outFile.absolutePath
    }.getOrNull()

    /**
     * Crops an existing saved remote photo using normalized rect `[left, top, right, bottom]` in `0..1`.
     * Returns the path to the new cropped JPEG file.
     */
    fun cropPhoto(
        context: Context,
        sourcePath: String,
        remoteId: String,
        leftNorm: Float,
        topNorm: Float,
        rightNorm: Float,
        bottomNorm: Float,
    ): String? = runCatching {
        val src = BitmapFactory.decodeFile(sourcePath) ?: return null
        val l = (leftNorm.coerceIn(0f, 0.9f) * src.width).toInt()
        val t = (topNorm.coerceIn(0f, 0.9f) * src.height).toInt()
        val r = (rightNorm.coerceIn(l.toFloat() / src.width + 0.08f, 1f) * src.width).toInt()
        val b = (bottomNorm.coerceIn(t.toFloat() / src.height + 0.08f, 1f) * src.height).toInt()
        val cropW = (r - l).coerceAtLeast(32).coerceAtMost(src.width - l)
        val cropH = (b - t).coerceAtLeast(32).coerceAtMost(src.height - t)
        val cropped = Bitmap.createBitmap(src, l, t, cropW, cropH)
        val finalBmp = scaleDownIfNeeded(cropped, MAX_DIM_PX)
        val outDir = File(context.filesDir, "remotes").apply { mkdirs() }
        val keepPng = finalBmp.hasAlpha() || sourcePath.endsWith(".png", ignoreCase = true)
        val ext = if (keepPng) "png" else "jpg"
        val outFile = File(outDir, "remote_${remoteId}_${System.currentTimeMillis()}.$ext")
        FileOutputStream(outFile).use { fos ->
            if (keepPng) {
                finalBmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
            } else {
                finalBmp.compress(Bitmap.CompressFormat.JPEG, 92, fos)
            }
        }
        if (finalBmp !== cropped) finalBmp.recycle()
        if (cropped !== src) cropped.recycle()
        src.recycle()
        outFile.absolutePath
    }.getOrNull()

    fun deletePhotoFile(path: String?) {
        if (path.isNullOrBlank()) return
        runCatching { File(path).delete() }
    }

    private fun applyExifOrientation(bmp: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            else -> return bmp
        }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
    }

    private fun scaleDownIfNeeded(bmp: Bitmap, maxDim: Int): Bitmap {
        val maxSide = maxOf(bmp.width, bmp.height)
        if (maxSide <= maxDim) return bmp
        val ratio = maxDim.toFloat() / maxSide.toFloat()
        val w = (bmp.width * ratio).toInt().coerceAtLeast(1)
        val h = (bmp.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bmp, w, h, true)
    }
}

class AndroidKeyBindingStore(context: Context) {
    private val prefs = context.getSharedPreferences("remotehub_remotes_v2", Context.MODE_PRIVATE)

    fun loadRemotes(): List<AndroidRemoteProfile> {
        val raw = prefs.getString("remotes_json", "") ?: ""
        return AndroidKeyCatalog.deserializeRemotes(raw)
    }

    fun loadActiveRemoteId(): String? =
        prefs.getString("active_remote_id", null)?.ifBlank { null }

    fun saveRemotes(remotes: List<AndroidRemoteProfile>, activeRemoteId: String?) {
        prefs.edit()
            .putString("remotes_json", AndroidKeyCatalog.serializeRemotes(remotes))
            .putString("active_remote_id", activeRemoteId ?: "")
            .apply()
    }

    fun loadRemappingEnabled(): Boolean = prefs.getBoolean("remapping_enabled", true)

    fun saveRemappingEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("remapping_enabled", enabled).apply()
    }

    /** 0 = 慢 (0.65x), 1 = 标准 (1.0x), 2 = 快 (1.45x). */
    fun loadCursorSpeedLevel(): Int = prefs.getInt("cursor_speed_level", 1).coerceIn(0, 2)

    fun saveCursorSpeedLevel(level: Int) {
        prefs.edit().putInt("cursor_speed_level", level.coerceIn(0, 2)).apply()
    }

    fun loadRootEnhancedEnabled(): Boolean = prefs.getBoolean("root_enhanced_enabled", false)

    fun saveRootEnhancedEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("root_enhanced_enabled", enabled).apply()
    }

    fun loadRootExclusiveGrabEnabled(): Boolean = prefs.getBoolean("root_exclusive_grab_enabled", false)

    fun saveRootExclusiveGrabEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("root_exclusive_grab_enabled", enabled).apply()
    }
}
