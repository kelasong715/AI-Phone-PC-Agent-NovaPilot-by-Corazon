package com.novapilot.agent.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.Charset
import java.util.zip.GZIPInputStream

/**
 * 纯 Kotlin 的联网工具实现：Bing RSS 搜索（回退 DuckDuckGo HTML）与网页正文读取。
 * 不依赖 Android SDK，方便 JVM 单测；调用方负责在 IO 线程调用（内部已切到 IO）。
 */
class HttpWebToolService(
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 15_000,
    private val maxResponseBytes: Int = 2 * 1024 * 1024,
    private val userAgent: String = "Mozilla/5.0 (Linux; Android 14) NovaPilot/1.5",
    /** 仅本地测试服务器可设为 true；正式运行必须保持 false，拦截本机与内网地址。 */
    private val allowPrivateNetwork: Boolean = false,
    private val hostResolver: (String) -> Array<java.net.InetAddress> = { java.net.InetAddress.getAllByName(it) }
) : WebToolService {
    override suspend fun search(query: String): ToolResult = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext ToolResult(false, "搜索关键词不能为空。")
        if (q.length > 200) return@withContext ToolResult(false, "搜索关键词过长（最多 200 字）。")
        val encoded = URLEncoder.encode(q, "UTF-8")
        val failures = ArrayList<String>()
        val endpoints = listOf(
            "https://www.bing.com/search?format=rss&count=6&q=$encoded",
            "https://cn.bing.com/search?format=rss&count=6&q=$encoded",
            "https://html.duckduckgo.com/html/?q=$encoded"
        )
        for (endpoint in endpoints) {
            try {
                val body = httpGet(endpoint)
                val results = if (endpoint.contains("duckduckgo", ignoreCase = true)) {
                    parseDuckDuckGo(body)
                } else {
                    parseBingRss(body)
                }
                if (results.isNotEmpty()) {
                    val text = results.take(6).mapIndexed { index, item ->
                        val lines = StringBuilder()
                        lines.append("${index + 1}. ${item.title}")
                        if (item.url.isNotBlank()) lines.append("\n   链接：${item.url}")
                        if (item.snippet.isNotBlank()) lines.append("\n   摘要：${item.snippet}")
                        lines.toString()
                    }.joinToString("\n")
                    return@withContext ToolResult(true, "搜索「$q」的结果：\n$text")
                }
                failures.add("${hostOf(endpoint)}：未解析到结果")
            } catch (e: IOException) {
                failures.add("${hostOf(endpoint)}：${e.message ?: e.javaClass.simpleName}")
            } catch (e: Exception) {
                failures.add("${hostOf(endpoint)}：${e.message ?: e.javaClass.simpleName}")
            }
        }
        ToolResult(
            false,
            "联网搜索失败：${failures.joinToString("；").take(240)}。请检查网络连接，或改用 web_fetch / open_url 访问具体网页。"
        )
    }

    override suspend fun fetch(url: String): ToolResult = withContext(Dispatchers.IO) {
        val normalized = normalizeFetchUrl(url)
        if (normalized == null) {
            return@withContext ToolResult(false, "web_fetch 只支持合法的 http/https 网址。")
        }
        try {
            val body = httpGet(normalized)
            val title = extractHtmlTitle(body)
            val text = htmlToReadableText(body).take(MAX_FETCH_TEXT_CHARS)
            if (text.isBlank()) {
                return@withContext ToolResult(false, "网页没有可读取的正文：$normalized")
            }
            val header = buildString {
                append("网页：").append(normalized)
                if (title.isNotBlank()) append("\n标题：").append(title.take(200))
                append("\n正文（已去标签，最多 $MAX_FETCH_TEXT_CHARS 字）：\n")
            }
            ToolResult(true, header + text)
        } catch (e: SocketTimeoutException) {
            ToolResult(false, "读取网页超时：${e.message ?: "连接超时"}")
        } catch (e: Exception) {
            ToolResult(false, "读取网页失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun httpGet(initialUrl: String): String {
        var current = initialUrl
        var redirects = 0
        while (true) {
            val uri = runCatching { URI(current) }.getOrNull()
            val scheme = uri?.scheme?.lowercase()
            if (uri == null || (scheme != "http" && scheme != "https") || uri.host.isNullOrBlank()) {
                throw IOException("网址格式不正确")
            }
            if (!allowPrivateNetwork) {
                val blocked = UrlNetworkPolicy.rejectReason(uri, hostResolver)
                if (blocked != null) throw IOException(blocked)
            }
            val connection = (URL(current).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("User-Agent", userAgent)
                setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.7")
                setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.6")
                setRequestProperty("Accept-Encoding", "gzip")
            }
            try {
                val code = connection.responseCode
                if (code in 300..399 && redirects < 4) {
                    val location = connection.getHeaderField("Location")
                    if (!location.isNullOrBlank()) {
                        val resolved = runCatching { URL(URL(current), location).toString() }.getOrNull()
                        if (resolved != null) {
                            current = resolved
                            redirects++
                            continue
                        }
                    }
                }
                if (code !in 200..299) throw IOException("HTTP $code")
                val raw = connection.inputStream
                val gzip = connection.getHeaderField("Content-Encoding")?.contains("gzip", ignoreCase = true) == true
                val stream = if (gzip) GZIPInputStream(raw) else raw
                val bytes = stream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (out.size() + read > maxResponseBytes) {
                            throw IOException("网页超过 ${maxResponseBytes / 1024 / 1024}MB 限制")
                        }
                        out.write(buffer, 0, read)
                    }
                    out.toByteArray()
                }
                val contentType = connection.contentType.orEmpty()
                val charset = detectCharset(contentType, bytes)
                return String(bytes, charset)
            } finally {
                runCatching { connection.disconnect() }
            }
        }
    }

    private fun detectCharset(contentType: String, bytes: ByteArray): Charset {
        val fromHeader = Regex("charset=([\\w\\-]+)", RegexOption.IGNORE_CASE)
            .find(contentType)?.groupValues?.getOrNull(1)
        val fromMeta = runCatching {
            String(bytes.copyOfRange(0, minOf(bytes.size, 2048)), Charsets.ISO_8859_1)
                .let { Regex("charset=[\"']?([\\w\\-]+)", RegexOption.IGNORE_CASE).find(it)?.groupValues?.getOrNull(1) }
        }.getOrNull()
        val name = (fromHeader ?: fromMeta)?.lowercase()
        return when (name) {
            "gb2312", "gbk", "gb18030" -> Charset.forName("GB18030")
            "utf-8", "utf8" -> Charsets.UTF_8
            else -> {
                val head = runCatching { String(bytes.copyOfRange(0, minOf(bytes.size, 512)), Charsets.UTF_8) }.getOrDefault("")
                if (head.contains('\uFFFD')) Charset.forName("GB18030") else Charsets.UTF_8
            }
        }
    }

    private fun normalizeFetchUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > 2048) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (uri.host.isNullOrBlank()) return null
        return trimmed
    }

    private data class SearchItem(val title: String, val url: String, val snippet: String)

    private fun parseBingRss(xml: String): List<SearchItem> {
        val items = ArrayList<SearchItem>()
        val itemRegex = Regex("<item>([\\s\\S]*?)</item>", RegexOption.IGNORE_CASE)
        itemRegex.findAll(xml).forEach { match ->
            val block = match.groupValues[1]
            val title = cleanText(extractTag(block, "title"))
            val link = cleanText(extractTag(block, "link"))
            val description = cleanText(extractTag(block, "description"))
            if (title.isNotBlank() && link.isNotBlank()) {
                items.add(SearchItem(title, link, description))
            }
        }
        if (items.isNotEmpty()) return items
        // 少数接口返回 JSON 形式 RSS（如格式被网关改写），做兜底解析
        val jsonTitle = Regex("\"name\"\\s*:\\s*\"([^\"]{3,200})\"")
        val jsonUrl = Regex("\"url\"\\s*:\\s*\"(https?://[^\"]+)\"")
        val titles = jsonTitle.findAll(xml).map { cleanText(it.groupValues[1]) }.toList()
        val urls = jsonUrl.findAll(xml).map { cleanText(it.groupValues[1]) }.toList()
        return titles.zip(urls).map { (t, u) -> SearchItem(t, u, "") }
    }

    private fun parseDuckDuckGo(html: String): List<SearchItem> {
        val items = ArrayList<SearchItem>()
        val linkRegex = Regex(
            "<a[^>]*class=\"[^\"]*result__a[^\"]*\"[^>]*href=\"([^\"]+)\"[^>]*>([\\s\\S]*?)</a>",
            RegexOption.IGNORE_CASE
        )
        val snippetRegex = Regex(
            "<a[^>]*class=\"[^\"]*result__snippet[^\"]*\"[^>]*>([\\s\\S]*?)</a>|<div[^>]*class=\"[^\"]*result__snippet[^\"]*\"[^>]*>([\\s\\S]*?)</div>",
            RegexOption.IGNORE_CASE
        )
        val snippets = snippetRegex.findAll(html).map { cleanText(it.groupValues[1].ifBlank { it.groupValues[2] }) }.toList()
        linkRegex.findAll(html).forEachIndexed { idx, match ->
            var href = decodeHtmlEntities(match.groupValues[1])
            val uddg = Regex("[?&]uddg=([^&]+)").find(href)?.groupValues?.getOrNull(1)
            if (uddg != null) href = runCatching { java.net.URLDecoder.decode(uddg, "UTF-8") }.getOrDefault(href)
            val title = cleanText(match.groupValues[2])
            if (title.isNotBlank() && href.startsWith("http", ignoreCase = true)) {
                items.add(SearchItem(title, href, snippets.getOrElse(idx) { "" }))
            }
        }
        return items
    }

    private fun extractTag(block: String, tag: String): String {
        val cdata = Regex("<$tag[^>]*>\\s*<!\\[CDATA\\[([\\s\\S]*?)]]>\\s*</$tag>", RegexOption.IGNORE_CASE)
            .find(block)?.groupValues?.getOrNull(1)
        if (cdata != null) return cdata
        return Regex("<$tag[^>]*>([\\s\\S]*?)</$tag>", RegexOption.IGNORE_CASE)
            .find(block)?.groupValues?.getOrNull(1).orEmpty()
    }

    private fun extractHtmlTitle(html: String): String =
        cleanText(Regex("<title[^>]*>([\\s\\S]*?)</title>", RegexOption.IGNORE_CASE).find(html)?.groupValues?.getOrNull(1).orEmpty())

    private fun htmlToReadableText(html: String): String {
        var text = html
        text = text.replace(Regex("<!--[\\s\\S]*?-->"), " ")
        text = text.replace(Regex("<(head|title|script|style|noscript|svg|canvas|template)[^>]*>[\\s\\S]*?</\\1>", RegexOption.IGNORE_CASE), " ")
        text = text.replace(Regex("</?(p|div|br|li|tr|h[1-6]|section|article|header|footer|table|ul|ol|blockquote)[^>]*>", RegexOption.IGNORE_CASE), "\n")
        text = text.replace(Regex("<[^>]+>"), " ")
        text = decodeHtmlEntities(text)
        return text.lines()
            .map { it.replace(Regex("[ \\t\\u00A0\\u3000]+"), " ").trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }

    private fun cleanText(raw: String): String {
        val noTags = raw.replace(Regex("<[^>]+>"), " ")
        return decodeHtmlEntities(noTags)
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun decodeHtmlEntities(input: String): String {
        var out = input
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
            .replace("&hellip;", "…")
        val decRegex = Regex("&#(x?)([0-9a-fA-F]+);")
        out = decRegex.replace(out) { match ->
            val hex = match.groupValues[1].isNotEmpty()
            val code = match.groupValues[2].toIntOrNull(if (hex) 16 else 10)
            if (code != null && code in 1..0x10FFFF) String(Character.toChars(code)) else match.value
        }
        val namedRegex = Regex("&([a-zA-Z]{2,8});")
        val common = mapOf(
            "laquo" to "«", "raquo" to "»", "ldquo" to "“", "rdquo" to "”",
            "lsquo" to "‘", "rsquo" to "’", "middot" to "·", "copy" to "©", "reg" to "®"
        )
        return namedRegex.replace(out) { m -> common[m.groupValues[1].lowercase()] ?: m.value }
    }

    private fun hostOf(url: String): String = runCatching { URI(url).host }.getOrNull().orEmpty().ifBlank { "搜索服务" }

    companion object {
        const val MAX_FETCH_TEXT_CHARS = 6000
    }
}