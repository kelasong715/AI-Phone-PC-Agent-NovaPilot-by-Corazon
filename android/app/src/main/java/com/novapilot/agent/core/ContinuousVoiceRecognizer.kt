package com.novapilot.agent.core

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

/**
 * 连续语音识别封装（系统 SpeechRecognizer）：
 * - 持续开启并返回 partialResults，支持「边说边做」；
 * - 每次最终结果后自动重新开始监听；静音/无匹配不报错，网络错误做退避重试；
 * - pause/resume 用于在 TTS 播报期间暂停收音，避免把 AI 自己的声音识别成用户指令。
 */
class ContinuousVoiceRecognizer(
    private val context: Context,
    private val onPartial: (String) -> Unit,
    private val onFinal: (String) -> Unit,
    private val onListeningChanged: (Boolean) -> Unit,
    private val onError: (String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var wanted: Boolean = false
    private var paused: Boolean = false
    private var starting: Boolean = false
    private var retryCount: Int = 0
    private var lastReportedError: String = ""

    private val restartTask = Runnable {
        starting = false
        if (wanted && !paused) startListeningNow()
    }

    fun start() {
        mainHandler.post {
            if (wanted) return@post
            wanted = true
            paused = false
            retryCount = 0
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                wanted = false
                reportError("当前设备没有可用的语音识别服务，请改用文字指令，或在系统设置中安装语音服务。")
                onListeningChanged(false)
                return@post
            }
            ensureRecognizer()
            startListeningNow()
        }
    }

    /** 临时暂停（例如 TTS 开始播报）；不会销毁识别器，之后可 continue。 */
    fun pause() {
        mainHandler.post {
            paused = true
            mainHandler.removeCallbacks(restartTask)
            starting = false
            runCatching { recognizer?.cancel() }
            onListeningChanged(false)
        }
    }

    fun resume() {
        mainHandler.post {
            if (!wanted) return@post
            paused = false
            startListeningNow()
        }
    }

    fun stop() {
        mainHandler.post {
            wanted = false
            paused = false
            starting = false
            mainHandler.removeCallbacks(restartTask)
            runCatching { recognizer?.cancel() }
            runCatching { recognizer?.destroy() }
            recognizer = null
            onListeningChanged(false)
        }
    }

    private fun ensureRecognizer() {
        if (recognizer != null) return
        val created = runCatching { SpeechRecognizer.createSpeechRecognizer(context) }.getOrNull()
        if (created == null) {
            wanted = false
            reportError("初始化语音识别失败，请改用文字指令。")
            onListeningChanged(false)
            return
        }
        created.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                starting = false
                clearError()
                onListeningChanged(true)
            }

            override fun onBeginningOfSpeech() = Unit

            override fun onRmsChanged(rmsdB: Float) = Unit

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() = Unit

            override fun onPartialResults(partialResults: Bundle?) {
                val text = partialResults?.bestText().orEmpty().trim()
                if (text.isNotEmpty()) {
                    retryCount = 0
                    onPartial(text)
                }
            }

            override fun onResults(results: Bundle?) {
                starting = false
                val text = results?.bestText().orEmpty().trim()
                if (text.isNotEmpty()) {
                    retryCount = 0
                    onFinal(text)
                }
                scheduleRestart(if (text.isEmpty()) 180L else 120L)
            }

            override fun onError(error: Int) {
                starting = false
                if (!wanted || paused) return
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                        clearError()
                        scheduleRestart(180L)
                    }
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> scheduleRestart(450L)
                    SpeechRecognizer.ERROR_CLIENT -> scheduleRestart(400L)
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                        wanted = false
                        reportError("没有麦克风权限，无法持续收音；请授权麦克风权限或改用文字指令。")
                        onListeningChanged(false)
                    }
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                    SpeechRecognizer.ERROR_SERVER -> {
                        val delay = backoffDelay(1200L)
                        reportError("语音识别服务暂时不可用（错误码 $error），将自动重试；也可以直接用文字指令。")
                        scheduleRestart(delay)
                    }
                    SpeechRecognizer.ERROR_AUDIO -> {
                        reportError("麦克风收音异常（错误码 $error），正在重试。")
                        scheduleRestart(backoffDelay(700L))
                    }
                    else -> {
                        reportError("语音识别不可用（错误码 $error），将自动重试；也可以直接用文字指令。")
                        scheduleRestart(backoffDelay(1500L))
                    }
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        recognizer = created
    }

    private fun startListeningNow() {
        if (!wanted || paused || starting) return
        val rec = recognizer ?: return
        starting = true
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        }
        val ok = runCatching { rec.startListening(intent) }.isSuccess
        if (!ok) {
            starting = false
            reportError("启动语音识别失败，将自动重试；也可以直接用文字指令。")
            scheduleRestart(backoffDelay(800L))
        }
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!wanted || paused) return
        mainHandler.removeCallbacks(restartTask)
        mainHandler.postDelayed(restartTask, delayMs)
    }

    private fun backoffDelay(baseMs: Long): Long {
        retryCount = (retryCount + 1).coerceAtMost(4)
        return (baseMs * retryCount).coerceAtMost(6_000L)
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

    private fun Bundle.bestText(): String {
        val list = getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: return ""
        return list.firstOrNull().orEmpty()
    }
}