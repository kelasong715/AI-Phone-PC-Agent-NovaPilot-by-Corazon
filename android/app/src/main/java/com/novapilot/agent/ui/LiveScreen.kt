package com.novapilot.agent.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.novapilot.agent.app.AppController
import com.novapilot.agent.core.AppSettings
import com.novapilot.agent.core.LiveLogEntry
import com.novapilot.agent.core.LivePhase
import com.novapilot.agent.core.LiveSpeaker
import com.novapilot.agent.core.LiveTransportMode
import com.novapilot.agent.core.LiveUiState
import com.novapilot.agent.ui.components.GlassDivider
import com.novapilot.agent.ui.components.GradientButton
import com.novapilot.agent.ui.components.GradientTitle
import com.novapilot.agent.ui.components.NovaCard
import com.novapilot.agent.ui.components.OutlineButton
import com.novapilot.agent.ui.components.StatusPill
import com.novapilot.agent.ui.theme.NovaColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

@Composable
fun LiveScreen(
    controller: AppController,
    settings: AppSettings,
    state: LiveUiState,
    accessibilityConnected: Boolean,
    onGoSettings: () -> Unit,
    onGoControlCenter: () -> Unit,
    showSnackbar: (String) -> Unit
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    var input by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()

    val micGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            val error = controller.enableLiveVoice()
            if (error != null) showSnackbar(error)
        } else {
            showSnackbar("未授权麦克风，可继续用文字指令实时操控。")
        }
    }
    val requestVoice: () -> Unit = {
        if (micGranted) {
            val error = controller.enableLiveVoice()
            if (error != null) showSnackbar(error)
        } else {
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    val beginSession: (String?) -> Unit = { initial ->
        val error = controller.startLive(initial)
        if (error != null) {
            showSnackbar(error)
        } else if (settings.liveContinuousVoice && !micGranted) {
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    val submit: () -> Unit = {
        val text = input.trim()
        if (state.active) {
            if (text.isNotEmpty()) {
                controller.submitLiveInstruction(text)
                input = ""
                focusManager.clearFocus()
            }
        } else {
            beginSession(text.takeIf { it.isNotEmpty() })
            input = ""
            focusManager.clearFocus()
        }
    }

    LaunchedEffect(state.transcript.size) {
        if (state.transcript.isNotEmpty()) {
            val total = listState.layoutInfo.totalItemsCount
            if (total > 0) runCatching { listState.animateScrollToItem(total - 1) }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(top = 14.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                GradientTitle("实时互动", fontSize = 26)
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "Skydive 风格 · 边说边做 · 随时打断 · 屏幕标注",
                    color = NovaColors.TextSecondary,
                    fontSize = 12.sp
                )
            }
            StatusPill(
                text = when {
                    state.active -> state.transport.shortLabel
                    accessibilityConnected -> "就绪"
                    else -> "需无障碍"
                },
                color = when {
                    state.active -> livePhaseColor(state.phase)
                    accessibilityConnected -> NovaColors.Success
                    else -> NovaColors.Warning
                }
            )
            Spacer(Modifier.width(4.dp))
            IconButton(onClick = onGoSettings) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = "实时互动设置",
                    tint = NovaColors.TextSecondary
                )
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(bottom = 10.dp)
        ) {
            if (!accessibilityConnected) {
                item(key = "accessibility_banner") {
                    NovaCard(contentPadding = PaddingValues(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.Warning,
                                contentDescription = null,
                                tint = NovaColors.Warning,
                                modifier = Modifier.size(19.dp)
                            )
                            Spacer(Modifier.width(9.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "还没有开启无障碍服务",
                                    color = NovaColors.TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    "实时互动需要读取屏幕与执行点击，请先到操控中心开启。",
                                    color = NovaColors.TextMuted,
                                    fontSize = 11.sp
                                )
                            }
                            OutlineButton(
                                text = "去开启",
                                onClick = onGoControlCenter,
                                height = 36.dp,
                                tint = NovaColors.Cyan,
                                borderColor = NovaColors.Cyan.copy(alpha = 0.45f)
                            )
                        }
                    }
                }
            }

            item(key = "hero") {
                if (state.active) {
                    ActiveStatusCard(
                        controller = controller,
                        settings = settings,
                        state = state,
                        micGranted = micGranted,
                        onRequestVoice = requestVoice,
                        onGoSettings = onGoSettings
                    )
                } else {
                    IdleHeroCard(
                        controller = controller,
                        settings = settings,
                        accessibilityConnected = accessibilityConnected,
                        onGoControlCenter = onGoControlCenter,
                        onGoSettings = onGoSettings,
                        onStart = { beginSession(null) },
                        onStartWith = { instruction -> beginSession(instruction) }
                    )
                }
            }

            if (state.transcript.isNotEmpty()) {
                item(key = "log_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "实时记录",
                            color = NovaColors.TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "清空",
                            color = NovaColors.TextMuted,
                            fontSize = 11.5.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { controller.clearLiveTranscript() }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
                items(state.transcript, key = { it.id }) { entry ->
                    LiveLogRow(entry)
                }
            } else if (state.active) {
                item(key = "empty_log") {
                    Text(
                        text = "说句话或输入快速指令，星控会边看屏幕边执行；页面记录会实时出现在这里。",
                        color = NovaColors.TextMuted,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp)
                    )
                }
            }
        }

        // 底部快速指令栏
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xEE0A1020))
        ) {
            GlassDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { if (it.length <= 600) input = it },
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text(
                            text = if (state.active) "输入快速指令，随时打断当前动作…" else "先输入第一条任务，或直接点右侧开始",
                            color = NovaColors.TextMuted,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Keyboard,
                            contentDescription = null,
                            tint = NovaColors.TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    maxLines = 3,
                    shape = RoundedCornerShape(18.dp),
                    keyboardOptions = KeyboardOptions(imeAction = if (state.active) ImeAction.Send else ImeAction.Go),
                    keyboardActions = KeyboardActions(onSend = { submit() }, onGo = { submit() }),
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, color = NovaColors.TextPrimary),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = NovaColors.TextPrimary,
                        unfocusedTextColor = NovaColors.TextPrimary,
                        cursorColor = NovaColors.Cyan,
                        focusedBorderColor = NovaColors.Cyan,
                        unfocusedBorderColor = Color(0x33FFFFFF),
                        focusedContainerColor = NovaColors.InputBg,
                        unfocusedContainerColor = NovaColors.InputBg,
                        focusedPlaceholderColor = NovaColors.TextMuted,
                        unfocusedPlaceholderColor = NovaColors.TextMuted
                    )
                )
                Spacer(Modifier.width(8.dp))
                val canSend = if (state.active) input.isNotBlank() else true
                val sendBrush = if (canSend) {
                    Brush.linearGradient(listOf(NovaColors.Cyan, NovaColors.Violet))
                } else {
                    SolidColor(Color(0xFF26314A))
                }
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(sendBrush)
                        .clickable(enabled = canSend) { submit() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (state.active) Icons.AutoMirrored.Rounded.Send else Icons.Rounded.Bolt,
                        contentDescription = if (state.active) "发送并打断" else "开始实时互动",
                        tint = if (canSend) NovaColors.OnGradient else NovaColors.TextMuted,
                        modifier = Modifier.size(23.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun IdleHeroCard(
    controller: AppController,
    settings: AppSettings,
    accessibilityConnected: Boolean,
    onGoControlCenter: () -> Unit,
    onGoSettings: () -> Unit,
    onStart: () -> Unit,
    onStartWith: (String) -> Unit
) {
    val activeConfigured = settings.activeProfile.isConfigured
    val realtimeConfigured = settings.liveRealtimeConfigured
    NovaCard(contentPadding = PaddingValues(16.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            LiveOrb(active = false, phase = LivePhase.IDLE, modifier = Modifier.size(132.dp))
            Spacer(Modifier.height(2.dp))
            Text(
                text = "看见屏幕，听懂你，立刻动手",
                color = NovaColors.TextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "持续观察屏幕变化：语音说到一半就能先做，继续说会打断旧动作并按新内容重来；" +
                    "也可以直接打字，关键位置还能在屏幕上圈出来。",
                color = NovaColors.TextSecondary,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                RouteCard(
                    modifier = Modifier.weight(1f),
                    selected = settings.liveTransport == LiveTransportMode.COMPAT,
                    icon = Icons.Rounded.Bolt,
                    title = "兼容极速",
                    tag = "零配置",
                    subtitle = "${settings.activeProfile.displayName(settings.safeActiveSlot)} · ${settings.model.ifBlank { "未填模型" }}",
                    available = activeConfigured,
                    onClick = { controller.switchLiveTransport(LiveTransportMode.COMPAT) }
                )
                RouteCard(
                    modifier = Modifier.weight(1f),
                    selected = settings.liveTransport == LiveTransportMode.REALTIME,
                    icon = Icons.Rounded.GraphicEq,
                    title = "原生实时",
                    tag = "WebSocket",
                    subtitle = "${settings.liveRealtimeModel.ifBlank { "未填模型" }} · ${if (realtimeConfigured) "已配置" else "待配置"}",
                    available = realtimeConfigured,
                    onClick = { controller.switchLiveTransport(LiveTransportMode.REALTIME) }
                )
            }
            if (settings.liveTransport == LiveTransportMode.REALTIME && !realtimeConfigured) {
                Spacer(Modifier.height(9.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(NovaColors.Warning.copy(alpha = 0.10f))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.Warning, contentDescription = null, tint = NovaColors.Warning, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "原生实时还缺 Realtime API Key / 地址，点这里去配置。",
                        color = NovaColors.Warning,
                        fontSize = 11.5.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "去设置",
                        color = NovaColors.Cyan,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onGoSettings)
                            .padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                }
            } else if (settings.liveTransport == LiveTransportMode.COMPAT && !activeConfigured) {
                Spacer(Modifier.height(9.dp))
                Text(
                    text = "当前接口还没配置完整，请先到设置里填写 API Key、地址和模型。",
                    color = NovaColors.Warning,
                    fontSize = 11.5.sp
                )
            }

            Spacer(Modifier.height(14.dp))
            GradientButton(
                text = if (accessibilityConnected) "开始实时互动" else "先开启无障碍服务",
                icon = if (accessibilityConnected) Icons.Rounded.Bolt else Icons.Rounded.TouchApp,
                onClick = { if (accessibilityConnected) onStart() else onGoControlCenter() },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "开始后会显示可拖动的实时悬浮条和屏幕标注层。切到别的 App 也可以继续说话或回到本页输入指令；敏感操作仍会先请你确认。",
                color = NovaColors.TextMuted,
                fontSize = 11.sp,
                lineHeight = 15.5.sp,
                textAlign = TextAlign.Center
            )

            Spacer(Modifier.height(12.dp))
            GlassDivider()
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    "打开微信看看消息",
                    "指出当前屏幕上的返回键并标注",
                    "帮我把当前页面往下翻"
                ).forEach { suggestion ->
                    SuggestionChip(text = suggestion) {
                        if (accessibilityConnected) onStartWith(suggestion)
                    }
                }
            }
        }
    }
}

@Composable
private fun RouteCard(
    modifier: Modifier,
    selected: Boolean,
    icon: ImageVector,
    title: String,
    tag: String,
    subtitle: String,
    available: Boolean,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(16.dp)
    val borderColor = if (selected) NovaColors.Cyan.copy(alpha = 0.75f) else Color(0x33FFFFFF)
    val bg = if (selected) {
        Brush.verticalGradient(listOf(Color(0x333C9FC8), Color(0x221B2A52)))
    } else {
        Brush.verticalGradient(listOf(Color(0x14FFFFFF), Color(0x08FFFFFF)))
    }
    Column(
        modifier = modifier
            .clip(shape)
            .background(bg)
            .border(1.dp, borderColor, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) NovaColors.Cyan else NovaColors.TextSecondary,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = title,
                color = NovaColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "已选择",
                    tint = NovaColors.Cyan,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = tag,
            color = if (available) NovaColors.Success else NovaColors.Warning,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = subtitle,
            color = NovaColors.TextSecondary,
            fontSize = 10.5.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            lineHeight = 14.sp
        )
    }
}

@Composable
private fun ActiveStatusCard(
    controller: AppController,
    settings: AppSettings,
    state: LiveUiState,
    micGranted: Boolean,
    onRequestVoice: () -> Unit,
    onGoSettings: () -> Unit
) {
    val phaseColor = livePhaseColor(state.phase)
    NovaCard(contentPadding = PaddingValues(15.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LiveOrb(active = true, phase = state.phase, modifier = Modifier.size(76.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusPill(text = state.phase.label, color = phaseColor)
                    Spacer(Modifier.width(6.dp))
                    StatusPill(
                        text = state.transport.shortLabel,
                        color = if (state.transport == LiveTransportMode.REALTIME) NovaColors.Violet else NovaColors.Cyan,
                        showDot = false
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = state.statusText.ifBlank { state.overlayTitle },
                    color = NovaColors.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 18.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (state.lastPartial.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(NovaColors.Cyan.copy(alpha = 0.12f))
                    .border(1.dp, NovaColors.Cyan.copy(alpha = 0.32f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.Mic, contentDescription = null, tint = NovaColors.Cyan, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "正在听：${state.lastPartial}",
                    color = NovaColors.Cyan,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (state.lastInstruction.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = "当前指令",
                color = NovaColors.TextMuted,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = state.lastInstruction,
                color = NovaColors.TextPrimary,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            MetricChip("步数", state.currentStep.toString())
            MetricChip("延迟", if (state.lastLatencyMs > 0) "${state.lastLatencyMs}ms" else "—")
            MetricChip("Tokens", formatTokens(state.totalTokens))
            if (state.annotations.isNotEmpty()) MetricChip("标注", "${state.annotations.size}")
        }

        if (state.currentThought.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            InfoLine("思考", state.currentThought.take(220), NovaColors.Violet)
        }
        if (state.currentAction.isNotBlank()) {
            Spacer(Modifier.height(5.dp))
            InfoLine("动作", state.currentAction.take(160), NovaColors.Cyan)
        }
        if (state.lastResult.isNotBlank()) {
            Spacer(Modifier.height(5.dp))
            InfoLine("结果", state.lastResult.take(180), NovaColors.TextSecondary)
        }
        if (state.notice.isNotBlank() && state.pendingConfirmation == null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = state.notice.take(220),
                color = if (state.phase == LivePhase.ERROR) NovaColors.Danger else NovaColors.Warning,
                fontSize = 11.5.sp,
                lineHeight = 16.sp
            )
        }

        val pending = state.pendingConfirmation
        if (pending != null) {
            Spacer(Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(NovaColors.Warning.copy(alpha = 0.10f))
                    .border(1.dp, NovaColors.Warning.copy(alpha = 0.40f), RoundedCornerShape(14.dp))
                    .padding(11.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Warning, contentDescription = null, tint = NovaColors.Warning, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "这一步需要你确认",
                        color = NovaColors.Warning,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(Modifier.height(5.dp))
                Text(
                    text = pending.actionSummary,
                    color = NovaColors.TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (pending.riskReason.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = pending.riskReason,
                        color = NovaColors.TextSecondary,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp
                    )
                }
                Spacer(Modifier.height(9.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlineButton(
                        text = "允许一次",
                        onClick = { controller.resolveLiveConfirmation(true) },
                        modifier = Modifier.weight(1f),
                        height = 38.dp,
                        tint = NovaColors.Cyan,
                        borderColor = NovaColors.Cyan.copy(alpha = 0.45f)
                    )
                    OutlineButton(
                        text = "拒绝",
                        onClick = { controller.resolveLiveConfirmation(false) },
                        modifier = Modifier.weight(1f),
                        height = 38.dp,
                        tint = NovaColors.Danger,
                        borderColor = NovaColors.Danger.copy(alpha = 0.45f)
                    )
                }
            }
        }

        Spacer(Modifier.height(11.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val micLabel = when {
                !settings.liveContinuousVoice -> "语音已关闭"
                !micGranted || !state.micEnabled -> "开启语音"
                state.micMuted -> "开麦"
                else -> "静音"
            }
            OutlineButton(
                text = micLabel,
                icon = if (state.micEnabled && !state.micMuted) Icons.Rounded.Mic else Icons.Rounded.MicOff,
                onClick = {
                    if (!settings.liveContinuousVoice) onGoSettings() else onRequestVoice()
                },
                height = 38.dp,
                tint = if (state.micEnabled && !state.micMuted) NovaColors.Cyan else NovaColors.TextSecondary
            )
            if (state.micEnabled && settings.liveContinuousVoice) {
                OutlineButton(
                    text = if (state.micMuted) "开麦" else "静音",
                    icon = if (state.micMuted) Icons.Rounded.Mic else Icons.Rounded.MicOff,
                    onClick = { controller.toggleLiveMic() },
                    height = 38.dp,
                    tint = if (state.micMuted) NovaColors.Warning else NovaColors.TextSecondary
                )
            }
            OutlineButton(
                text = if (state.paused) "继续" else "暂停",
                icon = if (state.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                onClick = { controller.pauseOrResumeLive() },
                height = 38.dp,
                tint = if (state.paused) NovaColors.Success else NovaColors.Warning
            )
            if (state.annotations.isNotEmpty()) {
                OutlineButton(
                    text = "清除标注",
                    icon = Icons.Rounded.DeleteSweep,
                    onClick = { controller.clearLiveAnnotations() },
                    height = 38.dp,
                    tint = NovaColors.TextSecondary
                )
            }
            OutlineButton(
                text = "停止",
                icon = Icons.Rounded.Stop,
                onClick = { controller.stopLive() },
                height = 38.dp,
                tint = NovaColors.Danger,
                borderColor = NovaColors.Danger.copy(alpha = 0.45f)
            )
        }

        if (state.phase == LivePhase.ERROR && state.error.isNotBlank()) {
            Spacer(Modifier.height(9.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(NovaColors.Danger.copy(alpha = 0.10f))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.Warning, contentDescription = null, tint = NovaColors.Danger, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = state.error.take(180),
                    color = NovaColors.Danger,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun LiveLogRow(entry: LiveLogEntry) {
    val accent = when (entry.speaker) {
        LiveSpeaker.USER -> NovaColors.Cyan
        LiveSpeaker.AGENT -> NovaColors.Violet
        LiveSpeaker.SYSTEM -> NovaColors.TextMuted
    }
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(accent.copy(alpha = if (entry.speaker == LiveSpeaker.SYSTEM) 0.05f else 0.09f))
            .border(1.dp, accent.copy(alpha = 0.20f), shape)
            .padding(horizontal = 11.dp, vertical = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = entry.speaker.label,
                color = accent,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = remember(entry.timestamp) {
                    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(entry.timestamp))
                },
                color = NovaColors.TextMuted,
                fontSize = 10.sp
            )
        }
        if (entry.text.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = entry.text,
                color = NovaColors.TextPrimary,
                fontSize = 12.5.sp,
                lineHeight = 17.5.sp
            )
        }
        if (entry.detail.isNotBlank()) {
            Spacer(Modifier.height(3.dp))
            Text(
                text = entry.detail,
                color = NovaColors.TextSecondary,
                fontSize = 11.sp,
                lineHeight = 15.5.sp
            )
        }
    }
}

@Composable
private fun MetricChip(label: String, value: String) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(Color(0x14FFFFFF))
            .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(9.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, color = NovaColors.TextMuted, fontSize = 10.sp)
        Spacer(Modifier.width(4.dp))
        Text(text = value, color = NovaColors.TextPrimary, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun InfoLine(label: String, value: String, color: Color) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(
            text = label,
            color = color,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.widthIn(min = 30.dp)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = value,
            color = NovaColors.TextSecondary,
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SuggestionChip(text: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(Color(0x14FFFFFF))
            .border(1.dp, Color(0x2E5FE8FF), RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = NovaColors.Cyan, modifier = Modifier.size(13.dp))
        Spacer(Modifier.width(5.dp))
        Text(text = text, color = NovaColors.TextPrimary, fontSize = 11.5.sp, maxLines = 1)
    }
}

@Composable
private fun LiveOrb(active: Boolean, phase: LivePhase, modifier: Modifier = Modifier) {
    val color = livePhaseColor(phase)
    val transition = rememberInfiniteTransition(label = "liveOrb")
    val rotation by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(8200, easing = LinearEasing)),
        label = "liveOrbRotation"
    )
    val pulse by transition.animateFloat(
        initialValue = 0.90f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(
            animation = tween(1250, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "liveOrbPulse"
    )
    Canvas(modifier = modifier) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val radius = size.minDimension / 2f
        val scale = if (active) pulse else 1f
        val glowAlpha = if (active) 0.30f + 0.12f * (pulse - 0.90f) / 0.16f else 0.18f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(color.copy(alpha = glowAlpha), Color.Transparent),
                center = center,
                radius = radius
            ),
            radius = radius,
            center = center
        )
        val arcRadius = radius * 0.82f * scale
        val stroke = Stroke(width = 3.2.dp.toPx(), cap = StrokeCap.Round)
        val arcTopLeft = Offset(center.x - arcRadius, center.y - arcRadius)
        val arcSize = Size(arcRadius * 2f, arcRadius * 2f)
        drawArc(
            color = NovaColors.Cyan.copy(alpha = 0.9f),
            startAngle = rotation,
            sweepAngle = 108f,
            useCenter = false,
            topLeft = arcTopLeft,
            size = arcSize,
            style = stroke
        )
        drawArc(
            color = NovaColors.Violet.copy(alpha = 0.85f),
            startAngle = rotation + 132f,
            sweepAngle = 86f,
            useCenter = false,
            topLeft = arcTopLeft,
            size = arcSize,
            style = stroke
        )
        drawArc(
            color = NovaColors.Pink.copy(alpha = 0.80f),
            startAngle = rotation + 242f,
            sweepAngle = 72f,
            useCenter = false,
            topLeft = arcTopLeft,
            size = arcSize,
            style = stroke
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0xFF243E62), Color(0xFF0E1A33), Color(0xFF070B16)),
                center = Offset(center.x - radius * 0.18f, center.y - radius * 0.22f),
                radius = radius * 0.72f
            ),
            radius = radius * 0.60f,
            center = center
        )
        drawCircle(
            color = color.copy(alpha = 0.12f),
            radius = radius * 0.58f,
            center = center
        )
        val barCount = 5
        val barWidth = radius * 0.085f
        val gap = radius * 0.18f
        for (i in 0 until barCount) {
            val factor = abs(sin((rotation / 57.2958 * 1.8 + i * 0.95).toDouble())).toFloat()
            val heightFactor = if (active) 0.16f + 0.30f * factor else 0.10f + 0.06f * factor
            val barHeight = radius * heightFactor
            val x = center.x + (i - (barCount - 1) / 2f) * gap - barWidth / 2f
            drawRoundRect(
                color = color.copy(alpha = 0.92f),
                topLeft = Offset(x, center.y - barHeight / 2f),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
            )
        }
    }
}

private fun livePhaseColor(phase: LivePhase): Color = when (phase) {
    LivePhase.LISTENING -> NovaColors.Cyan
    LivePhase.CONNECTING, LivePhase.THINKING -> NovaColors.Warning
    LivePhase.ACTING -> NovaColors.Success
    LivePhase.PAUSED -> NovaColors.TextSecondary
    LivePhase.ERROR -> NovaColors.Danger
    LivePhase.IDLE -> NovaColors.Violet
}

private fun formatTokens(tokens: Long): String = when {
    tokens >= 1_000_000 -> String.format(Locale.US, "%.1fM", tokens / 1_000_000.0)
    tokens >= 1_000 -> String.format(Locale.US, "%.1fk", tokens / 1_000.0)
    else -> tokens.toString()
}