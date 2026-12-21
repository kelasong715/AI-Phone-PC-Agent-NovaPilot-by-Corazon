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
                    text = "Skydive 风格 · 边说边做 · 随时打断 · 屏幕标注",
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
                text = "不需要 Realtime Key：直接使用你当前选中的正常 API 与视觉模型。" +
                    "倾听时是蓝色声波，开始思考/执行后切换为高速星环；" +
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
            LiveOrb(
                active = true,
                phase = state.phase,
                speaking = state.speaking,
                modifier = Modifier.size(76.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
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
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = when (state.visualMode) {
                            LiveVisualMode.WORKING -> "星环扫描 · 正常 API"
                            LiveVisualMode.LISTENING -> "声波倾听 · 正常 API"
                            else -> "正常 API"
                        },
                        color = NovaColors.TextMuted,
                        fontSize = 10.5.sp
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

/**
 * Skydive 风格双态核心动效：
 * - 倾听（LISTENING）：蓝色（播报时转紫）同心涟漪 + 对称 7 根声波柱，慢节奏呼吸；
 * - 干活（WORKING，连接/思考/执行统一）：高速彗尾星环 + 雷达扫描楔形 + 轨道粒子 + 旋转菱形核心；
 * - 待机/暂停/出错：各自静态变体，避免所有阶段共用同一种弧线加柱状图。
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
    val transition = rememberInfiniteTransition(label = "liveOrb")
    val slowAngle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(9000, easing = LinearEasing)),
        label = "orbSlow"
    )
    val fastAngle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1050, easing = LinearEasing)),
        label = "orbFast"
    )
    val reverseAngle by transition.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(tween(4200, easing = LinearEasing)),
        label = "orbReverse"
    )
    val scanAngle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1500, easing = LinearEasing)),
        label = "orbScan"
    )
    val ripple by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2100, easing = LinearEasing)),
        label = "orbRipple"
    )
    val breath by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1450, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orbBreath"
    )
    Canvas(modifier = modifier) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val r = size.minDimension / 2f
        when (mode) {
            LiveVisualMode.LISTENING -> drawListeningOrb(
                center = center,
                r = r,
                ripple = ripple,
                slowAngle = slowAngle,
                breath = breath,
                speaking = speaking
            )
            LiveVisualMode.WORKING -> drawWorkingOrb(
                center = center,
                r = r,
                fastAngle = fastAngle,
                reverseAngle = reverseAngle,
                scanAngle = scanAngle,
                breath = breath
            )
            LiveVisualMode.IDLE -> drawIdleOrb(center, r, breath, slowAngle)
            LiveVisualMode.PAUSED -> drawPausedOrb(center, r, breath)
            LiveVisualMode.ERROR -> drawErrorOrb(center, r, breath)
        }
    }
}

private fun DrawScope.drawListeningOrb(
    center: Offset,
    r: Float,
    ripple: Float,
    slowAngle: Float,
    breath: Float,
    speaking: Boolean
) {
    val main = if (speaking) NovaColors.Violet else NovaColors.Cyan
    val accent = if (speaking) NovaColors.Pink else Color(0xFF7FE9FF)
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(main.copy(alpha = 0.30f), main.copy(alpha = 0.10f), Color.Transparent),
            center = center,
            radius = r
        ),
        radius = r,
        center = center
    )
    // 三层声波涟漪：由内向外缓慢扩散，越往外越淡
    for (i in 0 until 3) {
        val fraction = (ripple + i / 3f) % 1f
        val ringRadius = r * (0.48f + 0.42f * fraction)
        val alpha = (1f - fraction) * (if (speaking) 0.58f else 0.42f)
        drawCircle(
            color = main.copy(alpha = alpha),
            radius = ringRadius,
            center = center,
            style = Stroke(width = 2.dp.toPx() * (1f - fraction * 0.55f))
        )
    }
    // 外圈细环 + 一颗慢速绕行的小光点
    drawCircle(
        color = main.copy(alpha = 0.26f),
        radius = r * 0.94f,
        center = center,
        style = Stroke(width = 1.dp.toPx())
    )
    val orbitRad = (slowAngle * PI / 180.0).toFloat()
    val orbitPoint = Offset(
        center.x + cos(orbitRad) * r * 0.93f,
        center.y + sin(orbitRad) * r * 0.93f
    )
    drawCircle(color = accent.copy(alpha = 0.85f), radius = r * 0.035f, center = orbitPoint)
    drawCircle(color = main.copy(alpha = 0.22f), radius = r * 0.105f, center = orbitPoint)

    // 中心深色玻璃球 + 流光弧
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(Color(0xFF203B5A), Color(0xFF0C1730), Color(0xFF050914)),
            center = Offset(center.x - r * 0.16f, center.y - r * 0.20f),
            radius = r * 0.70f
        ),
        radius = r * 0.58f,
        center = center
    )
    drawCircle(color = main.copy(alpha = 0.16f + 0.06f * breath), radius = r * 0.56f, center = center)
    val arcRadius = r * 0.57f
    drawArc(
        color = accent.copy(alpha = 0.62f),
        startAngle = slowAngle,
        sweepAngle = 78f,
        useCenter = false,
        topLeft = Offset(center.x - arcRadius, center.y - arcRadius),
        size = Size(arcRadius * 2f, arcRadius * 2f),
        style = Stroke(width = 2.sp.toPx(), cap = StrokeCap.Round)
    )

    // 对称 7 根声波柱：中间高两边低，像 Skydive 的语音律动
    val barCount = 7
    val barWidth = r * 0.072f
    val gap = r * 0.145f
    val span = (barCount - 1) * gap
    val amplitude = if (speaking) 1f else 0.66f
    for (i in 0 until barCount) {
        val wave = sin(ripple * 2.0 * PI + i * 0.86).toFloat()
        val centerIndex = (barCount - 1) / 2f
        val envelope = 1f - abs(i - centerIndex) / (centerIndex + 1.2f)
        val normalized = 0.34f + 0.66f * abs(wave)
        val barHeight = r * (0.10f + amplitude * 0.40f * normalized * envelope)
        val x = center.x - span / 2f + i * gap - barWidth / 2f
        drawRoundRect(
            color = (if (i % 2 == 0) accent else main).copy(alpha = if (speaking) 0.96f else 0.88f),
            topLeft = Offset(x, center.y - barHeight / 2f),
            size = Size(barWidth, barHeight),
            cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
        )
    }
}

private fun DrawScope.drawWorkingOrb(
    center: Offset,
    r: Float,
    fastAngle: Float,
    reverseAngle: Float,
    scanAngle: Float,
    breath: Float
) {
    val cyan = NovaColors.Cyan
    val violet = NovaColors.Violet
    val pink = NovaColors.Pink
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(cyan.copy(alpha = 0.26f), violet.copy(alpha = 0.10f), Color.Transparent),
            center = center,
            radius = r
        ),
        radius = r,
        center = center
    )
    // 雷达底盘双环
    drawCircle(
        color = cyan.copy(alpha = 0.22f),
        radius = r * 0.92f,
        center = center,
        style = Stroke(width = 1.dp.toPx())
    )
    drawCircle(
        color = violet.copy(alpha = 0.18f),
        radius = r * 0.67f,
        center = center,
        style = Stroke(width = 1.dp.toPx())
    )
    // 高速雷达扫描楔形（拖尾渐淡、前沿最亮）
    val sweepRadius = r * 0.88f
    rotate(degrees = scanAngle, pivot = center) {
        val sweepBrush = Brush.sweepGradient(
            0f to Color.Transparent,
            0.27f to cyan.copy(alpha = 0.04f),
            0.33f to cyan.copy(alpha = 0.40f),
            1f to Color.Transparent,
            center = center
        )
        drawArc(
            brush = sweepBrush,
            startAngle = 0f,
            sweepAngle = 120f,
            useCenter = true,
            topLeft = Offset(center.x - sweepRadius, center.y - sweepRadius),
            size = Size(sweepRadius * 2f, sweepRadius * 2f)
        )
        val edge = (120.0 * PI / 180.0).toFloat()
        drawLine(
            color = cyan.copy(alpha = 0.55f),
            start = center,
            end = Offset(center.x + cos(edge) * sweepRadius, center.y + sin(edge) * sweepRadius),
            strokeWidth = 1.4.dp.toPx(),
            cap = StrokeCap.Round
        )
    }

    // 高速彗尾星环（顺时针快转）
    rotate(degrees = fastAngle, pivot = center) {
        val outer = r * 0.86f
        drawArc(
            brush = Brush.sweepGradient(
                0f to Color.Transparent,
                0.26f to cyan.copy(alpha = 0.95f),
                1f to cyan.copy(alpha = 0.95f),
                center = center
            ),
            startAngle = 0f,
            sweepAngle = 96f,
            useCenter = false,
            topLeft = Offset(center.x - outer, center.y - outer),
            size = Size(outer * 2f, outer * 2f),
            style = Stroke(width = 3.2.dp.toPx(), cap = StrokeCap.Round)
        )
        drawArc(
            color = pink.copy(alpha = 0.82f),
            startAngle = 188f,
            sweepAngle = 52f,
            useCenter = false,
            topLeft = Offset(center.x - outer, center.y - outer),
            size = Size(outer * 2f, outer * 2f),
            style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round)
        )
        val headRad = (96.0 * PI / 180.0).toFloat()
        val head = Offset(center.x + cos(headRad) * outer, center.y + sin(headRad) * outer)
        drawCircle(color = cyan.copy(alpha = 0.30f), radius = r * 0.085f, center = head)
        drawCircle(color = Color.White.copy(alpha = 0.92f), radius = r * 0.030f, center = head)
    }
    // 反向慢转内星环
    rotate(degrees = reverseAngle, pivot = center) {
        val inner = r * 0.75f
        drawArc(
            color = violet.copy(alpha = 0.88f),
            startAngle = 40f,
            sweepAngle = 104f,
            useCenter = false,
            topLeft = Offset(center.x - inner, center.y - inner),
            size = Size(inner * 2f, inner * 2f),
            style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round)
        )
        drawArc(
            color = cyan.copy(alpha = 0.46f),
            startAngle = 204f,
            sweepAngle = 44f,
            useCenter = false,
            topLeft = Offset(center.x - inner, center.y - inner),
            size = Size(inner * 2f, inner * 2f),
            style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round)
        )
        val tail = (144.0 * PI / 180.0).toFloat()
        drawCircle(
            color = violet.copy(alpha = 0.95f),
            radius = r * 0.032f,
            center = Offset(center.x + cos(tail) * inner, center.y + sin(tail) * inner)
        )
    }

    // 三条倾斜轨道上的运行粒子
    for (i in 0 until 3) {
        val angle = (fastAngle * 1.25f + i * 120f) * PI / 180.0
        val rx = r * (0.90f - i * 0.07f)
        val ry = r * (0.35f - i * 0.035f)
        val particleColor = when (i) {
            0 -> cyan
            1 -> violet
            else -> pink
        }
        rotate(degrees = -20f + i * 24f, pivot = center) {
            val point = Offset(
                center.x + cos(angle).toFloat() * rx,
                center.y + sin(angle).toFloat() * ry
            )
            drawCircle(color = particleColor.copy(alpha = 0.26f), radius = r * 0.085f, center = point)
            drawCircle(color = particleColor, radius = r * 0.034f, center = point)
        }
    }

    // 外圈刻度点
    val tickRadius = r * 0.965f
    for (i in 0 until 12) {
        val angle = (i * 30f + fastAngle * 0.12f) * PI / 180.0
        val length = if (i % 3 == 0) 0.065f else 0.035f
        val start = Offset(
            center.x + cos(angle).toFloat() * (tickRadius - r * length),
            center.y + sin(angle).toFloat() * (tickRadius - r * length)
        )
        val end = Offset(center.x + cos(angle).toFloat() * tickRadius, center.y + sin(angle).toFloat() * tickRadius)
        drawLine(
            color = (if (i % 3 == 0) cyan else Color.White).copy(alpha = if (i % 3 == 0) 0.55f else 0.22f),
            start = start,
            end = end,
            strokeWidth = (if (i % 3 == 0) 1.8f else 1f).dp.toPx(),
            cap = StrokeCap.Round
        )
    }

    // 中心高速旋转菱形核心（外层脉冲描边 + 内层玻璃菱形）
    val pulseCore = r * 0.40f * (1.06f + 0.14f * breath)
    drawPath(
        path = diamondPath(center, pulseCore),
        color = cyan.copy(alpha = 0.42f * (1f - breath) + 0.10f),
        style = Stroke(width = 1.4.dp.toPx())
    )
    rotate(degrees = fastAngle * 0.5f, pivot = center) {
        val core = r * 0.34f
        drawPath(
            path = diamondPath(center, core),
            brush = Brush.linearGradient(
                colors = listOf(cyan, violet, pink),
                start = Offset(center.x - core, center.y - core),
                end = Offset(center.x + core, center.y + core)
            )
        )
        drawPath(
            path = diamondPath(center, core * 0.52f),
            color = Color(0xFF070D1C)
        )
        drawCircle(color = Color.White.copy(alpha = 0.92f), radius = r * 0.045f, center = center)
    }
}

private fun DrawScope.drawIdleOrb(center: Offset, r: Float, breath: Float, slowAngle: Float) {
    val violet = NovaColors.Violet
    val cyan = NovaColors.Cyan
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(violet.copy(alpha = 0.18f), cyan.copy(alpha = 0.06f), Color.Transparent),
            center = center,
            radius = r
        ),
        radius = r,
        center = center
    )
    drawCircle(
        color = violet.copy(alpha = 0.22f + 0.06f * breath),
        radius = r * 0.92f,
        center = center,
        style = Stroke(width = 1.4.dp.toPx())
    )
    val arcRadius = r * 0.80f
    drawArc(
        color = cyan.copy(alpha = 0.50f),
        startAngle = 200f + breath * 26f,
        sweepAngle = 112f,
        useCenter = false,
        topLeft = Offset(center.x - arcRadius, center.y - arcRadius),
        size = Size(arcRadius * 2f, arcRadius * 2f),
        style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round)
    )
    drawArc(
        color = violet.copy(alpha = 0.42f),
        startAngle = 30f + slowAngle * 0.15f,
        sweepAngle = 64f,
        useCenter = false,
        topLeft = Offset(center.x - arcRadius, center.y - arcRadius),
        size = Size(arcRadius * 2f, arcRadius * 2f),
        style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round)
    )
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(Color(0xFF223A5E), Color(0xFF0D1730), Color(0xFF050914)),
            center = Offset(center.x - r * 0.15f, center.y - r * 0.18f),
            radius = r * 0.68f
        ),
        radius = r * 0.54f,
        center = center
    )
    // 静态三柱呼吸标记
    val barWidth = r * 0.075f
    val heights = floatArrayOf(0.16f, 0.28f + 0.04f * breath, 0.16f)
    val gap = r * 0.17f
    for (i in 0 until 3) {
        val bh = r * heights[i]
        val x = center.x + (i - 1) * gap - barWidth / 2f
        drawRoundRect(
            color = (if (i == 1) cyan else violet).copy(alpha = 0.86f),
            topLeft = Offset(x, center.y - bh / 2f),
            size = Size(barWidth, bh),
            cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
        )
    }
}

private fun DrawScope.drawPausedOrb(center: Offset, r: Float, breath: Float) {
    val muted = NovaColors.TextSecondary
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(muted.copy(alpha = 0.16f), Color.Transparent),
            center = center,
            radius = r
        ),
        radius = r,
        center = center
    )
    drawCircle(color = muted.copy(alpha = 0.32f), radius = r * 0.92f, center = center, style = Stroke(1.4.dp.toPx()))
    drawCircle(
        color = muted.copy(alpha = 0.18f + 0.10f * breath),
        radius = r * 0.72f,
        center = center,
        style = Stroke(1.6.dp.toPx())
    )
    drawCircle(color = Color(0xFF0A1222), radius = r * 0.52f, center = center)
    val barWidth = r * 0.13f
    val barHeight = r * 0.42f
    for (sign in listOf(-1f, 1f)) {
        val x = center.x + sign * r * 0.14f - barWidth / 2f
        drawRoundRect(
            color = muted.copy(alpha = 0.80f),
            topLeft = Offset(x, center.y - barHeight / 2f),
            size = Size(barWidth, barHeight),
            cornerRadius = CornerRadius(barWidth / 3f, barWidth / 3f)
        )
    }
}

private fun DrawScope.drawErrorOrb(center: Offset, r: Float, breath: Float) {
    val danger = NovaColors.Danger
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(danger.copy(alpha = 0.24f), danger.copy(alpha = 0.06f), Color.Transparent),
            center = center,
            radius = r
        ),
        radius = r,
        center = center
    )
    drawCircle(color = danger.copy(alpha = 0.55f), radius = r * 0.92f, center = center, style = Stroke(2.dp.toPx()))
    drawCircle(
        color = danger.copy(alpha = 0.20f + 0.14f * breath),
        radius = r * (0.78f + 0.03f * breath),
        center = center,
        style = Stroke(1.6.dp.toPx())
    )
    drawCircle(color = Color(0xFF1A0B12), radius = r * 0.50f, center = center)
    val stroke = 4.2.dp.toPx()
    drawLine(
        color = danger,
        start = Offset(center.x, center.y - r * 0.25f),
        end = Offset(center.x, center.y + r * 0.06f),
        strokeWidth = stroke,
        cap = StrokeCap.Round
    )
    drawCircle(color = danger, radius = 2.8.dp.toPx(), center = Offset(center.x, center.y + r * 0.23f))
}

private fun diamondPath(center: Offset, radius: Float): Path = Path().apply {
    moveTo(center.x, center.y - radius)
    lineTo(center.x + radius, center.y)
    lineTo(center.x, center.y + radius)
    lineTo(center.x - radius, center.y)
    close()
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