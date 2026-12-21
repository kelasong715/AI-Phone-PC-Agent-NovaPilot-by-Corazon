package com.novapilot.agent

import com.novapilot.agent.core.AgentAction
import com.novapilot.agent.core.AnnotationShape
import com.novapilot.agent.core.AppSettings
import com.novapilot.agent.core.LiveAnnotation
import com.novapilot.agent.core.LiveCommand
import com.novapilot.agent.core.LiveIntentParser
import com.novapilot.agent.core.LivePhase
import com.novapilot.agent.core.LiveTransportMode
import com.novapilot.agent.core.LiveUiState
import com.novapilot.agent.core.LiveVisualMode
import com.novapilot.agent.core.PromptBuilder
import com.novapilot.agent.core.DecisionParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveRealtimeV180Test {

    // ---------- LiveIntentParser ----------

    @Test
    fun parsesShortLiveCommandsAndIgnoresLongTasks() {
        assertEquals(LiveCommand.STOP, LiveIntentParser.parse("停止"))
        assertEquals(LiveCommand.STOP, LiveIntentParser.parse("请停止！"))
        assertEquals(LiveCommand.STOP, LiveIntentParser.parse("星控，别动了。"))
        assertEquals(LiveCommand.PAUSE, LiveIntentParser.parse("暂停一下"))
        assertEquals(LiveCommand.RESUME, LiveIntentParser.parse("继续吧"))
        assertEquals(LiveCommand.CLEAR_ANNOTATION, LiveIntentParser.parse("清除屏幕标注"))
        assertEquals(LiveCommand.TOGGLE_MIC, LiveIntentParser.parse("静音"))
        assertEquals(LiveCommand.TOGGLE_MIC, LiveIntentParser.parse("打开麦克风"))
        // 长任务里包含「停止/继续」字样不能被误判成会话命令
        assertEquals(LiveCommand.INSTRUCTION, LiveIntentParser.parse("停止播放音乐"))
        assertEquals(LiveCommand.INSTRUCTION, LiveIntentParser.parse("继续往下翻到评论区"))
        assertEquals(LiveCommand.INSTRUCTION, LiveIntentParser.parse(""))
    }

    @Test
    fun comparesProvisionalAndFinalUtterances() {
        assertTrue(LiveIntentParser.isSameUtterance("打开微信", "打开微信"))
        assertTrue(LiveIntentParser.isSameUtterance("打开微信看看消息", "打开微信看看消息吧"))
        assertFalse(LiveIntentParser.isSameUtterance("打开微信", "打开设置"))
        assertFalse(LiveIntentParser.isSameUtterance("", "打开微信"))
    }

    // ---------- LiveAnnotation ----------

    @Test
    fun annotationUsesNormalizedCoordinatesAndClampsDuration() {
        val annotation = LiveAnnotation.fromAction(
            AgentAction.Annotate(
                x = 540,
                y = 1200,
                text = "  这里  ",
                shape = "arrow",
                x2 = 1080,
                y2 = 2400,
                durationMs = 99_999L
            ),
            width = 1080,
            height = 2400
        )
        assertEquals(AnnotationShape.ARROW, annotation.shape)
        assertEquals(0.5f, annotation.x1, 0.0001f)
        assertEquals(0.5f, annotation.y1, 0.0001f)
        assertEquals(1.0f, annotation.x2!!, 0.0001f)
        assertEquals(1.0f, annotation.y2!!, 0.0001f)
        assertEquals("这里", annotation.label)
        assertEquals(8000L, annotation.durationMs)
        assertTrue(annotation.summary().contains("箭头"))
        assertTrue(annotation.summary().contains("这里"))

        val clamped = LiveAnnotation.fromAction(
            AgentAction.Annotate(x = -50, y = 5000, shape = "box", durationMs = 100L),
            width = 1000,
            height = 1000
        )
        assertEquals(0f, clamped.x1, 0.0001f)
        assertEquals(1f, clamped.y1, 0.0001f)
        assertEquals(1200L, clamped.durationMs)
        assertEquals(AnnotationShape.BOX, clamped.shape)
    }

    @Test
    fun uiStateDerivesOverlayTitleAndInterruptState() {
        val listening = LiveUiState(active = true, phase = LivePhase.LISTENING, micEnabled = true)
        assertTrue(listening.isListening)
        assertTrue(listening.overlayTitle.contains("正在听"))
        assertFalse(listening.canInterrupt)
        assertEquals(LiveVisualMode.LISTENING, listening.visualMode)

        val acting = LiveUiState(active = true, phase = LivePhase.ACTING, currentAction = "点击 搜索")
        assertTrue(acting.canInterrupt)
        assertEquals("点击 搜索", acting.overlayTitle)
        assertEquals(LiveVisualMode.WORKING, acting.visualMode)

        val idle = LiveUiState()
        assertFalse(idle.isActive)
        assertEquals("实时互动待机", idle.overlayTitle)
        assertEquals(LiveVisualMode.IDLE, idle.visualMode)
        assertEquals("正常 API", LiveTransportMode.COMPAT.label)
        assertEquals("已停用", LiveTransportMode.REALTIME.shortLabel)
        assertTrue(LiveTransportMode.COMPAT.summary.contains("不需要额外配置 Realtime Key"))
    }

    // ---------- 提示词 ----------

    @Test
    fun livePromptAddsFastControlAndAnnotationOnlyWhenEnabled() {
        val withAnnotate = PromptBuilder.buildSystemPrompt(emptyList(), liveMode = true, liveProactiveAnnotate = true)
        assertTrue(withAnnotate.contains("实时互动模式"))
        assertTrue(withAnnotate.contains("新指令永远优先"))
        assertTrue(withAnnotate.contains("\"action\":\"annotate\"") || withAnnotate.contains("annotate"))

        val withoutAnnotate = PromptBuilder.buildSystemPrompt(emptyList(), liveMode = true, liveProactiveAnnotate = false)
        assertTrue(withoutAnnotate.contains("实时互动模式"))
        assertFalse(withoutAnnotate.contains("可以用 annotate"))

        val normal = PromptBuilder.buildSystemPrompt(emptyList())
        assertFalse(normal.contains("实时互动模式"))
    }

    @Test
    fun settingsDefaultsAndSanitizeForLiveRealtime() {
        val defaults = AppSettings()
        assertEquals(LiveTransportMode.COMPAT, defaults.liveTransport)
        assertEquals("wss://api.openai.com/v1/realtime", defaults.liveRealtimeBaseUrl)
        assertEquals("gpt-realtime", defaults.liveRealtimeModel)
        assertEquals("", defaults.liveRealtimeApiKey)
        assertTrue(defaults.liveContinuousVoice)
        assertTrue(defaults.liveSpeakReplies)
        assertTrue(defaults.liveProactiveAnnotate)
        assertFalse(defaults.liveRealtimeConfigured)

        val sanitized = defaults.copy(
            liveTransport = LiveTransportMode.REALTIME,
            liveRealtimeBaseUrl = "   ",
            liveRealtimeModel = "  ",
            liveRealtimeApiKey = "  sk-realtime  "
        ).sanitized()
        // v1.8.1：旧版 REALTIME 路线会被强制归一为正常 API，但旧字段仍会清洗保留以兼容旧设置
        assertEquals(LiveTransportMode.COMPAT, sanitized.liveTransport)
        assertEquals("wss://api.openai.com/v1/realtime", sanitized.liveRealtimeBaseUrl)
        assertEquals("gpt-realtime", sanitized.liveRealtimeModel)
        assertEquals("sk-realtime", sanitized.liveRealtimeApiKey)
        assertTrue(sanitized.liveRealtimeConfigured)
    }

    @Test
    fun decisionParserSupportsAnnotateAction() {
        val parsed = DecisionParser.parse(
            """{"thought":"圈出返回键","action":"annotate","args":{"x":100,"y":200,"x2":300,"y2":400,"shape":"arrow","text":"这里","duration_ms":99999}}"""
        )
        assertTrue(parsed.error, parsed.isSuccess)
        assertEquals(
            com.novapilot.agent.core.AgentDecision.Act(
                "圈出返回键",
                AgentAction.Annotate(100, 200, "这里", "arrow", 300, 400, 8000L)
            ),
            parsed.decision
        )
        val alias = DecisionParser.parse("""{"action":"标注","args":{"x":0,"y":0}}""")
        assertTrue(alias.error, alias.isSuccess)
        val action = (alias.decision as com.novapilot.agent.core.AgentDecision.Act).action as AgentAction.Annotate
        assertEquals("circle", action.shape)
        assertEquals(2600L, action.durationMs)

        val missing = DecisionParser.parse("""{"action":"annotate","args":{"x":1}}""")
        assertFalse(missing.isSuccess)
        assertTrue(missing.error.orEmpty().contains("x 和 y"))
        val negative = DecisionParser.parse("""{"action":"annotate","args":{"x":-1,"y":2}}""")
        assertFalse(negative.isSuccess)
        assertTrue(negative.error.orEmpty().contains("负数"))
    }
}