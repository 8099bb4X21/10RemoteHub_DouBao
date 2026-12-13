package org.remotehub.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.remotehub.android.core.AndroidActionSpec
import org.remotehub.android.core.AndroidBackupSnapshot
import org.remotehub.android.core.AndroidConfigBackup
import org.remotehub.android.core.AndroidKeyAction
import org.remotehub.android.core.AndroidKeyBinding
import org.remotehub.android.core.AndroidKeyCatalog
import org.remotehub.android.core.AndroidKeyComboCatalog
import org.remotehub.android.core.AndroidRemoteProfile
import org.remotehub.android.phoneremote.PhoneRemoteWebPage
import org.remotehub.android.root.RootDeviceMatcher
import org.remotehub.android.root.RootInputDevice

class RootShortcutAndMatcherTest {

    @Test
    fun keyComboCatalogNormalizesAliasesOrdersModifiersAndFormatsLabels() {
        assertEquals(listOf("ctrl", "w"), AndroidKeyComboCatalog.parseTokens("Ctrl + W"))
        assertEquals("ctrl+w", AndroidKeyComboCatalog.normalize("W + control"))
        assertEquals("Ctrl + W", AndroidKeyComboCatalog.displayLabel("ctrl+w"))

        assertEquals(listOf("ctrl", "alt", "shift", "meta", "t"), AndroidKeyComboCatalog.parseTokens("Win+Shift+T+Option+Control"))
        assertEquals("Ctrl + Alt + Shift + Win + T", AndroidKeyComboCatalog.displayLabel("win+shift+t+alt+ctrl"))

        assertEquals("meta+d", AndroidKeyComboCatalog.buildCombo(setOf("meta"), "d"))
        assertEquals("Win + D", AndroidKeyComboCatalog.displayLabel("meta+d"))

        assertEquals("copy", AndroidKeyComboCatalog.nonRootClipboardFallback(listOf("ctrl", "c")))
        assertEquals("paste", AndroidKeyComboCatalog.nonRootClipboardFallback(listOf("ctrl", "v")))
        assertEquals("cut", AndroidKeyComboCatalog.nonRootClipboardFallback(listOf("ctrl", "x")))
        assertEquals("select_all", AndroidKeyComboCatalog.nonRootClipboardFallback(listOf("ctrl", "a")))
        assertNull(AndroidKeyComboCatalog.nonRootClipboardFallback(listOf("ctrl", "w")))
        assertNull(AndroidKeyComboCatalog.nonRootClipboardFallback(listOf("alt", "tab")))

        // Every preset must parse cleanly to non-empty tokens
        for (preset in AndroidKeyComboCatalog.PRESETS) {
            val tokens = AndroidKeyComboCatalog.parseTokens(preset.param)
            assertTrue("Preset ${preset.param} must produce tokens", tokens.isNotEmpty())
            assertEquals(preset.param, tokens.joinToString("+"))
        }
    }

    @Test
    fun rootDeviceMatcherSelectsConfiguredRemoteAndRefusesBlindGrab() {
        val kbd = RootInputDevice(0x046D, 0xC52B, "Logitech Keyboard", "os_hid_usb", true)
        val airMouse = RootInputDevice(0x620A, 0x0407, "M5 keyboard", "os_hid_ble", true)
        val tvRemote = RootInputDevice(0x18D1, 0x9450, "Chromecast Remote", "os_hid_ble", true)
        val devices = listOf(kbd, airMouse, tvRemote)

        // Match by VID:PID in deviceAddress
        val byAddr = AndroidRemoteProfile(
            id = "r1",
            name = "蓝牙飞鼠",
            deviceName = "M5 keyboard",
            deviceAddress = "hid:620a:0407",
        )
        assertEquals(airMouse, RootDeviceMatcher.selectTargetDevice(byAddr, devices))

        // Match by deviceName when deviceAddress is a Bluetooth MAC
        val byName = AndroidRemoteProfile(
            id = "r2",
            name = "谷歌遥控器",
            deviceName = "Chromecast Remote",
            deviceAddress = "AA:BB:CC:DD:EE:FF",
        )
        assertEquals(tvRemote, RootDeviceMatcher.selectTargetDevice(byName, devices))

        // Never blindly grab `devices.first()` (the user's keyboard!) when configured remote isn't connected
        val absentRemote = AndroidRemoteProfile(
            id = "r3",
            name = "另一只遥控器",
            deviceName = "MI RC",
            deviceAddress = "hid:2717:32b8",
        )
        assertNull(RootDeviceMatcher.selectTargetDevice(absentRemote, devices))

        // Refuse to guess when profile has no identity and multiple devices are attached
        val blankProfile = AndroidRemoteProfile(id = "r4", name = "未命名")
        assertNull(RootDeviceMatcher.selectTargetDevice(blankProfile, devices))

        // Allow single-device fallback when only 1 input device exists and profile has no explicit identity
        assertEquals(airMouse, RootDeviceMatcher.selectTargetDevice(blankProfile, listOf(airMouse)))
    }

    @Test
    fun matchesKeyUnifiesNonRootLearnedBindingsWithRootEvdevEvents() {
        // Digit 1 learned in non-Root Accessibility mode: keyCode=8 (KEYCODE_1), scanCode=2 (KEY_1)
        val digitBinding = AndroidKeyBinding(
            keyCode = 8,
            scanCode = 2,
            trigger = "android:8:2",
            keyName = "数字 1",
        )
        // Root evdev sends kc=0, sc=2, trigger="hid:7:30": MUST match by scanCode without re-learning!
        assertTrue(digitBinding.matchesKey(kc = 0, sc = 2, trig = "hid:7:30"))
        assertFalse(digitBinding.matchesKey(kc = 0, sc = 3, trig = "hid:7:31"))

        // Vendor key learned in non-Root Accessibility mode (`scan:190`), Root evdev sends `ev:190`
        val vendorBinding = AndroidKeyBinding(
            keyCode = 0,
            scanCode = 190,
            trigger = "scan:190",
            keyName = "专属按键 #190",
        )
        assertTrue(vendorBinding.matchesKey(kc = 0, sc = 190, trig = "ev:190"))
        assertTrue(vendorBinding.matchesKey(kc = 0, sc = 0, trig = "ev:190"))
        assertFalse(vendorBinding.matchesKey(kc = 0, sc = 191, trig = "ev:191"))
    }

    @Test
    fun keyComboActionRoundTripsThroughBackupAndSummaryText() {
        assertEquals(AndroidKeyAction.KEY_COMBO, AndroidKeyAction.fromId("key_combo"))
        val spec = AndroidActionSpec(
            action = AndroidKeyAction.KEY_COMBO,
            param = "ctrl+w",
            paramLabel = "Ctrl + W",
        )
        assertEquals("按键 Ctrl + W", spec.summaryText())
        assertEquals("主页键", AndroidKeyCatalog.friendlyKeyName(0, 102, "hid:7:74"))
        assertEquals("专属按键 #190", AndroidKeyCatalog.friendlyKeyName(0, 0, "ev:190"))

        val binding = AndroidKeyBinding(
            id = "b-dex",
            keyCode = 82,
            scanCode = 139,
            trigger = "hid:12:64",
            keyName = "菜单键",
            single = spec,
            doubleTap = AndroidActionSpec(
                action = AndroidKeyAction.KEY_COMBO,
                param = "ctrl+v",
                paramLabel = "Ctrl + V",
            ),
        )
        val remote = AndroidRemoteProfile(
            id = "r-dex",
            name = "三星 DeX 遥控器",
            bindings = listOf(binding),
        )
        val encoded = AndroidConfigBackup.encodeBackupJson(
            AndroidBackupSnapshot(
                remotes = listOf(remote),
                activeRemoteId = "r-dex",
                remappingEnabled = true,
                cursorSpeedLevel = 1,
                appVersion = "1.1.0",
                sourceDevice = "Samsung DeX",
                exportedAtMs = 1_733_900_000_000L,
            ),
        ) { null }
        val decoded = AndroidConfigBackup.parseBackupJson(encoded).getOrThrow()
        assertEquals(1, decoded.remotes.size)
        val b = decoded.remotes[0].profile.bindings.firstOrNull()
        assertNotNull(b)
        assertEquals(AndroidKeyAction.KEY_COMBO, b!!.single.action)
        assertEquals("ctrl+w", b.single.param)
        assertEquals("Ctrl + W", b.single.paramLabel)
        assertEquals(AndroidKeyAction.KEY_COMBO, b.doubleTap.action)
        assertEquals("ctrl+v", b.doubleTap.param)
    }

    @Test
    fun keyboard104CatalogHasAll104UniqueKeysAndRoundTripsEveryToken() {
        val keys = AndroidKeyComboCatalog.KEYBOARD_104_KEYS
        assertEquals("Standard 104-key layout must have exactly 104 keys", 104, keys.size)
        val tokens = keys.map { it.token }
        assertEquals("All 104 tokens must be unique", 104, tokens.toSet().size)

        for (k in keys) {
            assertTrue("Row out of range for ${k.token}", k.row in 0..5)
            assertTrue("Column out of 92-col grid for ${k.token}", k.colStart >= 0 && k.colStart + k.colSpan <= 92)
            assertEquals("Single token round-trip failed for ${k.token}", listOf(k.token), AndroidKeyComboCatalog.parseTokens(k.token))
            assertTrue("Display token must be non-blank for ${k.token}", AndroidKeyComboCatalog.displayToken(k.token).isNotBlank())
            if (k.token != "ctrl") {
                val expected = if (k.token in listOf("alt", "shift", "meta", "rctrl", "ralt", "rshift", "rmeta")) {
                    listOf("ctrl", k.token)
                } else {
                    listOf("ctrl", k.token)
                }
                assertEquals("Combo round-trip failed for ctrl+${k.token}", expected, AndroidKeyComboCatalog.parseTokens("ctrl+${k.token}"))
            }
        }

        // Special punctuation, right modifiers, and numpad keys
        assertEquals(listOf("ctrl", ","), AndroidKeyComboCatalog.parseTokens("ctrl+,"))
        assertEquals(listOf("ctrl", "\\"), AndroidKeyComboCatalog.parseTokens("ctrl+\\"))
        assertEquals(listOf("ctrl", "'"), AndroidKeyComboCatalog.parseTokens("ctrl+'"))
        assertEquals(listOf("rctrl", "rshift", "num_enter"), AndroidKeyComboCatalog.parseTokens("num_enter+rshift+rctrl"))
        assertEquals("右 Ctrl + 右 Shift + 小键盘 Enter", AndroidKeyComboCatalog.displayLabel("rctrl+rshift+num_enter"))
        assertEquals("copy", AndroidKeyComboCatalog.nonRootClipboardFallback(listOf("rctrl", "c")))
    }

    @Test
    fun webConsoleKeyboard104UsesSafeDataKeyAttribute() {
        val html = PhoneRemoteWebPage.renderHtml()
        assertTrue(html.contains("function buildWebKeyboard104Html"))
        assertTrue(html.contains("data-key=\"' + esc(tok) + '\" onclick=\"toggleWebKeyboardKey(this.dataset.key)\""))
        assertFalse("Must not embed JSON.stringify double quotes inside double-quoted onclick", html.contains("toggleWebKeyboardKey(' + JSON.stringify"))
    }
}
