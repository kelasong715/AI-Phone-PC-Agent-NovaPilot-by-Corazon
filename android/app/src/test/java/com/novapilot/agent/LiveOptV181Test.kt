package com.novapilot.agent

import com.novapilot.agent.core.ActionResult
import com.novapilot.agent.core.AgentAction
import com.novapilot.agent.core.AgentEngine
import com.novapilot.agent.core.ApiException
import com.novapilot.agent.core.ApiMessage
import com.novapilot.agent.core.ApiProfile
import com.novapilot.agent.core.AppSettings
import com.novapilot.agent.core.ConfirmMode
import com.novapilot.agent.core.DeviceController
import com.novapilot.agent.core.EngineListener
import com.novapilot.agent.core.IntBounds
import com.novapilot.agent.core.LivePhase
import com.novapilot.agent.core.LiveStepOptimizer
import com.novapilot.agent.core.LiveUiState
import com.novapilot.agent.core.LiveVisualMode
import com.novapilot.agent.core.LlmClient
import com.novapilot.agent.core.LlmCompletion
import com.novapilot.agent.core.PendingConfirmation
import com.novapilot.agent.core.PromptBuilder
import com.novapilot.agent.core.RunParams
import com.novapilot.agent.core.RunResult
import com.novapilot.agent.core.ScreenElement
import com.novapilot.agent.core.ScreenObservation
import com.novapilot.agent.core.TaskPhase
import com.novapilot.agent.core.TokenUsage
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.8.1：正常 API 单路线、Skydive 双态动效映射与实时思考闭环优化。 */
class LiveOptV181Test {

    private fun observation(
        elements: List<ScreenElement>,
        screenshot: String? = null
    ) = ScreenObservation(
        width = 1080,
        height = 2400,
        packageName = "com.example.app",
        appLabel = "示例应用",
        elements = elements,
        screenshotBase64 = screenshot
    )

    private fun element(index: Int, text: String) = ScreenElement(
        index = index,
        text = text,
        bounds = IntBounds(100, 100, 300, 200),
        clickable = true,
        enabled = true
    )

    // ---------- 动效状态映射 ----------

    @Test
    fun visualModeSplitsListeningAndWorkingCleanly() {
        assertEquals(LiveVisualMode.IDLE, LiveUiState().visualMode)

        val listening = LiveUiState(active = true, phase = LivePhase.LISTENING)
        assertEquals(LiveVisualMode.LISTENING, listening.visualMode)

        listOf(LivePhase.CONNECTING, LivePhase.THINKING, LivePhase.ACTING).forEach { phase ->
            val state = LiveUiState(active = true, phase = phase)
            assertEquals("phase=$phase 应统一为干活动效", LiveVisualMode.WORKING, state.visualMode)
        }
        val paused = LiveUiState(active = true, phase = LivePhase.THINKING, paused = true)
        assertEquals(LiveVisualMode.PAUSED, paused.visualMode)
        assertEquals(LiveVisualMode.PAUSED, LiveUiState(active = true, phase = LivePhase.PAUSED).visualMode)
        assertEquals(LiveVisualMode.ERROR, LiveUiState(active = true, phase = LivePhase.ERROR).visualMode)
    }

    // ---------- 上下文压缩 ----------

    @Test
    fun compactStepLogKeepsTailAndCompressesWhitespace() {
        val raw = (0 until 12).map { index ->
            if (index == 11) "步骤$index：点击搜索\n  成功  ${"细节".repeat(120)}" else "步骤$index：动作$index"
        }
        val compact = LiveStepOptimizer.compactStepLog(raw)
        assertEquals(LiveStepOptimizer.MAX_STEP_LOG_ENTRIES, compact.size)
        assertTrue(compact.first().startsWith("步骤4："))
        assertTrue(compact.last().startsWith("步骤11：点击搜索 成功"))
        compact.forEach { line ->
            assertFalse("压缩后的每一行不应含换行", line.contains('\n'))
            assertTrue("压缩后的行不应超过上限", line.length <= LiveStepOptimizer.MAX_STEP_LOG_LINE_CHARS)
        }
        assertTrue(compact.last().endsWith("…"))
        assertTrue(LiveStepOptimizer.compactStepLog(emptyList()).isEmpty())
    }

    @Test
    fun compactFeedbackHandlesBlankAndCapsLength() {
        assertNull(LiveStepOptimizer.compactFeedback(null))
        assertNull(LiveStepOptimizer.compactFeedback("   \n "))
        assertEquals("短反馈", LiveStepOptimizer.compactFeedback(" 短反馈 "))

        val longFeedback = "反馈".repeat(2000)
        val compact = LiveStepOptimizer.compactFeedback(longFeedback)
        assertNotNull(compact)
        assertEquals(LiveStepOptimizer.MAX_FEEDBACK_CHARS, compact!!.length)
        assertTrue(compact.endsWith("…"))
    }

    // ---------- 动作后自适应等待计划 ----------

    @Test
    fun settlePlanGivesShortBaseAndBoundedPollingPerAction() {
        val openApp = LiveStepOptimizer.settlePlan(AgentAction.OpenApp("设置", null), 120L)
        assertEquals(120L, openApp.baseDelayMs)
        assertEquals(720L, openApp.maxWaitMs)
        assertEquals(LiveStepOptimizer.POLL_INTERVAL_MS, openApp.pollIntervalMs)
        assertEquals(LiveStepOptimizer.SETTLE_TAIL_MS, openApp.settleTailMs)
        assertTrue(openApp.shouldPoll)

        val tap = LiveStepOptimizer.settlePlan(AgentAction.Tap(10, 20), 140L)
        assertEquals(55L, tap.baseDelayMs)
        assertEquals(360L, tap.maxWaitMs)
        assertTrue(tap.shouldPoll)

        val swipe = LiveStepOptimizer.settlePlan(AgentAction.Swipe(0, 0, 10, 10, 200), 140L)
        assertEquals(55L, swipe.baseDelayMs)
        assertEquals(380L, swipe.maxWaitMs)

        val wait = LiveStepOptimizer.settlePlan(AgentAction.Wait(600, null, null, 8000, 250), 140L)
        assertEquals(0L, wait.baseDelayMs)
        assertEquals(0L, wait.maxWaitMs)
        assertFalse(wait.shouldPoll)

        val annotate = LiveStepOptimizer.settlePlan(AgentAction.Annotate(1, 2, "这里"), 140L)
        assertEquals(0L, annotate.baseDelayMs)
        assertFalse(annotate.shouldPoll)

        val zeroDelay = LiveStepOptimizer.settlePlan(AgentAction.OpenApp("设置", null), 0L)
        assertEquals(0L, zeroDelay.baseDelayMs)
        assertEquals(720L, zeroDelay.maxWaitMs)
    }

    @Test
    fun liveRetryBackoffIsShortAndCapped() {
        assertEquals(350L, LiveStepOptimizer.liveRetryBackoffMs(0))
        assertEquals(700L, LiveStepOptimizer.liveRetryBackoffMs(1))
        assertEquals(1400L, LiveStepOptimizer.liveRetryBackoffMs(2))
        assertEquals(1800L, LiveStepOptimizer.liveRetryBackoffMs(3))
        assertEquals(1800L, LiveStepOptimizer.liveRetryBackoffMs(9))
        assertEquals(350L, LiveStepOptimizer.liveRetryBackoffMs(-3))
    }

    // ---------- 提示词精简与上下文压缩 ----------

    @Test
    fun livePromptIsCompactDedicatedProtocol() {
        val live = PromptBuilder.buildSystemPrompt(emptyList(), liveMode = true, liveProactiveAnnotate = true)
        val normal = PromptBuilder.buildSystemPrompt(emptyList(), liveMode = false)
        assertTrue("实时提示词应明显短于通用提示词", live.length < normal.length)
        assertTrue(live.contains("实时互动模式"))
        assertTrue(live.contains("新指令永远优先"))
        assertTrue(live.contains("每轮思考协议"))
        assertTrue(live.contains("禁止调用 think"))
        assertTrue(live.contains("\"action\""))
        assertFalse(live.contains("【决策优化"))
        assertTrue(normal.length > 500)
    }

    @Test
    fun liveCurrentPromptKeepsOnlyRecentStepsAndCompressedFeedback() {
        val obs = observation(listOf(element(1, "搜索")))
        val steps = (0 until 12).map { "步骤$it：执行动作$it" }
        val feedback = "很长的工具反馈 ".repeat(1000)
        val live = PromptBuilder.buildCurrentUserPrompt(
            task = "打开设置",
            observation = obs,
            stepLog = steps,
            feedback = feedback,
            liveMode = true
        )
        assertTrue(live.contains("【最近动作（从旧到新，最多 8 条）】"))
        assertTrue(live.contains("步骤11：执行动作11"))
        assertTrue(live.contains("步骤4：执行动作4"))
        assertFalse(live.contains("步骤3：执行动作3"))
        assertTrue(live.contains("【上一步工具反馈】"))
        assertTrue(live.contains("…"))
        assertTrue(live.length < 6000)

        val normal = PromptBuilder.buildCurrentUserPrompt(
            task = "打开设置",
            observation = obs,
            stepLog = steps,
            feedback = "短反馈",
            liveMode = false
        )
        assertTrue(normal.contains("步骤0：执行动作0"))
        assertTrue(normal.contains("步骤11：执行动作11"))
        assertTrue(normal.contains("【已执行步骤】"))
    }

    // ---------- 引擎集成：实时自适应轮询与短退避 ----------

    private class FakeLlm(
        private val handler: suspend (Int, List<ApiMessage>) -> LlmCompletion
    ) : LlmClient {
        val calls = mutableListOf<List<ApiMessage>>()
        override suspend fun complete(settings: AppSettings, messages: List<ApiMessage>): String =
            handler(calls.size, messages).content

        override suspend fun completeDetailed(settings: AppSettings, messages: List<ApiMessage>): LlmCompletion {
            calls.add(messages.map { it.copy() })
            return handler(calls.size - 1, messages)
        }
    }

    private class FakeDevice(
        private val observeHandler: (Boolean, Int) -> ScreenObservation
    ) : DeviceController {
        val observedRequests = mutableListOf<Boolean>()
        val executed = mutableListOf<AgentAction>()
        var executeHandler: suspend (AgentAction) -> ActionResult = { ActionResult(true, "已执行") }

        override suspend fun pressHomeForPreparation() = Unit
        override suspend fun observe(includeScreenshot: Boolean): ScreenObservation {
            observedRequests.add(includeScreenshot)
            return observeHandler(includeScreenshot, observedRequests.size - 1)
        }

        override suspend fun execute(action: AgentAction): ActionResult {
            executed.add(action)
            return executeHandler(action)
        }
    }

    private class NoopListener : EngineListener {
        val steps = mutableListOf<com.novapilot.agent.core.AgentStep>()
        override fun onPhase(phase: TaskPhase, statusText: String, currentStep: Int, maxSteps: Int) = Unit
        override fun onStep(step: com.novapilot.agent.core.AgentStep) {
            steps.add(step)
        }

        override suspend fun requestConfirmation(request: PendingConfirmation): Boolean = true
    }

    private fun settings(delay: Long = 120L) = AppSettings(
        apiProfiles = listOf(
            ApiProfile(
                baseUrl = "https://api.example.com/v1",
                apiKey = "sk-test",
                model = "gpt-4o",
                visionEnabled = true
            )
        ),
        activeSlot = 0,
        confirmMode = ConfirmMode.SMART,
        maxSteps = AppSettings.UNLIMITED_STEPS,
        stepDelayMs = delay,
        requestTimeoutSec = 30
    )

    private fun completion(content: String) = LlmCompletion(content = content, usage = TokenUsage.ZERO, latencyMs = 120L)

    private fun act(action: String, args: String) = completion(
        """{"thought":"下一步","action":"$action","args":$args}"""
    )

    private fun finish(message: String = "完成") = completion(
        """{"thought":"完成","action":"finish","args":{"message":"$message"}}"""
    )

    @Test
    fun liveEnginePollsControlTreeAndStopsAsSoonAsItChanges() = runTest {
        val before = observation(listOf(element(1, "搜索")), screenshot = "AAAA")
        val after = observation(listOf(element(1, "搜索结果")), screenshot = "BBBB")
        var changed = false
        val llm = FakeLlm { index, _ ->
            if (index == 0) act("tap_text", """{"text":"搜索"}""") else finish()
        }
        val device = FakeDevice { includeScreenshot, _ ->
            if (includeScreenshot) {
                if (changed) after else before
            } else {
                // 第一次轮询就看到界面已变化：应立刻结束等待，而不是等到 maxWait
                if (changed) after else before
            }
        }
        device.executeHandler = {
            changed = true
            ActionResult(true, "已点击搜索")
        }
        val sleeps = mutableListOf<Long>()
        val engine = AgentEngine(llm, device, sleeper = { sleeps.add(it) }, heartbeatIntervalMs = 0L)
        val result = engine.run(
            RunParams("打开搜索", settings(120L), pressHomeAtStart = false, liveMode = true),
            NoopListener()
        )

        assertTrue(result is RunResult.Finished)
        // 起始等待 55ms → 第一次 observe(false) 发现控件树变化 → 尾停顿 45ms，总计只睡了两次
        assertEquals(listOf(55L, 55L, 45L), sleeps)
        assertEquals(listOf(true, false, true), device.observedRequests)
    }

    @Test
    fun liveEngineSkipsTreePollingForGameCanvasWithoutControls() = runTest {
        val canvas = observation(elements = emptyList(), screenshot = "GAME")
        val llm = FakeLlm { index, _ ->
            if (index == 0) act("multi_tap", """{"x":600,"y":1200,"count":4,"interval_ms":80}""") else finish()
        }
        val device = FakeDevice { _, _ -> canvas }
        val sleeps = mutableListOf<Long>()
        val engine = AgentEngine(llm, device, sleeper = { sleeps.add(it) }, heartbeatIntervalMs = 0L)
        val result = engine.run(
            RunParams("连续点击", settings(120L), pressHomeAtStart = false, liveMode = true),
            NoopListener()
        )

        assertTrue(result is RunResult.Finished)
        // 无控件树（游戏/画布）只做起始短等待，不轮询 observe(false)
        assertEquals(listOf(55L), sleeps)
        assertEquals(listOf(true, true), device.observedRequests)
    }

    @Test
    fun liveEngineUsesShorterRetryBackoffThanNormalTasks() = runTest {
        fun failingThenFinish(): FakeLlm {
            var first = true
            return FakeLlm { _, _ ->
                if (first) {
                    first = false
                    throw ApiException(null, "连接超时", retryable = true, kind = ApiException.Kind.NETWORK)
                }
                finish()
            }
        }

        val liveLlm = failingThenFinish()
        val liveDevice = FakeDevice { _, _ -> observation(listOf(element(1, "搜索"))) }
        val liveSleeps = mutableListOf<Long>()
        val liveEngine = AgentEngine(
            liveLlm,
            liveDevice,
            sleeper = { liveSleeps.add(it) },
            heartbeatIntervalMs = 0L
        )
        val liveResult = liveEngine.run(
            RunParams("打开设置", settings(120L), pressHomeAtStart = false, liveMode = true),
            NoopListener()
        )
        assertTrue(liveResult is RunResult.Finished)
        assertEquals(listOf(350L), liveSleeps)

        val normalDevice = FakeDevice { _, _ -> observation(listOf(element(1, "搜索"))) }
        val normalSleeps = mutableListOf<Long>()
        val normalEngine = AgentEngine(
            failingThenFinish(),
            normalDevice,
            sleeper = { normalSleeps.add(it) },
            heartbeatIntervalMs = 0L
        )
        val normalResult = normalEngine.run(
            RunParams("打开设置", settings(120L), pressHomeAtStart = false, liveMode = false),
            NoopListener()
        )
        assertTrue(normalResult is RunResult.Finished)
        assertEquals(listOf(1200L), normalSleeps)

        assertTrue(LiveStepOptimizer.liveRetryBackoffMs(0) < 1200L)
        // 实时任务单轮请求仍使用正常 OpenAI 兼容 LlmClient，且系统提示词为精简实时版
        val systemPrompt = liveLlm.calls.first().first { it.role == "system" }.content
        assertTrue(systemPrompt.contains("实时互动模式"))
        assertFalse(systemPrompt.contains("【决策优化"))
    }
}