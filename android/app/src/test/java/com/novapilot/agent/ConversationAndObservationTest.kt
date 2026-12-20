package com.novapilot.agent

import com.novapilot.agent.core.AgentAction
import com.novapilot.agent.core.AgentStep
import com.novapilot.agent.core.ApiMessage
import com.novapilot.agent.core.ChatMessage
import com.novapilot.agent.core.Conversation
import com.novapilot.agent.core.ConversationCodec
import com.novapilot.agent.core.ComboTapTarget
import com.novapilot.agent.core.HoldTarget
import com.novapilot.agent.core.IntBounds
import com.novapilot.agent.core.MessageRole
import com.novapilot.agent.core.TapTarget
import com.novapilot.agent.core.MessageStatus
import com.novapilot.agent.core.ObservationFormatter
import com.novapilot.agent.core.PromptBuilder
import com.novapilot.agent.core.ScreenElement
import com.novapilot.agent.core.ScreenObservation
import com.novapilot.agent.core.ScrollDirection
import com.novapilot.agent.core.summary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject

class ConversationAndObservationTest {

    @Test
    fun conversationCodec_roundTripsAllFields() {
        val conversation = Conversation(
            id = "conv-1",
            title = "打开微信发消息",
            createdAt = 1_700_000_000_000L,
            updatedAt = 1_700_000_100_000L,
            messages = listOf(
                ChatMessage(
                    id = "m1",
                    role = MessageRole.USER,
                    content = "打开微信给张三发消息",
                    createdAt = 1_700_000_000_100L
                ),
                ChatMessage(
                    id = "m2",
                    role = MessageRole.ASSISTANT,
                    content = "需要你确认是否发送",
                    steps = listOf(
                        AgentStep(
                            index = 1,
                            thought = "先打开微信",
                            actionType = "open_app",
                            actionSummary = "打开应用「微信」",
                            result = "已启动 微信",
                            success = true,
                            risky = false,
                            timestamp = 1_700_000_050_000L
                        ),
                        AgentStep(
                            index = 2,
                            thought = "点击发送",
                            actionType = "tap_text",
                            actionSummary = "点击「发送」",
                            result = "你拒绝了这次操作，未执行。",
                            success = false,
                            risky = true,
                            timestamp = 1_700_000_060_000L
                        )
                    ),
                    status = MessageStatus.WAITING_USER,
                    isContinuation = true,
                    meta = "已切换控件树模式",
                    createdAt = 1_700_000_000_200L
                )
            )
        )
        val json = ConversationCodec.encodeConversations(listOf(conversation))
        val decoded = ConversationCodec.decodeConversations(json)
        assertEquals(listOf(conversation), decoded)
    }

    @Test
    fun conversationCodec_handlesEmptyAndCorruptInput() {
        assertEquals(emptyList<Conversation>(), ConversationCodec.decodeConversations(null))
        assertEquals(emptyList<Conversation>(), ConversationCodec.decodeConversations(""))
        assertEquals(emptyList<Conversation>(), ConversationCodec.decodeConversations("{not an array}"))
        assertEquals(emptyList<Conversation>(), ConversationCodec.decodeConversations("""{"id":"x"}"""))
        assertEquals(emptyList<Conversation>(), ConversationCodec.decodeConversations("[]"))
        assertEquals("[]", ConversationCodec.encodeConversations(emptyList()))
    }

    @Test
    fun conversationCodec_skipsInvalidMessagesAndDefaultsUnknownStatus() {
        val raw = JSONArray().put(
            JSONObject()
                .put("id", "c1")
                .put("title", "测试")
                .put("createdAt", 10L)
                .put("updatedAt", 20L)
                .put("messages", JSONArray()
                    .put(JSONObject().put("id", "ok").put("role", "user").put("content", "hi").put("status", "WHATEVER"))
                    .put(JSONObject().put("id", "bad-role").put("role", "system").put("content", "skip"))
                    .put(JSONObject().put("role", "user").put("content", "missing id"))
                    .put(JSONObject().put("id", "null-meta").put("role", "assistant").put("content", "x").put("meta", JSONObject.NULL))
                )
        ).toString()
        val list = ConversationCodec.decodeConversations(raw)
        assertEquals(1, list.size)
        val c = list[0]
        assertEquals(2, c.messages.size)
        assertEquals(MessageStatus.DONE, c.messages[0].status)
        assertEquals("ok", c.messages[0].id)
        assertEquals("null-meta", c.messages[1].id)
        assertNull(c.messages[1].meta)
    }

    @Test
    fun historyFromMessages_filtersRunningAndBlankAndKeepsRecentTen() {
        val messages = ArrayList<ChatMessage>()
        messages.add(ChatMessage(id = "u0", role = MessageRole.USER, content = "最早的"))
        messages.add(ChatMessage(id = "a0", role = MessageRole.ASSISTANT, content = "回答0"))
        for (i in 1..12) {
            messages.add(ChatMessage(id = "u$i", role = MessageRole.USER, content = "问题$i"))
        }
        messages.add(ChatMessage(id = "running", role = MessageRole.ASSISTANT, content = "不应出现", status = MessageStatus.RUNNING))
        messages.add(ChatMessage(id = "blank", role = MessageRole.ASSISTANT, content = "   "))
        val history = PromptBuilder.historyFromMessages(messages)
        assertEquals(10, history.size)
        assertEquals("user", history.first().role)
        assertEquals("问题3", history.first().content)
        assertTrue(history.none { it.content == "不应出现" })
        assertTrue(history.none { it.content.isBlank() })

        val truncated = PromptBuilder.historyFromMessages(
            listOf(ChatMessage(id = "x", role = MessageRole.USER, content = "a".repeat(2000)))
        )
        assertEquals(1000, truncated.single().content.length)
    }

    @Test
    fun buildApiMessages_keepsSystemFirstThenLastTwelveHistoryAndCurrentPrompt() {
        val history = (1..15).map { ApiMessage(if (it % 2 == 0) "assistant" else "user", "h$it") } +
            listOf(ApiMessage("system", "should be dropped"), ApiMessage("user", "  "))
        val messages = PromptBuilder.buildApiMessages(history, "当前提示", "QUJD")
        assertEquals("system", messages.first().role)
        assertEquals(PromptBuilder.SYSTEM_PROMPT, messages.first().content)
        val historyMessages = messages.subList(1, messages.size - 1)
        assertEquals(12, historyMessages.size)
        assertTrue(historyMessages.none { it.role == "system" })
        val last = messages.last()
        assertEquals("当前提示", last.content)
        assertEquals("QUJD", last.imageBase64)
    }

    @Test
    fun buildCurrentUserPrompt_includesStepsWarningAndCorrection() {
        val obs = ScreenObservation(
            width = 1080,
            height = 2400,
            packageName = "com.example",
            appLabel = "示例",
            elements = listOf(ScreenElement(1, text = "搜索", bounds = IntBounds(0, 0, 100, 100), clickable = true))
        )
        val prompt = PromptBuilder.buildCurrentUserPrompt(
            task = "搜索咖啡",
            observation = obs,
            stepLog = listOf("步骤1：点击搜索 ⇒ 成功：已点击"),
            correction = "缺少 action",
            warning = "不要重复"
        )
        assertTrue(prompt.contains("搜索咖啡"))
        assertTrue(prompt.contains("步骤1：点击搜索"))
        assertTrue(prompt.contains("【提醒】不要重复"))
        assertTrue(prompt.contains("【格式纠正】"))
        assertTrue(prompt.contains("「搜索」"))
        assertTrue(prompt.endsWith("只输出一个 JSON 对象。"))
    }

    @Test
    fun observationFormatter_rendersReadableChineseTree() {
        val obs = ScreenObservation(
            width = 1080,
            height = 2400,
            packageName = "com.tencent.mm",
            appLabel = "微信",
            elements = listOf(
                ScreenElement(
                    index = 1,
                    text = "搜索",
                    description = "搜索按钮",
                    bounds = IntBounds(100, 200, 300, 300),
                    clickable = true
                ),
                ScreenElement(
                    index = 2,
                    text = "",
                    description = "",
                    hint = "搜索聊天记录",
                    bounds = IntBounds(320, 200, 900, 300),
                    editable = true,
                    focused = true,
                    className = "android.widget.EditText"
                ),
                ScreenElement(
                    index = 3,
                    text = "123456",
                    bounds = IntBounds(0, 400, 1080, 500),
                    editable = true,
                    password = true
                )
            ),
            note = "截图失败：安全窗口",
            screenshotBase64 = "QUJD"
        )
        val text = ObservationFormatter.format(obs)
        assertTrue(text.startsWith("当前屏幕坐标：1080×2400 像素（与附图尺寸一致）｜应用：微信（com.tencent.mm）"))
        assertTrue(text.contains("像素尺寸为 1080×2400，与上面坐标范围一致"))
        assertTrue(text.contains("[1] 「搜索」 描述=「搜索按钮」 可点击 中心(200,250)"))
        assertTrue(text.contains("[2] 「搜索聊天记录」 可编辑 已聚焦 中心(610,250)"))
        assertTrue(text.contains("[3] 「123456」 可编辑 密码框 中心(540,450)"))
        assertTrue(text.contains("备注：截图失败：安全窗口"))
        assertTrue(text.contains("已附带当前屏幕截图"))
    }

    @Test
    fun observationFormatter_handlesEmptyTreeAndTruncation() {
        val empty = ScreenObservation(width = 1080, height = 2400)
        val emptyText = ObservationFormatter.format(empty)
        assertTrue(emptyText.startsWith("当前屏幕坐标：1080×2400 像素\n"))
        assertTrue(emptyText.contains("未读取到可交互控件"))
        assertFalse(emptyText.contains("已附带当前屏幕截图"))

        val many = (1..200).map { i ->
            ScreenElement(
                index = i,
                text = "这是一个很长很长的控件标题_$i",
                bounds = IntBounds(0, i * 10, 500, i * 10 + 8),
                clickable = true
            )
        }
        val big = ObservationFormatter.format(ScreenObservation(1080, 2400, "pkg", "应用", many))
        assertTrue(big.contains("已省略"))
        assertTrue(big.length < 7500)
        assertTrue(big.contains("[1] 「这是一个很长很长的控件标题_1」"))
        assertFalse(big.contains("[200]"))
    }

    @Test
    fun actionSummary_isHumanReadableAndCompact() {
        assertEquals("打开应用「微信」", AgentAction.OpenApp("微信", null).summary())
        assertEquals("打开应用「com.x」", AgentAction.OpenApp(null, "com.x").summary())
        assertEquals("点击「搜索」", AgentAction.TapText("搜索").summary())
        assertEquals("点击坐标 (540, 180)", AgentAction.Tap(540, 180).summary())
        assertEquals("输入「" + "a".repeat(26) + "…」", AgentAction.TypeText("a".repeat(40), null).summary())
        assertEquals("滚动屏幕（上滑看下方，幅度 50%）", AgentAction.Scroll(ScrollDirection.UP, 0.5f).summary())
        assertEquals("等待 800ms", AgentAction.Wait(800).summary())
        assertTrue(AgentAction.OpenUrl("https://example.com/").summary().startsWith("打开网页 https://"))
        assertEquals(
            "连点 (540, 1800) 5 次，间隔 80ms",
            AgentAction.MultiTap(listOf(TapTarget(540, 1800, 5, 80))).summary()
        )
        assertEquals(
            "连续点击 5 次（2 组坐标）",
            AgentAction.MultiTap(listOf(TapTarget(1, 2, 2, 80), TapTarget(3, 4, 3, 100))).summary()
        )
        assertEquals(
            "组合手势：按住 1 处（最长 2500ms）+ 点击 5 次",
            AgentAction.Combo(
                holds = listOf(HoldTarget(200, 1700, 2500)),
                taps = listOf(ComboTapTarget(930, 1800, 5, 450, 250))
            ).summary()
        )
    }
}