package com.novapilot.agent

import com.novapilot.agent.core.AgentStep
import com.novapilot.agent.core.ApiMessage
import com.novapilot.agent.core.AssetItem
import com.novapilot.agent.core.AssetKind
import com.novapilot.agent.core.AssetReference
import com.novapilot.agent.core.AttachmentRef
import com.novapilot.agent.core.ChatMessage
import com.novapilot.agent.core.Conversation
import com.novapilot.agent.core.ConversationCodec
import com.novapilot.agent.core.IntBounds
import com.novapilot.agent.core.LlmImage
import com.novapilot.agent.core.MessageRole
import com.novapilot.agent.core.MessageStatus
import com.novapilot.agent.core.PromptBuilder
import com.novapilot.agent.core.ScreenElement
import com.novapilot.agent.core.ScreenObservation
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptAndCodecV15Test {

    private val textAsset = AssetItem(
        id = "a-text",
        name = "周报模板",
        category = "工作",
        kind = AssetKind.TEXT,
        content = "本周完成：登录模块\n下周计划：支付模块",
        imagePath = "",
        createdAt = 100L,
        updatedAt = 200L
    )

    private val imageAsset = AssetItem(
        id = "a-image",
        name = "设计稿",
        category = "界面",
        kind = AssetKind.IMAGE,
        content = "首页按钮在右下角",
        imagePath = "/tmp/design.png",
        createdAt = 100L,
        updatedAt = 200L
    )

    private val observation = ScreenObservation(
        width = 1080,
        height = 2400,
        packageName = "com.example",
        appLabel = "示例",
        elements = listOf(
            ScreenElement(
                index = 1,
                text = "确定",
                bounds = IntBounds(0, 0, 200, 100),
                clickable = true
            )
        )
    )

    @Test
    fun buildSystemPrompt_appendsAssetCatalogOnlyWhenAssetsExist() {
        assertEquals(PromptBuilder.SYSTEM_PROMPT, PromptBuilder.buildSystemPrompt(emptyList()))
        // 名称为空的脏数据不应触发目录追加
        assertEquals(
            PromptBuilder.SYSTEM_PROMPT,
            PromptBuilder.buildSystemPrompt(listOf(AssetItem(name = "   ")))
        )
        val withAssets = PromptBuilder.buildSystemPrompt(listOf(textAsset, imageAsset))
        assertTrue(withAssets.startsWith(PromptBuilder.SYSTEM_PROMPT))
        assertTrue(withAssets.contains("【个人资源库目录（共 2 项）】"))
        assertTrue(withAssets.contains("「周报模板」· 文本 · 分类：工作"))
        assertTrue(withAssets.contains("「设计稿」· 图片 · 分类：界面 · 图片 · 首页按钮在右下角"))
        assertTrue(withAssets.contains("use_asset"))
    }

    @Test
    fun buildCurrentUserPrompt_includesToolFeedbackAndKeepsJsonEnding() {
        val prompt = PromptBuilder.buildCurrentUserPrompt(
            task = "处理图片",
            observation = observation,
            stepLog = listOf("步骤1：思考规划 → 成功：计划已记录"),
            feedback = "【use_asset：@周报模板】\n本周完成：登录模块"
        )
        assertTrue(prompt.startsWith("【用户任务】\n处理图片"))
        assertTrue(prompt.contains("【已执行步骤】\n步骤1：思考规划 → 成功：计划已记录"))
        assertTrue(prompt.contains("【上一步工具反馈】\n【use_asset：@周报模板】\n本周完成：登录模块"))
        assertTrue(prompt.contains("【最新屏幕观察】"))
        assertTrue(prompt.endsWith("请根据最新屏幕决定下一步，只输出一个 JSON 对象。"))
    }

    @Test
    fun buildApiMessages_keepsSystemFirstTrimsHistoryAndCapsImages() {
        val history = (0 until 13).map { i ->
            ApiMessage(role = if (i % 2 == 0) "user" else "assistant", content = "历史$i")
        } + ApiMessage(role = "system", content = "旧的系统提示不应进入历史") + ApiMessage(
            role = "user",
            content = "字".repeat(2000)
        )
        // 追加一条超长消息后共 15 条：取最近 12 条中的 1500 字符截断为 1200
        val images = (0 until 5).map { i -> LlmImage(base64 = "IMG$i", mimeType = "image/png", label = "p$i.png") }
        val messages = PromptBuilder.buildApiMessages(
            history = history,
            currentPrompt = "当前提示",
            imageBase64 = "SHOT",
            images = images,
            assets = listOf(textAsset)
        )
        assertEquals("system", messages.first().role)
        assertTrue(messages.first().content.contains("【个人资源库目录（共 1 项）】"))
        assertEquals("当前提示", messages.last().content)
        assertEquals("SHOT", messages.last().imageBase64)
        assertEquals(4, messages.last().images.size)
        assertEquals(listOf("IMG0", "IMG1", "IMG2", "IMG3"), messages.last().images.map { it.base64 })
        // system + 12 条历史 + 当前 user
        assertEquals(14, messages.size)
        assertEquals("历史2", messages[1].content)
        assertEquals(1200, messages[12].content.length)
        assertTrue(messages.none { it.content.contains("旧的系统提示") })
    }

    @Test
    fun historyFromMessages_expandsReferencedAssetsAndAttachmentNotes() {
        val messages = listOf(
            ChatMessage(
                id = "m1",
                role = MessageRole.USER,
                content = "请参考模板和图片",
                status = MessageStatus.DONE,
                attachments = listOf(
                    AttachmentRef(fileName = "页面.png", localPath = "/tmp/页面.png", mimeType = "image/png", source = "user")
                ),
                referencedAssets = listOf(
                    AssetReference(id = textAsset.id, name = textAsset.name, kind = AssetKind.TEXT),
                    AssetReference(id = imageAsset.id, name = imageAsset.name, kind = AssetKind.IMAGE),
                    AssetReference(id = "gone", name = "已删除资源", kind = AssetKind.TEXT)
                )
            ),
            ChatMessage(
                id = "m2",
                role = MessageRole.ASSISTANT,
                content = "",
                status = MessageStatus.RUNNING
            ),
            ChatMessage(
                id = "m3",
                role = MessageRole.USER,
                content = "只有附件也算有效历史",
                status = MessageStatus.DONE,
                attachments = listOf(
                    AttachmentRef(fileName = "a.jpg", localPath = "/tmp/a.jpg", mimeType = "image/jpeg", source = "auto_ref")
                )
            ),
            ChatMessage(
                id = "m4",
                role = MessageRole.ASSISTANT,
                content = "已处理完成",
                status = MessageStatus.DONE,
                steps = listOf(
                    AgentStep(
                        index = 1,
                        thought = "搜索",
                        actionType = "web_search",
                        actionSummary = "联网搜索「测试」",
                        result = "联网搜索完成",
                        success = true
                    )
                )
            )
        )
        val history = PromptBuilder.historyFromMessages(messages, listOf(textAsset, imageAsset))
        assertEquals(3, history.size)

        val first = history[0].content
        assertTrue(first.contains("请参考模板和图片"))
        assertTrue(first.contains("[附带 1 张图片：页面.png]"))
        assertTrue(first.contains("【引用资源：@周报模板 · 分类：工作】\n本周完成：登录模块"))
        assertTrue(first.contains("【引用图片资源：@设计稿】（图片将在本轮附带，说明：首页按钮在右下角）"))
        assertTrue(first.contains("【引用资源：@已删除资源】（该资源已不存在或已删除）"))
        assertTrue(first.length <= 1000)

        assertTrue(history[1].content.contains("[附带 1 张图片：a.jpg]"))
        assertTrue(history[2].content.contains("[此前步骤摘要] #1 联网搜索「测试」→成功"))
    }

    @Test
    fun historyFromMessages_withoutAssetsArgument_stillMarksMissingReference() {
        val msg = ChatMessage(
            role = MessageRole.USER,
            content = "使用 @没有加载的资源",
            referencedAssets = listOf(AssetReference("x", "没有加载的资源", AssetKind.TEXT))
        )
        val history = PromptBuilder.historyFromMessages(listOf(msg))
        assertEquals(1, history.size)
        assertTrue(history[0].content.contains("该资源已不存在或已删除"))
    }

    @Test
    fun buildTaskText_combinesUserTextAssetsAttachmentsAndMissingNames() {
        val refs = listOf(
            AttachmentRef("build.png", "/tmp/build.png", "image/png", "auto_ref"),
            AttachmentRef("设计稿.png", "/tmp/ref.png", "image/png", "asset"),
            AttachmentRef("photo.jpg", "/tmp/photo.jpg", "image/jpeg", "user")
        )
        val task = PromptBuilder.buildTaskText(
            userText = "照着模板和图片做",
            assets = listOf(textAsset, imageAsset),
            attachments = refs,
            referencedAssets = listOf(
                AssetReference(textAsset.id, textAsset.name, AssetKind.TEXT),
                AssetReference(imageAsset.id, imageAsset.name, AssetKind.IMAGE)
            ),
            missingImageNames = listOf("missing.png")
        )
        assertTrue(task.startsWith("照着模板和图片做"))
        assertTrue(task.contains("【引用资源：@周报模板 · 分类：工作】\n本周完成：登录模块"))
        assertTrue(task.contains("【引用图片资源：@设计稿】"))
        assertTrue(task.contains("【本轮附带图片（共 3 张，已随消息发送）】"))
        assertTrue(task.contains("1. build.png（由文字中的图片名自动识别）"))
        assertTrue(task.contains("2. 设计稿.png（来自个人资源库图片）"))
        assertTrue(task.contains("3. photo.jpg（用户选择发送）"))
        assertTrue(task.contains("【文字中提到但未在本地找到的图片名】missing.png"))
        assertTrue(task.contains("不要假装已看到图片"))

        assertEquals(
            "请查看并处理我附带的图片。",
            PromptBuilder.buildTaskText("", emptyList(), emptyList(), emptyList())
        )
        // 未引用的资源不应被展开
        val noRefs = PromptBuilder.buildTaskText("普通任务", listOf(textAsset), emptyList(), emptyList())
        assertEquals("普通任务", noRefs)
    }

    @Test
    fun conversationCodec_roundTripsAttachmentsAndReferencedAssets() {
        val conversation = Conversation(
            id = "conv-v15",
            title = "图片与资源引用",
            createdAt = 1000L,
            updatedAt = 2000L,
            messages = listOf(
                ChatMessage(
                    id = "u1",
                    role = MessageRole.USER,
                    content = "参考 @周报模板 处理图片",
                    status = MessageStatus.DONE,
                    attachments = listOf(
                        AttachmentRef(
                            fileName = "页面.png",
                            localPath = "/data/user/0/com.novapilot.agent/files/attachments/att_1.png",
                            mimeType = "image/png",
                            source = "user"
                        ),
                        AttachmentRef(
                            fileName = "auto.jpg",
                            localPath = "/data/files/attachments/att_2.jpg",
                            mimeType = "image/jpeg",
                            source = "auto_ref"
                        )
                    ),
                    referencedAssets = listOf(
                        AssetReference(id = "a-text", name = "周报模板", kind = AssetKind.TEXT),
                        AssetReference(id = "a-image", name = "设计稿", kind = AssetKind.IMAGE)
                    ),
                    createdAt = 1500L
                ),
                ChatMessage(
                    id = "a1",
                    role = MessageRole.ASSISTANT,
                    content = "完成",
                    status = MessageStatus.DONE,
                    createdAt = 1600L
                )
            )
        )
        val json = ConversationCodec.encodeConversations(listOf(conversation))
        val decoded = ConversationCodec.decodeConversations(json)
        assertEquals(listOf(conversation), decoded)
    }

    @Test
    fun conversationCodec_decodesLegacyMessagesAndFiltersInvalidAttachments() {
        val raw = JSONObject()
            .put("id", "legacy")
            .put("title", "旧会话")
            .put("messages", org.json.JSONArray()
                .put(JSONObject().put("id", "m1").put("role", "user").put("content", "旧消息").put("status", "DONE"))
                .put(
                    JSONObject()
                        .put("id", "m2")
                        .put("role", "user")
                        .put("content", "新消息")
                        .put("status", "DONE")
                        .put(
                            "attachments",
                            org.json.JSONArray()
                                .put(JSONObject().put("fileName", "bad.png")) // 缺 localPath 跳过
                                .put(
                                    JSONObject()
                                        .put("localPath", "C:/tmp/no-name.jpg")
                                        .put("mimeType", "")
                                        .put("source", "")
                                )
                        )
                        .put(
                            "referencedAssets",
                            org.json.JSONArray()
                                .put(JSONObject().put("id", "") .put("name", "")) // 无效跳过
                                .put(JSONObject().put("id", "a1").put("name", "模板").put("kind", "BOGUS"))
                        )
                )
            )
            .toString()
        val decoded = ConversationCodec.decodeConversations("[$raw]")
        assertEquals(1, decoded.size)
        val messages = decoded[0].messages
        assertEquals(2, messages.size)
        assertTrue(messages[0].attachments.isEmpty())
        assertTrue(messages[0].referencedAssets.isEmpty())
        assertEquals(1, messages[1].attachments.size)
        assertEquals("no-name.jpg", messages[1].attachments[0].fileName)
        assertEquals("image/jpeg", messages[1].attachments[0].mimeType)
        assertEquals("user", messages[1].attachments[0].source)
        assertEquals(1, messages[1].referencedAssets.size)
        assertEquals(AssetKind.TEXT, messages[1].referencedAssets[0].kind)
        assertFalse(messages[1].referencedAssets[0].name.isEmpty())
    }
}