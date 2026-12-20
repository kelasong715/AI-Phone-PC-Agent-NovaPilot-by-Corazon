package com.novapilot.agent.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.GZIPInputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class LlmCompletion(
    val content: String,
    val usage: TokenUsage = TokenUsage.ZERO,
    val latencyMs: Long = 0L
)

interface LlmClient {
    suspend fun complete(settings: AppSettings, messages: List<ApiMessage>): String

    /** 带 Token 用量与耗时的完整回复；旧实现只需实现 [complete]，这里会给出零用量兜底。 */
    suspend fun completeDetailed(settings: AppSettings, messages: List<ApiMessage>): LlmCompletion {
        val startedAt = System.currentTimeMillis()
        val content = complete(settings, messages)
        return LlmCompletion(content, TokenUsage.ZERO, System.currentTimeMillis() - startedAt)
    }
}

class ApiException(
    val statusCode: Int?,
    val providerMessage: String,
    val retryable: Boolean,
    val retryAfterSeconds: Long? = null,
    val kind: Kind = Kind.API
) : Exception(providerMessage) {
    enum class Kind { API, NETWORK, FORMAT, CONFIG }

    fun friendlyMessage(): String = when (kind) {
        Kind.CONFIG, Kind.NETWORK, Kind.FORMAT -> providerMessage
        Kind.API -> when (statusCode) {
            400 -> "请求被拒绝（HTTP 400）：$providerMessage"
            401 -> "API Key 无效或已过期（HTTP 401）。请在「设置」中检查 API Key。"
            402 -> "账户余额不足或需要付费（HTTP 402）。请充值或切换到备用接口。"
            403 -> "没有权限访问该接口或模型（HTTP 403）。请检查 API Key 权限、模型名称或账户状态。"
            404 -> "接口地址或模型不存在（HTTP 404）。请检查 Base URL 与模型名称。"
            408 -> "模型服务响应超时（HTTP 408），请稍后重试。"
            413 -> "请求内容过长（HTTP 413）。可以关闭视觉模式或减少任务复杂度后重试。"
            429 -> "请求过于频繁或账户额度不足（HTTP 429）：${providerMessage.take(160)}"
            in 500..599 -> "模型服务暂时不可用（HTTP $statusCode）${if (providerMessage.isNotBlank()) "：${providerMessage.take(160)}" else ""}"
            else -> "API 请求失败（HTTP ${statusCode ?: "?"}）：${providerMessage.take(200)}"
        }
    }

    /** 仅在随请求附带了图片时用于判断“当前模型不支持视觉输入”。 */
    fun isLikelyVisionUnsupported(): Boolean {
        if (statusCode != 400 && statusCode != 415 && statusCode != 422) return false
        val text = providerMessage.lowercase()
        return listOf(
            "image", "vision", "multimodal", "multi-modal", "image_url", "image input",
            "visual", "图片", "图像", "视觉", "多模态"
        ).any { text.contains(it) }
    }
}

data class ConnectionTestResult(
    val success: Boolean,
    val message: String,
    val latencyMs: Long
)

data class ModelListResult(
    val success: Boolean,
    val models: List<String>,
    val message: String,
    val latencyMs: Long
)

class ChatApiClient(
    private val connectTimeoutMs: Int = 15_000,
    private val maxResponseBytes: Int = 4 * 1024 * 1024
) : LlmClient {

    override suspend fun complete(settings: AppSettings, messages: List<ApiMessage>): String =
        completeDetailed(settings, messages).content

    override suspend fun completeDetailed(settings: AppSettings, messages: List<ApiMessage>): LlmCompletion {
        val s = settings.sanitized()
        if (s.model.isBlank()) {
            throw ApiException(null, "请先在「设置」中填写模型名称。", retryable = false, kind = ApiException.Kind.CONFIG)
        }
        if (s.apiKey.isBlank()) {
            throw ApiException(null, "请先在「设置」中填写 API Key。", retryable = false, kind = ApiException.Kind.CONFIG)
        }
        val urlError = UrlNormalizer.validate(s.baseUrl)
        if (urlError != null) {
            throw ApiException(null, "$urlError，请到「设置」中修改。", retryable = false, kind = ApiException.Kind.CONFIG)
        }
        if (messages.isEmpty()) {
            throw ApiException(null, "发送给模型的消息为空。", retryable = false, kind = ApiException.Kind.CONFIG)
        }
        val endpoint = s.endpoint
        val payload = buildRequestBody(s, messages).toString()
        val startedAt = System.currentTimeMillis()
        val reply = executeCancellable(s, endpoint, payload)
        return LlmCompletion(reply.content, reply.usage, System.currentTimeMillis() - startedAt)
    }

    suspend fun testConnection(settings: AppSettings): ConnectionTestResult {
        val start = System.currentTimeMillis()
        return try {
            val reply = complete(
                settings.sanitized(),
                listOf(
                    ApiMessage("system", "You are a connection test assistant."),
                    ApiMessage("user", "Reply with exactly: OK")
                )
            )
            ConnectionTestResult(
                success = true,
                message = reply.trim().take(80).ifBlank { "OK" },
                latencyMs = System.currentTimeMillis() - start
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            ConnectionTestResult(false, e.friendlyMessage(), System.currentTimeMillis() - start)
        } catch (e: Throwable) {
            ConnectionTestResult(
                false,
                "连接测试失败：${e.message ?: e.javaClass.simpleName}",
                System.currentTimeMillis() - start
            )
        }
    }

    /**
     * 一键扫描当前接口的可用模型：GET {Base URL}/models，使用这套接口自己的 API Key。
     * 扫描模型不需要先填写模型名称；返回结果按名称排序去重后交给用户点选。
     */
    suspend fun listModels(settings: AppSettings): ModelListResult {
        val start = System.currentTimeMillis()
        val s = settings.sanitized()
        if (s.apiKey.isBlank()) {
            return ModelListResult(
                success = false,
                models = emptyList(),
                message = "请先填写这套接口的 API Key，再点「一键扫描模型」。",
                latencyMs = elapsedSince(start)
            )
        }
        val urlError = UrlNormalizer.validate(s.baseUrl)
        if (urlError != null) {
            return ModelListResult(
                success = false,
                models = emptyList(),
                message = "$urlError，请先检查 Base URL。",
                latencyMs = elapsedSince(start)
            )
        }
        val endpoint = UrlNormalizer.modelsEndpoint(s.baseUrl)
        return try {
            val body = executeModelsCancellable(s, endpoint)
            when (val parsed = ApiResponseParser.parseModelList(body)) {
                is ModelListParseResult.Success -> ModelListResult(
                    success = true,
                    models = parsed.models,
                    message = "共找到 ${parsed.models.size} 个可用模型，点一下即可填入模型名称。",
                    latencyMs = elapsedSince(start)
                )
                is ModelListParseResult.Failure -> ModelListResult(
                    success = false,
                    models = emptyList(),
                    message = parsed.message,
                    latencyMs = elapsedSince(start)
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            ModelListResult(
                success = false,
                models = emptyList(),
                message = friendlyModelsError(e),
                latencyMs = elapsedSince(start)
            )
        } catch (e: Throwable) {
            ModelListResult(
                success = false,
                models = emptyList(),
                message = "扫描模型失败：${e.message ?: e.javaClass.simpleName}",
                latencyMs = elapsedSince(start)
            )
        }
    }

    private fun friendlyModelsError(e: ApiException): String = when {
        e.kind != ApiException.Kind.API -> e.friendlyMessage()
        e.statusCode == 404 ->
            "接口返回 HTTP 404：该服务可能不支持 /models 模型列表接口，或 Base URL 不正确。" +
                "请检查 Base URL（一般以 /v1 结尾、不要带 /chat/completions），也可以继续手动填写模型名称。"
        e.statusCode == 405 || e.statusCode == 501 ->
            "该服务不支持 /models 模型列表接口（HTTP ${e.statusCode}），请手动填写模型名称。"
        else -> e.friendlyMessage()
    }

    private fun elapsedSince(start: Long): Long = System.currentTimeMillis() - start

    private suspend fun executeModelsCancellable(
        settings: AppSettings,
        endpoint: String
    ): String {
        return suspendCancellableCoroutine { cont ->
            val connectionRef = AtomicReference<HttpURLConnection?>(null)
            val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                try {
                    val content = performModelsHttp(settings, endpoint, connectionRef)
                    if (cont.isActive) cont.resume(content)
                } catch (e: CancellationException) {
                    // 上游取消：不恢复 continuation
                } catch (e: ApiException) {
                    if (cont.isActive) cont.resumeWithException(e)
                } catch (t: Throwable) {
                    if (cont.isActive) {
                        cont.resumeWithException(
                            ApiException(
                                null,
                                "连接模型服务失败：${t.message ?: t.javaClass.simpleName}",
                                retryable = true,
                                kind = ApiException.Kind.NETWORK
                            )
                        )
                    }
                }
            }
            cont.invokeOnCancellation {
                worker.cancel()
                runCatching { connectionRef.get()?.disconnect() }
            }
        }
    }

    private fun performModelsHttp(
        settings: AppSettings,
        initialEndpoint: String,
        connectionRef: AtomicReference<HttpURLConnection?>
    ): String {
        var currentEndpoint = initialEndpoint
        var redirects = 0
        // 扫描模型是轻量查询：读取超时最多 60 秒，避免界面长时间等待
        val readTimeoutMs = settings.requestTimeoutSec.coerceIn(15, 60) * 1000

        while (true) {
            val connection: HttpURLConnection = try {
                URL(currentEndpoint).openConnection() as HttpURLConnection
            } catch (e: Exception) {
                throw ApiException(
                    null,
                    "Base URL 格式不正确：${e.message ?: "无法创建连接"}",
                    retryable = false,
                    kind = ApiException.Kind.CONFIG
                )
            }
            connectionRef.set(connection)
            try {
                connection.requestMethod = "GET"
                connection.connectTimeout = connectTimeoutMs
                connection.readTimeout = readTimeoutMs
                connection.doOutput = false
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.setRequestProperty("Authorization", "Bearer ${settings.apiKey}")
                connection.setRequestProperty("Accept", "application/json")
                connection.setRequestProperty("User-Agent", "NovaPilot/1.5 (Android)")

                val code = connection.responseCode
                val retryAfter = parseRetryAfter(connection.getHeaderField("Retry-After"))

                if (code in 300..399) {
                    val location = connection.getHeaderField("Location")
                    if ((code == 307 || code == 308) && !location.isNullOrBlank() && redirects < 2) {
                        val resolved = runCatching { URL(URL(currentEndpoint), location).toString() }.getOrNull()
                        if (resolved != null &&
                            (resolved.startsWith("http://", ignoreCase = true) ||
                                resolved.startsWith("https://", ignoreCase = true))
                        ) {
                            currentEndpoint = resolved
                            redirects++
                            continue
                        }
                    }
                    throw ApiException(
                        code,
                        "接口返回了重定向（HTTP $code）。请将 Base URL 改为最终接口地址，末尾无需写 /models。",
                        retryable = false,
                        retryAfterSeconds = retryAfter
                    )
                }

                val body = readResponseBody(connection, code)
                if (code !in 200..299) {
                    val message = ApiResponseParser.extractErrorMessage(body, "服务端返回 HTTP $code")
                    val retryable = code == 408 || code == 429 || code in 500..599
                    throw ApiException(
                        statusCode = code,
                        providerMessage = message,
                        retryable = retryable,
                        retryAfterSeconds = retryAfter
                    )
                }
                return body
            } catch (e: ApiException) {
                throw e
            } catch (e: SocketTimeoutException) {
                throw ApiException(
                    null,
                    "扫描模型超时：服务在 ${readTimeoutMs / 1000} 秒内没有响应。请检查网络后重试。",
                    retryable = true,
                    kind = ApiException.Kind.NETWORK
                )
            } catch (e: UnknownHostException) {
                throw ApiException(
                    null,
                    "无法解析域名「${e.message.orEmpty()}」，请检查网络或 Base URL。",
                    retryable = true,
                    kind = ApiException.Kind.NETWORK
                )
            } catch (e: ConnectException) {
                throw ApiException(
                    null,
                    "无法连接到 API 服务（${e.message ?: "连接被拒绝"}）。请检查网络、Base URL 或本地服务是否已启动。",
                    retryable = true,
                    kind = ApiException.Kind.NETWORK
                )
            } catch (e: IOException) {
                throw ApiException(
                    null,
                    "网络请求中断：${e.message ?: "IO 异常"}。请检查网络连接后重试。",
                    retryable = true,
                    kind = ApiException.Kind.NETWORK
                )
            } finally {
                connectionRef.compareAndSet(connection, null)
                runCatching { connection.disconnect() }
            }
        }
    }

    private data class HttpReply(val content: String, val usage: TokenUsage)

    private suspend fun executeCancellable(
        settings: AppSettings,
        endpoint: String,
        payload: String
    ): HttpReply {
        return suspendCancellableCoroutine { cont ->
            val connectionRef = AtomicReference<HttpURLConnection?>(null)
            val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                try {
                    val content = performHttp(settings, endpoint, payload, connectionRef)
                    if (cont.isActive) cont.resume(content)
                } catch (e: CancellationException) {
                    // 上游取消：不恢复 continuation
                } catch (e: ApiException) {
                    if (cont.isActive) cont.resumeWithException(e)
                } catch (t: Throwable) {
                    if (cont.isActive) {
                        cont.resumeWithException(
                            ApiException(
                                null,
                                "连接模型服务失败：${t.message ?: t.javaClass.simpleName}",
                                retryable = true,
                                kind = ApiException.Kind.NETWORK
                            )
                        )
                    }
                }
            }
            cont.invokeOnCancellation {
                worker.cancel()
                runCatching { connectionRef.get()?.disconnect() }
            }
        }
    }

    private fun performHttp(
        settings: AppSettings,
        initialEndpoint: String,
        payload: String,
        connectionRef: AtomicReference<HttpURLConnection?>
    ): HttpReply {
        val bytes = payload.toByteArray(Charsets.UTF_8)
        var currentEndpoint = initialEndpoint
        var redirects = 0
        val readTimeoutMs = settings.requestTimeoutSec.coerceIn(15, 300) * 1000

        while (true) {
            val connection: HttpURLConnection = try {
                URL(currentEndpoint).openConnection() as HttpURLConnection
            } catch (e: Exception) {
                throw ApiException(
                    null,
                    "Base URL 格式不正确：${e.message ?: "无法创建连接"}",
                    retryable = false,
                    kind = ApiException.Kind.CONFIG
                )
            }
            connectionRef.set(connection)
            try {
                connection.requestMethod = "POST"
                connection.connectTimeout = connectTimeoutMs
                connection.readTimeout = readTimeoutMs
                connection.doOutput = true
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.setRequestProperty("Authorization", "Bearer ${settings.apiKey}")
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.setRequestProperty("Accept", "application/json")
                connection.setRequestProperty("User-Agent", "NovaPilot/1.5 (Android)")
                // 不使用 setFixedLengthStreamingMode：JDK 的 HttpURLConnection 在该模式下读取 401 响应时
                // 可能丢弃 errorStream，导致丢失服务端错误信息；默认缓冲模式会自动带上 Content-Length。

                connection.outputStream.use { out -> out.write(bytes) }

                val code = connection.responseCode
                val retryAfter = parseRetryAfter(connection.getHeaderField("Retry-After"))

                if (code in 300..399) {
                    val location = connection.getHeaderField("Location")
                    if ((code == 307 || code == 308) && !location.isNullOrBlank() && redirects < 2) {
                        val resolved = runCatching { URL(URL(currentEndpoint), location).toString() }.getOrNull()
                        if (resolved != null &&
                            (resolved.startsWith("http://", ignoreCase = true) ||
                                resolved.startsWith("https://", ignoreCase = true))
                        ) {
                            currentEndpoint = resolved
                            redirects++
                            continue
                        }
                    }
                    throw ApiException(
                        code,
                        "接口返回了重定向（HTTP $code）。请将 Base URL 改为最终接口地址，末尾无需写 /chat/completions。",
                        retryable = false,
                        retryAfterSeconds = retryAfter
                    )
                }

                val body = readResponseBody(connection, code)
                if (code !in 200..299) {
                    val message = ApiResponseParser.extractErrorMessage(body, "服务端返回 HTTP $code")
                    val retryable = code == 408 || code == 429 || code in 500..599
                    throw ApiException(
                        statusCode = code,
                        providerMessage = message,
                        retryable = retryable,
                        retryAfterSeconds = retryAfter
                    )
                }

                return when (val parsed = ApiResponseParser.parseSuccess(body)) {
                    is ApiParseResult.Success -> HttpReply(parsed.content, parsed.usage)
                    is ApiParseResult.Failure -> throw ApiException(
                        statusCode = code,
                        providerMessage = parsed.message,
                        retryable = parsed.retryable,
                        kind = ApiException.Kind.FORMAT
                    )
                }
            } catch (e: ApiException) {
                throw e
            } catch (e: SocketTimeoutException) {
                throw ApiException(
                    null,
                    "请求超时：模型服务在 ${settings.requestTimeoutSec.coerceIn(15, 300)} 秒内没有响应。可在设置中调大超时时间。",
                    retryable = true,
                    kind = ApiException.Kind.NETWORK
                )
            } catch (e: UnknownHostException) {
                throw ApiException(
                    null,
                    "无法解析域名「${e.message.orEmpty()}」，请检查网络或 Base URL。",
                    retryable = true,
                    kind = ApiException.Kind.NETWORK
                )
            } catch (e: ConnectException) {
                throw ApiException(
                    null,
                    "无法连接到 API 服务（${e.message ?: "连接被拒绝"}）。请检查网络、Base URL 或本地服务是否已启动。",
                    retryable = true,
                    kind = ApiException.Kind.NETWORK
                )
            } catch (e: IOException) {
                throw ApiException(
                    null,
                    "网络请求中断：${e.message ?: "IO 异常"}。请检查网络连接后重试。",
                    retryable = true,
                    kind = ApiException.Kind.NETWORK
                )
            } finally {
                connectionRef.compareAndSet(connection, null)
                runCatching { connection.disconnect() }
            }
        }
    }

    private fun readResponseBody(connection: HttpURLConnection, code: Int): String {
        val raw = if (code in 200..299) connection.inputStream else connection.errorStream
            ?: return ""
        val gzip = connection.getHeaderField("Content-Encoding")?.contains("gzip", ignoreCase = true) == true
        val stream = if (gzip) GZIPInputStream(raw) else raw
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (out.size() + read > maxResponseBytes) {
                    throw ApiException(
                        null,
                        "模型响应超过 ${maxResponseBytes / 1024 / 1024}MB 限制，已中止读取。",
                        retryable = false,
                        kind = ApiException.Kind.FORMAT
                    )
                }
                out.write(buffer, 0, read)
            }
            return out.toByteArray().toString(Charsets.UTF_8)
        }
    }

    private fun parseRetryAfter(header: String?): Long? {
        val value = header?.trim().orEmpty()
        if (value.isEmpty()) return null
        return value.toLongOrNull()?.takeIf { it > 0 }?.coerceAtMost(60L)
    }

    companion object {
        fun supportsTemperature(model: String): Boolean {
            val m = model.trim().lowercase()
            if (m.startsWith("o1") || m.startsWith("o3") || m.startsWith("o4") || m.startsWith("gpt-5")) {
                return false
            }
            return !(m.contains("reasoner") || m.contains("thinking") || m.contains("qwq"))
        }

        fun buildRequestBody(settings: AppSettings, messages: List<ApiMessage>): JSONObject {
            val msgArray = JSONArray()
            messages.forEach { message ->
                val item = JSONObject()
                item.put("role", message.role)
                val allImages = ArrayList<LlmImage>(message.images.size + 1)
                message.images.forEach { img ->
                    if (img.base64.isNotBlank()) allImages.add(img)
                }
                // 兼容旧版单张截屏字段：用户附图在前，当前屏幕截图在后
                val legacy = message.imageBase64?.takeIf { it.isNotBlank() }
                if (legacy != null) {
                    allImages.add(LlmImage(base64 = legacy, mimeType = "image/jpeg", label = "screen"))
                }
                if (allImages.isEmpty()) {
                    item.put("content", message.content)
                } else {
                    val parts = JSONArray()
                    parts.put(
                        JSONObject()
                            .put("type", "text")
                            .put("text", message.content)
                    )
                    allImages.forEach { img ->
                        val mime = img.mimeType.trim().ifBlank { "image/jpeg" }
                        parts.put(
                            JSONObject()
                                .put("type", "image_url")
                                .put(
                                    "image_url",
                                    JSONObject()
                                        .put("url", "data:$mime;base64,${img.base64}")
                                        .put("detail", "auto")
                                )
                        )
                    }
                    item.put("content", parts)
                }
                msgArray.put(item)
            }
            val body = JSONObject()
            body.put("model", settings.model.trim())
            body.put("messages", msgArray)
            body.put("stream", false)
            if (supportsTemperature(settings.model)) {
                body.put("temperature", settings.temperature.coerceIn(0.0, 1.0))
            }
            return body
        }
    }
}