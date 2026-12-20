package com.novapilot.agent

import com.novapilot.agent.core.ApiException
import com.novapilot.agent.core.ApiMessage
import com.novapilot.agent.core.ApiProfile
import com.novapilot.agent.core.AppSettings
import com.novapilot.agent.core.ChatApiClient
import com.novapilot.agent.core.HttpWebToolService
import com.novapilot.agent.core.LlmImage
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket

class ChatApiAndWebToolsTest {

    private fun settings(model: String = "deepseek-flash") = AppSettings(
        apiProfiles = listOf(
            ApiProfile(
                baseUrl = "https://api.deepseek.com/v1",
                apiKey = "sk-test",
                model = model
            )
        ),
        activeSlot = 0,
        temperature = 0.2
    )

    @Test
    fun buildRequestBody_putsMultipleImagesBeforeLegacyScreenshot() {
        val settings = settings()
        val body = ChatApiClient.buildRequestBody(
            settings,
            listOf(
                ApiMessage("system", "系统提示"),
                ApiMessage(
                    role = "user",
                    content = "看看这几张图",
                    imageBase64 = "SHOT",
                    images = listOf(
                        LlmImage("AAA", "image/png", "a.png"),
                        LlmImage("BBB", "image/webp", "b.webp"),
                        LlmImage("CCC", " ", "c.bin")
                    )
                )
            )
        )
        assertEquals("deepseek-flash", body.getString("model"))
        assertEquals(false, body.getBoolean("stream"))
        assertTrue(body.has("temperature"))
        assertEquals(0.2, body.getDouble("temperature"), 0.0001)

        val messages = body.getJSONArray("messages")
        assertEquals(2, messages.length())
        val system = messages.getJSONObject(0)
        assertEquals("system", system.getString("role"))
        assertEquals("系统提示", system.getString("content"))

        val user = messages.getJSONObject(1)
        assertEquals("user", user.getString("role"))
        val parts = user.getJSONArray("content")
        assertEquals(5, parts.length())
        assertEquals("text", parts.getJSONObject(0).getString("type"))
        assertEquals("看看这几张图", parts.getJSONObject(0).getString("text"))

        val expectedUrls = listOf(
            "data:image/png;base64,AAA",
            "data:image/webp;base64,BBB",
            "data:image/jpeg;base64,CCC",
            "data:image/jpeg;base64,SHOT"
        )
        expectedUrls.forEachIndexed { index, url ->
            val part = parts.getJSONObject(index + 1)
            assertEquals("image_url", part.getString("type"))
            val imageUrl = part.getJSONObject("image_url")
            assertEquals(url, imageUrl.getString("url"))
            assertEquals("auto", imageUrl.getString("detail"))
        }
    }

    @Test
    fun buildRequestBody_keepsPlainStringWithoutUsableImages() {
        val body = ChatApiClient.buildRequestBody(
            settings(),
            listOf(
                ApiMessage("user", "纯文字消息"),
                ApiMessage(
                    "user",
                    "空白图片会被忽略",
                    imageBase64 = "  ",
                    images = listOf(LlmImage("", "image/png"), LlmImage(" ", "image/jpeg"))
                )
            )
        )
        val messages = body.getJSONArray("messages")
        assertTrue(messages.getJSONObject(0).get("content") is String)
        assertEquals("纯文字消息", messages.getJSONObject(0).getString("content"))
        assertTrue(messages.getJSONObject(1).get("content") is String)
        assertEquals("空白图片会被忽略", messages.getJSONObject(1).getString("content"))
    }

    @Test
    fun buildRequestBody_omitsTemperatureForReasonerModels() {
        val body = ChatApiClient.buildRequestBody(
            settings(model = "deepseek-reasoner"),
            listOf(ApiMessage("user", "hi"))
        )
        assertEquals("deepseek-reasoner", body.getString("model"))
        assertFalse(body.has("temperature"))
        val content = JSONArray().put("x")
        assertEquals(1, content.length())
    }

    @Test
    fun isLikelyVisionUnsupported_checksStatusesAndKeywords() {
        val unsupported = listOf(
            ApiException(400, "Invalid image input", false),
            ApiException(415, "unsupported media type: image/png", false),
            ApiException(422, "model does not support visual input", false),
            ApiException(400, "多模态输入不受支持", false),
            ApiException(400, "Unsupported image_url format", false),
            ApiException(400, "图片输入不支持", false),
            ApiException(422, "视觉能力不可用", false)
        )
        for (error in unsupported) {
            assertTrue("应判断为视觉不支持：${error.statusCode} ${error.providerMessage}", error.isLikelyVisionUnsupported())
        }
        val notUnsupported = listOf(
            ApiException(401, "invalid image key", false),
            ApiException(500, "visual service error", true),
            ApiException(400, "bad request", false),
            ApiException(400, "", false),
            ApiException(400, "messages[1].content must be a string", false),
            ApiException(null, "image input network error", true)
        )
        for (error in notUnsupported) {
            assertFalse("不应判断为视觉不支持：${error.statusCode} ${error.providerMessage}", error.isLikelyVisionUnsupported())
        }
    }

    @Test
    fun httpWebTool_fetchRejectsInvalidUrlWithoutNetwork() = runTest {
        val service = HttpWebToolService(connectTimeoutMs = 1000, readTimeoutMs = 1000)
        val ftp = service.fetch("ftp://example.com/file")
        assertFalse(ftp.success)
        assertTrue(ftp.content.contains("http/https"))
        val blank = service.fetch("   ")
        assertFalse(blank.success)
        assertTrue(blank.content.contains("http/https"))
        // 空搜索词/超长搜索词直接失败，不发起请求
        val emptySearch = service.search("   ")
        assertFalse(emptySearch.success)
        assertTrue(emptySearch.content.contains("不能为空"))
        val longSearch = service.search("词".repeat(201))
        assertFalse(longSearch.success)
        assertTrue(longSearch.content.contains("过长"))
    }

    @Test
    fun httpWebTool_fetchReadsLocalPageAndStripsScriptStyleAndEntities() = runTest {
        val html = """
            <!doctype html>
            <html>
            <head>
              <title>测试 &amp; 页面</title>
              <style>.hidden { display: none; }</style>
              <script>alert('should-not-appear')</script>
            </head>
            <body>
              <h1>大标题</h1>
              <p>第一段 &lt;内容&gt; &amp; 更多 &quot;引号&quot; &#20013;&#25991;</p>
              <div>第二段正文</div>
            </body>
            </html>
        """.trimIndent()
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val worker = Thread {
            try {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader(Charsets.UTF_8)
                    var line = reader.readLine()
                    while (line != null && line.isNotEmpty()) {
                        line = reader.readLine()
                    }
                    val bodyBytes = html.toByteArray(Charsets.UTF_8)
                    val header = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("Content-Type: text/html; charset=utf-8\r\n")
                        append("Content-Length: ${bodyBytes.size}\r\n")
                        append("Connection: close\r\n\r\n")
                    }
                    val out = socket.getOutputStream()
                    out.write(header.toByteArray(Charsets.US_ASCII))
                    out.write(bodyBytes)
                    out.flush()
                }
            } catch (_: Throwable) {
                // 测试失败时关闭 server 会中断 accept，这里静默退出
            }
        }.apply {
            isDaemon = true
            start()
        }
        try {
            val url = "http://127.0.0.1:$port/page"
            val result = HttpWebToolService(connectTimeoutMs = 3000, readTimeoutMs = 3000, allowPrivateNetwork = true).fetch(url)
            assertTrue("fetch 应成功：${result.content}", result.success)
            assertTrue(result.content.contains("网页：$url"))
            assertTrue(result.content.contains("标题：测试 & 页面"))
            assertTrue(result.content.contains("大标题"))
            assertTrue(result.content.contains("第一段 <内容> & 更多"))
            assertTrue(result.content.contains("第二段正文"))
            assertTrue("数字实体应解码", result.content.contains("中文"))
            assertFalse("script 内容应被移除", result.content.contains("should-not-appear"))
            assertFalse("style 内容应被移除", result.content.contains(".hidden"))
            assertTrue(result.content.contains("正文（已去标签，最多 6000 字）"))
        } finally {
            runCatching { server.close() }
            worker.join(2000)
        }
    }

    @Test
    fun httpWebTool_fetchReportsEmptyPageOrConnectionFailure() = runTest {
        val html = "<html><head><title>空页面</title></head><body><script>var x=1;</script></body></html>"
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val worker = Thread {
            try {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader(Charsets.UTF_8)
                    var line = reader.readLine()
                    while (line != null && line.isNotEmpty()) line = reader.readLine()
                    val bodyBytes = html.toByteArray(Charsets.UTF_8)
                    val header = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                        "Content-Length: ${bodyBytes.size}\r\nConnection: close\r\n\r\n"
                    socket.getOutputStream().write(header.toByteArray(Charsets.US_ASCII))
                    socket.getOutputStream().write(bodyBytes)
                    socket.getOutputStream().flush()
                }
            } catch (_: Throwable) {
            }
        }.apply {
            isDaemon = true
            start()
        }
        try {
            val result = HttpWebToolService(connectTimeoutMs = 3000, readTimeoutMs = 3000, allowPrivateNetwork = true)
                .fetch("http://127.0.0.1:$port/empty")
            assertFalse(result.success)
            assertTrue(result.content.contains("没有可读取的正文"))
        } finally {
            runCatching { server.close() }
            worker.join(2000)
        }

        val closedPort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val failed = HttpWebToolService(connectTimeoutMs = 800, readTimeoutMs = 800, allowPrivateNetwork = true)
            .fetch("http://127.0.0.1:$closedPort/none")
        assertFalse(failed.success)
        assertTrue(failed.content.contains("读取网页失败") || failed.content.contains("超时"))
    }

    @Test
    fun httpWebTool_defaultPolicyBlocksLoopbackAndPrivateTargets() = runTest {
        val service = HttpWebToolService(connectTimeoutMs = 500, readTimeoutMs = 500)
        val cases = listOf(
            "http://127.0.0.1:8080/secret",
            "http://localhost:8080/secret",
            "http://192.168.1.1/router",
            "http://10.0.0.5/",
            "http://169.254.169.254/latest/meta-data/",
            "http://[::1]:8080/",
            "http://2130706433/"
        )
        for (url in cases) {
            val result = service.fetch(url)
            assertFalse("默认策略应拒绝 $url：${result.content}", result.success)
            assertTrue("应给出拦截说明：${result.content}", result.content.contains("拦截"))
        }
    }
}