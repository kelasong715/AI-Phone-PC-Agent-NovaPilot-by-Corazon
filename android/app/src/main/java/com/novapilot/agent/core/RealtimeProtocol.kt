package com.novapilot.agent.core

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

sealed interface RealtimeEvent {
    data class TextDelta(val delta: String) : RealtimeEvent
    data class ResponseDone(val text: String, val usage: TokenUsage) : RealtimeEvent
    data class ServerError(val message: String, val code: String = "") : RealtimeEvent
    data object Ignored : RealtimeEvent
}

/** OpenAI Realtime 类 WebSocket 协议的纯 Kotlin 编解码与地址规范化，方便 JVM 单测。 */
object RealtimeProtocol {
    const val MAX_INPUT_TEXT_CHARS = 28_000
    const val MAX_IMAGES_PER_TURN = 4

    /**
     * 把用户填写的地址规范为 `ws(s)://.../realtime?model=...`：
     * - https/http 自动转 wss/ws；
     * - 只填到 `/v1` 时自动补 `/realtime`；已经包含 `/realtime` 的自定义中转路径保持原样；
     * - 自动补 `model` 查询参数（已有 model 参数时不重复添加）。
     */
    fun buildUrl(baseUrl: String, model: String): String {
        var raw = baseUrl.trim().ifBlank { AppSettings.DEFAULT_REALTIME_BASE_URL }
        raw = when {
            raw.startsWith("https://", ignoreCase = true) -> "wss://" + raw.substring(8)
            raw.startsWith("http://", ignoreCase = true) -> "ws://" + raw.substring(7)
            else -> raw
        }
        val trimmedModel = model.trim().ifBlank { AppSettings.DEFAULT_REALTIME_MODEL }
        val queryIndex = raw.indexOf('?')
        var pathPart = if (queryIndex >= 0) raw.substring(0, queryIndex) else raw
        val existingQuery = if (queryIndex >= 0) raw.substring(queryIndex + 1) else ""
        pathPart = pathPart.trimEnd('/')
        val schemeEnd = pathPart.indexOf("://")
        val pathStart = if (schemeEnd >= 0) {
            val slash = pathPart.indexOf('/', schemeEnd + 3)
            if (slash >= 0) slash else pathPart.length
        } else {
            0
        }
        val path = if (pathStart < pathPart.length) pathPart.substring(pathStart) else ""
        val lowerPath = path.lowercase(Locale.ROOT)
        if (!lowerPath.contains("/realtime")) {
            if (path.isEmpty() || lowerPath.endsWith("/v1")) {
                pathPart += "/realtime"
            }
        }
        val params = ArrayList<String>()
        if (existingQuery.isNotBlank()) {
            existingQuery.split('&').filter { it.isNotBlank() }.forEach { pair ->
                val key = pair.substringBefore('=')
                if (!key.equals("model", ignoreCase = true)) params.add(pair)
            }
        }
        params.add("model=" + URLEncoder.encode(trimmedModel, "UTF-8"))
        return pathPart + "?" + params.joinToString("&")
    }

    /**
     * `gpt-realtime` / `gpt-realtime-mini` 属于 Realtime GA 协议（session.type + output_modalities），
     * `gpt-4o-realtime-preview` 等旧预览模型走 beta 协议（modalities + OpenAI-Beta 请求头）。
     */
    fun usesModernRealtime(model: String): Boolean {
        val lower = model.trim().lowercase(Locale.ROOT)
        return lower.startsWith("gpt-realtime")
    }

    fun buildSessionUpdate(systemPrompt: String, modern: Boolean = false): JSONObject {
        val session = JSONObject()
        if (modern) {
            session
                .put("type", "realtime")
                .put("instructions", systemPrompt.take(60_000))
                .put("output_modalities", JSONArray().put("text"))
        } else {
            session
                .put("modalities", JSONArray().put("text"))
                .put("instructions", systemPrompt.take(60_000))
                .put("turn_detection", JSONObject.NULL)
        }
        return JSONObject()
            .put("type", "session.update")
            .put("session", session)
    }

    /** 将引擎的一轮完整提示（含最新截图）编码成 Realtime 会话中的一个 user message。 */
    fun buildUserItem(text: String, images: List<LlmImage>): JSONObject {
        val parts = JSONArray()
        parts.put(
            JSONObject()
                .put("type", "input_text")
                .put("text", text.take(MAX_INPUT_TEXT_CHARS))
        )
        val all = ArrayList<LlmImage>()
        images.filter { it.base64.isNotBlank() }.forEach { all.add(it) }
        all.take(MAX_IMAGES_PER_TURN).forEach { img ->
            val mime = img.mimeType.trim().ifBlank { "image/jpeg" }
            parts.put(
                JSONObject()
                    .put("type", "input_image")
                    .put("image_url", "data:$mime;base64,${img.base64}")
            )
        }
        val item = JSONObject()
            .put("type", "message")
            .put("role", "user")
            .put("content", parts)
        return JSONObject()
            .put("type", "conversation.item.create")
            .put("item", item)
    }

    fun buildResponseCreate(modern: Boolean = false): JSONObject {
        val response = JSONObject()
        if (modern) {
            response.put("output_modalities", JSONArray().put("text"))
        } else {
            response.put("modalities", JSONArray().put("text"))
        }
        return JSONObject()
            .put("type", "response.create")
            .put("response", response)
    }

    fun buildResponseCancel(): JSONObject = JSONObject().put("type", "response.cancel")

    fun buildItemDelete(itemId: String): JSONObject = JSONObject()
        .put("type", "conversation.item.delete")
        .put("item_id", itemId)

    fun parseServerEvent(raw: String): RealtimeEvent {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return RealtimeEvent.Ignored
        return when (val type = obj.optString("type")) {
            "response.text.delta", "response.output_text.delta" -> {
                RealtimeEvent.TextDelta(obj.optString("delta"))
            }
            "response.done" -> {
                val response = obj.optJSONObject("response")
                RealtimeEvent.ResponseDone(
                    text = extractResponseText(response).ifBlank { obj.optString("text") },
                    usage = parseUsage(response?.optJSONObject("usage"))
                )
            }
            "response.failed" -> {
                val response = obj.optJSONObject("response")
                val details = response?.optJSONObject("status_details")?.optJSONObject("error")
                val message = details?.optString("message").orEmpty().ifBlank { "Realtime 响应失败" }
                RealtimeEvent.ServerError(message, details?.optString("code").orEmpty())
            }
            "error" -> {
                val error = obj.optJSONObject("error")
                val message = error?.optString("message").orEmpty()
                    .ifBlank { obj.optString("message") }
                    .ifBlank { "Realtime 服务返回未知错误" }
                RealtimeEvent.ServerError(message, error?.optString("code").orEmpty())
            }
            else -> if (type.isBlank()) RealtimeEvent.Ignored else RealtimeEvent.Ignored
        }
    }

    fun extractResponseText(response: JSONObject?): String {
        if (response == null) return ""
        val sb = StringBuilder()
        val output = response.optJSONArray("output") ?: return ""
        for (i in 0 until output.length()) {
            val item = output.optJSONObject(i) ?: continue
            val content = item.optJSONArray("content") ?: continue
            for (j in 0 until content.length()) {
                val part = content.optJSONObject(j) ?: continue
                val partType = part.optString("type").lowercase(Locale.ROOT)
                if (partType == "text" || partType == "output_text" || partType.isBlank()) {
                    val text = part.optString("text")
                    if (text.isNotEmpty()) sb.append(text)
                }
            }
        }
        return sb.toString()
    }

    fun parseUsage(usage: JSONObject?): TokenUsage {
        if (usage == null) return TokenUsage.ZERO
        val prompt = usage.optLong("input_tokens", usage.optLong("prompt_tokens", 0L)).coerceAtLeast(0L)
        val completion = usage.optLong("output_tokens", usage.optLong("completion_tokens", 0L)).coerceAtLeast(0L)
        val total = usage.optLong("total_tokens", 0L).coerceAtLeast(0L)
        return TokenUsage(
            promptTokens = prompt,
            completionTokens = completion,
            totalTokens = if (total > 0L) total else prompt + completion
        )
    }

    fun validateBaseUrl(baseUrl: String): String? {
        val trimmed = baseUrl.trim().ifBlank { AppSettings.DEFAULT_REALTIME_BASE_URL }
        val lower = trimmed.lowercase(Locale.ROOT)
        if (!(lower.startsWith("ws://") || lower.startsWith("wss://") ||
                lower.startsWith("http://") || lower.startsWith("https://"))
        ) {
            return "实时接口地址必须以 wss:// 开头（也支持 ws://、https://、http://）"
        }
        return null
    }
}