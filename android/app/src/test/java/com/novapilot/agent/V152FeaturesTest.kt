package com.novapilot.agent

import com.novapilot.agent.core.ActionResult
import com.novapilot.agent.core.AgentAction
import com.novapilot.agent.core.AgentEngine
import com.novapilot.agent.core.AgentStep
import com.novapilot.agent.core.ApiException
import com.novapilot.agent.core.ApiMessage
import com.novapilot.agent.core.ApiParseResult
import com.novapilot.agent.core.ApiProfile
import com.novapilot.agent.core.ApiResponseParser
import com.novapilot.agent.core.AppSettings
import com.novapilot.agent.core.ChatMessage
import com.novapilot.agent.core.ConfirmMode
import com.novapilot.agent.core.Conversation
import com.novapilot.agent.core.ConversationCodec
import com.novapilot.agent.core.DeviceController
import com.novapilot.agent.core.EngineControl
import com.novapilot.agent.core.EngineListener
import com.novapilot.agent.core.IntBounds
import com.novapilot.agent.core.LlmClient
import com.novapilot.agent.core.MessageRole
import com.novapilot.agent.core.MessageStatus
import com.novapilot.agent.core.PendingConfirmation
import com.novapilot.agent.core.ProfileFailover
import com.novapilot.agent.core.PromptBuilder
import com.novapilot.agent.core.RunParams
import com.novapilot.agent.core.RunResult
import com.novapilot.agent.core.ScreenElement
import com.novapilot.agent.core.ScreenObservation
import com.novapilot.agent.core.TaskPhase
import com.novapilot.agent.core.TaskUsage
import com.novapilot.agent.core.TokenUsage
import com.novapilot.agent.data.UsageStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class V152FeaturesTest {

    // ---------- 用量解析 / 计价 / 编解码 ----------

    @Test
    fun apiResponseParser_parsesUsageAndHandlesMissingFields() {
        val full = ApiResponseParser.parseSuccess(
            """{"choices":[{"message":{"content":"你好"},"finish_reason":"stop"}],"usage":{"prompt_tokens":120,"completion_tokens":30,"total_tokens":150}}"""
        )
        assertTrue(full is ApiParseResult.Success)
        val usage = (full as ApiParseResult.Success).usage
        assertEquals(TokenUsage(120, 30, 150), usage)

        val noTotal = ApiResponseParser.parseSuccess(
            """{"choices":[{"message":{"content":"hi"}}],"usage":{"prompt_tokens":10,"completion_tokens":5}}"""
        )
        assertEquals(TokenUsage(10, 5, 15), (noTotal as ApiParseResult.Success).usage)

        val noUsage = ApiResponseParser.parseSuccess("""{"choices":[{"message":{"content":"ok"}}]}""")
        assertEquals(TokenUsage.ZERO, (noUsage as ApiParseResult.Success).usage)
    }

    @Test
    fun taskUsage_estimatesCostAndFormatsSummary() {
        val profile = ApiProfile(priceInputPerMillion = 2.0, priceOutputPerMillion = 8.0)
        val usage = TaskUsage(
            promptTokens = 1_000_000,
            completionTokens = 500_000,
            totalTokens = 1_500_000,
            apiCalls = 3,
            elapsedMs = 65_000
        )
        assertEquals(6.0, usage.estimatedCost(profile), 1e-9)
        val summary = usage.summary(profile)
        assertTrue(summary.contains("输入 1.00M"))
        assertTrue(summary.contains("输出 500.0k"))
        assertTrue(summary.contains("共 1.50M"))
        assertTrue(summary.contains("3 次请求"))
        assertTrue(summary.contains("模型耗时 1分5秒"))
        assertTrue(summary.contains("约 ¥6.00"))

        val free = usage.summary(ApiProfile())
        assertFalse(free.contains("约 ¥"))
        assertTrue(usage.summary(null).contains("3 次请求"))
    }

    @Test
    fun profileAndSettings_newFieldsSanitizeAndDefaultSafely() {
        val defaults = AppSettings()
        assertTrue(defaults.returnHomeBeforeTask)
        assertFalse(defaults.autoFailover)

        val dirty = ApiProfile(
            priceInputPerMillion = -5.0,
            priceOutputPerMillion = Double.NaN
        ).sanitized()
        assertEquals(0.0, dirty.priceInputPerMillion, 0.0)
        assertEquals(0.0, dirty.priceOutputPerMillion, 0.0)

        val clamped = ApiProfile(
            priceInputPerMillion = 1e12,
            priceOutputPerMillion = 3.5
        ).sanitized()
        assertEquals(ApiProfile.MAX_PRICE_PER_MILLION, clamped.priceInputPerMillion, 0.0)
        assertEquals(3.5, clamped.priceOutputPerMillion, 0.0)
    }

    @Test
    fun conversationCodec_roundTripsTaskUsageAndKeepsLegacyNull() {
        val conversation = Conversation(
            id = "conv-v152",
            title = "用量",
            createdAt = 100L,
            updatedAt = 200L,
            messages = listOf(
                ChatMessage(
                    id = "a1",
                    role = MessageRole.ASSISTANT,
                    content = "完成",
                    status = MessageStatus.DONE,
                    usage = TaskUsage(
                        promptTokens = 100,
                        completionTokens = 50,
                        totalTokens = 150,
                        apiCalls = 2,
                        elapsedMs = 1234
                    ),
                    createdAt = 150L
                )
            )
        )
        val decoded = ConversationCodec.decodeConversations(ConversationCodec.encodeConversations(listOf(conversation)))
        assertEquals(listOf(conversation), decoded)
        assertEquals(150L, decoded[0].messages[0].usage?.totalTokens)

        val legacy = ConversationCodec.decodeConversations(
            """[{"id":"legacy","title":"旧","messages":[{"id":"a","role":"ASSISTANT","content":"旧消息","status":"DONE"}]}]"""
        )
        assertNull(legacy[0].messages[0].usage)
    }

    // ---------- 故障转移 ----------

    @Test
    fun profileFailover_onlyEligibleErrorsAndOrderedConfiguredCandidates() {
        val eligibleCodes = listOf(401, 402, 403, 429)
        eligibleCodes.forEach { code ->
            assertTrue(
                "HTTP $code 应可切换备用",
                ProfileFailover.isEligible(ApiException(code, "err", retryable = false, kind = ApiException.Kind.API))
            )
        }
        assertFalse(ProfileFailover.isEligible(ApiException(500, "err", retryable = true)))
        assertFalse(ProfileFailover.isEligible(ApiException(400, "err", retryable = false)))
        assertFalse(ProfileFailover.isEligible(ApiException(null, "net", retryable = true, kind = ApiException.Kind.NETWORK)))
        assertFalse(ProfileFailover.isEligible(ApiException(null, "cfg", retryable = false, kind = ApiException.Kind.CONFIG)))
        assertFalse(ProfileFailover.isEligible(ApiException(401, "fmt", retryable = false, kind = ApiException.Kind.FORMAT)))

        fun valid(remark: String) = ApiProfile(
            baseUrl = "https://api.example.com/v1",
            apiKey = "sk-$remark",
            model = "deepseek-flash",
            remark = remark
        )
        val settings = AppSettings(
            apiProfiles = listOf(
                valid("A"),
                valid("B").copy(baseUrl = "://bad"),
                valid("C"),
                ApiProfile.blankCustom().copy(remark = "D"),
                valid("E")
            ),
            activeSlot = 0
        )
        assertEquals(listOf(2, 4), ProfileFailover.candidateSlots(settings))
        assertEquals(listOf(4, 0), ProfileFailover.candidateSlots(settings.copy(activeSlot = 2)))
        // 只有一套可用时没有候选
        assertEquals(emptyList<Int>(), ProfileFailover.candidateSlots(settings.copy(apiProfiles = listOf(valid("A")))))

        val switched = ProfileFailover.switchTo(settings, 4)
        assertEquals(4, switched.safeActiveSlot)
        assertEquals("E", switched.activeProfile.remark)
    }

    // ---------- UsageStore ----------

    @Test
    fun usageStore_accumulates_todayRollover_reloadsAndResets() = runTest {
        val file = File.createTempFile("nova-usage-test-", ".json").also { it.delete() }
        val tmp = File(file.parentFile, "${file.name}.tmp")
        try {
            var now = 1_700_000_000_000L
            val store = UsageStore(file) { now }
            store.record(0, TokenUsage(100, 50, 150), 1200)
            store.record(0, TokenUsage(10, 5, 15), 800)
            store.record(1, TokenUsage(7, 3, 10), 100)

            val day1 = store.stats.value.getValue(0)
            assertEquals(2, day1.requests)
            assertEquals(110, day1.promptTokens)
            assertEquals(55, day1.completionTokens)
            assertEquals(165, day1.totalTokens)
            assertEquals(2000, day1.elapsedMs)
            assertEquals(2, day1.todayRequests)
            assertEquals(165, day1.todayTotalTokens)

            // 重新从磁盘加载，累计与当日数据保持一致
            val reloaded = UsageStore(file) { now }.stats.value.getValue(0)
            assertEquals(day1, reloaded)

            // 跨天后：累计保留，当日归零后重新计
            now += 24 * 60 * 60 * 1000L
            store.record(0, TokenUsage(20, 10, 30), 300)
            val day2 = store.stats.value.getValue(0)
            assertEquals(3, day2.requests)
            assertEquals(130, day2.promptTokens)
            assertEquals(65, day2.completionTokens)
            assertEquals(1, day2.todayRequests)
            assertEquals(20, day2.todayPromptTokens)
            assertEquals(10, day2.todayCompletionTokens)
            assertEquals(300, day2.todayElapsedMs)

            // 没在今天调用过的槽位，normalized 会把当日数归零但保留累计
            val slot1Today = store.normalized(now).getValue(1)
            assertEquals(0, slot1Today.todayRequests)
            assertEquals(0, slot1Today.todayTotalTokens)
            assertEquals(7, slot1Today.promptTokens)

            val profile = ApiProfile(priceInputPerMillion = 2.0, priceOutputPerMillion = 8.0)
            assertEquals((130 * 2.0 + 65 * 8.0) / 1_000_000.0, day2.estimatedCost(profile), 1e-12)
            assertEquals((20 * 2.0 + 10 * 8.0) / 1_000_000.0, day2.todayEstimatedCost(profile), 1e-12)

            store.reset(0)
            assertFalse(store.stats.value.containsKey(0))
            assertTrue(store.stats.value.containsKey(1))
            // 清零结果已落盘
            assertFalse(UsageStore(file) { now }.stats.value.containsKey(0))
        } finally {
            file.delete()
            tmp.delete()
        }
    }

    // ---------- 提示词 / 引擎控制 ----------

    @Test
    fun promptBuilder_injectsUserSteeringAndRule15() {
        val system = PromptBuilder.buildSystemPrompt(emptyList())
        assertTrue(system.contains("15."))
        assertTrue(system.contains("用户暂停期间可能追加补充指令"))

        val observation = ScreenObservation(
            width = 1080,
            height = 2400,
            packageName = "com.demo",
            elements = listOf(
                ScreenElement(1, text = "搜索", bounds = IntBounds(0, 0, 100, 100), clickable = true)
            )
        )
        val prompt = PromptBuilder.buildCurrentUserPrompt(
            task = "打开设置",
            observation = observation,
            stepLog = emptyList(),
            userSteering = "别点搜索，先点消息"
        )
        assertTrue(prompt.contains("【用户补充指令（暂停期间追加，优先级高于原计划中的细节）】"))
        assertTrue(prompt.contains("别点搜索，先点消息"))
        assertTrue(prompt.endsWith("请根据最新屏幕决定下一步，只输出一个 JSON 对象。"))
    }

    private data class LlmCall(val messages: List<ApiMessage>)

    private class FakeLlm(
        private val handler: suspend (Int, List<ApiMessage>) -> String
    ) : LlmClient {
        val calls = mutableListOf<LlmCall>()
        override suspend fun complete(settings: AppSettings, messages: List<ApiMessage>): String {
            calls.add(LlmCall(messages.map { it.copy() }))
            return handler(calls.size - 1, messages)
        }
    }

    private class FakeDevice : DeviceController {
        val executed = mutableListOf<AgentAction>()
        var observeHandler: (Int) -> ScreenObservation = { sameObservation() }
        private var observeCount = 0

        override suspend fun pressHomeForPreparation() = Unit
        override suspend fun observe(includeScreenshot: Boolean): ScreenObservation {
            observeCount++
            return observeHandler(observeCount - 1)
        }

        override suspend fun execute(action: AgentAction): ActionResult {
            executed.add(action)
            return ActionResult(true, "已执行 ${action.typeName}")
        }
    }

    private class RecordingListener : EngineListener {
        val phases = mutableListOf<Pair<TaskPhase, String>>()
        val steps = mutableListOf<AgentStep>()

        override fun onPhase(phase: TaskPhase, statusText: String, currentStep: Int, maxSteps: Int) {
            phases.add(phase to statusText)
        }

        override fun onStep(step: AgentStep) {
            steps.add(step)
        }

        override suspend fun requestConfirmation(request: PendingConfirmation): Boolean =
            throw AssertionError("Unexpected confirmation: ${request.actionSummary}")
    }

    companion object {
        private fun testSettings(delay: Long = 0L) = AppSettings(
            apiProfiles = listOf(
                ApiProfile(
                    baseUrl = "https://api.example.com/v1",
                    apiKey = "sk-test",
                    model = "deepseek-flash",
                    visionEnabled = false
                )
            ),
            activeSlot = 0,
            confirmMode = ConfirmMode.AUTO,
            maxSteps = 0,
            stepDelayMs = delay
        )

        private fun sameObservation(): ScreenObservation = ScreenObservation(
            width = 1080,
            height = 2400,
            packageName = "com.demo",
            elements = listOf(
                ScreenElement(1, text = "搜索", bounds = IntBounds(0, 100, 1080, 200), clickable = true),
                ScreenElement(2, text = "消息", bounds = IntBounds(0, 320, 1080, 420), clickable = true)
            )
        )

        private fun act(action: String, args: String) =
            """{"thought":"下一步","action":"$action","args":$args}"""

        private fun finish(message: String) =
            """{"thought":"完成","action":"finish","args":{"message":"$message"}}"""
    }

    @Test
    fun steeringDuringPause_cancelsPendingActionAndReplansWithInstruction() = runTest {
        val prompts = mutableListOf<String>()
        val llm = FakeLlm { index, messages ->
            prompts.add(messages.last { it.role == "user" }.content)
            if (index == 0) act("tap_text", """{"text":"搜索"}""") else finish("已按补充指令完成")
        }
        val device = FakeDevice()
        var consumeCalls = 0
        val control = object : EngineControl {
            override suspend fun awaitResume() = Unit
            override fun consumeSteeringInstruction(): String? {
                consumeCalls++
                // 第 1 次在循环开头（无补充）；第 2 次在已决定动作之后，返回补充指令取消原动作
                return if (consumeCalls == 2) "别点搜索，改成点消息" else null
            }
        }
        val listener = RecordingListener()

        val result = AgentEngine(llm, device, sleeper = {}, control = control).run(
            RunParams("打开应用", testSettings(), pressHomeAtStart = false),
            listener
        )

        assertTrue(result is RunResult.Finished)
        assertEquals("已按补充指令完成", (result as RunResult.Finished).message)
        assertTrue("取消的原动作不应执行", device.executed.isEmpty())
        assertTrue("被取消的动作不应计入步骤", listener.steps.isEmpty())
        assertEquals(2, llm.calls.size)
        assertFalse(prompts[0].contains("别点搜索"))
        assertTrue(prompts[1].contains("【用户补充指令"))
        assertTrue(prompts[1].contains("别点搜索，改成点消息"))
    }

    @Test
    fun pauseBeforeAction_suspendsUntilResumed() = runTest {
        val gate = CompletableDeferred<Unit>()
        var awaitCalls = 0
        val control = object : EngineControl {
            override suspend fun awaitResume() {
                awaitCalls++
                // 第 1 次在循环开头；第 2 次在决定执行动作前，模拟用户暂停后卡在这里
                if (awaitCalls == 2) gate.await()
            }
        }
        val llm = FakeLlm { index, _ ->
            if (index == 0) act("tap_text", """{"text":"搜索"}""") else finish("好了")
        }
        val device = FakeDevice()
        val listener = RecordingListener()
        var result: RunResult? = null
        val job = launch {
            result = AgentEngine(llm, device, sleeper = {}, control = control).run(
                RunParams("点搜索", testSettings(), pressHomeAtStart = false),
                listener
            )
        }

        withTimeout(5_000) {
            while (awaitCalls < 2) yield()
        }
        delay(10)
        assertFalse("暂停时不应继续执行动作", device.executed.isNotEmpty())
        assertFalse(job.isCompleted)

        gate.complete(Unit)
        job.join()
        assertTrue(result is RunResult.Finished)
        assertEquals(1, device.executed.size)
    }

    @Test
    fun stagnation_pausesAfterSixUnchangedScreensAndKeepsWarningOnResume() = runTest {
        val pauseCalls = mutableListOf<Pair<Int, Int>>()
        val control = object : EngineControl {
            override suspend fun awaitResume() = Unit
            override suspend fun pauseForStagnation(streak: Int, stepNo: Int) {
                pauseCalls.add(streak to stepNo)
            }
        }
        val prompts = mutableListOf<String>()
        val llm = FakeLlm { index, messages ->
            prompts.add(messages.last { it.role == "user" }.content)
            if (index < 6) {
                // 使用不同动作，避免触发 v1.7.0 的重复动作拦截，从而专注验证无变化提醒与停滞暂停
                val labels = listOf("搜索", "消息", "主页", "发现")
                act("tap_text", """{"text":"${labels[index % labels.size]}"}""")
            } else {
                finish("已换方法完成")
            }
        }
        val device = FakeDevice()
        val listener = RecordingListener()

        val result = AgentEngine(llm, device, sleeper = {}, control = control).run(
            RunParams("一直点搜索", testSettings(), pressHomeAtStart = false),
            listener
        )

        assertTrue(result is RunResult.Finished)
        assertEquals(listOf(6 to 7), pauseCalls)
        assertEquals(6, device.executed.size)
        assertTrue("连续 3 步未变化时应在提醒中告知模型", prompts.any { it.contains("连续 3 步") && it.contains("界面完全没有变化") })
        assertTrue("暂停恢复后应提示模型换方法", prompts.last().contains("用户已确认继续"))
        assertTrue(prompts.last().contains("连续 6 步界面没有变化"))
        // 不应把这次停滞暂停当成步骤执行
        assertTrue(listener.steps.none { it.actionSummary.contains("暂停") })
    }

    @Test
    fun stagnation_disabledWhenControlTreeEmpty() = runTest {
        val pauseCalls = mutableListOf<Pair<Int, Int>>()
        val control = object : EngineControl {
            override suspend fun awaitResume() = Unit
            override suspend fun pauseForStagnation(streak: Int, stepNo: Int) {
                pauseCalls.add(streak to stepNo)
            }
        }
        val llm = FakeLlm { index, _ ->
            if (index < 8) act("tap", """{"x":300,"y":800}""") else finish("完成")
        }
        val device = FakeDevice().apply {
            // 游戏/画布场景：没有可读控件树
            observeHandler = { ScreenObservation(width = 1080, height = 2400, packageName = "com.game", elements = emptyList()) }
        }
        val listener = RecordingListener()

        val result = AgentEngine(llm, device, sleeper = {}, control = control).run(
            RunParams("操控游戏", testSettings(), pressHomeAtStart = false),
            listener
        )

        assertTrue(result is RunResult.Finished)
        assertTrue("没有控件树时不应触发防打转", pauseCalls.isEmpty())
        assertEquals(8, device.executed.size)
    }
}