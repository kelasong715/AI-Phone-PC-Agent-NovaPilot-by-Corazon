package com.novapilot.agent

import com.novapilot.agent.core.AgentStep
import com.novapilot.agent.core.ApiMessage
import com.novapilot.agent.core.AppSettings
import com.novapilot.agent.core.AssetItem
import com.novapilot.agent.core.AssetKind
import com.novapilot.agent.core.AssetReference
import com.novapilot.agent.core.AssistantMode
import com.novapilot.agent.core.AttachmentRef
import com.novapilot.agent.core.ChatMessage
import com.novapilot.agent.core.ChatPromptBuilder
import com.novapilot.agent.core.Conversation
import com.novapilot.agent.core.ConversationCodec
import com.novapilot.agent.core.LlmImage
import com.novapilot.agent.core.MemoryDigestBuilder
import com.novapilot.agent.core.MessageRole
import com.novapilot.agent.core.MessageStatus
import com.novapilot.agent.data.ChatStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V160DualModeTest {

    // ---------- 模式与编解码 ----------

    @Test
    fun assistantMode_defaultIsWorkAndSanitizeKeepsChat() {
        assertEquals(AssistantMode.WORK, AppSettings().assistantMode)
        assertEquals("对话模式", AssistantMode.CHAT.label)
        assertEquals("工作模式", AssistantMode.WORK.label)
        assertEquals(AssistantMode.CHAT, AppSettings(assistantMode = AssistantMode.CHAT).sanitized().assistantMode)
    }

    @Test
    fun conversationCodec_roundTripsDualModeAndLinkedWork() {
        val conversation = Conversation(
            id = "chat-1",
            title = "聊聊：整理相册",
            mode = AssistantMode.CHAT,
            linkedWorkConversationId = "work-1",
            linkedWorkMessageId = "work-msg-1",
            createdAt = 100L,
            updatedAt = 200L,
            messages = listOf(
                ChatMessage(
                    id = "m1",
                    role = MessageRole.ASSISTANT,
                    content = "刚才的任务已经完成",
                    status = MessageStatus.DONE,
                    meta = "来自工作记录 · 可以直接反馈或追问",
                    createdAt = 90L
                )
            )
        )
        val encoded = ConversationCodec.encodeConversation(conversation)
        val decoded = ConversationCodec.decodeConversation(JSONObject(encoded.toString()))
        assertNotNull(decoded)
        assertEquals(AssistantMode.CHAT, decoded!!.mode)
        assertEquals("work-1", decoded.linkedWorkConversationId)
        assertEquals("work-msg-1", decoded.linkedWorkMessageId)
        assertEquals("来自工作记录 · 可以直接反馈或追问", decoded.messages.single().meta)
    }

    @Test
    fun conversationCodec_legacyAndInvalidModeFallbackToWork() {
        val legacy = JSONObject(
            """
            {"id":"old-1","title":"旧任务","createdAt":10,"updatedAt":20,
             "messages":[{"id":"u1","role":"USER","content":"打开设置","status":"DONE","createdAt":10}]}
            """.trimIndent()
        )
        val decodedLegacy = ConversationCodec.decodeConversation(legacy)
        assertNotNull(decodedLegacy)
        assertEquals(AssistantMode.WORK, decodedLegacy!!.mode)
        assertNull(decodedLegacy.linkedWorkConversationId)

        val invalid = JSONObject(
            """
            {"id":"bad-1","title":"奇怪模式","mode":"SOMETHING_NEW","createdAt":10,"updatedAt":20,"messages":[]}
            """.trimIndent()
        )
        assertEquals(AssistantMode.WORK, ConversationCodec.decodeConversation(invalid)?.mode)
    }

    @Test
    fun chatStore_trimsConversationsPerModeIndependently() {
        val work = (0 until 45).map { i ->
            Conversation(id = "w$i", title = "工作 $i", mode = AssistantMode.WORK, createdAt = i.toLong(), updatedAt = i.toLong())
        }
        val chat = (0 until 45).map { i ->
            Conversation(id = "c$i", title = "对话 $i", mode = AssistantMode.CHAT, createdAt = 1000L + i, updatedAt = 1000L + i)
        }
        val trimmed = ChatStore.trimConversations(work + chat)
        assertEquals(80, trimmed.size)
        assertEquals(40, trimmed.count { it.mode == AssistantMode.WORK })
        assertEquals(40, trimmed.count { it.mode == AssistantMode.CHAT })
        assertTrue(trimmed.any { it.id == "w44" })
        assertFalse(trimmed.any { it.id == "w0" })
        assertTrue(trimmed.any { it.id == "c44" })
        assertFalse(trimmed.any { it.id == "c0" })
        assertEquals(trimmed, trimmed.sortedByDescending { it.updatedAt })
    }

    // ---------- 记忆统计与摘要 ----------

    @Test
    fun memoryStats_countsOnlyRememberedChatAndFinishedWorkTasks() {
        val chat = Conversation(
            id = "chat",
            mode = AssistantMode.CHAT,
            messages = listOf(
                ChatMessage(id = "u1", role = MessageRole.USER, content = "你好", status = MessageStatus.DONE),
                ChatMessage(id = "a1", role = MessageRole.ASSISTANT, content = "嗨", status = MessageStatus.DONE),
                ChatMessage(id = "a2", role = MessageRole.ASSISTANT, content = "生成失败", status = MessageStatus.ERROR),
                ChatMessage(id = "a3", role = MessageRole.ASSISTANT, content = "", status = MessageStatus.RUNNING)
            )
        )
        val errorOnlyChat = Conversation(
            id = "chat-error",
            mode = AssistantMode.CHAT,
            messages = listOf(
                ChatMessage(role = MessageRole.USER, content = "在吗", status = MessageStatus.DONE),
                ChatMessage(role = MessageRole.ASSISTANT, content = "网络错误", status = MessageStatus.ERROR)
            )
        )
        val work = Conversation(
            id = "work",
            mode = AssistantMode.WORK,
            messages = listOf(
                ChatMessage(role = MessageRole.USER, content = "帮我看看常用应用", status = MessageStatus.DONE),
                ChatMessage(
                    id = "wa1",
                    role = MessageRole.ASSISTANT,
                    content = "你常用微信和相机",
                    status = MessageStatus.DONE,
                    steps = listOf(step(1, "看到桌面有微信"), step(2, "打开应用列表"))
                ),
                ChatMessage(
                    role = MessageRole.ASSISTANT,
                    status = MessageStatus.RUNNING,
                    steps = listOf(step(1, "还在跑"))
                )
            )
        )
        val stats = MemoryDigestBuilder.computeStats(listOf(chat, errorOnlyChat, work))
        assertEquals(1, stats.chatConversations)
        assertEquals(2, stats.chatMessages)
        assertEquals(1, stats.workConversations)
        assertEquals(1, stats.workTasks)
        assertEquals(2, stats.workSteps)
        assertTrue(stats.hasAnyRecord)
        assertTrue(stats.compact().contains("1 段对话"))
        assertTrue(stats.compact().contains("1 次操控记录"))
        assertTrue(stats.compact().contains("2 个操作观察"))

        val empty = MemoryDigestBuilder.computeStats(listOf(errorOnlyChat))
        assertFalse(empty.hasAnyRecord)
    }

    @Test
    fun memoryDigest_combinesWorkObservationsAndChatExcerpts() {
        val work = sampleWorkConversation()
        val chat = sampleChatConversation()
        val digest = MemoryDigestBuilder.buildDigest(listOf(work, chat))
        assertTrue(digest.contains("手机操控记录"))
        assertTrue(digest.contains("整理手机桌面"))
        assertTrue(digest.contains("看看我最近在用哪些应用"))
        assertTrue(digest.contains("你最近常用微信和相机"))
        assertTrue(digest.contains("看到桌面有微信"))
        assertTrue(digest.contains("历史对话摘录"))
        assertTrue(digest.contains("聊聊科幻电影"))
        assertTrue(digest.contains("我喜欢科幻电影"))
        assertTrue(digest.contains("记下了，你喜欢科幻片"))

        val withoutCurrentChat = MemoryDigestBuilder.buildDigest(listOf(work, chat), excludeConversationId = chat.id)
        assertFalse(withoutCurrentChat.contains("我喜欢科幻电影"))
        assertTrue(withoutCurrentChat.contains("你最近常用微信和相机"))

        val withoutLinkedWork = MemoryDigestBuilder.buildDigest(
            listOf(work, chat),
            excludeConversationId = chat.id,
            excludeWorkConversationId = work.id
        )
        assertFalse(withoutLinkedWork.contains("整理手机桌面"))
        assertFalse(withoutLinkedWork.contains("你最近常用微信和相机"))
    }

    @Test
    fun memoryDigest_emptyAndBudgetCapped() {
        val empty = MemoryDigestBuilder.buildDigest(emptyList())
        assertTrue(empty.contains("还没有历史对话或手机操控记录"))

        val longWork = sampleWorkConversation().copy(
            title = "很长的任务",
            messages = listOf(
                ChatMessage(role = MessageRole.USER, content = "帮我整理".repeat(100), status = MessageStatus.DONE),
                ChatMessage(
                    role = MessageRole.ASSISTANT,
                    content = "结果很长。".repeat(500),
                    status = MessageStatus.DONE,
                    steps = (1..20).map { i -> step(i, "观察内容".repeat(20), result = "反馈".repeat(20)) }
                )
            )
        )
        val longChat = Conversation(
            id = "chat-long",
            title = "很长的对话",
            mode = AssistantMode.CHAT,
            updatedAt = 5_000L,
            messages = (1..14).map { i ->
                ChatMessage(
                    role = if (i % 2 == 0) MessageRole.ASSISTANT else MessageRole.USER,
                    content = "这是一段很长的聊天记录。".repeat(60),
                    status = MessageStatus.DONE,
                    createdAt = i.toLong()
                )
            }
        )
        val budget = 2_000
        val digest = MemoryDigestBuilder.buildDigest(listOf(longWork, longChat), maxChars = budget)
        assertTrue(digest.length <= budget + 64)
        assertTrue(digest.contains("手机操控记录"))
        assertTrue(digest.length > 500)
    }

    @Test
    fun workContext_usesFocusedTaskAndFallsBackToLatest() {
        val work = sampleWorkConversation()
        val context = MemoryDigestBuilder.buildWorkContext(work, "wa1")
        assertNotNull(context)
        assertTrue(context!!.contains("本次正在讨论的工作记录"))
        assertTrue(context.contains("整理手机桌面"))
        assertTrue(context.contains("看看我最近在用哪些应用"))
        assertTrue(context.contains("你最近常用微信和相机"))
        assertTrue(context.contains("判断：看到桌面有微信"))
        assertTrue(context.contains("动作：打开应用列表"))
        assertTrue(context.contains("状态：已完成"))
        assertTrue(context.contains("不要假装自己现在还能看到手机画面"))

        val fallback = MemoryDigestBuilder.buildWorkContext(work, "missing-id")
        assertNotNull(fallback)
        assertTrue(fallback!!.contains("你最近常用微信和相机"))

        val chatOnly = sampleChatConversation()
        assertNull(MemoryDigestBuilder.buildWorkContext(chatOnly))
    }

    // ---------- 对话提示词 ----------

    @Test
    fun chatSystemPrompt_keepsModesSeparateAndAddsReportAddendumOnlyForReport() {
        val assets = listOf(
            AssetItem(id = "a1", name = "我的简历", category = "个人", kind = AssetKind.TEXT, content = "擅长 Android 开发"),
            AssetItem(id = "a2", name = "橘猫照片", category = "生活", kind = AssetKind.IMAGE, content = "一只橘猫", imagePath = "/tmp/cat.jpg")
        )
        val normal = ChatPromptBuilder.buildSystemPrompt(
            assets = assets,
            memoryDigest = "【长期记忆】测试记忆",
            linkedWorkContext = "【本次正在讨论的工作记录】测试任务",
            reportMode = false
        )
        assertTrue(normal.contains("对话模式"))
        assertTrue(normal.contains("不能操控手机"))
        assertTrue(normal.contains("测试记忆"))
        assertTrue(normal.contains("测试任务"))
        assertTrue(normal.contains("个人资源库目录"))
        assertTrue(normal.contains("我的简历"))
        assertTrue(normal.contains("橘猫照片"))
        assertFalse(normal.contains("本次特别任务：个人观察报告"))
        assertTrue(normal.contains("不要输出 JSON"))

        val report = ChatPromptBuilder.buildSystemPrompt(
            assets = emptyList(),
            memoryDigest = "【长期记忆】测试记忆",
            linkedWorkContext = null,
            reportMode = true
        )
        assertTrue(report.contains("本次特别任务：个人观察报告"))
        assertTrue(report.contains("总体印象"))
        assertTrue(report.contains("观察依据与边界"))
        assertTrue(report.contains("不要做医学 / 心理诊断"))
        assertFalse(report.contains("个人资源库目录"))
    }

    @Test
    fun chatMessages_includeHistoryMemoryAndCurrentImagesButSkipFailedOrRunning() {
        val work = sampleWorkConversation()
        val otherChat = sampleChatConversation()
        val current = Conversation(
            id = "current-chat",
            title = "继续聊",
            mode = AssistantMode.CHAT,
            linkedWorkConversationId = work.id,
            linkedWorkMessageId = "wa1",
            messages = listOf(
                ChatMessage(
                    id = "old-user",
                    role = MessageRole.USER,
                    content = "我之前发过一张桌面截图",
                    status = MessageStatus.DONE,
                    attachments = listOf(AttachmentRef("desktop.jpg", "/tmp/desktop.jpg")),
                    referencedAssets = listOf(AssetReference("a1", "我的简历")),
                    createdAt = 1L
                ),
                ChatMessage(
                    id = "old-assistant",
                    role = MessageRole.ASSISTANT,
                    content = "我记得，我们聊过桌面整理。",
                    status = MessageStatus.DONE,
                    createdAt = 2L
                ),
                ChatMessage(
                    id = "failed-assistant",
                    role = MessageRole.ASSISTANT,
                    content = "生成失败：HTTP 500",
                    status = MessageStatus.ERROR,
                    createdAt = 3L
                ),
                ChatMessage(
                    id = "stopped-assistant",
                    role = MessageRole.ASSISTANT,
                    content = "已停止生成。",
                    status = MessageStatus.STOPPED,
                    createdAt = 4L
                ),
                ChatMessage(
                    id = "current-user",
                    role = MessageRole.USER,
                    content = "原始问题",
                    status = MessageStatus.DONE,
                    createdAt = 5L
                ),
                ChatMessage(
                    id = "running-assistant",
                    role = MessageRole.ASSISTANT,
                    content = "",
                    status = MessageStatus.RUNNING,
                    createdAt = 6L
                )
            )
        )
        val image = LlmImage(base64 = "BASE64DATA", mimeType = "image/jpeg", label = "猫.jpg")
        val messages = ChatPromptBuilder.buildMessages(
            conversation = current,
            allConversations = listOf(work, otherChat, current),
            assets = listOf(AssetItem(id = "a1", name = "我的简历", content = "简历正文")),
            currentUserMessageId = "current-user",
            currentUserText = "本轮覆盖内容：帮我看看这张图",
            currentImages = listOf(image),
            reportMode = false
        )

        assertEquals(4, messages.size)
        assertEquals("system", messages.first().role)
        assertTrue(messages.first().content.contains("本次正在讨论的工作记录"))
        assertTrue(messages.first().content.contains("你最近常用微信和相机"))
        assertTrue(messages.first().content.contains("我喜欢科幻电影"))
        assertFalse(messages.first().content.contains("我之前发过一张桌面截图"))
        assertTrue(messages.first().content.contains("我的简历"))

        assertEquals("user", messages[1].role)
        assertTrue(messages[1].content.contains("desktop.jpg"))
        assertTrue(messages[1].content.contains("@我的简历"))
        assertTrue(messages[1].content.contains("桌面截图"))
        assertEquals("assistant", messages[2].role)
        assertEquals("我记得，我们聊过桌面整理。", messages[2].content)

        val last = messages.last()
        assertEquals("user", last.role)
        assertEquals("本轮覆盖内容：帮我看看这张图", last.content)
        assertEquals(1, last.images.size)
        assertEquals("BASE64DATA", last.images.single().base64)
        assertTrue(messages.none { it.content.contains("生成失败：HTTP 500") || it.content.contains("已停止生成。") })
    }

    @Test
    fun chatMessages_reportModeIncludesFullMemoryAndReportInstruction() {
        val work = sampleWorkConversation()
        val chat = sampleChatConversation()
        val reportConversation = Conversation(
            id = "report",
            title = "个人观察报告 · 12-20 15:00",
            mode = AssistantMode.CHAT,
            messages = listOf(
                ChatMessage(id = "ru", role = MessageRole.USER, content = ChatPromptBuilder.REPORT_REQUEST_TEXT, status = MessageStatus.DONE, createdAt = 1L),
                ChatMessage(id = "ra", role = MessageRole.ASSISTANT, status = MessageStatus.RUNNING, createdAt = 2L)
            )
        )
        val messages = ChatPromptBuilder.buildMessages(
            conversation = reportConversation,
            allConversations = listOf(work, chat, reportConversation),
            assets = emptyList(),
            currentUserMessageId = "ru",
            currentUserText = ChatPromptBuilder.REPORT_REQUEST_TEXT,
            currentImages = emptyList(),
            reportMode = true
        )
        assertEquals(2, messages.size)
        val system = messages.first().content
        assertTrue(system.contains("本次特别任务：个人观察报告"))
        assertTrue(system.contains("整理手机桌面"))
        assertTrue(system.contains("我喜欢科幻电影"))
        assertTrue(system.contains("手机操控记录"))
        assertFalse(system.contains("个人观察报告 · 12-20 15:00"))
        assertEquals("user", messages.last().role)
        assertEquals(ChatPromptBuilder.REPORT_REQUEST_TEXT, messages.last().content)
        assertEquals("user", messages.last().role)
    }

    @Test
    fun chatCurrentUserContent_expandsReferencesAttachmentsAndMissingNames() {
        val assets = listOf(
            AssetItem(id = "a1", name = "旅行清单", category = "生活", kind = AssetKind.TEXT, content = "护照、充电器、转换插头"),
            AssetItem(id = "a2", name = "橘猫", category = "宠物", kind = AssetKind.IMAGE, content = "一只趴着的橘猫", imagePath = "/tmp/cat.jpg")
        )
        val content = ChatPromptBuilder.buildCurrentUserContent(
            userText = "参考 @旅行清单 和 @橘猫，再看看 photo.jpg 和 missing.png",
            assets = assets,
            attachments = listOf(AttachmentRef("photo.jpg", "/tmp/photo.jpg")),
            referencedAssets = listOf(
                AssetReference("a1", "旅行清单"),
                AssetReference("a2", "橘猫")
            ),
            missingImageNames = listOf("missing.png")
        )
        assertTrue(content.startsWith("参考 @旅行清单 和 @橘猫"))
        assertTrue(content.contains("【引用资源：@旅行清单 · 分类：生活】"))
        assertTrue(content.contains("护照、充电器、转换插头"))
        assertTrue(content.contains("【引用图片资源：@橘猫】"))
        assertTrue(content.contains("一只趴着的橘猫"))
        assertTrue(content.contains("本轮附带图片（共 1 张"))
        assertTrue(content.contains("photo.jpg"))
        assertTrue(content.contains("missing.png"))
        assertTrue(content.contains("不要假装已经看到"))

        val fallback = ChatPromptBuilder.buildCurrentUserContent(
            userText = "   ",
            assets = emptyList(),
            attachments = listOf(AttachmentRef("only.jpg", "/tmp/only.jpg")),
            referencedAssets = emptyList()
        )
        assertTrue(fallback.contains("本轮附带图片"))
        assertFalse(fallback.isBlank())
    }

    @Test
    fun workChatOpening_describesStatusAndHistoryAndInvitesFeedback() {
        val work = sampleWorkConversation()
        val opening = ChatPromptBuilder.buildWorkChatOpening(work, "wa1")
        assertTrue(opening.contains("整理手机桌面"))
        assertTrue(opening.contains("已经完成"))
        assertTrue(opening.contains("你最近常用微信和相机"))
        assertTrue(opening.contains("对话模式"))
        assertTrue(opening.contains("想聊聊这次任务"))

        val failedWork = Conversation(
            id = "work-failed",
            title = "发送长消息",
            mode = AssistantMode.WORK,
            messages = listOf(
                ChatMessage(role = MessageRole.USER, content = "发消息", status = MessageStatus.DONE),
                ChatMessage(id = "f1", role = MessageRole.ASSISTANT, content = "没有找到输入框", status = MessageStatus.ERROR)
            )
        )
        val failedOpening = ChatPromptBuilder.buildWorkChatOpening(failedWork, "f1")
        assertTrue(failedOpening.contains("没有顺利完成"))
        assertTrue(failedOpening.contains("没有找到输入框"))
        assertFalse(failedOpening.contains("已经完成"))
    }

    private fun step(
        index: Int,
        thought: String,
        success: Boolean = true,
        result: String = "成功"
    ) = AgentStep(
        index = index,
        thought = thought,
        actionType = "tap",
        actionSummary = if (index == 2) "打开应用列表" else "点击屏幕",
        result = result,
        success = success,
        timestamp = index.toLong()
    )

    private fun sampleWorkConversation() = Conversation(
        id = "work-1",
        title = "整理手机桌面",
        mode = AssistantMode.WORK,
        createdAt = 1_000L,
        updatedAt = 2_000L,
        messages = listOf(
            ChatMessage(
                id = "wu1",
                role = MessageRole.USER,
                content = "看看我最近在用哪些应用",
                status = MessageStatus.DONE,
                createdAt = 1_010L
            ),
            ChatMessage(
                id = "wa1",
                role = MessageRole.ASSISTANT,
                content = "你最近常用微信和相机，桌面还有备忘录和地图。",
                status = MessageStatus.DONE,
                steps = listOf(
                    step(1, "看到桌面有微信"),
                    step(2, "打开应用列表")
                ),
                meta = "接口自动切换提醒",
                createdAt = 1_020L
            )
        )
    )

    private fun sampleChatConversation() = Conversation(
        id = "chat-1",
        title = "聊聊科幻电影",
        mode = AssistantMode.CHAT,
        createdAt = 3_000L,
        updatedAt = 4_000L,
        messages = listOf(
            ChatMessage(
                id = "cu1",
                role = MessageRole.USER,
                content = "我喜欢科幻电影，尤其是太空题材",
                status = MessageStatus.DONE,
                createdAt = 3_010L
            ),
            ChatMessage(
                id = "ca1",
                role = MessageRole.ASSISTANT,
                content = "记下了，你喜欢科幻片里的太空题材。",
                status = MessageStatus.DONE,
                createdAt = 3_020L
            )
        )
    )
}