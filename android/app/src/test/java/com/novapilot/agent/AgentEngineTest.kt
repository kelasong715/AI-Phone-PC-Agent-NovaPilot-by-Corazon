package com.novapilot.agent

import com.novapilot.agent.core.ActionResult
import com.novapilot.agent.core.AgentAction
import com.novapilot.agent.core.AgentEngine
import com.novapilot.agent.core.AgentStep
import com.novapilot.agent.core.ApiException
import com.novapilot.agent.core.ApiMessage
import com.novapilot.agent.core.ApiProfile
import com.novapilot.agent.core.AppSettings
import com.novapilot.agent.core.ConfirmMode
import com.novapilot.agent.core.DeviceController
import com.novapilot.agent.core.DeviceUnavailableException
import com.novapilot.agent.core.EngineListener
import com.novapilot.agent.core.IntBounds
import com.novapilot.agent.core.LlmClient
import com.novapilot.agent.core.PendingConfirmation
import com.novapilot.agent.core.RunParams
import com.novapilot.agent.core.RunResult
import com.novapilot.agent.core.ScreenElement
import com.novapilot.agent.core.ScreenObservation
import com.novapilot.agent.core.TaskPhase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentEngineTest {

    private data class LlmCall(val settings: AppSettings, val messages: List<ApiMessage>)

    private class FakeLlm(
        private val handler: suspend (Int, AppSettings, List<ApiMessage>) -> String
    ) : LlmClient {
        val calls = mutableListOf<LlmCall>()
        override suspend fun complete(settings: AppSettings, messages: List<ApiMessage>): String {
            calls.add(LlmCall(settings, messages.map { it.copy() }))
            return handler(calls.size - 1, settings, messages)
        }
    }

    private class FakeDevice : DeviceController {
        val observedRequests = mutableListOf<Boolean>()
        val executed = mutableListOf<AgentAction>()
        var pressHomeCount = 0

        var onPressHome: suspend () -> Unit = {}
        var observeHandler: (Boolean, Int) -> ScreenObservation = { include, _ ->
            observation(screenshot = if (include) "QUJD" else null)
        }
        var executeHandler: suspend (AgentAction, Int) -> ActionResult = { action, _ ->
            ActionResult(true, "已执行 ${action.typeName}")
        }

        override suspend fun pressHomeForPreparation() {
            pressHomeCount++
            onPressHome()
        }

        override suspend fun observe(includeScreenshot: Boolean): ScreenObservation {
            observedRequests.add(includeScreenshot)
            return observeHandler(includeScreenshot, observedRequests.size - 1)
        }

        override suspend fun execute(action: AgentAction): ActionResult {
            executed.add(action)
            return executeHandler(action, executed.size - 1)
        }
    }

    private data class PhaseEvent(val phase: TaskPhase, val statusText: String, val step: Int, val max: Int)

    private class RecordingListener(
        private val confirm: suspend (PendingConfirmation) -> Boolean = { throw AssertionError("Unexpected confirmation: ${it.actionSummary}") }
    ) : EngineListener {
        val phases = mutableListOf<PhaseEvent>()
        val steps = mutableListOf<AgentStep>()
        val notices = mutableListOf<String>()
        val confirmations = mutableListOf<PendingConfirmation>()

        override fun onPhase(phase: TaskPhase, statusText: String, currentStep: Int, maxSteps: Int) {
            phases.add(PhaseEvent(phase, statusText, currentStep, maxSteps))
        }

        override fun onStep(step: AgentStep) {
            steps.add(step)
        }

        override fun onNotice(text: String) {
            notices.add(text)
        }

        override suspend fun requestConfirmation(request: PendingConfirmation): Boolean {
            confirmations.add(request)
            return confirm(request)
        }
    }

    companion object {
        private fun observation(
            labels: List<String> = listOf("搜索", "消息", "主页"),
            packageName: String = "com.android.launcher",
            appLabel: String = "桌面",
            screenshot: String? = null
        ) = ScreenObservation(
            width = 1080,
            height = 2400,
            packageName = packageName,
            appLabel = appLabel,
            elements = labels.mapIndexed { i, text ->
                ScreenElement(
                    index = i + 1,
                    text = text,
                    bounds = IntBounds(0, 100 + i * 120, 1080, 200 + i * 120),
                    clickable = true
                )
            },
            screenshotBase64 = screenshot
        )

        private fun settings(
            confirmMode: ConfirmMode = ConfirmMode.SMART,
            vision: Boolean = false,
            maxSteps: Int = 25,
            delay: Long = 600L
        ) = AppSettings(
            apiProfiles = listOf(
                ApiProfile(
                    baseUrl = "https://api.example.com/v1",
                    apiKey = "sk-test",
                    model = "gpt-4o",
                    visionEnabled = vision
                )
            ),
            activeSlot = 0,
            confirmMode = confirmMode,
            maxSteps = maxSteps,
            stepDelayMs = delay,
            requestTimeoutSec = 30
        )

        private fun finish(message: String) =
            """{"thought":"完成","action":"finish","args":{"message":"$message"}}"""

        private fun act(action: String, args: String, thought: String = "下一步") =
            """{"thought":"$thought","action":"$action","args":$args}"""
    }

    private fun engine(llm: LlmClient, device: FakeDevice, sleeps: MutableList<Long>) =
        AgentEngine(llm = llm, device = device, sleeper = { sleeps.add(it) })

    private fun lastUserPrompt(call: LlmCall): String =
        call.messages.last { it.role == "user" }.content

    @Test
    fun finishImmediately_preparesHomeAndReturnsMessage() = runTest {
        val llm = FakeLlm { _, _, _ -> finish("已经完成") }
        val device = FakeDevice()
        val listener = RecordingListener()
        val sleeps = mutableListOf<Long>()

        val result = engine(llm, device, sleeps).run(RunParams("打个招呼", settings()), listener)

        assertTrue(result is RunResult.Finished)
        assertEquals("已经完成", (result as RunResult.Finished).message)
        assertTrue(result.steps.isEmpty())
        assertEquals(1, device.pressHomeCount)
        assertEquals(listOf(AgentEngine.PREPARE_DELAY_MS), sleeps)
        assertTrue(device.executed.isEmpty())
        assertTrue(listener.confirmations.isEmpty())
        assertEquals(TaskPhase.PREPARING, listener.phases.first().phase)
        assertTrue(listener.phases.any { it.phase == TaskPhase.THINKING && it.statusText.contains("大模型思考中") })
    }

    @Test
    fun preparingPhaseStaysUntilModelRequestActuallyStarts() = runTest {
        val phasesDuringObserve = mutableListOf<TaskPhase>()
        val phasesDuringLlmCall = mutableListOf<TaskPhase>()
        lateinit var listener: RecordingListener
        val device = FakeDevice().apply {
            observeHandler = { include, _ ->
                // 读屏阶段还没有请求大模型，必须是 PREPARING（星轨呼吸），不能提前显示思考中
                phasesDuringObserve.add(listener.phases.last().phase)
                observation(screenshot = if (include) "QUJD" else null)
            }
        }
        val llm = FakeLlm { _, _, _ ->
            // 真正发起模型请求时已经切到 THINKING（星轨开始快速旋转）
            phasesDuringLlmCall.add(listener.phases.last().phase)
            finish("完成")
        }
        listener = RecordingListener()
        val result = AgentEngine(llm = llm, device = device, sleeper = { }).run(
            RunParams("测试阶段", settings(), pressHomeAtStart = false),
            listener
        )
        assertTrue(result is RunResult.Finished)
        assertEquals(listOf(TaskPhase.PREPARING), phasesDuringObserve)
        assertEquals(listOf(TaskPhase.THINKING), phasesDuringLlmCall)
        val firstThinking = listener.phases.indexOfFirst { it.phase == TaskPhase.THINKING }
        val firstPreparing = listener.phases.indexOfFirst { it.phase == TaskPhase.PREPARING }
        assertTrue("必须先准备再思考", firstPreparing >= 0 && firstThinking > firstPreparing)
    }

    @Test
    fun multiStep_executesActionsInOrderAndFeedsHistoryIntoPrompt() = runTest {
        val replies = listOf(
            act("open_app", """{"app":"微信"}""", "先打开微信"),
            act("tap_text", """{"text":"搜索"}""", "点击搜索"),
            act("type", """{"text":"附近咖啡","target":"搜索"}""", "输入咖啡"),
            finish("已经帮你搜索附近的咖啡。")
        )
        val llm = FakeLlm { index, _, _ -> replies[index] }
        val device = FakeDevice()
        val listener = RecordingListener()
        val sleeps = mutableListOf<Long>()

        val result = engine(llm, device, sleeps).run(
            RunParams("打开微信搜索附近咖啡", settings(), pressHomeAtStart = true),
            listener
        )

        assertTrue(result is RunResult.Finished)
        assertEquals("已经帮你搜索附近的咖啡。", (result as RunResult.Finished).message)
        assertEquals(4, llm.calls.size)
        assertEquals(
            listOf(
                AgentAction.OpenApp("微信", null),
                AgentAction.TapText("搜索"),
                AgentAction.TypeText("附近咖啡", "搜索")
            ),
            device.executed
        )
        assertEquals(3, result.steps.size)
        assertEquals(listOf(1, 2, 3), result.steps.map { it.index })
        assertTrue(result.steps.all { it.success })
        assertEquals(3, listener.steps.size)
        assertTrue(listener.confirmations.isEmpty())
        // 550ms 准备 + 每次动作后的 600ms 间隔（共 3 次动作）
        assertEquals(listOf(550L, 800L, 600L, 600L), sleeps)

        val finalPrompt = lastUserPrompt(llm.calls[3])
        assertTrue(finalPrompt.contains("【用户任务】"))
        assertTrue(finalPrompt.contains("打开微信搜索附近咖啡"))
        assertTrue(finalPrompt.contains("步骤1：先打开微信 → 打开应用「微信」 ⇒ 成功"))
        assertTrue(finalPrompt.contains("步骤2：点击搜索 → 点击「搜索」 ⇒ 成功"))
        assertTrue(finalPrompt.contains("步骤3：输入咖啡 → 输入「附近咖啡」 ⇒ 成功"))
        assertTrue(finalPrompt.contains("最新屏幕观察"))
        assertTrue(finalPrompt.contains("「搜索」"))
        // 历史中的工具调用不会携带截图
        assertTrue(llm.calls[3].messages.last().imageBase64 == null)
        // 系统提示词只出现一次且在首位
        assertEquals(1, llm.calls[0].messages.count { it.role == "system" })
        assertEquals("system", llm.calls[0].messages.first().role)
        assertTrue(llm.calls[0].messages.first().content.contains("NovaPilot"))
    }

    @Test
    fun withoutPressHome_doesNotCallPreparationOrWait() = runTest {
        val llm = FakeLlm { _, _, _ -> finish("ok") }
        val device = FakeDevice()
        val sleeps = mutableListOf<Long>()
        val result = engine(llm, device, sleeps).run(
            RunParams("继续", settings(), pressHomeAtStart = false),
            RecordingListener()
        )
        assertTrue(result is RunResult.Finished)
        assertEquals(0, device.pressHomeCount)
        assertTrue(sleeps.isEmpty())
    }

    @Test
    fun historyMessagesArePreservedAndPrepended() = runTest {
        val history = listOf(
            ApiMessage("user", "先打开设置"),
            ApiMessage("assistant", "需要你确认是否继续")
        )
        val llm = FakeLlm { _, _, _ -> finish("ok") }
        engine(llm, FakeDevice(), mutableListOf()).run(
            RunParams("继续", settings(), history, pressHomeAtStart = false),
            RecordingListener()
        )
        val roles = llm.calls[0].messages.map { it.role }
        assertEquals(listOf("system", "user", "assistant", "user"), roles)
        assertEquals("先打开设置", llm.calls[0].messages[1].content)
        assertEquals("需要你确认是否继续", llm.calls[0].messages[2].content)
    }

    @Test
    fun malformedJson_retriesWithCorrectionPrompt() = runTest {
        val llm = FakeLlm { index, _, _ ->
            if (index == 0) "好的，我将点击搜索" else finish("已搜索")
        }
        val device = FakeDevice()
        val listener = RecordingListener()

        val result = engine(llm, device, mutableListOf()).run(RunParams("搜索", settings()), listener)

        assertTrue(result is RunResult.Finished)
        assertEquals(2, llm.calls.size)
        assertTrue(device.executed.isEmpty())
        val secondPrompt = lastUserPrompt(llm.calls[1])
        assertTrue(secondPrompt.contains("【格式纠正】"))
        assertTrue(secondPrompt.contains("JSON"))
        assertTrue(listener.phases.any { it.statusText.contains("格式异常") })
        assertTrue(listener.steps.isEmpty())
    }

    @Test
    fun threeMalformedOutputs_failWithClearMessage() = runTest {
        val llm = FakeLlm { _, _, _ -> "I am not JSON" }
        val device = FakeDevice()
        val listener = RecordingListener()
        val result = engine(llm, device, mutableListOf()).run(RunParams("搜索", settings()), listener)

        assertTrue(result is RunResult.Failed)
        val message = (result as RunResult.Failed).message
        assertTrue(message.contains("连续 3 次"))
        assertTrue(message.contains("更换模型"))
        assertEquals(3, llm.calls.size)
        assertTrue(device.executed.isEmpty())
        assertTrue(listener.steps.isEmpty())
    }

    @Test
    fun malformedThenValidThenMalformedAgain_resetsRetryCounter() = runTest {
        val replies = listOf("bad", act("wait", """{"ms":100}"""), "bad2", finish("ok"))
        val llm = FakeLlm { index, _, _ -> replies[index] }
        val device = FakeDevice()
        val listener = RecordingListener()
        val result = engine(llm, device, mutableListOf()).run(RunParams("做点事", settings()), listener)
        assertTrue(result is RunResult.Finished)
        assertEquals(4, llm.calls.size)
        assertEquals(0, device.executed.size)
        assertEquals(1, listener.steps.size)
    }

    @Test
    fun retryableApiError_retriesWithRetryAfterThenSucceeds() = runTest {
        val llm = FakeLlm { index, _, _ ->
            if (index == 0) {
                throw ApiException(429, "Rate limit reached", retryable = true, retryAfterSeconds = 2)
            }
            finish("重试后成功")
        }
        val device = FakeDevice()
        val listener = RecordingListener()
        val sleeps = mutableListOf<Long>()

        val result = engine(llm, device, sleeps).run(RunParams("任务", settings()), listener)

        assertTrue(result is RunResult.Finished)
        assertEquals(2, llm.calls.size)
        assertEquals(listOf(550L, 2000L), sleeps)
        assertTrue(listener.phases.any { it.statusText.contains("2 秒后重试") })
        assertEquals(0, device.executed.size)
    }

    @Test
    fun retryableApiError_exhaustsRetriesAndFails() = runTest {
        val llm = FakeLlm { _, _, _ -> throw ApiException(503, "Service unavailable", retryable = true) }
        val listener = RecordingListener()
        val sleeps = mutableListOf<Long>()
        val result = engine(llm, FakeDevice(), sleeps).run(RunParams("任务", settings()), listener)

        assertTrue(result is RunResult.Failed)
        assertTrue((result as RunResult.Failed).message.contains("HTTP 503"))
        assertEquals(3, llm.calls.size)
        assertEquals(listOf(550L, 1200L, 2400L), sleeps)
    }

    @Test
    fun nonRetryable401_failsImmediatelyWithFriendlyMessage() = runTest {
        val llm = FakeLlm { _, _, _ -> throw ApiException(401, "Incorrect API key", retryable = false) }
        val sleeps = mutableListOf<Long>()
        val result = engine(llm, FakeDevice(), sleeps).run(RunParams("任务", settings()), RecordingListener())

        assertTrue(result is RunResult.Failed)
        assertTrue((result as RunResult.Failed).message.contains("API Key 无效"))
        assertEquals(1, llm.calls.size)
        assertEquals(listOf(550L), sleeps)
    }

    @Test
    fun visionFallback_switchesToAccessibilityOnlyAndRetries() = runTest {
        val llm = FakeLlm { index, _, messages ->
            if (index == 0) {
                val user = messages.last()
                assertEquals("QUJD", user.imageBase64)
                val text = (user.content as? String).orEmpty()
                assertTrue(text.contains("截图"))
                throw ApiException(400, "image input is not supported by this model", retryable = false)
            } else {
                assertEquals(null, messages.last().imageBase64)
                assertFalse(messages.last().content.contains("已附带当前屏幕截图"))
                finish("已切换控件树模式")
            }
        }
        val device = FakeDevice()
        val listener = RecordingListener()

        val result = engine(llm, device, mutableListOf()).run(
            RunParams("任务", settings(vision = true), pressHomeAtStart = false),
            listener
        )

        assertTrue(result is RunResult.Finished)
        assertEquals(2, llm.calls.size)
        assertEquals(listOf(true, false), device.observedRequests)
        assertEquals(1, listener.notices.size)
        assertTrue(listener.notices[0].contains("不支持图片"))
        assertTrue(listener.steps.isEmpty())
    }

    @Test
    fun visionFallbackOnlyOnce_whenProviderStillRejects() = runTest {
        val llm = FakeLlm { _, _, _ ->
            throw ApiException(400, "vision is not supported for this model", retryable = false)
        }
        val device = FakeDevice()
        val listener = RecordingListener()
        val result = engine(llm, device, mutableListOf()).run(
            RunParams("任务", settings(vision = true), pressHomeAtStart = false),
            listener
        )
        assertTrue(result is RunResult.Failed)
        assertTrue((result as RunResult.Failed).message.contains("请求被拒绝"))
        assertEquals(2, llm.calls.size)
        assertEquals(listOf(true, false), device.observedRequests)
        assertEquals(1, listener.notices.size)
    }

    @Test
    fun visionDisabled_neverRequestsScreenshot() = runTest {
        val llm = FakeLlm { _, _, _ -> finish("ok") }
        val device = FakeDevice()
        engine(llm, device, mutableListOf()).run(
            RunParams("任务", settings(vision = false), pressHomeAtStart = false),
            RecordingListener()
        )
        assertEquals(listOf(false), device.observedRequests)
        assertEquals(null, llm.calls[0].messages.last().imageBase64)
    }

    @Test
    fun smartConfirmation_acceptedExecutesAction() = runTest {
        val llm = FakeLlm { index, _, _ ->
            if (index == 0) act("tap_text", """{"text":"确认支付"}""", "点击确认支付") else finish("支付完成")
        }
        val device = FakeDevice()
        device.observeHandler = { _, _ -> observation(labels = listOf("订单确认", "确认支付", "取消")) }
        val listener = RecordingListener(confirm = { request ->
            assertTrue(device.executed.isEmpty())
            assertTrue(request.riskReason.contains("敏感"))
            true
        })

        val result = engine(llm, device, mutableListOf()).run(RunParams("支付", settings()), listener)

        assertTrue(result is RunResult.Finished)
        assertEquals(listOf(AgentAction.TapText("确认支付")), device.executed)
        assertEquals(1, listener.confirmations.size)
        assertTrue(result.steps.single().risky)
        assertTrue(listener.phases.any { it.phase == TaskPhase.WAITING_CONFIRM })
        val reasons = listener.phases.filter { it.phase == TaskPhase.WAITING_CONFIRM }.map { it.statusText }
        assertTrue(reasons.any { it.contains("等待你的确认") })
    }

    @Test
    fun smartConfirmation_rejectedStopsWithoutExecution() = runTest {
        val llm = FakeLlm { _, _, _ -> act("tap_text", """{"text":"确认支付"}""", "点击确认支付") }
        val device = FakeDevice()
        device.observeHandler = { _, _ -> observation(labels = listOf("确认支付")) }
        val listener = RecordingListener(confirm = { false })

        val result = engine(llm, device, mutableListOf()).run(RunParams("支付", settings()), listener)

        assertTrue(result is RunResult.Stopped)
        assertEquals("你已拒绝这次操作，任务已停止。", (result as RunResult.Stopped).reason)
        assertTrue(device.executed.isEmpty())
        assertEquals(1, llm.calls.size)
        assertEquals(1, listener.confirmations.size)
        val rejected = result.steps.single()
        assertFalse(rejected.success)
        assertTrue(rejected.risky)
        assertTrue(rejected.result.contains("拒绝"))
        assertEquals(1, listener.steps.size)
    }

    @Test
    fun strictMode_confirmsEveryExecutedAction() = runTest {
        val replies = listOf(
            act("press_back", "{}"),
            act("wait", """{"ms":100}"""),
            finish("完成")
        )
        val llm = FakeLlm { index, _, _ -> replies[index] }
        val device = FakeDevice()
        val listener = RecordingListener(confirm = { true })

        val result = engine(llm, device, mutableListOf()).run(
            RunParams("测试", settings(confirmMode = ConfirmMode.STRICT), pressHomeAtStart = false),
            listener
        )

        assertTrue(result is RunResult.Finished)
        assertEquals(2, listener.confirmations.size)
        assertEquals(1, device.executed.size)
        assertEquals(2, result.steps.size)
        assertTrue(result.steps.all { it.risky })
    }

    @Test
    fun autoMode_skipsConfirmationForRiskyTap() = runTest {
        val replies = listOf(act("tap_text", """{"text":"立即支付"}"""), finish("完成"))
        val llm = FakeLlm { index, _, _ -> replies[index] }
        val device = FakeDevice()
        device.observeHandler = { _, _ -> observation(labels = listOf("确认支付", "立即支付")) }
        val listener = RecordingListener(confirm = { throw AssertionError("AUTO 模式不应请求确认") })

        val result = engine(llm, device, mutableListOf()).run(
            RunParams("支付", settings(confirmMode = ConfirmMode.AUTO), pressHomeAtStart = false),
            listener
        )

        assertTrue(result is RunResult.Finished)
        assertEquals(1, device.executed.size)
        assertTrue(listener.confirmations.isEmpty())
        assertFalse(result.steps.single().risky)
    }

    @Test
    fun askUser_returnsQuestionWithPriorSteps() = runTest {
        val replies = listOf(
            act("press_home", "{}"),
            act("ask_user", """{"question":"请先解锁手机，然后告诉我继续"}""", "需要解锁")
        )
        val llm = FakeLlm { index, _, _ -> replies[index] }
        val device = FakeDevice()
        val listener = RecordingListener()

        val result = engine(llm, device, mutableListOf()).run(RunParams("解锁", settings()), listener)

        assertTrue(result is RunResult.AskUser)
        assertEquals("请先解锁手机，然后告诉我继续", (result as RunResult.AskUser).question)
        assertEquals(1, result.steps.size)
        assertEquals(listOf(AgentAction.PressHome), device.executed)
    }

    @Test
    fun maxSteps_stopsLoopAndReportsLimit() = runTest {
        val llm = FakeLlm { _, _, _ -> act("wait", """{"ms":100}""") }
        val device = FakeDevice()
        val listener = RecordingListener()

        val result = engine(llm, device, mutableListOf()).run(
            RunParams("一直等", settings(maxSteps = 5, delay = 0L), pressHomeAtStart = true),
            listener
        )

        assertTrue(result is RunResult.Failed)
        assertTrue((result as RunResult.Failed).message.contains("最大执行步数（5）"))
        assertEquals(5, llm.calls.size)
        assertEquals(0, device.executed.size)
        assertEquals(5, listener.steps.size)
        assertEquals(listOf(1, 2, 3, 4, 5), listener.steps.map { it.index })
    }

    @Test
    fun unlimitedSteps_canExceedOldSixtyStepCapAndStillFinish() = runTest {
        val actionCount = 65
        val llm = FakeLlm { index, _, _ ->
            if (index < actionCount) act("wait", """{"ms":10}""") else finish("全部完成")
        }
        val device = FakeDevice()
        val listener = RecordingListener()

        val result = engine(llm, device, mutableListOf()).run(
            RunParams("长任务", settings(maxSteps = AppSettings.UNLIMITED_STEPS, delay = 0L), pressHomeAtStart = false),
            listener
        )

        assertTrue(result is RunResult.Finished)
        assertEquals("全部完成", (result as RunResult.Finished).message)
        assertEquals(0, device.executed.size)
        assertEquals(actionCount + 1, llm.calls.size)
        assertEquals(actionCount, listener.steps.size)
        assertEquals(65, listener.steps.last().index)
        assertTrue(listener.phases.isNotEmpty())
        assertTrue(listener.phases.all { it.max == AppSettings.UNLIMITED_STEPS })
    }

    @Test
    fun repeatedFailures_triggerWarningAndChangeStrategy() = runTest {
        val replies = listOf(
            act("tap_text", """{"text":"搜索"}"""),
            act("tap_text", """{"text":"搜索"}"""),
            act("scroll", """{"direction":"down"}"""),
            finish("完成")
        )
        val llm = FakeLlm { index, _, _ -> replies[index] }
        val device = FakeDevice()
        device.executeHandler = { action, _ ->
            if (action is AgentAction.TapText) ActionResult(false, "未找到文本控件：搜索")
            else ActionResult(true, "滚动成功")
        }
        val listener = RecordingListener()

        val result = engine(llm, device, mutableListOf()).run(RunParams("搜索", settings()), listener)

        assertTrue(result is RunResult.Finished)
        val thirdPrompt = lastUserPrompt(llm.calls[2])
        assertTrue(thirdPrompt.contains("连续失败 2 次"))
        assertTrue(thirdPrompt.contains("不要继续重复"))
        assertTrue(listener.steps.take(2).all { !it.success })
        assertFalse(lastUserPrompt(llm.calls[3]).contains("【提醒】"))
    }

    @Test
    fun singleFailure_doesNotTriggerRepeatWarningYet() = runTest {
        val replies = listOf(act("tap", """{"x":1,"y":2}"""), finish("ok"))
        val llm = FakeLlm { index, _, _ -> replies[index] }
        val device = FakeDevice()
        device.executeHandler = { _, _ -> ActionResult(false, "点不到") }
        val result = engine(llm, device, mutableListOf()).run(RunParams("点", settings()), RecordingListener())
        assertTrue(result is RunResult.Finished)
        assertFalse(lastUserPrompt(llm.calls[1]).contains("【提醒】"))
    }

    @Test
    fun deviceException_becomesFailedStepAndContinues() = runTest {
        val replies = listOf(act("tap_text", """{"text":"搜索"}"""), finish("ok"))
        val llm = FakeLlm { index, _, _ -> replies[index] }
        val device = FakeDevice()
        device.executeHandler = { _, idx ->
            if (idx == 0) throw IllegalStateException("boom") else ActionResult(true, "ok")
        }
        val result = engine(llm, device, mutableListOf()).run(RunParams("搜索", settings()), RecordingListener())
        assertTrue(result is RunResult.Finished)
        assertFalse(result.steps[0].success)
        assertTrue(result.steps[0].result.contains("执行异常：boom"))
        assertEquals(2, llm.calls.size)
    }

    @Test
    fun deviceUnavailableDuringObserve_failsImmediatelyWithoutCallingLlm() = runTest {
        val llm = FakeLlm { _, _, _ -> finish("never") }
        val device = FakeDevice()
        device.observeHandler = { _, _ -> throw DeviceUnavailableException("无障碍服务已断开，请重新开启") }
        val result = engine(llm, device, mutableListOf()).run(
            RunParams("任务", settings(), pressHomeAtStart = false),
            RecordingListener()
        )
        assertTrue(result is RunResult.Failed)
        assertEquals("无障碍服务已断开，请重新开启", (result as RunResult.Failed).message)
        assertEquals(0, llm.calls.size)
    }

    @Test
    fun deviceUnavailableDuringPrepare_failsBeforeCallingLlm() = runTest {
        val llm = FakeLlm { _, _, _ -> finish("never") }
        val device = FakeDevice()
        device.onPressHome = { throw DeviceUnavailableException("无障碍服务未连接") }
        val result = engine(llm, device, mutableListOf()).run(RunParams("任务", settings()), RecordingListener())
        assertTrue(result is RunResult.Failed)
        assertEquals("无障碍服务未连接", (result as RunResult.Failed).message)
        assertEquals(0, llm.calls.size)
    }

    @Test
    fun deviceUnavailableDuringExecute_failsRun() = runTest {
        val llm = FakeLlm { _, _, _ -> act("press_home", "{}") }
        val device = FakeDevice()
        device.executeHandler = { _, _ -> throw DeviceUnavailableException("服务已断开") }
        val result = engine(llm, device, mutableListOf()).run(
            RunParams("回桌面", settings(), pressHomeAtStart = false),
            RecordingListener()
        )
        assertTrue(result is RunResult.Failed)
        assertEquals("服务已断开", (result as RunResult.Failed).message)
        assertEquals(1, llm.calls.size)
    }

    @Test
    fun cancellationDuringLlmCall_propagates() = runTest {
        val started = CompletableDeferred<Unit>()
        val llm = FakeLlm { _, _, _ ->
            started.complete(Unit)
            awaitCancellation()
        }
        val engine = engine(llm, FakeDevice(), mutableListOf())
        var completedNormally = false
        val job = launch {
            engine.run(RunParams("任务", settings(), pressHomeAtStart = false), RecordingListener())
            completedNormally = true
        }
        started.await()
        job.cancelAndJoin()
        assertFalse(completedNormally)
    }

    @Test
    fun cancellationDuringConfirmation_propagates() = runTest {
        val confirmStarted = CompletableDeferred<Unit>()
        val llm = FakeLlm { _, _, _ -> act("tap_text", """{"text":"确认支付"}""") }
        val device = FakeDevice()
        device.observeHandler = { _, _ -> observation(labels = listOf("确认支付")) }
        val listener = RecordingListener(confirm = {
            confirmStarted.complete(Unit)
            awaitCancellation()
        })
        val engine = engine(llm, device, mutableListOf())
        var completedNormally = false
        val job = launch {
            engine.run(RunParams("支付", settings(), pressHomeAtStart = false), listener)
            completedNormally = true
        }
        confirmStarted.await()
        job.cancelAndJoin()
        assertFalse(completedNormally)
        assertTrue(device.executed.isEmpty())
    }

    @Test
    fun deeplinkOpenUrlAction_isExecutedNormally() = runTest {
        val replies = listOf(
            act("open_url", """{"url":"https://example.com/path"}"""),
            finish("打开完成")
        )
        val llm = FakeLlm { index, _, _ -> replies[index] }
        val device = FakeDevice()
        val result = engine(llm, device, mutableListOf()).run(
            RunParams("打开网址", settings(), pressHomeAtStart = false),
            RecordingListener()
        )
        assertTrue(result is RunResult.Finished)
        assertEquals(AgentAction.OpenUrl("https://example.com/path"), device.executed.single())
    }

    @Test
    fun slowModelResponse_emitsHeartbeatStatusWithElapsedSeconds() = runTest {
        val llm = FakeLlm { _, _, _ ->
            delay(260L)
            finish("慢慢完成了")
        }
        val listener = RecordingListener()
        val heartbeatEngine = AgentEngine(
            llm = llm,
            device = FakeDevice(),
            sleeper = { delay(it) },
            heartbeatIntervalMs = 40L
        )
        val result = heartbeatEngine.run(
            RunParams("等模型想一想", settings(), pressHomeAtStart = false),
            listener
        )
        assertTrue(result is RunResult.Finished)
        val heartbeats = listener.phases.filter { it.statusText.contains("已等待模型响应") }
        assertTrue("应在等待期间发出心跳状态", heartbeats.isNotEmpty())
        assertTrue("心跳应包含已等待秒数", heartbeats.first().statusText.contains("秒"))
        assertEquals(TaskPhase.THINKING, heartbeats.first().phase)
    }
}