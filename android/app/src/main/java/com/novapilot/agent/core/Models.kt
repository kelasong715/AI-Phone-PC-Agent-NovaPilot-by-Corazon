package com.novapilot.agent.core

import java.util.UUID

enum class AssistantMode(val label: String, val shortLabel: String, val description: String) {
    CHAT("对话模式", "对话", "聊天、反馈与个人观察总结，不会操控手机"),
    WORK("工作模式", "工作", "操控手机完成任务，同时记录过程供对话复盘")
}

/** v1.8.9 主界面左右滑动切换模式：按枚举顺序 [对话模式, 工作模式] 排列，左滑去下一个、右滑回上一个。 */
object ModeSwipe {
    fun targetMode(current: AssistantMode, dragDx: Float, thresholdPx: Float): AssistantMode? {
        if (thresholdPx <= 0f || kotlin.math.abs(dragDx) < thresholdPx) return null
        val modes = AssistantMode.entries
        val index = modes.indexOf(current)
        if (index < 0 || modes.size <= 1) return null
        val nextIndex = if (dragDx < 0f) (index + 1) % modes.size else (index - 1 + modes.size) % modes.size
        return modes[nextIndex].takeIf { it != current }
    }
}

enum class ConfirmMode(val label: String, val summary: String) {
    SMART(
        "智能确认",
        "自动执行普通操作；支付、删除、发送、输入密码等敏感步骤会先请你确认。"
    ),
    AUTO(
        "全自动",
        "所有步骤自动执行，只保留悬浮胶囊和通知栏的停止按钮。"
    ),
    STRICT(
        "逐步确认",
        "每个操作执行前都需要你点击「允许一次」，适合第一次使用或高风险任务。"
    )
}

data class ProviderPreset(
    val id: String,
    val name: String,
    val baseUrl: String,
    val defaultModels: List<String>,
    val keyHint: String
)

object ProviderPresets {
    const val CUSTOM_ID = "custom"
    const val DEEPSEEK_ID = "deepseek"
    const val DEEPSEEK_BASE_URL = "https://api.deepseek.com/v1"
    const val DEEPSEEK_DEFAULT_MODEL = "deepseek-flash"
    const val DEEPSEEK_PRO_MODEL = "deepseek-v4-pro"

    val all: List<ProviderPreset> = listOf(
        ProviderPreset(
            id = DEEPSEEK_ID,
            name = "DeepSeek 官方",
            baseUrl = DEEPSEEK_BASE_URL,
            // 官方文档：deepseek-flash 当前由 DeepSeek-V4.1-Flash-1214 提供服务；deepseek-v4-pro 为 Pro 版
            defaultModels = listOf(DEEPSEEK_DEFAULT_MODEL, DEEPSEEK_PRO_MODEL),
            keyHint = "填写 DeepSeek 开放平台官方 API Key（sk-...）"
        ),
        ProviderPreset(
            id = "openai",
            name = "OpenAI",
            baseUrl = "https://api.openai.com/v1",
            defaultModels = listOf("gpt-4o", "gpt-4.1", "gpt-4o-mini"),
            keyHint = "sk-..."
        ),
        ProviderPreset(
            id = "qwen",
            name = "通义千问",
            baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
            defaultModels = listOf("qwen-vl-max", "qwen-plus", "qwen-turbo"),
            keyHint = "sk-..."
        ),
        ProviderPreset(
            id = "zhipu",
            name = "智谱 GLM",
            baseUrl = "https://open.bigmodel.cn/api/paas/v4",
            defaultModels = listOf("glm-4v-plus", "glm-4-plus", "glm-4-flash"),
            keyHint = "填写智谱开放平台的 API Key"
        ),
        ProviderPreset(
            id = "siliconflow",
            name = "硅基流动",
            baseUrl = "https://api.siliconflow.cn/v1",
            defaultModels = listOf(
                "Qwen/Qwen2.5-VL-72B-Instruct",
                "Qwen/Qwen2.5-72B-Instruct",
                "deepseek-ai/DeepSeek-V3"
            ),
            keyHint = "sk-..."
        ),
        ProviderPreset(
            id = "moonshot",
            name = "Kimi / 月之暗面",
            baseUrl = "https://api.moonshot.cn/v1",
            defaultModels = listOf("kimi-latest", "moonshot-v1-8k"),
            keyHint = "sk-..."
        ),
        ProviderPreset(
            id = "openrouter",
            name = "OpenRouter",
            baseUrl = "https://openrouter.ai/api/v1",
            defaultModels = listOf(
                "openai/gpt-4o",
                "google/gemini-2.0-flash-001",
                "anthropic/claude-3.5-sonnet"
            ),
            keyHint = "sk-or-v1-..."
        ),
        ProviderPreset(
            id = CUSTOM_ID,
            name = "自定义",
            baseUrl = "",
            defaultModels = emptyList(),
            keyHint = "填写任意 OpenAI 兼容服务的 API Key"
        )
    )

    fun byId(id: String): ProviderPreset =
        all.firstOrNull { it.id == id } ?: all.first()

    fun isCustom(id: String): Boolean = id == CUSTOM_ID
}

data class ApiProfile(
    val providerId: String = ProviderPresets.DEEPSEEK_ID,
    val baseUrl: String = ProviderPresets.DEEPSEEK_BASE_URL,
    val apiKey: String = "",
    val model: String = ProviderPresets.DEEPSEEK_DEFAULT_MODEL,
    val visionEnabled: Boolean = true,
    /** 用户自定义备注名称；留空时界面显示「接口 N」，不再预设「极速 / 省钱」等标签。 */
    val remark: String = "",
    /** 可选：每百万输入 Token 的人民币单价，用于本地估算费用；0 表示不估算。 */
    val priceInputPerMillion: Double = 0.0,
    /** 可选：每百万输出 Token 的人民币单价，用于本地估算费用；0 表示不估算。 */
    val priceOutputPerMillion: Double = 0.0
) {
    val isConfigured: Boolean
        get() = apiKey.isNotBlank() && model.isNotBlank() && UrlNormalizer.normalizeBase(baseUrl).isNotBlank()

    val endpoint: String
        get() = UrlNormalizer.endpoint(baseUrl)

    fun displayName(index: Int): String = remark.trim().ifEmpty { "接口 ${index + 1}" }

    fun sanitized(): ApiProfile = copy(
        providerId = providerId.takeIf { id -> ProviderPresets.all.any { it.id == id } }
            ?: ProviderPresets.CUSTOM_ID,
        baseUrl = baseUrl.trim(),
        apiKey = apiKey.trim(),
        model = model.trim(),
        remark = remark.trim().take(MAX_REMARK_LENGTH),
        priceInputPerMillion = priceInputPerMillion.takeIf { it.isFinite() }?.coerceIn(0.0, MAX_PRICE_PER_MILLION) ?: 0.0,
        priceOutputPerMillion = priceOutputPerMillion.takeIf { it.isFinite() }?.coerceIn(0.0, MAX_PRICE_PER_MILLION) ?: 0.0
    )

    companion object {
        const val MAX_REMARK_LENGTH = 24
        const val MAX_PRICE_PER_MILLION = 9999.0

        /** 新增接口时的空白自定义模板：不预填地址、Key、模型或备注。 */
        fun blankCustom(): ApiProfile = ApiProfile(
            providerId = ProviderPresets.CUSTOM_ID,
            baseUrl = "",
            apiKey = "",
            model = "",
            visionEnabled = true,
            remark = ""
        )
    }
}

data class AppSettings(
    /** 当前界面模式：对话模式只聊天与总结，工作模式才允许操控手机。 */
    val assistantMode: AssistantMode = AssistantMode.WORK,
    /** 用户保存的全部接口方案，按添加顺序排列，第一套默认是 DeepSeek 官方配置。 */
    val apiProfiles: List<ApiProfile> = listOf(ApiProfile()),
    /** 当前生效接口在 apiProfiles 中的下标。 */
    val activeSlot: Int = 0,
    val confirmMode: ConfirmMode = ConfirmMode.SMART,
    // 0 表示无上限：任务会一直执行到完成、向用户提问或被手动停止
    val maxSteps: Int = UNLIMITED_STEPS,
    val stepDelayMs: Long = 600L,
    val guardianEnabled: Boolean = true,
    val keepAwake: Boolean = true,
    val requestTimeoutSec: Int = 90,
    val temperature: Double = 0.2,
    /** 新任务开始前是否先回到桌面；关闭后可直接操作当前正在看的界面。 */
    val returnHomeBeforeTask: Boolean = true,
    /** 当前接口额度不足/失效时，是否自动切换到下一套已配置接口继续当前任务。 */
    val autoFailover: Boolean = false,
    /** 实时互动模式接入方式：v1.8.1 起固定为正常 OpenAI 兼容 API；保留字段仅用于读取旧设置并归一。 */
    val liveTransport: LiveTransportMode = LiveTransportMode.COMPAT,
    /** 旧版 Realtime 路线遗留配置（已停用，仅保留字段以兼容旧版本地数据）。 */
    val liveRealtimeBaseUrl: String = DEFAULT_REALTIME_BASE_URL,
    val liveRealtimeApiKey: String = "",
    val liveRealtimeModel: String = DEFAULT_REALTIME_MODEL,
    /** 持续监听麦克风：说完一整句、识别定稿后才执行，随时开口可打断播报；关闭后只用快速文字指令。 */
    val liveContinuousVoice: Boolean = true,
    /** 实时语音识别引擎：默认内置离线中文（不依赖系统服务），可切系统语音或豆包云端流式识别。 */
    val liveVoiceEngine: LiveVoiceEngine = LiveVoiceEngine.OFFLINE,
    /** 火山引擎「豆包流式语音识别模型 2.0」API Key（加密保存在 SecretVault）。 */
    val liveDoubaoApiKey: String = "",
    /** 实时模式用系统 TTS 播报关键结果（播报期间保持监听，用户一开口立即打断）。 */
    val liveSpeakReplies: Boolean = true,
    /** 实时模式是否允许 AI 在屏幕上圈点/框选/画箭头辅助说明。 */
    val liveProactiveAnnotate: Boolean = true
) {
    val safeActiveSlot: Int
        get() = activeSlot.coerceIn(0, apiProfiles.lastIndex.coerceAtLeast(0))

    val liveRealtimeConfigured: Boolean
        get() = liveRealtimeApiKey.isNotBlank() &&
            liveRealtimeModel.isNotBlank() &&
            liveRealtimeBaseUrl.isNotBlank()

    val liveDoubaoConfigured: Boolean
        get() = liveDoubaoApiKey.isNotBlank()

    /** 当前生效接口。顶层只读字段始终读取它，写入请用 withSlot / withActiveProfile / switchToSlot。 */
    val activeProfile: ApiProfile
        get() = apiProfiles.getOrElse(safeActiveSlot) { ApiProfile() }

    val providerId: String get() = activeProfile.providerId
    val baseUrl: String get() = activeProfile.baseUrl
    val apiKey: String get() = activeProfile.apiKey
    val model: String get() = activeProfile.model
    val visionEnabled: Boolean get() = activeProfile.visionEnabled
    val isConfigured: Boolean get() = activeProfile.isConfigured
    val endpoint: String get() = activeProfile.endpoint

    /** 读取指定下标的接口；越界返回空白模板，方便安全读取 Key 差异。 */
    fun profile(slot: Int): ApiProfile = apiProfiles.getOrElse(slot) { ApiProfile.blankCustom() }

    fun slotIndex(slot: Int): Int = slot.coerceIn(0, apiProfiles.lastIndex.coerceAtLeast(0))

    /** 修改指定接口；该接口若正在生效，activeProfile 会自动反映新值。 */
    fun withSlot(slot: Int, profile: ApiProfile): AppSettings {
        if (slot !in apiProfiles.indices) return this
        val updated = apiProfiles.toMutableList()
        updated[slot] = profile.sanitized()
        return copy(apiProfiles = updated).sanitized()
    }

    fun withActiveProfile(transform: (ApiProfile) -> ApiProfile): AppSettings =
        withSlot(safeActiveSlot, transform(activeProfile))

    /** 在末尾新增一套接口，最多 MAX_PROFILES 套；不改变当前生效接口。 */
    fun addProfile(profile: ApiProfile = ApiProfile.blankCustom()): AppSettings {
        if (apiProfiles.size >= MAX_PROFILES) return this
        return copy(apiProfiles = apiProfiles + profile.sanitized()).sanitized()
    }

    /** 删除指定接口；至少保留一套，并在删除生效接口时自动把相邻接口设为生效。 */
    fun removeProfile(slot: Int): AppSettings {
        if (apiProfiles.size <= 1 || slot !in apiProfiles.indices) return this
        val current = safeActiveSlot
        val newActive = when {
            slot < current -> current - 1
            slot == current -> current.coerceAtMost(apiProfiles.size - 2)
            else -> current
        }
        val remaining = apiProfiles.filterIndexed { index, _ -> index != slot }
        return copy(apiProfiles = remaining, activeSlot = newActive).sanitized()
    }

    /** 纯函数式切换当前生效接口：不改变列表顺序，每套配置和备注原样保留。 */
    fun switchToSlot(slot: Int): AppSettings {
        if (slot !in apiProfiles.indices) return copy(activeSlot = safeActiveSlot).sanitized()
        return copy(activeSlot = slot).sanitized()
    }

    fun sanitized(): AppSettings {
        val cleaned = apiProfiles.take(MAX_PROFILES).map { it.sanitized() }.ifEmpty { listOf(ApiProfile()) }
        return copy(
            apiProfiles = cleaned,
            activeSlot = activeSlot.coerceIn(0, cleaned.lastIndex),
            maxSteps = if (maxSteps <= UNLIMITED_STEPS) {
                UNLIMITED_STEPS
            } else {
                maxSteps.coerceIn(MIN_STEPS_LIMIT, MAX_STEPS_LIMIT)
            },
            stepDelayMs = stepDelayMs.coerceIn(0L, 3000L),
            requestTimeoutSec = requestTimeoutSec.coerceIn(15, 300),
            temperature = temperature.coerceIn(0.0, 1.0),
            liveTransport = LiveTransportMode.COMPAT,
            liveRealtimeBaseUrl = liveRealtimeBaseUrl.trim().ifBlank { DEFAULT_REALTIME_BASE_URL },
            liveRealtimeApiKey = liveRealtimeApiKey.trim(),
            liveRealtimeModel = liveRealtimeModel.trim().ifBlank { DEFAULT_REALTIME_MODEL },
            liveDoubaoApiKey = liveDoubaoApiKey.trim()
        )
    }

    companion object {
        const val MAX_PROFILES = 6
        const val UNLIMITED_STEPS = 0
        const val MIN_STEPS_LIMIT = 5
        const val MAX_STEPS_LIMIT = 60
        const val DEFAULT_LIMITED_STEPS = 60
        const val DEFAULT_REALTIME_BASE_URL = "wss://api.openai.com/v1/realtime"
        const val DEFAULT_REALTIME_MODEL = "gpt-realtime"
        const val LIVE_FAST_STEP_DELAY_MS = 120L
        const val LIVE_VOICE_DEBOUNCE_MS = 480L
    }
}

enum class MessageRole { USER, ASSISTANT }

enum class MessageStatus { DONE, RUNNING, STOPPED, ERROR, WAITING_USER }

data class AgentStep(
    val index: Int,
    val thought: String,
    val actionType: String,
    val actionSummary: String,
    val result: String,
    val success: Boolean,
    val risky: Boolean = false,
    val timestamp: Long = System.currentTimeMillis()
)

data class LlmImage(
    val base64: String,
    val mimeType: String = "image/jpeg",
    val label: String = ""
)

enum class AssetKind(val label: String) {
    TEXT("文本"),
    IMAGE("图片")
}

data class AssetItem(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val category: String = "",
    val kind: AssetKind = AssetKind.TEXT,
    val content: String = "",
    val imagePath: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
) {
    val hasImage: Boolean get() = imagePath.isNotBlank()

    fun preview(maxChars: Int = 60): String {
        val flat = if (kind == AssetKind.IMAGE) {
            val note = content.trim()
            if (note.isEmpty()) "图片素材" else "图片 · $note"
        } else {
            content.trim()
        }.replace(Regex("\\s+"), " ")
        return if (flat.length <= maxChars) flat else flat.take(maxChars) + "…"
    }

    fun sanitized(now: Long = System.currentTimeMillis()): AssetItem = copy(
        name = name.trim().take(MAX_NAME_CHARS),
        category = category.trim().take(MAX_CATEGORY_CHARS),
        content = content.trim().take(MAX_CONTENT_CHARS),
        updatedAt = now
    )

    companion object {
        const val MAX_NAME_CHARS = 40
        const val MAX_CATEGORY_CHARS = 20
        const val MAX_CONTENT_CHARS = 20_000
    }
}

data class AttachmentRef(
    val fileName: String,
    val localPath: String,
    val mimeType: String = "image/jpeg",
    val source: String = "user"
)

data class AssetReference(
    val id: String,
    val name: String,
    val kind: AssetKind = AssetKind.TEXT
)

/** 引擎本地工具（联网搜索/网页读取/资源库/看图/剪贴板）的统一结果。 */
data class ToolResult(
    val success: Boolean,
    val content: String
)

interface WebToolService {
    suspend fun search(query: String): ToolResult
    suspend fun fetch(url: String): ToolResult
}

/** 单次模型回复的 Token 用量（OpenAI 兼容响应的 usage 字段）。 */
data class TokenUsage(
    val promptTokens: Long = 0L,
    val completionTokens: Long = 0L,
    val totalTokens: Long = 0L
) {
    val effectiveTotal: Long get() = if (totalTokens > 0) totalTokens else promptTokens + completionTokens
    val isEmpty: Boolean get() = promptTokens <= 0L && completionTokens <= 0L && effectiveTotal <= 0L

    operator fun plus(other: TokenUsage): TokenUsage = TokenUsage(
        promptTokens = promptTokens + other.promptTokens,
        completionTokens = completionTokens + other.completionTokens,
        totalTokens = totalTokens + other.totalTokens
    )

    companion object {
        val ZERO = TokenUsage()
    }
}

/** 一次任务累计的模型调用统计，展示在消息底部并写入 UsageStore。 */
data class TaskUsage(
    val promptTokens: Long = 0L,
    val completionTokens: Long = 0L,
    val totalTokens: Long = 0L,
    val apiCalls: Int = 0,
    val elapsedMs: Long = 0L
) {
    val isEmpty: Boolean get() = apiCalls <= 0 && totalTokens <= 0L

    fun estimatedCost(profile: ApiProfile): Double {
        val inPrice = profile.priceInputPerMillion.coerceAtLeast(0.0) / 1_000_000.0
        val outPrice = profile.priceOutputPerMillion.coerceAtLeast(0.0) / 1_000_000.0
        return promptTokens * inPrice + completionTokens * outPrice
    }

    fun summary(profile: ApiProfile? = null): String {
        val tokens = if (totalTokens > 0) totalTokens else promptTokens + completionTokens
        val sb = StringBuilder()
        sb.append("输入 ").append(formatTokenCount(promptTokens))
        sb.append(" · 输出 ").append(formatTokenCount(completionTokens))
        if (tokens > 0) sb.append(" · 共 ").append(formatTokenCount(tokens))
        if (apiCalls > 0) sb.append(" · ").append(apiCalls).append(" 次请求")
        if (elapsedMs > 0) sb.append(" · 模型耗时 ").append(formatDuration(elapsedMs))
        val cost = profile?.let { estimatedCost(it) } ?: 0.0
        if (cost > 0.0) sb.append(" · 约 ").append(formatCost(cost))
        return sb.toString()
    }
}

fun formatTokenCount(count: Long): String = when {
    count >= 1_000_000L -> String.format(java.util.Locale.US, "%.2fM", count / 1_000_000.0)
    count >= 10_000L -> String.format(java.util.Locale.US, "%.1fk", count / 1_000.0)
    else -> count.toString()
}

fun formatDuration(ms: Long): String = when {
    ms >= 60_000L -> "${ms / 60_000L}分${(ms % 60_000L) / 1000L}秒"
    ms >= 1000L -> String.format(java.util.Locale.US, "%.1fs", ms / 1000.0)
    else -> "${ms.coerceAtLeast(0L)}ms"
}

fun formatCost(cost: Double): String = when {
    cost <= 0.0 -> "¥0"
    cost >= 1.0 -> String.format(java.util.Locale.US, "¥%.2f", cost)
    cost >= 0.01 -> String.format(java.util.Locale.US, "¥%.4f", cost)
    else -> String.format(java.util.Locale.US, "¥%.5f", cost)
}

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: MessageRole,
    val content: String = "",
    val steps: List<AgentStep> = emptyList(),
    val status: MessageStatus = MessageStatus.DONE,
    val isContinuation: Boolean = false,
    val meta: String? = null,
    val attachments: List<AttachmentRef> = emptyList(),
    val referencedAssets: List<AssetReference> = emptyList(),
    val usage: TaskUsage? = null,
    val createdAt: Long = System.currentTimeMillis()
)

data class Conversation(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    /** 会话归属：旧版会话没有该字段，读取时一律视为工作模式。 */
    val mode: AssistantMode = AssistantMode.WORK,
    /** 对话模式会话可关联一条工作记录，方便围绕刚完成的任务继续反馈和追问。 */
    val linkedWorkConversationId: String? = null,
    val linkedWorkMessageId: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val messages: List<ChatMessage> = emptyList()
)

/** 对话模式一次回复生成期间的界面状态。 */
data class ChatUiState(
    val generating: Boolean = false,
    val conversationId: String? = null,
    val activeMessageId: String? = null,
    val statusText: String = "",
    val notice: String? = null
)

enum class TaskPhase {
    IDLE,
    PREPARING,
    THINKING,
    ACTING,
    WAITING_CONFIRM,
    PAUSED,
    WAITING_USER,
    DONE,
    STOPPED,
    ERROR;

    val isActive: Boolean
        get() = this == PREPARING || this == THINKING || this == ACTING || this == WAITING_CONFIRM || this == PAUSED
}

data class PendingConfirmation(
    val id: String = UUID.randomUUID().toString(),
    val stepIndex: Int,
    val actionType: String,
    val actionSummary: String,
    val riskReason: String
)

data class TaskUiState(
    val phase: TaskPhase = TaskPhase.IDLE,
    val conversationId: String? = null,
    val activeMessageId: String? = null,
    val currentStep: Int = 0,
    val maxSteps: Int = AppSettings.UNLIMITED_STEPS,
    val statusText: String = "",
    val pendingConfirmation: PendingConfirmation? = null,
    val steps: List<AgentStep> = emptyList(),
    val usage: TaskUsage = TaskUsage(),
    /** 暂停原因（用户手动暂停 / 检测到原地打转），仅暂停时有值。 */
    val pauseReason: String? = null,
    /** 当前等待确认的敏感操作弹窗不需要重复提示；无提示时为空。 */
    val notice: String? = null
) {
    val isActive: Boolean
        get() = phase.isActive

    val hasStepLimit: Boolean
        get() = maxSteps > 0

    /** 统一给聊天页、悬浮胶囊、通知栏使用的步数文案。 */
    fun stepProgressText(): String {
        val step = currentStep.coerceAtLeast(1)
        return if (hasStepLimit) "第 $step/${maxSteps.coerceAtLeast(1)} 步" else "第 $step 步 · 无上限"
    }
}

data class IntBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val isValid: Boolean get() = right > left && bottom > top
}

data class ScreenElement(
    val index: Int,
    val text: String? = null,
    val description: String? = null,
    val hint: String? = null,
    val bounds: IntBounds,
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val focused: Boolean = false,
    val password: Boolean = false,
    val enabled: Boolean = true,
    val className: String? = null
) {
    /** 用于展示、匹配与风险识别的首选文案。 */
    fun primaryLabel(): String {
        val t = text?.trim().orEmpty()
        if (t.isNotEmpty()) return t
        val d = description?.trim().orEmpty()
        if (d.isNotEmpty()) return d
        val h = hint?.trim().orEmpty()
        if (h.isNotEmpty()) return h
        return ""
    }
}

data class ScreenObservation(
    val width: Int,
    val height: Int,
    val packageName: String = "",
    val appLabel: String = "",
    val elements: List<ScreenElement> = emptyList(),
    val screenshotBase64: String? = null,
    val note: String? = null,
    val capturedAt: Long = System.currentTimeMillis()
)

data class ActionResult(
    val success: Boolean,
    val message: String
)

data class ApiMessage(
    val role: String,
    val content: String,
    /** 兼容 Android 旧版截屏字段：单张 JPEG 截图。 */
    val imageBase64: String? = null,
    /** 用户附图或工具查看的图片（可多张），位于截图之前发送。 */
    val images: List<LlmImage> = emptyList()
)

data class RunContext(
    val assets: List<AssetItem> = emptyList(),
    val dataDirectory: String? = null,
    val extraImageDirectories: List<String> = emptyList(),
    val webTools: WebToolService? = null,
    val readClipboard: (suspend () -> String?)? = null,
    val writeClipboard: (suspend (String) -> Boolean)? = null,
    val imageLoader: (suspend (String) -> LlmImage?)? = null
)

data class RunParams(
    val task: String,
    val settings: AppSettings,
    val history: List<ApiMessage> = emptyList(),
    val pressHomeAtStart: Boolean = true,
    /** 用户本轮附带的图片（含相册选图、@图片资源与文字中的图片名自动识别）。 */
    val taskImages: List<LlmImage> = emptyList(),
    val context: RunContext = RunContext(),
    /** 实时互动模式：提示词鼓励更低延迟、随时响应改口，并允许屏幕标注。 */
    val liveMode: Boolean = false,
    val liveProactiveAnnotate: Boolean = true
)

class DeviceUnavailableException(message: String) : Exception(message)

sealed interface RunResult {
    val steps: List<AgentStep>

    data class Finished(val message: String, override val steps: List<AgentStep>) : RunResult
    data class AskUser(val question: String, override val steps: List<AgentStep>) : RunResult
    data class Stopped(val reason: String, override val steps: List<AgentStep>) : RunResult
    data class Failed(val message: String, override val steps: List<AgentStep>) : RunResult
}

enum class ScrollDirection { UP, DOWN, LEFT, RIGHT }

data class TapTarget(
    val x: Int,
    val y: Int,
    val count: Int = 1,
    val intervalMs: Long = GesturePlanner.DEFAULT_MULTI_TAP_INTERVAL_MS
)

data class HoldTarget(
    val x: Int,
    val y: Int,
    val durationMs: Long
)

data class ComboTapTarget(
    val x: Int,
    val y: Int,
    val count: Int = 1,
    val intervalMs: Long = GesturePlanner.DEFAULT_COMBO_TAP_INTERVAL_MS,
    val startMs: Long = 0L
)

sealed interface AgentAction {
    val typeName: String

    data class OpenApp(val app: String?, val packageName: String?) : AgentAction {
        override val typeName: String = "open_app"
    }

    data class Tap(val x: Int, val y: Int) : AgentAction {
        override val typeName: String = "tap"
    }

    data class TapText(val text: String) : AgentAction {
        override val typeName: String = "tap_text"
    }

    data class LongPress(val x: Int, val y: Int, val durationMs: Long = 600L) : AgentAction {
        override val typeName: String = "long_press"
    }

    /** 一次动作内连续点击多次（同一坐标连点，或按顺序点击多个坐标）。 */
    data class MultiTap(
        val points: List<TapTarget>,
        val tapDurationMs: Long = GesturePlanner.DEFAULT_MULTI_TAP_DURATION_MS
    ) : AgentAction {
        override val typeName: String = "multi_tap"
    }

    /** 多指组合手势：若干手指按住不放，同时另一只/多只手指按计划点击，用于游戏边移动边放技能。 */
    data class Combo(
        val holds: List<HoldTarget>,
        val taps: List<ComboTapTarget>,
        val tapDurationMs: Long = GesturePlanner.DEFAULT_COMBO_TAP_DURATION_MS
    ) : AgentAction {
        override val typeName: String = "combo"
    }

    data class TypeText(val text: String, val target: String?) : AgentAction {
        override val typeName: String = "type"
    }

    data object ClearText : AgentAction {
        override val typeName: String = "clear_text"
    }

    data class Swipe(
        val x1: Int,
        val y1: Int,
        val x2: Int,
        val y2: Int,
        val durationMs: Long = 300L
    ) : AgentAction {
        override val typeName: String = "swipe"
    }

    data class Scroll(val direction: ScrollDirection, val amount: Float = 0.5f) : AgentAction {
        override val typeName: String = "scroll"
    }

    data object PressBack : AgentAction {
        override val typeName: String = "press_back"
    }

    data object PressHome : AgentAction {
        override val typeName: String = "press_home"
    }

    data object PressRecents : AgentAction {
        override val typeName: String = "press_recents"
    }

    data object Notifications : AgentAction {
        override val typeName: String = "notifications"
    }

    data object QuickSettings : AgentAction {
        override val typeName: String = "quick_settings"
    }

    data class OpenUrl(val url: String) : AgentAction {
        override val typeName: String = "open_url"
    }

    /** 等待界面加载：默认固定等待 [ms]；提供 untilText / untilApp 时改为条件等待，出现即继续、超时失败。 */
    data class Wait(
        val ms: Long,
        val untilText: String? = null,
        val untilApp: String? = null,
        val timeoutMs: Long = 800L,
        val pollMs: Long = 250L
    ) : AgentAction {
        override val typeName: String = "wait"
        val isConditional: Boolean get() = !untilText.isNullOrBlank() || !untilApp.isNullOrBlank()
    }

    data class Think(val note: String) : AgentAction {
        override val typeName: String = "think"
    }

    data class WebSearch(val query: String) : AgentAction {
        override val typeName: String = "web_search"
    }

    data class WebFetch(val url: String) : AgentAction {
        override val typeName: String = "web_fetch"
    }

    data class UseAsset(val name: String) : AgentAction {
        override val typeName: String = "use_asset"
    }

    data class ViewImage(val path: String) : AgentAction {
        override val typeName: String = "view_image"
    }

    data class GetClipboard(val maxChars: Int = 6000) : AgentAction {
        override val typeName: String = "get_clipboard"
    }

    data class SetClipboard(val text: String) : AgentAction {
        override val typeName: String = "set_clipboard"
    }

    /** 在屏幕上圈出/框选/用箭头指向目标并附文字，用于实时互动时的可视化提示；不产生触摸手势。 */
    data class Annotate(
        val x: Int,
        val y: Int,
        val text: String = "",
        val shape: String = "circle",
        val x2: Int? = null,
        val y2: Int? = null,
        val durationMs: Long = 2600L
    ) : AgentAction {
        override val typeName: String = "annotate"
    }
}

/** 由引擎本地执行、不经过无障碍手势的动作。 */
fun AgentAction.isLocalTool(): Boolean =
    this is AgentAction.Think ||
        this is AgentAction.WebSearch ||
        this is AgentAction.WebFetch ||
        this is AgentAction.UseAsset ||
        this is AgentAction.ViewImage ||
        this is AgentAction.GetClipboard ||
        this is AgentAction.SetClipboard

/** 真正会改变屏幕状态、需要重复动作保护的动作（本地工具与 wait 不参与）。 */
fun AgentAction.isDeviceAction(): Boolean = !isLocalTool() && this !is AgentAction.Wait

sealed interface AgentDecision {
    data class Act(val thought: String, val action: AgentAction) : AgentDecision
    data class Finish(val thought: String, val message: String) : AgentDecision
    data class AskUser(val thought: String, val question: String) : AgentDecision
}

fun AgentAction.summary(): String {
    fun short(value: String, max: Int = 26): String {
        val flat = value.replace(Regex("\\s+"), " ").trim()
        return if (flat.length <= max) flat else flat.take(max) + "…"
    }

    return when (this) {
        is AgentAction.OpenApp -> {
            val name = app?.takeIf { it.isNotBlank() } ?: packageName.orEmpty().ifBlank { "应用" }
            "打开应用「${short(name, 20)}」"
        }
        is AgentAction.Tap -> "点击坐标 ($x, $y)"
        is AgentAction.TapText -> "点击「${short(text)}」"
        is AgentAction.LongPress -> "长按 ($x, $y) ${durationMs}ms"
        is AgentAction.MultiTap -> {
            val total = points.sumOf { it.count }
            if (points.size == 1) {
                val p = points.first()
                "连点 (${p.x}, ${p.y}) ${p.count} 次，间隔 ${p.intervalMs}ms"
            } else {
                "连续点击 $total 次（${points.size} 组坐标）"
            }
        }
        is AgentAction.Combo -> {
            val totalTaps = taps.sumOf { it.count }
            val longestHold = holds.maxOfOrNull { it.durationMs } ?: 0L
            "组合手势：按住 ${holds.size} 处（最长 ${longestHold}ms）+ 点击 $totalTaps 次"
        }
        is AgentAction.TypeText -> "输入「${short(text)}」"
        AgentAction.ClearText -> "清空输入框"
        is AgentAction.Swipe -> "滑动 ($x1,$y1) → ($x2,$y2)"
        is AgentAction.Scroll -> "滚动屏幕（${direction.label()}，幅度 ${kotlin.math.round(amount * 100).toInt()}%）"
        AgentAction.PressBack -> "返回上一页"
        AgentAction.PressHome -> "回到桌面"
        AgentAction.PressRecents -> "打开最近任务"
        AgentAction.Notifications -> "下拉通知栏"
        AgentAction.QuickSettings -> "打开快捷设置"
        is AgentAction.OpenUrl -> "打开网页 ${short(url, 36)}"
        is AgentAction.Wait -> {
            if (isConditional) {
                val parts = buildList {
                    untilText?.trim()?.takeIf { it.isNotEmpty() }?.let { add("文字「${short(it)}」") }
                    untilApp?.trim()?.takeIf { it.isNotEmpty() }?.let { add("应用「${short(it)}」") }
                }.joinToString(" 或 ")
                "等待出现$parts（最多 ${timeoutMs}ms）"
            } else {
                "等待 ${ms}ms"
            }
        }
        is AgentAction.Think -> "思考规划：${short(note, 40)}"
        is AgentAction.WebSearch -> "联网搜索「${short(query, 30)}」"
        is AgentAction.WebFetch -> "读取网页 ${short(url, 36)}"
        is AgentAction.UseAsset -> "读取资源库「${short(name, 24)}」"
        is AgentAction.ViewImage -> "查看图片「${short(path, 30)}」"
        is AgentAction.GetClipboard -> "读取剪贴板文字（最多 $maxChars 字）"
        is AgentAction.SetClipboard -> "写入剪贴板（${text.length} 字）"
        is AgentAction.Annotate -> {
            val label = text.trim().take(16).let { if (it.isEmpty()) "" else "「$it」" }
            "屏幕标注${label} (${x},${y})"
        }
    }
}

fun ScrollDirection.label(): String = when (this) {
    ScrollDirection.UP -> "上滑看下方"
    ScrollDirection.DOWN -> "下滑看上方"
    ScrollDirection.LEFT -> "左滑看右侧"
    ScrollDirection.RIGHT -> "右滑看左侧"
}