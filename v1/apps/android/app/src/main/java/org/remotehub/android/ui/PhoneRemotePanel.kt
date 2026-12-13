package org.remotehub.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.remotehub.android.R
import org.remotehub.android.core.AndroidSessionUiState
import org.remotehub.android.phoneremote.QrCodeEncoder

/**
 * Adds crisp, TV-friendly D-pad focus highlight border & click support without altering phone visuals.
 */
fun Modifier.tvFocusHighlight(
    shape: Shape = RoundedCornerShape(14.dp),
    onClick: (() -> Unit)? = null,
): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val base = this
        .clip(shape)
        .onFocusChanged { focused = it.isFocused }
        .then(
            if (focused) {
                Modifier
                    .border(2.5.dp, RhTokens.Accent, shape)
                    .background(RhTokens.AccentSoft.copy(alpha = 0.45f), shape)
            } else {
                Modifier
            }
        )
    if (onClick != null) {
        base.clickable(onClick = onClick)
    } else {
        base.focusable()
    }
}

/**
 * Full-page panel for controlling this Android phone / Android TV from the "飞鼠遥控器" WeChat Mini-Program.
 * Responsive: two-column layout on TV/landscape wide screens, stacked cards on phones.
 */
@Composable
fun PhoneRemoteControlTab(
    state: AndroidSessionUiState,
    isWideLayout: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onRegenerateToken: () -> Unit,
    onDisconnectAll: () -> Unit,
    onRefreshStatus: () -> Unit,
    onOpenAccessibilityGuide: () -> Unit,
) {
    val pr = state.phoneRemoteStatus
    LaunchedEffect(Unit) {
        onRefreshStatus()
    }

    val scroll = rememberScrollState()
    val horizontalPad = if (isWideLayout) 28.dp else 16.dp
    val maxContentWidth = if (isWideLayout) 1020.dp else 640.dp

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = maxContentWidth)
                .verticalScroll(scroll)
                .padding(horizontal = horizontalPad, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = if (state.isTvMode) "微信扫码控电视" else "微信扫码控本机",
                        fontSize = if (isWideLayout) 26.sp else 24.sp,
                        fontWeight = FontWeight.Bold,
                        color = RhTokens.InkPrimary,
                    )
                    Text(
                        text = "同一 Wi-Fi 下用「飞鼠遥控器」微信小程序扫码，把另一台手机变成无线鼠标、键盘和遥控器",
                        fontSize = 13.sp,
                        color = RhTokens.InkSecondary,
                    )
                }
            }

            // Master switch + live status card
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = RhTokens.Canvas,
                border = BorderStroke(0.75.dp, RhTokens.Divider),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .tvFocusHighlight(RoundedCornerShape(12.dp)) {
                                onToggleEnabled(!pr.running)
                            }
                            .padding(vertical = 4.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = "开启局域网微信扫码被控",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = RhTokens.InkPrimary,
                            )
                            Text(
                                text = if (pr.running) {
                                    if (pr.hostIp.isNotBlank()) "运行中 · ${pr.hostIp}:${pr.port}"
                                    else "服务已启动 · 请确认本机已连接 Wi-Fi 或网线"
                                } else {
                                    "开启后可在后台持续接收另一台手机的触控、打字和按键指令"
                                },
                                fontSize = 13.sp,
                                color = if (pr.running) RhTokens.Good else RhTokens.InkSecondary,
                            )
                        }
                        Switch(
                            checked = pr.running,
                            onCheckedChange = onToggleEnabled,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = RhTokens.Good,
                            ),
                        )
                    }

                    if (!state.accessibilityEnabled) {
                        HorizontalDivider(color = RhTokens.Divider, thickness = 0.75.dp)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(RhTokens.WarnSoft)
                                .tvFocusHighlight(RoundedCornerShape(12.dp), onClick = onOpenAccessibilityGuide)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                Text(
                                    text = "还需要开启无障碍服务",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = RhTokens.Warn,
                                )
                                Text(
                                    text = if (state.isTvMode) {
                                        "开启后才能在电视上移动鼠标、点击、滑动和发文字；部分国产电视需在「设置 → 通用/安全/无障碍」里找到 10RemoteHub"
                                    } else {
                                        "未开启时只能连上但无法执行点击、滑动和打字"
                                    },
                                    fontSize = 12.sp,
                                    color = RhTokens.InkPrimary,
                                )
                            }
                            Text(
                                text = "去开启 →",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = RhTokens.Accent,
                            )
                        }
                    }

                    if (pr.running) {
                        HorizontalDivider(color = RhTokens.Divider, thickness = 0.75.dp)
                        val authedClients = pr.clients.filter { it.authed }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(9.dp)
                                        .clip(CircleShape)
                                        .background(if (authedClients.isNotEmpty()) RhTokens.Good else RhTokens.Accent),
                                )
                                Text(
                                    text = if (authedClients.isEmpty()) {
                                        "等待手机扫码连接…"
                                    } else {
                                        "已连接 ${authedClients.size} 台手机（${authedClients.joinToString("、") { it.peer }}）"
                                    },
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = RhTokens.InkPrimary,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = onRefreshStatus,
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Text("刷新地址", fontSize = 12.sp)
                                }
                                if (authedClients.isNotEmpty()) {
                                    OutlinedButton(
                                        onClick = onDisconnectAll,
                                        shape = RoundedCornerShape(10.dp),
                                    ) {
                                        Text("断开全部", fontSize = 12.sp, color = RhTokens.Danger)
                                    }
                                }
                            }
                        }
                    }

                    if (!pr.lastError.isNullOrBlank()) {
                        Text(
                            text = pr.lastError,
                            fontSize = 12.sp,
                            color = RhTokens.Danger,
                        )
                    }
                }
            }

            // Two-step QR pairing area
            if (pr.running) {
                if (isWideLayout) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        StepOneMiniProgramCard(
                            modifier = Modifier.weight(1f),
                            qrSize = 176.dp,
                        )
                        StepTwoPairQrCard(
                            modifier = Modifier.weight(1f),
                            pairUri = pr.pairUri,
                            hostIp = pr.hostIp,
                            port = pr.port,
                            token = pr.token,
                            qrSize = 176.dp,
                            onRegenerateToken = onRegenerateToken,
                        )
                    }
                } else {
                    StepOneMiniProgramCard(
                        modifier = Modifier.fillMaxWidth(),
                        qrSize = 180.dp,
                    )
                    StepTwoPairQrCard(
                        modifier = Modifier.fillMaxWidth(),
                        pairUri = pr.pairUri,
                        hostIp = pr.hostIp,
                        port = pr.port,
                        token = pr.token,
                        qrSize = 188.dp,
                        onRegenerateToken = onRegenerateToken,
                    )
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = RhTokens.Canvas,
                    border = BorderStroke(0.75.dp, RhTokens.Divider),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "打开上方开关，立即生成连接二维码",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = RhTokens.InkPrimary,
                        )
                        Text(
                            text = "所有数据只在你家局域网内直连传输，不经过外网服务器。",
                            fontSize = 13.sp,
                            color = RhTokens.InkSecondary,
                            textAlign = TextAlign.Center,
                        )
                        Button(
                            onClick = { onToggleEnabled(true) },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = RhTokens.Accent),
                        ) {
                            Text("立即开启扫码遥控", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            // Web config & phone-to-TV wireless migration card
            if (pr.running && pr.hostIp.isNotBlank()) {
                val ctx = LocalContext.current
                val webUrl = pr.webConfigUrl.ifBlank { "http://${pr.hostIp}:${pr.port}/?token=${pr.token}" }
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = RhTokens.Canvas,
                    border = BorderStroke(0.75.dp, RhTokens.Divider),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "手机传配置给本机 · 网页配置后台",
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = RhTokens.InkPrimary,
                            )
                            OutlinedButton(
                                onClick = {
                                    runCatching {
                                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        cm?.setPrimaryClip(ClipData.newPlainText("10RemoteHub Web URL", webUrl))
                                        Toast.makeText(ctx, "已复制网页配置地址", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Text("复制网址", fontSize = 12.sp)
                            }
                        }
                        Text(
                            text = webUrl,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            color = RhTokens.Accent,
                        )
                        Text(
                            text = "• 另一台手机推送：在配好遥控器的手机里打开「设置 → 配置备份与迁移 → 无线推送到电视」，填入地址 ${pr.hostIp}:${pr.port} 与配对码 ${pr.token}，含按键照片直接传过来。",
                            fontSize = 12.5.sp,
                            color = RhTokens.InkSecondary,
                        )
                        Text(
                            text = "• 浏览器全功能后台（iPhone / 安卓 / 电脑免装 App）：同一 Wi-Fi 下打开上方网址，即可给实体遥控器拍照、实时录键、编辑纯净安卓/电视版小程序面板，或上传下载 .json 备份。",
                            fontSize = 12.5.sp,
                            color = RhTokens.InkSecondary,
                        )
                    }
                }
            }

            // WeChat AI Xiaowei voice control tip card
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = RhTokens.Canvas,
                border = BorderStroke(0.75.dp, RhTokens.Divider),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "支持微信 AI 助手「小微」一句话遥控",
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = RhTokens.InkPrimary,
                    )
                    Text(
                        text = "配对一次后，在手机微信底部最左边「微信」聊天页点左上角进入负一屏「小微」，不用打开小程序就能直接语音/文字控制（需微信 8.0.79+，入口随微信逐步开放）。",
                        fontSize = 12.5.sp,
                        color = RhTokens.InkSecondary,
                    )
                    Text(
                        text = "示例：「用飞鼠遥控器打开电视上的 B 站」「把电视音量调大 3 格」「电视返回上一页」「打开 Mac 电脑的音乐」。",
                        fontSize = 12.5.sp,
                        color = RhTokens.Accent,
                    )
                }
            }

            // Capabilities summary card
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = RhTokens.Canvas,
                border = BorderStroke(0.75.dp, RhTokens.Divider),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "连上后可以在小程序里这样控",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = RhTokens.InkPrimary,
                    )
                    Text(
                        text = "• 触控板 / 飞鼠：滑动屏幕移动光标，左键点按/双击，按住拖拽，右键返回，中键回桌面，双指上下滑屏",
                        fontSize = 12.5.sp,
                        color = RhTokens.InkSecondary,
                    )
                    Text(
                        text = "• 手机打字输入：在小程序输入框打字（或直接用手机语音输入），一键发到本机搜索框/聊天框",
                        fontSize = 12.5.sp,
                        color = RhTokens.InkSecondary,
                    )
                    Text(
                        text = "• 方向键 / 音量 / 媒体 / 一键打开本机应用：无需找原装遥控器",
                        fontSize = 12.5.sp,
                        color = RhTokens.InkSecondary,
                    )
                    Text(
                        text = "• 手机小程序直接编按钮：控安卓手机或电视时，点小程序「管理配置」即可拖拽编排（每次进编辑自动拉取本机已装 App，保存存回本机）",
                        fontSize = 12.5.sp,
                        color = RhTokens.InkSecondary,
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun StepOneMiniProgramCard(
    modifier: Modifier = Modifier,
    qrSize: Dp,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = RhTokens.Canvas,
        border = BorderStroke(0.75.dp, RhTokens.Divider),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "第 1 步 · 微信扫一扫打开小程序",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = RhTokens.InkPrimary,
            )
            Box(
                modifier = Modifier
                    .size(qrSize)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White)
                    .padding(10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = painterResource(id = R.drawable.phone_mp_code),
                    contentDescription = "飞鼠遥控器微信小程序码",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Text(
                text = "用另一台手机微信「扫一扫」进入「飞鼠遥控器」小程序（用过的可直接从微信下拉最近使用里打开）",
                fontSize = 12.sp,
                color = RhTokens.InkSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun StepTwoPairQrCard(
    modifier: Modifier = Modifier,
    pairUri: String,
    hostIp: String,
    port: Int,
    token: String,
    qrSize: Dp,
    onRegenerateToken: () -> Unit,
) {
    val qrMatrix = remember(pairUri) {
        if (pairUri.isNotBlank()) QrCodeEncoder.encode(pairUri) else null
    }
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = RhTokens.Canvas,
        border = BorderStroke(0.75.dp, RhTokens.Divider),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "第 2 步 · 在小程序里点「扫码连接」",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = RhTokens.InkPrimary,
            )
            if (qrMatrix != null) {
                Box(
                    modifier = Modifier
                        .size(qrSize)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White)
                        .padding(10.dp),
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
            } else {
                Box(
                    modifier = Modifier
                        .size(qrSize)
                        .clip(RoundedCornerShape(14.dp))
                        .background(RhTokens.SubtleFill),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "未获取到局域网 IP\n请连接 Wi-Fi 或网线",
                        fontSize = 13.sp,
                        color = RhTokens.InkSecondary,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            if (hostIp.isNotBlank()) {
                Text(
                    text = "手动地址：$hostIp:$port · 配对码 $token",
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = RhTokens.InkSecondary,
                    textAlign = TextAlign.Center,
                )
            }
            OutlinedButton(
                onClick = onRegenerateToken,
                shape = RoundedCornerShape(10.dp),
            ) {
                Text("换新配对码", fontSize = 12.5.sp)
            }
        }
    }
}
