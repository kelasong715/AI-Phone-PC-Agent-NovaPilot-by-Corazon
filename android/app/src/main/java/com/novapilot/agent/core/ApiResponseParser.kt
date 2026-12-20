package com.novapilot.agent.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

sealed interface ApiParseResult {
    data class Success(
        val content: String,
        val finishReason: String? = null,
        val usage: TokenUsage = TokenUsage.ZERO
    ) : ApiParseResult
    data class Failure(val message: String, val retryable: Boolean = false) : ApiParseResult
}

sealed interface ModelListParseResult {
    data class Success(val models: List<String>) : ModelListParseResult
    data class Failure(val message: String) : ModelListParseResult
}

object ApiResponseParser {
    fun parseSuccess(body: String): ApiParseResult {
        val root = try {
            JSONObject(body)
        } catch (_: JSONException) {
            return ApiParseResult.Failure("模型接口返回了无法解析的内容（不是合法 JSON）", retryable = true)
        }

        val choices = root.optJSONArray("choices")
        if (choices == null || choices.length() == 0) {
            val hasErrorField = listOf("error", "message", "msg", "detail", "error_msg").any {
                root.has(it) && !root.isNull(it)
            }
            return if (hasErrorField) {
                ApiParseResult.Failure(extractErrorMessage(body, "模型接口返回错误"), retryable = false)
            } else {
                ApiParseResult.Failure("模型接口响应缺少 choices 字段", retryable = false)
            }
        }

        val first = choices.optJSONObject(0)
            ?: return ApiParseResult.Failure("模型接口响应的 choices[0] 格式异常", retryable = false)
        val finishReason = optNullableString(first, "finish_reason")
        val message = first.optJSONObject("message")

        val refusal = message?.let { optNullableString(it, "refusal") }
        var content = extractContent(message?.opt("content"))
        if (content.isNullOrBlank()) {
            content = optNullableString(first, "text")
        }
        if (content.isNullOrBlank()) {
            return when {
                finishReason == "content_filter" ->
                    ApiParseResult.Failure("模型因内容安全策略拒绝了本次请求", retryable = false)
                finishReason == "length" ->
                    ApiParseResult.Failure("模型输出因长度限制被截断，未能生成完整动作", retryable = true)
                !refusal.isNullOrBlank() ->
                    ApiParseResult.Failure("模型拒绝回答：${refusal.take(300)}", retryable = false)
                else ->
                    ApiParseResult.Failure("模型返回了空内容", retryable = true)
            }
        }
        return ApiParseResult.Success(content.trim(), finishReason, parseUsage(root.optJSONObject("usage")))
    }

    private fun parseUsage(obj: JSONObject?): TokenUsage {
        if (obj == null) return TokenUsage.ZERO
        val prompt = longValue(obj, "prompt_tokens")
        val completion = longValue(obj, "completion_tokens")
        val total = longValue(obj, "total_tokens").takeIf { it > 0L } ?: (prompt + completion)
        return TokenUsage(prompt.coerceAtLeast(0L), completion.coerceAtLeast(0L), total.coerceAtLeast(0L))
    }

    private fun longValue(obj: JSONObject, key: String): Long {
        if (!obj.has(key) || obj.isNull(key)) return 0L
        return when (val v = obj.opt(key)) {
            is Number -> v.toLong()
            is String -> v.trim().toLongOrNull() ?: 0L
            else -> 0L
        }
    }

    /**
     * 兼容 content 为字符串、内容片段数组（多模态/新版接口）或对象的情况。
     */
    fun extractContent(raw: Any?): String? {
        return when (raw) {
            null, JSONObject.NULL -> null
            is String -> raw
            is JSONArray -> {
                val parts = ArrayList<String>()
                for (i in 0 until raw.length()) {
                    val piece = extractContent(raw.opt(i))?.trim().orEmpty()
                    if (piece.isNotEmpty()) parts.add(piece)
                }
                if (parts.isEmpty()) null else parts.joinToString("\n")
            }
            is JSONObject -> {
                val direct = when (val text = raw.opt("text")) {
                    is String -> text
                    is JSONObject -> optNullableString(text, "value") ?: optNullableString(text, "text")
                    else -> null
                }
                direct
                    ?: optNullableString(raw, "content")
                    ?: optNullableString(raw, "value")
            }
            else -> raw.toString()
        }
    }

    /**
     * 解析 OpenAI 兼容 GET /models 返回的模型列表，兼容：
     *  - {"object":"list","data":[{"id":"deepseek-chat"}, ...]}
     *  - {"models":[{"id":"..."} | {"name":"..."} | "model-id", ...]}
     *  - 顶层直接是字符串或对象数组
     */
    fun parseModelList(body: String): ModelListParseResult {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) {
            return ModelListParseResult.Failure("接口返回了空内容，无法解析模型列表")
        }
        val rootObject = runCatching { JSONObject(trimmed) }.getOrNull()
        val array: JSONArray? = if (rootObject != null) {
            rootObject.optJSONArray("data")
                ?: rootObject.optJSONArray("models")
                ?: rootObject.optJSONObject("data")?.let { it.optJSONArray("models") ?: it.optJSONArray("data") }
        } else {
            runCatching { JSONArray(trimmed) }.getOrNull()
        }
        if (array == null) {
            if (rootObject != null) {
                val hasError = listOf("error", "message", "msg", "detail", "error_msg").any {
                    rootObject.has(it) && !rootObject.isNull(it)
                }
                if (hasError) return ModelListParseResult.Failure(extractErrorMessage(trimmed, "接口返回错误"))
                return ModelListParseResult.Failure("模型列表响应缺少 data 字段，该服务可能不支持 /models 接口")
            }
            return ModelListParseResult.Failure("模型列表不是合法 JSON，请检查 Base URL 是否正确或该服务是否兼容 OpenAI 接口")
        }

        val models = LinkedHashSet<String>()
        for (i in 0 until array.length()) {
            val item = array.opt(i)
            val id = when (item) {
                is String -> item.trim()
                is JSONObject -> (optNullableString(item, "id")
                    ?: optNullableString(item, "model")
                    ?: optNullableString(item, "name")).orEmpty().trim()
                else -> ""
            }
            if (id.isNotEmpty()) models.add(id)
        }
        if (models.isEmpty()) {
            return ModelListParseResult.Failure("接口返回的模型列表为空，请确认该 API Key 有可用模型，或检查 Base URL 是否正确")
        }
        return ModelListParseResult.Success(
            models.sortedWith(compareBy<String> { it.lowercase() }.thenBy { it })
        )
    }

    fun extractErrorMessage(body: String, fallback: String): String {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return fallback
        val root = try {
            JSONObject(trimmed)
        } catch (_: JSONException) {
            if (trimmed.startsWith("<")) {
                return fallback.ifBlank { "服务端返回了 HTML 错误页，请检查 Base URL" }
            }
            return trimmed.take(300).ifBlank { fallback }
        }

        val candidates = listOf("error", "message", "msg", "detail", "error_msg")
        for (key in candidates) {
            if (!root.has(key) || root.isNull(key)) continue
            val value = root.opt(key)
            val text = when (value) {
                is JSONObject -> optNullableString(value, "message")
                    ?: optNullableString(value, "msg")
                    ?: optNullableString(value, "detail")
                    ?: optNullableString(value, "code")
                    ?: value.toString()
                is JSONArray -> extractContent(value).orEmpty()
                else -> value?.toString().orEmpty()
            }.trim()
            if (text.isNotEmpty() && text != "null") return text.take(400)
        }
        return fallback.ifBlank { "未知错误" }
    }

    private fun optNullableString(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return when (val v = obj.opt(key)) {
            is String -> v
            is Number, is Boolean -> v.toString()
            else -> null
        }
    }
}