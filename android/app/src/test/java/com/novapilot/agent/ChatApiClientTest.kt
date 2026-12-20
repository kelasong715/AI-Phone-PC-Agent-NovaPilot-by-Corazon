package com.novapilot.agent

import com.novapilot.agent.core.ApiException
import com.novapilot.agent.core.ApiMessage
import com.novapilot.agent.core.ApiProfile
import com.novapilot.agent.core.AppSettings
import com.novapilot.agent.core.ChatApiClient
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.ServerSocket as JServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.zip.GZIPOutputStream

class ChatApiClientTest {

    private data class Recorded(
        val method: String,
        val path: String,
        val authorization: String?,
        val contentType: String?,
        val body: String
    )

    private data class MockResponse(
        val code: Int,
        val body: String,
        val headers: Map<String, String> = emptyMap(),
        val gzip: Boolean = false
    )

    /**
     * 轻量本地 HTTP/1.1 服务：只依赖 java.net.ServerSocket，避免测试依赖 JDK 非标准模块。
     */
    private class TinyServer : Closeable {
        val requests = CopyOnWriteArrayList<Recorded>()

        @Volatile
        var responder: (Recorded) -> MockResponse = { MockResponse(200, okBody("OK")) }

        private val serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val executor = Executors.newCachedThreadPool()
        private val acceptThread = Thread({ acceptLoop() }, "tiny-http-accept").apply {
            isDaemon = true
            start()
        }

        val port: Int get() = serverSocket.localPort
        fun base(path: String = "/v1"): String = "http://127.0.0.1:$port$path"

        private fun acceptLoop() {
            while (!serverSocket.isClosed) {
                val socket = try {
                    serverSocket.accept()
                } catch (_: SocketException) {
                    break
                } catch (_: Throwable) {
                    break
                }
                executor.execute {
                    runCatching { handle(socket) }
                    runCatching { socket.close() }
                }
            }
        }

        private fun handle(socket: Socket) {
            socket.soTimeout = 5000
            val input = BufferedInputStream(socket.getInputStream())
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0]
            val path = parts[1].substringBefore('?')
            val headers = HashMap<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) {
                    headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                }
            }
            val length = headers["content-length"]?.toIntOrNull() ?: 0
            val body = readExactly(input, length).toString(Charsets.UTF_8)
            val record = Recorded(
                method = method,
                path = path,
                authorization = headers["authorization"],
                contentType = headers["content-type"],
                body = body
            )
            requests.add(record)
            val response = try {
                responder(record)
            } catch (t: Throwable) {
                MockResponse(500, """{"error":{"message":"mock handler failed: ${t.message}"}}""")
            }
            val bytes = if (response.gzip) gzip(response.body.toByteArray(Charsets.UTF_8)) else response.body.toByteArray(Charsets.UTF_8)
            val out = socket.getOutputStream()
            val headerText = StringBuilder()
                .append("HTTP/1.1 ").append(response.code).append(' ').append(reason(response.code)).append("\r\n")
                .append("Content-Type: application/json; charset=utf-8\r\n")
                .append("Content-Length: ").append(bytes.size).append("\r\n")
                .append("Connection: close\r\n")
            if (response.gzip) headerText.append("Content-Encoding: gzip\r\n")
            response.headers.forEach { (k, v) -> headerText.append(k).append(": ").append(v).append("\r\n") }
            headerText.append("\r\n")
            out.write(headerText.toString().toByteArray(Charsets.ISO_8859_1))
            out.write(bytes)
            out.flush()
        }

        private fun readLine(input: InputStream): String? {
            val out = ByteArrayOutputStream()
            var any = false
            while (true) {
                val b = input.read()
                if (b < 0) return if (any) out.toString("ISO-8859-1") else null
                any = true
                if (b == '\n'.code) break
                if (b != '\r'.code) out.write(b)
            }
            return out.toString("ISO-8859-1")
        }

        private fun readExactly(input: InputStream, length: Int): ByteArray {
            val out = ByteArray(length)
            var offset = 0
            while (offset < length) {
                val read = input.read(out, offset, length - offset)
                if (read < 0) break
                offset += read
            }
            return if (offset == length) out else out.copyOf(offset)
        }

        private fun gzip(data: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            GZIPOutputStream(out).use { it.write(data) }
            return out.toByteArray()
        }

        private fun reason(code: Int): String = when (code) {
            200 -> "OK"
            301 -> "Moved Permanently"
            302 -> "Found"
            307 -> "Temporary Redirect"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            429 -> "Too Many Requests"
            else -> "Status"
        }

        override fun close() {
            runCatching { serverSocket.close() }
            executor.shutdownNow()
            acceptThread.interrupt()
        }
    }

    companion object {
        private fun okBody(content: String): String {
            val escaped = JSONObject.quote(content)
            return """{"id":"chatcmpl-test","object":"chat.completion","choices":[{"index":0,"message":{"role":"assistant","content":$escaped},"finish_reason":"stop"}]}"""
        }
    }

    private var server: TinyServer? = null

    private fun startServer(): TinyServer {
        val s = TinyServer()
        server = s
        return s
    }

    @After
    fun tearDown() {
        server?.close()
        server = null
    }

    private fun settings(
        baseUrl: String,
        key: String = "sk-test-key",
        model: String = "gpt-4o",
        temperature: Double = 0.2,
        timeoutSec: Int = 30
    ) = AppSettings(
        apiProfiles = listOf(
            ApiProfile(
                baseUrl = baseUrl,
                apiKey = key,
                model = model
            )
        ),
        activeSlot = 0,
        temperature = temperature,
        requestTimeoutSec = timeoutSec
    )

    private fun messages() = listOf(
        ApiMessage("system", "you are a phone agent"),
        ApiMessage("user", "打开微信")
    )

    private fun failure(block: suspend () -> String): ApiException {
        val error = runCatching { runBlocking { block() } }.exceptionOrNull()
        assertTrue("Expected ApiException but got $error", error is ApiException)
        return error as ApiException
    }

    @Test
    fun complete_sendsOpenAiCompatibleRequestAndParsesReply() = runBlocking {
        val s = startServer()
        s.responder = {
            MockResponse(200, okBody("""{"thought":"ok","action":"finish","args":{"message":"done"}}"""))
        }
        val client = ChatApiClient()

        val reply = client.complete(settings(s.base("")), messages())

        assertTrue(reply.contains(""""action":"finish""""))
        assertEquals(1, s.requests.size)
        val req = s.requests[0]
        assertEquals("POST", req.method)
        assertEquals("/v1/chat/completions", req.path)
        assertEquals("Bearer sk-test-key", req.authorization)
        assertTrue(req.contentType.orEmpty().startsWith("application/json"))

        val body = JSONObject(req.body)
        assertEquals("gpt-4o", body.getString("model"))
        assertFalse(body.getBoolean("stream"))
        assertEquals(0.2, body.getDouble("temperature"), 0.0001)
        val msgs = body.getJSONArray("messages")
        assertEquals(2, msgs.length())
        assertEquals("system", msgs.getJSONObject(0).getString("role"))
        assertEquals("you are a phone agent", msgs.getJSONObject(0).getString("content"))
        assertEquals("打开微信", msgs.getJSONObject(1).getString("content"))
    }

    @Test
    fun complete_keepsCustomPathAndExplicitCompletionsEndpoint() = runBlocking {
        val s = startServer()
        val client = ChatApiClient()
        client.complete(settings(s.base("/compatible-mode/v1")), messages())
        client.complete(settings(s.base("/api/paas/v4/chat/completions")), messages())
        assertEquals("/compatible-mode/v1/chat/completions", s.requests[0].path)
        assertEquals("/api/paas/v4/chat/completions", s.requests[1].path)
    }

    @Test
    fun complete_buildsMultimodalContentArrayWhenImagePresent() = runBlocking {
        val s = startServer()
        val client = ChatApiClient()
        val msgs = listOf(
            ApiMessage("system", "sys"),
            ApiMessage("user", "看屏幕", imageBase64 = "QUJD")
        )
        client.complete(settings(s.base()), msgs)
        val body = JSONObject(s.requests[0].body)
        val user = body.getJSONArray("messages").getJSONObject(1)
        val content = user.getJSONArray("content")
        assertEquals(2, content.length())
        assertEquals("text", content.getJSONObject(0).getString("type"))
        assertEquals("看屏幕", content.getJSONObject(0).getString("text"))
        assertEquals("image_url", content.getJSONObject(1).getString("type"))
        val url = content.getJSONObject(1).getJSONObject("image_url").getString("url")
        assertEquals("data:image/jpeg;base64,QUJD", url)
    }

    @Test
    fun complete_omitsTemperatureForReasoningModels() = runBlocking {
        val s = startServer()
        val client = ChatApiClient()
        client.complete(settings(s.base(), model = "o3-mini"), messages())
        client.complete(settings(s.base(), model = "deepseek-reasoner"), messages())
        client.complete(settings(s.base(), model = "qwen3-thinking"), messages())
        client.complete(settings(s.base(), model = "gpt-4o"), messages())
        assertFalse(JSONObject(s.requests[0].body).has("temperature"))
        assertFalse(JSONObject(s.requests[1].body).has("temperature"))
        assertFalse(JSONObject(s.requests[2].body).has("temperature"))
        assertTrue(JSONObject(s.requests[3].body).has("temperature"))

        assertFalse(ChatApiClient.supportsTemperature("o1"))
        assertFalse(ChatApiClient.supportsTemperature("o4-mini"))
        assertFalse(ChatApiClient.supportsTemperature("gpt-5"))
        assertFalse(ChatApiClient.supportsTemperature("QWQ-32B"))
        assertTrue(ChatApiClient.supportsTemperature("deepseek-chat"))
        assertTrue(ChatApiClient.supportsTemperature("Qwen/Qwen2.5-VL-72B-Instruct"))
    }

    @Test
    fun complete_handlesGzipResponse() = runBlocking {
        val s = startServer()
        s.responder = { MockResponse(200, okBody("压缩内容 OK"), gzip = true) }
        val reply = ChatApiClient().complete(settings(s.base()), messages())
        assertEquals("压缩内容 OK", reply)
    }

    @Test
    fun complete_maps401ToFriendlyNonRetryableError() {
        val s = startServer()
        s.responder = {
            MockResponse(
                401,
                """{"error":{"message":"Incorrect API key provided: sk-***","type":"invalid_request_error"}}"""
            )
        }
        val api = failure { ChatApiClient().complete(settings(s.base()), messages()) }
        assertEquals(401, api.statusCode)
        assertFalse(api.retryable)
        assertEquals("Incorrect API key provided: sk-***", api.providerMessage)
        assertTrue(api.providerMessage.contains("Incorrect API key"))
        assertTrue(api.friendlyMessage().contains("API Key 无效"))
    }

    @Test
    fun complete_maps429And500AsRetryableWithRetryAfter() {
        val s = startServer()
        s.responder = { rec ->
            if (rec.path.endsWith("/first/chat/completions")) {
                MockResponse(
                    429,
                    """{"error":{"message":"Rate limit reached"}}""",
                    headers = mapOf("Retry-After" to "7")
                )
            } else {
                MockResponse(500, """{"error":{"message":"upstream exploded"}}""")
            }
        }
        val client = ChatApiClient()
        val e429 = failure { client.complete(settings(s.base("/first")), messages()) }
        assertEquals(429, e429.statusCode)
        assertTrue(e429.retryable)
        assertEquals(7L, e429.retryAfterSeconds)
        assertTrue(e429.friendlyMessage().contains("429"))

        val e500 = failure { client.complete(settings(s.base("/second")), messages()) }
        assertEquals(500, e500.statusCode)
        assertTrue(e500.retryable)
        assertTrue(e500.friendlyMessage().contains("HTTP 500"))
    }

    @Test
    fun complete_maps400And404() {
        val s = startServer()
        s.responder = { rec ->
            if (rec.path.startsWith("/bad")) {
                MockResponse(400, """{"error":{"message":"image input is not supported by this model"}}""")
            } else {
                MockResponse(404, """{"error":{"message":"model not found"}}""")
            }
        }
        val client = ChatApiClient()
        val e400 = failure { client.complete(settings(s.base("/bad")), messages()) }
        assertEquals(400, e400.statusCode)
        assertFalse(e400.retryable)
        assertTrue(e400.isLikelyVisionUnsupported())
        assertTrue(e400.friendlyMessage().contains("请求被拒绝"))

        val e404 = failure { client.complete(settings(s.base("/missing")), messages()) }
        assertEquals(404, e404.statusCode)
        assertFalse(e404.retryable)
        assertTrue(e404.friendlyMessage().contains("Base URL 与模型名称"))
    }

    @Test
    fun complete_maps200ErrorAndInvalidJson() {
        val s = startServer()
        s.responder = { rec ->
            if (rec.path.startsWith("/quota")) {
                MockResponse(200, """{"error":{"message":"quota exhausted for today"}}""")
            } else {
                MockResponse(200, "<html>gateway page</html>")
            }
        }
        val client = ChatApiClient()
        val quota = failure { client.complete(settings(s.base("/quota")), messages()) }
        assertFalse(quota.retryable)
        assertTrue(quota.friendlyMessage().contains("quota exhausted"))

        val html = failure { client.complete(settings(s.base("/html")), messages()) }
        assertTrue(html.retryable)
        assertTrue(html.friendlyMessage().contains("无法解析"))
    }

    @Test
    fun complete_follows307RedirectAndRejects302() {
        val s = startServer()
        s.responder = { rec ->
            when (rec.path) {
                "/old/chat/completions" -> MockResponse(307, "", headers = mapOf("Location" to "/new/chat/completions"))
                "/new/chat/completions" -> MockResponse(200, okBody("redirect ok"))
                else -> MockResponse(302, "", headers = mapOf("Location" to "/new/chat/completions"))
            }
        }
        val client = ChatApiClient()
        assertEquals("redirect ok", runBlocking { client.complete(settings(s.base("/old")), messages()) })
        val e302 = failure { client.complete(settings(s.base("/legacy")), messages()) }
        assertEquals(302, e302.statusCode)
        assertFalse(e302.retryable)
        assertTrue(e302.friendlyMessage().contains("重定向"))
    }

    @Test
    fun complete_validatesConfigBeforeNetwork() {
        val client = ChatApiClient()
        val noKey = failure { client.complete(settings("https://example.com/v1", key = " "), messages()) }
        assertEquals(ApiException.Kind.CONFIG, noKey.kind)
        assertFalse(noKey.retryable)
        assertTrue(noKey.friendlyMessage().contains("API Key"))

        val noModel = failure { client.complete(settings("https://example.com/v1", model = ""), messages()) }
        assertTrue(noModel.friendlyMessage().contains("模型"))

        val badUrl = failure { client.complete(settings("ftp://example.com"), messages()) }
        assertTrue(badUrl.friendlyMessage().contains("http"))

        val emptyMessages = failure { client.complete(settings("https://example.com/v1"), emptyList()) }
        assertTrue(emptyMessages.friendlyMessage().contains("消息为空"))
    }

    @Test
    fun complete_mapsConnectionRefusedToRetryableNetworkError() {
        val port = JServerSocket(0).use { it.localPort }
        val error = failure {
            ChatApiClient(connectTimeoutMs = 1500).complete(
                settings("http://127.0.0.1:$port/v1", timeoutSec = 15),
                messages()
            )
        }
        assertEquals(ApiException.Kind.NETWORK, error.kind)
        assertTrue(error.retryable)
        assertTrue(error.friendlyMessage().contains("无法连接"))
    }

    @Test
    fun testConnection_reportsSuccessAndFailure() {
        val s = startServer()
        s.responder = { rec ->
            if (rec.path.startsWith("/ok")) MockResponse(200, okBody("OK"))
            else MockResponse(401, """{"error":{"message":"bad key"}}""")
        }
        val client = ChatApiClient()
        val ok = runBlocking { client.testConnection(settings(s.base("/ok"))) }
        assertTrue(ok.success)
        assertEquals("OK", ok.message)
        assertTrue(ok.latencyMs >= 0)

        val fail = runBlocking { client.testConnection(settings(s.base("/fail"))) }
        assertFalse(fail.success)
        assertTrue(fail.message.contains("API Key 无效"))
    }

    @Test
    fun listModels_sendsGetWithBearerAndParsesSortedIds() = runBlocking {
        val s = startServer()
        s.responder = {
            MockResponse(
                200,
                """{"object":"list","data":[
                    {"id":"deepseek-v4-pro","object":"model"},
                    {"id":"deepseek-flash","object":"model"},
                    {"id":"deepseek-flash","object":"model"},
                    {"id":"","object":"model"}
                ]}"""
            )
        }
        val result = ChatApiClient().listModels(settings(s.base(), key = "sk-scan-key", model = ""))
        assertTrue(result.success)
        assertEquals(listOf("deepseek-flash", "deepseek-v4-pro"), result.models)
        assertTrue(result.message.contains("2"))
        assertTrue(result.latencyMs >= 0)
        assertEquals(1, s.requests.size)
        val req = s.requests[0]
        assertEquals("GET", req.method)
        assertEquals("/v1/models", req.path)
        assertEquals("Bearer sk-scan-key", req.authorization)
        assertEquals("", req.body)
    }

    @Test
    fun listModels_supportsCustomPathExplicitCompletionsEndpointAndGzip() = runBlocking {
        val s = startServer()
        s.responder = { rec ->
            when (rec.path) {
                "/compatible-mode/v1/models" ->
                    MockResponse(200, """{"data":[{"id":"qwen-plus"}]}""", gzip = true)
                "/v1/models" ->
                    MockResponse(200, """{"models":[{"id":"deepseek-flash"}]}""")
                else -> MockResponse(404, """{"error":{"message":"not found"}}""")
            }
        }
        val client = ChatApiClient()
        val custom = client.listModels(settings(s.base("/compatible-mode/v1")))
        assertTrue(custom.success)
        assertEquals(listOf("qwen-plus"), custom.models)

        val explicit = client.listModels(settings(s.base("/v1/chat/completions")))
        assertTrue(explicit.success)
        assertEquals(listOf("deepseek-flash"), explicit.models)
        assertEquals(
            listOf("/compatible-mode/v1/models", "/v1/models"),
            s.requests.map { it.path }
        )
    }

    @Test
    fun listModels_reportsFriendlyErrorsForAuth404UnsupportedAndBadPayload() = runBlocking {
        val s = startServer()
        s.responder = { rec ->
            when (rec.path) {
                "/unauth/models" -> MockResponse(401, """{"error":{"message":"bad key"}}""")
                "/noapi/models" -> MockResponse(404, """{"error":{"message":"not found"}}""")
                "/method/models" -> MockResponse(405, """{"error":{"message":"method not allowed"}}""")
                "/quota/models" -> MockResponse(200, """{"error":{"message":"quota exhausted"}}""")
                "/empty/models" -> MockResponse(200, """{"object":"list","data":[]}""")
                else -> MockResponse(500, """{"error":{"message":"boom"}}""")
            }
        }
        val client = ChatApiClient()
        val unauth = client.listModels(settings(s.base("/unauth")))
        assertFalse(unauth.success)
        assertTrue(unauth.message.contains("API Key 无效"))

        val noApi = client.listModels(settings(s.base("/noapi")))
        assertFalse(noApi.success)
        assertTrue(noApi.message.contains("404"))
        assertTrue(noApi.message.contains("/models"))

        val method = client.listModels(settings(s.base("/method")))
        assertFalse(method.success)
        assertTrue(method.message.contains("不支持 /models"))

        val quota = client.listModels(settings(s.base("/quota")))
        assertFalse(quota.success)
        assertTrue(quota.message.contains("quota exhausted"))

        val empty = client.listModels(settings(s.base("/empty")))
        assertFalse(empty.success)
        assertTrue(empty.message.contains("为空"))
    }

    @Test
    fun listModels_validatesConfigBeforeNetwork() = runBlocking {
        val s = startServer()
        val client = ChatApiClient()
        val noKey = client.listModels(settings(s.base(), key = "  "))
        assertFalse(noKey.success)
        assertTrue(noKey.message.contains("API Key"))

        val noUrl = client.listModels(settings("https://", key = "sk-test"))
        assertFalse(noUrl.success)
        assertTrue(noUrl.message.contains("Base URL"))

        val badScheme = client.listModels(settings("ftp://example.com/v1"))
        assertFalse(badScheme.success)
        assertTrue(badScheme.message.contains("http"))
        assertTrue(s.requests.isEmpty())
    }

    @Test
    fun buildRequestBody_escapesUnicodeAndOmitsImageForPlainMessages() {
        val body = ChatApiClient.buildRequestBody(
            AppSettings(
                apiProfiles = listOf(
                    ApiProfile(baseUrl = "https://x", apiKey = "k", model = "gpt-4o")
                )
            ),
            listOf(ApiMessage("user", "中文 \"quoted\""))
        )
        val msg = body.getJSONArray("messages").getJSONObject(0)
        assertEquals("中文 \"quoted\"", msg.getString("content"))
        assertTrue(msg.opt("content") is String)
        assertEquals("gpt-4o", body.getString("model"))
        assertNotNull(body.optJSONArray("messages"))
    }
}