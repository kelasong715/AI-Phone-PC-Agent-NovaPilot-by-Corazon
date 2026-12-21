package com.novapilot.agent.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import com.novapilot.agent.core.AgentAction
import com.novapilot.agent.core.AgentEngine
import com.novapilot.agent.core.AgentStep
import com.novapilot.agent.core.ApiException
import com.novapilot.agent.accessibility.ScreenTextCollector
import com.novapilot.agent.core.AppSettings
import com.novapilot.agent.core.BargeInDetector
import com.novapilot.agent.core.ContinuousVoiceRecognizer
import com.novapilot.agent.core.DoubaoVoiceRecognizer
import com.novapilot.agent.core.DeviceController
import com.novapilot.agent.core.DeviceUnavailableException
import com.novapilot.agent.core.EngineControl
import com.novapilot.agent.core.EngineListener
import com.novapilot.agent.core.LiveAnnotation
import com.novapilot.agent.core.LiveCommand
import com.novapilot.agent.core.LiveIntentParser
import com.novapilot.agent.core.LiveLogEntry
import com.novapilot.agent.core.LivePhase
import com.novapilot.agent.core.LiveSpeaker
import com.novapilot.agent.core.LiveTransportMode
import com.novapilot.agent.core.LiveUiState
import com.novapilot.agent.core.LiveVoiceEngine
import com.novapilot.agent.core.LiveVoiceInput
import com.novapilot.agent.core.VoskVoiceRecognizer
import com.novapilot.agent.core.LlmClient
import com.novapilot.agent.core.PendingConfirmation
import com.novapilot.agent.core.RunContext
import com.novapilot.agent.core.RunParams
import com.novapilot.agent.core.RunResult
import com.novapilot.agent.core.ScreenContextCorrector
import com.novapilot.agent.core.TaskPhase
import com.novapilot.agent.core.WebToolService
import com.novapilot.agent.data.AndroidImageCodec
import com.novapilot.agent.data.AssetStore
import com.novapilot.agent.data.SettingsStore
import com.novapilot.agent.data.UsageStore
import com.novapilot.agent.system.AndroidClipboard
import com.novapilot.agent.system.KeepAliveManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

private enum class LiveInputSource { TEXT, VOICE, VOICE_PROVISIONAL }

/**
 * 实时互动会话控制器（Skydive 风格，正常 API 极速闭环）：
 * - 固定使用当前生效的 OpenAI 兼容接口与视觉模型（不需要也不保存 Realtime Key）；
 * - 连续语音：默认内置离线中文（Vosk 中文小模型，不依赖系统语音服务），也可在设置切回系统 SpeechRecognizer；短停顿后先做，最终结果不同再打断重规划；
 * - 快速文字：随时输入，立即取消旧任务并重新观察；
 * - 每次动作后由引擎按控件树变化自适应等待，并以精简提示词/步骤历史加速下一轮思考；
 * - 屏幕标注 + 悬浮状态：状态通过 StateFlow 推给悬浮 HUD 与 LiveScreen。
 */
class LiveController(
    private val appContext: Context,
    private val settingsStore: SettingsStore,
    private val assetStore: AssetStore,
    private val llmFactory: () -> LlmClient,
    private val deviceProvider: () -> DeviceController?,
    private val webTools: WebToolService,
    private val usageStore: UsageStore,
    private val scope: CoroutineScope,
    private val otherBusy: () -> Boolean
) {
    private val _state = MutableStateFlow(LiveUiState())
    val state: StateFlow<LiveUiState> = _state.asStateFlow()

    @Volatile
    private var sessionActive: Boolean = false

    @Volatile
    private var pausedFlag: Boolean = false

    @Volatile
    private var generation: Int = 0

    @Volatile
    private var runJob: Job? = null

    private var pauseDeferred: CompletableDeferred<Unit>? = null
    private var pendingConfirmation: CompletableDeferred<Boolean>? = null

    private var voice: LiveVoiceInput? = null
    private var voiceEngineInUse: LiveVoiceEngine? = null
    /** 本次会话内因豆包 Key 缺失/鉴权失败/网络异常自动回退到离线中文，不改写用户设置。 */
    private var sessionEngineFallback: LiveVoiceEngine? = null
    @Volatile
    private var bargeDetector: BargeInDetector? = null
    @Volatile
    private var bargeReadyLogged: Boolean = false
    private var screenVocabJob: Job? = null
    @Volatile
    private var screenVocab: List<String> = emptyList()
    private var partialDebounceJob: Job? = null
    private var provisionalText: String = ""
    private var lastProvisionalSubmitted: String = ""

    private var tts: TextToSpeech? = null
    @Volatile
    private var ttsReady: Boolean = false
    private var ttsWatchdogJob: Job? = null
    @Volatile
    private var currentUtteranceId: String? = null
    @Volatile
    private var currentUtteranceText: String = ""
    @Volatile
    private var selfEchoGuardText: String = ""
    @Volatile
    private var selfEchoGuardUntil: Long = 0L

    private val annotationJobs = ConcurrentHashMap<String, Job>()

    @Volatile
    private var lastObservationWidth: Int = 0

    @Volatile
    private var lastObservationHeight: Int = 0

    fun start(initialInstruction: String? = null): String? {
        if (sessionActive) return "实时互动已经在运行中。"
        if (otherBusy()) return "当前有任务或回复正在生成，请先停止或等待完成后再开启实时互动。"
        if (deviceProvider() == null) return "请先在「操控中心」开启无障碍服务，再开始实时互动。"
        val settings = settingsStore.settings.value.sanitized()
        validateSettings(settings)?.let { return it }

        val canRecord = hasRecordPermission()
        sessionEngineFallback = null
        val requestedEngine = settings.liveVoiceEngine
        val engine = resolveEffectiveEngine(settings)
        val doubaoKeyMissing = requestedEngine == LiveVoiceEngine.DOUBAO && settings.liveDoubaoApiKey.isBlank()
        val voiceAvailable = when (engine) {
            LiveVoiceEngine.OFFLINE, LiveVoiceEngine.DOUBAO -> true
            LiveVoiceEngine.SYSTEM -> SpeechRecognizer.isRecognitionAvailable(appContext)
        }
        val canUseVoice = canRecord && voiceAvailable
        initTts()
        pauseDeferred = null
        pendingConfirmation = null
        pausedFlag = false
        generation = 0
        lastObservationWidth = 0
        lastObservationHeight = 0
        provisionalText = ""
        lastProvisionalSubmitted = ""
        bargeReadyLogged = false
        sessionActive = true

        val now = System.currentTimeMillis()
        _state.value = LiveUiState(
            active = true,
            phase = LivePhase.LISTENING,
            transport = LiveTransportMode.COMPAT,
            micEnabled = false,
            micListening = false,
            micMuted = !canUseVoice || !settings.liveContinuousVoice,
            micError = when {
                !settings.liveContinuousVoice -> ""
                !canRecord -> ""
                !voiceAvailable -> "当前设备没有可用的系统语音识别服务，请到设置切到「豆包流式语音识别 2.0」或「内置离线中文」。"
                else -> ""
            },
            statusText = when {
                !settings.liveContinuousVoice -> "实时互动已开启（语音监听已关闭），请输入快速文字指令。"
                !canRecord -> "实时互动已开启，但尚未授权麦克风；授权后即可语音操控，也可以先用文字指令。"
                !voiceAvailable -> "实时互动已开启（系统语音不可用，可切到豆包云端或内置离线中文），也可以直接用文字指令。"
                engine == LiveVoiceEngine.DOUBAO -> "实时互动已开启 · 豆包流式语音 2.0（最准）；随时开口都能打断星控，也可以直接输入文字指令。"
                engine == LiveVoiceEngine.OFFLINE -> "实时互动已开启 · 内置离线中文；说一句话或输入指令，随时开口都能打断星控。"
                else -> "实时互动已开启 · 系统语音；说一句话或输入指令，随时开口都能打断星控。"
            },
            startedAt = now,
            lastUpdateAt = now
        )
        addLog(
            LiveSpeaker.SYSTEM,
            "实时互动已开启 · 正常 API 极速循环",
            "模型：${settings.activeProfile.displayName(settings.safeActiveSlot)} / ${settings.model} · 语音：${engine.label}"
        )
        if (doubaoKeyMissing) {
            addLog(
                LiveSpeaker.SYSTEM,
                "豆包语音 API Key 尚未填写，本次先用内置离线中文",
                "到「设置 → 实时互动 → 豆包流式语音识别 2.0」填入 Key 后即可启用最准的云端识别。"
            )
        }
        startScreenVocabularyRefresh()
        if (settings.liveContinuousVoice) {
            when {
                !canRecord -> addLog(LiveSpeaker.SYSTEM, "尚未授权麦克风权限", "可点击实时页的「开启语音」授权；现在也可以直接用文字指令。")
                !voiceAvailable -> addLog(LiveSpeaker.SYSTEM, "系统未提供语音识别服务", "已保留文字指令；可在「设置 → 实时互动」切到「豆包流式语音识别 2.0」或「内置离线中文」。")
                else -> startVoice()
            }
        }
        KeepAliveManager.startGuardianService(appContext)

        val first = initialInstruction?.trim().orEmpty()
        if (first.isNotEmpty()) {
            submitTextInstruction(first)
        }
        return null
    }

    private fun validateSettings(settings: AppSettings): String? {
        if (!settings.activeProfile.isConfigured) {
            return "请先在「设置」填写当前接口的 API Key、Base URL 与模型（实时互动直接使用正常 API）。"
        }
        if (!settings.visionEnabled) {
            return "实时互动需要看屏幕：请先在「设置」为当前接口打开「视觉模式」。"
        }
        return null
    }

    private fun resolveEffectiveEngine(settings: AppSettings): LiveVoiceEngine {
    val requested = settings.liveVoiceEngine
    if (requested == LiveVoiceEngine.DOUBAO && !settings.liveDoubaoConfigured) return LiveVoiceEngine.OFFLINE
    if (requested == LiveVoiceEngine.DOUBAO && sessionEngineFallback == LiveVoiceEngine.OFFLINE) return LiveVoiceEngine.OFFLINE
    return requested
}

private fun startScreenVocabularyRefresh() {
    screenVocabJob?.cancel()
    screenVocab = emptyList()
    screenVocabJob = scope.launch(Dispatchers.Main.immediate) {
        while (isActive && sessionActive) {
            val collected = runCatching { ScreenTextCollector.collectActiveScreen() }.getOrDefault(emptyList())
            if (collected.isNotEmpty()) screenVocab = collected
            delay(800L)
        }
    }
}

private fun correctByScreen(raw: String): ScreenContextCorrector.Result {
    val vocab = screenVocab
    if (vocab.isEmpty()) return ScreenContextCorrector.Result(raw)
    return runCatching { ScreenContextCorrector.correct(raw, vocab) }.getOrDefault(ScreenContextCorrector.Result(raw))
}

/** 豆包云端语音不可用（Key 错误/网络/多次重连失败）时自动回退内置离线中文，不打断当前会话。 */
private fun fallbackToOfflineVoice(reason: String) {
    if (!sessionActive) return
    sessionEngineFallback = LiveVoiceEngine.OFFLINE
    if (voiceEngineInUse == LiveVoiceEngine.OFFLINE && voice != null) return
    addLog(LiveSpeaker.SYSTEM, "豆包云端语音不可用，已自动切回内置离线中文", reason.take(200))
    _state.update {
        it.copy(
            notice = "豆包云端语音不可用，已自动切回内置离线中文。",
            micError = "",
            micListening = false,
            lastUpdateAt = System.currentTimeMillis()
        )
    }
    startVoice()
}

private fun startVoice() {
    val settings = settingsStore.settings.value.sanitized()
    val engine = resolveEffectiveEngine(settings)
    stopBargeMonitor()
    voice?.stop()
    val onPartial: (String) -> Unit = { text -> handleVoicePartial(text) }
    val onFinal: (String) -> Unit = { text -> handleVoiceFinal(text) }
    val onListening: (Boolean) -> Unit = { listening ->
        if (sessionActive) {
            _state.update { state ->
                state.copy(
                    micListening = listening,
                    micError = if (listening) "" else state.micError,
                    lastUpdateAt = System.currentTimeMillis()
                )
            }
        }
    }
    val onError: (String) -> Unit = { message ->
        if (sessionActive) {
            _state.update { state ->
                state.copy(
                    micError = message,
                    micListening = if (message.isBlank()) state.micListening else false,
                    lastUpdateAt = System.currentTimeMillis()
                )
            }
            if (message.isNotBlank()) addLog(LiveSpeaker.SYSTEM, message)
        }
    }
    val recognizer: LiveVoiceInput = when (engine) {
        LiveVoiceEngine.OFFLINE -> VoskVoiceRecognizer(
            context = appContext,
            onPartial = onPartial,
            onFinal = onFinal,
            onListeningChanged = onListening,
            onError = onError
        )
        LiveVoiceEngine.DOUBAO -> DoubaoVoiceRecognizer(
            context = appContext,
            apiKey = settings.liveDoubaoApiKey,
            onPartial = onPartial,
            onFinal = onFinal,
            onListeningChanged = onListening,
            onError = onError,
            onFatal = { message ->
                scope.launch(Dispatchers.Main.immediate) { fallbackToOfflineVoice(message) }
            }
        )
        LiveVoiceEngine.SYSTEM -> ContinuousVoiceRecognizer(
            context = appContext,
            onPartial = onPartial,
            onFinal = onFinal,
            onListeningChanged = onListening,
            onError = onError
        )
    }
    voice = recognizer
    voiceEngineInUse = engine
    _state.update {
        it.copy(
            micEnabled = true,
            micMuted = false,
            micListening = false,
            micError = "",
            lastUpdateAt = System.currentTimeMillis()
        )
    }
    when (engine) {
        LiveVoiceEngine.DOUBAO -> addLog(
            LiveSpeaker.SYSTEM,
            "语音引擎：豆包流式语音识别 2.0（火山引擎）",
            "模型 ${LiveVoiceEngine.DOUBAO_REALTIME_MODEL} · 流式最准；按小时计费（约 1 元/小时，以控制台为准）。"
        )
        LiveVoiceEngine.OFFLINE -> addLog(
            LiveSpeaker.SYSTEM,
            "语音引擎：内置离线中文（Vosk）",
            "不依赖系统语音服务；首次加载会解压中文模型，之后秒开。"
        )
        LiveVoiceEngine.SYSTEM -> addLog(
            LiveSpeaker.SYSTEM,
            "语音引擎：系统语音（SpeechRecognizer）",
            "如果连续出现错误码 8/11，请到设置切到豆包云端或内置离线中文。"
        )
    }
    recognizer.start()
}

    fun enableVoice(): String? {
        if (!sessionActive) return "请先开启实时互动。"
        if (!hasRecordPermission()) return "未授予麦克风权限，请先允许录音权限。"
        val settings = settingsStore.settings.value.sanitized()
        if (!settings.liveContinuousVoice) return "设置中已关闭「持续语音监听」，请先在设置里开启。"
        val engine = resolveEffectiveEngine(settings)
        if (engine == LiveVoiceEngine.SYSTEM && !SpeechRecognizer.isRecognitionAvailable(appContext)) {
            val message = "当前设备没有可用的系统语音识别服务，请到设置切到「豆包流式语音识别 2.0」或「内置离线中文」，或直接用文字指令。"
            _state.update { it.copy(micError = message, micListening = false, lastUpdateAt = System.currentTimeMillis()) }
            return message
        }
        val current = _state.value
        if (voice == null || voiceEngineInUse != engine) {
            startVoice()
        } else {
            // 只有正在正常收音时才继续 resume；重连/卡住状态下直接销毁重建，避免旧实例卡死。
            val needsRebuild = !current.micListening && !current.speaking
            _state.update {
                it.copy(
                    micEnabled = true,
                    micMuted = false,
                    micError = "",
                    micListening = if (needsRebuild) false else it.micListening,
                    lastUpdateAt = System.currentTimeMillis()
                )
            }
            if (needsRebuild) voice?.restart() else voice?.resume()
            if (current.speaking) startBargeMonitorForCurrentUtterance()
        }
        addLog(LiveSpeaker.SYSTEM, "语音收音已开启", "边说边做：停顿后先执行，继续说会打断并更新指令。")
        return null
    }

    fun toggleMic() {
        if (!sessionActive) return
        val current = _state.value
        if (!current.micEnabled || current.micMuted) {
            if (!hasRecordPermission()) {
                addLog(LiveSpeaker.SYSTEM, "未授予麦克风权限", "请在实时页点击「开启语音」授权后再使用语音开关。")
                return
            }
            enableVoice()
            return
        }
        // 录音已开启但识别器没就绪（启动超时/出错重连中）：这次点击当作「立即重连」
        if (!current.micListening && !current.speaking) {
            enableVoice()
            return
        }
        partialDebounceJob?.cancel()
        stopBargeMonitor()
        voice?.pause()
        _state.update {
            it.copy(
                micMuted = true,
                micListening = false,
                lastUpdateAt = System.currentTimeMillis()
            )
        }
        addLog(LiveSpeaker.SYSTEM, "麦克风已静音")
    }

    fun togglePause() {
        if (!sessionActive) return
        if (pausedFlag) resumeLive() else pauseLive("你已暂停实时互动。")
    }

    fun pauseLive(reason: String = "你已暂停实时互动。") {
        if (!sessionActive) return
        pausedFlag = true
        partialDebounceJob?.cancel()
        // 暂停时立即停止正在播报的语音，不再让 AI 继续说下去
        stopSpeechForUserInterrupt(resumeVoice = true)
        if (pauseDeferred == null) pauseDeferred = CompletableDeferred()
        _state.update {
            it.copy(
                phase = LivePhase.PAUSED,
                paused = true,
                statusText = "已暂停，当前动作结束后会停下；点击继续或直接说话。",
                notice = reason,
                lastUpdateAt = System.currentTimeMillis()
            )
        }
        addLog(LiveSpeaker.SYSTEM, reason)
    }

    fun resumeLive(instruction: String? = null) {
        if (!sessionActive) return
        pausedFlag = false
        pauseDeferred?.complete(Unit)
        pauseDeferred = null
        _state.update {
            it.copy(
                paused = false,
                phase = if (runJob?.isActive == true) it.phase.takeIf { p -> p != LivePhase.PAUSED } ?: LivePhase.PREPARING else LivePhase.LISTENING,
                statusText = if (instruction.isNullOrBlank()) "继续执行…" else "已继续，正在按新指令执行…",
                notice = "",
                lastUpdateAt = System.currentTimeMillis()
            )
        }
        addLog(LiveSpeaker.SYSTEM, "继续实时互动")
        val text = instruction?.trim().orEmpty()
        if (text.isNotEmpty()) submitInstructionInternal(text, LiveInputSource.TEXT, provisional = false)
    }

    fun stop(reason: String = "你已结束实时互动。") {
        if (!sessionActive) return
        sessionActive = false
        generation += 1
        partialDebounceJob?.cancel()
        partialDebounceJob = null
        screenVocabJob?.cancel()
        screenVocabJob = null
        screenVocab = emptyList()
        stopBargeMonitor()
        runJob?.cancel()
        runJob = null
        pauseDeferred?.complete(Unit)
        pauseDeferred = null
        pausedFlag = false
        pendingConfirmation?.complete(false)
        pendingConfirmation = null
        voice?.stop()
        voice = null
        voiceEngineInUse = null
        sessionEngineFallback = null
        ttsWatchdogJob?.cancel()
        ttsWatchdogJob = null
        currentUtteranceId = null
        currentUtteranceText = ""
        selfEchoGuardText = ""
        selfEchoGuardUntil = 0L
        shutdownTts()
        annotationJobs.values.forEach { it.cancel() }
        annotationJobs.clear()
        val previous = _state.value
        _state.value = previous.copy(
            active = false,
            phase = LivePhase.IDLE,
            paused = false,
            speaking = false,
            micEnabled = false,
            micListening = false,
            micMuted = false,
            micError = "",
            lastPartial = "",
            pendingConfirmation = null,
            annotations = emptyList(),
            statusText = reason,
            currentAction = "",
            lastUpdateAt = System.currentTimeMillis()
        )
        addLog(LiveSpeaker.SYSTEM, reason)
    }

    fun submitTextInstruction(raw: String) {
        val text = raw.trim()
        if (!sessionActive || text.isEmpty()) return
        when (val command = LiveIntentParser.parse(text)) {
            LiveCommand.INSTRUCTION -> submitInstructionInternal(text, LiveInputSource.TEXT, provisional = false)
            else -> executeCommand(command, "文字")
        }
    }

    private fun executeCommand(command: LiveCommand, source: String) {
        when (command) {
            LiveCommand.STOP -> {
                addLog(LiveSpeaker.USER, "停止实时互动", "$source 指令")
                stop("你已停止实时互动。")
            }
            LiveCommand.PAUSE -> {
                addLog(LiveSpeaker.USER, "暂停", "$source 指令")
                pauseLive("你已暂停实时互动。")
            }
            LiveCommand.RESUME -> {
                addLog(LiveSpeaker.USER, "继续", "$source 指令")
                resumeLive()
            }
            LiveCommand.CLEAR_ANNOTATION -> {
                addLog(LiveSpeaker.USER, "清除屏幕标注", "$source 指令")
                clearAnnotations()
            }
            LiveCommand.TOGGLE_MIC -> {
                addLog(LiveSpeaker.USER, "切换麦克风", "$source 指令")
                toggleMic()
            }
            LiveCommand.INSTRUCTION -> Unit
        }
    }

    private fun submitInstructionInternal(text: String, source: LiveInputSource, provisional: Boolean) {
        if (!sessionActive) return
        // 用户用文字或新语音下达指令时，立即打断仍在播放的 TTS 并恢复收音
        stopSpeechForUserInterrupt(resumeVoice = true)
        if (pausedFlag) {
            pausedFlag = false
            pauseDeferred?.complete(Unit)
            pauseDeferred = null
        }
        pendingConfirmation?.let { deferred ->
            if (!deferred.isCompleted) deferred.complete(false)
            pendingConfirmation = null
        }
        val gen = ++generation
        val previous = runJob
        val wasRunning = previous?.isActive == true
        if (wasRunning) {
            addLog(LiveSpeaker.SYSTEM, "已打断旧任务，按新指令重新规划", "旧步骤立即取消，不需要等它完成")
        }
        val now = System.currentTimeMillis()
        _state.update { state ->
            state.copy(
                // 先进入“准备中”（星轨球保持呼吸）：等旧任务取消、读取屏幕、拼好提示词后，
                // 真正向大模型发出请求时才由 AgentEngine 切到 THINKING（星轨快速旋转）。
                phase = LivePhase.PREPARING,
                paused = false,
                error = "",
                notice = if (wasRunning) "已收到新指令，正在打断旧任务并重新读取屏幕…" else "",
                lastInstruction = text,
                currentThought = "",
                currentAction = "",
                lastResult = "",
                statusText = if (wasRunning) "已收到新指令，正在打断旧任务并读取屏幕（还没开始思考）…" else "已收到，正在读取屏幕（还没开始思考）…",
                pendingConfirmation = null,
                lastUpdateAt = now
            )
        }
        if (!provisional) {
            addLog(LiveSpeaker.USER, text, if (source == LiveInputSource.VOICE) "语音指令" else "快速文字指令")
        } else {
            provisionalText = text
            addLog(LiveSpeaker.USER, text, "语音（边说边做）")
        }
        runJob = scope.launch(Dispatchers.IO) {
            try {
                previous?.cancelAndJoin()
            } catch (_: CancellationException) {
                // 旧任务被新指令取消属于正常流程
            }
            if (gen != generation || !sessionActive) return@launch
            runInstruction(text, gen, source == LiveInputSource.VOICE_PROVISIONAL)
        }
    }

    private suspend fun runInstruction(task: String, gen: Int, voiceProvisional: Boolean) {
        val settings = settingsStore.settings.value.sanitized()
        val device = deviceProvider() ?: run {
            failRun(gen, "无障碍服务已断开，请到操控中心重新开启。")
            return
        }
        val runSettings = settings.copy(
            maxSteps = AppSettings.UNLIMITED_STEPS,
            stepDelayMs = minOf(settings.stepDelayMs, AppSettings.LIVE_FAST_STEP_DELAY_MS),
            returnHomeBeforeTask = false,
            autoFailover = false
        ).withActiveProfile { it.copy(visionEnabled = true) }
        val runContext = RunContext(
            assets = assetStore.assets.value,
            dataDirectory = appContext.filesDir.absolutePath,
            extraImageDirectories = emptyList(),
            webTools = webTools,
            readClipboard = { AndroidClipboard.readText(appContext) },
            writeClipboard = { text -> AndroidClipboard.writeText(appContext, text) },
            imageLoader = { path -> AndroidImageCodec.loadForModel(path) }
        )
        // v1.8.1 起实时互动只走正常 OpenAI 兼容接口（同一套 Base URL / Key / 模型）
        val engineLlm: LlmClient = llmFactory()

        val liveDevice = object : DeviceController {
            override suspend fun pressHomeForPreparation() = device.pressHomeForPreparation()

            override suspend fun observe(includeScreenshot: Boolean): com.novapilot.agent.core.ScreenObservation {
                val observation = device.observe(includeScreenshot)
                lastObservationWidth = observation.width.coerceAtLeast(1)
                lastObservationHeight = observation.height.coerceAtLeast(1)
                return observation
            }

            override suspend fun execute(action: AgentAction): com.novapilot.agent.core.ActionResult {
                if (action is AgentAction.Annotate) {
                    val w = lastObservationWidth
                    val h = lastObservationHeight
                    if (w <= 0 || h <= 0) {
                        return com.novapilot.agent.core.ActionResult(false, "尚未获取到屏幕尺寸，暂时无法标注。")
                    }
                    val annotation = LiveAnnotation.fromAction(action, w, h)
                    onAnnotation(annotation)
                    return com.novapilot.agent.core.ActionResult(true, "已在屏幕上标注${annotation.summary()}，标注会自动消失。")
                }
                return device.execute(action)
            }
        }

        if (voiceProvisional) {
            addLog(LiveSpeaker.SYSTEM, "已按当前语音理解先开始执行", "继续说完若内容有变化，会自动打断并按最终指令重做。")
        }

        val control = object : EngineControl {
            override suspend fun awaitResume() {
                if (pausedFlag) {
                    val deferred = pauseDeferred ?: CompletableDeferred<Unit>().also { pauseDeferred = it }
                    deferred.await()
                }
            }

            override suspend fun pauseForStagnation(streak: Int, stepNo: Int) {
                val message = "连续 $streak 步界面没有变化，已提醒模型更换策略（实时模式不会停下等你）。"
                _state.update { it.copy(notice = message, lastUpdateAt = System.currentTimeMillis()) }
                addLog(LiveSpeaker.SYSTEM, message)
            }

            override fun consumeSteeringInstruction(): String? = null
        }

        val listener = object : EngineListener {
            override fun onPhase(phase: TaskPhase, statusText: String, currentStep: Int, maxSteps: Int) {
                if (gen != generation || !sessionActive) return
                val livePhase = when (phase) {
                    TaskPhase.PREPARING -> LivePhase.PREPARING
                    TaskPhase.THINKING -> LivePhase.THINKING
                    TaskPhase.ACTING -> LivePhase.ACTING
                    TaskPhase.WAITING_CONFIRM, TaskPhase.PAUSED -> LivePhase.PAUSED
                    TaskPhase.ERROR -> LivePhase.ERROR
                    else -> LivePhase.LISTENING
                }
                _state.update { state ->
                    val keepPaused = pausedFlag
                    state.copy(
                        phase = if (keepPaused) LivePhase.PAUSED else livePhase,
                        currentStep = currentStep.coerceAtLeast(0),
                        statusText = if (keepPaused) "已暂停，点击继续或直接说话。" else statusText,
                        lastUpdateAt = System.currentTimeMillis()
                    )
                }
            }

            override fun onStep(step: AgentStep) {
                if (gen != generation || !sessionActive) return
                val now = System.currentTimeMillis()
                val logText = step.thought.trim().ifBlank { step.actionSummary }
                val detail = buildString {
                    append(step.actionSummary)
                    append(" → ")
                    append(if (step.success) "成功" else "失败")
                    if (step.result.isNotBlank()) {
                        append("：")
                        append(step.result.replace(Regex("\\s+"), " ").take(150))
                    }
                }
                _state.update { state ->
                    state.copy(
                        currentStep = step.index,
                        steps = (state.steps + step).takeLast(30),
                        currentThought = if (step.thought.isNotBlank()) step.thought else state.currentThought,
                        currentAction = step.actionSummary,
                        lastResult = step.result.take(260),
                        statusText = "${step.actionSummary} → ${if (step.success) "成功" else "失败"}",
                        lastUpdateAt = now
                    )
                }
                addLog(LiveSpeaker.AGENT, logText, detail)
            }

            override fun onNotice(text: String) {
                if (gen != generation || !sessionActive || text.isBlank()) return
                _state.update { it.copy(notice = text, lastUpdateAt = System.currentTimeMillis()) }
                addLog(LiveSpeaker.SYSTEM, text)
            }

            override fun onVisionUnsupported() {
                if (gen != generation || !sessionActive) return
                val message = "当前模型不接受图片输入，实时互动无法看到屏幕；请换支持视觉的模型或在设置中检查接口。"
                _state.update { it.copy(notice = message, error = message, lastUpdateAt = System.currentTimeMillis()) }
                addLog(LiveSpeaker.SYSTEM, message)
            }

            override fun onUsage(usage: com.novapilot.agent.core.TokenUsage, latencyMs: Long) {
                if (gen != generation || !sessionActive) return
                _state.update { state ->
                    state.copy(
                        lastLatencyMs = latencyMs.coerceAtLeast(0L),
                        totalTokens = state.totalTokens + usage.effectiveTotal.coerceAtLeast(0L),
                        lastUpdateAt = System.currentTimeMillis()
                    )
                }
                val slot = settingsStore.settings.value.safeActiveSlot
                scope.launch {
                    runCatching { usageStore.record(slot, usage, latencyMs) }
                }
            }

            override suspend fun requestConfirmation(request: PendingConfirmation): Boolean {
                if (gen != generation || !sessionActive) return false
                val deferred = CompletableDeferred<Boolean>()
                pendingConfirmation = deferred
                _state.update {
                    it.copy(
                        phase = LivePhase.PAUSED,
                        pendingConfirmation = request,
                        statusText = "等待你确认：${request.actionSummary}",
                        notice = "敏感操作需要你允许后才会继续。",
                        lastUpdateAt = System.currentTimeMillis()
                    )
                }
                addLog(LiveSpeaker.SYSTEM, "需要你确认：${request.actionSummary}", request.riskReason)
                speak("需要你确认：${request.actionSummary.take(24)}。请在通知栏点允许或拒绝，也可以打开星控实时页面操作。")
                return try {
                    val allowed = deferred.await()
                    addLog(LiveSpeaker.SYSTEM, if (allowed) "你已允许该操作" else "你已拒绝该操作")
                    allowed
                } finally {
                    if (pendingConfirmation === deferred) pendingConfirmation = null
                    if (gen == generation && sessionActive) {
                        _state.update { it.copy(pendingConfirmation = null, lastUpdateAt = System.currentTimeMillis()) }
                    }
                }
            }
        }

        try {
            val engine = AgentEngine(
                llm = engineLlm,
                device = liveDevice,
                sleeper = { delay(it) },
                control = control
            )
            val outcome = engine.run(
                RunParams(
                    task = task,
                    settings = runSettings,
                    history = emptyList(),
                    pressHomeAtStart = false,
                    taskImages = emptyList(),
                    context = runContext,
                    liveMode = true,
                    liveProactiveAnnotate = settings.liveProactiveAnnotate
                ),
                listener
            )
            if (gen != generation || !sessionActive) return
            when (outcome) {
                is RunResult.Finished -> {
                    val reply = outcome.message.trim().ifBlank { "完成了。" }
                    _state.update { state ->
                        state.copy(
                            phase = if (pausedFlag) LivePhase.PAUSED else LivePhase.LISTENING,
                            currentThought = reply.take(300),
                            currentAction = "",
                            statusText = "完成：${reply.take(42)}",
                            notice = "",
                            error = "",
                            lastUpdateAt = System.currentTimeMillis()
                        )
                    }
                    addLog(LiveSpeaker.AGENT, reply, "任务完成 · 共 ${outcome.steps.size} 步")
                    speak(reply)
                }
                is RunResult.AskUser -> {
                    val question = outcome.question.trim().ifBlank { "需要你补充一点信息。" }
                    _state.update { state ->
                        state.copy(
                            phase = if (pausedFlag) LivePhase.PAUSED else LivePhase.LISTENING,
                            currentThought = question.take(300),
                            currentAction = "",
                            statusText = "等你回答：${question.take(42)}",
                            notice = question,
                            lastUpdateAt = System.currentTimeMillis()
                        )
                    }
                    addLog(LiveSpeaker.AGENT, question, "需要你回答")
                    speak(question)
                }
                is RunResult.Stopped -> {
                    val reason = outcome.reason.trim().ifBlank { "任务已停止。" }
                    _state.update { state ->
                        state.copy(
                            phase = if (pausedFlag) LivePhase.PAUSED else LivePhase.LISTENING,
                            currentAction = "",
                            statusText = reason.take(60),
                            lastUpdateAt = System.currentTimeMillis()
                        )
                    }
                    addLog(LiveSpeaker.SYSTEM, reason)
                }
                is RunResult.Failed -> {
                    failRun(gen, outcome.message.ifBlank { "任务执行失败。" })
                }
            }
        } catch (e: CancellationException) {
            // 新指令打断 / 用户停止：由新的 submitInstruction 或 stop 更新状态，这里不抢状态
            throw e
        } catch (t: Throwable) {
            if (gen == generation && sessionActive) {
                val message = when (t) {
                    is ApiException -> t.friendlyMessage()
                    is DeviceUnavailableException -> t.message ?: "无障碍服务不可用"
                    else -> t.message ?: t.javaClass.simpleName
                }
                failRun(gen, message)
            }
        } finally {
            if (gen == generation) runJob = null
        }
    }

    private fun failRun(gen: Int, message: String) {
        if (gen != generation || !sessionActive) return
        _state.update {
            it.copy(
                phase = LivePhase.ERROR,
                error = message,
                notice = message,
                currentAction = "",
                statusText = "出错：${message.take(56)}",
                lastUpdateAt = System.currentTimeMillis()
            )
        }
        addLog(LiveSpeaker.SYSTEM, message)
        speak("遇到问题：${message.take(48)}")
    }

    // region ---------- 连续语音 ----------

    private fun shouldIgnoreAsSelfEcho(text: String): Boolean {
        val guard = selfEchoGuardText
        if (guard.isEmpty() || System.currentTimeMillis() > selfEchoGuardUntil) return false
        val heard = text.filter { it in '\u4e00'..'\u9fff' || it.isLetterOrDigit() }.lowercase()
        // 短命令（“停”“暂停”“继续”等）永远放行，避免被长篇 TTS 文本误判成回声
        if (heard.length <= 5) return false
        val spoken = guard.filter { it in '\u4e00'..'\u9fff' || it.isLetterOrDigit() }.lowercase()
        return spoken.contains(heard) || heard.contains(spoken)
    }

private fun handleVoicePartial(text: String) {
        if (!sessionActive) return
        val settings = settingsStore.settings.value
        // 按当前屏幕内容纠正常见同音误识别（如联系人「李嘉」被听成「一家」）
        val corrected = correctByScreen(text).text.trim()
        if (corrected.isEmpty()) return
        if (shouldIgnoreAsSelfEcho(corrected)) return
        _state.update { it.copy(lastPartial = corrected, micError = "", lastUpdateAt = System.currentTimeMillis()) }
        if (!settings.liveContinuousVoice || _state.value.micMuted) return
        partialDebounceJob?.cancel()
        val candidate = corrected
        if (candidate.length < 3) return
        partialDebounceJob = scope.launch(Dispatchers.Main.immediate) {
            delay(AppSettings.LIVE_VOICE_DEBOUNCE_MS)
            val settled = _state.value.lastPartial.trim()
            if (!sessionActive || settled.isEmpty() || settled != candidate) return@launch
            if (settled == lastProvisionalSubmitted) return@launch
            // 停止/暂停这类短命令等最终结果再执行，避免半句话误触发
            if (LiveIntentParser.parse(settled) != LiveCommand.INSTRUCTION) return@launch
            lastProvisionalSubmitted = settled
            provisionalText = settled
            submitInstructionInternal(settled, LiveInputSource.VOICE_PROVISIONAL, provisional = true)
        }
    }

    private fun handleVoiceFinal(text: String) {
        if (!sessionActive) return
        partialDebounceJob?.cancel()
        partialDebounceJob = null
        val raw = text.trim()
        if (raw.isEmpty()) return
        val correction = correctByScreen(raw)
        val clean = correction.text.trim()
        if (clean.isEmpty()) return
        if (shouldIgnoreAsSelfEcho(clean)) return
        if (correction.changed && clean != raw) {
            val detail = correction.corrections.joinToString("；") { "${it.from}→${it.to}" }.take(120)
            addLog(LiveSpeaker.SYSTEM, "已按屏幕内容纠正：$raw → $clean", "界面语境同音纠错：$detail")
        }
        _state.update { it.copy(lastPartial = "", lastHeard = clean, micError = "", lastUpdateAt = System.currentTimeMillis()) }
        val command = LiveIntentParser.parse(clean)
        if (command != LiveCommand.INSTRUCTION) {
            provisionalText = ""
            lastProvisionalSubmitted = ""
            executeCommand(command, "语音")
            return
        }
        val provisional = provisionalText
        lastProvisionalSubmitted = ""
        provisionalText = ""
        if (provisional.isNotBlank() && LiveIntentParser.isSameUtterance(provisional, clean)) {
            _state.update { it.copy(lastInstruction = clean, lastHeard = clean) }
            replaceLastVoiceLog(clean, "语音")
            return
        }
        submitInstructionInternal(clean, LiveInputSource.VOICE, provisional = false)
    }

    private fun replaceLastVoiceLog(text: String, detail: String) {
        _state.update { state ->
            val idx = state.transcript.indexOfLast { it.speaker == LiveSpeaker.USER && it.detail.startsWith("语音") }
            if (idx < 0) return@update state
            val updated = state.transcript.toMutableList()
            updated[idx] = updated[idx].copy(text = text, detail = detail, timestamp = updated[idx].timestamp)
            state.copy(transcript = updated)
        }
    }

    // endregion

    // region ---------- 屏幕标注 ----------

    private fun onAnnotation(annotation: LiveAnnotation) {
        _state.update { state ->
            state.copy(
                annotations = (state.annotations + annotation).takeLast(4),
                lastUpdateAt = System.currentTimeMillis()
            )
        }
        addLog(LiveSpeaker.AGENT, annotation.summary(), "屏幕标注（会自动消失）")
        val id = annotation.id
        annotationJobs[id]?.cancel()
        annotationJobs[id] = scope.launch {
            delay(annotation.durationMs)
            removeAnnotation(id)
        }
    }

    private fun removeAnnotation(id: String) {
        annotationJobs.remove(id)
        _state.update { state ->
            val remaining = state.annotations.filterNot { it.id == id }
            if (remaining.size == state.annotations.size) state else state.copy(annotations = remaining)
        }
    }

    fun clearAnnotations() {
        annotationJobs.values.forEach { it.cancel() }
        annotationJobs.clear()
        _state.update { it.copy(annotations = emptyList(), lastUpdateAt = System.currentTimeMillis()) }
        addLog(LiveSpeaker.SYSTEM, "已清除屏幕标注")
    }

    // endregion

    // region ---------- TTS ----------

    private fun initTts() {
        if (tts != null) return
        val instance = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val engine = tts ?: return@TextToSpeech
                ttsReady = true
                runCatching {
                    val result = engine.setLanguage(Locale.getDefault())
                    if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                        engine.setLanguage(Locale.CHINA)
                    }
                }
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        val current = currentUtteranceId ?: return
                        if (utteranceId != null && utteranceId != current) return
                        _state.update { it.copy(speaking = true, lastUpdateAt = System.currentTimeMillis()) }
                        // 从 onStart 才开始监听：此时 TTS 真正出声，预热期采集到的才是回声底噪，避免引擎启动慢时把开头播报误判成用户说话。
                        startBargeMonitorForCurrentUtterance()
                    }

                    override fun onDone(utteranceId: String?) {
                        finishSpeaking(utteranceId)
                    }

                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        finishSpeaking(utteranceId)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        finishSpeaking(utteranceId)
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        finishSpeaking(utteranceId)
                    }
                })
            } else {
                ttsReady = false
            }
        }
        tts = instance
    }

    /** TTS 播报结束/失败/被停止时统一收尾：只接受当前 utterance 的回调，取消看门狗并恢复语音监听。 */
    private fun finishSpeaking(utteranceId: String? = null) {
        if (utteranceId != null && utteranceId != currentUtteranceId) return
        currentUtteranceId = null
        stopBargeMonitor()
        ttsWatchdogJob?.cancel()
        ttsWatchdogJob = null
        if (!sessionActive) return
        if (_state.value.speaking) {
            _state.update { it.copy(speaking = false, lastUpdateAt = System.currentTimeMillis()) }
        }
        resumeVoiceAfterSpeech()
    }

    /**
     * 播报期间保持“语音打断”监听；一旦检测到用户开口，立刻停掉 TTS 并把预卷音频交给 ASR，
     * 不用等 AI 说完就能直接下达新指令。
     */
    private fun startBargeMonitorForCurrentUtterance() {
        val utteranceId = currentUtteranceId ?: return
        scope.launch(Dispatchers.Main.immediate) {
            if (!sessionActive || currentUtteranceId != utteranceId || !canBargeIn()) return@launch
            stopBargeMonitor()
            val detector = BargeInDetector(
                context = appContext,
                onDetected = { preroll -> onBargeInDetected(utteranceId, preroll) },
                onMonitorError = { message ->
                    scope.launch(Dispatchers.Main.immediate) {
                        if (sessionActive) addLog(LiveSpeaker.SYSTEM, "语音打断监听异常：$message", "TTS 结束后会自动恢复收音")
                    }
                },
                onMonitorReady = { threshold, echoCanceled ->
                    scope.launch(Dispatchers.Main.immediate) {
                        if (sessionActive && !bargeReadyLogged) {
                            bargeReadyLogged = true
                            addLog(
                                LiveSpeaker.SYSTEM,
                                if (echoCanceled) "播报语音打断已就绪：直接开口就能打断"
                                else "播报语音打断已就绪（回声消除不可用，请靠近手机或稍大声说）",
                                "语音打断 · 回声消除${if (echoCanceled) "已开启" else "不可用"} · 触发阈值 ${threshold.toInt()}"
                            )
                        }
                    }
                }
            )
            bargeDetector = detector
            detector.start()
        }
    }

    private fun stopBargeMonitor() {
        val detector = bargeDetector
        bargeDetector = null
        runCatching { detector?.stop() }
    }

    private fun canBargeIn(): Boolean {
        if (!sessionActive) return false
        val settings = settingsStore.settings.value
        val current = _state.value
        return settings.liveContinuousVoice && settings.liveSpeakReplies &&
            current.micEnabled && !current.micMuted && hasRecordPermission() && voice != null
    }

    /** 用户开口（或输入文字/点暂停）打断 TTS：立即静音 AI 输出并恢复收音，可带开口前的音频预卷。 */
    private fun onBargeInDetected(utteranceId: String, preroll: ShortArray?) {
        if (!sessionActive || currentUtteranceId != utteranceId) return
        // 记录被打断的播报文本，短时间内若 ASR 收到高度重合的长句，视为 TTS 自身回声丢弃
        selfEchoGuardText = currentUtteranceText
        selfEchoGuardUntil = System.currentTimeMillis() + 3500L
        currentUtteranceId = null
        currentUtteranceText = ""
        ttsWatchdogJob?.cancel()
        ttsWatchdogJob = null
        stopBargeMonitor()
        runCatching { tts?.stop() }
        _state.update {
            it.copy(
                speaking = false,
                statusText = liveStatusAfterInterrupt(it),
                lastUpdateAt = System.currentTimeMillis()
            )
        }
        addLog(LiveSpeaker.SYSTEM, "检测到你开口，已打断播报", "立即恢复收音并听你说")
        resumeVoiceAfterSpeech(preroll)
    }

    private fun stopSpeechForUserInterrupt(resumeVoice: Boolean, preroll: ShortArray? = null) {
        val hadSpeech = currentUtteranceId != null || _state.value.speaking || bargeDetector != null
        if (!hadSpeech) return
        currentUtteranceId = null
        ttsWatchdogJob?.cancel()
        ttsWatchdogJob = null
        stopBargeMonitor()
        runCatching { tts?.stop() }
        if (_state.value.speaking) {
            _state.update { it.copy(speaking = false, lastUpdateAt = System.currentTimeMillis()) }
        }
        if (resumeVoice) resumeVoiceAfterSpeech(preroll)
    }

    private fun liveStatusAfterInterrupt(state: LiveUiState): String = when (state.phase) {
        LivePhase.LISTENING, LivePhase.IDLE -> "正在听你说…"
        LivePhase.PREPARING -> "已收到，正在读取屏幕（还没开始思考）…"
        LivePhase.THINKING -> "大模型思考中…"
        LivePhase.ACTING -> "正在执行…"
        LivePhase.PAUSED -> state.statusText
        LivePhase.CONNECTING -> "正在连接…"
        LivePhase.ERROR -> state.statusText
        else -> state.statusText
    }

    private fun speak(text: String) {
        if (!settingsStore.settings.value.liveSpeakReplies || !sessionActive) return
        val clean = sanitizeForSpeech(text)
        if (clean.isBlank() || !ttsReady) return
        ttsWatchdogJob?.cancel()
        runCatching {
            voice?.pause()
            val utterance = clean.take(150)
            val utteranceId = "nova-live-${System.currentTimeMillis()}"
            currentUtteranceId = utteranceId
            currentUtteranceText = utterance
            val result = tts?.speak(utterance, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            if (result == TextToSpeech.ERROR) {
                finishSpeaking(utteranceId)
                return
            }
            // 播报期间不再“关麦”：TTS 真正开始出声（onStart）后启动带 AEC 的轻量监听，用户一开口立即打断 TTS
            // 兜底：部分机型 TTS 不回调 onDone/onStop，这里按时长自动恢复收音，避免一直“正在播报”听不见用户。
            val timeoutMs = (utterance.length * 180L + 5000L).coerceIn(8000L, 20000L)
            ttsWatchdogJob = scope.launch {
                delay(timeoutMs)
                if (currentUtteranceId != utteranceId) return@launch
                if (sessionActive && _state.value.speaking) {
                    addLog(LiveSpeaker.SYSTEM, "语音播报超时，已自动恢复语音收音")
                }
                finishSpeaking(utteranceId)
            }
        }
    }

    private fun resumeVoiceAfterSpeech(preroll: ShortArray? = null) {
        if (!sessionActive) return
        val settings = settingsStore.settings.value
        if (settings.liveContinuousVoice && !_state.value.micMuted && _state.value.micEnabled) {
            if (preroll != null && preroll.isNotEmpty()) {
                voice?.resumeWithPreroll(preroll)
            } else {
                voice?.resume()
            }
        }
    }

    private fun shutdownTts() {
        ttsWatchdogJob?.cancel()
        ttsWatchdogJob = null
        currentUtteranceId = null
        ttsReady = false
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
    }

    private fun sanitizeForSpeech(raw: String): String {
        var text = raw.trim()
        if (text.isEmpty()) return ""
        text = text.replace(Regex("```[\\s\\S]*?```"), " ")
        text = text.replace(Regex("https?://\\S+"), "链接")
        text = text.replace(Regex("[{}\\[\\]\"`*_#>|]"), " ")
        text = text.replace(Regex("\\s+"), " ").trim()
        return text.take(160)
    }

    // endregion

    // region ---------- 公共辅助 ----------

    fun resolveConfirmation(allow: Boolean) {
        val deferred = pendingConfirmation
        if (deferred != null && !deferred.isCompleted) deferred.complete(allow)
    }

    fun clearTranscript() {
        _state.update { it.copy(transcript = emptyList(), lastUpdateAt = System.currentTimeMillis()) }
    }

    private fun hasRecordPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun addLog(speaker: LiveSpeaker, text: String, detail: String = "") {
        val clean = text.trim()
        if (clean.isEmpty() && detail.isBlank()) return
        _state.update { state ->
            val entry = LiveLogEntry(speaker = speaker, text = clean.take(600), detail = detail.take(400))
            state.copy(
                transcript = (state.transcript + entry).takeLast(80),
                lastUpdateAt = entry.timestamp
            )
        }
    }

    // endregion
}