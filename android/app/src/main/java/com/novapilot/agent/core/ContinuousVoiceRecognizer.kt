package com.novapilot.agent.core

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat

/**
 * 连续语音识别封装（系统 SpeechRecognizer，v1.8.2 加固版）：
 * - 只识别中文（zh-CN），持续返回 partialResults，支持「边说边做」；
 * - 每次最终结果后自动重新开始监听；静音/无匹配/超时快速续听，不弹错误；
 * - 遇到 CLIENT / BUSY / AUDIO / 网络等错误时，不再复用旧实例，而是销毁并重建 SpeechRecognizer；
 * - 三个看门狗：启动无响应（4.5s）、收音/识别卡住（9~12s）、结束说话后不出结果（4.5s）；
 * - pause（TTS 播报）会销毁识别器，resume 时重建，避免国产 ROM 上取消后复用卡死；
 * - 所有回调都带 generation 校验，旧识别器的迟到回调不会污染新会话。
 */
class ContinuousVoiceRecognizer(
    private val context: Context,
    private val onPartial: (String) -> Unit,
    private val onFinal: (String) -> Unit,
    private val onListeningChanged: (Boolean) -> Unit,
    private val onError: (String) -> Unit
) : LiveVoiceInput {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var generation: Int = 0
    private var wanted: Boolean = false
    private var paused: Boolean = false
    private var starting: Boolean = false
    private var listeningFlag: Boolean = false
    private var retryCount: Int = 0
    private var startupFailures: Int = 0
    private var lastReportedError: String = ""
    private var watchdogKind: Int = WATCHDOG_NONE

    private val restartTask = Runnable {
        starting = false
        if (wanted && !paused) startListeningNow()
    }

    private val recreateTask = Runnable {
        if (!wanted || paused) return@Runnable
        destroyRecognizer()
        startListeningNow()
    }

    private val watchdogTask = Runnable { onWatchdogFired() }

    override fun start() {
        mainHandler.post {
            if (wanted) return@post
            beginWanted()
        }
    }

    /** 用户点「重连语音」或检测到异常时调用：销毁旧实例并立即重建。 */
    override fun restart() {
        mainHandler.post {
            if (!wanted) {
                beginWanted()
                return@post
            }
            paused = false
            retryCount = 0
            startupFailures = 0
            starting = false
            clearError()
            destroyRecognizer()
            startListeningNow()
        }
    }

    /** 暂停并释放识别器（用于 TTS 播报期间），避免把星控自己的声音识别成指令。 */
    override fun pause() {
        mainHandler.post {
            paused = true
            starting = false
            removeAllScheduled()
            destroyRecognizer()
            setListening(false)
        }
    }

    override fun resume() {
        mainHandler.post {
            if (!wanted) return@post
            val wasPaused = paused
            paused = false
            if (!wasPaused) return@post
            starting = false
            clearError()
            startListeningNow()
        }
    }

    override fun stop() {
        mainHandler.post {
            wanted = false
            paused = false
            starting = false
            removeAllScheduled()
            destroyRecognizer()
            setListening(false)
        }
    }

    private fun beginWanted() {
        wanted = true
        paused = false
        retryCount = 0
        startupFailures = 0
        starting = false
        if (!hasRecordPermission()) {
            wanted = false
            setListening(false)
            reportError(VoiceRecoveryPolicy.message(VoiceErrorKind.PERMISSION, 9, 1))
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            wanted = false
            setListening(false)
            reportError("当前设备没有可用的系统语音识别服务，请改用文字指令，或在系统设置中启用语音服务。")
            return
        }
        destroyRecognizer()
        startListeningNow()
    }

    private fun startListeningNow() {
        if (!wanted || paused || starting) return
        if (!hasRecordPermission()) {
            wanted = false
            setListening(false)
            reportError(VoiceRecoveryPolicy.message(VoiceErrorKind.PERMISSION, 9, 1))
            return
        }
        if (recognizer == null && !createRecognizer()) {
            setListening(false)
            retryCount = (retryCount + 1).coerceAtMost(6)
            reportError("初始化语音识别器失败，正在自动重试；也可以直接用文字指令。")
            scheduleRecreate(VoiceRecoveryPolicy.retryDelayMs(VoiceErrorKind.OTHER, retryCount))
            return
        }
        val rec = recognizer ?: return
        starting = true
        scheduleWatchdog(VoiceRecoveryPolicy.STARTUP_WATCHDOG_MS, WATCHDOG_STARTUP)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            // 固定中文：国产 ROM 上系统默认 Locale 偶尔是 en-US，会导致中文听不进去
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, LANGUAGE_TAG)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, LANGUAGE_TAG)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 420L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 900L)
        }
        val result = runCatching { rec.startListening(intent) }
        if (result.isFailure) {
            starting = false
            removeWatchdog()
            val error = result.exceptionOrNull()
            if (error is SecurityException) {
                wanted = false
                setListening(false)
                reportError(VoiceRecoveryPolicy.message(VoiceErrorKind.PERMISSION, 9, 1))
            } else {
                setListening(false)
                retryCount = (retryCount + 1).coerceAtMost(6)
                reportError("启动语音识别失败，正在重建语音通道；也可以直接用文字指令。")
                scheduleRecreate(VoiceRecoveryPolicy.retryDelayMs(VoiceErrorKind.CLIENT, retryCount))
            }
        }
    }

    private fun createRecognizer(): Boolean {
        if (recognizer != null) return true
        val myGen = generation
        val created = runCatching { SpeechRecognizer.createSpeechRecognizer(context) }.getOrNull() ?: return false
        created.setRecognitionListener(buildListener(myGen))
        recognizer = created
        return true
    }

    private fun buildListener(myGen: Int): RecognitionListener = object : RecognitionListener {
        private fun alive(): Boolean = myGen == generation && wanted && !paused

        override fun onReadyForSpeech(params: Bundle?) {
            if (!alive()) return
            starting = false
            retryCount = 0
            startupFailures = 0
            removeWatchdog()
            clearError()
            setListening(true)
            scheduleWatchdog(VoiceRecoveryPolicy.PROGRESS_WATCHDOG_MS, WATCHDOG_PROGRESS)
        }

        override fun onBeginningOfSpeech() {
            if (!alive()) return
            scheduleWatchdog(VoiceRecoveryPolicy.SPEECH_WATCHDOG_MS, WATCHDOG_SPEECH)
        }

        override fun onRmsChanged(rmsdB: Float) = Unit

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            if (!alive()) return
            scheduleWatchdog(VoiceRecoveryPolicy.RESULT_WATCHDOG_MS, WATCHDOG_RESULT)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (!alive()) return
            val text = partialResults?.bestText().orEmpty().trim()
            if (text.isEmpty()) return
            starting = false
            retryCount = 0
            startupFailures = 0
            clearError()
            setListening(true)
            scheduleWatchdog(VoiceRecoveryPolicy.PROGRESS_WATCHDOG_MS, WATCHDOG_PROGRESS)
            onPartial(text)
        }

        override fun onResults(results: Bundle?) {
            if (!alive()) return
            starting = false
            removeWatchdog()
            val text = results?.bestText().orEmpty().trim()
            if (text.isNotEmpty()) {
                retryCount = 0
                startupFailures = 0
                clearError()
                onFinal(text)
            }
            scheduleRestart(if (text.isEmpty()) 160L else 110L)
        }

        override fun onError(error: Int) {
            if (!alive()) return
            starting = false
            removeWatchdog()
            val kind = classifyError(error)
            if (VoiceRecoveryPolicy.shouldClearError(kind)) {
                clearError()
                scheduleRestart(VoiceRecoveryPolicy.retryDelayMs(kind, 1))
                return
            }
            retryCount = (retryCount + 1).coerceAtMost(6)
            val message = VoiceRecoveryPolicy.message(kind, error, retryCount)
            if (VoiceRecoveryPolicy.stopsListening(kind)) {
                wanted = false
                setListening(false)
                reportError(message)
                return
            }
            setListening(false)
            if (message.isNotEmpty()) reportError(message)
            val delay = VoiceRecoveryPolicy.retryDelayMs(kind, retryCount)
            if (VoiceRecoveryPolicy.shouldRecreate(kind)) scheduleRecreate(delay) else scheduleRestart(delay)
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun onWatchdogFired() {
        val kind = watchdogKind
        watchdogKind = WATCHDOG_NONE
        if (!wanted || paused || kind == WATCHDOG_NONE) return
        starting = false
        setListening(false)
        if (kind == WATCHDOG_STARTUP) {
            startupFailures += 1
            val message = if (startupFailures <= 1) {
                "语音识别服务启动超时，正在重建语音通道…"
            } else {
                "语音识别服务多次启动超时（第 $startupFailures 次），正在慢速重试；请确认系统中有可用的语音服务，也可以先用文字指令。"
            }
            reportError(message)
            scheduleRecreate(if (startupFailures <= 1) 180L else 1200L)
        } else {
            reportError("语音识别没有响应，正在自动重建语音通道…")
            scheduleRecreate(300L)
        }
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!wanted || paused) return
        mainHandler.removeCallbacks(restartTask)
        mainHandler.postDelayed(restartTask, delayMs)
    }

    private fun scheduleRecreate(delayMs: Long) {
        if (!wanted || paused) return
        mainHandler.removeCallbacks(recreateTask)
        mainHandler.postDelayed(recreateTask, delayMs)
    }

    private fun scheduleWatchdog(delayMs: Long, kind: Int) {
        removeWatchdog()
        watchdogKind = kind
        mainHandler.postDelayed(watchdogTask, delayMs)
    }

    private fun removeWatchdog() {
        mainHandler.removeCallbacks(watchdogTask)
        watchdogKind = WATCHDOG_NONE
    }

    private fun removeAllScheduled() {
        mainHandler.removeCallbacks(restartTask)
        mainHandler.removeCallbacks(recreateTask)
        removeWatchdog()
    }

    private fun destroyRecognizer() {
        mainHandler.removeCallbacks(restartTask)
        mainHandler.removeCallbacks(recreateTask)
        removeWatchdog()
        starting = false
        generation += 1
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        recognizer = null
    }

    private fun setListening(value: Boolean) {
        if (listeningFlag == value) return
        listeningFlag = value
        onListeningChanged(value)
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

    private fun classifyError(error: Int): VoiceErrorKind = when (error) {
        SpeechRecognizer.ERROR_NO_MATCH -> VoiceErrorKind.NO_MATCH
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> VoiceErrorKind.SPEECH_TIMEOUT
        SpeechRecognizer.ERROR_CLIENT -> VoiceErrorKind.CLIENT
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> VoiceErrorKind.BUSY
        SpeechRecognizer.ERROR_AUDIO -> VoiceErrorKind.AUDIO
        SpeechRecognizer.ERROR_NETWORK,
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
        SpeechRecognizer.ERROR_SERVER -> VoiceErrorKind.NETWORK
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> VoiceErrorKind.PERMISSION
        // API 31 新增：12 = ERROR_LANGUAGE_NOT_SUPPORTED，13 = ERROR_LANGUAGE_UNAVAILABLE
        12, 13 -> VoiceErrorKind.LANGUAGE
        else -> VoiceErrorKind.OTHER
    }

    private fun Bundle.bestText(): String {
        val list = getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: return ""
        return list.firstOrNull().orEmpty()
    }

    private companion object {
        const val LANGUAGE_TAG = "zh-CN"
        const val WATCHDOG_NONE = 0
        const val WATCHDOG_STARTUP = 1
        const val WATCHDOG_PROGRESS = 2
        const val WATCHDOG_SPEECH = 3
        const val WATCHDOG_RESULT = 4
    }
}