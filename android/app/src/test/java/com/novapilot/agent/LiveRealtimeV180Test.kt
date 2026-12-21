package com.novapilot.agent

import com.novapilot.agent.core.AgentAction
import com.novapilot.agent.core.AnnotationShape
import com.novapilot.agent.core.LiveAnnotation
import com.novapilot.agent.core.LiveCommand
import com.novapilot.agent.core.LiveIntentParser
import com.novapilot.agent.core.LivePhase
import com.novapilot.agent.core.LiveTransportMode
import com.novapilot.agent.core.LiveUiState
import com.novapilot.agent.core.LlmImage
import com.novapilot.agent.core.PromptBuilder
import com.novapilot.agent.core.RealtimeEvent
import com.novapilot.agent.core.RealtimeProtocol
import com.novapilot.agent.core.DecisionParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

        val acting = LiveUiState(active = true, phase = LivePhase.ACTING, currentAction = "点击 搜索")
        assertTrue(acting.canInterrupt)
        assertEquals("点击 搜索", acting.overlayTitle)

        val idle = LiveUiState()
        assertFalse(idle.isActive)
        assertEquals("实时互动待机", idle.overlayTitle)
        assertEquals("兼容极速", LiveTransportMode.COMPAT.label)
        assertEquals("原生实时", LiveTransportMode.REALTIME.label)
    }

    // ---------- RealtimeProtocol ----------

    @Test
    fun buildsRealtimeWebSocketUrls() {
        assertEquals(
            "wss://api.openai.com/v1/realtime?model=gpt-realtime",
            RealtimeProtocol.buildUrl("", "")
        )
        assertEquals(
            "wss://api.openai.com/v1/realtime?model=gpt-realtime-mini",
            RealtimeProtocol.buildUrl("https://api.openai.com/v1", "gpt-realtime-mini")
        )
        assertEquals(
            "wss://relay.example.com/v1/realtime?model=gpt-realtime",
            RealtimeProtocol.buildUrl("https://relay.example.com/v1/", "gpt-realtime")
        )
        assertEquals(
            "wss://relay.example.com/custom/realtime?token=abc&model=my-model",
            RealtimeProtocol.buildUrl("wss://relay.example.com/custom/realtime?token=abc&model=old", "my-model")
        )
        assertNull(RealtimeProtocol.validateBaseUrl(""))
        assertNull(RealtimeProtocol.validateBaseUrl("wss://api.openai.com/v1/realtime"))
        assertNotNull(RealtimeProtocol.validateBaseUrl("api.openai.com/v1"))
    }

    @Test
    fun sessionUpdateSupportsBothLegacyAndModernRealtimeProtocols() {
        val legacy = RealtimeProtocol.buildSessionUpdate("你是星控")
        assertEquals("session.update", legacy.getString("type"))
        val legacySession = legacy.getJSONObject("session")
        assertEquals("text", legacySession.getJSONArray("modalities").getString(0))
        assertEquals("你是星控", legacySession.getString("instructions"))
        assertTrue(legacySession.has("turn_detection"))
        assertEquals(JSONObject.NULL, legacySession.get("turn_detection"))

        val modern = RealtimeProtocol.buildSessionUpdate("你是星控", modern = true)
        assertEquals("session.update", modern.getString("type"))
        val modernSession = modern.getJSONObject("session")
        assertEquals("realtime", modernSession.getString("type"))
        assertEquals("你是星控", modernSession.getString("instructions"))
        assertEquals("text", modernSession.getJSONArray("output_modalities").getString(0))
        assertFalse(modernSession.has("modalities"))

        assertTrue(RealtimeProtocol.usesModernRealtime("gpt-realtime"))
        assertTrue(RealtimeProtocol.usesModernRealtime("gpt-realtime-mini"))
        assertTrue(RealtimeProtocol.usesModernRealtime(" GPT-REALTIME "))
        assertFalse(RealtimeProtocol.usesModernRealtime("gpt-4o-realtime-preview"))
        assertFalse(RealtimeProtocol.usesModernRealtime("my-relay-model"))

        val legacyCreate = RealtimeProtocol.buildResponseCreate(modern = false)
        assertEquals("text", legacyCreate.getJSONObject("response").getJSONArray("modalities").getString(0))
        val modernCreate = RealtimeProtocol.buildResponseCreate(modern = true)
        assertEquals("text", modernCreate.getJSONObject("response").getJSONArray("output_modalities").getString(0))
        assertFalse(modernCreate.getJSONObject("response").has("modalities"))
    }

    @Test
    fun userItemCarriesInstructionTextAndUpToFourImages() {
        val images = (1..6).map { index -> LlmImage(base64 = "AAA$index", mimeType = "image/jpeg", label = "screen$index") } +
            LlmImage(base64 = "", mimeType = "image/png")
        val item = RealtimeProtocol.buildUserItem("当前屏幕观察：设置页", images)
        assertEquals("conversation.item.create", item.getString("type"))
        val message = item.getJSONObject("item")
        assertEquals("message", message.getString("type"))
        assertEquals("user", message.getString("role"))
        val parts = message.getJSONArray("content")
        // 1 段 input_text + 最多 4 张 input_image
        assertEquals(5, parts.length())
        assertEquals("input_text", parts.getJSONObject(0).getString("type"))
        assertEquals("当前屏幕观察：设置页", parts.getJSONObject(0).getString("text"))
        val firstImage = parts.getJSONObject(1)
        assertEquals("input_image", firstImage.getString("type"))
        assertEquals("data:image/jpeg;base64,AAA1", firstImage.getString("image_url"))
        assertEquals("data:image/jpeg;base64,AAA4", parts.getJSONObject(4).getString("image_url"))
    }

    @Test
    fun parsesStreamingAndFinalRealtimeEvents() {
        val delta = RealtimeProtocol.parseServerEvent("""{"type":"response.text.delta","delta":"{\"action\":"}""")
        assertEquals(RealtimeEvent.TextDelta("{\"action\":"), delta)

        val gaDelta = RealtimeProtocol.parseServerEvent("""{"type":"response.output_text.delta","delta":"tap"}""")
        assertEquals(RealtimeEvent.TextDelta("tap"), gaDelta)

        val done = RealtimeProtocol.parseServerEvent(
            """{"type":"response.done","response":{"id":"resp_1","output":[{"content":[{"type":"output_text","text":"{\"action\":\"back\"}"}]}],"usage":{"input_tokens":120,"output_tokens":30,"total_tokens":150}}}"""
        )
        assertTrue(done is RealtimeEvent.ResponseDone)
        done as RealtimeEvent.ResponseDone
        assertEquals("{\"action\":\"back\"}", done.text)
        assertEquals(120L, done.usage.promptTokens)
        assertEquals(30L, done.usage.completionTokens)
        assertEquals(150L, done.usage.totalTokens)

        val failed = RealtimeProtocol.parseServerEvent(
            """{"type":"response.failed","response":{"status_details":{"error":{"code":"invalid_model","message":"model not found"}}}}"""
        )
        assertTrue(failed is RealtimeEvent.ServerError)
        failed as RealtimeEvent.ServerError
        assertTrue(failed.message.contains("model not found"))

        val error = RealtimeProtocol.parseServerEvent("""{"type":"error","error":{"message":"bad key","code":"invalid_api_key"}}""")
        assertEquals(RealtimeEvent.ServerError("bad key", "invalid_api_key"), error)
        assertEquals(RealtimeEvent.Ignored, RealtimeProtocol.parseServerEvent("""{"type":"session.updated"}"""))
        assertEquals(RealtimeEvent.Ignored, RealtimeProtocol.parseServerEvent("not json"))
    }

    @Test
    fun extractsOutputTextAndUsageAlternatives() {
        val response = JSONObject(
            """{"output":[{"content":[{"type":"text","text":"A"},{"type":"output_text","text":"B"}]},{"content":[{"text":"C"}]}]}"""
        )
        assertEquals("ABC", RealtimeProtocol.extractResponseText(response))
        assertEquals("", RealtimeProtocol.extractResponseText(null))
        val usage = RealtimeProtocol.parseUsage(JSONObject("""{"prompt_tokens":10,"completion_tokens":5}"""))
        assertEquals(15L, usage.totalTokens)
        assertEquals(0L, RealtimeProtocol.parseUsage(null).totalTokens)
    }

    // ---------- 提示词与动作解析 ----------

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
        val defaults = com.novapilot.agent.core.AppSettings()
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
        assertEquals(LiveTransportMode.REALTIME, sanitized.liveTransport)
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