package org.remotehub.android.shizuku

import android.view.KeyEvent
import org.remotehub.android.core.AndroidKeyComboCatalog

data class AndroidKeySpec(
    val token: String,
    val keyCode: Int,
    val scanCode: Int,
    val metaBit: Int = 0,
    val genericMetaBit: Int = 0,
) {
    val isModifier: Boolean get() = metaBit != 0
}

data class KeyEventStep(
    val token: String,
    val keyCode: Int,
    val scanCode: Int,
    val metaState: Int,
    val isDown: Boolean,
    val holdAfterMs: Long = 0L,
)

/**
 * Pure, JVM-testable 104-key canonical token -> Android [KeyEvent] / Linux evdev scanCode mapper
 * and realistic key-combination sequence builder for Shizuku hardware shortcut injection.
 */
object ShizukuKeyMapper {
    private val SPECS: Map<String, AndroidKeySpec> = listOf(
        // Modifiers
        AndroidKeySpec("ctrl", KeyEvent.KEYCODE_CTRL_LEFT, 29, KeyEvent.META_CTRL_LEFT_ON, KeyEvent.META_CTRL_ON),
        AndroidKeySpec("rctrl", KeyEvent.KEYCODE_CTRL_RIGHT, 97, KeyEvent.META_CTRL_RIGHT_ON, KeyEvent.META_CTRL_ON),
        AndroidKeySpec("shift", KeyEvent.KEYCODE_SHIFT_LEFT, 42, KeyEvent.META_SHIFT_LEFT_ON, KeyEvent.META_SHIFT_ON),
        AndroidKeySpec("rshift", KeyEvent.KEYCODE_SHIFT_RIGHT, 54, KeyEvent.META_SHIFT_RIGHT_ON, KeyEvent.META_SHIFT_ON),
        AndroidKeySpec("alt", KeyEvent.KEYCODE_ALT_LEFT, 56, KeyEvent.META_ALT_LEFT_ON, KeyEvent.META_ALT_ON),
        AndroidKeySpec("ralt", KeyEvent.KEYCODE_ALT_RIGHT, 100, KeyEvent.META_ALT_RIGHT_ON, KeyEvent.META_ALT_ON),
        AndroidKeySpec("meta", KeyEvent.KEYCODE_META_LEFT, 125, KeyEvent.META_META_LEFT_ON, KeyEvent.META_META_ON),
        AndroidKeySpec("rmeta", KeyEvent.KEYCODE_META_RIGHT, 126, KeyEvent.META_META_RIGHT_ON, KeyEvent.META_META_ON),

        // Digits
        AndroidKeySpec("1", KeyEvent.KEYCODE_1, 2),
        AndroidKeySpec("2", KeyEvent.KEYCODE_2, 3),
        AndroidKeySpec("3", KeyEvent.KEYCODE_3, 4),
        AndroidKeySpec("4", KeyEvent.KEYCODE_4, 5),
        AndroidKeySpec("5", KeyEvent.KEYCODE_5, 6),
        AndroidKeySpec("6", KeyEvent.KEYCODE_6, 7),
        AndroidKeySpec("7", KeyEvent.KEYCODE_7, 8),
        AndroidKeySpec("8", KeyEvent.KEYCODE_8, 9),
        AndroidKeySpec("9", KeyEvent.KEYCODE_9, 10),
        AndroidKeySpec("0", KeyEvent.KEYCODE_0, 11),

        // Letters (US QWERTY Linux evdev scan codes)
        AndroidKeySpec("q", KeyEvent.KEYCODE_Q, 16),
        AndroidKeySpec("w", KeyEvent.KEYCODE_W, 17),
        AndroidKeySpec("e", KeyEvent.KEYCODE_E, 18),
        AndroidKeySpec("r", KeyEvent.KEYCODE_R, 19),
        AndroidKeySpec("t", KeyEvent.KEYCODE_T, 20),
        AndroidKeySpec("y", KeyEvent.KEYCODE_Y, 21),
        AndroidKeySpec("u", KeyEvent.KEYCODE_U, 22),
        AndroidKeySpec("i", KeyEvent.KEYCODE_I, 23),
        AndroidKeySpec("o", KeyEvent.KEYCODE_O, 24),
        AndroidKeySpec("p", KeyEvent.KEYCODE_P, 25),
        AndroidKeySpec("a", KeyEvent.KEYCODE_A, 30),
        AndroidKeySpec("s", KeyEvent.KEYCODE_S, 31),
        AndroidKeySpec("d", KeyEvent.KEYCODE_D, 32),
        AndroidKeySpec("f", KeyEvent.KEYCODE_F, 33),
        AndroidKeySpec("g", KeyEvent.KEYCODE_G, 34),
        AndroidKeySpec("h", KeyEvent.KEYCODE_H, 35),
        AndroidKeySpec("j", KeyEvent.KEYCODE_J, 36),
        AndroidKeySpec("k", KeyEvent.KEYCODE_K, 37),
        AndroidKeySpec("l", KeyEvent.KEYCODE_L, 38),
        AndroidKeySpec("z", KeyEvent.KEYCODE_Z, 44),
        AndroidKeySpec("x", KeyEvent.KEYCODE_X, 45),
        AndroidKeySpec("c", KeyEvent.KEYCODE_C, 46),
        AndroidKeySpec("v", KeyEvent.KEYCODE_V, 47),
        AndroidKeySpec("b", KeyEvent.KEYCODE_B, 48),
        AndroidKeySpec("n", KeyEvent.KEYCODE_N, 49),
        AndroidKeySpec("m", KeyEvent.KEYCODE_M, 50),

        // Punctuation
        AndroidKeySpec("-", KeyEvent.KEYCODE_MINUS, 12),
        AndroidKeySpec("=", KeyEvent.KEYCODE_EQUALS, 13),
        AndroidKeySpec("[", KeyEvent.KEYCODE_LEFT_BRACKET, 26),
        AndroidKeySpec("]", KeyEvent.KEYCODE_RIGHT_BRACKET, 27),
        AndroidKeySpec(";", KeyEvent.KEYCODE_SEMICOLON, 39),
        AndroidKeySpec("'", KeyEvent.KEYCODE_APOSTROPHE, 40),
        AndroidKeySpec("`", KeyEvent.KEYCODE_GRAVE, 41),
        AndroidKeySpec("\\", KeyEvent.KEYCODE_BACKSLASH, 43),
        AndroidKeySpec(",", KeyEvent.KEYCODE_COMMA, 51),
        AndroidKeySpec(".", KeyEvent.KEYCODE_PERIOD, 52),
        AndroidKeySpec("/", KeyEvent.KEYCODE_SLASH, 53),

        // Navigation, editing & system keys
        AndroidKeySpec("esc", KeyEvent.KEYCODE_ESCAPE, 1),
        AndroidKeySpec("backspace", KeyEvent.KEYCODE_DEL, 14),
        AndroidKeySpec("tab", KeyEvent.KEYCODE_TAB, 15),
        AndroidKeySpec("enter", KeyEvent.KEYCODE_ENTER, 28),
        AndroidKeySpec("space", KeyEvent.KEYCODE_SPACE, 57),
        AndroidKeySpec("caps_lock", KeyEvent.KEYCODE_CAPS_LOCK, 58),
        AndroidKeySpec("home", KeyEvent.KEYCODE_MOVE_HOME, 102),
        AndroidKeySpec("up", KeyEvent.KEYCODE_DPAD_UP, 103),
        AndroidKeySpec("page_up", KeyEvent.KEYCODE_PAGE_UP, 104),
        AndroidKeySpec("left", KeyEvent.KEYCODE_DPAD_LEFT, 105),
        AndroidKeySpec("right", KeyEvent.KEYCODE_DPAD_RIGHT, 106),
        AndroidKeySpec("end", KeyEvent.KEYCODE_MOVE_END, 107),
        AndroidKeySpec("down", KeyEvent.KEYCODE_DPAD_DOWN, 108),
        AndroidKeySpec("page_down", KeyEvent.KEYCODE_PAGE_DOWN, 109),
        AndroidKeySpec("insert", KeyEvent.KEYCODE_INSERT, 110),
        AndroidKeySpec("delete", KeyEvent.KEYCODE_FORWARD_DEL, 111),
        AndroidKeySpec("print_screen", KeyEvent.KEYCODE_SYSRQ, 99),
        AndroidKeySpec("scroll_lock", KeyEvent.KEYCODE_SCROLL_LOCK, 70),
        AndroidKeySpec("pause", KeyEvent.KEYCODE_BREAK, 119),
        AndroidKeySpec("menu", KeyEvent.KEYCODE_MENU, 127),

        // Function keys F1-F12
        AndroidKeySpec("f1", KeyEvent.KEYCODE_F1, 59),
        AndroidKeySpec("f2", KeyEvent.KEYCODE_F2, 60),
        AndroidKeySpec("f3", KeyEvent.KEYCODE_F3, 61),
        AndroidKeySpec("f4", KeyEvent.KEYCODE_F4, 62),
        AndroidKeySpec("f5", KeyEvent.KEYCODE_F5, 63),
        AndroidKeySpec("f6", KeyEvent.KEYCODE_F6, 64),
        AndroidKeySpec("f7", KeyEvent.KEYCODE_F7, 65),
        AndroidKeySpec("f8", KeyEvent.KEYCODE_F8, 66),
        AndroidKeySpec("f9", KeyEvent.KEYCODE_F9, 67),
        AndroidKeySpec("f10", KeyEvent.KEYCODE_F10, 68),
        AndroidKeySpec("f11", KeyEvent.KEYCODE_F11, 87),
        AndroidKeySpec("f12", KeyEvent.KEYCODE_F12, 88),

        // Numpad (17 keys)
        AndroidKeySpec("num_lock", KeyEvent.KEYCODE_NUM_LOCK, 69),
        AndroidKeySpec("num_div", KeyEvent.KEYCODE_NUMPAD_DIVIDE, 98),
        AndroidKeySpec("num_mul", KeyEvent.KEYCODE_NUMPAD_MULTIPLY, 55),
        AndroidKeySpec("num_sub", KeyEvent.KEYCODE_NUMPAD_SUBTRACT, 74),
        AndroidKeySpec("num_add", KeyEvent.KEYCODE_NUMPAD_ADD, 78),
        AndroidKeySpec("num_enter", KeyEvent.KEYCODE_NUMPAD_ENTER, 96),
        AndroidKeySpec("num_dec", KeyEvent.KEYCODE_NUMPAD_DOT, 83),
        AndroidKeySpec("num_0", KeyEvent.KEYCODE_NUMPAD_0, 82),
        AndroidKeySpec("num_1", KeyEvent.KEYCODE_NUMPAD_1, 79),
        AndroidKeySpec("num_2", KeyEvent.KEYCODE_NUMPAD_2, 80),
        AndroidKeySpec("num_3", KeyEvent.KEYCODE_NUMPAD_3, 81),
        AndroidKeySpec("num_4", KeyEvent.KEYCODE_NUMPAD_4, 75),
        AndroidKeySpec("num_5", KeyEvent.KEYCODE_NUMPAD_5, 76),
        AndroidKeySpec("num_6", KeyEvent.KEYCODE_NUMPAD_6, 77),
        AndroidKeySpec("num_7", KeyEvent.KEYCODE_NUMPAD_7, 71),
        AndroidKeySpec("num_8", KeyEvent.KEYCODE_NUMPAD_8, 72),
        AndroidKeySpec("num_9", KeyEvent.KEYCODE_NUMPAD_9, 73),
    ).associateBy { it.token }

    fun lookup(rawToken: String): AndroidKeySpec? {
        val canonical = AndroidKeyComboCatalog.parseTokens(rawToken).firstOrNull() ?: return null
        return SPECS[canonical]
    }

    /**
     * Resolves a list of tokens into ordered [AndroidKeySpec]s (modifiers first, then main keys),
     * deduplicated while preserving order. Returns empty list if any token is unrecognized.
     */
    fun resolveOrderedSpecs(rawTokens: List<String>): List<AndroidKeySpec> {
        val canonical = AndroidKeyComboCatalog.parseTokens(rawTokens.joinToString("+"))
        if (canonical.isEmpty()) return emptyList()
        val resolved = ArrayList<AndroidKeySpec>(canonical.size)
        for (tok in canonical) {
            val spec = SPECS[tok] ?: return emptyList()
            resolved.add(spec)
        }
        val mods = resolved.filter { it.isModifier }
        val mains = resolved.filterNot { it.isModifier }
        return mods + mains
    }

    /**
     * Builds a realistic physical-keyboard event plan:
     * 1. Press modifiers in order, accumulating active metaState bits.
     * 2. Press main key(s) carrying the full active metaState, holding briefly (20ms) on the last down.
     * 3. Release main key(s) in reverse order (still carrying active modifier metaState).
     * 4. Release modifiers in reverse order, clearing each side bit (and generic bit only when no sibling remains).
     */
    fun buildKeyEventPlan(rawTokens: List<String>, holdMs: Long = 20L): List<KeyEventStep> {
        val ordered = resolveOrderedSpecs(rawTokens)
        if (ordered.isEmpty()) return emptyList()

        val heldModifiers = mutableSetOf<AndroidKeySpec>()
        val steps = ArrayList<KeyEventStep>(ordered.size * 2)

        for ((index, spec) in ordered.withIndex()) {
            if (spec.isModifier) {
                heldModifiers.add(spec)
            }
            val meta = computeMetaState(heldModifiers)
            val isLastDown = index == ordered.lastIndex
            steps.add(
                KeyEventStep(
                    token = spec.token,
                    keyCode = spec.keyCode,
                    scanCode = spec.scanCode,
                    metaState = meta,
                    isDown = true,
                    holdAfterMs = if (isLastDown) holdMs else 0L,
                ),
            )
        }

        for (spec in ordered.asReversed()) {
            if (spec.isModifier) {
                heldModifiers.remove(spec)
            }
            val meta = computeMetaState(heldModifiers)
            steps.add(
                KeyEventStep(
                    token = spec.token,
                    keyCode = spec.keyCode,
                    scanCode = spec.scanCode,
                    metaState = meta,
                    isDown = false,
                    holdAfterMs = 0L,
                ),
            )
        }

        return steps
    }

    /**
     * Builds fallback `input keyevent` / `input keycombination` argv for shell execution when
     * direct InputManager reflection is unavailable on heavily customized ROMs.
     */
    fun buildShellInputArgs(rawTokens: List<String>, apiLevel: Int): List<String>? {
        val ordered = resolveOrderedSpecs(rawTokens)
        if (ordered.isEmpty()) return null
        if (ordered.size == 1) {
            return listOf("input", "keyevent", ordered[0].keyCode.toString())
        }
        if (apiLevel >= 31) {
            return buildList {
                add("input")
                add("keycombination")
                ordered.forEach { add(it.keyCode.toString()) }
            }
        }
        return null
    }

    private fun computeMetaState(held: Set<AndroidKeySpec>): Int {
        var mask = 0
        for (spec in held) {
            mask = mask or spec.metaBit or spec.genericMetaBit
        }
        return mask
    }
}
