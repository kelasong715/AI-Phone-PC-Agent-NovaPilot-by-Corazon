package com.novapilot.agent.core

import java.util.UUID
import kotlin.math.roundToInt

/** 实时互动模式的两种模型接入路线。 */
enum class LiveTransportMode(val label: String, val shortLabel: String, val summary: String) {
    COMPAT(
        "兼容极速",
        "极速",
        "使用当前选中的 OpenAI 兼容接口与视觉模型，缩短停顿并支持随时打断，不需要额外配置。"
    ),
    REALTIME(
        "原生实时",
        "实时",
        "使用 OpenAI Realtime 类 WebSocket 接口：常驻连接、流式返回决策、逐帧回传屏幕截图，适合低延迟连续操控。"
    )
}

enum class LivePhase(val label: String) {
    IDLE("待机"),
    CONNECTING("连接中"),
    LISTENING("正在听"),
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
    val micEnabled: Boolean = false,
    val micMuted: Boolean = false,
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
        get() = active && (phase == LivePhase.THINKING || phase == LivePhase.ACTING || phase == LivePhase.CONNECTING)
    val overlayTitle: String
        get() = when (phase) {
            LivePhase.IDLE -> "实时互动待机"
            LivePhase.CONNECTING -> "正在连接实时模型…"
            LivePhase.LISTENING -> if (speaking) "正在播报…" else if (micMuted || !micEnabled) "等待文字指令" else "正在听你说…"
            LivePhase.THINKING -> "正在看屏幕并思考…"
            LivePhase.ACTING -> currentAction.ifBlank { "正在执行动作…" }
            LivePhase.PAUSED -> "已暂停，点击继续或直接说话"
            LivePhase.ERROR -> "需要处理：${error.ifBlank { "运行出错" }}"
        }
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