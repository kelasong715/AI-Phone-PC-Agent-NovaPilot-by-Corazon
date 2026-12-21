package com.novapilot.agent.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * OpenAI Realtime 类 WebSocket 的 LlmClient 适配器：
 * - 常驻连接，每轮把引擎的 system 提示写成 session.instructions，把最新观察（文字 + 截图）作为 user message 发送；
 * - 流式接收 response.text.delta，response.done 时拼成完整决策 JSON 交回引擎；
 * - 协程取消/新指令打断时发送 response.cancel，避免旧决策覆盖新指令；
 * - 每 [maxTurnsPerConnection] 轮重连一次，控制服务端上下文体积，避免旧截图干扰当前判断。
 */
class RealtimeLlmClient(
    private val maxTurnsPerConnection: Int = 4,
    private val client: OkHttpClient = defaultHttpClient()
) : LlmClient, AutoCloseable {

    private val requestMutex = Mutex()
    private val lock = Any()

    private var socket: WebSocket? = null
    private var connectingSocket: WebSocket? = null
    private var connectedUrl: String = ""
    private var connectedApiKey: String = ""
    private var connectedSystemPrompt: String = ""
    private var connectedModern: Boolean = false
    private var turnsOnConnection: Int = 0
    private var sessionReady: CompletableDeferred<Unit>? = null

    private var pending: CompletableDeferred<LlmCompletion>? = null
    private var pendingStartedAt: Long = 0L
    private var activeResponseId: String? = null
    private val cancelledResponseIds = LinkedHashSet<String>()
    private val responseText = StringBuilder()
    private var lastFailure: ApiException? = null

    override suspend fun complete(settings: AppSettings, messages: List<ApiMessage>): String =
        completeDetailed(settings, messages).content

    override suspend fun completeDetailed(settings: AppSettings, messages: List<ApiMessage>): LlmCompletion {
        requestMutex.withLock {
            val s = settings.sanitized()
            if (s.liveRealtimeApiKey.isBlank()) {
                throw ApiException(null, "请先在「设置 → 实时互动」填写 Realtime API Key。", false, kind = ApiException.Kind.CONFIG)
            }
            if (s.liveRealtimeModel.isBlank()) {
                throw ApiException(null, "请先填写 Realtime 模型名称。", false, kind = ApiException.Kind.CONFIG)
            }
            RealtimeProtocol.validateBaseUrl(s.liveRealtimeBaseUrl)?.let { error ->
                throw ApiException(null, "$error，请到「设置 → 实时互动」修改。", false, kind = ApiException.Kind.CONFIG)
            }
            if (messages.isEmpty()) {
                throw ApiException(null, "发送给实时模型的消息为空。", false, kind = ApiException.Kind.CONFIG)
            }

            val url = RealtimeProtocol.buildUrl(s.liveRealtimeBaseUrl, s.liveRealtimeModel)
            val systemPrompt = messages.firstOrNull { it.role == "system" }?.content ?: PromptBuilder.SYSTEM_PROMPT
            val latestUser = messages.lastOrNull { it.role == "user" } ?: messages.last()
            val images = buildList {
                latestUser.images.filter { it.base64.isNotBlank() }.forEach { add(it) }
                latestUser.imageBase64?.takeIf { it.isNotBlank() }?.let {
                    add(LlmImage(base64 = it, mimeType = "image/jpeg", label = "screen"))
                }
            }

            val modern = RealtimeProtocol.usesModernRealtime(s.liveRealtimeModel)
            ensureConnected(
                url = url,
                apiKey = s.liveRealtimeApiKey,
                systemPrompt = systemPrompt,
                modern = modern,
                forceReconnect = synchronized(lock) { turnsOnConnection >= maxTurnsPerConnection.coerceAtLeast(1) }
            )

            val deferred = CompletableDeferred<LlmCompletion>()
            val startedAt = System.currentTimeMillis()
            val ws = synchronized(lock) {
                val previous = pending
                if (previous != null && !previous.isCompleted) {
                    previous.completeExceptionally(
                        ApiException(null, "新的实时请求已开始，旧请求被取消。", true, kind = ApiException.Kind.NETWORK)
                    )
                }
                pending = deferred
                pendingStartedAt = startedAt
                activeResponseId = null
                responseText.clear()
                lastFailure = null
                if (turnsOnConnection >= maxTurnsPerConnection.coerceAtLeast(1)) {
                    turnsOnConnection = 0
                }
                turnsOnConnection += 1
                socket
            } ?: throw ApiException(null, "Realtime 连接已断开，请重试。", true, kind = ApiException.Kind.NETWORK)

            val userItem = RealtimeProtocol.buildUserItem(latestUser.content, images).toString()
            val responseCreate = RealtimeProtocol.buildResponseCreate(modern).toString()
            if (!ws.send(userItem) || !ws.send(responseCreate)) {
                failConnection(ws, ApiException(null, "发送实时请求失败，连接可能已断开。", true, kind = ApiException.Kind.NETWORK))
                throw ApiException(null, "发送实时请求失败，连接已断开。", true, kind = ApiException.Kind.NETWORK)
            }

            return try {
                val timeoutMs = s.requestTimeoutSec.coerceIn(15, 300) * 1000L
                val completion = withTimeout(timeoutMs) { deferred.await() }
                val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
                LlmCompletion(completion.content, completion.usage, elapsed)
            } catch (e: TimeoutCancellationException) {
                cancelActiveResponse()
                closeSocket()
                throw ApiException(
                    null,
                    "实时模型超过 ${s.requestTimeoutSec} 秒未返回决策，已中止本轮；请检查网络、模型名或 Realtime 中转是否支持该协议。",
                    retryable = true,
                    kind = ApiException.Kind.NETWORK
                )
            } catch (e: CancellationException) {
                cancelActiveResponse()
                throw e
            } catch (e: ApiException) {
                // 非重试错误（例如模型名错误、鉴权失败）不需要保留坏连接
                if (!e.retryable) closeSocket()
                throw e
            }
        }
    }

    /** 新语音/文字指令打断时调用：通知服务端取消当前响应，立即释放等待中的轮次。 */
    fun cancelActiveResponse() {
        val deferred: CompletableDeferred<LlmCompletion>?
        val ws: WebSocket?
        synchronized(lock) {
            deferred = pending
            pending = null
            activeResponseId?.let { cancelledResponseIds.add(it) }
            activeResponseId = null
            responseText.clear()
            ws = socket
        }
        if (deferred != null && !deferred.isCompleted) {
            runCatching { ws?.send(RealtimeProtocol.buildResponseCancel().toString()) }
            deferred.cancel()
        }
    }

    suspend fun testConnection(settings: AppSettings): ConnectionTestResult {
        val startedAt = System.currentTimeMillis()
        return try {
            val s = settings.sanitized()
            val reply = complete(
                s,
                listOf(
                    ApiMessage("system", "You are a connection test assistant. Reply with exactly: OK"),
                    ApiMessage("user", "Reply with exactly: OK")
                )
            )
            ConnectionTestResult(
                success = true,
                message = reply.trim().take(80).ifBlank { "OK" },
                latencyMs = System.currentTimeMillis() - startedAt
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            ConnectionTestResult(false, e.friendlyMessage(), System.currentTimeMillis() - startedAt)
        } catch (t: Throwable) {
            ConnectionTestResult(false, "连接测试失败：${t.message ?: t.javaClass.simpleName}", System.currentTimeMillis() - startedAt)
        }
    }

    override fun close() {
        synchronized(lock) {
            pending?.completeExceptionally(ApiException(null, "Realtime 连接已关闭。", false, kind = ApiException.Kind.CONFIG))
            pending = null
            sessionReady?.completeExceptionally(ApiException(null, "Realtime 连接已关闭。", false, kind = ApiException.Kind.CONFIG))
            sessionReady = null
        }
        closeSocket()
        runCatching { client.dispatcher.executorService.shutdown() }
        runCatching { client.connectionPool.evictAll() }
    }

    private suspend fun ensureConnected(
        url: String,
        apiKey: String,
        systemPrompt: String,
        modern: Boolean,
        forceReconnect: Boolean
    ) {
        val needsReconnect = synchronized(lock) {
            socket == null || forceReconnect || connectedUrl != url ||
                connectedApiKey != apiKey || connectedSystemPrompt != systemPrompt ||
                connectedModern != modern
        }
        if (!needsReconnect) return

        closeSocket()

        val ready = CompletableDeferred<Unit>()
        synchronized(lock) {
            sessionReady = ready
            lastFailure = null
            responseText.clear()
            activeResponseId = null
            turnsOnConnection = 0
        }

        val requestBuilder = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
        if (!modern) {
            // Realtime beta 协议（gpt-4o-realtime-preview 等）需要该请求头；GA 模型（gpt-realtime*）不发送
            requestBuilder.header("OpenAI-Beta", "realtime=v1")
        }
        val request = requestBuilder.build()
        val ws = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val sent = runCatching {
                    webSocket.send(RealtimeProtocol.buildSessionUpdate(systemPrompt, modern).toString())
                }.getOrDefault(false)
                if (!sent) {
                    failConnection(
                        webSocket,
                        ApiException(null, "无法向 Realtime 服务发送会话配置。", true, kind = ApiException.Kind.NETWORK)
                    )
                    return
                }
                synchronized(lock) {
                    if (sessionReady === ready && socket == null) {
                        socket = webSocket
                        connectedUrl = url
                        connectedApiKey = apiKey
                        connectedSystemPrompt = systemPrompt
                        connectedModern = modern
                        turnsOnConnection = 0
                        connectingSocket = null
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleMessage(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val code = response?.code
                val detail = t.message ?: t.javaClass.simpleName
                val message = when (code) {
                    401 -> "Realtime 鉴权失败（HTTP 401），请检查 Realtime API Key。"
                    403 -> "没有权限访问该 Realtime 接口或模型（HTTP 403）。"
                    404 -> "Realtime 地址或模型不存在（HTTP 404），请检查地址和模型名。"
                    429 -> "Realtime 请求过于频繁或额度不足（HTTP 429）。"
                    null -> "Realtime 连接中断：$detail"
                    else -> "Realtime 握手失败（HTTP $code）：$detail"
                }
                val retryable = code == null || code == 408 || code == 429 || code >= 500
                failConnection(
                    webSocket,
                    ApiException(
                        statusCode = code,
                        providerMessage = message,
                        retryable = retryable,
                        kind = if (retryable) ApiException.Kind.NETWORK else ApiException.Kind.API
                    )
                )
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                failConnection(
                    webSocket,
                    ApiException(
                        null,
                        "Realtime 连接被服务端关闭（$code${if (reason.isNotBlank()) "：$reason" else ""}）。",
                        retryable = true,
                        kind = ApiException.Kind.NETWORK
                    )
                )
            }
        })

        synchronized(lock) {
            if (sessionReady === ready) connectingSocket = ws
        }

        try {
            // 官方在 session.update 后会回 session.updated；部分中转不回该事件，最多等 5 秒后照常继续
            withTimeoutOrNull(5_000L) { ready.await() }
            // 若等待期间已经收到错误事件，这里会抛出
            synchronized(lock) { lastFailure }?.let { throw it }
            val established = synchronized(lock) { sessionReady !== ready || socket != null }
            if (!established) {
                runCatching { ws.cancel() }
                throw ApiException(
                    null,
                    "连接 Realtime 接口超时，请检查网络与接口地址是否正确。",
                    retryable = true,
                    kind = ApiException.Kind.NETWORK
                )
            }
        } catch (e: CancellationException) {
            runCatching { ws.cancel() }
            throw e
        } catch (e: ApiException) {
            runCatching { ws.cancel() }
            throw e
        }
    }

    private fun handleMessage(raw: String) {
        val type = runCatching { JSONObject(raw).optString("type") }.getOrNull().orEmpty()
        when (type) {
            "session.updated" -> {
                synchronized(lock) { sessionReady?.complete(Unit) }
                return
            }
            "response.created" -> {
                val id = runCatching { JSONObject(raw).optJSONObject("response")?.optString("id") }.getOrNull().orEmpty()
                if (id.isNotBlank()) {
                    synchronized(lock) {
                        if (pending != null && activeResponseId == null && id !in cancelledResponseIds) {
                            activeResponseId = id
                        }
                    }
                }
                return
            }
        }

        when (val event = RealtimeProtocol.parseServerEvent(raw)) {
            is RealtimeEvent.TextDelta -> {
                val eventId = runCatching {
                    JSONObject(raw).optString("response_id").ifBlank {
                        JSONObject(raw).optJSONObject("response")?.optString("id").orEmpty()
                    }
                }.getOrNull().orEmpty()
                synchronized(lock) {
                    if (pending == null) return
                    if (eventId.isNotBlank() && eventId in cancelledResponseIds) return
                    if (eventId.isNotBlank()) {
                        if (activeResponseId == null) activeResponseId = eventId
                        if (activeResponseId != eventId) return
                    }
                    responseText.append(event.delta)
                }
            }

            is RealtimeEvent.ResponseDone -> {
                val eventId = runCatching {
                    JSONObject(raw).optString("response_id").ifBlank {
                        JSONObject(raw).optJSONObject("response")?.optString("id").orEmpty()
                    }
                }.getOrNull().orEmpty()
                val deferred: CompletableDeferred<LlmCompletion>?
                val completion: LlmCompletion?
                synchronized(lock) {
                    if (eventId.isNotBlank() && eventId in cancelledResponseIds) {
                        cancelledResponseIds.remove(eventId)
                        return
                    }
                    if (activeResponseId != null && eventId.isNotBlank() && eventId != activeResponseId) return
                    deferred = pending
                    if (deferred == null) return
                    val streamed = responseText.toString()
                    val finalText = streamed.ifBlank { event.text }
                    pending = null
                    activeResponseId = null
                    responseText.clear()
                    completion = LlmCompletion(
                        content = finalText,
                        usage = event.usage,
                        latencyMs = (System.currentTimeMillis() - pendingStartedAt).coerceAtLeast(0L)
                    )
                }
                if (deferred != null && completion != null && !deferred.isCompleted) {
                    if (completion.content.isBlank()) {
                        deferred.completeExceptionally(
                            ApiException(null, "Realtime 服务返回了空决策，请换一个支持视觉文本输出的 Realtime 模型。", true, kind = ApiException.Kind.API)
                        )
                    } else {
                        deferred.complete(completion)
                    }
                }
            }

            is RealtimeEvent.ServerError -> {
                val error = realtimeError(event.message, event.code)
                val handled = synchronized(lock) {
                    val p = pending
                    val ready = sessionReady
                    if (p != null && !p.isCompleted) {
                        pending = null
                        p.completeExceptionally(error)
                        true
                    } else if (ready != null && !ready.isCompleted) {
                        lastFailure = error
                        ready.completeExceptionally(error)
                        true
                    } else {
                        lastFailure = error
                        false
                    }
                }
                if (!handled) {
                    // 会话级错误没有等待者时，主动关掉可能已失效的连接
                    synchronized(lock) { socket }?.let { ws ->
                        if (!error.retryable) failConnection(ws, error)
                    }
                }
            }

            RealtimeEvent.Ignored -> Unit
        }
    }

    private fun realtimeError(message: String, code: String): ApiException {
        val lower = "$code $message".lowercase(Locale.ROOT)
        val hint = when {
            lower.contains("image") || lower.contains("vision") || lower.contains("multimodal") ||
                message.contains("图片") || message.contains("视觉") ->
                "（当前 Realtime 模型或中转可能不支持图片输入，请换支持视觉的 Realtime 模型，或在设置中切换「兼容极速」路线）"
            lower.contains("modalities") || lower.contains("text") && lower.contains("audio") ->
                "（该 Realtime 接口可能只支持 audio+text 输出；请确认模型支持 text 模态，或切换「兼容极速」路线）"
            else -> ""
        }
        val fatal = listOf(
            "invalid_api_key", "unauthorized", "authentication", "invalid_model", "model_not_found",
            "permission", "forbidden", "not_found", "does_not_exist", "unsupported"
        ).any { lower.contains(it) }
        return ApiException(
            statusCode = null,
            providerMessage = "Realtime 接口错误：${message.take(220)}$hint",
            retryable = !fatal,
            kind = if (fatal) ApiException.Kind.CONFIG else ApiException.Kind.API
        )
    }

    private fun failConnection(webSocket: WebSocket, error: ApiException) {
        val deferred: CompletableDeferred<LlmCompletion>?
        val ready: CompletableDeferred<Unit>?
        synchronized(lock) {
            // 旧连接的迟到回调不能影响已经建立的新连接及其等待中的请求
            if (socket != null && socket !== webSocket && connectingSocket !== webSocket) return
            if (socket === webSocket) {
                socket = null
                connectedUrl = ""
                connectedSystemPrompt = ""
                connectedModern = false
                turnsOnConnection = 0
            }
            if (connectingSocket === webSocket) connectingSocket = null
            deferred = pending
            pending = null
            ready = sessionReady
            activeResponseId = null
            responseText.clear()
            if (!error.retryable) lastFailure = error
        }
        if (ready != null && !ready.isCompleted) ready.completeExceptionally(error)
        if (deferred != null && !deferred.isCompleted) deferred.completeExceptionally(error)
        runCatching { webSocket.cancel() }
    }

    private fun closeSocket() {
        val active: WebSocket?
        val connecting: WebSocket?
        val ready: CompletableDeferred<Unit>?
        val deferred: CompletableDeferred<LlmCompletion>?
        synchronized(lock) {
            active = socket
            connecting = connectingSocket
            socket = null
            connectingSocket = null
            connectedUrl = ""
            connectedApiKey = ""
            connectedSystemPrompt = ""
            connectedModern = false
            turnsOnConnection = 0
            ready = sessionReady
            sessionReady = null
            deferred = pending
            pending = null
            activeResponseId = null
            responseText.clear()
        }
        runCatching { active?.close(1000, "client reconnect") }
        runCatching { connecting?.cancel() }
        if (ready != null && !ready.isCompleted) {
            ready.completeExceptionally(ApiException(null, "Realtime 连接已重置。", true, kind = ApiException.Kind.NETWORK))
        }
        if (deferred != null && !deferred.isCompleted) {
            deferred.completeExceptionally(ApiException(null, "Realtime 连接已重置，请重试当前指令。", true, kind = ApiException.Kind.NETWORK))
        }
    }

    companion object {
        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}