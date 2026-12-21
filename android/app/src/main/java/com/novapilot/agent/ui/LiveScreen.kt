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
import androidx.compose.material.icons.rounded.DeleteSweep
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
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
import com.novapilot.agent.core.LiveOrbMotion
import com.novapilot.agent.core.LivePhase
import com.novapilot.agent.core.LiveSpeaker
import com.novapilot.agent.core.LiveUiState
import com.novapilot.agent.core.LiveVisualMode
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
import kotlin.math.cos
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
                    text = "星球星轨 · 倾听呼吸 · 思考星轨旋转 · 随时打断",
                    color = NovaColors.TextSecondary,
                    fontSize = 12.sp
                )
            }
            StatusPill(
                text = when {
                    state.active -> when (state.visualMode) {
                        LiveVisualMode.LISTENING -> "倾听中"
                        LiveVisualMode.WORKING -> "干活中"
                        LiveVisualMode.PAUSED -> "已暂停"
                        LiveVisualMode.ERROR -> "需处理"
                        LiveVisualMode.IDLE -> "待机"
                    }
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
    settings: AppSettings,
    accessibilityConnected: Boolean,
    onGoControlCenter: () -> Unit,
    onGoSettings: () -> Unit,
    onStart: () -> Unit,
    onStartWith: (String) -> Unit
) {
    val activeConfigured = settings.activeProfile.isConfigured
    val visionReady = settings.visionEnabled
    val profileName = settings.activeProfile.displayName(settings.safeActiveSlot)
    val modelName = settings.model.ifBlank { "未填模型" }
    NovaCard(contentPadding = PaddingValues(16.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            LiveOrb(active = false, phase = LivePhase.IDLE, modifier = Modifier.size(172.dp))
            Spacer(Modifier.height(2.dp))
            Text(
                text = "看见屏幕，听懂你，立刻动手",
                color = NovaColors.TextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "不需要 Realtime Key：直接使用你当前选中的正常 API 与视觉模型。" +
                    "星球 + 星轨核心：倾听时整颗星轨球呼吸式微放大/微缩小（星轨静止），开始思考或执行后三条星轨以不同速度相对旋转；" +
                    "支持边说边做、随时打断，关键位置还能在屏幕上圈出来。",
                color = NovaColors.TextSecondary,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(14.dp))

            val shape = RoundedCornerShape(16.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(Color(0x1A5FE8FF))
                    .border(1.dp, NovaColors.Cyan.copy(alpha = 0.35f), shape)
                    .clickable(onClick = onGoSettings)
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(NovaColors.Cyan.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Bolt,
                            contentDescription = null,
                            tint = NovaColors.Cyan,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    Spacer(Modifier.width(9.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "当前接口 · 正常 API 极速循环",
                            color = NovaColors.TextPrimary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "$profileName · $modelName",
                            color = NovaColors.TextSecondary,
                            fontSize = 11.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            lineHeight = 15.sp
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    StatusPill(
                        text = if (visionReady) "视觉已开" else "视觉未开",
                        color = if (visionReady) NovaColors.Success else NovaColors.Warning
                    )
                }
            }
            if (!activeConfigured || !visionReady) {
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
                        text = when {
                            !activeConfigured && !visionReady -> "当前接口还没配好（API Key / 地址 / 模型），且未打开视觉模式。"
                            !activeConfigured -> "当前接口还没配好：请先填写 API Key、地址和模型。"
                            else -> "实时互动要看见屏幕：请在设置里为当前接口打开「视觉模式」。"
                        },
                        color = NovaColors.Warning,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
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
                text = "开始后左上角会显示一个 64dp 可拖动星轨悬浮球（没有对话框背景，单击打开本页）和屏幕标注层。切到别的 App 也可以继续说话或回到本页输入指令；敏感操作仍会先请你确认。",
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
private fun ActiveStatusCard(
    controller: AppController,
    settings: AppSettings,
    state: LiveUiState,
    micGranted: Boolean,
    onRequestVoice: () -> Unit,
    onGoSettings: () -> Unit
) {
    val phaseColor = livePhaseColor(state.phase)
    val micReady = state.micEnabled && !state.micMuted && state.micListening
    val micLine = when {
        !settings.liveContinuousVoice -> "语音已关闭 · 文字指令"
        !micGranted || !state.micEnabled -> "语音待开启 · 文字指令"
        state.micMuted -> "已静音 · 文字指令"
        state.speaking -> "正在播报 · 自动暂停收音"
        state.micListening -> "麦克风已就绪 · 正常 API"
        else -> "语音自动重连中 · 正常 API"
    }
    NovaCard(contentPadding = PaddingValues(15.dp)) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            LiveOrb(
                active = true,
                phase = state.phase,
                speaking = state.speaking,
                modifier = Modifier.size(168.dp)
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusPill(
                    text = when (state.visualMode) {
                        LiveVisualMode.LISTENING -> if (state.speaking) "播报中" else "正在听"
                        LiveVisualMode.WORKING -> if (state.phase == LivePhase.ACTING) "执行中" else "思考中"
                        LiveVisualMode.PAUSED -> "已暂停"
                        LiveVisualMode.ERROR -> "需要处理"
                        LiveVisualMode.IDLE -> "待机"
                    },
                    color = phaseColor
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = when (state.visualMode) {
                        LiveVisualMode.WORKING -> "星轨旋转思考 · 正常 API"
                        LiveVisualMode.LISTENING -> if (state.speaking) "星轨球播报 · 正常 API" else "星轨球呼吸倾听 · 正常 API"
                        else -> micLine
                    },
                    color = NovaColors.TextMuted,
                    fontSize = 10.5.sp
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = state.statusText.ifBlank { state.overlayTitle },
                color = NovaColors.TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 18.sp,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(5.dp))
            Text(
                text = micLine,
                color = if (micReady || state.speaking) NovaColors.TextMuted else NovaColors.Warning,
                fontSize = 10.5.sp,
                textAlign = TextAlign.Center
            )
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
            val micActive = state.micEnabled && !state.micMuted
            val micLabel = when {
                !settings.liveContinuousVoice -> "语音已关闭"
                !micGranted || !state.micEnabled -> "开启语音"
                state.micMuted -> "开麦"
                !state.micListening && !state.speaking -> "重连语音"
                else -> "静音"
            }
            OutlineButton(
                text = micLabel,
                icon = if (micActive) Icons.Rounded.Mic else Icons.Rounded.MicOff,
                onClick = {
                    when {
                        !settings.liveContinuousVoice -> onGoSettings()
                        !micGranted -> onRequestVoice()
                        else -> controller.toggleLiveMic()
                    }
                },
                height = 38.dp,
                tint = when {
                    micActive && state.micListening -> NovaColors.Cyan
                    micActive && !state.speaking -> NovaColors.Warning
                    else -> NovaColors.TextSecondary
                },
                borderColor = if (micActive && !state.micListening && !state.speaking) {
                    NovaColors.Warning.copy(alpha = 0.45f)
                } else {
                    Color(0x33FFFFFF)
                }
            )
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

        if (state.micError.isNotBlank()) {
            Spacer(Modifier.height(9.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(NovaColors.Warning.copy(alpha = 0.10f))
                    .border(1.dp, NovaColors.Warning.copy(alpha = 0.32f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.Warning, contentDescription = null, tint = NovaColors.Warning, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = state.micError.take(200),
                    color = NovaColors.Warning,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.weight(1f)
                )
            }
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

/**
 * 星轨星球核心动效（v1.8.4）：
 * - 中心一颗带径向渐变高光的星球，外圈三条不同倾角的椭圆星轨，每条星轨各带卫星光点；
 * - 倾听（含播报）：星轨静止，整颗星球与星轨做呼吸式放大/缩小；播报时整体渐变换紫、呼吸更快；
 * - 思考/干活（连接/思考/执行）：三条星轨以 2s / 3s / 4s 周期相反方向相对旋转；
 * - 待机：微弱呼吸；暂停/出错：低饱和静态并显示暂停/警示标识。
 */
@Composable
private fun LiveOrb(
    active: Boolean,
    phase: LivePhase,
    modifier: Modifier = Modifier,
    speaking: Boolean = false
) {
    val mode = when {
        !active -> LiveVisualMode.IDLE
        phase == LivePhase.PAUSED -> LiveVisualMode.PAUSED
        phase == LivePhase.ERROR -> LiveVisualMode.ERROR
        phase == LivePhase.LISTENING || phase == LivePhase.IDLE -> LiveVisualMode.LISTENING
        else -> LiveVisualMode.WORKING
    }
    val transition = rememberInfiniteTransition(label = "starOrbitOrb")
    val orbitClock by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            // 12s = 2s / 3s / 4s 的公倍数，循环回到 0 时三条星轨相位无缝衔接
            tween(ORBIT_CLOCK_PERIOD_MS, easing = LinearEasing)
        ),
        label = "orbitClock"
    )
    val breath by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(LiveOrbMotion.breathPeriodMs(mode, speaking), easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orbBreath"
    )
    Canvas(modifier = modifier) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val unit = size.minDimension
        val scale = LiveOrbMotion.scaleFor(mode, breath, speaking)
        drawStarOrbitOrb(
            center = center,
            unit = unit,
            mode = mode,
            speaking = speaking,
            breath = breath,
            elapsedMs = (orbitClock * ORBIT_CLOCK_PERIOD_MS).toLong(),
            scale = scale
        )
    }
}

private const val ORBIT_CLOCK_PERIOD_MS = 12000

private data class StarOrbPalette(
    val light: Color,
    val mid: Color,
    val deep: Color,
    val rim: Color,
    val glow: Color,
    val glowAlpha: Float,
    val ring: Color,
    val ringAlpha: Float,
    val satellite: Color,
    val glyph: Color
)

private fun starOrbPalette(mode: LiveVisualMode, speaking: Boolean): StarOrbPalette = when (mode) {
    LiveVisualMode.LISTENING -> if (speaking) StarOrbPalette(
        light = Color(0xFFF3E9FF), mid = Color(0xFFB39BFF), deep = Color(0xFF5241D8),
        rim = Color(0xFFF7F0FF), glow = Color(0xFFB79CFF), glowAlpha = 0.42f,
        ring = Color(0xFFC9B8FF), ringAlpha = 0.68f, satellite = Color(0xFFFAF5FF), glyph = Color(0xFF1B0D52)
    ) else StarOrbPalette(
        light = Color(0xFFDDFBFF), mid = Color(0xFF57D2FF), deep = Color(0xFF1F4CE0),
        rim = Color(0xFFE9FDFF), glow = Color(0xFF5FE8FF), glowAlpha = 0.40f,
        ring = Color(0xFF7FEFFF), ringAlpha = 0.62f, satellite = Color(0xFFF2FFFF), glyph = Color(0xFF08204D)
    )
    LiveVisualMode.WORKING -> StarOrbPalette(
        light = Color(0xFFDFFFFC), mid = Color(0xFF5AE8FF), deep = Color(0xFF2A45EE),
        rim = Color(0xFFE4FEFF), glow = Color(0xFF4BEAFF), glowAlpha = 0.46f,
        ring = Color(0xFF8CF5FF), ringAlpha = 0.76f, satellite = Color.White, glyph = Color(0xFF071A4E)
    )
    LiveVisualMode.IDLE -> StarOrbPalette(
        light = Color(0xFFEAF9FF), mid = Color(0xFF7DD2FF), deep = Color(0xFF4063DF),
        rim = Color(0xFFE8F8FF), glow = Color(0xFF6FD8FF), glowAlpha = 0.28f,
        ring = Color(0xFF9BDCFF), ringAlpha = 0.48f, satellite = Color(0xFFF0FBFF), glyph = Color(0xFF0D1E4B)
    )
    LiveVisualMode.PAUSED -> StarOrbPalette(
        light = Color(0xFFF0F5FB), mid = Color(0xFFB5C4D8), deep = Color(0xFF61728D),
        rim = Color(0xFFE6EEF8), glow = Color(0xFF9FB2CC), glowAlpha = 0.16f,
        ring = Color(0xFFB6C4D8), ringAlpha = 0.40f, satellite = Color(0xFFE7EEF8), glyph = Color(0xFF1B2A42)
    )
    LiveVisualMode.ERROR -> StarOrbPalette(
        light = Color(0xFFFFE4E6), mid = Color(0xFFFF8D9B), deep = Color(0xFFC93656),
        rim = Color(0xFFFFEFF0), glow = Color(0xFFFF6F80), glowAlpha = 0.42f,
        ring = Color(0xFFFF98A5), ringAlpha = 0.62f, satellite = Color(0xFFFFF3F4), glyph = Color.White
    )
}

private fun DrawScope.drawStarOrbitOrb(
    center: Offset,
    unit: Float,
    mode: LiveVisualMode,
    speaking: Boolean,
    breath: Float,
    elapsedMs: Long,
    scale: Float
) {
    val palette = starOrbPalette(mode, speaking)
    val breathing = 0.72f + 0.28f * breath
    val cx = center.x
    val cy = center.y

    // 1) 星球外晕：呼吸时亮度跟随起伏
    val haloRadius = unit * 0.5f * scale
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                palette.glow.copy(alpha = palette.glowAlpha * breathing),
                palette.glow.copy(alpha = palette.glowAlpha * 0.28f * breathing),
                Color.Transparent
            ),
            center = center,
            radius = haloRadius
        ),
        radius = haloRadius,
        center = center
    )

    // 2) 三条椭圆星轨：思考/干活时各自以不同速度、相反方向旋转；倾听时静止
    val ringMajor = floatArrayOf(0.420f, 0.375f, 0.320f)
    val ringMinor = floatArrayOf(0.145f, 0.120f, 0.098f)
    val baseTilt = floatArrayOf(-24f, 42f, 84f)
    for (index in 0 until LiveOrbMotion.ORBIT_RING_COUNT) {
        val spin = LiveOrbMotion.ringRotationDegrees(mode, elapsedMs, index)
        val angle = baseTilt[index] + spin
        val a = unit * ringMajor[index] * scale
        val b = unit * ringMinor[index] * scale
        val ringAlpha = when (mode) {
            LiveVisualMode.WORKING -> palette.ringAlpha
            LiveVisualMode.LISTENING -> palette.ringAlpha * (0.72f + 0.28f * breath)
            LiveVisualMode.IDLE -> palette.ringAlpha * 0.8f
            else -> palette.ringAlpha
        }.coerceIn(0f, 1f)
        rotate(degrees = angle, pivot = center) {
            drawOval(
                color = palette.ring.copy(alpha = ringAlpha),
                topLeft = Offset(cx - a, cy - b),
                size = Size(a * 2f, b * 2f),
                style = Stroke(width = (unit * (if (index == 0) 0.016f else 0.012f)).coerceAtLeast(1.15.dp.toPx()))
            )
            // 星轨上的卫星光点（贴在本轨外侧端点，随轨道一起转）
            val dotCenter = Offset(cx + a * 0.96f, cy)
            val dotR = unit * (if (index == 0) 0.028f else if (index == 1) 0.023f else 0.019f) * scale
            drawCircle(color = palette.glow.copy(alpha = 0.36f), radius = dotR * 2.2f, center = dotCenter)
            val satAlpha = when (mode) {
                LiveVisualMode.PAUSED -> 0.58f
                LiveVisualMode.LISTENING -> (0.72f + 0.28f * breath).coerceIn(0f, 1f)
                else -> 1f
            }
            drawCircle(color = palette.satellite.copy(alpha = satAlpha), radius = dotR, center = dotCenter)
            // 尾迹小光点，强调旋转方向
            val tailX = cx + a * cos(-0.34f)
            val tailY = cy + b * sin(-0.34f)
            drawCircle(
                color = palette.ring.copy(alpha = if (mode == LiveVisualMode.WORKING) 0.60f else 0.34f),
                radius = dotR * 0.48f,
                center = Offset(tailX, tailY)
            )
        }
    }

    // 3) 中心星球：径向渐变球体 + 亮边 + 左上方高光
    val orbR = unit * 0.145f * scale
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(palette.light, palette.mid, palette.deep),
            center = Offset(cx - orbR * 0.34f, cy - orbR * 0.38f),
            radius = orbR * 1.75f
        ),
        radius = orbR,
        center = center
    )
    drawCircle(
        color = palette.rim.copy(alpha = 0.88f),
        radius = orbR,
        center = center,
        style = Stroke(width = (unit * 0.015f).coerceAtLeast(1.6.dp.toPx()))
    )
    drawCircle(
        color = Color.White.copy(alpha = if (mode == LiveVisualMode.PAUSED) 0.46f else 0.68f),
        radius = orbR * 0.16f,
        center = Offset(cx - orbR * 0.34f, cy - orbR * 0.38f)
    )

    // 4) 状态符号：暂停 / 出错
    when (mode) {
        LiveVisualMode.PAUSED -> drawPauseGlyph(center, orbR, palette)
        LiveVisualMode.ERROR -> drawErrorGlyph(center, orbR, palette, breath)
        else -> Unit
    }
}

private fun DrawScope.drawPauseGlyph(
    center: Offset,
    radius: Float,
    palette: StarOrbPalette
) {
    val barW = radius * 0.20f
    val barH = radius * 0.64f
    val offset = radius * 0.25f
    for (sign in listOf(-1f, 1f)) {
        drawRoundRect(
            color = palette.glyph,
            topLeft = Offset(center.x + sign * offset - barW / 2f, center.y - barH / 2f),
            size = Size(barW, barH),
            cornerRadius = CornerRadius(barW / 2f, barW / 2f)
        )
    }
}

private fun DrawScope.drawErrorGlyph(
    center: Offset,
    radius: Float,
    palette: StarOrbPalette,
    breath: Float
) {
    val barWidth = radius * 0.21f
    drawRoundRect(
        color = palette.glyph,
        topLeft = Offset(center.x - barWidth / 2f, center.y - radius * 0.42f),
        size = Size(barWidth, radius * 0.54f),
        cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
    )
    drawCircle(
        color = palette.glyph,
        radius = radius * (0.11f + 0.012f * breath),
        center = Offset(center.x, center.y + radius * 0.34f)
    )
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