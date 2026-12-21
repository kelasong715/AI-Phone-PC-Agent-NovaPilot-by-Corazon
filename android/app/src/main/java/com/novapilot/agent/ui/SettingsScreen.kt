package com.novapilot.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.novapilot.agent.app.AppController
import com.novapilot.agent.core.ApiProfile
import com.novapilot.agent.core.AppSettings
import com.novapilot.agent.core.ConfirmMode
import com.novapilot.agent.core.ConnectionTestResult
import com.novapilot.agent.core.LiveTransportMode
import com.novapilot.agent.core.ModelListResult
import com.novapilot.agent.core.ProviderPreset
import com.novapilot.agent.core.ProviderPresets
import com.novapilot.agent.core.RealtimeProtocol
import com.novapilot.agent.core.UrlNormalizer
import com.novapilot.agent.core.formatCost
import com.novapilot.agent.core.formatDuration
import com.novapilot.agent.core.formatTokenCount
import com.novapilot.agent.data.UsageStats
import com.novapilot.agent.data.UsageStore
import com.novapilot.agent.ui.components.GlassDivider
import com.novapilot.agent.ui.components.GradientButton
import com.novapilot.agent.ui.components.GradientTitle
import com.novapilot.agent.ui.components.NovaCard
import com.novapilot.agent.ui.components.NovaSwitch
import com.novapilot.agent.ui.components.NovaTextField
import com.novapilot.agent.ui.components.OutlineButton
import com.novapilot.agent.ui.theme.NovaColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    controller: AppController,
    settings: AppSettings,
    showSnackbar: (String) -> Unit,
    addProfileRequest: Boolean = false,
    onAddProfileHandled: () -> Unit = {}
) {
    var draft by remember { mutableStateOf(settings) }
    var savedSnapshot by remember { mutableStateOf(settings) }
    var editingSlot by remember { mutableIntStateOf(settings.safeActiveSlot) }
    var scanJob by remember { mutableStateOf<Job?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var scanResult by remember { mutableStateOf<ModelListResult?>(null) }
    var showModelPicker by remember { mutableStateOf(false) }
    val scrollState = rememberScrollState()
    LaunchedEffect(settings) {
        if (draft == savedSnapshot) {
            val changedExternally = settings != savedSnapshot
            draft = settings
            savedSnapshot = settings
            editingSlot = if (changedExternally) {
                settings.safeActiveSlot
            } else {
                settings.slotIndex(editingSlot)
            }
            if (changedExternally) {
                scanJob?.cancel()
                scanJob = null
                scanning = false
                scanResult = null
                showModelPicker = false
            }
        }
    }
    val dirty = draft != savedSnapshot
    val scope = rememberCoroutineScope()
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<ConnectionTestResult?>(null) }
    var showKey by remember { mutableStateOf(false) }
    var showRealtimeKey by remember { mutableStateOf(false) }
    var testingRealtime by remember { mutableStateOf(false) }
    var realtimeTestResult by remember { mutableStateOf<ConnectionTestResult?>(null) }
    var advancedExpanded by remember { mutableStateOf(false) }
    var pricingExpanded by remember { mutableStateOf(false) }
    val usageStats by controller.usageStats.collectAsState()

    LaunchedEffect(addProfileRequest) {
        if (!addProfileRequest) return@LaunchedEffect
        if (draft.apiProfiles.size >= AppSettings.MAX_PROFILES) {
            showSnackbar("最多保存 ${AppSettings.MAX_PROFILES} 套接口，可先删除不用的接口")
        } else {
            scanJob?.cancel()
            scanJob = null
            scanning = false
            scanResult = null
            showModelPicker = false
            draft = draft.addProfile(ApiProfile.blankCustom())
            editingSlot = draft.apiProfiles.lastIndex
            testResult = null
            showKey = false
            showSnackbar("已添加空白接口，填好备注和配置后点底部保存")
            runCatching { scrollState.animateScrollTo(0) }
        }
        onAddProfileHandled()
    }

    val editingProfile = draft.profile(editingSlot)
    val editingIsActive = editingSlot == draft.safeActiveSlot
    val preset = ProviderPresets.byId(editingProfile.providerId)
    val urlError = if (editingProfile.baseUrl.isNotBlank()) {
        UrlNormalizer.validate(editingProfile.baseUrl)
    } else {
        null
    }

    fun cancelScan() {
        scanJob?.cancel()
        scanJob = null
        scanning = false
        scanResult = null
        showModelPicker = false
    }

    fun save() {
        val sanitized = draft.sanitized()
        controller.updateSettings(sanitized)
        draft = sanitized
        savedSnapshot = sanitized
        editingSlot = sanitized.slotIndex(editingSlot)
        showSnackbar("设置已保存并生效")
    }

    fun updateEditingProfile(transform: (ApiProfile) -> ApiProfile) {
        cancelScan()
        draft = draft.withSlot(editingSlot, transform(draft.profile(editingSlot)))
        testResult = null
    }

    fun updateRealtime(transform: (AppSettings) -> AppSettings) {
        draft = transform(draft)
        realtimeTestResult = null
    }

    fun selectEditingSlot(slot: Int) {
        val target = draft.slotIndex(slot)
        if (target == editingSlot) return
        cancelScan()
        editingSlot = target
        testResult = null
        showKey = false
    }

    fun addProfileInDraft() {
        if (draft.apiProfiles.size >= AppSettings.MAX_PROFILES) {
            showSnackbar("最多保存 ${AppSettings.MAX_PROFILES} 套接口，可先删除不用的接口")
            return
        }
        cancelScan()
        draft = draft.addProfile(ApiProfile.blankCustom())
        editingSlot = draft.apiProfiles.lastIndex
        testResult = null
        showKey = false
        scope.launch { runCatching { scrollState.animateScrollTo(0) } }
    }

    fun removeProfileAt(slot: Int) {
        if (draft.apiProfiles.size <= 1) {
            showSnackbar("至少保留一套接口")
            return
        }
        cancelScan()
        val name = draft.profile(slot).displayName(slot)
        val previousEditing = editingSlot
        draft = draft.removeProfile(slot)
        val lastIndex = draft.apiProfiles.lastIndex.coerceAtLeast(0)
        editingSlot = when {
            slot == previousEditing -> slot.coerceIn(0, lastIndex)
            slot < previousEditing -> (previousEditing - 1).coerceIn(0, lastIndex)
            else -> previousEditing.coerceIn(0, lastIndex)
        }
        testResult = null
        showKey = false
        showSnackbar("已移除「$name」，点底部「保存设置」后正式删除")
    }

    fun startModelScan() {
        if (scanning) return
        cancelScan()
        // 用正在编辑的那套接口扫描模型，即使它还不是当前生效接口；扫描不需要先填模型名称
        val requestDraft = draft.switchToSlot(editingSlot)
        val expectedDraft = draft
        val requestSlot = editingSlot
        scanning = true
        val job = scope.launch {
            try {
                val result = controller.scanModels(requestDraft)
                // 等待期间改了地址 / Key 或换了编辑目标，就丢弃过期结果，避免把别的接口模型列出来
                if (draft == expectedDraft && editingSlot == requestSlot) {
                    scanResult = result
                    if (result.success && result.models.isNotEmpty()) showModelPicker = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (draft == expectedDraft && editingSlot == requestSlot) {
                    scanResult = ModelListResult(
                        success = false,
                        models = emptyList(),
                        message = "扫描模型失败：${e.message ?: e.javaClass.simpleName}",
                        latencyMs = 0
                    )
                }
            } finally {
                if (scanJob === coroutineContext[Job]) {
                    scanning = false
                    scanJob = null
                }
            }
        }
        scanJob = job
    }

    fun selectProvider(target: ProviderPreset) {
        if (target.id == editingProfile.providerId) return
        val isCustom = target.id == ProviderPresets.CUSTOM_ID
        updateEditingProfile {
            it.copy(
                providerId = target.id,
                baseUrl = if (isCustom) "" else target.baseUrl,
                model = if (isCustom) "" else target.defaultModels.firstOrNull().orEmpty(),
                // 不同服务商的 Key 不通用，切换后清空，避免把上一家的密钥发给新的接口
                apiKey = ""
            )
        }
    }

    Column(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(top = 14.dp, bottom = 10.dp)
        ) {
            GradientTitle("设置", fontSize = 26)
            Spacer(Modifier.height(3.dp))
            Text(
                text = "保存多套大模型接口与自定义备注，一键扫描可用模型；并调整执行步数与安全确认策略",
                color = NovaColors.TextSecondary,
                fontSize = 12.5.sp
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(scrollState)
                .padding(horizontal = 14.dp)
        ) {
            // ---------- 服务商与接口 ----------
            NovaCard(contentPadding = PaddingValues(15.dp)) {
                SectionHeader(
                    icon = Icons.Rounded.Key,
                    title = "API 接口方案",
                    subtitle = "最多保存 ${AppSettings.MAX_PROFILES} 套接口；备注由你自己起，模型可一键扫描后点选"
                )
                Spacer(Modifier.height(12.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    draft.apiProfiles.forEachIndexed { slot, profile ->
                        ProfileCard(
                            slot = slot,
                            profile = profile,
                            selected = editingSlot == slot,
                            active = draft.safeActiveSlot == slot,
                            canDelete = draft.apiProfiles.size > 1,
                            onClick = { selectEditingSlot(slot) },
                            onDelete = { removeProfileAt(slot) }
                        )
                    }
                }
                Spacer(Modifier.height(9.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "已保存 ${draft.apiProfiles.size}/${AppSettings.MAX_PROFILES} 套接口",
                        color = NovaColors.TextMuted,
                        fontSize = 10.5.sp,
                        modifier = Modifier.weight(1f)
                    )
                    OutlineButton(
                        text = if (draft.apiProfiles.size >= AppSettings.MAX_PROFILES) "已达上限" else "添加接口",
                        onClick = { addProfileInDraft() },
                        enabled = draft.apiProfiles.size < AppSettings.MAX_PROFILES,
                        height = 36.dp,
                        tint = NovaColors.Cyan,
                        borderColor = NovaColors.Cyan.copy(alpha = 0.45f),
                        icon = Icons.Rounded.Add
                    )
                }
                Spacer(Modifier.height(9.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "正在编辑：${editingProfile.displayName(editingSlot)}",
                            color = NovaColors.TextSecondary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (editingIsActive) {
                                "这组接口当前生效，下发任务时会使用它；每套接口的 Key 独立加密保存"
                            } else {
                                "修改后点底部「保存设置」；也可以立即设为当前生效"
                            },
                            color = NovaColors.TextMuted,
                            fontSize = 10.5.sp,
                            lineHeight = 14.5.sp
                        )
                    }
                    if (!editingIsActive) {
                        Spacer(Modifier.width(8.dp))
                        OutlineButton(
                            text = "设为当前生效",
                            onClick = {
                                draft = draft.switchToSlot(editingSlot)
                                testResult = null
                            },
                            height = 36.dp,
                            tint = NovaColors.Cyan,
                            borderColor = NovaColors.Cyan.copy(alpha = 0.45f)
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                GlassDivider()
                Spacer(Modifier.height(12.dp))
                NovaTextField(
                    value = editingProfile.remark,
                    onValueChange = { value ->
                        updateEditingProfile { it.copy(remark = value.take(ApiProfile.MAX_REMARK_LENGTH)) }
                    },
                    label = "备注名称（自己起名）",
                    placeholder = "例如：官方 / 公司中转 / 备用",
                    supportingText = "显示在对话页右上角的接口菜单里，最多 ${ApiProfile.MAX_REMARK_LENGTH} 个字；留空则显示「接口 ${editingSlot + 1}」"
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "服务商",
                    color = NovaColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(7.dp))
                ProviderChips(
                    selectedId = editingProfile.providerId,
                    onSelect = { selectProvider(it) }
                )
                Spacer(Modifier.height(12.dp))
                NovaTextField(
                    value = editingProfile.baseUrl,
                    onValueChange = { value ->
                        updateEditingProfile { it.copy(baseUrl = value) }
                    },
                    label = "Base URL（接口地址）",
                    placeholder = "例如：https://api.deepseek.com/v1",
                    supportingText = when {
                        editingProfile.baseUrl.isBlank() ->
                            "填写 OpenAI 兼容接口地址（一般以 /v1 结尾，不要带 /chat/completions）"
                        urlError != null -> urlError
                        editingProfile.baseUrl.trim().startsWith("http://", ignoreCase = true) ->
                            "${UrlNormalizer.endpoint(editingProfile.baseUrl)}（HTTP 明文传输，API Key 可能被截获，建议改用 HTTPS）"
                        else -> "将请求 ${UrlNormalizer.endpoint(editingProfile.baseUrl)}"
                    },
                    isError = urlError != null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
                )
                Spacer(Modifier.height(8.dp))
                NovaTextField(
                    value = editingProfile.apiKey,
                    onValueChange = { value ->
                        updateEditingProfile { it.copy(apiKey = value) }
                    },
                    label = "API Key",
                    placeholder = if (preset.id == ProviderPresets.CUSTOM_ID) {
                        "填写这组接口的 API Key"
                    } else {
                        preset.keyHint
                    },
                    supportingText = "「${editingProfile.displayName(editingSlot)}」的 Key 独立加密保存在本机（Android Keystore），不会上传到其它服务器",
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(
                                imageVector = if (showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (showKey) "隐藏 API Key" else "显示 API Key",
                                tint = NovaColors.TextSecondary
                            )
                        }
                    }
                )
                Spacer(Modifier.height(8.dp))
                NovaTextField(
                    value = editingProfile.model,
                    onValueChange = { value ->
                        updateEditingProfile { it.copy(model = value) }
                    },
                    label = "模型名称",
                    placeholder = preset.defaultModels.firstOrNull()
                        ?: "例如：deepseek-flash / gpt-4o（以服务商说明为准）",
                    supportingText = when {
                        preset.id == ProviderPresets.CUSTOM_ID ->
                            "可手动填写模型 ID，或点下方「一键扫描模型」获取这套 API Key 的可用模型后点选"
                        preset.id == ProviderPresets.DEEPSEEK_ID ->
                            "deepseek-flash 即 DeepSeek-V4.1-Flash-1214（1214 版）；也可点「一键扫描模型」查看当前 Key 实际可用的模型"
                        else -> "点选下方常见模型、手动填写，或点「一键扫描模型」从当前 Key 的可用模型里点选"
                    }
                )
                Spacer(Modifier.height(2.dp))
                OutlineButton(
                    text = if (scanning) "正在扫描模型…" else "一键扫描模型",
                    onClick = { startModelScan() },
                    enabled = !scanning && !testing,
                    modifier = Modifier.fillMaxWidth(),
                    icon = Icons.Rounded.Search,
                    tint = NovaColors.Violet,
                    borderColor = NovaColors.Violet.copy(alpha = 0.5f),
                    height = 44.dp
                )
                if (scanning) {
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            color = NovaColors.Violet,
                            strokeWidth = 2.dp,
                            trackColor = Color(0x228B7CFF)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "正在查询「${editingProfile.displayName(editingSlot)}」的可用模型：${UrlNormalizer.modelsEndpoint(editingProfile.baseUrl)}…",
                            color = NovaColors.TextSecondary,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp
                        )
                    }
                }
                scanResult?.let { result ->
                    Spacer(Modifier.height(8.dp))
                    ScanResultCard(
                        result = result,
                        onChoose = if (result.success) {
                            { showModelPicker = true }
                        } else {
                            null
                        }
                    )
                }
                if (preset.defaultModels.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    ModelChips(
                        models = preset.defaultModels,
                        selected = editingProfile.model,
                        onSelect = { model ->
                            updateEditingProfile { it.copy(model = model) }
                        }
                    )
                }
                Spacer(Modifier.height(10.dp))
                PricingEditor(
                    inputPrice = editingProfile.priceInputPerMillion,
                    outputPrice = editingProfile.priceOutputPerMillion,
                    expanded = pricingExpanded,
                    onToggle = { pricingExpanded = !pricingExpanded },
                    onChange = { input, output ->
                        updateEditingProfile {
                            it.copy(priceInputPerMillion = input, priceOutputPerMillion = output)
                        }
                    }
                )
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlineButton(
                        text = if (testing) "正在测试…" else "测试连接",
                        onClick = {
                            if (!testing && !scanning) {
                                testing = true
                                testResult = null
                                // 以正在编辑的那套接口作为当前配置去测试，即使它不是当前生效接口
                                val requestDraft = draft.switchToSlot(editingSlot)
                                val expectedDraft = draft
                                val requestSlot = editingSlot
                                scope.launch {
                                    val result = controller.testConnection(requestDraft)
                                    // 等待期间如果用户改了地址/Key/模型或切换了编辑目标，就丢弃过期结果，避免误报
                                    if (draft == expectedDraft && editingSlot == requestSlot) testResult = result
                                    testing = false
                                }
                            }
                        },
                        enabled = !testing && !scanning,
                        modifier = Modifier.weight(1f),
                        icon = Icons.Rounded.Link,
                        tint = NovaColors.Cyan,
                        borderColor = NovaColors.Cyan.copy(alpha = 0.45f),
                        height = 46.dp
                    )
                }
                if (testing) {
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            color = NovaColors.Cyan,
                            strokeWidth = 2.dp,
                            trackColor = Color(0x225FE8FF)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "正在向「${editingProfile.displayName(editingSlot)}」的 ${editingProfile.model.ifBlank { "模型" }} 发送测试请求…",
                            color = NovaColors.TextSecondary,
                            fontSize = 11.5.sp
                        )
                    }
                }
                testResult?.let { result ->
                    Spacer(Modifier.height(10.dp))
                    TestResultCard(result)
                }
            }

            Spacer(Modifier.height(14.dp))

            // ---------- 执行与安全 ----------
            NovaCard(contentPadding = PaddingValues(15.dp)) {
                SectionHeader(
                    icon = Icons.Rounded.Shield,
                    title = "执行与安全",
                    subtitle = "决定星控能走多远，以及什么时候先问你"
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "操作确认模式",
                    color = NovaColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(7.dp))
                ConfirmMode.values().forEachIndexed { index, mode ->
                    if (index > 0) Spacer(Modifier.height(8.dp))
                    ConfirmModeOption(
                        mode = mode,
                        selected = draft.confirmMode == mode,
                        recommended = mode == ConfirmMode.SMART,
                        onClick = { draft = draft.copy(confirmMode = mode) }
                    )
                }

                Spacer(Modifier.height(16.dp))
                val unlimitedSteps = draft.maxSteps <= 0
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "执行步数无上限",
                            color = NovaColors.TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (unlimitedSteps) {
                                "已开启：任务会一直执行，直到完成或你点停止"
                            } else {
                                "已关闭：最多连续执行 ${draft.maxSteps.coerceAtLeast(AppSettings.MIN_STEPS_LIMIT)} 步"
                            },
                            color = NovaColors.Cyan,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    NovaSwitch(
                        checked = unlimitedSteps,
                        onCheckedChange = { enabled ->
                            draft = draft.copy(
                                maxSteps = if (enabled) {
                                    AppSettings.UNLIMITED_STEPS
                                } else {
                                    AppSettings.DEFAULT_LIMITED_STEPS
                                }
                            )
                        }
                    )
                }
                if (!unlimitedSteps) {
                    Spacer(Modifier.height(4.dp))
                    Slider(
                        value = draft.maxSteps.toFloat(),
                        onValueChange = { raw ->
                            val snapped = ((raw / 5f).roundToInt() * 5)
                                .coerceIn(AppSettings.MIN_STEPS_LIMIT, AppSettings.MAX_STEPS_LIMIT)
                            draft = draft.copy(maxSteps = snapped)
                        },
                        valueRange = AppSettings.MIN_STEPS_LIMIT.toFloat()..AppSettings.MAX_STEPS_LIMIT.toFloat(),
                        steps = 10,
                        colors = novaSliderColors()
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = if (unlimitedSteps) {
                        "不限制单条指令的执行步数，适合步骤较多的长任务；任务完成、向你提问或你点击「停止」时结束。停止按钮会在聊天页、悬浮胶囊和通知栏始终保留。"
                    } else {
                        "单条指令最多连续执行的操作步数；达到上限会自动停下，之后可以继续发消息让它接着做。"
                    },
                    color = NovaColors.TextMuted,
                    fontSize = 11.sp,
                    lineHeight = 15.5.sp
                )

                Spacer(Modifier.height(12.dp))
                SliderBlock(
                    title = "步进间隔",
                    valueText = "${draft.stepDelayMs} ms",
                    description = "每执行完一步后的等待时间，过短可能来不及等页面加载完成；推荐 400–800ms。"
                ) {
                    Slider(
                        value = draft.stepDelayMs.toFloat(),
                        onValueChange = { raw ->
                            val snapped = ((raw / 100f).roundToInt() * 100).coerceIn(0, 2000)
                            draft = draft.copy(stepDelayMs = snapped.toLong())
                        },
                        valueRange = 0f..2000f,
                        steps = 19,
                        colors = novaSliderColors()
                    )
                }

                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0x14FFFFFF))
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Rounded.Image,
                        contentDescription = null,
                        tint = NovaColors.Cyan,
                        modifier = Modifier.size(19.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "视觉模式（截屏理解界面）",
                            color = NovaColors.TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "视觉模式跟随每套接口单独保存（当前编辑：${editingProfile.displayName(editingSlot)}）。每步截屏并等比缩放到最长边 1280px JPEG 发送给模型，观察坐标、控件中心与截图保持同一尺寸，视觉定位更准；接口不支持图片时只会自动降级当前接口为纯控件树模式。",
                            color = NovaColors.TextMuted,
                            fontSize = 11.sp,
                            lineHeight = 15.5.sp
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    NovaSwitch(
                        checked = editingProfile.visionEnabled,
                        onCheckedChange = { enabled ->
                            updateEditingProfile { it.copy(visionEnabled = enabled) }
                        }
                    )
                }

                Spacer(Modifier.height(12.dp))
                GlassDivider()
                Spacer(Modifier.height(12.dp))
                ToggleSettingRow(
                    icon = Icons.Rounded.Bolt,
                    title = "接口失败自动切换备用",
                    description = "仅当当前接口返回 401/402/403/429（Key 无效、余额不足、被限流）时，自动切到下一套已配置接口并继续当前任务。默认关闭，避免在不知情时切到单价更高的接口；遇到图片任务时会跳过未开启视觉的接口。也可以随时用快捷设置磁贴手动切换。",
                    checked = draft.autoFailover,
                    accent = NovaColors.Cyan,
                    onCheckedChange = { draft = draft.copy(autoFailover = it) }
                )
                Spacer(Modifier.height(10.dp))
                ToggleSettingRow(
                    icon = Icons.Rounded.Home,
                    title = "开始前先回到桌面",
                    description = "默认开启：新任务开始前按 Home 回到桌面，避免误操作星控自身界面。关闭后任务会从你当前停留的页面直接开始，适合「帮我处理眼前这个页面」；对话输入栏也能临时开关这一项。",
                    checked = draft.returnHomeBeforeTask,
                    accent = NovaColors.Violet,
                    onCheckedChange = { draft = draft.copy(returnHomeBeforeTask = it) }
                )
            }

            Spacer(Modifier.height(14.dp))

            // ---------- 实时互动（Skydive 风格） ----------
            RealtimeSettingsCard(
                draft = draft,
                onUpdate = { transform -> updateRealtime(transform) },
                testing = testingRealtime,
                testResult = realtimeTestResult,
                showKey = showRealtimeKey,
                onToggleShowKey = { showRealtimeKey = !showRealtimeKey },
                onCopyCurrentKey = {
                    updateRealtime {
                        it.copy(liveRealtimeApiKey = it.activeProfile.apiKey)
                    }
                    showSnackbar("已填入当前生效接口的 API Key，保存后生效")
                },
                onTest = {
                    if (!testingRealtime) {
                        testingRealtime = true
                        realtimeTestResult = null
                        val requestDraft = draft.copy(liveTransport = LiveTransportMode.REALTIME)
                        val expectedDraft = draft
                        scope.launch {
                            val result = try {
                                controller.testRealtimeConnection(requestDraft)
                            } catch (e: CancellationException) {
                                testingRealtime = false
                                throw e
                            } catch (e: Throwable) {
                                ConnectionTestResult(
                                    success = false,
                                    latencyMs = 0,
                                    message = "测试失败：${e.message ?: e.javaClass.simpleName}"
                                )
                            }
                            if (draft == expectedDraft) realtimeTestResult = result
                            testingRealtime = false
                        }
                    }
                }
            )

            Spacer(Modifier.height(14.dp))

            // ---------- Token 用量与费用 ----------
            UsageStatsCard(
                profiles = draft.apiProfiles,
                statsBySlot = usageStats,
                onResetSlot = { slot, name ->
                    controller.resetUsage(slot)
                    showSnackbar("已清零「$name」的用量统计")
                }
            )

            Spacer(Modifier.height(14.dp))

            // ---------- 高级选项 ----------
            NovaCard(contentPadding = PaddingValues(0.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { advancedExpanded = !advancedExpanded }
                        .padding(horizontal = 15.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Rounded.Tune,
                        contentDescription = null,
                        tint = NovaColors.Violet,
                        modifier = Modifier.size(19.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "高级选项",
                            color = NovaColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "请求超时、采样温度（一般保持默认即可）",
                            color = NovaColors.TextMuted,
                            fontSize = 11.sp
                        )
                    }
                    Icon(
                        imageVector = if (advancedExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = if (advancedExpanded) "收起高级选项" else "展开高级选项",
                        tint = NovaColors.TextSecondary
                    )
                }
                if (advancedExpanded) {
                    Column(Modifier.padding(start = 15.dp, end = 15.dp, bottom = 14.dp)) {
                        GlassDivider()
                        Spacer(Modifier.height(12.dp))
                        SliderBlock(
                            title = "请求超时",
                            valueText = "${draft.requestTimeoutSec} 秒",
                            description = "单次模型请求的最长等待时间。推理类模型较慢时可以调大。"
                        ) {
                            Slider(
                                value = draft.requestTimeoutSec.toFloat(),
                                onValueChange = { raw ->
                                    val snapped = ((raw / 15f).roundToInt() * 15).coerceIn(15, 300)
                                    draft = draft.copy(requestTimeoutSec = snapped)
                                },
                                valueRange = 15f..300f,
                                steps = 18,
                                colors = novaSliderColors()
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        SliderBlock(
                            title = "采样温度",
                            valueText = String.format(Locale.US, "%.1f", draft.temperature),
                            description = "越低越稳定，越高越发散；对 o1/o3/o4/gpt-5、qwq 等部分推理模型会自动省略该参数。DeepSeek 官方模型支持该参数，思考模式下可能不生效。"
                        ) {
                            Slider(
                                value = draft.temperature.toFloat(),
                                onValueChange = { raw ->
                                    val snapped = ((raw * 10f).roundToInt().coerceIn(0, 10)) / 10.0
                                    draft = draft.copy(temperature = snapped)
                                },
                                valueRange = 0f..1f,
                                steps = 9,
                                colors = novaSliderColors()
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        GlassDivider()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xCC0A1020))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (dirty) "有未保存的修改" else "所有设置已保存",
                    color = if (dirty) NovaColors.Warning else NovaColors.TextMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = if (dirty) "点击右侧按钮应用修改" else "修改后记得点击保存",
                    color = NovaColors.TextMuted,
                    fontSize = 10.5.sp
                )
            }
            GradientButton(
                text = "保存设置",
                onClick = { save() },
                enabled = dirty,
                modifier = Modifier.width(136.dp),
                height = 44.dp,
                icon = Icons.Rounded.Save
            )
        }
    }

    val pickerResult = scanResult
    if (showModelPicker && pickerResult != null && pickerResult.success && pickerResult.models.isNotEmpty()) {
        ModelPickerDialog(
            models = pickerResult.models,
            currentModel = editingProfile.model,
            profileName = editingProfile.displayName(editingSlot),
            onSelect = { model ->
                updateEditingProfile { it.copy(model = model) }
                showModelPicker = false
                showSnackbar("已填入模型：$model")
            },
            onDismiss = { showModelPicker = false },
            onRescan = { startModelScan() }
        )
    }
}

@Composable
private fun SectionHeader(icon: ImageVector, title: String, subtitle: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(
                    Brush.linearGradient(
                        listOf(NovaColors.Cyan.copy(alpha = 0.20f), NovaColors.Violet.copy(alpha = 0.24f))
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = NovaColors.Cyan, modifier = Modifier.size(19.dp))
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = NovaColors.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = NovaColors.TextMuted, fontSize = 11.sp)
        }
    }
}

@Composable
private fun ProfileCard(
    slot: Int,
    profile: ApiProfile,
    selected: Boolean,
    active: Boolean,
    canDelete: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    val shape = RoundedCornerShape(14.dp)
    val presetName = ProviderPresets.byId(profile.providerId).name
    val statusText = when {
        profile.isConfigured -> "$presetName · ${profile.model} · 已配置"
        profile.providerId == ProviderPresets.DEEPSEEK_ID &&
            profile.apiKey.isBlank() &&
            UrlNormalizer.normalizeBase(profile.baseUrl).isNotBlank() &&
            profile.model.isNotBlank() -> "$presetName · 待填写 API Key"
        profile.baseUrl.isBlank() && profile.apiKey.isBlank() && profile.model.isBlank() ->
            "$presetName · 未配置，点此编辑"
        else -> "$presetName · 待补全接口 / Key / 模型"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                if (selected) {
                    Brush.horizontalGradient(
                        listOf(
                            NovaColors.Cyan.copy(alpha = 0.20f),
                            NovaColors.Violet.copy(alpha = 0.18f)
                        )
                    )
                } else {
                    SolidColor(Color(0x12FFFFFF))
                }
            )
            .border(
                1.dp,
                if (selected) NovaColors.Cyan.copy(alpha = 0.75f) else Color(0x2EFFFFFF),
                shape
            )
            .clickable(onClick = onClick)
            .padding(start = 11.dp, end = 6.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(NovaColors.Cyan.copy(alpha = if (selected) 0.22f else 0.10f))
                .border(1.dp, NovaColors.Cyan.copy(alpha = if (selected) 0.65f else 0.25f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "${slot + 1}",
                color = if (selected) NovaColors.Cyan else NovaColors.TextSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = profile.displayName(slot),
                    color = if (selected) NovaColors.TextPrimary else NovaColors.TextSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (active) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(NovaColors.Success.copy(alpha = 0.18f))
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "生效中",
                            color = NovaColors.Success,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = statusText,
                color = if (selected) NovaColors.Cyan.copy(alpha = 0.9f) else NovaColors.TextMuted,
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (canDelete) {
            IconButton(
                onClick = onDelete,
                modifier = Modifier.size(34.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "删除接口 ${profile.displayName(slot)}",
                    tint = NovaColors.TextMuted,
                    modifier = Modifier.size(17.dp)
                )
            }
        } else {
            Spacer(Modifier.width(5.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderChips(
    selectedId: String,
    onSelect: (ProviderPreset) -> Unit
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        ProviderPresets.all.forEach { preset ->
            val selected = preset.id == selectedId
            val shape = RoundedCornerShape(12.dp)
            Box(
                modifier = Modifier
                    .clip(shape)
                    .background(
                        if (selected) {
                            Brush.horizontalGradient(
                                listOf(NovaColors.Cyan.copy(alpha = 0.24f), NovaColors.Violet.copy(alpha = 0.24f))
                            )
                        } else {
                            SolidColor(Color(0x14FFFFFF))
                        }
                    )
                    .border(
                        1.dp,
                        if (selected) NovaColors.Cyan.copy(alpha = 0.75f) else Color(0x2EFFFFFF),
                        shape
                    )
                    .clickable { onSelect(preset) }
                    .padding(horizontal = 11.dp, vertical = 7.dp)
            ) {
                Text(
                    text = preset.name,
                    color = if (selected) NovaColors.Cyan else NovaColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelChips(
    models: List<String>,
    selected: String,
    onSelect: (String) -> Unit
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        models.forEach { model ->
            val isSelected = model == selected
            val shape = RoundedCornerShape(10.dp)
            Box(
                modifier = Modifier
                    .clip(shape)
                    .background(if (isSelected) NovaColors.Cyan.copy(alpha = 0.16f) else Color(0x10FFFFFF))
                    .border(1.dp, if (isSelected) NovaColors.Cyan.copy(alpha = 0.6f) else Color(0x26FFFFFF), shape)
                    .clickable { onSelect(model) }
                    .padding(horizontal = 9.dp, vertical = 6.dp)
            ) {
                Text(
                    text = model,
                    color = if (isSelected) NovaColors.Cyan else NovaColors.TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun ConfirmModeOption(
    mode: ConfirmMode,
    selected: Boolean,
    recommended: Boolean,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) NovaColors.Cyan.copy(alpha = 0.10f) else Color(0x12FFFFFF))
            .border(1.dp, if (selected) NovaColors.Cyan.copy(alpha = 0.65f) else Color(0x22FFFFFF), shape)
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(20.dp)
                .clip(CircleShape)
                .border(1.5.dp, if (selected) NovaColors.Cyan else NovaColors.TextMuted, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            if (selected) {
                Box(
                    Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(NovaColors.Cyan)
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = mode.label + if (recommended) "（推荐）" else "",
                color = if (selected) NovaColors.TextPrimary else NovaColors.TextSecondary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = mode.summary,
                color = NovaColors.TextMuted,
                fontSize = 11.5.sp,
                lineHeight = 16.sp
            )
        }
    }
}

@Composable
private fun SliderBlock(
    title: String,
    valueText: String,
    description: String,
    slider: @Composable () -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                color = NovaColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = valueText,
                color = NovaColors.Cyan,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold
            )
        }
        slider()
        Text(
            text = description,
            color = NovaColors.TextMuted,
            fontSize = 11.sp,
            lineHeight = 15.5.sp
        )
    }
}

@Composable
private fun novaSliderColors() = SliderDefaults.colors(
    thumbColor = NovaColors.Cyan,
    activeTrackColor = NovaColors.Cyan,
    inactiveTrackColor = Color(0xFF1E2A45),
    activeTickColor = NovaColors.Cyan.copy(alpha = 0.55f),
    inactiveTickColor = Color(0x33FFFFFF)
)

@Composable
private fun TestResultCard(result: ConnectionTestResult) {
    val accent = if (result.success) NovaColors.Success else NovaColors.Danger
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(accent.copy(alpha = 0.10f))
            .border(1.dp, accent.copy(alpha = 0.32f), shape)
            .padding(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            imageVector = if (result.success) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = accent,
            modifier = Modifier
                .padding(top = 1.dp)
                .size(18.dp)
        )
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = if (result.success) "连接成功 · ${result.latencyMs} ms" else "连接失败 · ${result.latencyMs} ms",
                color = accent,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = if (result.success) "模型回复：${result.message}" else result.message,
                color = NovaColors.TextPrimary,
                fontSize = 12.sp,
                lineHeight = 17.sp
            )
        }
    }
}

@Composable
private fun ScanResultCard(
    result: ModelListResult,
    onChoose: (() -> Unit)?
) {
    val accent = if (result.success) NovaColors.Success else NovaColors.Danger
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(accent.copy(alpha = 0.10f))
            .border(1.dp, accent.copy(alpha = 0.32f), shape)
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Icon(
                imageVector = if (result.success) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = accent,
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(18.dp)
            )
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (result.success) {
                        "扫描完成 · 找到 ${result.models.size} 个模型 · ${result.latencyMs} ms"
                    } else {
                        "扫描失败"
                    },
                    color = accent,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = result.message,
                    color = NovaColors.TextPrimary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
            }
        }
        if (result.success && onChoose != null) {
            Spacer(Modifier.height(9.dp))
            OutlineButton(
                text = "重新选择模型（${result.models.size} 个）",
                onClick = onChoose,
                modifier = Modifier.fillMaxWidth(),
                icon = Icons.Rounded.Search,
                tint = NovaColors.Cyan,
                borderColor = NovaColors.Cyan.copy(alpha = 0.45f),
                height = 36.dp
            )
        }
    }
}

@Composable
private fun ModelPickerDialog(
    models: List<String>,
    currentModel: String,
    profileName: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
    onRescan: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    val normalizedQuery = query.trim().lowercase()
    val filtered = remember(models, normalizedQuery) {
        if (normalizedQuery.isEmpty()) {
            models
        } else {
            models.filter { it.lowercase().contains(normalizedQuery) }
        }
    }
    val shape = RoundedCornerShape(22.dp)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(Brush.verticalGradient(listOf(Color(0xFF16223D), Color(0xFF0A1122))))
                    .border(
                        1.dp,
                        Brush.linearGradient(
                            listOf(
                                NovaColors.Cyan.copy(alpha = 0.55f),
                                Color(0x22FFFFFF),
                                NovaColors.Violet.copy(alpha = 0.45f)
                            )
                        ),
                        shape
                    )
                    .padding(16.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "选择模型（${models.size}）",
                            color = NovaColors.TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "「$profileName」的 API Key 可用模型；点一下即可填入模型名称",
                            color = NovaColors.TextSecondary,
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        )
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(34.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭模型列表",
                            tint = NovaColors.TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                NovaTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = "搜索模型",
                    placeholder = "输入关键词过滤，例如 deepseek / flash",
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = NovaColors.TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                )
                Spacer(Modifier.height(8.dp))
                if (filtered.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 110.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "没有匹配「${query.trim()}」的模型",
                            color = NovaColors.TextMuted,
                            fontSize = 12.5.sp
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 300.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(filtered, key = { it }) { model ->
                            ModelPickerRow(
                                model = model,
                                selected = model == currentModel.trim(),
                                onClick = { onSelect(model) }
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "只读取模型列表，不会发送聊天内容或屏幕信息。列表来自当前这套接口的 /models。",
                    color = NovaColors.TextMuted,
                    fontSize = 10.5.sp,
                    lineHeight = 14.5.sp
                )
                Spacer(Modifier.height(8.dp))
                OutlineButton(
                    text = "重新扫描模型",
                    onClick = onRescan,
                    modifier = Modifier.fillMaxWidth(),
                    icon = Icons.Rounded.Refresh,
                    tint = NovaColors.Cyan,
                    borderColor = NovaColors.Cyan.copy(alpha = 0.45f),
                    height = 42.dp
                )
            }
        }
    }
}

@Composable
private fun ModelPickerRow(
    model: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) NovaColors.Cyan.copy(alpha = 0.16f) else Color(0x12FFFFFF))
            .border(1.dp, if (selected) NovaColors.Cyan.copy(alpha = 0.65f) else Color(0x22FFFFFF), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = model,
            color = if (selected) NovaColors.Cyan else NovaColors.TextPrimary,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.width(8.dp))
        if (selected) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(NovaColors.Cyan.copy(alpha = 0.18f))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = "当前",
                    color = NovaColors.Cyan,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        } else {
            Text(
                text = "填入",
                color = NovaColors.TextMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

private fun formatPriceInput(value: Double): String = when {
    !value.isFinite() || value <= 0.0 -> ""
    value == value.toLong().toDouble() -> value.toLong().toString()
    else -> String.format(Locale.US, "%.4f", value).trimEnd('0').trimEnd('.')
}

private fun parsePriceInput(text: String): Double =
    text.trim().toDoubleOrNull()?.takeIf { it.isFinite() }?.coerceIn(0.0, ApiProfile.MAX_PRICE_PER_MILLION) ?: 0.0

@Composable
private fun PricingEditor(
    inputPrice: Double,
    outputPrice: Double,
    expanded: Boolean,
    onToggle: () -> Unit,
    onChange: (Double, Double) -> Unit
) {
    var inputText by remember { mutableStateOf(formatPriceInput(inputPrice)) }
    var outputText by remember { mutableStateOf(formatPriceInput(outputPrice)) }
    LaunchedEffect(inputPrice) {
        if (parsePriceInput(inputText) != inputPrice) inputText = formatPriceInput(inputPrice)
    }
    LaunchedEffect(outputPrice) {
        if (parsePriceInput(outputText) != outputPrice) outputText = formatPriceInput(outputPrice)
    }
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color(0x12FFFFFF))
            .border(1.dp, Color(0x24FFFFFF), shape)
            .padding(horizontal = 11.dp, vertical = 9.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Bolt,
                contentDescription = null,
                tint = if (inputPrice > 0.0 || outputPrice > 0.0) NovaColors.Cyan else NovaColors.TextMuted,
                modifier = Modifier.size(15.dp)
            )
            Spacer(Modifier.width(7.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = "费用估算单价（可选）",
                    color = NovaColors.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = if (inputPrice > 0.0 || outputPrice > 0.0) {
                        "输入 ¥${formatPriceInput(inputPrice).ifEmpty { "0" }} / 输出 ¥${formatPriceInput(outputPrice).ifEmpty { "0" }} · 每百万 Token"
                    } else {
                        "未填写，只统计 Token 不估算费用"
                    },
                    color = if (inputPrice > 0.0 || outputPrice > 0.0) NovaColors.Cyan else NovaColors.TextMuted,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = if (expanded) "收起单价设置" else "展开单价设置",
                tint = NovaColors.TextSecondary,
                modifier = Modifier.size(20.dp)
            )
        }
        if (expanded) {
            Spacer(Modifier.height(9.dp))
            Text(
                text = "按服务商官网的人民币单价填写，例如 DeepSeek 输入 2、输出 8；仅在本机估算展示，不会参与扣费。0 或留空表示不估算该接口费用。",
                color = NovaColors.TextMuted,
                fontSize = 10.5.sp,
                lineHeight = 15.sp
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NovaTextField(
                    value = inputText,
                    onValueChange = { raw ->
                        val cleaned = raw.replace('，', '.').replace(',', '.').trim()
                        if (cleaned.length <= 8 && cleaned.count { it == '.' } <= 1 && cleaned.all { it.isDigit() || it == '.' }) {
                            inputText = cleaned
                            onChange(parsePriceInput(cleaned), parsePriceInput(outputText))
                        }
                    },
                    label = "输入 ¥ / 百万 Token",
                    placeholder = "如 2",
                    modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                )
                NovaTextField(
                    value = outputText,
                    onValueChange = { raw ->
                        val cleaned = raw.replace('，', '.').replace(',', '.').trim()
                        if (cleaned.length <= 8 && cleaned.count { it == '.' } <= 1 && cleaned.all { it.isDigit() || it == '.' }) {
                            outputText = cleaned
                            onChange(parsePriceInput(inputText), parsePriceInput(cleaned))
                        }
                    },
                    label = "输出 ¥ / 百万 Token",
                    placeholder = "如 8",
                    modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                )
            }
        }
    }
}

@Composable
private fun ToggleSettingRow(
    icon: ImageVector,
    title: String,
    description: String,
    checked: Boolean,
    accent: Color,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0x14FFFFFF))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(19.dp)
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                color = NovaColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = description,
                color = NovaColors.TextMuted,
                fontSize = 11.sp,
                lineHeight = 15.5.sp
            )
        }
        Spacer(Modifier.width(8.dp))
        NovaSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun UsageStatsCard(
    profiles: List<ApiProfile>,
    statsBySlot: Map<Int, UsageStats>,
    onResetSlot: (Int, String) -> Unit
) {
    val todayKey = UsageStore.dayKey(System.currentTimeMillis())
    val rows = profiles.mapIndexed { slot, profile ->
        val raw = statsBySlot[slot]
        val todayValid = raw != null && raw.todayDate == todayKey
        val todayRequests = if (todayValid) raw!!.todayRequests else 0
        val todayTokens = if (todayValid) raw!!.todayTotalTokens else 0L
        val todayCost = if (todayValid) raw!!.todayEstimatedCost(profile) else 0.0
        val todayElapsed = if (todayValid) raw!!.todayElapsedMs else 0L
        UsageRowModel(
            slot = slot,
            name = profile.displayName(slot),
            requests = raw?.requests ?: 0,
            totalTokens = raw?.totalTokens ?: 0L,
            totalCost = raw?.estimatedCost(profile) ?: 0.0,
            todayRequests = todayRequests,
            todayTokens = todayTokens,
            todayCost = todayCost,
            todayElapsed = todayElapsed,
            hasAny = (raw?.requests ?: 0) > 0
        )
    }
    val totalTodayTokens = rows.sumOf { it.todayTokens }
    val totalTodayCost = rows.sumOf { it.todayCost }
    val totalTodayRequests = rows.sumOf { it.todayRequests }
    val anyPriced = profiles.any { it.priceInputPerMillion > 0.0 || it.priceOutputPerMillion > 0.0 }

    NovaCard(contentPadding = PaddingValues(15.dp)) {
        SectionHeader(
            icon = Icons.Rounded.Bolt,
            title = "Token 用量与费用",
            subtitle = "只在本机统计；今日数据按本机日期自动归零，重启应用不会丢失累计"
        )
        Spacer(Modifier.height(11.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(
                    Brush.linearGradient(
                        listOf(NovaColors.Cyan.copy(alpha = 0.13f), NovaColors.Violet.copy(alpha = 0.13f))
                    )
                )
                .border(1.dp, NovaColors.Cyan.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("今日全部接口", color = NovaColors.TextSecondary, fontSize = 11.sp)
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${formatTokenCount(totalTodayTokens)} Token · $totalTodayRequests 次请求",
                    color = NovaColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                text = if (anyPriced) "约 ${formatCost(totalTodayCost)}" else "未填单价",
                color = if (anyPriced) NovaColors.Cyan else NovaColors.TextMuted,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(Modifier.height(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            rows.forEach { row ->
                val shape = RoundedCornerShape(13.dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(Color(0x12FFFFFF))
                        .border(1.dp, Color(0x22FFFFFF), shape)
                        .padding(horizontal = 11.dp, vertical = 9.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(if (row.hasAny) NovaColors.Cyan else NovaColors.TextMuted.copy(alpha = 0.4f))
                        )
                        Spacer(Modifier.width(7.dp))
                        Text(
                            text = row.name,
                            color = NovaColors.TextPrimary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (row.hasAny) {
                            Text(
                                text = "清零",
                                color = NovaColors.TextMuted,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onResetSlot(row.slot, row.name) }
                                    .padding(horizontal = 6.dp, vertical = 3.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(5.dp))
                    Text(
                        text = if (!row.hasAny) {
                            "还没有调用记录"
                        } else {
                            buildString {
                                append("今日 ").append(formatTokenCount(row.todayTokens)).append(" Token")
                                if (row.todayRequests > 0) append(" · ").append(row.todayRequests).append(" 次")
                                if (row.todayElapsed > 0) append(" · 模型耗时 ").append(formatDuration(row.todayElapsed))
                                if (row.todayCost > 0.0) append(" · 约 ").append(formatCost(row.todayCost))
                                append("\n累计 ").append(formatTokenCount(row.totalTokens)).append(" Token")
                                append(" · ").append(row.requests).append(" 次")
                                if (row.totalCost > 0.0) append(" · 约 ").append(formatCost(row.totalCost))
                            }
                        },
                        color = if (row.hasAny) NovaColors.TextSecondary else NovaColors.TextMuted,
                        fontSize = 11.sp,
                        lineHeight = 16.sp
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "提示：只有接口响应里带 usage 字段时才会记录 Token；费用按上面「费用估算单价」本地估算，实际以服务商账单为准。在「设置」里展开对应接口的单价即可看到费用。",
            color = NovaColors.TextMuted,
            fontSize = 10.5.sp,
            lineHeight = 15.sp
        )
    }
}

private data class UsageRowModel(
    val slot: Int,
    val name: String,
    val requests: Int,
    val totalTokens: Long,
    val totalCost: Double,
    val todayRequests: Int,
    val todayTokens: Long,
    val todayCost: Double,
    val todayElapsed: Long,
    val hasAny: Boolean
)
@Composable
private fun RealtimeSettingsCard(
    draft: AppSettings,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    testing: Boolean,
    testResult: ConnectionTestResult?,
    showKey: Boolean,
    onToggleShowKey: () -> Unit,
    onCopyCurrentKey: () -> Unit,
    onTest: () -> Unit
) {
    val urlError = RealtimeProtocol.validateBaseUrl(draft.liveRealtimeBaseUrl)
    val configured = draft.liveRealtimeConfigured
    NovaCard(contentPadding = PaddingValues(15.dp)) {
        SectionHeader(
            icon = Icons.Rounded.GraphicEq,
            title = "实时互动（Skydive 风格）",
            subtitle = "独立路线选择：兼容极速直接复用上面的接口；原生实时使用 Realtime WebSocket 接口"
        )
        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            RealtimeRouteOption(
                modifier = Modifier.weight(1f),
                selected = draft.liveTransport == LiveTransportMode.COMPAT,
                icon = Icons.Rounded.Bolt,
                title = LiveTransportMode.COMPAT.label,
                subtitle = "复用当前接口 · 零配置",
                onClick = { onUpdate { it.copy(liveTransport = LiveTransportMode.COMPAT) } }
            )
            RealtimeRouteOption(
                modifier = Modifier.weight(1f),
                selected = draft.liveTransport == LiveTransportMode.REALTIME,
                icon = Icons.Rounded.GraphicEq,
                title = LiveTransportMode.REALTIME.label,
                subtitle = "WebSocket 常驻 · 流式决策",
                onClick = { onUpdate { it.copy(liveTransport = LiveTransportMode.REALTIME) } }
            )
        }
        Spacer(Modifier.height(7.dp))
        Text(
            text = if (draft.liveTransport == LiveTransportMode.COMPAT) {
                "兼容极速：使用「${draft.activeProfile.displayName(draft.safeActiveSlot)}」现有的视觉模型，缩短步进间隔并用连续语音边说边做，不需要额外填写任何 Key。"
            } else {
                "原生实时：通过 WebSocket 保持会话并逐轮发送屏幕截图与指令；每轮仍经过星控的安全确认与动作解析，不是直接放开鼠标键盘。"
            },
            color = NovaColors.TextMuted,
            fontSize = 11.sp,
            lineHeight = 15.5.sp
        )

        Spacer(Modifier.height(12.dp))
        GlassDivider()
        Spacer(Modifier.height(12.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Realtime 接口（原生实时路线使用）",
                color = NovaColors.TextSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = if (configured) "已配置" else "未配置完整",
                color = if (configured) NovaColors.Success else NovaColors.Warning,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        Spacer(Modifier.height(8.dp))
        NovaTextField(
            value = draft.liveRealtimeBaseUrl,
            onValueChange = { value ->
                onUpdate { it.copy(liveRealtimeBaseUrl = value.trimStart()) }
            },
            label = "Realtime 接口地址",
            placeholder = AppSettings.DEFAULT_REALTIME_BASE_URL,
            supportingText = when {
                urlError != null -> urlError
                draft.liveRealtimeBaseUrl.isBlank() ->
                    "留空使用官方默认 ${AppSettings.DEFAULT_REALTIME_BASE_URL}"
                else -> "连接时将请求 ${RealtimeProtocol.buildUrl(draft.liveRealtimeBaseUrl, draft.liveRealtimeModel)}"
            },
            isError = urlError != null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
        )
        Spacer(Modifier.height(8.dp))
        NovaTextField(
            value = draft.liveRealtimeApiKey,
            onValueChange = { value ->
                onUpdate { it.copy(liveRealtimeApiKey = value) }
            },
            label = "Realtime API Key",
            placeholder = "sk-…（OpenAI 官方或支持 Realtime 的中转 Key）",
            supportingText = "独立加密保存在本机，与上面每套兼容接口的 Key 互不影响",
            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = {
                IconButton(onClick = onToggleShowKey) {
                    Icon(
                        imageVector = if (showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        contentDescription = if (showKey) "隐藏 Realtime Key" else "显示 Realtime Key",
                        tint = NovaColors.TextSecondary
                    )
                }
            }
        )
        Spacer(Modifier.height(8.dp))
        NovaTextField(
            value = draft.liveRealtimeModel,
            onValueChange = { value ->
                onUpdate { it.copy(liveRealtimeModel = value.trimStart()) }
            },
            label = "Realtime 模型",
            placeholder = AppSettings.DEFAULT_REALTIME_MODEL,
            supportingText = "按服务端支持的 Realtime 模型填写；切换下方常见型号或手动输入"
        )
        Spacer(Modifier.height(7.dp))
        ModelChips(
            models = listOf("gpt-realtime", "gpt-realtime-mini", "gpt-4o-realtime-preview"),
            selected = draft.liveRealtimeModel,
            onSelect = { model -> onUpdate { it.copy(liveRealtimeModel = model) } }
        )
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlineButton(
                text = "复制当前接口 Key",
                onClick = onCopyCurrentKey,
                enabled = draft.activeProfile.apiKey.isNotBlank() && draft.activeProfile.apiKey != draft.liveRealtimeApiKey,
                modifier = Modifier.weight(1f),
                tint = NovaColors.TextSecondary,
                height = 44.dp
            )
            OutlineButton(
                text = if (testing) "正在测试…" else "测试 Realtime",
                onClick = onTest,
                enabled = !testing && urlError == null && draft.liveRealtimeApiKey.isNotBlank(),
                modifier = Modifier.weight(1f),
                icon = Icons.Rounded.Link,
                tint = NovaColors.Cyan,
                borderColor = NovaColors.Cyan.copy(alpha = 0.45f),
                height = 44.dp
            )
        }
        if (testing) {
            Spacer(Modifier.height(9.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    color = NovaColors.Cyan,
                    strokeWidth = 2.dp,
                    trackColor = Color(0x225FE8FF)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "正在连接 ${RealtimeProtocol.buildUrl(draft.liveRealtimeBaseUrl, draft.liveRealtimeModel)} …",
                    color = NovaColors.TextSecondary,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp
                )
            }
        }
        testResult?.let { result ->
            Spacer(Modifier.height(10.dp))
            TestResultCard(result)
        }

        Spacer(Modifier.height(12.dp))
        GlassDivider()
        Spacer(Modifier.height(12.dp))
        ToggleSettingRow(
            icon = Icons.Rounded.GraphicEq,
            title = "持续语音监听（边说边做）",
            description = "使用系统语音识别持续收音：一句话还没说完时先识别到的稳定内容会立即执行，后续说完若意思变化会自动打断并重规划。首次开启会申请麦克风权限。",
            checked = draft.liveContinuousVoice,
            accent = NovaColors.Cyan,
            onCheckedChange = { enabled -> onUpdate { it.copy(liveContinuousVoice = enabled) } }
        )
        Spacer(Modifier.height(9.dp))
        ToggleSettingRow(
            icon = Icons.Rounded.Bolt,
            title = "语音播报关键结果",
            description = "任务完成、向你提问或需要确认时用系统 TTS 简短播报；播报期间会自动暂停收音，避免把星控自己的声音当成指令。",
            checked = draft.liveSpeakReplies,
            accent = NovaColors.Violet,
            onCheckedChange = { enabled -> onUpdate { it.copy(liveSpeakReplies = enabled) } }
        )
        Spacer(Modifier.height(9.dp))
        ToggleSettingRow(
            icon = Icons.Rounded.Image,
            title = "屏幕实时标注",
            description = "允许模型在实时模式里用 annotate 动作在当前屏幕圈出目标、画出箭头或标点并附短文字；标注只是提示层，不会拦截触摸，也会按设置时间自动消失。",
            checked = draft.liveProactiveAnnotate,
            accent = NovaColors.Pink,
            onCheckedChange = { enabled -> onUpdate { it.copy(liveProactiveAnnotate = enabled) } }
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = "提示：两套路线都可在「实时」页签里随时切换；保存设置后立即生效。",
            color = NovaColors.TextMuted,
            fontSize = 10.5.sp,
            lineHeight = 15.sp
        )
    }
}

@Composable
private fun RealtimeRouteOption(
    modifier: Modifier,
    selected: Boolean,
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(if (selected) NovaColors.Cyan.copy(alpha = 0.12f) else Color(0x12FFFFFF))
            .border(1.dp, if (selected) NovaColors.Cyan.copy(alpha = 0.65f) else Color(0x22FFFFFF), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) NovaColors.Cyan else NovaColors.TextSecondary,
                modifier = Modifier.size(17.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = title,
                color = if (selected) NovaColors.Cyan else NovaColors.TextPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "已选择",
                    tint = NovaColors.Cyan,
                    modifier = Modifier.size(15.dp)
                )
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(
            text = subtitle,
            color = NovaColors.TextSecondary,
            fontSize = 10.5.sp,
            lineHeight = 14.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
