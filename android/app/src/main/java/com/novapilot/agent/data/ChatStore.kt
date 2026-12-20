package com.novapilot.agent.data

import android.content.Context
import android.util.Log
import com.novapilot.agent.core.AssistantMode
import com.novapilot.agent.core.ChatMessage
import com.novapilot.agent.core.Conversation
import com.novapilot.agent.core.ConversationCodec
import com.novapilot.agent.core.MessageRole
import com.novapilot.agent.core.MessageStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class ChatStore(
    private val file: File,
    initial: List<Conversation>
) {
    private val mutex = Mutex()
    private val _conversations = MutableStateFlow(trimConversations(initial))
    val conversations: StateFlow<List<Conversation>> = _conversations.asStateFlow()

    suspend fun upsert(conversation: Conversation): Conversation {
        var saved = conversation
        mutate { list ->
            val existing = list.firstOrNull { it.id == conversation.id }
            saved = if (existing == null) conversation else conversation.copy(createdAt = existing.createdAt)
            list.filterNot { it.id == conversation.id } + saved
        }
        return saved
    }

    suspend fun delete(conversationId: String) {
        mutate { list -> list.filterNot { it.id == conversationId } }
    }

    suspend fun deleteAll() {
        mutate { emptyList() }
    }

    suspend fun mutate(transform: (List<Conversation>) -> List<Conversation>): List<Conversation> {
        return mutex.withLock {
            val next = trimConversations(transform(_conversations.value))
            _conversations.value = next
            persist(next)
            next
        }
    }

    private suspend fun persist(list: List<Conversation>) {
        withContext(Dispatchers.IO) {
            try {
                val json = ConversationCodec.encodeConversations(list)
                file.parentFile?.mkdirs()
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.writeText(json, Charsets.UTF_8)
                try {
                    Files.move(
                        tmp.toPath(),
                        file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE
                    )
                } catch (_: Throwable) {
                    try {
                        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    } catch (_: Throwable) {
                        if (file.exists()) file.delete()
                        if (!tmp.renameTo(file)) {
                            file.writeText(json, Charsets.UTF_8)
                            tmp.delete()
                        }
                    }
                    Unit
                }
            } catch (t: Throwable) {
                // 磁盘写入失败不应中断正在进行的自动化任务，内存中的会话仍然可用。
                Log.e(TAG, "Failed to persist conversations", t)
            }
        }
    }

    companion object {
        private const val TAG = "NovaChatStore"
        const val FILE_NAME = "conversations.json"

        /** 对话模式与工作模式各自最多保留 40 段，共 80 段；聊天再多也不会挤掉工作观察记忆。 */
        const val MAX_CONVERSATIONS = 40

        internal fun trimConversations(list: List<Conversation>): List<Conversation> {
            val sorted = list.sortedByDescending { it.updatedAt }
            val chat = sorted.filter { it.mode == AssistantMode.CHAT }.take(MAX_CONVERSATIONS)
            val work = sorted.filter { it.mode == AssistantMode.WORK }.take(MAX_CONVERSATIONS)
            return (chat + work).sortedByDescending { it.updatedAt }
        }

        fun create(context: Context): ChatStore {
            val file = File(context.applicationContext.filesDir, FILE_NAME)
            return ChatStore(file, loadFromFile(file))
        }

        private fun loadFromFile(file: File): List<Conversation> {
            if (!file.exists()) return emptyList()
            return try {
                val raw = file.readText(Charsets.UTF_8)
                if (raw.isBlank()) return emptyList()
                val decoded = ConversationCodec.decodeConversations(raw)
                if (decoded.isEmpty() && raw.trim() != "[]") {
                    // 文件损坏：保留一份副本便于排查，避免每次启动重复失败。
                    runCatching {
                        val backup = File(file.parentFile, "${file.name}.corrupt")
                        file.copyTo(backup, overwrite = true)
                    }
                    runCatching { file.delete() }
                    emptyList()
                } else {
                    val cleaned = cleanupStaleRuns(decoded)
                    val trimmed = trimConversations(cleaned)
                    if (cleaned != decoded || trimmed != cleaned) {
                        // 上次进程被系统回收时留下 RUNNING 消息，或历史版本超过保留上限时顺手写回整理后的结果。
                        runCatching {
                            val tmp = File(file.parentFile, "${file.name}.clean.tmp")
                            tmp.writeText(ConversationCodec.encodeConversations(trimmed), Charsets.UTF_8)
                            try {
                                Files.move(
                                    tmp.toPath(),
                                    file.toPath(),
                                    StandardCopyOption.REPLACE_EXISTING,
                                    StandardCopyOption.ATOMIC_MOVE
                                )
                            } catch (_: Throwable) {
                                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                            }
                        }
                    }
                    trimmed
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to load conversations", t)
                emptyList()
            }
        }

        internal fun cleanupStaleRuns(list: List<Conversation>): List<Conversation> {
            return list.map { conversation ->
                val hasStale = conversation.messages.any {
                    it.role == MessageRole.ASSISTANT && it.status == MessageStatus.RUNNING
                }
                if (!hasStale) {
                    conversation
                } else {
                    conversation.copy(
                        messages = conversation.messages.map { message ->
                            if (message.role == MessageRole.ASSISTANT && message.status == MessageStatus.RUNNING) {
                                val isChat = conversation.mode == AssistantMode.CHAT
                                message.copy(
                                    status = MessageStatus.STOPPED,
                                    content = message.content.ifBlank {
                                        if (isChat) {
                                            "回复生成过程中被系统中断（应用进程曾被关闭），请重新发送。"
                                        } else {
                                            "任务在执行过程中被系统中断（应用进程曾被关闭），请重新发送指令。"
                                        }
                                    },
                                    meta = listOfNotNull(
                                        message.meta?.takeIf { it.isNotBlank() },
                                        "上次运行被系统中断，未完成。"
                                    ).joinToString("\n")
                                )
                            } else {
                                message
                            }
                        }
                    )
                }
            }
        }
    }
}