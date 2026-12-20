package com.novapilot.agent

import com.novapilot.agent.core.AgentStep
import com.novapilot.agent.core.ChatMessage
import com.novapilot.agent.core.MessageRole
import com.novapilot.agent.core.MessageStatus
import com.novapilot.agent.core.PromptBuilder
import com.novapilot.agent.core.UrlNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryAndUrlExtraTest {

    @Test
    fun historyFromMessages_appendsCompactStepSummaryForAssistantWithSteps() {
        val steps = listOf(
            AgentStep(1, "打开计算器", "open_app", "打开应用「计算器」", "已打开应用", true),
            AgentStep(2, "点击数字", "tap_text", "点击「7」", "屏幕未变化", false)
        )
        val messages = listOf(
            ChatMessage(role = MessageRole.USER, content = "算一下 7×8", status = MessageStatus.DONE),
            ChatMessage(
                role = MessageRole.ASSISTANT,
                content = "需要你确认是否继续。",
                steps = steps,
                status = MessageStatus.WAITING_USER
            )
        )

        val history = PromptBuilder.historyFromMessages(messages)

        assertEquals(2, history.size)
        val assistant = history[1]
        assertEquals("assistant", assistant.role)
        assertTrue(assistant.content.contains("需要你确认是否继续。"))
        assertTrue(assistant.content.contains("[此前步骤摘要]"))
        assertTrue(assistant.content.contains("#1 打开应用「计算器」→成功"))
        assertTrue(assistant.content.contains("#2 点击「7」→失败"))
        assertTrue(assistant.content.length <= 1000)
    }

    @Test
    fun historyFromMessages_doesNotAddSummaryForUserMessages() {
        val steps = listOf(AgentStep(1, "", "tap", "点击 (1,2)", "成功", true))
        val history = PromptBuilder.historyFromMessages(
            listOf(ChatMessage(role = MessageRole.USER, content = "你好", steps = steps))
        )
        assertEquals("你好", history.single().content)
    }

    @Test
    fun urlNormalizer_rejectsQueryAndFragmentButAcceptsNormalBaseUrls() {
        assertNotNull(UrlNormalizer.validate("https://api.example.com/v1?key=1"))
        assertNotNull(UrlNormalizer.validate("https://api.example.com/v1#frag"))
        assertNull(UrlNormalizer.validate("https://api.example.com/v1"))
        assertNull(UrlNormalizer.validate("api.example.com/v1"))
        assertNull(UrlNormalizer.validate("http://192.168.1.5:11434/v1"))
        assertEquals(
            "https://api.example.com/v1/chat/completions",
            UrlNormalizer.endpoint("https://api.example.com/v1/")
        )
        assertTrue(UrlNormalizer.isInsecureHttp("http://localhost:8080/v1"))
    }
}