package com.novapilot.agent

import com.novapilot.agent.core.ApiParseResult
import com.novapilot.agent.core.ApiResponseParser
import com.novapilot.agent.core.ModelListParseResult
import com.novapilot.agent.core.UrlNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject

class UrlAndApiParserTest {

    @Test
    fun normalizeBase_addsSchemeAndTrimsTrailingSlash() {
        assertEquals("https://api.openai.com/v1", UrlNormalizer.normalizeBase("  api.openai.com/v1/ "))
        assertEquals("http://192.168.1.8:11434/v1", UrlNormalizer.normalizeBase("http://192.168.1.8:11434/v1///"))
        assertEquals("", UrlNormalizer.normalizeBase("   "))
    }

    @Test
    fun endpoint_handlesAllSupportedBaseForms() {
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            UrlNormalizer.endpoint("https://api.openai.com")
        )
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            UrlNormalizer.endpoint("https://api.openai.com/v1/")
        )
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            UrlNormalizer.endpoint("https://api.openai.com/v1/chat/completions")
        )
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            UrlNormalizer.endpoint("https://api.openai.com/v1/chat/completions/")
        )
        assertEquals(
            "https://open.bigmodel.cn/api/paas/v4/chat/completions",
            UrlNormalizer.endpoint("https://open.bigmodel.cn/api/paas/v4")
        )
        assertEquals(
            "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
            UrlNormalizer.endpoint("https://dashscope.aliyuncs.com/compatible-mode/v1")
        )
        assertEquals(
            "http://127.0.0.1:8080/v1/chat/completions",
            UrlNormalizer.endpoint("http://127.0.0.1:8080/v1")
        )
    }

    @Test
    fun modelsEndpoint_handlesAllSupportedBaseForms() {
        assertEquals("https://api.deepseek.com/v1/models", UrlNormalizer.modelsEndpoint("https://api.deepseek.com/v1"))
        assertEquals("https://api.deepseek.com/v1/models", UrlNormalizer.modelsEndpoint("https://api.deepseek.com/v1/"))
        assertEquals("https://api.deepseek.com/v1/models", UrlNormalizer.modelsEndpoint("https://api.deepseek.com"))
        assertEquals(
            "https://api.deepseek.com/v1/models",
            UrlNormalizer.modelsEndpoint("https://api.deepseek.com/v1/chat/completions")
        )
        assertEquals(
            "https://dashscope.aliyuncs.com/compatible-mode/v1/models",
            UrlNormalizer.modelsEndpoint("https://dashscope.aliyuncs.com/compatible-mode/v1")
        )
        assertEquals(
            "https://open.bigmodel.cn/api/paas/v4/models",
            UrlNormalizer.modelsEndpoint("https://open.bigmodel.cn/api/paas/v4")
        )
        assertEquals(
            "https://openrouter.ai/api/v1/models",
            UrlNormalizer.modelsEndpoint("https://openrouter.ai/api/v1/models")
        )
        assertEquals("http://127.0.0.1:11434/v1/models", UrlNormalizer.modelsEndpoint("http://127.0.0.1:11434/v1"))
        assertEquals("", UrlNormalizer.modelsEndpoint("   "))
    }

    @Test
    fun validate_rejectsBadUrlsAndAcceptsLocalHttp() {
        assertNotNull(UrlNormalizer.validate(""))
        assertNotNull(UrlNormalizer.validate("   "))
        assertNotNull(UrlNormalizer.validate("ftp://example.com/v1"))
        assertNotNull(UrlNormalizer.validate("https://"))
        assertNotNull(UrlNormalizer.validate("http:///v1"))
        assertNull(UrlNormalizer.validate("https://api.openai.com/v1"))
        assertNull(UrlNormalizer.validate("api.deepseek.com/v1"))
        assertNull(UrlNormalizer.validate("http://192.168.1.8:11434/v1"))
        assertTrue(UrlNormalizer.isInsecureHttp("http://192.168.1.8:11434/v1"))
        assertFalse(UrlNormalizer.isInsecureHttp("api.openai.com/v1"))
    }

    @Test
    fun parseSuccess_readsStringContent() {
        val body = """{"choices":[{"message":{"role":"assistant","content":"{\"action\":\"finish\"}"},"finish_reason":"stop"}]}"""
        val result = ApiResponseParser.parseSuccess(body)
        assertTrue(result is ApiParseResult.Success)
        val success = result as ApiParseResult.Success
        assertEquals("""{"action":"finish"}""", success.content)
        assertEquals("stop", success.finishReason)
    }

    @Test
    fun parseSuccess_readsMultimodalArrayContent() {
        val body = """
            {"choices":[{"message":{"content":[
              {"type":"text","text":"hello"},
              {"type":"text","text":{"value":"world"}},
              {"type":"output_text","text":"!"}
            ]}}]}
        """.trimIndent()
        val result = ApiResponseParser.parseSuccess(body)
        assertTrue(result is ApiParseResult.Success)
        assertEquals("hello\nworld\n!", (result as ApiParseResult.Success).content)
    }

    @Test
    fun parseSuccess_reportsProviderErrorInside200Response() {
        val body = """{"error":{"message":"Invalid API key provided","type":"invalid_request_error"}}"""
        val result = ApiResponseParser.parseSuccess(body)
        assertTrue(result is ApiParseResult.Failure)
        val failure = result as ApiParseResult.Failure
        assertEquals("Invalid API key provided", failure.message)
        assertFalse(failure.retryable)
    }

    @Test
    fun parseSuccess_handlesRefusalAndEmptyContent() {
        val refused = """{"choices":[{"message":{"content":null,"refusal":"I cannot help with that"},"finish_reason":"stop"}]}"""
        val refusedResult = ApiResponseParser.parseSuccess(refused) as ApiParseResult.Failure
        assertTrue(refusedResult.message.contains("I cannot help with that"))
        assertFalse(refusedResult.retryable)

        val empty = """{"choices":[{"message":{"content":""},"finish_reason":"stop"}]}"""
        val emptyResult = ApiResponseParser.parseSuccess(empty) as ApiParseResult.Failure
        assertTrue(emptyResult.message.contains("空内容"))
        assertTrue(emptyResult.retryable)
    }

    @Test
    fun parseSuccess_handlesContentFilterAndLength() {
        val filtered = """{"choices":[{"message":{"content":""},"finish_reason":"content_filter"}]}"""
        val filteredResult = ApiResponseParser.parseSuccess(filtered) as ApiParseResult.Failure
        assertTrue(filteredResult.message.contains("安全策略"))
        assertFalse(filteredResult.retryable)

        val truncated = """{"choices":[{"message":{"content":null},"finish_reason":"length"}]}"""
        val truncatedResult = ApiResponseParser.parseSuccess(truncated) as ApiParseResult.Failure
        assertTrue(truncatedResult.message.contains("截断"))
        assertTrue(truncatedResult.retryable)
    }

    @Test
    fun parseSuccess_handlesMalformedAndMissingChoices() {
        val malformed = ApiResponseParser.parseSuccess("<html>502 Bad Gateway</html>") as ApiParseResult.Failure
        assertTrue(malformed.retryable)
        assertTrue(malformed.message.contains("无法解析"))

        val missing = ApiResponseParser.parseSuccess("""{"id":"x","object":"chat.completion"}""") as ApiParseResult.Failure
        assertTrue(missing.message.contains("choices"))
        assertFalse(missing.retryable)
    }

    @Test
    fun extractErrorMessage_coversNestedStringAndHtml() {
        assertEquals(
            "quota exceeded",
            ApiResponseParser.extractErrorMessage("""{"error":{"message":"quota exceeded","code":"insufficient_quota"}}""", "fallback")
        )
        assertEquals(
            "rate limited",
            ApiResponseParser.extractErrorMessage("""{"error":"rate limited"}""", "fallback")
        )
        assertEquals(
            "余额不足",
            ApiResponseParser.extractErrorMessage("""{"code":1001,"msg":"余额不足"}""", "fallback")
        )
        assertEquals(
            "plain text error",
            ApiResponseParser.extractErrorMessage("plain text error", "自定义错误")
        )
        assertEquals(
            "网关错误",
            ApiResponseParser.extractErrorMessage("<html><body>502</body></html>", "网关错误")
        )
        assertEquals("fallback", ApiResponseParser.extractErrorMessage("", "fallback"))
    }

    @Test
    fun parseModelList_supportsOpenAiDataModelsAndTopLevelArray() {
        val openAi = """
            {"object":"list","data":[
              {"id":"deepseek-v4-pro","object":"model"},
              {"id":"deepseek-flash","object":"model"},
              {"id":"deepseek-flash","object":"model"},
              {"id":"   ","object":"model"},
              {"object":"model"}
            ]}
        """.trimIndent()
        val parsed = ApiResponseParser.parseModelList(openAi)
        assertTrue(parsed is ModelListParseResult.Success)
        assertEquals(listOf("deepseek-flash", "deepseek-v4-pro"), (parsed as ModelListParseResult.Success).models)

        val modelsField = """{"models":["qwen-plus",{"name":"qwen-vl-max"},{"model":"qwen-turbo"}]}"""
        val parsedModels = ApiResponseParser.parseModelList(modelsField) as ModelListParseResult.Success
        assertEquals(listOf("qwen-plus", "qwen-turbo", "qwen-vl-max"), parsedModels.models)

        val topLevel = """["gpt-4o","gpt-4o-mini",{"id":"o3-mini"}]"""
        val parsedTop = ApiResponseParser.parseModelList(topLevel) as ModelListParseResult.Success
        assertEquals(listOf("gpt-4o", "gpt-4o-mini", "o3-mini"), parsedTop.models)
    }

    @Test
    fun parseModelList_reportsErrorsEmptyListAndMalformedBody() {
        val errorBody = """{"error":{"message":"Incorrect API key provided"}}"""
        val error = ApiResponseParser.parseModelList(errorBody) as ModelListParseResult.Failure
        assertEquals("Incorrect API key provided", error.message)

        val empty = ApiResponseParser.parseModelList("""{"object":"list","data":[]}""") as ModelListParseResult.Failure
        assertTrue(empty.message.contains("为空"))

        val missing = ApiResponseParser.parseModelList("""{"id":"x","object":"list"}""") as ModelListParseResult.Failure
        assertTrue(missing.message.contains("data"))

        val html = ApiResponseParser.parseModelList("<html>gateway</html>") as ModelListParseResult.Failure
        assertTrue(html.message.contains("不是合法 JSON"))

        val blank = ApiResponseParser.parseModelList("   ") as ModelListParseResult.Failure
        assertTrue(blank.message.contains("空内容"))
    }

    @Test
    fun extractContent_supportsObjectsAndLegacyText() {
        assertEquals("abc", ApiResponseParser.extractContent(JSONObject("""{"text":"abc"}""")))
        assertEquals("xyz", ApiResponseParser.extractContent(JSONObject("""{"text":{"value":"xyz"}}""")))
        assertEquals("c", ApiResponseParser.extractContent(JSONObject("""{"content":"c"}""")))
        assertNull(ApiResponseParser.extractContent(null))
    }
}