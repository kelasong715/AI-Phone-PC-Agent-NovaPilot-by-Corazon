package com.novapilot.agent

import com.novapilot.agent.core.LiveOrbMotion
import com.novapilot.agent.core.LiveVisualMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.8.4：星轨星球悬浮球动效——倾听只呼吸（星轨静止），思考/干活各星轨相对旋转。 */
class StarOrbitV184Test {

    @Test
    fun listeningAndOtherStatesKeepAllOrbitsStill() {
        val modes = listOf(
            LiveVisualMode.LISTENING,
            LiveVisualMode.IDLE,
            LiveVisualMode.PAUSED,
            LiveVisualMode.ERROR
        )
        for (mode in modes) {
            for (ring in 0 until LiveOrbMotion.ORBIT_RING_COUNT) {
                assertEquals(0f, LiveOrbMotion.ringRotationDegrees(mode, 0L, ring), 0.0001f)
                assertEquals(0f, LiveOrbMotion.ringRotationDegrees(mode, 777L, ring), 0.0001f)
                assertEquals(0f, LiveOrbMotion.ringRotationDegrees(mode, 12345L, ring), 0.0001f)
            }
        }
    }

    @Test
    fun workingOrbitsRotateAtDistinctSpeedsAndOppositeDirections() {
        val periods = LiveOrbMotion.WORKING_ORBIT_PERIODS_MS
        assertEquals(LiveOrbMotion.ORBIT_RING_COUNT, periods.size)
        assertEquals(3, periods.toSet().size)

        // 同一时刻三条星轨的角度各不相同（相对旋转）
        val angles = (0 until LiveOrbMotion.ORBIT_RING_COUNT).map {
            LiveOrbMotion.ringRotationDegrees(LiveVisualMode.WORKING, 1000L, it)
        }
        assertEquals(3, angles.toSet().size)
        // 相邻星轨方向相反：内圈与外圈同向，中圈反向
        assertTrue(angles[0] > 0f)
        assertTrue(angles[1] < 0f)
        assertTrue(angles[2] > 0f)

        // 每个周期的转角为 360°，且不同周期速度不同
        val ring0Half = LiveOrbMotion.ringRotationDegrees(LiveVisualMode.WORKING, periods[0] / 2L, 0)
        val ring1Half = LiveOrbMotion.ringRotationDegrees(LiveVisualMode.WORKING, periods[1] / 2L, 1)
        assertEquals(180f, ring0Half, 0.001f)
        assertEquals(-180f, ring1Half, 0.001f)
        assertNotEquals(
            LiveOrbMotion.ringRotationDegrees(LiveVisualMode.WORKING, 500L, 0),
            LiveOrbMotion.ringRotationDegrees(LiveVisualMode.WORKING, 500L, 2)
        )
    }

    @Test
    fun orbitAnglesWrapSeamlesslyAndClampRingIndex() {
        val periods = LiveOrbMotion.WORKING_ORBIT_PERIODS_MS
        for (ring in 0 until LiveOrbMotion.ORBIT_RING_COUNT) {
            val period = periods[ring].toLong()
            assertEquals(
                LiveOrbMotion.ringRotationDegrees(LiveVisualMode.WORKING, 0L, ring),
                LiveOrbMotion.ringRotationDegrees(LiveVisualMode.WORKING, period, ring),
                0.001f
            )
            // 负数/越界时间也能稳定落在 0..360 幅度内
            val negative = LiveOrbMotion.ringRotationDegrees(LiveVisualMode.WORKING, -period / 2L, ring)
            assertTrue(negative in -360f..360f)
        }
        // 越界星轨索引被夹到有效范围
        assertEquals(
            LiveOrbMotion.ringRotationDegrees(LiveVisualMode.WORKING, 800L, 0),
            LiveOrbMotion.ringRotationDegrees(LiveVisualMode.WORKING, 800L, -3),
            0.001f
        )
        assertEquals(
            LiveOrbMotion.ringRotationDegrees(LiveVisualMode.WORKING, 800L, 2),
            LiveOrbMotion.ringRotationDegrees(LiveVisualMode.WORKING, 800L, 99),
            0.001f
        )
        // 12s 是 2s/3s/4s 的公倍数，整段循环结束时三条星轨都回到初始相位
        for (ring in 0 until LiveOrbMotion.ORBIT_RING_COUNT) {
            assertEquals(
                0f,
                LiveOrbMotion.ringRotationDegrees(LiveVisualMode.WORKING, 12_000L, ring),
                0.001f
            )
        }
    }
}