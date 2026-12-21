package com.novapilot.agent.core

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Base64
import androidx.core.content.ContextCompat
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * 火山引擎「豆包流式语音识别模型 2.0」实时识别（v1.8.5）：
 * - WebSocket：wss://openspeech.bytedance.com/api/v3/speech-to-text/realtime
 * - 握手头：X-Api-Key: <控制台获取的 API Key>
 * - 连接后发送 session.create（16kHz 单声道 16-bit PCM、server_vad 800ms），
 *   服务端返回 partial / completed 事件，中文识别准确率明显高于离线小模型；
 * - 与 Vosk 相同的生命周期：start / restart / pause / resume / resumeWithPreroll / stop；
 * - 鉴权失败或多次连接失败时通过 onFatal 通知 LiveController 自动回退内置离线中文。
 */
class DoubaoVoiceRecognizer(
    private val context: Context,
    private val apiKey: String,
    private val endpoint: String = LiveVoiceEngine.DOUBAO_REALTIME_ENDPOINT,
    private val model: String = LiveVoiceEngine.DOUBAO_REALTIME_MODEL,
    private val onPartial: (String) -> Unit,
    private val onFinal: (String) -> Unit,
    private val onListeningChanged: (Boolean) -> Unit,
    private val onError: (String) -> Unit,
    private val onFatal: (String) -> Unit = onError
) : LiveVoiceInput {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val sequence = AtomicLong(0L)

    @Volatile private var generation: Int = 0
    @Volatile private var wanted: Boolean = false
    @Volatile private var paused: Boolean = false
    @Volatile private var sessionReady: Boolean = false
    @Volatile private var listeningFlag: Boolean = false
    @Volatile private var webSocket: WebSocket? = null
    @Volatile private var audioRecord: AudioRecord? = null
    @Volatile private var pendingPreroll: ShortArray? = null

    private var audioThread: Thread? = null
    private var retryCount: Int = 0
    private var lastReportedError: String = ""
    private var exhausted: Boolean = false
    private var retryScheduledForGen: Int = -1

    override fun start() {
        mainHandler.post {
            if (wanted) return@post
            wanted = true
            paused = false
            retryCount = 0
            exhausted = false
            generation += 1
            if (apiKey.isBlank()) {
                wanted = false
                setListening(false)
                onFatal("豆包语音 API Key 未填写，请到「设置 → 实时互动」填写 Key；本次已切换为内置离线中文。")
                return@post
            }
            if (!hasRecordPermission()) {
                wanted = false
                setListening(false)
                reportError("未授予麦克风权限，无法使用豆包语音；请点击实时页的「开启语音」授权。")
                return@post
            }
            clearError()
            connect(generation)
        }
    }

    override fun restart() {
        mainHandler.post {
            if (!wanted) {
                start()
                return@post
            }
            paused = false
            retryCount = 0
            exhausted = false
            generation += 1
            clearError()
            closeCurrent(graceful = false)
            setListening(false)
            connect(generation)
        }
    }

    override fun pause() {
        mainHandler.post {
            paused = true
            generation += 1
            closeCurrent(graceful = true)
            setListening(false)
        }
    }

    override fun resume() {
        mainHandler.post {
            if (!wanted || !paused) return@post
            paused = false
            generation += 1
            retryCount = 0
            exhausted = false
            clearError()
            connect(generation)
        }
    }

    override fun resumeWithPreroll(preroll: ShortArray?) {
        mainHandler.post {
            if (!wanted) return@post
            paused = false
            generation += 1
            retryCount = 0
            exhausted = false
            pendingPreroll = preroll?.takeIf { it.isNotEmpty() }
            clearError()
            closeCurrent(graceful = false)
            connect(generation)
        }
    }

    override fun stop() {
        mainHandler.post {
            wanted = false
            paused = false
            generation += 1
            pendingPreroll = null
            closeCurrent(graceful = true)
            setListening(false)
        }
    }

    private fun connect(gen: Int) {
        if (!alive(gen) || exhausted) return
        val safeKey = apiKey.trim()
        val request = runCatching {
            Request.Builder()
                .url(endpoint)
                .header("X-Api-Key", safeKey)
                .header("X-Connect-Id", "nova-${System.currentTimeMillis()}-$gen")
                .build()
        }.getOrElse {
            reportError("豆包语音地址无效：${it.message ?: endpoint}")
            onFatal("豆包语音地址无效，已切换为内置离线中文。")
            return
        }
        val ws = SHARED_CLIENT.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!alive(gen)) {
                    runCatching { webSocket.close(1000, "stale") }
                    return
                }
                runCatching { webSocket.send(buildSessionCreate(gen)) }
                    .onFailure { handleConnectionFailure(gen, "发送会话初始化失败：${it.message ?: "未知错误"}", null) }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!alive(gen)) return
                handleServerEvent(gen, webSocket, text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                runCatching { webSocket.close(1000, null) }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (alive(gen)) {
                    handleConnectionFailure(gen, "豆包语音连接已断开（$code${if (reason.isNotBlank()) " $reason" else ""}）")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!alive(gen)) return
                val code = response?.code
                val detail = when {
                    code == 401 || code == 403 -> "豆包语音鉴权失败（HTTP $code），请检查 API Key 是否正确、是否已开通「豆包流式语音识别模型 2.0」。"
                    code != null -> "豆包语音连接失败（HTTP $code）。"
                    else -> "豆包语音连接失败：${t.message ?: t.javaClass.simpleName}"
                }
                handleConnectionFailure(gen, detail, if (code == 401 || code == 403) "auth" else null)
            }
        })
        webSocket = ws
    }

    private fun buildSessionCreate(gen: Int): String {
        val session = JSONObject().apply {
            put("type", "transcription")
            put("audio", JSONObject().apply {
                put("input", JSONObject().apply {
                    put("format", JSONObject().apply {
                        put("type", "pcm")
                        put("rate", LiveVoiceEngine.DOUBAO_SAMPLE_RATE)
                    })
                    put("transcription", JSONObject().apply {
                        put("model", model)
                        put("delay", LiveVoiceEngine.DOUBAO_REALTIME_DELAY)
                    })
                    put("turn_detection", JSONObject().apply {
                        put("type", "server_vad")
                        put("silence_duration_ms", LiveVoiceEngine.DOUBAO_SILENCE_DURATION_MS)
                    })
                })
            })
        }
        return JSONObject().apply {
            put("type", "session.create")
            put("event_id", nextEventId("create", gen))
            put("session", session)
        }.toString()
    }

    private fun handleServerEvent(gen: Int, ws: WebSocket, raw: String) {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val type = obj.optString("type")
        when {
            type == "session.created" || type == "session.updated" -> {
                if (!sessionReady) {
                    sessionReady = true
                    retryCount = 0
                    clearError()
                    startAudioThread(gen, ws)
                }
            }
            type == "conversation.item.input_audio_transcription.partial" -> {
                val text = VoskTextNormalizer.normalize(
                    obj.optString("partial_transcript").ifBlank { obj.optString("transcript") }
                )
                if (text.isNotEmpty()) {
                    mainHandler.post {
                        if (alive(gen)) {
                            clearError()
                            onPartial(text)
                        }
                    }
                }
            }
            type == "conversation.item.input_audio_transcription.completed" -> {
                val text = VoskTextNormalizer.normalize(
                    obj.optString("transcript").ifBlank { obj.optString("text") }
                )
                if (text.isNotEmpty()) {
                    mainHandler.post {
                        if (alive(gen)) {
                            clearError()
                            onFinal(text)
                        }
                    }
                }
            }
            type == "conversation.item.input_audio_transcription.failed" || type == "error" -> {
                val error = obj.optJSONObject("error")
                val message = error?.optString("message").orEmpty()
                    .ifBlank { obj.optString("message") }
                    .ifBlank { raw.take(160) }
                handleConnectionFailure(gen, "豆包语音服务返回错误：$message")
            }
            type == "session.closed" -> {
                runCatching { ws.close(1000, "closed") }
            }
            else -> Unit
        }
    }

    private fun startAudioThread(gen: Int, ws: WebSocket) {
        val previous = audioThread
        audioThread = Thread({
            runCatching { previous?.join(300) }
            if (alive(gen)) runAudioLoop(gen, ws)
        }, "nova-doubao-audio").apply {
            isDaemon = true
            start()
        }
    }

    @SuppressLint("MissingPermission")
    private fun runAudioLoop(gen: Int, ws: WebSocket) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        var record: AudioRecord? = null
        var failure: String? = null
        try {
            record = createAudioRecord() ?: throw IllegalStateException("麦克风被占用或无法初始化")
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IllegalStateException("麦克风没有进入录音状态")
            }
            audioRecord = record
            mainHandler.post {
                if (alive(gen)) {
                    retryCount = 0
                    clearError()
                    setListening(true)
                }
            }
            // 语音打断时带回用户开口前约 500ms 的音频，避免第一句话被吞掉。
            val preroll = pendingPreroll
            pendingPreroll = null
            if (preroll != null && preroll.isNotEmpty()) {
                var offset = 0
                while (offset < preroll.size && alive(gen)) {
                    val len = minOf(CHUNK_SAMPLES, preroll.size - offset)
                    if (!sendPcm(gen, ws, preroll, offset, len)) break
                    offset += len
                }
            }
            val buffer = ShortArray(CHUNK_SAMPLES)
            while (alive(gen)) {
                val read = record.read(buffer, 0, buffer.size)
                if (read < 0) {
                    failure = "麦克风读取失败（错误码 $read）"
                    break
                }
                if (read == 0) continue
                if (!sendPcm(gen, ws, buffer, 0, read)) {
                    failure = "豆包语音连接已关闭"
                    break
                }
            }
        } catch (t: Throwable) {
            failure = t.message ?: t.javaClass.simpleName
        } finally {
            if (audioRecord === record) audioRecord = null
            runCatching { record?.stop() }
            runCatching { record?.release() }
            mainHandler.post {
                if (gen == generation) setListening(false)
                if (alive(gen)) {
                    handleConnectionFailure(gen, failure ?: "豆包语音连接中断")
                }
            }
        }
    }

    private fun sendPcm(gen: Int, ws: WebSocket, samples: ShortArray, offset: Int, count: Int): Boolean {
        val bytes = ByteArray(count * 2)
        for (i in 0 until count) {
            val sample = samples[offset + i].toInt()
            bytes[i * 2] = (sample and 0xFF).toByte()
            bytes[i * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
        }
        val audio = Base64.encodeToString(bytes, Base64.NO_WRAP)
        val payload = JSONObject().apply {
            put("type", "input_audio_buffer.append")
            put("event_id", nextEventId("audio", gen))
            put("audio", audio)
        }.toString()
        return runCatching { ws.send(payload) }.getOrDefault(false)
    }

    private fun nextEventId(prefix: String, gen: Int): String =
        "nova-$prefix-$gen-${sequence.incrementAndGet()}"

    private fun handleConnectionFailure(gen: Int, detail: String, kind: String? = null) {
        if (!alive(gen)) return
        if (kind == "auth") {
            exhausted = true
            closeCurrent(graceful = false)
            setListening(false)
            reportError(detail)
            onFatal("$detail 已自动切换为内置离线中文。")
            return
        }
        retryCount += 1
        if (retryCount > MAX_RETRIES) {
            exhausted = true
            closeCurrent(graceful = false)
            setListening(false)
            reportError("$detail（已重试 $MAX_RETRIES 次）")
            onFatal("豆包云端语音暂不可用：$detail 已自动切入内置离线中文。")
            return
        }
        if (retryScheduledForGen == gen) return
        retryScheduledForGen = gen
        setListening(false)
        closeCurrent(graceful = false)
        reportError("$detail 正在重连豆包语音（第 $retryCount/$MAX_RETRIES 次）…")
        val waitMs = (700L * retryCount).coerceAtMost(2500L)
        mainHandler.postDelayed({
            retryScheduledForGen = -1
            if (alive(gen)) connect(gen)
        }, waitMs)
    }

    /** 停止当前音频线程与 WebSocket；所有回调带 generation 校验，旧连接不会污染新会话。 */
    private fun closeCurrent(graceful: Boolean) {
        sessionReady = false
        val ws = webSocket
        webSocket = null
        val rec = audioRecord
        audioRecord = null
        if (rec != null) {
            runCatching { rec.stop() }
        }
        val oldThread = audioThread
        audioThread = null
        if (ws != null) {
            if (graceful) {
                runCatching {
                    ws.send(
                        JSONObject().apply {
                            put("type", "session.close")
                            put("event_id", nextEventId("close", generation))
                        }.toString()
                    )
                }
                mainHandler.postDelayed({
                    runCatching { ws.close(1000, "session.close") }
                    runCatching { ws.cancel() }
                }, 180L)
            } else {
                runCatching { ws.cancel() }
            }
        }
        if (oldThread != null && oldThread.isAlive) {
            mainHandler.postDelayed({
                if (oldThread.isAlive) runCatching { oldThread.interrupt() }
            }, 350L)
        }
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(): AudioRecord? {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(0)
        val bufferBytes = maxOf(minBuffer * 2, CHUNK_SAMPLES * 2 * 4)
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        for (source in sources) {
            val built = runCatching {
                AudioRecord.Builder()
                    .setAudioSource(source)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(bufferBytes)
                    .build()
            }.getOrNull() ?: continue
            if (built.state == AudioRecord.STATE_INITIALIZED) return built
            runCatching { built.release() }
        }
        return null
    }

    private fun alive(gen: Int): Boolean = gen == generation && wanted && !paused

    private fun setListening(value: Boolean) {
        if (listeningFlag == value) return
        listeningFlag = value
        mainHandler.post { onListeningChanged(value) }
    }

    private fun clearError() {
        if (lastReportedError.isNotEmpty()) {
            lastReportedError = ""
            onError("")
        }
    }

    private fun reportError(message: String) {
        if (message == lastReportedError) return
        lastReportedError = message
        onError(message)
    }

    private fun hasRecordPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    companion object {
        private const val SAMPLE_RATE = 16000
        private const val CHUNK_SAMPLES = 1600
        private const val MAX_RETRIES = 2

        private val SHARED_CLIENT: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }
    }
}