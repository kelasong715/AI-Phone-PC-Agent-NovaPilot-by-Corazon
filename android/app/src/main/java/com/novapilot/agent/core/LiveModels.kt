package com.novapilot.agent.core

import java.util.UUID
import kotlin.math.roundToInt

/**
 * 实时互动的模型接入方式。
 * v1.8.1 起只使用正常 OpenAI 兼容 API（COMPAT）；REALTIME 仅为兼容旧版本已保存的设置而保留，
 * 读取后会被 [AppSettings.sanitized] 统一归一为 COMPAT，界面不再提供 Realtime Key 配置入口。
 */
enum class LiveTransportMode(val label: String, val shortLabel: String, val summary: String) {
    COMPAT(
        "正常 API",
        "正常API",
        "直接使用当前选中的 OpenAI 兼容接口与视觉模型，不需要额外配置 Realtime Key。"
    ),
    REALTIME(
        "旧版实时（已停用）",
        "已停用",
        "v1.8.1 起实时互动统一使用正常 API，旧的 Realtime 设置不再生效。"
    )
}

/** 实时语音识别引擎：豆包云端（最准）/ 内置离线中文（Vosk，不依赖系统服务）/ 系统语音（SpeechRecognizer）。 */
enum class LiveVoiceEngine(val label: String, val shortLabel: String, val description: String) {
    OFFLINE(
        "内置离线中文",
        "离线中文",
        "内置 Vosk 中文小模型，不依赖系统语音服务，荣耀/华为等没有 Google 语音服务的手机也能持续听中文；首次会解压约 68MB 模型。"
    ),
    SYSTEM(
        "系统语音",
        "系统语音",
        "调用手机系统 SpeechRecognizer；部分国产 ROM 没有可用语音服务或会报错误码 8/11，遇到时请切到豆包云端或离线中文。"
    ),
    DOUBAO(
        "豆包流式语音识别 2.0",
        "豆包云端",
        "火山引擎豆包流式语音识别模型 2.0，中文识别最准、支持随时语音打断；需要联网并填写 API Key，后付费约 1 元/小时（以控制台为准）。"
    );

    companion object {
        const val DOUBAO_REALTIME_ENDPOINT = "wss://openspeech.bytedance.com/api/v3/speech-to-text/realtime"
        const val DOUBAO_REALTIME_MODEL = "seed-asr-realtime-2.0"
        const val DOUBAO_REALTIME_DELAY = "high"
        const val DOUBAO_SAMPLE_RATE = 16000
        const val DOUBAO_SILENCE_DURATION_MS = 800
    }
}

/** 动效状态：待机 / 倾听（含播报）/ 干活（连接、思考、执行统一为一套干活动效）/ 暂停 / 出错。 */
enum class LiveVisualMode {
    IDLE,
    LISTENING,
    WORKING,
    PAUSED,
    ERROR
}

/**
 * 星轨星球核心 / 倾听呼吸 / 思考旋转的动效参数（纯 Kotlin、可单测）：
 * - 倾听：整颗球做呼吸式放大/缩小，同时星轨以很慢的速度持续旋转；
 * - 播报：呼吸略快，星轨同样慢转（略快于倾听）；
 * - 思考：星轨以明显更快的速度相对旋转，并叠加很轻的呼吸脉冲；
 * - 待机：极缓慢呼吸；暂停/出错：静止并降低幅度。
 */
object LiveOrbMotion {
    const val WORKING_ROTATION_PERIOD_MS = 2400
    const val LISTENING_ROTATION_PERIOD_MS = 12000
    const val WORKING_BREATH_PERIOD_MS = 1500
    const val LISTENING_BREATH_PERIOD_MS = 1800
    const val SPEAKING_BREATH_PERIOD_MS = 1300
    const val IDLE_BREATH_PERIOD_MS = 2600
    const val PAUSED_BREATH_PERIOD_MS = 2600
    const val ERROR_BREATH_PERIOD_MS = 1800

    const val LISTENING_MIN_SCALE = 0.94f
    const val LISTENING_MAX_SCALE = 1.05f
    const val SPEAKING_MIN_SCALE = 0.95f
    const val SPEAKING_MAX_SCALE = 1.06f
    const val WORKING_MIN_SCALE = 0.99f
    const val WORKING_MAX_SCALE = 1.025f
    const val IDLE_MIN_SCALE = 0.985f
    const val IDLE_MAX_SCALE = 1.015f
    const val PAUSED_SCALE = 0.94f
    const val ERROR_MIN_SCALE = 0.955f
    const val ERROR_MAX_SCALE = 0.98f

    /** 思考时三条星轨各自以不同周期、相反方向相对旋转。 */
    val WORKING_ORBIT_PERIODS_MS = intArrayOf(2000, 3000, 4000)
    /** 倾听（说话）时星轨仍慢慢转动，让球体看起来是“活着”的。 */
    val LISTENING_ORBIT_PERIODS_MS = intArrayOf(12000, 16000, 20000)
    /** 播报时比倾听略快一点，但仍明显慢于思考。 */
    val SPEAKING_ORBIT_PERIODS_MS = intArrayOf(9000, 12000, 15000)
    const val ORBIT_RING_COUNT = 3

    fun rotates(mode: LiveVisualMode): Boolean =
        mode == LiveVisualMode.WORKING || mode == LiveVisualMode.LISTENING

    fun rotationPeriodMs(mode: LiveVisualMode): Int = when (mode) {
        LiveVisualMode.WORKING -> WORKING_ROTATION_PERIOD_MS
        LiveVisualMode.LISTENING -> LISTENING_ROTATION_PERIOD_MS
        else -> 0
    }

    /**
     * 单条星轨相对初始倾角的旋转角度（度）：
     * - 思考/干活（WORKING）：三条轨道周期 2s / 3s / 4s、正反交替，肉眼可见的快速相对旋转；
     * - 倾听/播报（LISTENING）：星轨以 12s～20s 的慢周期轻轻转动（播报略快）；
     * - 其余状态恒为 0。
     */
    fun ringRotationDegrees(
        mode: LiveVisualMode,
        elapsedMs: Long,
        ringIndex: Int,
        speaking: Boolean = false
    ): Float {
        if (!rotates(mode)) return 0f
        val index = ringIndex.coerceIn(0, ORBIT_RING_COUNT - 1)
        val periods = when (mode) {
            LiveVisualMode.WORKING -> WORKING_ORBIT_PERIODS_MS
            LiveVisualMode.LISTENING -> if (speaking) SPEAKING_ORBIT_PERIODS_MS else LISTENING_ORBIT_PERIODS_MS
            else -> return 0f
        }
        val period = periods[index].toLong()
        val wrapped = ((elapsedMs % period) + period) % period
        val direction = if (index % 2 == 0) 1f else -1f
        return direction * wrapped.toFloat() / period.toFloat() * 360f
    }

    fun breathPeriodMs(mode: LiveVisualMode, speaking: Boolean): Int = when (mode) {
        LiveVisualMode.WORKING -> WORKING_BREATH_PERIOD_MS
        LiveVisualMode.LISTENING -> if (speaking) SPEAKING_BREATH_PERIOD_MS else LISTENING_BREATH_PERIOD_MS
        LiveVisualMode.IDLE -> IDLE_BREATH_PERIOD_MS
        LiveVisualMode.PAUSED -> PAUSED_BREATH_PERIOD_MS
        LiveVisualMode.ERROR -> ERROR_BREATH_PERIOD_MS
    }

    /** breath 为 0..1 的呼吸相位（0=最小，1=最大），返回对应模式的视觉缩放。 */
    fun scaleFor(mode: LiveVisualMode, breath: Float, speaking: Boolean = false): Float {
        val t = breath.coerceIn(0f, 1f)
        return when (mode) {
            LiveVisualMode.LISTENING -> lerp(
                if (speaking) SPEAKING_MIN_SCALE else LISTENING_MIN_SCALE,
                if (speaking) SPEAKING_MAX_SCALE else LISTENING_MAX_SCALE,
                t
            )
            LiveVisualMode.WORKING -> lerp(WORKING_MIN_SCALE, WORKING_MAX_SCALE, t)
            LiveVisualMode.IDLE -> lerp(IDLE_MIN_SCALE, IDLE_MAX_SCALE, t)
            LiveVisualMode.PAUSED -> PAUSED_SCALE
            LiveVisualMode.ERROR -> lerp(ERROR_MIN_SCALE, ERROR_MAX_SCALE, t)
        }
    }

    private fun lerp(from: Float, to: Float, t: Float): Float = from + (to - from) * t
}

/** 语音识别错误分类（与 Android SpeechRecognizer 错误码解耦，方便单测恢复策略）。 */
enum class VoiceErrorKind {
    NO_MATCH,
    SPEECH_TIMEOUT,
    CLIENT,
    BUSY,
    AUDIO,
    NETWORK,
    PERMISSION,
    LANGUAGE,
    OTHER
}

/**
 * 连续语音识别的恢复策略（纯 Kotlin、可单测）：
 * - 静音/无匹配/超时：快速继续听，不弹错误；
 * - CLIENT/BUSY/AUDIO/网络/未知：销毁并重建 SpeechRecognizer，短退避，避免旧实例卡死；
 * - 无权限：停止自动重试；不支持中文：保持慢速重试并明确提示。
 */
object VoiceRecoveryPolicy {
    const val STARTUP_WATCHDOG_MS = 4500L
    const val PROGRESS_WATCHDOG_MS = 12000L
    const val SPEECH_WATCHDOG_MS = 9000L
    const val RESULT_WATCHDOG_MS = 4500L

    fun shouldRecreate(kind: VoiceErrorKind): Boolean = when (kind) {
        VoiceErrorKind.NO_MATCH, VoiceErrorKind.SPEECH_TIMEOUT, VoiceErrorKind.PERMISSION -> false
        else -> true
    }

    fun shouldClearError(kind: VoiceErrorKind): Boolean =
        kind == VoiceErrorKind.NO_MATCH || kind == VoiceErrorKind.SPEECH_TIMEOUT

    fun stopsListening(kind: VoiceErrorKind): Boolean = kind == VoiceErrorKind.PERMISSION

    fun retryDelayMs(kind: VoiceErrorKind, attempt: Int): Long {
        val n = attempt.coerceAtLeast(1)
        return when (kind) {
            VoiceErrorKind.NO_MATCH, VoiceErrorKind.SPEECH_TIMEOUT -> 140L
            VoiceErrorKind.CLIENT -> (350L * n).coerceAtMost(2500L)
            VoiceErrorKind.BUSY -> (500L * n).coerceAtMost(3000L)
            VoiceErrorKind.AUDIO -> (650L * n).coerceAtMost(4000L)
            VoiceErrorKind.NETWORK -> (900L * n).coerceAtMost(4500L)
            VoiceErrorKind.LANGUAGE -> 4000L
            VoiceErrorKind.PERMISSION -> 0L
            VoiceErrorKind.OTHER -> (1000L * n).coerceAtMost(5000L)
        }
    }

    fun message(kind: VoiceErrorKind, errorCode: Int, attempt: Int): String = when (kind) {
        VoiceErrorKind.NO_MATCH, VoiceErrorKind.SPEECH_TIMEOUT -> ""
        VoiceErrorKind.CLIENT, VoiceErrorKind.BUSY ->
            "系统语音识别服务没有响应（错误码 $errorCode），正在自动重建语音通道…"
        VoiceErrorKind.AUDIO ->
            "麦克风收音失败（错误码 $errorCode），可能被通话/录音/其他语音助手占用，正在重连…"
        VoiceErrorKind.NETWORK ->
            "语音识别网络暂时不可用（错误码 $errorCode），将自动重试；也可以直接用文字指令。"
        VoiceErrorKind.PERMISSION ->
            "没有麦克风权限，无法持续收音；请在系统设置中允许星控使用麦克风，或改用文字指令。"
        VoiceErrorKind.LANGUAGE ->
            "系统语音服务不支持中文识别（错误码 $errorCode），请在系统设置中启用中文语音服务，或改用文字指令。"
        VoiceErrorKind.OTHER ->
            if (attempt <= 1) {
                "语音识别暂时不可用（错误码 $errorCode），正在自动重试；也可以直接用文字指令。"
            } else {
                "语音识别多次重连仍未成功（错误码 $errorCode），仍会慢速重试；建议先用文字指令，并检查系统语音服务。"
            }
    }
}

enum class LivePhase(val label: String) {
    IDLE("待机"),
    CONNECTING("连接中"),
    LISTENING("正在听"),
    PREPARING("准备中"),
    THINKING("思考中"),
    ACTING("执行中"),
    PAUSED("已暂停"),
    ERROR("需要处理")
}

enum class LiveSpeaker(val label: String) {
    USER("你"),
    AGENT("星控"),
    SYSTEM("系统")
}

data class LiveLogEntry(
    val id: String = UUID.randomUUID().toString(),
    val speaker: LiveSpeaker,
    val text: String,
    val detail: String = "",
    val timestamp: Long = System.currentTimeMillis()
)

enum class AnnotationShape(val value: String) {
    POINT("point"),
    CIRCLE("circle"),
    ARROW("arrow"),
    BOX("box");

    companion object {
        fun from(value: String?): AnnotationShape = when (value?.trim()?.lowercase()) {
            "circle", "ring", "圈" -> CIRCLE
            "arrow", "line", "指向" -> ARROW
            "box", "rect", "rectangle", "框" -> BOX
            else -> POINT
        }
    }
}

/**
 * 屏幕标注使用归一化坐标（0.0～1.0），与观察截图尺寸、悬浮层实际屏幕尺寸解耦，
 * 横竖屏或不同分辨率下都能画在同一个相对位置。
 */
data class LiveAnnotation(
    val id: String = UUID.randomUUID().toString(),
    val shape: AnnotationShape = AnnotationShape.CIRCLE,
    val x1: Float,
    val y1: Float,
    val x2: Float? = null,
    val y2: Float? = null,
    val label: String = "",
    val colorHex: String = "#5FE8FF",
    val durationMs: Long = 2600L,
    val createdAt: Long = System.currentTimeMillis()
) {
    val hasEndPoint: Boolean get() = x2 != null && y2 != null

    fun summary(): String {
        val shapeLabel = when (shape) {
            AnnotationShape.POINT -> "标点"
            AnnotationShape.CIRCLE -> "圈出"
            AnnotationShape.ARROW -> "箭头"
            AnnotationShape.BOX -> "框选"
        }
        val target = label.trim().take(20)
        return if (target.isEmpty()) shapeLabel else "$shapeLabel「$target」"
    }

    companion object {
        fun fromAction(
            action: AgentAction.Annotate,
            width: Int,
            height: Int
        ): LiveAnnotation {
            val safeW = width.coerceAtLeast(1).toFloat()
            val safeH = height.coerceAtLeast(1).toFloat()
            fun fx(value: Int): Float = (value / safeW).coerceIn(0f, 1f)
            fun fy(value: Int): Float = (value / safeH).coerceIn(0f, 1f)
            return LiveAnnotation(
                shape = AnnotationShape.from(action.shape),
                x1 = fx(action.x),
                y1 = fy(action.y),
                x2 = action.x2?.let(::fx),
                y2 = action.y2?.let(::fy),
                label = action.text.trim().take(40),
                durationMs = action.durationMs.coerceIn(1200L, 8000L)
            )
        }
    }
}

data class LiveUiState(
    val active: Boolean = false,
    val phase: LivePhase = LivePhase.IDLE,
    val transport: LiveTransportMode = LiveTransportMode.COMPAT,
    /** 用户是否希望开麦（权限已给且功能开启）。 */
    val micEnabled: Boolean = false,
    /** 系统 SpeechRecognizer 是否真的已就绪在收音（不再被 TTS 暂停或重建中）。 */
    val micListening: Boolean = false,
    val micMuted: Boolean = false,
    /** 语音通道自己的诊断信息，不覆盖任务级 error。 */
    val micError: String = "",
    val speaking: Boolean = false,
    val paused: Boolean = false,
    val lastPartial: String = "",
    val lastHeard: String = "",
    val lastInstruction: String = "",
    val currentStep: Int = 0,
    val steps: List<AgentStep> = emptyList(),
    val currentThought: String = "",
    val currentAction: String = "",
    val lastResult: String = "",
    val statusText: String = "",
    val notice: String = "",
    val error: String = "",
    val transcript: List<LiveLogEntry> = emptyList(),
    val annotations: List<LiveAnnotation> = emptyList(),
    val pendingConfirmation: PendingConfirmation? = null,
    val lastLatencyMs: Long = 0L,
    val totalTokens: Long = 0L,
    val startedAt: Long = 0L,
    val lastUpdateAt: Long = 0L
) {
    val isActive: Boolean get() = active
    val isListening: Boolean get() = active && phase == LivePhase.LISTENING
    val canInterrupt: Boolean
        get() = active && (phase == LivePhase.PREPARING || phase == LivePhase.THINKING || phase == LivePhase.ACTING || phase == LivePhase.CONNECTING)
    /**
     * 界面动效分工：
     * - 倾听（正在接收语音/稍后准备屏幕）与 PREPARING（已收到消息、看屏幕、还没开始请求大模型）：整颗球呼吸放大缩小 + 星轨慢转；
     * - WORKING（大模型真正开始思考、执行动作）：三条星轨 2s/3s/4s 快速相对旋转；
     * - 暂停、出错、待机各自静态/慢呼吸变体。
     */
    val visualMode: LiveVisualMode
        get() = when {
            !active -> LiveVisualMode.IDLE
            paused || phase == LivePhase.PAUSED -> LiveVisualMode.PAUSED
            phase == LivePhase.ERROR -> LiveVisualMode.ERROR
            phase == LivePhase.LISTENING || phase == LivePhase.PREPARING || phase == LivePhase.IDLE -> LiveVisualMode.LISTENING
            else -> LiveVisualMode.WORKING
        }
    val overlayTitle: String
        get() = when (phase) {
            LivePhase.IDLE -> "实时互动待机"
            LivePhase.CONNECTING -> "正在连接模型…"
            LivePhase.LISTENING -> if (speaking) "正在播报…" else if (micMuted || !micEnabled) "等待文字指令" else "正在听你说…"
            LivePhase.PREPARING -> "已收到，正在读取屏幕（还没开始思考）…"
            LivePhase.THINKING -> "大模型思考中…"
            LivePhase.ACTING -> currentAction.ifBlank { "正在执行动作…" }
            LivePhase.PAUSED -> "已暂停，点击继续或直接说话"
            LivePhase.ERROR -> "需要处理：${error.ifBlank { "运行出错" }}"
        }

    /** 悬浮星轨球旁常驻文字：第一行——当前到底处于哪个阶段。 */
    val stageLabelTitle: String
        get() = when {
            !active -> ""
            pendingConfirmation != null -> "等你确认"
            paused || phase == LivePhase.PAUSED -> "已暂停"
            phase == LivePhase.ERROR -> "出错了"
            phase == LivePhase.CONNECTING -> "连接模型…"
            phase == LivePhase.LISTENING && speaking -> "正在播报…"
            phase == LivePhase.LISTENING && (!micEnabled || micMuted) -> "麦克风未开"
            phase == LivePhase.LISTENING -> "正在听你说…"
            phase == LivePhase.PREPARING -> "准备中（还没开始思考）"
            phase == LivePhase.THINKING -> "大模型思考中…"
            phase == LivePhase.ACTING -> "执行动作中…"
            else -> overlayTitle
        }

    /** 悬浮星轨球旁常驻文字：第二行——这一阶段正在做什么、听到了什么或该怎么操作。 */
    val stageLabelDetail: String
        get() = when {
            !active -> ""
            pendingConfirmation != null -> pendingConfirmation.actionSummary
            paused || phase == LivePhase.PAUSED -> statusText.ifBlank { "点小球展开「继续 / 停止」" }
            phase == LivePhase.ERROR -> error.ifBlank { statusText }
            phase == LivePhase.CONNECTING -> statusText.ifBlank { "正在联系模型接口" }
            phase == LivePhase.LISTENING && speaking -> "直接说「停」或新指令即可打断"
            phase == LivePhase.LISTENING && (!micEnabled || micMuted) -> "语音未开；可在实时页开麦或输入文字"
            phase == LivePhase.LISTENING ->
                if (lastPartial.isNotBlank()) "听到：${lastPartial.trim()}"
                else "说完自动开始；回复时也能开口打断"
            phase == LivePhase.PREPARING -> statusText.ifBlank { "已收到，正在读取屏幕…" }
            phase == LivePhase.THINKING ->
                statusText.takeIf { it.isNotBlank() && it != stageLabelTitle }
                    ?: "已发出请求，等待模型回复"
            phase == LivePhase.ACTING -> currentAction.ifBlank { statusText.ifBlank { "正在操作屏幕" } }
            else -> statusText
        }
}

data class LiveSettlePlan(
    val baseDelayMs: Long,
    val pollIntervalMs: Long,
    val maxWaitMs: Long,
    val settleTailMs: Long
) {
    val shouldPoll: Boolean get() = pollIntervalMs > 0 && maxWaitMs > baseDelayMs
}

/**
 * 实时干活动效背后的「思考闭环」优化器（纯 Kotlin、可单测）：
 * - 缩短传给正常 API 的步骤历史与工具反馈，减少每轮输入 token 与等待；
 * - 动作执行后不等固定长延迟，而是短等 + 盯控件树变化，变化即停、把新界面立刻交给模型；
 * - 瞬时网络错误使用更短的退避重试，让实时会话不长时间卡住。
 */
object LiveStepOptimizer {
    const val MAX_STEP_LOG_ENTRIES = 8
    const val MAX_STEP_LOG_LINE_CHARS = 150
    const val MAX_FEEDBACK_CHARS = 2600
    const val POLL_INTERVAL_MS = 55L
    const val SETTLE_TAIL_MS = 45L

    fun compactStepLog(
        lines: List<String>,
        maxEntries: Int = MAX_STEP_LOG_ENTRIES,
        maxLineChars: Int = MAX_STEP_LOG_LINE_CHARS
    ): List<String> {
        if (lines.isEmpty() || maxEntries <= 0 || maxLineChars <= 0) return emptyList()
        return lines.takeLast(maxEntries).map { raw ->
            val clean = raw.replace(Regex("\\s+"), " ").trim()
            if (clean.length <= maxLineChars) clean else clean.take(maxLineChars - 1) + "…"
        }
    }

    fun compactFeedback(text: String?, maxChars: Int = MAX_FEEDBACK_CHARS): String? {
        val clean = text?.trim().orEmpty()
        if (clean.isEmpty()) return null
        return if (clean.length <= maxChars) clean else clean.take(maxChars - 1) + "…"
    }

    /**
     * 动作执行后的实时稳定计划：
     * - 高频轻动作只给极短起始等待，然后每 55ms 查看一次控件树，发现变化后再留 45ms 尾停顿；
     * - 打开应用/网页给较长上限，其他动作 360~420ms 封顶，避免傻等；
     * - wait / 工具 / 标注不轮询。
     */
    fun settlePlan(action: AgentAction, configuredStepDelayMs: Long): LiveSettlePlan {
        val cap = configuredStepDelayMs.coerceAtLeast(0L)
        fun plan(base: Long, maxWait: Long): LiveSettlePlan {
            val baseMs = minOf(base, cap)
            val maxMs = maxOf(baseMs, maxWait)
            return LiveSettlePlan(
                baseDelayMs = baseMs,
                pollIntervalMs = POLL_INTERVAL_MS,
                maxWaitMs = maxMs,
                settleTailMs = SETTLE_TAIL_MS
            )
        }
        return when (action) {
            is AgentAction.OpenApp, is AgentAction.OpenUrl -> plan(120L, 720L)
            AgentAction.PressBack, AgentAction.PressHome, AgentAction.PressRecents -> plan(80L, 420L)
            AgentAction.Notifications, AgentAction.QuickSettings -> plan(80L, 420L)
            is AgentAction.Swipe, is AgentAction.Scroll -> plan(55L, 380L)
            is AgentAction.TypeText, AgentAction.ClearText -> plan(55L, 380L)
            is AgentAction.Tap, is AgentAction.TapText, is AgentAction.LongPress,
            is AgentAction.MultiTap, is AgentAction.Combo -> plan(55L, 360L)
            else -> LiveSettlePlan(0L, 0L, 0L, 0L)
        }
    }

    /** 实时模式下瞬时/限流错误的短退避：350ms → 700ms → 1400ms，最多 2 次重试。 */
    fun liveRetryBackoffMs(attempt: Int): Long =
        (350L shl attempt.coerceIn(0, 4)).coerceAtMost(1800L)
}

enum class LiveCommand {
    INSTRUCTION,
    STOP,
    PAUSE,
    RESUME,
    CLEAR_ANNOTATION,
    TOGGLE_MIC
}

/** 实时语音/文字里的短指令识别：只匹配短句，避免把「停止播放音乐」这类任务误判成停止会话。 */
object LiveIntentParser {
    private val PREFIXES = listOf("请", "帮我", "你先", "先", "麻烦", "星控", "nova", "hey nova", "hey")

    private val STOP_PHRASES = setOf(
        "停", "停下", "停下来", "停止", "停一下", "别动了", "不要动了", "别弄了",
        "停止实时", "停止任务", "结束实时", "结束实时互动", "关闭实时", "关闭实时互动",
        "退出实时", "退出实时互动", "退出实时模式", "stop", "stop now"
    )
    private val PAUSE_PHRASES = setOf(
        "暂停", "暂停一下", "先暂停", "暂停实时", "等一会", "等一下", "等等", "别急", "pause"
    )
    private val RESUME_PHRASES = setOf(
        "继续", "继续吧", "接着来", "接着做", "恢复", "继续实时", "resume", "continue"
    )
    private val CLEAR_PHRASES = setOf(
        "清除标注", "清掉标注", "清除屏幕标注", "取消标注", "清除圈点", "清空标注", "clear annotation"
    )
    private val MIC_TOGGLE_PHRASES = setOf(
        "静音", "关闭麦克风", "关掉麦克风", "闭麦", "mute", "打开麦克风", "开启麦克风", "取消静音"
    )

    fun parse(raw: String): LiveCommand {
        val normalized = normalize(raw)
        if (normalized.isEmpty()) return LiveCommand.INSTRUCTION
        return when (normalized) {
            in STOP_PHRASES -> LiveCommand.STOP
            in PAUSE_PHRASES -> LiveCommand.PAUSE
            in RESUME_PHRASES -> LiveCommand.RESUME
            in CLEAR_PHRASES -> LiveCommand.CLEAR_ANNOTATION
            in MIC_TOGGLE_PHRASES -> LiveCommand.TOGGLE_MIC
            else -> LiveCommand.INSTRUCTION
        }
    }

    /** 判断语音临时结果与最终结果是否基本一致，用于避免「边说边做」后被最终结果重复触发一次。 */
    fun isSameUtterance(provisional: String, final: String): Boolean {
        val a = normalize(provisional)
        val b = normalize(final)
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        val shorter = if (a.length <= b.length) a else b
        val longer = if (a.length > b.length) a else b
        if (shorter.length >= 4 && longer.contains(shorter)) return true
        return editDistance(a, b) <= maxOf(1, (longer.length * 0.2).roundToInt())
    }

    private fun normalize(raw: String): String {
        var s = raw.trim().lowercase()
            .replace(Regex("[\\s\\p{Punct}，。！？、；：\"“”‘’（）()【】\\[\\]~～]+"), " ")
            .trim()
        if (s.isEmpty()) return ""
        var changed = true
        while (changed) {
            changed = false
            for (prefix in PREFIXES) {
                if (s == prefix) return ""
                val english = prefix.all { it.code < 128 }
                val matched = if (english) {
                    s.startsWith("$prefix ")
                } else {
                    // 中文口语通常不带空格：请停止 / 帮我暂停 / 星控继续
                    s.startsWith(prefix) && s.length > prefix.length
                }
                if (matched) {
                    s = s.removePrefix(prefix).trim()
                    changed = true
                }
            }
        }
        return s.replace(" ", "")
    }

    private fun editDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            prev = cur
        }
        return prev[b.length]
    }
}