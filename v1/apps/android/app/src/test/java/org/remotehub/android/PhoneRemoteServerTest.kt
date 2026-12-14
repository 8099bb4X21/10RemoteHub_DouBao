package org.remotehub.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.remotehub.android.core.AndroidActionSpec
import org.remotehub.android.core.AndroidBackupSnapshot
import org.remotehub.android.core.AndroidConfigBackup
import org.remotehub.android.core.AndroidKeyAction
import org.remotehub.android.core.AndroidKeyBinding
import org.remotehub.android.core.AndroidRemoteProfile
import org.remotehub.android.core.BackupImportMode
import org.remotehub.android.core.BackupPhotoPayload
import org.remotehub.android.core.ACCESSIBILITY_SERVICE_COMPONENT
import org.remotehub.android.core.DeviceFormMode
import org.remotehub.android.core.buildSafeAdbEnableAccessibilityCommand
import org.remotehub.android.core.resolveIsTvModeFlag
import org.remotehub.android.phoneremote.MiniJson
import org.remotehub.android.phoneremote.PhoneRemoteAppItem
import org.remotehub.android.phoneremote.PhoneRemoteHost
import org.remotehub.android.phoneremote.PhoneRemoteServer
import org.remotehub.android.phoneremote.PhoneRemoteWs
import org.remotehub.android.phoneremote.QrCodeEncoder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Collections

class PhoneRemoteServerTest {

    @Test
    fun qrCodeMatchesIso18004SpecVectors() {
        // ISO/IEC 18004 Annex C Level M mask 0
        assertEquals(0b101_0100_0001_0010, QrCodeEncoder.formatBitsM(0))

        val uri = "squirrelremote://192.168.1.25:8765?token=ab12cd34ef567890"
        val qr = QrCodeEncoder.encode(uri)
        assertNotNull(qr)
        assertEquals(33, qr!!.size) // Version 4
        assertTrue(qr.isDark(0, 0))
        assertTrue(qr.isDark(0, 6))
        assertTrue(qr.isDark(6, 0))
        assertTrue(qr.isDark(6, 6))
        assertTrue(qr.isDark(qr.size - 8, 8))

        // Version 7 alignment on timing lines
        val v7 = QrCodeEncoder.encode("x".repeat(110))!!
        assertEquals(45, v7.size)
        assertTrue(v7.isDark(6, 22))
        assertFalse(v7.isDark(6, 21))
        assertFalse(v7.isDark(6, 23))
    }

    @Test
    fun websocketAcceptKeyAndFragmentedFramesWork() {
        // RFC 6455 §1.3 test vector
        assertEquals(
            "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=",
            PhoneRemoteWs.computeAcceptKey("dGhlIHNhbXBsZSBub25jZQ=="),
        )

        val mask = byteArrayOf(0x12, 0x34, 0x56, 0x78)
        fun maskedFrame(out: ByteArrayOutputStream, b0: Int, payload: ByteArray) {
            out.write(b0)
            out.write(0x80 or payload.size)
            out.write(mask)
            for (i in payload.indices) {
                out.write((payload[i].toInt() xor mask[i and 3].toInt()) and 0xFF)
            }
        }
        val wire = ByteArrayOutputStream()
        maskedFrame(wire, 0x01, """{"v":2,""".toByteArray(StandardCharsets.UTF_8))
        maskedFrame(wire, 0x89, "hb".toByteArray(StandardCharsets.UTF_8))
        maskedFrame(wire, 0x80, """"type":"ping"}""".toByteArray(StandardCharsets.UTF_8))

        val input = ByteArrayInputStream(wire.toByteArray())
        val state = PhoneRemoteWs.FragmentState()
        val f1 = PhoneRemoteWs.readFrame(input, state)
        assertTrue(f1 is PhoneRemoteWs.WsFrame.Ping)
        val f2 = PhoneRemoteWs.readFrame(input, state)
        assertEquals(PhoneRemoteWs.WsFrame.Text("""{"v":2,"type":"ping"}"""), f2)
    }

    private class FakeHost : PhoneRemoteHost {
        val log = Collections.synchronizedList(mutableListOf<String>())
        var clipboard = "hello-android"
        var savedModes: String? = null
        var cursorX = 500f
        var cursorY = 500f
        var remotes: List<AndroidRemoteProfile> = emptyList()
        var activeRemoteId: String? = null
        var remappingEnabled: Boolean = true
        var lastRestoredPhotoBytes: ByteArray? = null

        override fun deviceName(): String = "Test TV"
        override fun appVersion(): String = "1.0.0"
        override fun isInputAllowed(): Boolean = true
        override fun isVoiceReady(): Boolean = true
        override fun localIpv4s(): List<String> = listOf("127.0.0.1")

        override fun moveCursor(dx: Int, dy: Int) {
            cursorX += dx
            cursorY += dy
            log.add("move:$dx,$dy")
        }

        override fun clickCursor(button: String, clicks: Int) {
            log.add("click:$button:$clicks")
        }

        override fun dragCursor(startX: Float, startY: Float, endX: Float, endY: Float) {
            log.add("drag:${startX.toInt()},${startY.toInt()}->${endX.toInt()},${endY.toInt()}")
        }

        override fun cursorPosition(): Pair<Float, Float> = cursorX to cursorY
        override fun scrollWheel(dx: Int, dy: Int) { log.add("wheel:$dx,$dy") }
        override fun handleKey(key: String, action: String) { log.add("key:$key:$action") }
        override fun handleCombo(keys: List<String>) { log.add("combo:${keys.joinToString("+")}") }
        override fun handleMedia(action: String) { log.add("media:$action") }
        override fun handleSemanticAction(name: String) { log.add("semantic:$name") }
        override fun handleCommonAction(name: String): Boolean {
            log.add("common:$name")
            return name in PhoneRemoteServer.ANDROID_COMMON_ACTIONS
        }
        override fun handleWindowOp(op: String) { log.add("window:$op") }
        override fun commitText(text: String) { log.add("text:$text") }
        override fun clipboardGet(): String = clipboard
        override fun clipboardSet(text: String) {
            clipboard = text
            log.add("clip_set:$text")
        }
        override fun listLaunchableApps(): List<PhoneRemoteAppItem> = listOf(
            PhoneRemoteAppItem("com.demo.tv", "演示电视", "com.demo.tv"),
        )
        override fun appIconPngBase64(appId: String): String? =
            if (appId == "com.demo.tv") PhoneRemoteWs.base64Encode(byteArrayOf(1, 2, 3)) else null
        override fun launchApp(appId: String): Result<Unit> =
            if (appId == "com.demo.tv") {
                log.add("launch:$appId")
                Result.success(Unit)
            } else {
                Result.failure(IllegalArgumentException("missing"))
            }
        override fun loadModesJson(): String? = savedModes
        override fun saveModesJson(rawJson: String) { savedModes = rawJson }
        override fun onVoicePcmFinished(pcm16kMonoLe: ByteArray) { log.add("voice:${pcm16kMonoLe.size}") }

        override fun exportConfigBackupJson(): String = AndroidConfigBackup.encodeBackupJson(
            AndroidBackupSnapshot(
                remotes = remotes,
                activeRemoteId = activeRemoteId,
                remappingEnabled = remappingEnabled,
                cursorSpeedLevel = 1,
                appVersion = appVersion(),
                sourceDevice = deviceName(),
            ),
        )

        override fun importConfigBackupJson(rawJson: String, replace: Boolean): Result<String> {
            val mode = if (replace) BackupImportMode.REPLACE else BackupImportMode.MERGE
            val parsed = AndroidConfigBackup.parseBackupJson(rawJson).getOrElse { return Result.failure(it) }
            val applied = AndroidConfigBackup.applyBackup(
                existingRemotes = remotes,
                existingActiveId = activeRemoteId,
                existingRemappingEnabled = remappingEnabled,
                existingCursorSpeedLevel = 1,
                parsed = parsed,
                mode = mode,
                photoWriter = { id, bytes, _ ->
                    lastRestoredPhotoBytes = bytes
                    "/tv/$id.jpg"
                },
            )
            remotes = applied.remotes
            activeRemoteId = applied.activeRemoteId
            remappingEnabled = applied.remappingEnabled
            return Result.success(applied.summaryMessage(mode, parsed.sourceDevice))
        }

        override fun configStatusSummary(): Map<String, Any?> = linkedMapOf(
            "deviceName" to deviceName(),
            "appVersion" to appVersion(),
            "isTvMode" to true,
            "accessibilityEnabled" to isInputAllowed(),
            "remappingEnabled" to remappingEnabled,
            "activeRemoteId" to activeRemoteId,
            "remotes" to remotes.map { r ->
                linkedMapOf("id" to r.id, "name" to r.name, "bindingCount" to r.bindings.size)
            },
        )

        override fun selectRemoteById(remoteId: String): Boolean {
            if (remotes.none { it.id == remoteId }) return false
            activeRemoteId = remoteId
            return true
        }

        override fun setRemappingEnabledFromRemote(enabled: Boolean): Boolean {
            remappingEnabled = enabled
            return true
        }

        override fun webCreateRemote(
            name: String,
            transport: String,
            deviceName: String,
            deviceAddress: String,
        ): Result<Map<String, Any?>> {
            val r = AndroidRemoteProfile(
                id = "web-r1",
                name = name,
                transport = transport,
                deviceName = deviceName,
                deviceAddress = deviceAddress,
            )
            remotes = remotes + r
            activeRemoteId = r.id
            return Result.success(
                mapOf(
                    "id" to r.id,
                    "name" to r.name,
                    "transport" to r.transport,
                    "deviceName" to r.deviceName,
                    "deviceAddress" to r.deviceAddress,
                )
            )
        }

        override fun webStartKeyLearn(): Map<String, Any?> = mapOf("active" to true, "seq" to 1L, "key" to null)
        override fun webPollKeyLearn(): Map<String, Any?> = mapOf(
            "active" to true,
            "seq" to 2L,
            "key" to mapOf("keyCode" to 82, "scanCode" to 139, "trigger" to "hid:12:64", "keyName" to "菜单键"),
        )
    }

    private fun clientHandshake(socket: Socket) {
        val out = socket.getOutputStream()
        val req = "GET / HTTP/1.1\r\n" +
            "Host: 127.0.0.1\r\n" +
            "Upgrade: websocket\r\n" +
            "Connection: Upgrade\r\n" +
            "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n" +
            "Sec-WebSocket-Version: 13\r\n\r\n"
        out.write(req.toByteArray(StandardCharsets.US_ASCII))
        out.flush()
        val resp = ByteArrayOutputStream()
        val input = socket.getInputStream()
        var matched = 0
        while (matched < 4) {
            val b = input.read()
            assertTrue("unexpected EOF in handshake", b >= 0)
            resp.write(b)
            matched = when {
                matched == 0 && b == '\r'.code -> 1
                matched == 1 && b == '\n'.code -> 2
                matched == 2 && b == '\r'.code -> 3
                matched == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
        }
        val text = String(resp.toByteArray(), StandardCharsets.US_ASCII)
        assertTrue(text.contains("101 Switching Protocols"))
        assertTrue(text.contains("s3pPLMBiTxaQ9kYGzzhZRbK+xOo="))
    }

    private fun sendMaskedText(out: OutputStream, json: String) {
        val payload = json.toByteArray(StandardCharsets.UTF_8)
        val mask = byteArrayOf(0x21, 0x43, 0x65, 0x87.toByte())
        val hdr = ByteArrayOutputStream()
        hdr.write(0x81)
        when {
            payload.size <= 125 -> hdr.write(0x80 or payload.size)
            else -> {
                hdr.write(0x80 or 126)
                hdr.write((payload.size ushr 8) and 0xFF)
                hdr.write(payload.size and 0xFF)
            }
        }
        hdr.write(mask)
        for (i in payload.indices) {
            hdr.write((payload[i].toInt() xor mask[i and 3].toInt()) and 0xFF)
        }
        out.write(hdr.toByteArray())
        out.flush()
    }

    private fun readJson(input: InputStream, state: PhoneRemoteWs.FragmentState): Map<String, Any?> {
        val frame = PhoneRemoteWs.readFrame(input, state)
        assertTrue("expected text frame, got $frame", frame is PhoneRemoteWs.WsFrame.Text)
        return MiniJson.parseObject((frame as PhoneRemoteWs.WsFrame.Text).text)!!
    }

    @Test
    fun endToEndLanPairingTouchpadTextAppsAndAuthRejection() {
        val host = FakeHost()
        val server = PhoneRemoteServer(host, bindHost = "127.0.0.1", preferredPort = 0, initialToken = "aabbccdd11223344")
        val status = server.start().getOrThrow()
        assertTrue(status.running)
        assertTrue(status.pairUri.startsWith("squirrelremote://127.0.0.1:${status.port}?token=aabbccdd11223344"))

        try {
            // 1. Wrong token is rejected with AUTH_FAILED
            Socket("127.0.0.1", status.port).use { badSock ->
                badSock.soTimeout = 3000
                clientHandshake(badSock)
                val fs = PhoneRemoteWs.FragmentState()
                val hello = readJson(badSock.getInputStream(), fs)
                assertEquals("hello", hello["type"])
                sendMaskedText(
                    badSock.getOutputStream(),
                    """{"v":2,"type":"client_hello","id":"h0","data":{"token":"wrong","client":"weixin"}}""",
                )
                val err = readJson(badSock.getInputStream(), fs)
                assertEquals("error", err["type"])
                @Suppress("UNCHECKED_CAST")
                assertEquals("AUTH_FAILED", (err["data"] as Map<String, Any?>)["code"])
            }

            // 2. Valid token pairs and drives mouse, drag, keys, text, apps, clipboard, modes, and voice
            Socket("127.0.0.1", status.port).use { sock ->
                sock.soTimeout = 3000
                clientHandshake(sock)
                val fs = PhoneRemoteWs.FragmentState()
                val hello = readJson(sock.getInputStream(), fs)
                @Suppress("UNCHECKED_CAST")
                val helloData = hello["data"] as Map<String, Any?>
                assertEquals("android", helloData["os"])
                assertEquals("10remotehub", helloData["server_app"])

                sendMaskedText(
                    sock.getOutputStream(),
                    """{"v":2,"type":"client_hello","id":"h1","data":{"token":"aabbccdd11223344","client":"weixin"}}""",
                )
                assertEquals("ack", readJson(sock.getInputStream(), fs)["type"])

                sendMaskedText(sock.getOutputStream(), """{"v":2,"type":"mouse_move","id":"m1","data":{"dx":30,"dy":-15}}""")
                assertEquals("ack", readJson(sock.getInputStream(), fs)["type"])

                sendMaskedText(sock.getOutputStream(), """{"v":2,"type":"mouse_click","id":"m2","data":{"button":"left","clicks":2}}""")
                assertEquals("ack", readJson(sock.getInputStream(), fs)["type"])

                sendMaskedText(sock.getOutputStream(), """{"v":2,"type":"mouse_down","id":"d1","data":{"button":"left"}}""")
                assertEquals("ack", readJson(sock.getInputStream(), fs)["type"])
                sendMaskedText(sock.getOutputStream(), """{"v":2,"type":"mouse_move","id":"d2","data":{"dx":60,"dy":40}}""")
                assertEquals("ack", readJson(sock.getInputStream(), fs)["type"])
                sendMaskedText(sock.getOutputStream(), """{"v":2,"type":"mouse_up","id":"d3","data":{"button":"left"}}""")
                assertEquals("ack", readJson(sock.getInputStream(), fs)["type"])

                sendMaskedText(sock.getOutputStream(), """{"v":2,"type":"text","id":"t1","data":{"text":"你好电视"}}""")
                assertEquals("ack", readJson(sock.getInputStream(), fs)["type"])

                sendMaskedText(sock.getOutputStream(), """{"v":2,"type":"launch_app","id":"a1","data":{"app_id":"com.demo.tv"}}""")
                assertEquals("ack", readJson(sock.getInputStream(), fs)["type"])

                sendMaskedText(sock.getOutputStream(), """{"v":2,"type":"clipboard_pull","id":"c1","data":{}}""")
                val clipResp = readJson(sock.getInputStream(), fs)
                assertEquals("clipboard_data", clipResp["type"])
                @Suppress("UNCHECKED_CAST")
                assertEquals("hello-android", (clipResp["data"] as Map<String, Any?>)["text"])

                val pcmB64 = PhoneRemoteWs.base64Encode(ByteArray(320))
                sendMaskedText(sock.getOutputStream(), """{"v":2,"type":"voice_down","id":"v1","data":{"session":"s1","format":{"sample_rate":16000,"channels":1}}}""")
                assertEquals("ack", readJson(sock.getInputStream(), fs)["type"])
                sendMaskedText(sock.getOutputStream(), """{"v":2,"type":"audio_chunk","data":{"session":"s1","bytes":"$pcmB64"}}""")
                sendMaskedText(sock.getOutputStream(), """{"v":2,"type":"voice_up","id":"v2","data":{"session":"s1"}}""")
                assertEquals("ack", readJson(sock.getInputStream(), fs)["type"])

                assertTrue(host.log.contains("move:30,-15"))
                assertTrue(host.log.contains("click:left:2"))
                assertTrue(host.log.any { it.startsWith("drag:") })
                assertTrue(host.log.contains("text:你好电视"))
                assertTrue(host.log.contains("launch:com.demo.tv"))
                assertTrue(host.log.contains("voice:320"))
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun httpWebConsoleAndWirelessBackupPushCoexistWithWebSocket() {
        val host = FakeHost()
        val server = PhoneRemoteServer(host, bindHost = "127.0.0.1", preferredPort = 0, initialToken = "tvpair9988")
        val status = server.start().getOrThrow()
        assertEquals("http://127.0.0.1:${status.port}/?token=tvpair9988", status.webConfigUrl)

        try {
            // 1. GET / serves zero-CDN Chinese web console without leaking token or secrets
            val rootConn = (URL("http://127.0.0.1:${status.port}/").openConnection() as HttpURLConnection)
            assertEquals(200, rootConn.responseCode)
            val html = rootConn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            assertTrue(html.contains("10RemoteHub 局域网配置后台"))
            assertFalse("Unauthenticated HTML must not leak pairing token", html.contains("tvpair9988"))

            // 2. Unauthenticated /api/backup is rejected with 401
            val unauth = (URL("http://127.0.0.1:${status.port}/api/backup?token=wrong").openConnection() as HttpURLConnection)
            assertEquals(401, unauth.responseCode)

            // 3. Phone pushes a backup (with embedded photo) directly to TV over LAN
            val phoneRemote = AndroidRemoteProfile(
                id = "phone-r1",
                name = "手机配好的客厅遥控",
                transport = "bluetooth",
                photoPath = "/phone/r1.jpg",
                bindings = listOf(
                    AndroidKeyBinding(
                        id = "k1",
                        keyCode = 24,
                        trigger = "hid:12:233",
                        keyName = "音量 +",
                        single = AndroidActionSpec(AndroidKeyAction.SCROLL_UP),
                    ),
                ),
            )
            val photoBytes = byteArrayOf(0x10, 0x20, 0x30, 0x40)
            val backupJson = AndroidConfigBackup.encodeBackupJson(
                AndroidBackupSnapshot(
                    remotes = listOf(phoneRemote),
                    activeRemoteId = "phone-r1",
                    remappingEnabled = true,
                    cursorSpeedLevel = 2,
                    sourceDevice = "MyPhone",
                ),
            ) { BackupPhotoPayload(photoBytes, "image/jpeg") }

            val target = AndroidConfigBackup.parsePushTarget(status.pairUri).getOrThrow()
            val pushMsg = AndroidConfigBackup.pushBackupOverLan(target, backupJson, BackupImportMode.MERGE).getOrThrow()
            assertTrue(pushMsg.contains("1 只遥控器"))
            assertEquals(1, host.remotes.size)
            assertEquals("phone-r1", host.activeRemoteId)
            assertNotNull(host.lastRestoredPhotoBytes)
            assertEquals(4, host.lastRestoredPhotoBytes!!.size)

            // 4. GET /api/status and GET /api/backup with valid token return imported config
            val statusConn = (URL("http://127.0.0.1:${status.port}/api/status?token=tvpair9988").openConnection() as HttpURLConnection)
            assertEquals(200, statusConn.responseCode)
            val statusBody = statusConn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            assertTrue(statusBody.contains("手机配好的客厅遥控"))

            val dlConn = (URL("http://127.0.0.1:${status.port}/api/backup?token=tvpair9988").openConnection() as HttpURLConnection)
            assertEquals(200, dlConn.responseCode)
            val downloaded = dlConn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            assertEquals(1, AndroidConfigBackup.parseBackupJson(downloaded).getOrThrow().remotes.size)

            // 5. POST /api/control toggles remapping on TV
            val ctrlConn = (URL("http://127.0.0.1:${status.port}/api/control?token=tvpair9988").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            ctrlConn.outputStream.use { it.write("""{"action":"set_remapping","enabled":false}""".toByteArray(StandardCharsets.UTF_8)) }
            assertEquals(200, ctrlConn.responseCode)
            assertFalse(host.remappingEnabled)

            // 6. Remote key learning & Android-pure Mini-Program panel modes API
            val learnStart = (URL("http://127.0.0.1:${status.port}/api/learn/start?token=tvpair9988").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
            }
            assertEquals(200, learnStart.responseCode)
            val learnPoll = (URL("http://127.0.0.1:${status.port}/api/learn/poll?token=tvpair9988").openConnection() as HttpURLConnection)
            assertEquals(200, learnPoll.responseCode)
            assertTrue(learnPoll.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }.contains("菜单键"))

            val savePanel = (URL("http://127.0.0.1:${status.port}/api/panel-modes?token=tvpair9988").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            savePanel.outputStream.use {
                it.write("""{"v":1,"custom_modes":[{"key":"custom_1","name":"电视遥控","components":[]}],"mode_overlays":{}}""".toByteArray(StandardCharsets.UTF_8))
            }
            assertEquals(200, savePanel.responseCode)
            val getPanel = (URL("http://127.0.0.1:${status.port}/api/panel-modes?token=tvpair9988").openConnection() as HttpURLConnection)
            assertEquals(200, getPanel.responseCode)
            assertTrue(getPanel.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }.contains("电视遥控"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun deviceFormModeOverrideWorksForGenericTvBoxes() {
        assertFalse(resolveIsTvModeFlag(DeviceFormMode.AUTO, autoDetectedTv = false))
        assertTrue(resolveIsTvModeFlag(DeviceFormMode.AUTO, autoDetectedTv = true))
        assertTrue(resolveIsTvModeFlag(DeviceFormMode.TV, autoDetectedTv = false))
        assertFalse(resolveIsTvModeFlag(DeviceFormMode.PHONE, autoDetectedTv = true))

        val cmd = buildSafeAdbEnableAccessibilityCommand("192.0.2.10")
        assertTrue(cmd.contains("adb connect 192.0.2.10:5555"))
        assertTrue(cmd.contains(ACCESSIBILITY_SERVICE_COMPONENT))
        assertTrue("Must preserve previous accessibility services", cmd.contains("PREV="))
        assertTrue(cmd.contains("accessibility_enabled 1"))

        assertTrue(
            "Touchpad cursor auto-hide should be brisk (2-5s)",
            org.remotehub.android.service.RemoteAccessibilityService.TOUCHPAD_CURSOR_AUTO_HIDE_MS in 2_000L..5_000L,
        )
        assertEquals(
            33L,
            org.remotehub.android.service.RemoteAccessibilityService.computeCursorFrameIntervalMs(isLowRam = true),
        )
        assertEquals(
            16L,
            org.remotehub.android.service.RemoteAccessibilityService.computeCursorFrameIntervalMs(isLowRam = false),
        )
        assertEquals(64, org.remotehub.android.phoneremote.AndroidPhoneRemoteHost.chooseAppIconSizePx(isLowRam = true))
        assertEquals(96, org.remotehub.android.phoneremote.AndroidPhoneRemoteHost.chooseAppIconSizePx(isLowRam = false))
        assertEquals(24, org.remotehub.android.phoneremote.AndroidPhoneRemoteHost.chooseIconCacheLimit(isLowRam = true))

        // Verify Android server rejects desktop-polluted modes bundles from older clients
        val desktopBundle = mapOf(
            "custom_modes" to listOf(
                mapOf(
                    "key" to "custom_1",
                    "name" to "Mac 面板",
                    "components" to listOf(
                        mapOf("items" to listOf(mapOf("send" to mapOf("kind" to "common", "target" to "finder_search")))),
                    ),
                ),
            ),
        )
        assertTrue(PhoneRemoteServer.containsDesktopOnlyActions(desktopBundle))
        val androidBundle = mapOf(
            "custom_modes" to listOf(
                mapOf(
                    "key" to "custom_1",
                    "name" to "客厅电视",
                    "components" to listOf(
                        mapOf("items" to listOf(mapOf("send" to mapOf("kind" to "common", "target" to "back")))),
                        mapOf("items" to listOf(mapOf("send" to mapOf("kind" to "toggle_app", "target" to "com.ktcp.csvideo")))),
                    ),
                ),
            ),
        )
        assertFalse(PhoneRemoteServer.containsDesktopOnlyActions(androidBundle))
    }

    @Test
    fun postScrollClickGuardSuppressesAccidentalFingerLiftTapsOnly() {
        val guard = PhoneRemoteServer.PostScrollClickGuard(
            suppressWindowMs = 350L,
            cancelMoveThresholdPx = 32f,
        )
        // Before any scroll: normal left-click is allowed
        assertFalse(guard.shouldSuppressClick(connId = 1L, button = "left", clicks = 1, nowMs = 1_000L))

        // Immediately after two-finger wheel scroll (e.g. staggered finger lift 80ms later): suppressed
        guard.onWheel(connId = 1L, nowMs = 2_000L)
        assertTrue(guard.shouldSuppressClick(connId = 1L, button = "left", clicks = 1, nowMs = 2_080L))
        // Minor finger jitter (< 32px) before lift is still suppressed
        guard.onMove(connId = 1L, dx = 8, dy = -6)
        assertTrue(guard.shouldSuppressClick(connId = 1L, button = "left", clicks = 1, nowMs = 2_250L))
        // Right-click (Back) and double-click are never suppressed
        assertFalse(guard.shouldSuppressClick(connId = 1L, button = "right", clicks = 1, nowMs = 2_100L))
        assertFalse(guard.shouldSuppressClick(connId = 1L, button = "left", clicks = 2, nowMs = 2_100L))
        // Different client connection is unaffected
        assertFalse(guard.shouldSuppressClick(connId = 2L, button = "left", clicks = 1, nowMs = 2_100L))
        // After cooldown window expires: deliberate in-place left-click works normally
        assertFalse(guard.shouldSuppressClick(connId = 1L, button = "left", clicks = 1, nowMs = 2_360L))

        // Deliberate cursor movement after scroll immediately re-enables clicking
        guard.onWheel(connId = 1L, nowMs = 3_000L)
        guard.onMove(connId = 1L, dx = 36, dy = 10)
        assertFalse(guard.shouldSuppressClick(connId = 1L, button = "left", clicks = 1, nowMs = 3_120L))
    }

    @Test
    fun wheelSwipeSegmentAlwaysExceedsTouchSlopEvenAtScreenEdges() {
        val minSwipe = 152f
        // Near bottom edge scrolling down (dy > 0): start shifts up so distance stays >= minSwipe
        val downNearBottom = org.remotehub.android.service.RemoteAccessibilityService.computeWheelSwipeSegment(
            cx = 960f, cy = 1060f, screenW = 1920f, screenH = 1080f, dx = 0, dy = 40, minSwipePx = minSwipe,
        )
        assertTrue("Downward swipe must stay positive", downNearBottom.endY > downNearBottom.startY)
        assertTrue(
            "Downward swipe distance must be >= minSwipe",
            (downNearBottom.endY - downNearBottom.startY) >= minSwipe - 0.5f,
        )
        assertTrue(downNearBottom.endY <= 1080f - 32f + 0.5f)

        // Near top edge scrolling up (dy < 0): start shifts down so distance stays >= minSwipe
        val upNearTop = org.remotehub.android.service.RemoteAccessibilityService.computeWheelSwipeSegment(
            cx = 960f, cy = 10f, screenW = 1920f, screenH = 1080f, dx = 0, dy = -40, minSwipePx = minSwipe,
        )
        assertTrue("Upward swipe must move upward", upNearTop.endY < upNearTop.startY)
        assertTrue(
            "Upward swipe distance must be >= minSwipe",
            (upNearTop.startY - upNearTop.endY) >= minSwipe - 0.5f,
        )
        assertTrue(upNearTop.endY >= 32f - 0.5f)

        // Near left edge scrolling right-to-left (dx > 0): keeps full horizontal swipe distance
        val leftNearEdge = org.remotehub.android.service.RemoteAccessibilityService.computeWheelSwipeSegment(
            cx = 20f, cy = 540f, screenW = 1920f, screenH = 1080f, dx = 50, dy = 0, minSwipePx = minSwipe,
        )
        assertTrue("Horizontal swipe must stay >= minSwipe", (leftNearEdge.startX - leftNearEdge.endX) >= minSwipe - 0.5f)
        assertTrue(leftNearEdge.endX >= 32f - 0.5f)
    }
}
