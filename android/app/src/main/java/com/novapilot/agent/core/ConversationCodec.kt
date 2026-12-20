package com.novapilot.agent.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

object ConversationCodec {
    fun encodeConversations(conversations: List<Conversation>): String {
        val array = JSONArray()
        conversations.forEach { array.put(encodeConversation(it)) }
        return array.toString()
    }

    fun encodeConversation(conversation: Conversation): JSONObject {
        val obj = JSONObject()
        obj.put("id", conversation.id)
        obj.put("title", conversation.title)
        obj.put("mode", conversation.mode.name)
        conversation.linkedWorkConversationId?.takeIf { it.isNotBlank() }?.let {
            obj.put("linkedWorkConversationId", it)
        }
        conversation.linkedWorkMessageId?.takeIf { it.isNotBlank() }?.let {
            obj.put("linkedWorkMessageId", it)
        }
        obj.put("createdAt", conversation.createdAt)
        obj.put("updatedAt", conversation.updatedAt)
        val messages = JSONArray()
        conversation.messages.forEach { messages.put(encodeMessage(it)) }
        obj.put("messages", messages)
        return obj
    }

    private fun encodeMessage(message: ChatMessage): JSONObject {
        val obj = JSONObject()
        obj.put("id", message.id)
        obj.put("role", if (message.role == MessageRole.USER) "user" else "assistant")
        obj.put("content", message.content)
        obj.put("status", message.status.name)
        obj.put("isContinuation", message.isContinuation)
        if (message.meta != null) obj.put("meta", message.meta) else obj.put("meta", JSONObject.NULL)
        obj.put("createdAt", message.createdAt)
        if (message.attachments.isNotEmpty()) {
            val attachments = JSONArray()
            message.attachments.forEach { ref ->
                attachments.put(
                    JSONObject()
                        .put("fileName", ref.fileName)
                        .put("localPath", ref.localPath)
                        .put("mimeType", ref.mimeType)
                        .put("source", ref.source)
                )
            }
            obj.put("attachments", attachments)
        }
        if (message.referencedAssets.isNotEmpty()) {
            val refs = JSONArray()
            message.referencedAssets.forEach { ref ->
                refs.put(
                    JSONObject()
                        .put("id", ref.id)
                        .put("name", ref.name)
                        .put("kind", ref.kind.name)
                )
            }
            obj.put("referencedAssets", refs)
        }
        val steps = JSONArray()
        message.steps.forEach { steps.put(encodeStep(it)) }
        obj.put("steps", steps)
        message.usage?.takeIf { !it.isEmpty }?.let { usage ->
            obj.put(
                "usage",
                JSONObject()
                    .put("promptTokens", usage.promptTokens)
                    .put("completionTokens", usage.completionTokens)
                    .put("totalTokens", usage.totalTokens)
                    .put("apiCalls", usage.apiCalls)
                    .put("elapsedMs", usage.elapsedMs)
            )
        }
        return obj
    }

    private fun encodeStep(step: AgentStep): JSONObject {
        val obj = JSONObject()
        obj.put("index", step.index)
        obj.put("thought", step.thought)
        obj.put("actionType", step.actionType)
        obj.put("actionSummary", step.actionSummary)
        obj.put("result", step.result)
        obj.put("success", step.success)
        obj.put("risky", step.risky)
        obj.put("timestamp", step.timestamp)
        return obj
    }

    fun decodeConversations(json: String?): List<Conversation> {
        if (json.isNullOrBlank()) return emptyList()
        val array = try {
            JSONArray(json)
        } catch (_: JSONException) {
            return emptyList()
        }
        val result = ArrayList<Conversation>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            decodeConversation(obj)?.let { result.add(it) }
        }
        return result
    }

    fun decodeConversation(obj: JSONObject): Conversation? {
        val id = obj.strOrNull("id")?.trim().orEmpty()
        if (id.isEmpty()) return null
        val created = obj.optLong("createdAt", 0L).takeIf { it > 0 } ?: System.currentTimeMillis()
        val updated = obj.optLong("updatedAt", created).takeIf { it > 0 } ?: created
        val messages = ArrayList<ChatMessage>()
        val msgArray = obj.optJSONArray("messages")
        if (msgArray != null) {
            for (i in 0 until msgArray.length()) {
                val m = msgArray.optJSONObject(i) ?: continue
                decodeMessage(m)?.let { messages.add(it) }
            }
        }
        val mode = runCatching {
            AssistantMode.valueOf(obj.strOrNull("mode")?.uppercase().orEmpty())
        }.getOrDefault(AssistantMode.WORK)
        return Conversation(
            id = id,
            title = obj.strOrNull("title")?.take(80).orEmpty(),
            mode = mode,
            linkedWorkConversationId = obj.strOrNull("linkedWorkConversationId")?.trim()?.takeIf { it.isNotEmpty() },
            linkedWorkMessageId = obj.strOrNull("linkedWorkMessageId")?.trim()?.takeIf { it.isNotEmpty() },
            createdAt = created,
            updatedAt = updated,
            messages = messages
        )
    }

    private fun decodeMessage(obj: JSONObject): ChatMessage? {
        val id = obj.strOrNull("id")?.trim().orEmpty()
        if (id.isEmpty()) return null
        val role = when (obj.strOrNull("role")?.lowercase()) {
            "user" -> MessageRole.USER
            "assistant" -> MessageRole.ASSISTANT
            else -> return null
        }
        val status = runCatching {
            MessageStatus.valueOf(obj.strOrNull("status")?.uppercase().orEmpty())
        }.getOrDefault(MessageStatus.DONE)
        val steps = ArrayList<AgentStep>()
        val stepArray = obj.optJSONArray("steps")
        if (stepArray != null) {
            for (i in 0 until stepArray.length()) {
                val s = stepArray.optJSONObject(i) ?: continue
                steps.add(
                    AgentStep(
                        index = s.optInt("index", i + 1),
                        thought = s.strOrNull("thought").orEmpty(),
                        actionType = s.strOrNull("actionType").orEmpty(),
                        actionSummary = s.strOrNull("actionSummary").orEmpty(),
                        result = s.strOrNull("result").orEmpty(),
                        success = s.optBoolean("success", false),
                        risky = s.optBoolean("risky", false),
                        timestamp = s.optLong("timestamp", 0L)
                    )
                )
            }
        }
        val attachments = ArrayList<AttachmentRef>()
        obj.optJSONArray("attachments")?.let { arr ->
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val fileName = item.strOrNull("fileName")?.take(ImageSupport.MAX_IMAGE_NAME_CHARS)?.trim().orEmpty()
                val localPath = item.strOrNull("localPath")?.trim().orEmpty()
                if (localPath.isEmpty()) continue
                attachments.add(
                    AttachmentRef(
                        fileName = fileName.ifBlank { localPath.substringAfterLast('/').substringAfterLast('\\') },
                        localPath = localPath,
                        mimeType = item.strOrNull("mimeType")?.trim().orEmpty().ifBlank { "image/jpeg" },
                        source = item.strOrNull("source")?.trim().orEmpty().ifBlank { "user" }
                    )
                )
            }
        }
        val referencedAssets = ArrayList<AssetReference>()
        obj.optJSONArray("referencedAssets")?.let { arr ->
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val name = item.strOrNull("name")?.trim().orEmpty()
                val assetId = item.strOrNull("id")?.trim().orEmpty()
                if (assetId.isEmpty() && name.isEmpty()) continue
                val kind = runCatching {
                    AssetKind.valueOf(item.strOrNull("kind")?.uppercase().orEmpty())
                }.getOrDefault(AssetKind.TEXT)
                referencedAssets.add(AssetReference(id = assetId, name = name, kind = kind))
            }
        }
        val usage = obj.optJSONObject("usage")?.let { u ->
            TaskUsage(
                promptTokens = u.optLong("promptTokens", 0L).coerceAtLeast(0L),
                completionTokens = u.optLong("completionTokens", 0L).coerceAtLeast(0L),
                totalTokens = u.optLong("totalTokens", 0L).coerceAtLeast(0L),
                apiCalls = u.optInt("apiCalls", 0).coerceAtLeast(0),
                elapsedMs = u.optLong("elapsedMs", 0L).coerceAtLeast(0L)
            ).takeIf { !it.isEmpty }
        }
        return ChatMessage(
            id = id,
            role = role,
            content = obj.strOrNull("content").orEmpty(),
            steps = steps,
            status = status,
            isContinuation = obj.optBoolean("isContinuation", false),
            meta = obj.strOrNull("meta"),
            attachments = attachments,
            referencedAssets = referencedAssets,
            usage = usage,
            createdAt = obj.optLong("createdAt", 0L)
        )
    }

    private fun JSONObject.strOrNull(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return when (val value = opt(key)) {
            is String -> value
            is Number, is Boolean -> value.toString()
            else -> null
        }
    }
}