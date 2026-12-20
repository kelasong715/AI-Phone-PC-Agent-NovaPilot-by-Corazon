package com.novapilot.agent.core

import java.net.URI

/**
 * 将用户填写的 OpenAI 兼容 Base URL 规范化为 Chat Completions 接口地址。
 * 支持：
 *  - https://api.openai.com                -> https://api.openai.com/v1/chat/completions
 *  - https://api.openai.com/v1             -> https://api.openai.com/v1/chat/completions
 *  - https://api.openai.com/v1/chat/completions -> 原样保留
 *  - api.example.com/v1                    -> https://api.example.com/v1/chat/completions
 */
object UrlNormalizer {
    fun normalizeBase(raw: String): String {
        var value = raw.trim()
        if (value.isEmpty()) return ""
        // 已显式写了其他协议（如 ftp://）时保持原样，由 validate 给出明确错误。
        val hasExplicitScheme = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://").containsMatchIn(value)
        if (!hasExplicitScheme) {
            value = "https://$value"
        }
        return value.trimEnd('/')
    }

    fun endpoint(rawBase: String): String {
        val base = normalizeBase(rawBase)
        if (base.isEmpty()) return ""
        if (base.endsWith("/chat/completions", ignoreCase = true)) return base
        val path = runCatching { URI(base).rawPath }.getOrNull()?.trimEnd('/').orEmpty()
        return if (path.isEmpty()) {
            "$base/v1/chat/completions"
        } else {
            "$base/chat/completions"
        }
    }

    /**
     * 将 Base URL 规范化为 OpenAI 兼容的模型列表地址（GET /models），用于「一键扫描模型」。
     * 支持：
     *  - https://api.deepseek.com/v1 -> https://api.deepseek.com/v1/models
     *  - https://api.deepseek.com -> https://api.deepseek.com/v1/models
     *  - https://api.deepseek.com/v1/chat/completions -> https://api.deepseek.com/v1/models
     *  - https://dashscope.aliyuncs.com/compatible-mode/v1 -> .../compatible-mode/v1/models
     *  - https://open.bigmodel.cn/api/paas/v4 -> .../api/paas/v4/models
     */
    fun modelsEndpoint(rawBase: String): String {
        val base = normalizeBase(rawBase)
        if (base.isEmpty()) return ""
        if (base.endsWith("/models", ignoreCase = true)) return base
        val withoutChat = if (base.endsWith("/chat/completions", ignoreCase = true)) {
            base.dropLast("/chat/completions".length).trimEnd('/')
        } else {
            base
        }
        val path = runCatching { URI(withoutChat).rawPath }.getOrNull()?.trimEnd('/').orEmpty()
        return if (path.isEmpty()) {
            "$withoutChat/v1/models"
        } else {
            "$withoutChat/models"
        }
    }

    /** 返回 null 表示合法，否则返回可直接展示给用户的中文错误。 */
    fun validate(rawBase: String): String? {
        val base = normalizeBase(rawBase)
        if (base.isEmpty()) return "Base URL 不能为空"
        val uri = runCatching { URI(base) }.getOrNull() ?: return "Base URL 格式不正确"
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return "Base URL 只支持 http:// 或 https://"
        if (uri.host.isNullOrBlank()) return "Base URL 缺少有效的主机名"
        if (!uri.rawQuery.isNullOrBlank() || !uri.rawFragment.isNullOrBlank()) {
            return "Base URL 不能包含 ? 查询参数或 # 片段，请填写接口根地址"
        }
        return null
    }

    fun isInsecureHttp(rawBase: String): Boolean =
        normalizeBase(rawBase).startsWith("http://", ignoreCase = true)
}