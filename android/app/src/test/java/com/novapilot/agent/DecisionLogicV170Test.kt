package com.novapilot.agent

import com.novapilot.agent.core.ActionResult
import com.novapilot.agent.core.AgentAction
import com.novapilot.agent.core.AgentDecision
import com.novapilot.agent.core.AgentEngine
import com.novapilot.agent.core.AgentStep
import com.novapilot.agent.core.ApiMessage
import com.novapilot.agent.core.ApiProfile
import com.novapilot.agent.core.AppSettings
import com.novapilot.agent.core.ComboTapTarget
import com.novapilot.agent.core.ConfirmMode
import com.novapilot.agent.core.DecisionLoopGuard
import com.novapilot.agent.core.DecisionParser
import com.novapilot.agent.core.DecisionPolicy
import com.novapilot.agent.core.DeviceController
import com.novapilot.agent.core.EngineListener
import com.novapilot.agent.core.IntBounds
import com.novapilot.agent.core.LlmClient
import com.novapilot.agent.core.ObservationFormatter
import com.novapilot.agent.core.PendingConfirmation
import com.novapilot.agent.core.PromptBuilder
import com.novapilot.agent.core.RunParams
import com.novapilot.agent.core.RunResult
import com.novapilot.agent.core.ScreenElement
import com.novapilot.agent.core.ScreenObservation
import com.novapilot.agent.core.ScrollDirection
import com.novapilot.agent.core.TapTarget
import com.novapilot.agent.core.TaskPhase
import com.novapilot.agent.core.summary
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.7.0：Android 端决策逻辑与 Windows 对齐的回归测试。 */
class DecisionLogicV170Test {

    private fun observation(
        elements: List<ScreenElement> = listOf(element(1, "搜索")),
        screenshot: String? = null,
        appLabel: String = "桌面",
        packageName: String = "com.android.launcher"
    ) = ScreenObservation(
        width = 1080,
        height = 2400,
        packageName = packageName,
        appLabel = appLabel,
        elements = elements,
        screenshotBase64 = screenshot
    )

    private fun element(
        index: Int,
        text: String?,
        left: Int = 100,
        top: Int = 100,
        right: Int = 200,
        bottom: Int = 180,
        enabled: Boolean = true,
        description: String? = null
    ) = ScreenElement(
        index = index,
        text = text,
        description = description,
        bounds = IntBounds(left, top, right, bottom),
        clickable = true,
        enabled = enabled
    )

    // region DecisionPolicy

    @Test
    fun optimizeClick_snapsNearbyBlankTapToNearestEnabledControlCenter() {
        val obs = observation(listOf(element(1, "搜索")))
        val result = DecisionPolicy.optimizeClick(AgentAction.Tap(150, 190), obs)
        assertTrue(result.adjusted)
        assertEquals(AgentAction.Tap(150, 140), result.action)
        assertTrue(result.note!!.contains("自动校准"))
        assertTrue(result.note!!.contains("搜索"))
    }

    @Test
    fun optimizeClick_keepsTapInsideControlAndIgnoresFarOrDisabledTargets() {
        val obs = observation(
            listOf(
                element(1, "搜索"),
                element(2, "确认", left = 300, top = 300, right = 400, bottom = 380, enabled = false)
            )
        )
        val inside = DecisionPolicy.optimizeClick(AgentAction.Tap(120, 120), obs)
        assertFalse(inside.adjusted)
        assertEquals(AgentAction.Tap(120, 120), inside.action)

        val far = DecisionPolicy.optimizeClick(AgentAction.Tap(700, 700), obs)
        assertFalse(far.adjusted)

        // 靠近禁用控件不会被吸附到不可点击的控件上
        val nearDisabled = DecisionPolicy.optimizeClick(AgentAction.Tap(350, 390), obs)
        assertFalse(nearDisabled.adjusted)
    }

    @Test
    fun optimizeClick_adjustsOnlyNearbyPointInMultiTap() {
        val obs = observation(listOf(element(1, "技能", left = 800, top = 2000, right = 900, bottom = 2100)))
        val action = AgentAction.MultiTap(
            points = listOf(TapTarget(850, 2050, count = 3), TapTarget(850, 2110, count = 2)),
            tapDurationMs = 45
        )
        val result = DecisionPolicy.optimizeClick(action, obs)
        assertTrue(result.adjusted)
        val updated = result.action as AgentAction.MultiTap
        assertEquals(TapTarget(850, 2050, count = 3), updated.points[0])
        assertEquals(TapTarget(850, 2050, count = 2), updated.points[1])
        assertTrue(result.note!!.contains("自动校准"))
        assertTrue(result.note!!.contains("技能"))
    }

    @Test
    fun describeClickTarget_reportsHitDisabledNearestAndFar() {
        val on = element(1, "搜索", left = 100, top = 100, right = 300, bottom = 220)
        val off = element(2, "确认", left = 400, top = 100, right = 500, bottom = 220, enabled = false)

        assertTrue(DecisionPolicy.describeClickTarget(listOf(on, off), 150, 150).contains("落点命中控件「搜索」"))
        val disabledHit = DecisionPolicy.describeClickTarget(listOf(on, off), 450, 150)
        assertTrue(disabledHit.contains("落点命中控件「确认」"))
        assertTrue(disabledHit.contains("禁用状态"))
        val near = DecisionPolicy.describeClickTarget(listOf(on, off), 340, 150)
        assertTrue(near.contains("最近控件「搜索」中心(200,160)"))
        assertTrue(near.contains("相距"))
        val far = DecisionPolicy.describeClickTarget(listOf(on, off), 1000, 2000)
        assertTrue(far.contains("落点未命中已列出的控件"))
        assertTrue(DecisionPolicy.describeClickTarget(emptyList(), 10, 10).contains("没有控件信息"))
    }

    @Test
    fun settleDelay_UsesAdaptiveMinimumAndRespectsConfiguredFloor() {
        assertEquals(800L, DecisionPolicy.settleDelayMs(AgentAction.OpenApp("微信", null), 0L))
        assertEquals(900L, DecisionPolicy.settleDelayMs(AgentAction.OpenUrl("https://example.com"), 0L))
        assertEquals(160L, DecisionPolicy.settleDelayMs(AgentAction.Tap(1, 2), 0L))
        assertEquals(180L, DecisionPolicy.settleDelayMs(AgentAction.TapText("搜索"), 0L))
        assertEquals(100L, DecisionPolicy.settleDelayMs(AgentAction.TypeText("x", null), 0L))
        assertEquals(80L, DecisionPolicy.settleDelayMs(AgentAction.Swipe(1, 2, 3, 4, 300), 0L))
        assertEquals(0L, DecisionPolicy.settleDelayMs(AgentAction.Wait(800), 0L))
        assertEquals(600L, DecisionPolicy.settleDelayMs(AgentAction.Tap(1, 2), 600L))
        assertEquals(1000L, DecisionPolicy.settleDelayMs(AgentAction.OpenApp("微信", null), 1000L))
        assertEquals(600L, DecisionPolicy.settleDelayMs(AgentAction.Wait(800), 600L))
    }

    @Test
    fun uiFingerprint_changesWithTreeAndScreenshotHash() {
        val base = observation(listOf(element(1, "搜索")), screenshot = "QUJD")
        val fp = DecisionPolicy.uiFingerprint(base)
        assertNotNull(fp)
        assertEquals(fp, DecisionPolicy.uiFingerprint(base.copy()))

        val changedText = observation(
            listOf(element(1, "搜索", description = "按钮")),
            screenshot = "QUJD"
        )
        assertNotEquals(fp, DecisionPolicy.uiFingerprint(changedText))

        val changedShot = observation(listOf(element(1, "搜索")), screenshot = "REVGRw==")
        assertNotEquals(fp, DecisionPolicy.uiFingerprint(changedShot))

        // 游戏/画布：没有控件树但有截图，也应生成指纹并能检测画面变化
        val gameA = observation(emptyList(), screenshot = "QUJD")
        val gameB = observation(emptyList(), screenshot = "REVGRw==")
        val gameFpA = DecisionPolicy.uiFingerprint(gameA)
        assertNotNull(gameFpA)
        assertNotEquals(gameFpA, DecisionPolicy.uiFingerprint(gameB))

        // 既没有控件树也没有截图：返回 null，不误判
        assertNull(DecisionPolicy.uiFingerprint(observation(emptyList(), screenshot = null)))
    }

    @Test
    fun loopGuard_warnsOnSecondThenBlocksThirdAndDetectsTwoStepCycle() {
        val guard = DecisionLoopGuard()
        val tap = AgentAction.TapText("搜索")

        val first = guard.inspect(tap, lastAttemptBad = false)
        assertFalse(first.blocked)
        assertNull(first.warning)
        guard.record(tap)

        val second = guard.inspect(tap, lastAttemptBad = true)
        assertFalse(second.blocked)
        assertTrue(second.warning!!.contains("连续失败 2 次"))
        assertTrue(second.warning!!.contains("不要继续重复"))
        guard.record(tap)

        val third = guard.inspect(tap, lastAttemptBad = true)
        assertTrue(third.blocked)
        assertTrue(third.feedback!!.contains("阻止"))
        assertTrue(third.feedback!!.contains("换一种做法"))

        // 换动作重置连续计数
        val changed = guard.inspect(AgentAction.Scroll(ScrollDirection.DOWN, 0.5f), lastAttemptBad = false)
        assertFalse(changed.blocked)
        guard.reset()

        val a = AgentAction.TapText("A")
        val b = AgentAction.TapText("B")
        guard.inspect(a, false); guard.record(a)
        guard.inspect(b, false); guard.record(b)
        guard.inspect(a, false); guard.record(a)
        val cycle = guard.inspect(b, false)
        assertFalse(cycle.blocked)
        assertTrue(cycle.warning!!.contains("两步循环"))
    }

    @Test
    fun loopGuard_ignoresWaitAndLocalTools() {
        val guard = DecisionLoopGuard()
        guard.inspect(AgentAction.Wait(800), true)
        guard.record(AgentAction.Wait(800))
        guard.inspect(AgentAction.Wait(800), true)
        val third = guard.inspect(AgentAction.Wait(800), true)
        assertFalse(third.blocked)
        assertNull(third.warning)

        val think = AgentAction.Think("规划")
        guard.inspect(think, true)
        guard.record(think)
        guard.inspect(think, true)
        val thinkThird = guard.inspect(think, true)
        assertFalse(thinkThird.blocked)
    }

    // endregion

    // region Parser / Formatter / Prompt

    @Test
    fun decisionParser_parsesConditionalWaitAndClampsFields() {
        val conditional = DecisionParser.parse(
            """{"thought":"等加载","action":"wait_until","args":{"until_text":"加载完成","timeout_ms":99999,"poll_ms":10}}"""
        )
        assertTrue(conditional.isSuccess)
        val wait = (conditional.decision as AgentDecision.Act).action as AgentAction.Wait
        assertTrue(wait.isConditional)
        assertEquals("加载完成", wait.untilText)
        assertEquals(15000L, wait.timeoutMs)
        assertEquals(100L, wait.pollMs)
        assertTrue(wait.summary().contains("等待出现文字「加载完成」"))

        val appWait = DecisionParser.parse(
            """{"action":"wait_for","args":{"until_window":"设置","timeout_ms":50,"poll_ms":99999}}"""
        )
        val appAction = (appWait.decision as AgentDecision.Act).action as AgentAction.Wait
        assertEquals("设置", appAction.untilApp)
        assertEquals(200L, appAction.timeoutMs)
        assertEquals(1500L, appAction.pollMs)

        val bad = DecisionParser.parse("""{"action":"wait","args":{"until_text":"x","timeout_ms":"soon"}}""")
        assertFalse(bad.isSuccess)
        assertTrue(bad.error!!.contains("数字"))
    }

    @Test
    fun observationFormatter_marksDisabledElements() {
        val obs = observation(
            listOf(
                element(1, "确认", enabled = false),
                element(2, "搜索", top = 300, bottom = 380, enabled = true)
            )
        )
        val text = ObservationFormatter.format(obs)
        assertTrue(text.contains("「确认」"))
        assertTrue(text.contains(" [禁用]"))
        assertFalse(text.contains("「搜索」 可点击 中心(150,340) [禁用]"))
        assertTrue(text.contains("「搜索」 可点击 中心(150,340)"))
    }

    @Test
    fun systemPrompt_containsV170DecisionFlowPrecisionAndRhythmRules() {
        val prompt = PromptBuilder.SYSTEM_PROMPT
        listOf(
            "【每轮决策流程：按顺序判断】",
            "【坐标与点击精度】",
            "【思考、停顿与验证节奏】",
            "[禁用]",
            "18 像素",
            "until_text",
            "until_app",
            "第 3 次",
            "截图哈希",
            "自动校准"
        ).forEach { keyword ->
            assertTrue("Android system prompt should mention $keyword", prompt.contains(keyword))
        }
        // 兼容既有 v1.5/v1.6 测试锚点
        assertTrue(prompt.contains("- tap：点击屏幕坐标，args={\"x\":180,\"y\":80}"))
        assertTrue(prompt.contains("15."))
        assertTrue(prompt.contains("用户暂停期间可能追加补充指令"))
        listOf("multi_tap", "combo", "holds", "taps", "start_ms", "15 秒", "边跑边放技能").forEach {
            assertTrue(prompt.contains(it))
        }
    }

    // endregion

    // region Engine integration

    private data class LlmCall(val settings: AppSettings, val messages: List<ApiMessage>)

    private class FakeLlm(
        private val handler: suspend (Int, List<ApiMessage>) -> String
    ) : LlmClient {
        val calls = mutableListOf<LlmCall>()
        override suspend fun complete(settings: AppSettings, messages: List<ApiMessage>): String {
            calls.add(LlmCall(settings, messages.map { it.copy() }))
            return handler(calls.size - 1, messages)
        }
    }

    private class FakeDevice(
        private val observeHandler: (Boolean, Int) -> ScreenObservation
    ) : DeviceController {
        val observedRequests = mutableListOf<Boolean>()
        val executed = mutableListOf<AgentAction>()
        var executeHandler: suspend (AgentAction, Int) -> ActionResult = { action, _ ->
            ActionResult(true, "已执行 ${action.typeName}")
        }

        override suspend fun pressHomeForPreparation() = Unit
        override suspend fun observe(includeScreenshot: Boolean): ScreenObservation {
            observedRequests.add(includeScreenshot)
            return observeHandler(includeScreenshot, observedRequests.size - 1)
        }

        override suspend fun execute(action: AgentAction): ActionResult {
            executed.add(action)
            return executeHandler(action, executed.size - 1)
        }
    }

    private class RecordingListener : EngineListener {
        val steps = mutableListOf<AgentStep>()
        override fun onPhase(phase: TaskPhase, statusText: String, currentStep: Int, maxSteps: Int) = Unit
        override fun onStep(step: AgentStep) {
            steps.add(step)
        }

        override suspend fun requestConfirmation(request: PendingConfirmation): Boolean = true
    }

    private fun settings(delay: Long = 0L, maxSteps: Int = 25) = AppSettings(
        apiProfiles = listOf(
            ApiProfile(
                baseUrl = "https://api.example.com/v1",
                apiKey = "sk-test",
                model = "gpt-4o",
                visionEnabled = false
            )
        ),
        activeSlot = 0,
        confirmMode = ConfirmMode.SMART,
        maxSteps = maxSteps,
        stepDelayMs = delay,
        requestTimeoutSec = 30
    )

    private fun finish(message: String) =
        """{"thought":"完成","action":"finish","args":{"message":"$message"}}"""

    private fun act(action: String, args: String, thought: String = "下一步") =
        """{"thought":"$thought","action":"$action","args":$args}"""

    private fun lastPrompt(call: LlmCall): String =
        call.messages.last { it.role == "user" }.content

    @Test
    fun engine_snapsNearbyTapAndFeedsOptimizationBackToModel() = runTest {
        val obs = observation(listOf(element(1, "搜索")))
        val llm = FakeLlm { index, _ ->
            if (index == 0) act("tap", """{"x":150,"y":190}""") else finish("完成")
        }
        val device = FakeDevice { _, _ -> obs }
        val listener = RecordingListener()
        val engine = AgentEngine(llm, device, sleeper = { })

        val result = engine.run(RunParams("搜索", settings(), pressHomeAtStart = false), listener)

        assertTrue(result is RunResult.Finished)
        assertEquals(listOf<AgentAction>(AgentAction.Tap(150, 140)), device.executed)
        assertTrue(listener.steps.single().actionSummary.contains("(150, 140)"))
        val nextPrompt = lastPrompt(llm.calls[1])
        assertTrue(nextPrompt.contains("决策优化：落点"))
        assertTrue(nextPrompt.contains("自动校准"))
        assertTrue(nextPrompt.contains("核对"))
    }

    @Test
    fun engine_blocksThirdRepeatedFailingActionAndShowsGuardFeedback() = runTest {
        val llm = FakeLlm { index, _ ->
            if (index < 3) act("tap_text", """{"text":"搜索"}""") else finish("换方法了")
        }
        val device = FakeDevice { _, _ -> observation() }
        device.executeHandler = { _, _ -> ActionResult(false, "未找到文本控件：搜索") }
        val listener = RecordingListener()
        val engine = AgentEngine(llm, device, sleeper = { })

        val result = engine.run(RunParams("搜索", settings(), pressHomeAtStart = false), listener)

        assertTrue(result is RunResult.Finished)
        assertEquals(2, device.executed.size)
        assertEquals(3, listener.steps.size)
        assertEquals("decision_guard", listener.steps[2].actionType)
        assertTrue(listener.steps[2].actionSummary.contains("阻止重复动作"))
        assertFalse(listener.steps[2].success)
        assertTrue(lastPrompt(llm.calls[2]).contains("连续失败 2 次"))
        assertTrue(lastPrompt(llm.calls[2]).contains("不要继续重复"))
        assertTrue(lastPrompt(llm.calls[3]).contains("本次已阻止重复执行"))
    }

    @Test
    fun engine_conditionalWaitContinuesAsSoonAsTextAppears() = runTest {
        val noTarget = observation(listOf(element(1, "加载中")))
        val ready = observation(listOf(element(1, "加载完成")))
        val llm = FakeLlm { index, _ ->
            if (index == 0) act("wait_until", """{"until_text":"加载完成","timeout_ms":1000,"poll_ms":100}""")
            else finish("好了")
        }
        val device = FakeDevice { _, callIndex ->
            if (callIndex == 0) noTarget else ready
        }
        val listener = RecordingListener()
        val sleeps = mutableListOf<Long>()
        val engine = AgentEngine(llm, device, sleeper = { sleeps.add(it) })

        val result = engine.run(RunParams("等页面", settings(), pressHomeAtStart = false), listener)

        assertTrue(result is RunResult.Finished)
        assertEquals(2, llm.calls.size)
        assertTrue(listener.steps.single().success)
        assertTrue(listener.steps.single().result.contains("等待成功"))
        assertTrue(listener.steps.single().result.contains("加载完成"))
        assertTrue(device.executed.isEmpty())
        // 第 0 次是引擎初始观察，第 1 次是条件等待的第一次轮询（一到就算成功），第 2 次是下一步重新观察；等待期间不应额外睡眠
        assertEquals(listOf(false, false, false), device.observedRequests)
        assertTrue(sleeps.isEmpty())
    }

    @Test
    fun engine_conditionalWaitTimeoutFailsWithActionableFeedback() = runTest {
        val llm = FakeLlm { index, _ ->
            if (index == 0) act("wait_until", """{"until_app":"设置","timeout_ms":200,"poll_ms":100}""")
            else finish("超时后换方法")
        }
        val device = FakeDevice { _, _ -> observation(listOf(element(1, "加载中"))) }
        val listener = RecordingListener()
        val sleeps = mutableListOf<Long>()
        val engine = AgentEngine(llm, device, sleeper = { sleeps.add(it) })

        val result = engine.run(RunParams("等设置", settings(), pressHomeAtStart = false), listener)

        assertTrue(result is RunResult.Finished)
        assertFalse(listener.steps.single().success)
        assertTrue(listener.steps.single().result.contains("等待超时"))
        assertTrue(lastPrompt(llm.calls[1]).contains("等待超时"))
        assertTrue(lastPrompt(llm.calls[1]).contains("不要原样重复"))
        assertEquals(listOf(100L, 100L), sleeps)
    }

    @Test
    fun engine_screenshotChangePreventsFalseStagnationOnGameCanvas() = runTest {
        val pauseCalls = mutableListOf<Pair<Int, Int>>()
        val control = object : com.novapilot.agent.core.EngineControl {
            override suspend fun awaitResume() = Unit
            override suspend fun pauseForStagnation(streak: Int, stepNo: Int) {
                pauseCalls.add(streak to stepNo)
            }
        }
        val llm = FakeLlm { index, _ ->
            if (index < 8) act("tap", """{"x":${100 + index * 10},"y":200}""") else finish("完成")
        }
        val device = FakeDevice { _, callIndex ->
            // 没有控件树，但每次截图不同（游戏画面在变化）：应识别为界面变化，不触发停滞暂停
            val shot = java.util.Base64.getEncoder().encodeToString("GAME-FRAME-$callIndex".toByteArray())
            observation(emptyList(), screenshot = shot, appLabel = "游戏", packageName = "com.game")
        }
        val listener = RecordingListener()
        val engine = AgentEngine(llm, device, sleeper = { }, control = control)

        val result = engine.run(RunParams("玩游戏", settings(), pressHomeAtStart = false), listener)

        assertTrue(result is RunResult.Finished)
        assertTrue("截图变化时不应误判界面没有变化", pauseCalls.isEmpty())
        assertEquals(8, device.executed.size)
    }

    // endregion
}