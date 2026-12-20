package com.novapilot.agent

import com.novapilot.agent.core.ChatMessage
import com.novapilot.agent.core.Conversation
import com.novapilot.agent.core.ConversationCodec
import com.novapilot.agent.core.MessageRole
import com.novapilot.agent.core.MessageStatus
import com.novapilot.agent.data.ChatStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ChatStoreTest {

    @Test
    fun cleanupStaleRuns_marksInterruptedAssistantMessageAsStopped() {
        val running = ChatMessage(
            id = "a1",
            role = MessageRole.ASSISTANT,
            content = "",
            status = MessageStatus.RUNNING
        )
        val user = ChatMessage(id = "u1", role = MessageRole.USER, content = "打开计算器", status = MessageStatus.DONE)
        val conversation = Conversation(id = "c1", title = "打开计算器", messages = listOf(user, running))

        val cleaned = ChatStore.cleanupStaleRuns(listOf(conversation))

        assertEquals(1, cleaned.size)
        val assistant = cleaned[0].messages.first { it.id == "a1" }
        assertEquals(MessageStatus.STOPPED, assistant.status)
        assertTrue(assistant.content.contains("中断"))
        assertTrue(assistant.meta.orEmpty().contains("中断"))
        // 用户消息保持不变
        assertEquals(MessageStatus.DONE, cleaned[0].messages.first { it.id == "u1" }.status)
    }

    @Test
    fun cleanupStaleRuns_keepsPartialContentAndExistingMeta() {
        val running = ChatMessage(
            id = "a2",
            role = MessageRole.ASSISTANT,
            content = "已完成一半，还差最后一步。",
            status = MessageStatus.RUNNING,
            meta = "视觉模式已自动降级"
        )
        val conversation = Conversation(id = "c2", messages = listOf(running))

        val cleaned = ChatStore.cleanupStaleRuns(listOf(conversation))
        val assistant = cleaned[0].messages[0]

        assertEquals(MessageStatus.STOPPED, assistant.status)
        assertEquals("已完成一半，还差最后一步。", assistant.content)
        assertTrue(assistant.meta.orEmpty().contains("视觉模式已自动降级"))
        assertTrue(assistant.meta.orEmpty().contains("上次运行被系统中断"))
    }

    @Test
    fun cleanupStaleRuns_leavesFinishedConversationUntouched() {
        val done = ChatMessage(id = "a3", role = MessageRole.ASSISTANT, content = "完成", status = MessageStatus.DONE)
        val conversation = Conversation(id = "c3", messages = listOf(done))

        val cleaned = ChatStore.cleanupStaleRuns(listOf(conversation))

        assertEquals(listOf(conversation), cleaned)
        assertEquals(MessageStatus.DONE, cleaned[0].messages[0].status)
    }

    @Test
    fun upsertPersistAndDelete_workWithoutAndroidRuntime() = runBlocking {
        val dir = Files.createTempDirectory("nova-chatstore-test").toFile()
        try {
            val file = File(dir, ChatStore.FILE_NAME)
            val store = ChatStore(file, emptyList())
            val conversation = Conversation(
                id = "conv-1",
                title = "测试会话",
                messages = listOf(
                    ChatMessage(id = "u1", role = MessageRole.USER, content = "你好", status = MessageStatus.DONE),
                    ChatMessage(id = "a1", role = MessageRole.ASSISTANT, content = "你好，我是星控", status = MessageStatus.DONE)
                )
            )
            store.upsert(conversation)

            assertEquals(1, store.conversations.value.size)
            assertTrue(file.exists())
            val decoded = ConversationCodec.decodeConversations(file.readText(Charsets.UTF_8))
            assertEquals(1, decoded.size)
            assertEquals("测试会话", decoded[0].title)
            assertEquals(2, decoded[0].messages.size)

            // 更新同一会话时应保留原有 createdAt，并覆盖内容而不是重复新增
            val updated = conversation.copy(title = "改名", messages = conversation.messages.take(1))
            store.upsert(updated)
            assertEquals(1, store.conversations.value.size)
            assertEquals("改名", store.conversations.value[0].title)
            assertEquals(conversation.createdAt, store.conversations.value[0].createdAt)

            store.delete("conv-1")
            assertTrue(store.conversations.value.isEmpty())
            val afterDelete = ConversationCodec.decodeConversations(file.readText(Charsets.UTF_8))
            assertTrue(afterDelete.isEmpty())
            assertFalse(File(dir, "${ChatStore.FILE_NAME}.tmp").exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}