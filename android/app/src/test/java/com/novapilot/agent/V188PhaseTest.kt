package com.novapilot.agent

import com.novapilot.agent.core.LiveOrbMotion
import com.novapilot.agent.core.LivePhase
import com.novapilot.agent.core.LiveUiState
import com.novapilot.agent.core.LiveVisualMode
import com.novapilot.agent.core.TaskPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.8.8：细分「接收/准备中（还没开始思考）」与「大模型真正思考中」阶段，动效严格对应。 */
class V188PhaseTest {

    @Test
    fun preparingUsesListeningBreathNotFastOrbit() {
        val preparing = LiveUiState(active = true, phase = LivePhase.PREPARING)
        assertEquals(LiveVisualMode.LISTENING, preparing.visualMode)
        assertTrue(preparing.canInterrupt)
        assertTrue(preparing.overlayTitle.contains("已收到"))
        assertTrue(preparing.overlayTitle.contains("还没开始思考"))
        // 准备中星轨仍然慢转（和倾听同一套呼吸动效），不会切到思考的快速旋转
        val slow = LiveOrbMotion.ringRotationDegrees(LiveVisualMode.LISTENING, 1000L, 0)
        val fast = LiveOrbMotion.ringRotationDegrees(LiveVisualMode.WORKING, 1000L, 0)
        assertTrue(slow > 0f)
        assertTrue(slow < fast)
    }

    @Test
    fun thinkingIsTheOnlyPointThatStartsFastOrbit() {
        val thinking = LiveUiState(active = true, phase = LivePhase.THINKING)
        assertEquals(LiveVisualMode.WORKING, thinking.visualMode)
        assertTrue(thinking.overlayTitle.contains("大模型思考中"))
        val preparing = LiveUiState(active = true, phase = LivePhase.PREPARING)
        assertTrue(preparing.visualMode != thinking.visualMode)
    }

    @Test
    fun taskPreparingPhaseCountsAsActive() {
        assertTrue(TaskPhase.PREPARING.isActive)
        assertEquals("准备中", LivePhase.PREPARING.label)
        assertEquals(LiveVisualMode.IDLE, LiveUiState(active = false, phase = LivePhase.PREPARING).visualMode)
    }
}