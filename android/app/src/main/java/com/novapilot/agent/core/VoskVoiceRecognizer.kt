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
import androidx.core.content.ContextCompat
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.SequenceInputStream
import java.util.Collections
import java.util.concurrent.Executors
import java.util.zip.ZipInputStream

/**
 * 内置离线中文语音识别（Vosk small-cn 0.22 + AudioRecord）：
 * - 不依赖系统 SpeechRecognizer / Google 语音服务，荣耀/华为等国产 ROM 上也能直接听中文；
 * - 16kHz 单声道 PCM 持续流式识别，Vosk 自动断句：未断句前持续回传 partial（边说边做），静音后回传 final；
 * - pause（TTS 播报/静音）会真正停掉 AudioRecord 释放麦克风，resume 时重置识别器继续听；
 * - 模型只在首次使用时从 assets 解压到私有目录（约 68MB），之后复用内存里的 Model，启动只需几十毫秒；
 * - 所有回调切回主线程，并带 generation 校验，旧线程迟到结果不会污染新会话。
 */
class VoskVoiceRecognizer(
    private val context: Context,
    private val onPartial: (String) -> Unit,
    private val onFinal: (String) -> Unit,
    private val onListeningChanged: (Boolean) -> Unit,
    private val onError: (String) -> Unit
) : LiveVoiceInput {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val prepareExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "nova-vosk-prep").apply { isDaemon = true }
    }
    private val audioLock = Any()

    @Volatile private var generation: Int = 0
    @Volatile private var wanted: Boolean = false
    @Volatile private var paused: Boolean = false
    @Volatile private var loopRunning: Boolean = false

    private var audioThread: Thread? = null
    @Volatile private var audioRecord: AudioRecord? = null
    private var recognizer: Recognizer? = null

    private var loadingModel: Boolean = false
    private var retryCount: Int = 0
    private var lastPartial: String = ""
    private var listeningFlag: Boolean = false
    private var lastReportedError: String = ""
    private var pendingPreroll: ShortArray? = null

    override fun start() {
        mainHandler.post {
            if (wanted) return@post
            wanted = true
            paused = false
            retryCount = 0
            generation += 1
            if (!hasRecordPermission()) {
                wanted = false
                setListening(false)
                reportError("未授予麦克风权限，无法使用内置离线语音；请点击实时页的「开启语音」授权。")
                return@post
            }
            if (VoiceModelStore.get() != null) {
                clearError()
                startAudioInternal(generation)
            } else {
                prepareModel()
            }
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
            generation += 1
            clearError()
            stopAudio()
            setListening(false)
            if (VoiceModelStore.get() != null) startAudioInternal(generation) else prepareModel()
        }
    }

    override fun pause() {
        mainHandler.post {
            paused = true
            generation += 1
            stopAudio()
            setListening(false)
        }
    }

    override fun resume() {
        mainHandler.post {
            if (!wanted || !paused) return@post
            paused = false
            generation += 1
            clearError()
            if (VoiceModelStore.get() != null) startAudioInternal(generation) else prepareModel()
        }
    }

    override fun resumeWithPreroll(preroll: ShortArray?) {
        mainHandler.post {
            if (!wanted) return@post
            paused = false
            generation += 1
            pendingPreroll = preroll?.takeIf { it.isNotEmpty() }
            clearError()
            stopAudio()
            if (VoiceModelStore.get() != null) startAudioInternal(generation) else prepareModel()
        }
    }

    override fun stop() {
        mainHandler.post {
            wanted = false
            paused = false
            generation += 1
            pendingPreroll = null
            stopAudio()
            setListening(false)
        }
    }

    private fun prepareModel() {
        if (loadingModel) return
        loadingModel = true
        setListening(false)
        reportError("正在加载内置离线中文语音模型（首次约需 3～8 秒，之后秒开）…")
        prepareExecutor.execute {
            try {
                VoiceModelStore.loadOrGet(context)
                mainHandler.post {
                    loadingModel = false
                    if (!wanted || paused) return@post
                    clearError()
                    startAudioInternal(generation)
                }
            } catch (t: Throwable) {
                mainHandler.post {
                    loadingModel = false
                    if (!wanted || paused) return@post
                    retryCount += 1
                    reportError("内置离线语音模型加载失败（第 $retryCount 次）：${t.message ?: t.javaClass.simpleName}；仍可用文字指令。")
                    scheduleRetry(generation, 1200L * retryCount.coerceAtMost(4))
                }
            }
        }
    }

    private fun startAudioInternal(gen: Int) {
        prepareExecutor.execute {
            val previous = audioThread
            if (previous != null && previous.isAlive) {
                runCatching { previous.join(600) }
            }
            if (!alive(gen)) return@execute
            try {
                startRecording(gen)
            } catch (t: Throwable) {
                mainHandler.post {
                    if (!alive(gen)) return@post
                    setListening(false)
                    retryCount += 1
                    reportError("内置离线语音启动失败（第 $retryCount 次）：${t.message ?: t.javaClass.simpleName}，正在重试…")
                    scheduleRetry(gen, 400L * retryCount.coerceAtMost(5))
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startRecording(gen: Int) {
        val model = VoiceModelStore.get() ?: throw IllegalStateException("语音模型尚未就绪")
        synchronized(audioLock) {
            val rec = recognizer ?: runCatching { Recognizer(model, SAMPLE_RATE.toFloat()) }
                .getOrElse { throw IllegalStateException("离线识别器初始化失败：${it.message ?: "未知错误"}") }
                .also { recognizer = it }
            runCatching { rec.reset() }
        }
        val record = createAudioRecord()
            ?: throw IllegalStateException("麦克风被占用或无法初始化（可能被其他应用录音占用）")
        try {
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IllegalStateException("麦克风没有进入录音状态")
            }
        } catch (t: Throwable) {
            runCatching { record.release() }
            throw t
        }
        lastPartial = ""
        loopRunning = true
        audioRecord = record
        val thread = Thread({ runAudioLoop(gen, record) }, "nova-vosk-audio")
        audioThread = thread
        thread.start()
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

    private fun runAudioLoop(gen: Int, record: AudioRecord) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val rec = synchronized(audioLock) { recognizer }
        var failure: String? = null
        try {
            if (rec == null) throw IllegalStateException("离线识别器未初始化")
            if (!alive(gen)) return
            // 语音打断时带回用户开口前约 500ms 的预卷，重置识别器后先喂进去，避免第一句话被吞掉。
            val preroll = pendingPreroll
            pendingPreroll = null
            if (preroll != null && preroll.isNotEmpty()) {
                var offset = 0
                while (offset < preroll.size && alive(gen)) {
                    val len = minOf(CHUNK_SAMPLES, preroll.size - offset)
                    val chunk = preroll.copyOfRange(offset, offset + len)
                    runCatching { rec.acceptWaveForm(chunk, len) }
                    offset += len
                }
            }
            mainHandler.post {
                if (alive(gen)) {
                    retryCount = 0
                    clearError()
                    setListening(true)
                }
            }
            val buffer = ShortArray(CHUNK_SAMPLES)
            while (loopRunning && alive(gen)) {
                val read = record.read(buffer, 0, buffer.size)
                if (read < 0) {
                    failure = "麦克风读取失败（错误码 $read）"
                    break
                }
                if (read == 0) continue
                val endpoint = runCatching { rec.acceptWaveForm(buffer, read) }
                    .getOrElse { throw IllegalStateException("离线识别出错：${it.message ?: "未知错误"}") }
                if (endpoint) {
                    val text = VoskTextNormalizer.normalize(
                        VoskTextNormalizer.extract(rec.result, "text")
                    )
                    lastPartial = ""
                    if (text.isNotEmpty()) {
                        mainHandler.post {
                            if (alive(gen)) {
                                retryCount = 0
                                clearError()
                                onFinal(text)
                            }
                        }
                    }
                } else {
                    val partial = VoskTextNormalizer.normalize(
                        VoskTextNormalizer.extract(rec.partialResult, "partial")
                    )
                    if (partial.isNotEmpty() && partial != lastPartial) {
                        lastPartial = partial
                        mainHandler.post {
                            if (alive(gen)) {
                                retryCount = 0
                                clearError()
                                onPartial(partial)
                            }
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            failure = t.message ?: t.javaClass.simpleName
        } finally {
            runCatching { record.stop() }
            runCatching { record.release() }
            if (audioRecord === record) audioRecord = null
            synchronized(audioLock) { runCatching { rec?.reset() } }
            val retryGen = if (loopRunning) gen else -1
            loopRunning = false
            mainHandler.post {
                if (gen == generation) setListening(false)
                if (retryGen == gen && alive(gen)) {
                    retryCount += 1
                    val detail = failure?.takeIf { it.isNotBlank() }
                    reportError(
                        if (detail != null) "内置离线语音中断（第 $retryCount 次）：$detail，正在重连…"
                        else "内置离线语音意外中断（第 $retryCount 次），正在重连…"
                    )
                    scheduleRetry(gen, 400L * retryCount.coerceAtMost(5))
                }
            }
        }
    }

    /** 在主线程调用：停止录音并让旧线程在后台自行退出；下一次启动会先等旧线程结束再占用麦克风。 */
    private fun stopAudio() {
        loopRunning = false
        val rec = audioRecord
        audioRecord = null
        runCatching { rec?.stop() }
        val old = audioThread
        audioThread = null
        if (old != null) {
            prepareExecutor.execute { runCatching { old.join(700) } }
        }
    }

    private fun scheduleRetry(gen: Int, delayMs: Long) {
        mainHandler.postDelayed({
            if (alive(gen)) startAudioInternal(gen)
        }, delayMs)
    }

    private fun alive(gen: Int): Boolean = gen == generation && wanted && !paused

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

    private object VoiceModelStore {
        /** 模型 zip 以 3 个分卷随 assets 打包（绕过 GitHub 单文件 API 限制），运行时按顺序拼接成完整 zip 流解压。 */
        private const val ASSET_PART_PREFIX = "vosk-model-small-cn-0.22.zip"
        private val ASSET_PARTS = listOf("$ASSET_PART_PREFIX.001", "$ASSET_PART_PREFIX.002", "$ASSET_PART_PREFIX.003")
        private const val MODEL_DIR = "vosk-model-small-cn-0.22"
        private const val READY_MARKER = ".nova-model-ready"
        private const val READY_VERSION = "small-cn-0.22-v1"

        @Volatile private var model: Model? = null

        fun get(): Model? = model

        @Synchronized
        fun loadOrGet(context: Context): Model {
            model?.let { return it }
            val target = File(context.filesDir, MODEL_DIR)
            val marker = File(target, READY_MARKER)
            if (!marker.exists() || marker.readText().trim() != READY_VERSION || !File(target, "am/final.mdl").exists()) {
                extractFromAssets(context, target, marker)
            }
            val loaded = Model(target.absolutePath)
            model = loaded
            return loaded
        }

        private fun openModelZip(context: Context): InputStream {
            val opened = ArrayList<InputStream>(ASSET_PARTS.size)
            try {
                for (part in ASSET_PARTS) opened.add(context.assets.open(part))
            } catch (t: Throwable) {
                opened.forEach { runCatching { it.close() } }
                throw t
            }
            return SequenceInputStream(Collections.enumeration(opened))
        }

        private fun extractFromAssets(context: Context, target: File, marker: File) {
            val temp = File(context.filesDir, "$MODEL_DIR.tmp")
            if (temp.exists()) temp.deleteRecursively()
            if (!temp.mkdirs()) throw IllegalStateException("无法创建模型目录")
            val tempRoot = temp.canonicalPath + File.separator
            try {
                openModelZip(context).use { input ->
                    ZipInputStream(input).use { zip ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val entry = zip.nextEntry ?: break
                            val rawName = entry.name.replace('\\', '/')
                            val name = rawName.substringAfter("$MODEL_DIR/", rawName).trimStart('/')
                            if (name.isEmpty()) continue
                            val outFile = File(temp, name)
                            if (!outFile.canonicalPath.startsWith(tempRoot)) {
                                throw IllegalStateException("模型压缩包路径异常")
                            }
                            if (entry.isDirectory) {
                                outFile.mkdirs()
                            } else {
                                outFile.parentFile?.mkdirs()
                                FileOutputStream(outFile).use { out ->
                                    while (true) {
                                        val n = zip.read(buffer)
                                        if (n <= 0) break
                                        out.write(buffer, 0, n)
                                    }
                                }
                            }
                            zip.closeEntry()
                        }
                    }
                }
                if (!File(temp, "am/final.mdl").exists()) throw IllegalStateException("模型压缩包缺少必要文件")
                if (target.exists()) target.deleteRecursively()
                if (!temp.renameTo(target)) throw IllegalStateException("无法写入模型目录")
                marker.writeText(READY_VERSION)
            } catch (t: Throwable) {
                runCatching { temp.deleteRecursively() }
                throw t
            }
        }
    }

    private companion object {
        const val SAMPLE_RATE = 16000
        const val CHUNK_SAMPLES = 1600 // 100ms @ 16kHz
    }
}