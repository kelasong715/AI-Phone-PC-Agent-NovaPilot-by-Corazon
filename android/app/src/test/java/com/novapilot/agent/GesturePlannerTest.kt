package com.novapilot.agent

import com.novapilot.agent.core.AgentAction
import com.novapilot.agent.core.ComboTapTarget
import com.novapilot.agent.core.GesturePlanner
import com.novapilot.agent.core.GestureStrokePlan
import com.novapilot.agent.core.HoldTarget
import com.novapilot.agent.core.PromptBuilder
import com.novapilot.agent.core.TapTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GesturePlannerTest {

    private fun expectIllegalArgument(block: () -> Unit): String {
        try {
            block()
        } catch (e: IllegalArgumentException) {
            return e.message.orEmpty()
        }
        throw AssertionError("Expected IllegalArgumentException")
    }

    @Test
    fun multiTapSchedulesRepeatedTapsAndSplitsByMaxStrokes() {
        val action = AgentAction.MultiTap(
            points = listOf(
                TapTarget(10, 20, count = 3, intervalMs = 100),
                TapTarget(30, 40, count = 2, intervalMs = 80)
            ),
            tapDurationMs = 45
        )
        val plan = GesturePlanner.planMultiTap(action, maxStrokesPerGesture = 3)

        assertEquals(5, plan.totalTaps)
        assertEquals(425L, plan.totalDurationMs)
        assertEquals(listOf(3, 2), plan.chunks.map { it.size })
        assertEquals(listOf(0L, 100L, 200L), plan.chunks[0].map { it.startMs })
        assertEquals(listOf(300L, 380L), plan.chunks[1].map { it.startMs })
        assertEquals(
            listOf(10 to 20, 10 to 20, 10 to 20, 30 to 40, 30 to 40),
            plan.chunks.flatten().map { it.x to it.y }
        )
        assertTrue(plan.chunks.flatten().all { it.durationMs == 45L })
    }

    @Test
    fun multiTapGuardsAgainstOverlappingTooFastTaps() {
        val action = AgentAction.MultiTap(
            points = listOf(TapTarget(1, 2, count = 3, intervalMs = 10)),
            tapDurationMs = 45
        )
        val plan = GesturePlanner.planMultiTap(action, maxStrokesPerGesture = 10)
        assertEquals(listOf(0L, 50L, 100L), plan.chunks.single().map { it.startMs })
        assertEquals(145L, plan.totalDurationMs)
    }

    @Test
    fun multiTapRespectsMinimumChunkSizeOfOne() {
        val action = AgentAction.MultiTap(
            points = listOf(TapTarget(1, 2, count = 2, intervalMs = 80)),
            tapDurationMs = 45
        )
        val plan = GesturePlanner.planMultiTap(action, maxStrokesPerGesture = 0)
        assertEquals(listOf(1, 1), plan.chunks.map { it.size })
        assertEquals(listOf(0L, 80L), plan.chunks.flatten().map { it.startMs })
    }

    @Test
    fun multiTapRejectsNegativeCoordinate() {
        val message = expectIllegalArgument {
            GesturePlanner.planMultiTap(
                AgentAction.MultiTap(listOf(TapTarget(-1, 2, count = 2, intervalMs = 80))),
                maxStrokesPerGesture = 10
            )
        }
        assertTrue(message.contains("负数"))
    }

    @Test
    fun multiTapRejectsTooLongSequence() {
        val message = expectIllegalArgument {
            GesturePlanner.planMultiTap(
                AgentAction.MultiTap(listOf(TapTarget(1, 2, count = 20, intervalMs = 2000))),
                maxStrokesPerGesture = 10
            )
        }
        assertTrue(message.contains("总时长超过"))
    }

    @Test
    fun comboHoldsAndTapsRunOverlappingInOneGesture() {
        val action = AgentAction.Combo(
            holds = listOf(HoldTarget(200, 1700, durationMs = 3000)),
            taps = listOf(ComboTapTarget(930, 1800, count = 5, intervalMs = 450, startMs = 400)),
            tapDurationMs = 50
        )
        val plan = GesturePlanner.planCombo(action, maxStrokesPerGesture = 10)

        assertEquals(6, plan.strokes.size)
        assertEquals(5, plan.totalTaps)
        assertEquals(3000L, plan.maxHoldDurationMs)
        assertEquals(3000L, plan.totalDurationMs)
        assertEquals(GestureStrokePlan(200, 1700, 0L, 3000L), plan.strokes.first())
        val taps = plan.strokes.drop(1)
        assertEquals(listOf(400L, 850L, 1300L, 1750L, 2200L), taps.map { it.startMs })
        assertTrue(taps.all { it.x == 930 && it.y == 1800 && it.durationMs == 50L })
    }

    @Test
    fun comboSchedulesTwoHoldsAndTwoOverlappingTapGroups() {
        val action = AgentAction.Combo(
            holds = listOf(
                HoldTarget(200, 1700, durationMs = 2000),
                HoldTarget(350, 1700, durationMs = 1000)
            ),
            taps = listOf(
                ComboTapTarget(900, 1800, count = 2, intervalMs = 300, startMs = 100),
                ComboTapTarget(1000, 1650, count = 2, intervalMs = 500, startMs = 200)
            ),
            tapDurationMs = 40
        )
        val plan = GesturePlanner.planCombo(action, maxStrokesPerGesture = 10)

        assertEquals(6, plan.strokes.size)
        assertEquals(4, plan.totalTaps)
        assertEquals(listOf(0L, 0L), plan.strokes.take(2).map { it.startMs })
        assertEquals(listOf(2000L, 1000L), plan.strokes.take(2).map { it.durationMs })
        assertEquals(listOf(100L, 400L, 200L, 700L), plan.strokes.drop(2).map { it.startMs })
        assertEquals(2000L, plan.maxHoldDurationMs)
        assertEquals(2000L, plan.totalDurationMs)
    }

    @Test
    fun comboReportsWhenDeviceStrokeLimitIsExceeded() {
        val action = AgentAction.Combo(
            holds = listOf(HoldTarget(100, 100, durationMs = 1000)),
            taps = listOf(ComboTapTarget(300, 300, count = 5, intervalMs = 300, startMs = 100))
        )
        val message = expectIllegalArgument {
            GesturePlanner.planCombo(action, maxStrokesPerGesture = 5)
        }
        assertTrue(message.contains("最多 5 个触摸点"))
    }

    @Test
    fun comboRejectsWhenTapEndsAfterDurationLimit() {
        val action = AgentAction.Combo(
            holds = listOf(HoldTarget(100, 100, durationMs = 14000)),
            taps = listOf(ComboTapTarget(300, 300, count = 2, intervalMs = 600, startMs = 14500)),
            tapDurationMs = 50
        )
        val message = expectIllegalArgument {
            GesturePlanner.planCombo(action, maxStrokesPerGesture = 10)
        }
        assertTrue(message.contains("总时长超过"))
    }

    @Test
    fun systemPromptDocumentsMultiTapAndCombo() {
        val prompt = PromptBuilder.SYSTEM_PROMPT
        listOf("multi_tap", "combo", "holds", "taps", "start_ms", "15 秒", "边跑边放技能").forEach { keyword ->
            assertTrue("system prompt should mention $keyword", prompt.contains(keyword))
        }
    }

    @Test
    fun comboRejectsEmptyInputs() {
        assertTrue(
            expectIllegalArgument {
                GesturePlanner.planCombo(
                    AgentAction.Combo(emptyList(), listOf(ComboTapTarget(1, 2))),
                    maxStrokesPerGesture = 10
                )
            }.contains("holds")
        )
        assertTrue(
            expectIllegalArgument {
                GesturePlanner.planCombo(
                    AgentAction.Combo(listOf(HoldTarget(1, 2, 1000)), emptyList()),
                    maxStrokesPerGesture = 10
                )
            }.contains("taps")
        )
    }
}