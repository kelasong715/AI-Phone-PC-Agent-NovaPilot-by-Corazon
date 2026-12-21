package com.novapilot.agent

import com.novapilot.agent.core.BargeInDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.8.7：重做播报期间的语音打断阈值逻辑。 */
class V187BargeInTest {

    @Test
    fun emptyWarmupUsesMinimumThreshold() {
        assertEquals(800.0, BargeInDetector.computeBargeThreshold(emptyList()), 0.001)
    }

    @Test
    fun quietEchoFloorUsesMinimumThreshold() {
        // 回声消除后底噪很低：阈值保持 800，正常说话即可触发
        val threshold = BargeInDetector.computeBargeThreshold(listOf(120.0, 200.0, 260.0, 310.0, 420.0))
        assertEquals(800.0, threshold, 0.001)
    }

    @Test
    fun moderateEchoUsesPercentileNotMax() {
        // 预热期多数窗口是中等回声 900，个别峰值 4000：取 60 分位（920）而不是最大值，阈值约 1518
        val samples = listOf(850.0, 900.0, 920.0, 960.0, 4000.0)
        val threshold = BargeInDetector.computeBargeThreshold(samples)
        assertTrue(threshold in 1510.0..1530.0)
    }

    @Test
    fun loudEchoIsCappedSoUserCanStillInterruptLoudly() {
        val threshold = BargeInDetector.computeBargeThreshold(listOf(5000.0, 5500.0, 6000.0, 7000.0, 8000.0))
        assertEquals(6500.0, threshold, 0.001)
    }

    @Test
    fun singleSampleThresholdIsBounded() {
        assertEquals(800.0, BargeInDetector.computeBargeThreshold(listOf(100.0)), 0.001)
        assertEquals(6500.0, BargeInDetector.computeBargeThreshold(listOf(9000.0)), 0.001)
    }
}