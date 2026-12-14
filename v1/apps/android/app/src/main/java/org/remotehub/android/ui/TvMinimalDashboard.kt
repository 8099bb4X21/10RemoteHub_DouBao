package org.remotehub.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.remotehub.android.core.AndroidSessionUiState
import org.remotehub.android.core.DeviceFormMode
import org.remotehub.android.phoneremote.QrCodeEncoder

/**
 * First-run 1-step selector so TV boxes running phone-ROM AOSP can immediately choose TV mode,
 * while normal phones confirm phone mode in one tap. Auto-detected type is pre-selected.
 */
@Composable
fun DeviceRoleSetupScreen(
    autoDetectedTv: Boolean,
    onConfirmMode: (DeviceFormMode) -> Unit,
) {
    var selected by remember {
        mutableStateOf(if (autoDetectedTv) DeviceFormMode.TV else DeviceFormMode.PHONE)
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = RhTokens.GroupedBg,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 620.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "欢迎使用 10RemoteHub",
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        color = RhTokens.InkPrimary,
                    )
                    Text(
                        text = "第 1 步：请确认这台设备的类型（随时可在「设置」里切换）",
                        fontSize = 14.sp,
                        color = RhTokens.InkSecondary,
                    )
                }

                DeviceRoleOptionCard(
                    title = "手机 / 平板",
                    badge = if (!autoDetectedTv) "已自动识别" else null,
                    description = "在本机直接给遥控器拍照、点图学键、刷视频、开虚拟鼠标或框选导航，也可以无线把配置推给电视。",
                    selected = selected == DeviceFormMode.PHONE,
                    onClick = { selected = DeviceFormMode.PHONE },
                )

                DeviceRoleOptionCard(
                    title = "安卓电视 / 电视盒子",
                    badge = if (autoDetectedTv) "已自动识别" else null,
                    description = "一屏全览极简大屏，自动开启局域网二维码：用 iPhone / 安卓手机浏览器扫码就能拍照、远程录遥控器按键、配应用和小程序面板，不用在电视上打字。",
                    selected = selected == DeviceFormMode.TV,
                    onClick = { selected = DeviceFormMode.TV },
                )

                Button(
                    onClick = { onConfirmMode(selected) },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = RhTokens.Accent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .tvFocusHighlight(RoundedCornerShape(14.dp)),
                ) {
                    Text(
                        text = if (selected == DeviceFormMode.TV) "进入电视大屏模式" else "进入手机 / 平板模式",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun DeviceRoleOptionCard(
    title: String,
    badge: String?,
    description: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (selected) RhTokens.AccentSoft else RhTokens.Canvas,
        border = BorderStroke(if (selected) 2.dp else 0.75.dp, if (selected) RhTokens.Accent else RhTokens.Divider),
        modifier = Modifier
            .fillMaxWidth()
            .tvFocusHighlight(RoundedCornerShape(16.dp), onClick = onClick),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(if (selected) RhTokens.Accent else RhTokens.SubtleFill),
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) {
                        Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(Color.White))
                    }
                }
                Text(
                    text = title,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = RhTokens.InkPrimary,
                )
                if (!badge.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(99.dp),
                        color = RhTokens.GoodSoft,
                    ) {
                        Text(
                            text = badge,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = RhTokens.Good,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
            }
            Text(
                text = description,
                fontSize = 13.5.sp,
                color = RhTokens.InkSecondary,
                lineHeight = 20.sp,
            )
        }
    }
}

/**
 * Single-screen zero-scroll adaptive Android TV dashboard:
 * Fits 100% inside one screen regardless of resolution or aspect ratio (720p/1080p/4K TV,
 * landscape tablet/phone, or portrait phone preview) by dynamically scaling the QR code and
 * adapting density cleanly with zero outer scrolling and zero clipped cards.
 */
@Composable
fun TvMinimalDashboard(
    state: AndroidSessionUiState,
    onTogglePhoneRemote: (Boolean) -> Unit,
    onRegenerateToken: () -> Unit,
    onRefreshPhoneRemoteStatus: () -> Unit,
    onToggleRemapping: (Boolean) -> Unit,
    onSelectRemote: (String) -> Unit,
    onOpenAccessibilityGuide: () -> Unit,
    onOpenBluetoothSettings: () -> Unit,
    onOpenMiniProgramControl: () -> Unit,
    onOpenLocalSettings: () -> Unit,
    onSwitchToPhoneMode: () -> Unit,
) {
    val pr = state.phoneRemoteStatus
    LaunchedEffect(Unit) {
        onRefreshPhoneRemoteStatus()
        if (!pr.running) {
            onTogglePhoneRemote(true)
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = RhTokens.GroupedBg,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            val screenHeight = maxHeight
            val wide = maxWidth >= 560.dp
            val ultraTightHeight = screenHeight < 460.dp
            val tightHeight = screenHeight < 560.dp
            val outerPadH = if (wide) 22.dp else 14.dp
            val outerPadV = if (ultraTightHeight) 8.dp else if (tightHeight) 10.dp else 14.dp
            val sectionGap = if (ultraTightHeight) 8.dp else 10.dp

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = outerPadH, vertical = outerPadV),
                verticalArrangement = Arrangement.spacedBy(sectionGap),
            ) {
                // Single-line compact top bar (no truncation on phones or TVs)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(
                        modifier = Modifier.weight(1f).padding(end = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = if (wide) "10RemoteHub · 电视大屏模式" else "电视大屏模式",
                            fontSize = if (wide && !ultraTightHeight) 22.sp else 19.sp,
                            fontWeight = FontWeight.Bold,
                            color = RhTokens.InkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!tightHeight) {
                            Text(
                                text = "手机浏览器扫码完成全部配置，不用在电视打字",
                                fontSize = 12.sp,
                                color = RhTokens.InkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = onSwitchToPhoneMode,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier
                            .height(if (ultraTightHeight) 32.dp else 36.dp)
                            .tvFocusHighlight(RoundedCornerShape(10.dp)),
                    ) {
                        Text("切回手机模式", fontSize = 12.sp, maxLines = 1)
                    }
                }

                if (wide) {
                    // Landscape TV / Tablet / Landscape Phone: 2 balanced columns locked to 100% height
                    Row(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(sectionGap),
                    ) {
                        TvWebConfigQrCard(
                            modifier = Modifier.weight(0.92f).fillMaxHeight(),
                            state = state,
                            ultraCompact = ultraTightHeight,
                            compact = tightHeight,
                            onTogglePhoneRemote = onTogglePhoneRemote,
                            onRegenerateToken = onRegenerateToken,
                            onRefreshPhoneRemoteStatus = onRefreshPhoneRemoteStatus,
                        )
                        TvWideRightColumn(
                            modifier = Modifier.weight(1.12f).fillMaxHeight(),
                            state = state,
                            ultraCompact = ultraTightHeight,
                            compact = tightHeight,
                            onToggleRemapping = onToggleRemapping,
                            onSelectRemote = onSelectRemote,
                            onOpenAccessibilityGuide = onOpenAccessibilityGuide,
                            onOpenBluetoothSettings = onOpenBluetoothSettings,
                            onOpenMiniProgramControl = onOpenMiniProgramControl,
                            onOpenLocalSettings = onOpenLocalSettings,
                        )
                    }
                } else {
                    // Portrait phone preview: strictly 1 screen, zero vertical scroll
                    Column(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        TvWebConfigQrCard(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            state = state,
                            ultraCompact = screenHeight < 620.dp,
                            compact = screenHeight < 720.dp,
                            onTogglePhoneRemote = onTogglePhoneRemote,
                            onRegenerateToken = onRegenerateToken,
                            onRefreshPhoneRemoteStatus = onRefreshPhoneRemoteStatus,
                        )
                        TvCompactStatusCard(
                            state = state,
                            singleRow = false,
                            compact = true,
                            onToggleRemapping = onToggleRemapping,
                            onOpenAccessibilityGuide = onOpenAccessibilityGuide,
                        )
                        TvCompactRemotesStripCard(
                            state = state,
                            onSelectRemote = onSelectRemote,
                            onOpenMiniProgramControl = onOpenMiniProgramControl,
                        )
                        TvQuickActionsDock(
                            compact = true,
                            onOpenMiniProgramControl = onOpenMiniProgramControl,
                            onOpenBluetoothSettings = onOpenBluetoothSettings,
                            onOpenLocalSettings = onOpenLocalSettings,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TvWebConfigQrCard(
    modifier: Modifier,
    state: AndroidSessionUiState,
    ultraCompact: Boolean,
    compact: Boolean,
    onTogglePhoneRemote: (Boolean) -> Unit,
    onRegenerateToken: () -> Unit,
    onRefreshPhoneRemoteStatus: () -> Unit,
) {
    val pr = state.phoneRemoteStatus
    val webUrl = remember(pr.hostIp, pr.port, pr.token, pr.webConfigUrl) {
        pr.webConfigUrl.ifBlank {
            if (pr.hostIp.isNotBlank()) "http://${pr.hostIp}:${pr.port}/?token=${pr.token}" else ""
        }
    }
    val qrMatrix = remember(webUrl) {
        if (webUrl.isNotBlank()) QrCodeEncoder.encode(webUrl) else null
    }
    val cardPad = if (ultraCompact) 10.dp else if (compact) 12.dp else 16.dp
    val gap = if (ultraCompact) 4.dp else if (compact) 6.dp else 9.dp

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = RhTokens.Canvas,
        border = BorderStroke(0.75.dp, RhTokens.Divider),
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(cardPad),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            Text(
                text = "手机浏览器扫码配置",
                fontSize = if (ultraCompact) 14.5.sp else 16.5.sp,
                fontWeight = FontWeight.Bold,
                color = RhTokens.InkPrimary,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!ultraCompact) {
                Text(
                    text = "iPhone / 安卓 / 电脑同一 Wi-Fi 扫码免装 App，拍照传图、远程录键、编面板",
                    fontSize = 11.5.sp,
                    color = RhTokens.InkSecondary,
                    textAlign = TextAlign.Center,
                    maxLines = if (compact) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Auto-scaling QR container: automatically expands/shrinks to exact remaining viewport space
            BoxWithConstraints(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                val side = minOf(maxWidth, maxHeight).coerceIn(84.dp, 260.dp)
                if (pr.running && qrMatrix != null) {
                    Box(
                        modifier = Modifier
                            .size(side)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White)
                            .padding(if (ultraCompact) 5.dp else 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val quiet = 4
                            val dim = qrMatrix.size + quiet * 2
                            val cell = minOf(size.width, size.height) / dim.toFloat()
                            val offsetX = (size.width - cell * dim) / 2f
                            val offsetY = (size.height - cell * dim) / 2f
                            drawRect(color = Color.White, size = size)
                            val darkColor = Color(0xFF111827)
                            for (r in 0 until qrMatrix.size) {
                                for (c in 0 until qrMatrix.size) {
                                    if (qrMatrix.isDark(r, c)) {
                                        drawRect(
                                            color = darkColor,
                                            topLeft = Offset(
                                                offsetX + (c + quiet) * cell,
                                                offsetY + (r + quiet) * cell,
                                            ),
                                            size = Size(cell + 0.5f, cell + 0.5f),
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else if (pr.running) {
                    Box(
                        modifier = Modifier
                            .size(side)
                            .clip(RoundedCornerShape(12.dp))
                            .background(RhTokens.SubtleFill)
                            .padding(10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "未获取到局域网 IP\n请连上 Wi-Fi 或网线",
                            fontSize = 12.sp,
                            color = RhTokens.InkSecondary,
                            textAlign = TextAlign.Center,
                        )
                    }
                } else {
                    Button(
                        onClick = { onTogglePhoneRemote(true) },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = RhTokens.Accent),
                        modifier = Modifier.tvFocusHighlight(RoundedCornerShape(12.dp)),
                    ) {
                        Text("开启局域网网页配置", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            if (pr.running && pr.hostIp.isNotBlank()) {
                Text(
                    text = "${pr.hostIp}:${pr.port}  ·  配对码 ${pr.token}",
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = RhTokens.Accent,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (pr.running) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = onRefreshPhoneRemoteStatus,
                        shape = RoundedCornerShape(9.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        modifier = Modifier
                            .height(if (ultraCompact) 30.dp else 34.dp)
                            .tvFocusHighlight(RoundedCornerShape(9.dp)),
                    ) {
                        Text("刷新地址", fontSize = 11.5.sp)
                    }
                    OutlinedButton(
                        onClick = onRegenerateToken,
                        shape = RoundedCornerShape(9.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        modifier = Modifier
                            .height(if (ultraCompact) 30.dp else 34.dp)
                            .tvFocusHighlight(RoundedCornerShape(9.dp)),
                    ) {
                        Text("换新配对码", fontSize = 11.5.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun TvWideRightColumn(
    modifier: Modifier,
    state: AndroidSessionUiState,
    ultraCompact: Boolean,
    compact: Boolean,
    onToggleRemapping: (Boolean) -> Unit,
    onSelectRemote: (String) -> Unit,
    onOpenAccessibilityGuide: () -> Unit,
    onOpenBluetoothSettings: () -> Unit,
    onOpenMiniProgramControl: () -> Unit,
    onOpenLocalSettings: () -> Unit,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(if (ultraCompact) 8.dp else 10.dp),
    ) {
        TvCompactStatusCard(
            state = state,
            singleRow = ultraCompact,
            compact = compact,
            onToggleRemapping = onToggleRemapping,
            onOpenAccessibilityGuide = onOpenAccessibilityGuide,
        )

        // Remotes card fills remaining height cleanly without clipping on ANY screen height.
        // Shows both physical Bluetooth/USB remotes AND live WeChat Mini-Program remote status.
        val pr = state.phoneRemoteStatus
        val authedClients = pr.clients.filter { it.authed }
        val showWeChatTile = pr.running || authedClients.isNotEmpty()
        val totalRemotesCount = state.remotes.size + if (showWeChatTile) 1 else 0
        val weChatMeta = when {
            authedClients.isNotEmpty() -> "${authedClients.joinToString("、") { it.peer }} · 触控/打字"
            pr.running -> "微信小程序 · 点此看码连接"
            else -> "未开启"
        }
        val weChatBadge = when {
            authedClients.isNotEmpty() -> "已连 ${authedClients.size} 台"
            pr.running -> "等待扫码"
            else -> null
        }

        Surface(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = RhTokens.Canvas,
            border = BorderStroke(0.75.dp, RhTokens.Divider),
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = if (ultraCompact) 8.dp else 12.dp),
                verticalArrangement = Arrangement.spacedBy(if (ultraCompact) 6.dp else 8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "我的遥控器（$totalRemotesCount）",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = RhTokens.InkPrimary,
                    )
                    if (totalRemotesCount > 1) {
                        Text(
                            text = if (ultraCompact) "左右滑切换" else "点击切换",
                            fontSize = 11.sp,
                            color = RhTokens.InkSecondary,
                        )
                    }
                }
                if (totalRemotesCount == 0) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text(
                            text = "还没有遥控器：用手机扫左侧二维码配实体遥控器，或点下方「微信扫码控」用手机遥控",
                            fontSize = 12.sp,
                            color = RhTokens.InkSecondary,
                            textAlign = TextAlign.Center,
                        )
                    }
                } else if (ultraCompact) {
                    // Ultra-short landscape (e.g. phone rotated sideways): centered single horizontal row so tiles NEVER clip
                    Box(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (showWeChatTile) {
                                TvRemoteTile(
                                    modifier = Modifier.widthIn(min = 148.dp, max = 210.dp),
                                    name = "微信扫码遥控",
                                    meta = weChatMeta,
                                    active = authedClients.isNotEmpty(),
                                    badge = weChatBadge,
                                    highlightGreen = authedClients.isNotEmpty(),
                                    onClick = onOpenMiniProgramControl,
                                )
                            }
                            state.remotes.forEach { remote ->
                                val active = remote.id == state.activeRemoteId
                                TvRemoteTile(
                                    modifier = Modifier.widthIn(min = 132.dp, max = 196.dp),
                                    name = remote.name,
                                    meta = "${if (remote.transport == "usb") "USB" else "蓝牙"} · ${remote.bindings.size} 键",
                                    active = active,
                                    badge = if (active) "当前" else null,
                                    onClick = { onSelectRemote(remote.id) },
                                )
                            }
                        }
                    }
                } else {
                    // Normal TV / tablet (540dp+ height): clean 2-column grid combining WeChat QR remote + physical remotes
                    data class TileItem(
                        val name: String,
                        val meta: String,
                        val active: Boolean,
                        val badge: String?,
                        val green: Boolean,
                        val onClick: () -> Unit,
                    )
                    val items = buildList {
                        if (showWeChatTile) {
                            add(
                                TileItem(
                                    name = "微信扫码遥控",
                                    meta = weChatMeta,
                                    active = authedClients.isNotEmpty(),
                                    badge = weChatBadge,
                                    green = authedClients.isNotEmpty(),
                                    onClick = onOpenMiniProgramControl,
                                )
                            )
                        }
                        state.remotes.forEach { remote ->
                            val active = remote.id == state.activeRemoteId
                            add(
                                TileItem(
                                    name = remote.name,
                                    meta = "${if (remote.transport == "usb") "USB" else "蓝牙"} · ${remote.bindings.size} 键",
                                    active = active,
                                    badge = if (active) "当前" else null,
                                    green = false,
                                    onClick = { onSelectRemote(remote.id) },
                                )
                            )
                        }
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items.chunked(2).forEach { pair ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                pair.forEach { item ->
                                    TvRemoteTile(
                                        modifier = Modifier.weight(1f),
                                        name = item.name,
                                        meta = item.meta,
                                        active = item.active,
                                        badge = item.badge,
                                        highlightGreen = item.green,
                                        onClick = item.onClick,
                                    )
                                }
                                if (pair.size == 1) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                        if (state.remotes.isEmpty()) {
                            Text(
                                text = "要配实体蓝牙 / USB 遥控器，直接用手机扫左侧二维码拍照录键即可。",
                                fontSize = 11.5.sp,
                                color = RhTokens.InkSecondary,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }
            }
        }

        TvQuickActionsDock(
            compact = ultraCompact || compact,
            onOpenMiniProgramControl = onOpenMiniProgramControl,
            onOpenBluetoothSettings = onOpenBluetoothSettings,
            onOpenLocalSettings = onOpenLocalSettings,
        )
    }
}

@Composable
private fun TvCompactStatusCard(
    state: AndroidSessionUiState,
    singleRow: Boolean,
    compact: Boolean,
    onToggleRemapping: (Boolean) -> Unit,
    onOpenAccessibilityGuide: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = RhTokens.Canvas,
        border = BorderStroke(0.75.dp, RhTokens.Divider),
    ) {
        if (singleRow) {
            // Ultra-compact landscape: accessibility status pill + remap toggle side by side on ONE slim row
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (state.accessibilityEnabled) RhTokens.GoodSoft else RhTokens.WarnSoft)
                        .tvFocusHighlight(RoundedCornerShape(10.dp), onClick = onOpenAccessibilityGuide)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(if (state.accessibilityEnabled) RhTokens.Good else RhTokens.Warn),
                        )
                        Text(
                            text = if (state.accessibilityEnabled) "无障碍已开" else "无障碍未开",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (state.accessibilityEnabled) RhTokens.Good else RhTokens.Warn,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = if (state.accessibilityEnabled) "查看 ›" else "去开 ›",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = RhTokens.Accent,
                    )
                }
                Row(
                    modifier = Modifier
                        .tvFocusHighlight(RoundedCornerShape(10.dp)) { onToggleRemapping(!state.remappingEnabled) }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "遥控器改键",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = RhTokens.InkPrimary,
                        maxLines = 1,
                    )
                    Switch(
                        checked = state.remappingEnabled,
                        onCheckedChange = onToggleRemapping,
                        modifier = Modifier
                            .scale(0.85f)
                            .focusProperties { canFocus = false },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = RhTokens.Good,
                        ),
                    )
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = if (compact) 8.dp else 10.dp),
                verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (state.accessibilityEnabled) RhTokens.GoodSoft else RhTokens.WarnSoft)
                        .tvFocusHighlight(RoundedCornerShape(10.dp), onClick = onOpenAccessibilityGuide)
                        .padding(horizontal = 10.dp, vertical = if (compact) 6.dp else 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (state.accessibilityEnabled) RhTokens.Good else RhTokens.Warn),
                        )
                        Text(
                            text = if (state.accessibilityEnabled) "无障碍服务已开启 · 就绪" else "无障碍未开启（必开）",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (state.accessibilityEnabled) RhTokens.Good else RhTokens.Warn,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = if (state.accessibilityEnabled) "查看 ›" else "去开启 ›",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = RhTokens.Accent,
                        maxLines = 1,
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .tvFocusHighlight(RoundedCornerShape(10.dp)) { onToggleRemapping(!state.remappingEnabled) }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "启用遥控器改键",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = RhTokens.InkPrimary,
                            maxLines = 1,
                        )
                        Text(
                            text = if (state.remappingEnabled) "生效中（本界面自动防方向键锁死）" else "已暂停，恢复电视默认键",
                            fontSize = 11.5.sp,
                            color = RhTokens.InkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Switch(
                        checked = state.remappingEnabled,
                        onCheckedChange = onToggleRemapping,
                        modifier = Modifier.focusProperties { canFocus = false },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = RhTokens.Good,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun TvCompactRemotesStripCard(
    state: AndroidSessionUiState,
    onSelectRemote: (String) -> Unit,
    onOpenMiniProgramControl: () -> Unit,
) {
    val pr = state.phoneRemoteStatus
    val authedClients = pr.clients.filter { it.authed }
    val showWeChatTile = pr.running || authedClients.isNotEmpty()
    val totalCount = state.remotes.size + if (showWeChatTile) 1 else 0
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = RhTokens.Canvas,
        border = BorderStroke(0.75.dp, RhTokens.Divider),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "我的遥控器（$totalCount）",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = RhTokens.InkPrimary,
                )
                if (totalCount > 1) {
                    Text("左右滑动切换", fontSize = 11.sp, color = RhTokens.InkSecondary)
                }
            }
            if (totalCount == 0) {
                Text(
                    text = "扫上方二维码配遥控器，或点下方「微信扫码控」",
                    fontSize = 11.5.sp,
                    color = RhTokens.InkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (showWeChatTile) {
                        TvRemoteTile(
                            modifier = Modifier.widthIn(min = 142.dp, max = 200.dp),
                            name = "微信扫码遥控",
                            meta = if (authedClients.isNotEmpty()) "${authedClients.first().peer} · 触控/打字" else "小程序 · 点此看码",
                            active = authedClients.isNotEmpty(),
                            badge = if (authedClients.isNotEmpty()) "已连 ${authedClients.size} 台" else "等待扫码",
                            highlightGreen = authedClients.isNotEmpty(),
                            onClick = onOpenMiniProgramControl,
                        )
                    }
                    state.remotes.forEach { remote ->
                        val active = remote.id == state.activeRemoteId
                        TvRemoteTile(
                            modifier = Modifier.widthIn(min = 128.dp, max = 186.dp),
                            name = remote.name,
                            meta = "${if (remote.transport == "usb") "USB" else "蓝牙"} · ${remote.bindings.size} 键",
                            active = active,
                            badge = if (active) "当前" else null,
                            onClick = { onSelectRemote(remote.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TvRemoteTile(
    modifier: Modifier,
    name: String,
    meta: String,
    active: Boolean,
    badge: String? = if (active) "当前" else null,
    highlightGreen: Boolean = false,
    onClick: () -> Unit,
) {
    val bgColor = when {
        highlightGreen -> RhTokens.GoodSoft
        active -> RhTokens.AccentSoft
        else -> RhTokens.SubtleFill
    }
    val borderColor = when {
        highlightGreen -> RhTokens.Good
        active -> RhTokens.Accent
        else -> RhTokens.Divider
    }
    val accentColor = if (highlightGreen) RhTokens.Good else RhTokens.Accent
    Surface(
        modifier = modifier.tvFocusHighlight(RoundedCornerShape(11.dp), onClick = onClick),
        shape = RoundedCornerShape(11.dp),
        color = bgColor,
        border = BorderStroke(if (active || highlightGreen) 1.5.dp else 0.75.dp, borderColor),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = name,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (active || highlightGreen) accentColor else RhTokens.InkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (!badge.isNullOrBlank()) {
                    Text(
                        text = badge,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = accentColor,
                        maxLines = 1,
                    )
                }
            }
            Text(
                text = meta,
                fontSize = 11.sp,
                color = RhTokens.InkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun TvQuickActionsDock(
    compact: Boolean,
    onOpenMiniProgramControl: () -> Unit,
    onOpenBluetoothSettings: () -> Unit,
    onOpenLocalSettings: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TvQuickDockTile(
            modifier = Modifier.weight(1f),
            title = "微信扫码控",
            subtitle = "手机当鼠标打字",
            compact = compact,
            onClick = onOpenMiniProgramControl,
        )
        TvQuickDockTile(
            modifier = Modifier.weight(1f),
            title = "电视蓝牙",
            subtitle = "配对遥控器",
            compact = compact,
            onClick = onOpenBluetoothSettings,
        )
        TvQuickDockTile(
            modifier = Modifier.weight(1f),
            title = "更多设置",
            subtitle = "更新与权限",
            compact = compact,
            onClick = onOpenLocalSettings,
        )
    }
}

@Composable
private fun TvQuickDockTile(
    modifier: Modifier,
    title: String,
    subtitle: String,
    compact: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = modifier.tvFocusHighlight(RoundedCornerShape(14.dp), onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = RhTokens.Canvas,
        border = BorderStroke(0.75.dp, RhTokens.Divider),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = if (compact) 7.dp else 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                fontSize = if (compact) 12.5.sp else 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = RhTokens.InkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                fontSize = 10.5.sp,
                color = RhTokens.InkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
