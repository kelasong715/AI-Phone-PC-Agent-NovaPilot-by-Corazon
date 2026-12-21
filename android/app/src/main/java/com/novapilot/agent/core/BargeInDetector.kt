package com.novapilot.agent.core

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import androidx.core.content.ContextCompat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/**
 * TTS 播报期间的「语音打断」监听器（v1.8.7 重做）：
 * - 只在 TTS 的 onStart 回调之后启动，避免 TTS 引擎启动延迟导致预热期没有回声、把开头播报误判成用户开口；
 * - 使用 VOICE_COMMUNICATION + 系统回声消除（AEC，需 MODIFY_AUDIO_SETTINGS 权限），只保留最近约 600ms 音频预卷；
 * - 预热期取 60 分位回声底噪（而不是最大值，避免 TTS 某一两个峰值把阈值抬得过高；静音段不参与校准），
 *   阈值 = max(800, 底噪 × 1.65) 且封顶 6500；连续 2 个 100ms 窗口超过阈值即触发，能捕捉「停」这类短命令；
 * - 触发后先释放本监听器的 AudioRecord，再把预卷回调给 LiveController，避免和恢复的 ASR 抢麦克风。
 */
class BargeInDetector(
    private val context: Context,
    private val onDetected: (ShortArray?) -> Unit,
    private val onMonitorError: (String) -> Unit = {},
    private val onMonitorReady: (threshold: Double, echoCanceled: Boolean) -> Unit = { _, _ -> }
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var running: Boolean = false
    @Volatile private var record: AudioRecord? = null
    @Volatile private var triggered: Boolean = false

    fun start() {
        mainHandler.post {
            if (running) return@post
            if (!hasRecordPermission()) {
                onMonitorError("未授予麦克风权限，无法在播报时监听语音打断")
                return@post
            }
            triggered = false
            running = true
            Thread({ runMonitor() }, "nova-barge-monitor").apply {
                isDaemon = true
                start()
            }
        }
    }

    fun stop() {
        val releaseNow = {
            running = false
            val rec = record
            record = null
            if (rec != null) {
                // 同步 stop + release，确保紧接着恢复的 ASR 能立刻拿到麦克风。
                runCatching { rec.stop() }
                runCatching { rec.release() }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) releaseNow() else mainHandler.post(releaseNow)
    }

    @SuppressLint("MissingPermission")
    private fun runMonitor() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        var rec: AudioRecord? = null
        var aec: AcousticEchoCanceler? = null
        var detectedPreroll: ShortArray? = null
        var errorMessage: String? = null
        try {
            // 刚停掉 ASR 收音时旧 AudioRecord 可能还在释放，稍等并重试几次。
            var attempts = 0
            while (running && rec == null && attempts < 8) {
                rec = createAudioRecord()
                if (rec == null) {
                    Thread.sleep(70L)
                    attempts += 1
                }
            }
            val active = rec ?: run {
                if (running) errorMessage = "播报期间无法启动语音打断监听（麦克风被占用）"
                return@runMonitor
            }
            record = active
            if (!running) return@runMonitor
            active.startRecording()
            if (active.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                errorMessage = "播报期间语音打断监听没有进入录音状态"
                return@runMonitor
            }

            // 在带 Looper 的主线程上创建 AEC，兼容部分国产 ROM 对 AudioEffect 线程的要求。
            aec = attachEchoCanceler(active.audioSessionId)
            val echoCanceled = aec != null

            val buffer = ShortArray(CHUNK_SAMPLES)
            val preroll = ArrayDeque<ShortArray>()
            val warmupSamples = ArrayList<Double>(8)
            val warmupStart = SystemClock.elapsedRealtime()
            var threshold = Double.NaN
            var aboveCount = 0
            var readyPosted = false

            while (running && !triggered) {
                val read = active.read(buffer, 0, buffer.size)
                if (read < 0) {
                    if (running && !triggered) errorMessage = "麦克风读取失败（错误码 $read）"
                    break
                }
                if (read == 0) continue
                val chunk = if (read == buffer.size) buffer.copyOf() else buffer.copyOf(read)
                preroll.addLast(chunk)
                while (preroll.size > PREROLL_CHUNKS) preroll.removeFirst()
                val rms = rms(chunk)

                if (threshold.isNaN()) {
                    // 忽略 TTS 真正出声前的静音段，避免把静音当底噪校准、TTS 一出声就误触发。
                    if (rms >= SILENCE_RMS) warmupSamples.add(rms)
                    val elapsed = SystemClock.elapsedRealtime() - warmupStart
                    if (warmupSamples.size < WARMUP_MIN_SAMPLES && elapsed < WARMUP_MAX_WAIT_MS) continue
                    threshold = computeBargeThreshold(warmupSamples)
                    aboveCount = 0
                    if (!readyPosted) {
                        readyPosted = true
                        val reportThreshold = threshold
                        mainHandler.post { onMonitorReady(reportThreshold, echoCanceled) }
                    }
                    continue
                }

                if (rms >= threshold) {
                    aboveCount += 1
                    if (aboveCount >= REQUIRED_CONSECUTIVE) {
                        triggered = true
                        detectedPreroll = flatten(preroll)
                        break
                    }
                } else {
                    aboveCount = 0
                }
            }
        } catch (t: Throwable) {
            if (running && !triggered) {
                errorMessage = "语音打断监听异常：${t.message ?: t.javaClass.simpleName}"
            }
        } finally {
            running = false
            if (record === rec) record = null
            runCatching { aec?.enabled = false }
            runCatching { aec?.release() }
            runCatching { rec?.stop() }
            runCatching { rec?.release() }
        }

        if (triggered) {
            // 先释放麦克风，再通知主线程停 TTS / 恢复 ASR，避免抢麦。
            mainHandler.post { onDetected(detectedPreroll) }
        } else {
            errorMessage?.let { message ->
                mainHandler.post { onMonitorError(message) }
            }
        }
    }

    private fun attachEchoCanceler(sessionId: Int): AcousticEchoCanceler? {
        if (!AcousticEchoCanceler.isAvailable()) return null
        var effect: AcousticEchoCanceler? = null
        val latch = CountDownLatch(1)
        mainHandler.post {
            effect = runCatching {
                AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
            }.getOrNull()?.takeIf { runCatching { it.enabled }.getOrDefault(false) }
            latch.countDown()
        }
        runCatching { latch.await(500L, TimeUnit.MILLISECONDS) }
        return effect
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(): AudioRecord? {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(0)
        val bufferBytes = maxOf(minBuffer * 2, CHUNK_SAMPLES * 2 * 4)
        // VOICE_COMMUNICATION 走系统回声消除路径；不支持时再降级到 VOICE_RECOGNITION / MIC。
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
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

    private fun rms(samples: ShortArray): Double {
        if (samples.isEmpty()) return 0.0
        var sum = 0.0
        for (s in samples) {
            val v = s.toDouble()
            sum += v * v
        }
        return sqrt(sum / samples.size)
    }

    private fun flatten(chunks: ArrayDeque<ShortArray>): ShortArray? {
        if (chunks.isEmpty()) return null
        val total = chunks.sumOf { it.size }
        if (total <= 0) return null
        val out = ShortArray(total)
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(out, offset)
            offset += chunk.size
        }
        return out
    }

    private fun hasRecordPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    companion object {
        private const val SAMPLE_RATE = 16000
        private const val CHUNK_SAMPLES = 1600
        private const val PREROLL_CHUNKS = 6
        private const val SILENCE_RMS = 220.0
        private const val WARMUP_MIN_SAMPLES = 4
        private const val WARMUP_MAX_WAIT_MS = 1400L
        private const val MIN_VOICE_RMS = 800.0
        private const val MAX_VOICE_RMS = 6500.0
        private const val ECHO_FACTOR = 1.65
        private const val REQUIRED_CONSECUTIVE = 2

        /**
         * 根据预热期 TTS 回声 RMS 样本计算打断阈值：
         * 取 60 分位作为回声底噪（避免个别峰值把阈值抬得过高），乘 1.65 并限制在 [800, 6500]。
         * 纯函数便于单测；没有样本时返回最小阈值。
         */
        internal fun computeBargeThreshold(rmsSamples: List<Double>): Double {
            if (rmsSamples.isEmpty()) return MIN_VOICE_RMS
            val sorted = rmsSamples.sorted()
            val index = ((sorted.size - 1) * 0.60).toInt().coerceIn(0, sorted.lastIndex)
            val floor = sorted[index].coerceAtLeast(0.0)
            return (floor * ECHO_FACTOR).coerceIn(MIN_VOICE_RMS, MAX_VOICE_RMS)
        }
    }
}