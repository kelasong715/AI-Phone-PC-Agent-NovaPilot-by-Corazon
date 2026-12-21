package com.novapilot.agent

import com.novapilot.agent.core.LiveOrbMotion
import com.novapilot.agent.core.LivePhase
import com.novapilot.agent.core.LiveUiState
import com.novapilot.agent.core.LiveVisualMode
import com.novapilot.agent.core.VoiceErrorKind
import com.novapilot.agent.core.VoiceRecoveryPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.8.2：Skydive 云朵动效参数（倾听呼吸 / 干活旋转）与连续语音恢复策略。 */
class LiveVoiceV182Test {

    // ---------- Skydive 云朵动效参数 ----------

    @Test
    fun listeningBreathesAndSlowlyRotates() {
        assertTrue(LiveOrbMotion.rotates(LiveVisualMode.LISTENING))
        assertTrue(LiveOrbMotion.rotationPeriodMs(LiveVisualMode.LISTENING) > 0)
        assertEquals(
            LiveOrbMotion.LISTENING_BREATH_PERIOD_MS,
            LiveOrbMotion.breathPeriodMs(LiveVisualMode.LISTENING, speaking = false)
        )
        val low = LiveOrbMotion.scaleFor(LiveVisualMode.LISTENING, breath = 0f, speaking = false)
        val high = LiveOrbMotion.scaleFor(LiveVisualMode.LISTENING, breath = 1f, speaking = false)
        assertEquals(LiveOrbMotion.LISTENING_MIN_SCALE, low, 0.0001f)
        assertEquals(LiveOrbMotion.LISTENING_MAX_SCALE, high, 0.0001f)
        assertTrue("倾听必须是呼吸式放大缩小，幅度一眼可见但不大起大落", high - low in 0.10f..0.12f)
        // 播报时呼吸更快、幅度略大
        assertEquals(
            LiveOrbMotion.SPEAKING_BREATH_PERIOD_MS,
            LiveOrbMotion.breathPeriodMs(LiveVisualMode.LISTENING, speaking = true)
        )
        val speakHigh = LiveOrbMotion.scaleFor(LiveVisualMode.LISTENING, breath = 1f, speaking = true)
        assertTrue(speakHigh > high)
    }

    @Test
    fun workingRotatesAndIdleStaysCalm() {
        assertTrue(LiveOrbMotion.rotates(LiveVisualMode.WORKING))
        assertEquals(
            LiveOrbMotion.WORKING_ROTATION_PERIOD_MS,
            LiveOrbMotion.rotationPeriodMs(LiveVisualMode.WORKING)
        )
        assertFalse(LiveOrbMotion.rotates(LiveVisualMode.IDLE))
        assertFalse(LiveOrbMotion.rotates(LiveVisualMode.PAUSED))
        assertFalse(LiveOrbMotion.rotates(LiveVisualMode.ERROR))

        val idleLow = LiveOrbMotion.scaleFor(LiveVisualMode.IDLE, 0f)
        val idleHigh = LiveOrbMotion.scaleFor(LiveVisualMode.IDLE, 1f)
        assertTrue(idleHigh - idleLow < 0.04f)
        assertEquals(LiveOrbMotion.PAUSED_SCALE, LiveOrbMotion.scaleFor(LiveVisualMode.PAUSED, 1f), 0.0001f)
        // 输入越界时呼吸相位被夹在 0..1
        assertEquals(
            LiveOrbMotion.scaleFor(LiveVisualMode.LISTENING, 1f),
            LiveOrbMotion.scaleFor(LiveVisualMode.LISTENING, 4f),
            0.0001f
        )
        assertEquals(
            LiveOrbMotion.scaleFor(LiveVisualMode.LISTENING, 0f),
            LiveOrbMotion.scaleFor(LiveVisualMode.LISTENING, -2f),
            0.0001f
        )
    }

    // ---------- 语音状态与恢复策略 ----------

    @Test
    fun voiceStateIsIndependentFromTaskError() {
        val state = LiveUiState(
            active = true,
            phase = LivePhase.LISTENING,
            micEnabled = true,
            micListening = false,
            micError = "系统语音识别服务没有响应（错误码 5），正在自动重建语音通道…"
        )
        assertEquals("", state.error)
        assertEquals(LiveVisualMode.LISTENING, state.visualMode)
        assertEquals("正在听你说…", state.overlayTitle)
        assertFalse(state.micListening)
        // 新字段默认值：未真正就绪前不能假装正在收音
        assertFalse(LiveUiState(active = true, phase = LivePhase.LISTENING, micEnabled = true).micListening)
    }

    @Test
    fun retryPolicyRecreatesBrokenRecognizerAndQuietlyContinuesOnSilence() {
        listOf(
            VoiceErrorKind.CLIENT,
            VoiceErrorKind.BUSY,
            VoiceErrorKind.AUDIO,
            VoiceErrorKind.NETWORK,
            VoiceErrorKind.LANGUAGE,
            VoiceErrorKind.OTHER
        ).forEach { kind ->
            assertTrue("$kind 应销毁重建识别器", VoiceRecoveryPolicy.shouldRecreate(kind))
        }
        assertFalse(VoiceRecoveryPolicy.shouldRecreate(VoiceErrorKind.NO_MATCH))
        assertFalse(VoiceRecoveryPolicy.shouldRecreate(VoiceErrorKind.SPEECH_TIMEOUT))
        assertFalse(VoiceRecoveryPolicy.shouldRecreate(VoiceErrorKind.PERMISSION))

        assertTrue(VoiceRecoveryPolicy.shouldClearError(VoiceErrorKind.NO_MATCH))
        assertTrue(VoiceRecoveryPolicy.shouldClearError(VoiceErrorKind.SPEECH_TIMEOUT))
        assertFalse(VoiceRecoveryPolicy.shouldClearError(VoiceErrorKind.CLIENT))
        assertFalse(VoiceRecoveryPolicy.shouldClearError(VoiceErrorKind.AUDIO))

        assertEquals(140L, VoiceRecoveryPolicy.retryDelayMs(VoiceErrorKind.NO_MATCH, 1))
        assertEquals(140L, VoiceRecoveryPolicy.retryDelayMs(VoiceErrorKind.SPEECH_TIMEOUT, 3))
        assertEquals(350L, VoiceRecoveryPolicy.retryDelayMs(VoiceErrorKind.CLIENT, 1))
        assertEquals(700L, VoiceRecoveryPolicy.retryDelayMs(VoiceErrorKind.CLIENT, 2))
        assertEquals(2500L, VoiceRecoveryPolicy.retryDelayMs(VoiceErrorKind.CLIENT, 99))
        assertEquals(4000L, VoiceRecoveryPolicy.retryDelayMs(VoiceErrorKind.AUDIO, 99))
        assertEquals(4500L, VoiceRecoveryPolicy.retryDelayMs(VoiceErrorKind.NETWORK, 99))
        assertEquals(4000L, VoiceRecoveryPolicy.retryDelayMs(VoiceErrorKind.LANGUAGE, 1))
        assertEquals(0L, VoiceRecoveryPolicy.retryDelayMs(VoiceErrorKind.PERMISSION, 1))
    }

    @Test
    fun voiceMessagesExplainWhatHappenedWithoutPretendingToListen() {
        assertTrue(VoiceRecoveryPolicy.stopsListening(VoiceErrorKind.PERMISSION))
        assertFalse(VoiceRecoveryPolicy.stopsListening(VoiceErrorKind.CLIENT))

        assertEquals("", VoiceRecoveryPolicy.message(VoiceErrorKind.NO_MATCH, 7, 1))
        assertEquals("", VoiceRecoveryPolicy.message(VoiceErrorKind.SPEECH_TIMEOUT, 6, 1))

        val client = VoiceRecoveryPolicy.message(VoiceErrorKind.CLIENT, 5, 1)
        assertTrue(client.contains("错误码 5"))
        assertTrue(client.contains("重建"))

        val audio = VoiceRecoveryPolicy.message(VoiceErrorKind.AUDIO, 3, 1)
        assertTrue(audio.contains("占用"))
        assertTrue(audio.contains("重连"))

        val permission = VoiceRecoveryPolicy.message(VoiceErrorKind.PERMISSION, 9, 1)
        assertTrue(permission.contains("麦克风权限"))

        val language = VoiceRecoveryPolicy.message(VoiceErrorKind.LANGUAGE, 12, 1)
        assertTrue(language.contains("中文"))

        val firstOther = VoiceRecoveryPolicy.message(VoiceErrorKind.OTHER, 99, 1)
        val laterOther = VoiceRecoveryPolicy.message(VoiceErrorKind.OTHER, 99, 2)
        assertTrue(firstOther.contains("错误码 99"))
        assertTrue(laterOther.contains("多次重连"))
        assertTrue(firstOther != laterOther)
    }

    @Test
    fun watchdogTimingsAreBounded() {
        assertTrue(VoiceRecoveryPolicy.STARTUP_WATCHDOG_MS in 3000L..6000L)
        assertTrue(VoiceRecoveryPolicy.PROGRESS_WATCHDOG_MS in 8000L..15000L)
        assertTrue(VoiceRecoveryPolicy.SPEECH_WATCHDOG_MS in 6000L..12000L)
        assertTrue(VoiceRecoveryPolicy.RESULT_WATCHDOG_MS in 2500L..6000L)
    }
}