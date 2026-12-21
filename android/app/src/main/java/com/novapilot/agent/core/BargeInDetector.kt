package com.novapilot.agent.core

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Handler
import android.os.Looper
import android.os.Process
import androidx.core.content.ContextCompat
import kotlin.math.sqrt

/**
 * TTS 播报期间的「语音打断」监听器（v1.8.5）：
 * - 播报时实时页的 ASR 会暂停收音，本监听器接管麦克风；
 * - 使用 VOICE_COMMUNICATION + 系统回声消除（AEC）尽量滤掉手机自己 TTS 的声音，
 *   只保留最近约 500ms 的音频预卷（pre-roll）；
 * - 当检测到用户持续开口（连续 2 个 100ms 窗口明显高于回声底噪）时，立即回调
 *   onDetected(preroll)。LiveController 收到后立刻停掉 TTS、恢复 ASR 并把这 500ms
 *   预卷一起喂给识别器，避免用户第一句话被吞掉；
 * - 只对 TTS 播报的几秒钟生效，播报结束/停止会立刻释放麦克风。
 */
class BargeInDetector(
    private val context: Context,
    private val onDetected: (ShortArray?) -> Unit,
    private val onMonitorError: (String) -> Unit = {}
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var running: Boolean = false
    @Volatile private var record: AudioRecord? = null
    @Volatile private var thread: Thread? = null
    @Volatile private var triggered: Boolean = false

    fun start() {
        mainHandler.post {
            if (running) return@post
            if (!hasRecordPermission()) return@post
            triggered = false
            running = true
            val t = Thread({ runMonitor() }, "nova-barge-monitor").apply { isDaemon = true }
            thread = t
            t.start()
        }
    }

    fun stop() {
        mainHandler.post {
            running = false
            val rec = record
            record = null
            if (rec != null) runCatching { rec.stop() }
        }
    }

    @SuppressLint("MissingPermission")
    private fun runMonitor() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        var rec: AudioRecord? = null
        var aec: AcousticEchoCanceler? = null
        var ns: NoiseSuppressor? = null
        try {
            // 刚停掉 ASR 收音时旧 AudioRecord 可能还在释放，稍等并重试几次。
            var attempts = 0
            while (running && rec == null && attempts < 6) {
                rec = createAudioRecord()
                if (rec == null) {
                    Thread.sleep(80L)
                    attempts += 1
                }
            }
            val active = rec ?: run {
                onMonitorError("播报期间无法启动语音打断监听")
                return
            }
            record = active
            if (!running) return
            aec = runCatching {
                if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(active.audioSessionId)?.apply { enabled = true } else null
            }.getOrNull()
            ns = runCatching {
                if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(active.audioSessionId)?.apply { enabled = true } else null
            }.getOrNull()
            active.startRecording()
            if (active.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IllegalStateException("麦克风没有进入录音状态")
            }

            val buffer = ShortArray(CHUNK_SAMPLES)
            val preroll = ArrayDeque<ShortArray>()
            val startedAt = System.currentTimeMillis()
            var echoPeak = 0.0
            var calibrated = false
            var aboveCount = 0
            var appliedPreRoll: ShortArray? = null

            while (running && !triggered) {
                val read = active.read(buffer, 0, buffer.size)
                if (read < 0) break
                if (read == 0) continue
                val chunk = if (read == buffer.size) buffer.copyOf() else buffer.copyOf(read)
                preroll.addLast(chunk)
                while (preroll.size > PREROLL_CHUNKS) preroll.removeFirst()
                val rms = rms(chunk)
                val elapsed = System.currentTimeMillis() - startedAt
                if (elapsed < WARMUP_MS) {
                    // 预热期只测量 TTS 回声峰值，不允许触发打断；用户若已开口，预卷会保留开头音频。
                    echoPeak = maxOf(echoPeak, rms)
                    continue
                }
                if (!calibrated) {
                    calibrated = true
                    echoPeak = maxOf(echoPeak, rms)
                }
                val threshold = maxOf(ABB_MIN_RMS, echoPeak * ECHO_FACTOR)
                if (rms >= threshold) {
                    aboveCount += 1
                    if (aboveCount >= REQUIRED_CONSECUTIVE) {
                        triggered = true
                        running = false
                        appliedPreRoll = flatten(preroll)
                        break
                    }
                } else {
                    aboveCount = 0
                    // 只用低于阈值的 RM 缓慢更新回声峰值，避免把用户语音当成回声底噪
                    if (rms > echoPeak) echoPeak = echoPeak * 0.85 + rms * 0.15
                }
            }
            if (triggered) {
                val pre = appliedPreRoll
                mainHandler.post {
                    if (triggered) {
                        onDetected(pre)
                        // 给调用方留出停 TTS / 切回 ASR 的时间，本线程立刻释放麦克风
                    }
                }
            }
        } catch (t: Throwable) {
            if (running && !triggered) onMonitorError("语音打断监听异常：${t.message ?: t.javaClass.simpleName}")
        } finally {
            running = false
            if (record === rec) record = null
            runCatching { aec?.enabled = false }
            runCatching { aec?.release() }
            runCatching { ns?.enabled = false }
            runCatching { ns?.release() }
            runCatching { rec?.stop() }
            runCatching { rec?.release() }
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
        // VOICE_COMMUNICATION 会启用系统回声消除路径，优先使用；不支持时依次降级。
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
        private const val PREROLL_CHUNKS = 5
        private const val WARMUP_MS = 700L
        private const val ABB_MIN_RMS = 2600.0
        private const val ECHO_FACTOR = 1.75
        private const val REQUIRED_CONSECUTIVE = 3
    }
}