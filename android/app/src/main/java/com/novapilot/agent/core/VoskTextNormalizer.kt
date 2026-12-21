package com.novapilot.agent.core

import org.json.JSONObject

/** Vosk 返回的中文通常按词用空格分隔，这里整理成自然中文指令，便于指令解析与模型理解。 */
object VoskTextNormalizer {
    private val whitespace = Regex("\\s+")
    private val cjkGap = Regex("(?<=[\\u3400-\\u9fff])\\s+(?=[\\u3400-\\u9fff])")
    private val cjkPunct = Regex("\\s*([，。！？、；：（）“”‘’《》])\\s*")
    private val cjkToLatin = Regex("(?<=[\\u3400-\\u9fff])\\s+(?=[A-Za-z0-9])")
    private val latinToCjk = Regex("(?<=[A-Za-z0-9])\\s+(?=[\\u3400-\\u9fff])")

    fun normalize(raw: String): String {
        if (raw.isBlank()) return ""
        var text = raw.trim().replace(whitespace, " ")
        text = cjkGap.replace(text, "")
        text = cjkToLatin.replace(text, "")
        text = latinToCjk.replace(text, "")
        text = cjkPunct.replace(text) { it.groupValues[1] }
        return text.trim()
    }

    fun extract(json: String, key: String): String =
        runCatching { JSONObject(json).optString(key).trim() }.getOrDefault("")
}