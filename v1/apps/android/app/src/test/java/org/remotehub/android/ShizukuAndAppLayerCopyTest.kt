package org.remotehub.android

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.remotehub.android.core.AndroidActionSpec
import org.remotehub.android.core.AndroidAppLayer
import org.remotehub.android.core.AndroidAppLayerCopier
import org.remotehub.android.core.AndroidKeyAction
import org.remotehub.android.core.AndroidKeyBinding
import org.remotehub.android.core.AndroidKeyComboCatalog
import org.remotehub.android.core.AndroidLayerOverride
import org.remotehub.android.core.AndroidRemoteProfile
import org.remotehub.android.phoneremote.PhoneRemoteHost
import org.remotehub.android.phoneremote.PhoneRemoteServer
import org.remotehub.android.phoneremote.PhoneRemoteWebPage
import org.remotehub.android.root.RootEvdevBridge
import org.remotehub.android.shizuku.ShizukuKeyMapper
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

class ShizukuAndAppLayerCopyTest {

    @Test
    fun all104KeyboardTokensMapToValidAndroidKeyCodeAndLinuxScanCode() {
        val keys = AndroidKeyComboCatalog.KEYBOARD_104_KEYS
        assertEquals(104, keys.size)
        for (k in keys) {
            val spec = ShizukuKeyMapper.lookup(k.token)
            assertNotNull("Missing Shizuku KeyEvent mapping for 104-key token '${k.token}'", spec)
            assertTrue("Invalid Android keyCode for '${k.token}': ${spec!!.keyCode}", spec.keyCode > 0)
            assertTrue("Invalid Linux scanCode for '${k.token}': ${spec.scanCode}", spec.scanCode > 0)
            assertEquals("Modifier classification mismatch for '${k.token}'", k.isModifier, spec.isModifier)
        }
    }

    @Test
    fun buildKeyEventPlanGeneratesAccurateCtrlWSequenceForSamsungDex() {
        val plan = ShizukuKeyMapper.buildKeyEventPlan(listOf("ctrl", "w"), holdMs = 20L)
        assertEquals(4, plan.size)

        val ctrlMeta = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        assertEquals(KeyEvent.KEYCODE_CTRL_LEFT, plan[0].keyCode)
        assertEquals(29, plan[0].scanCode)
        assertTrue(plan[0].isDown)
        assertEquals(ctrlMeta, plan[0].metaState)
        assertEquals(0L, plan[0].holdAfterMs)

        assertEquals(KeyEvent.KEYCODE_W, plan[1].keyCode)
        assertEquals(17, plan[1].scanCode)
        assertTrue(plan[1].isDown)
        assertEquals(ctrlMeta, plan[1].metaState)
        assertEquals(20L, plan[1].holdAfterMs)

        assertEquals(KeyEvent.KEYCODE_W, plan[2].keyCode)
        assertFalse(plan[2].isDown)
        assertEquals(ctrlMeta, plan[2].metaState)

        assertEquals(KeyEvent.KEYCODE_CTRL_LEFT, plan[3].keyCode)
        assertFalse(plan[3].isDown)
        assertEquals(0, plan[3].metaState)
    }

    @Test
    fun buildKeyEventPlanTracksDualModifiersAndPreservesRemainingGenericMetaBit() {
        val plan = ShizukuKeyMapper.buildKeyEventPlan(listOf("rctrl", "ctrl", "a"))
        assertEquals(6, plan.size)
        // Order from catalog: ctrl, rctrl, a
        assertEquals("ctrl", plan[0].token)
        assertEquals("rctrl", plan[1].token)
        assertEquals("a", plan[2].token)
        val bothCtrl = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON or KeyEvent.META_CTRL_RIGHT_ON
        assertEquals(bothCtrl, plan[2].metaState)
        // Release order: a, rctrl, ctrl
        assertEquals("a", plan[3].token)
        assertEquals(bothCtrl, plan[3].metaState)
        assertEquals("rctrl", plan[4].token)
        assertEquals(KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON, plan[4].metaState)
        assertEquals("ctrl", plan[5].token)
        assertEquals(0, plan[5].metaState)
    }

    @Test
    fun buildShellInputArgsMatchesAndroidApiCapabilities() {
        assertEquals(
            listOf("input", "keycombination", KeyEvent.KEYCODE_CTRL_LEFT.toString(), KeyEvent.KEYCODE_W.toString()),
            ShizukuKeyMapper.buildShellInputArgs(listOf("ctrl", "w"), apiLevel = 31),
        )
        assertNull(
            "Android 11 (API 30) lacks `input keycombination`, must return null for multi-key shell fallback",
            ShizukuKeyMapper.buildShellInputArgs(listOf("ctrl", "w"), apiLevel = 30),
        )
        assertEquals(
            listOf("input", "keyevent", KeyEvent.KEYCODE_F5.toString()),
            ShizukuKeyMapper.buildShellInputArgs(listOf("f5"), apiLevel = 24),
        )
    }

    @Test
    fun rootSuCandidateResolutionAndShellQuotingAreRobust() {
        val existing = setOf("/system/bin/su", "/data/adb/ksu/bin/su")
        val resolved = RootEvdevBridge.resolveSuCandidates(
            preferred = "/data/adb/ksu/bin/su",
            existsCheck = { it in existing },
        )
        assertEquals(
            listOf("/data/adb/ksu/bin/su", "su", "/system/bin/su"),
            resolved,
        )
        assertEquals("'/data/app/org.remotehub/lib/arm64/libremotehub_rootd.so'", RootEvdevBridge.shellQuoteSingle("/data/app/org.remotehub/lib/arm64/libremotehub_rootd.so"))
        assertEquals("'/path/with '\"'\"'quote'\"'\"''", RootEvdevBridge.shellQuoteSingle("/path/with 'quote'"))
    }

    @Test
    fun appLayerCopierDeepCopiesOverridesPrunesDanglingIdsAndRespectsOverwriteFlag() {
        val bUp = AndroidKeyBinding(id = "b-up", keyCode = 19, trigger = "android:19:103", keyName = "上")
        val bDown = AndroidKeyBinding(id = "b-down", keyCode = 20, trigger = "android:20:108", keyName = "下")
        val douyinLayer = AndroidAppLayer(
            id = "layer-douyin",
            packageName = "com.ss.android.ugc.aweme",
            appName = "抖音",
            overrides = mapOf(
                "b-up" to AndroidLayerOverride(
                    single = AndroidActionSpec(AndroidKeyAction.SCROLL_DOWN, param = "60"),
                    doubleTap = AndroidActionSpec(AndroidKeyAction.TAP_POINT, param = "0.50,0.50", paramLabel = "点赞"),
                    longPress = AndroidActionSpec(AndroidKeyAction.HOLD_POINT, param = "0.90,0.50", paramLabel = "2倍速"),
                ),
                "b-down" to AndroidLayerOverride(
                    single = AndroidActionSpec(AndroidKeyAction.SCROLL_UP, param = "60"),
                ),
                "b-deleted" to AndroidLayerOverride(
                    single = AndroidActionSpec(AndroidKeyAction.BACK),
                ),
            ),
        )
        val remote = AndroidRemoteProfile(
            id = "r1",
            name = "主力遥控器",
            bindings = listOf(bUp, bDown),
            appLayers = listOf(douyinLayer),
        )

        // 1. Copy Douyin -> Hongguo (new layer)
        val res1 = AndroidAppLayerCopier.upsertLayer(
            remote = remote,
            packageName = "com.phoenix.read",
            appName = "红果短剧",
            copyFromLayerId = douyinLayer.id,
        )
        assertFalse(res1.existedBefore)
        assertEquals("抖音", res1.sourceLayerName)
        assertEquals(2, res1.copiedCount) // dangling "b-deleted" pruned
        assertEquals(2, res1.remote.appLayers.size)
        assertNotEquals(douyinLayer.id, res1.targetLayer.id)
        assertEquals(AndroidKeyAction.SCROLL_DOWN, res1.targetLayer.overrides["b-up"]?.single?.action)
        assertEquals("60", res1.targetLayer.overrides["b-up"]?.single?.param)
        assertEquals(AndroidKeyAction.HOLD_POINT, res1.targetLayer.overrides["b-up"]?.longPress?.action)
        assertNull("Deleted binding id must be pruned during copy", res1.targetLayer.overrides["b-deleted"])

        // 2. Existing target layer with overwriteExisting=false MUST NOT overwrite existing overrides
        val liteLayer = AndroidAppLayer(
            id = "layer-lite",
            packageName = "com.ss.android.ugc.aweme.lite",
            appName = "抖音极速版",
            overrides = mapOf(
                "b-up" to AndroidLayerOverride(single = AndroidActionSpec(AndroidKeyAction.HOME)),
            ),
        )
        val remoteWithLite = res1.remote.copy(appLayers = res1.remote.appLayers + liteLayer)
        val noOverwrite = AndroidAppLayerCopier.upsertLayer(
            remote = remoteWithLite,
            packageName = liteLayer.packageName,
            appName = liteLayer.appName,
            copyFromLayerId = douyinLayer.id,
            overwriteExisting = false,
        )
        assertTrue(noOverwrite.existedBefore)
        assertEquals(0, noOverwrite.copiedCount)
        assertEquals(AndroidKeyAction.HOME, noOverwrite.targetLayer.overrides["b-up"]?.single?.action)

        // 3. Explicit overwriteExisting=true replaces overrides without touching source layer
        val withOverwrite = AndroidAppLayerCopier.upsertLayer(
            remote = remoteWithLite,
            packageName = liteLayer.packageName,
            appName = liteLayer.appName,
            copyFromLayerId = douyinLayer.id,
            overwriteExisting = true,
        )
        assertTrue(withOverwrite.existedBefore)
        assertEquals(2, withOverwrite.copiedCount)
        assertEquals(AndroidKeyAction.SCROLL_DOWN, withOverwrite.targetLayer.overrides["b-up"]?.single?.action)
        assertEquals(
            "Source layer must stay intact",
            3,
            withOverwrite.remote.appLayers.first { it.id == douyinLayer.id }.overrides.size,
        )
    }

    @Test
    fun webServerForwardsCopyFromLayerIdAndOverwriteAndRendersCopyControls() {
        val html = PhoneRemoteWebPage.renderHtml()
        assertTrue(html.contains("id=\"newLayerCopyFromSelect\""))
        assertTrue(html.contains("function prepareCopyAppLayer"))
        assertTrue(html.contains("Shizuku"))
        assertTrue(html.contains("function toggleLayerPassthrough"))

        var capturedCopyFrom = ""
        var capturedOverwrite = false
        var capturedPassthrough: Boolean? = null
        val host = object : PhoneRemoteHost {
            override fun deviceName(): String = "TestPhone"
            override fun appVersion(): String = "1.1.3"
            override fun isInputAllowed(): Boolean = true
            override fun moveCursor(dx: Int, dy: Int) {}
            override fun clickCursor(button: String, clicks: Int) {}
            override fun dragCursor(startX: Float, startY: Float, endX: Float, endY: Float) {}
            override fun cursorPosition(): Pair<Float, Float> = 0f to 0f
            override fun scrollWheel(dx: Int, dy: Int) {}
            override fun handleKey(key: String, action: String) {}
            override fun handleCombo(keys: List<String>) {}
            override fun handleMedia(action: String) {}
            override fun handleSemanticAction(name: String) {}
            override fun handleCommonAction(name: String): Boolean = false
            override fun handleWindowOp(op: String) {}
            override fun commitText(text: String) {}
            override fun clipboardGet(): String = ""
            override fun clipboardSet(text: String) {}
            override fun listLaunchableApps(): List<org.remotehub.android.phoneremote.PhoneRemoteAppItem> = emptyList()
            override fun appIconPngBase64(appId: String): String? = null
            override fun launchApp(appId: String): Result<Unit> = Result.success(Unit)
            override fun webSaveAppLayer(
                remoteId: String,
                packageName: String,
                appName: String,
                enabled: Boolean,
                passthrough: Boolean?,
                copyFromLayerId: String,
                overwrite: Boolean,
            ): Result<Map<String, Any?>> {
                capturedPassthrough = passthrough
                capturedCopyFrom = copyFromLayerId
                capturedOverwrite = overwrite
                return Result.success(
                    mapOf(
                        "id" to "new-l",
                        "packageName" to packageName,
                        "appName" to appName,
                        "passthrough" to (passthrough ?: false),
                    ),
                )
            }
        }
        val server = PhoneRemoteServer(host = host, bindHost = "127.0.0.1", preferredPort = 0, initialToken = "tok12345")
        val st = server.start().getOrThrow()
        try {
            val conn = URL("http://127.0.0.1:${st.port}/api/layers/save").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.setRequestProperty("X-Auth-Token", "tok12345")
            conn.setRequestProperty("Content-Type", "application/json")
            conn.doOutput = true
            val body = """{"remoteId":"r1","packageName":"com.mydouyin.app","appName":"MyDouyin","enabled":true,"passthrough":true,"copyFromLayerId":"layer-douyin","overwrite":true}"""
            conn.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
            assertEquals(200, conn.responseCode)
            assertEquals(true, capturedPassthrough)
            assertEquals("layer-douyin", capturedCopyFrom)
            assertTrue(capturedOverwrite)
        } finally {
            server.stop()
        }
    }

    @Test
    fun appLayerPassthroughRoundTripsThroughBackupAndUpsert() {
        val myDouyin = AndroidAppLayer(
            id = "layer-mydouyin",
            packageName = "com.example.mydouyin",
            appName = "MyDouyin",
            enabled = true,
            passthrough = true,
        )
        val remote = AndroidRemoteProfile(
            id = "r1",
            name = "主力遥控器",
            appLayers = listOf(myDouyin),
        )
        val encoded = org.remotehub.android.core.AndroidConfigBackup.encodeBackupJson(
            org.remotehub.android.core.AndroidBackupSnapshot(
                remotes = listOf(remote),
                activeRemoteId = "r1",
                remappingEnabled = true,
                cursorSpeedLevel = 1,
                appVersion = "1.1.3",
                sourceDevice = "TestPhone",
                exportedAtMs = 1_733_900_000_000L,
            ),
        ) { null }
        val decoded = org.remotehub.android.core.AndroidConfigBackup.parseBackupJson(encoded).getOrThrow()
        assertEquals(true, decoded.remotes[0].profile.appLayers[0].passthrough)

        val toggledOff = AndroidAppLayerCopier.upsertLayer(
            remote = remote,
            packageName = myDouyin.packageName,
            appName = myDouyin.appName,
            passthrough = false,
        )
        assertFalse(toggledOff.targetLayer.passthrough)
    }
}
