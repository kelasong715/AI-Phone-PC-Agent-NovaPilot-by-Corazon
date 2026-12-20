package com.novapilot.agent

import com.novapilot.agent.core.ActionResult
import com.novapilot.agent.core.AgentAction
import com.novapilot.agent.core.AgentEngine
import com.novapilot.agent.core.AgentStep
import com.novapilot.agent.core.ApiException
import com.novapilot.agent.core.ApiMessage
import com.novapilot.agent.core.ApiProfile
import com.novapilot.agent.core.AppSettings
import com.novapilot.agent.core.AssetItem
import com.novapilot.agent.core.AssetKind
import com.novapilot.agent.core.ConfirmMode
import com.novapilot.agent.core.DeviceController
import com.novapilot.agent.core.EngineListener
import com.novapilot.agent.core.LlmClient
import com.novapilot.agent.core.LlmImage
import com.novapilot.agent.core.PendingConfirmation
import com.novapilot.agent.core.RunContext
import com.novapilot.agent.core.RunParams
import com.novapilot.agent.core.RunResult
import com.novapilot.agent.core.ScreenObservation
import com.novapilot.agent.core.TaskPhase
import com.novapilot.agent.core.ToolResult
import com.novapilot.agent.core.WebToolService
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AgentEngineToolsTest {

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

    private class FakeDevice(
        private val screenshot: String? = null
    ) : DeviceController {
        val observedRequests = mutableListOf<Boolean>()
        val executed = mutableListOf<AgentAction>()
        var pressHomeCount = 0

        override suspend fun pressHomeForPreparation() {
            pressHomeCount++
        }

        override suspend fun observe(includeScreenshot: Boolean): ScreenObservation {
            observedRequests.add(includeScreenshot)
            return ScreenObservation(
                width = 1080,
                height = 2400,
                packageName = "com.example.app",
                appLabel = "示例",
                elements = emptyList(),
                screenshotBase64 = if (includeScreenshot) screenshot else null
            )
        }

        override suspend fun execute(action: AgentAction): ActionResult {
            executed.add(action)
            return ActionResult(true, "已执行 ${action.typeName}")
        }
    }

    private class RecordingListener(
        private val confirm: suspend (PendingConfirmation) -> Boolean = {
            throw AssertionError("Unexpected confirmation: ${it.actionSummary}")
        }
    ) : EngineListener {
        val phases = mutableListOf<TaskPhase>()
        val steps = mutableListOf<AgentStep>()
        val notices = mutableListOf<String>()
        val confirmations = mutableListOf<PendingConfirmation>()
        var visionUnsupportedCount = 0

        override fun onPhase(phase: TaskPhase, statusText: String, currentStep: Int, maxSteps: Int) {
            phases.add(phase)
        }

        override fun onStep(step: AgentStep) {
            steps.add(step)
        }

        override fun onNotice(text: String) {
            notices.add(text)
        }

        override fun onVisionUnsupported() {
            visionUnsupportedCount++
        }

        override suspend fun requestConfirmation(request: PendingConfirmation): Boolean {
            confirmations.add(request)
            return confirm(request)
        }
    }

    private class FakeWebTools : WebToolService {
        val searched = mutableListOf<String>()
        val fetched = mutableListOf<String>()
        var searchResult = ToolResult(true, "1. 示例结果\n   链接：https://example.com\n   摘要：摘要内容")
        var fetchResult = ToolResult(true, "网页正文：这是读取到的内容。")

        override suspend fun search(query: String): ToolResult {
            searched.add(query)
            return searchResult
        }

        override suspend fun fetch(url: String): ToolResult {
            fetched.add(url)
            return fetchResult
        }
    }

    private fun settings(
        confirmMode: ConfirmMode = ConfirmMode.SMART,
        vision: Boolean = false,
        maxSteps: Int = 10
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
        stepDelayMs = 0,
        requestTimeoutSec = 30
    )

    private fun finish(message: String) =
        """{"thought":"完成","action":"finish","args":{"message":"$message"}}"""

    private fun act(action: String, args: String, thought: String = "下一步") =
        """{"thought":"$thought","action":"$action","args":$args}"""

    private fun lastUser(call: LlmCall): ApiMessage = call.messages.last { it.role == "user" }

    private fun lastUserPrompt(call: LlmCall): String = lastUser(call).content

    private fun engine(llm: LlmClient, device: FakeDevice = FakeDevice()) =
        AgentEngine(llm = llm, device = device, sleeper = {})

    @Test
    fun thinkAndUseAsset_runLocallyAndFeedResultsIntoNextPrompt() = runTest {
        val asset = AssetItem(
            id = "a1",
            name = "周报模板",
            category = "工作",
            kind = AssetKind.TEXT,
            content = "本周完成：登录模块"
        )
        val replies = listOf(
            act("think", """{"note":"先看模板再回答"}""", "先规划"),
            act("use_asset", """{"name":"@周报模板"}""", "取模板"),
            finish("已参考模板完成")
        )
        val llm = FakeLlm { index, _, _ -> replies[index] }
        val device = FakeDevice()
        val listener = RecordingListener()
        val result = engine(llm, device).run(
            RunParams(
                task = "参考模板总结",
                settings = settings(),
                pressHomeAtStart = false,
                context = RunContext(assets = listOf(asset))
            ),
            listener
        )

        assertTrue(result is RunResult.Finished)
        assertEquals("已参考模板完成", (result as RunResult.Finished).message)
        assertEquals(2, result.steps.size)
        assertEquals("think", result.steps[0].actionType)
        assertTrue(result.steps[0].success)
        assertTrue(result.steps[0].result.contains("已记录思考"))
        assertEquals("use_asset", result.steps[1].actionType)
        assertTrue(result.steps[1].success)
        assertTrue(result.steps[1].result.contains("已读取资源「周报模板」"))
        assertTrue("本地工具不应交给无障碍设备", device.executed.isEmpty())
        assertTrue(listener.confirmations.isEmpty())
        assertEquals(3, llm.calls.size)

        // 系统提示词应带资源库目录
        for (call in llm.calls) {
            val system = call.messages.first()
            assertEquals("system", system.role)
            assertTrue(system.content.contains("【个人资源库目录（共 1 项）】"))
            assertTrue(system.content.contains("「周报模板」· 文本 · 分类：工作"))
        }
        assertFalse(lastUserPrompt(llm.calls[0]).contains("【上一步工具反馈】"))
        assertEquals(0, lastUser(llm.calls[0]).images.size)

        val afterThink = lastUserPrompt(llm.calls[1])
        assertTrue(afterThink.contains("【上一步工具反馈】\n【think 思考记录】\n先看模板再回答"))
        assertFalse(afterThink.contains("连续思考"))

        val afterAsset = lastUserPrompt(llm.calls[2])
        assertTrue(afterAsset.contains("【上一步工具反馈】\n【use_asset：@周报模板】（分类：工作）\n本周完成：登录模块"))
        assertTrue(afterAsset.contains("步骤2："))
    }

    @Test
    fun useAsset_fuzzyMatchesUniqueName() = runTest {
        val assets = listOf(
            AssetItem(id = "1", name = "周报模板", content = "周报正文"),
            AssetItem(id = "2", name = "日报模板", content = "日报正文")
        )
        val replies = listOf(
            act("use_asset", """{"name":"周报"}"""),
            finish("完成")
        )
        val llm = FakeLlm { index, _, _ -> replies[index] }
        val result = engine(llm).run(
            RunParams("任务", settings(), pressHomeAtStart = false, context = RunContext(assets = assets)),
            RecordingListener()
        )
        assertTrue(result is RunResult.Finished)
        assertEquals(1, result.steps.size)
        assertTrue(result.steps[0].success)
        val prompt = lastUserPrompt(llm.calls[1])
        assertTrue(prompt.contains("【use_asset：@周报模板】\n周报正文"))
        assertFalse(prompt.contains("日报正文"))
    }

    @Test
    fun useAsset_reportsAmbiguityAndMissingWithAvailableNames() = runTest {
        val assets = listOf(
            AssetItem(id = "1", name = "周报模板A", content = "A正文"),
            AssetItem(id = "2", name = "周报模板B", content = "B正文")
        )
        val replies = listOf(
            act("use_asset", """{"name":"模板"}"""),
            act("use_asset", """{"name":"不存在的资源"}"""),
            finish("我会先问用户")
        )
        val llm = FakeLlm { index, _, _ -> replies[index] }
        val device = FakeDevice()
        val result = engine(llm, device).run(
            RunParams("任务", settings(), pressHomeAtStart = false, context = RunContext(assets = assets)),
            RecordingListener()
        )
        assertTrue(result is RunResult.Finished)
        assertEquals(2, result.steps.size)
        assertFalse(result.steps[0].success)
        assertTrue(result.steps[0].result.contains("匹配到多项"))
        assertTrue(result.steps[0].result.contains("周报模板A、周报模板B"))
        assertFalse(result.steps[1].success)
        assertTrue(result.steps[1].result.contains("没有找到「不存在的资源」"))

        val afterAmbiguous = lastUserPrompt(llm.calls[1])
        assertTrue(afterAmbiguous.contains("【use_asset 失败】"))
        assertTrue(afterAmbiguous.contains("匹配到多个资源"))
        assertTrue(afterAmbiguous.contains("- 周报模板A（文本）"))
        assertTrue(afterAmbiguous.contains("- 周报模板B（文本）"))

        val afterMissing = lastUserPrompt(llm.calls[2])
        assertTrue(afterMissing.contains("【use_asset 失败】"))
        assertTrue(afterMissing.contains("未找到资源「不存在的资源」"))
        assertTrue(afterMissing.contains("周报模板A、周报模板B"))
        assertTrue(device.executed.isEmpty())
    }

    @Test
    fun webTools_returnResultsToNextPromptAndReportFailures() = runTest {
        val fake = FakeWebTools()
        val replies = listOf(
            act("web_search", """{"query":"安卓 无障碍"}"""),
            act("web_fetch", """{"url":"https://example.com/a"}"""),
            finish("已查完")
        )
        val llm = FakeLlm { index, _, _ -> replies[index] }
        val result = engine(llm).run(
            RunParams(
                "查资料",
                settings(),
                pressHomeAtStart = false,
                context = RunContext(webTools = fake)
            ),
            RecordingListener()
        )
        assertTrue(result is RunResult.Finished)
        assertEquals(listOf("安卓 无障碍"), fake.searched)
        assertEquals(listOf("https://example.com/a"), fake.fetched)
        assertEquals(2, result.steps.size)
        assertTrue(result.steps[0].success)
        assertTrue(result.steps[1].success)
        assertTrue(lastUserPrompt(llm.calls[1]).contains("【web_search 搜索结果】"))
        assertTrue(lastUserPrompt(llm.calls[1]).contains("摘要：摘要内容"))
        assertTrue(lastUserPrompt(llm.calls[2]).contains("【web_fetch 网页正文】"))
        assertTrue(lastUserPrompt(llm.calls[2]).contains("网页正文：这是读取到的内容。"))

        // 失败路径：结果 success=false，失败信息进入下一轮反馈
        val failing = FakeWebTools().apply {
            searchResult = ToolResult(false, "搜索被限流")
            fetchResult = ToolResult(false, "页面 404")
        }
        val failReplies = listOf(
            act("web_search", """{"query":"测试"}"""),
            act("web_fetch", """{"url":"https://example.com/404"}"""),
            finish("失败了")
        )
        val failLlm = FakeLlm { index, _, _ -> failReplies[index] }
        val failResult = engine(failLlm).run(
            RunParams("查资料", settings(), pressHomeAtStart = false, context = RunContext(webTools = failing)),
            RecordingListener()
        )
        assertTrue(failResult is RunResult.Finished)
        assertFalse(failResult.steps[0].success)
        assertTrue(failResult.steps[0].result.contains("搜索被限流"))
        assertFalse(failResult.steps[1].success)
        assertTrue(failResult.steps[1].result.contains("页面 404"))
        assertTrue(lastUserPrompt(failLlm.calls[1]).contains("【web_search 失败】\n搜索被限流"))
        assertTrue(lastUserPrompt(failLlm.calls[2]).contains("【web_fetch 失败】\n页面 404"))
    }

    @Test
    fun webTools_missingOrErrorIsHandledAsToolFailure() = runTest {
        val replies = listOf(
            act("web_search", """{"query":"天气"}"""),
            act("web_fetch", """{"url":"https://example.com"}"""),
            finish("无法联网")
        )
        val llm = FakeLlm { index, _, _ -> replies[index] }
        val result = engine(llm).run(
            RunParams("查天气", settings(), pressHomeAtStart = false, context = RunContext(webTools = null)),
            RecordingListener()
        )
        assertTrue(result is RunResult.Finished)
        assertEquals(2, result.steps.size)
        assertFalse(result.steps[0].success)
        assertTrue(result.steps[0].result.contains("未配置网络工具"))
        assertFalse(result.steps[1].success)
        assertTrue(result.steps[1].result.contains("未配置网络工具"))

        // 网络工具抛异常时也不能让整个任务崩溃
        val throwing = object : WebToolService {
            override suspend fun search(query: String): ToolResult = throw IllegalStateException("网络断开")
            override suspend fun fetch(url: String): ToolResult = throw IllegalStateException("DNS 失败")
        }
        val thrownLlm = FakeLlm { index, _, _ ->
            if (index < 2) replies[index] else finish("网络异常")
        }
        val thrownResult = engine(thrownLlm).run(
            RunParams("查天气", settings(), pressHomeAtStart = false, context = RunContext(webTools = throwing)),
            RecordingListener()
        )
        assertTrue(thrownResult is RunResult.Finished)
        assertFalse(thrownResult.steps[0].success)
        assertTrue(thrownResult.steps[0].result.contains("网络断开"))
        assertFalse(thrownResult.steps[1].success)
        assertTrue(thrownResult.steps[1].result.contains("DNS 失败"))
    }

    @Test
    fun clipboard_readOnlySkipsStrictConfirmAndWriteRequiresConfirm() = runTest {
        val clipboard = "字".repeat(250)
        val written = mutableListOf<String>()
        val replies = listOf(
            act("get_clipboard", """{"max_chars":100}"""),
            act("set_clipboard", """{"text":"写入内容"}"""),
            finish("剪贴板处理完成")
        )
        val llm = FakeLlm { index, _, _ -> replies[index] }
        val listener = RecordingListener(confirm = { true })
        val result = engine(llm).run(
            RunParams(
                task = "处理剪贴板",
                settings = settings(confirmMode = ConfirmMode.STRICT),
                pressHomeAtStart = false,
                context = RunContext(
                    readClipboard = { clipboard },
                    writeClipboard = { text ->
                        written.add(text)
                        true
                    }
                )
            ),
            listener
        )

        assertTrue(result is RunResult.Finished)
        assertEquals(2, result.steps.size)
        assertTrue(result.steps[0].success)
        assertEquals("已读取剪贴板（250 字，返回 100 字）", result.steps[0].result)
        assertTrue(result.steps[1].success)
        assertEquals("已写入剪贴板（4 字）", result.steps[1].result)
        assertEquals(listOf("写入内容"), written)

        // STRICT 模式下只有 set_clipboard 需要确认，get_clipboard 不需要
        assertEquals(1, listener.confirmations.size)
        assertEquals("set_clipboard", listener.confirmations[0].actionType)
        assertTrue(listener.confirmations[0].riskReason.contains("剪贴板"))

        val afterRead = lastUserPrompt(llm.calls[1])
        assertTrue(afterRead.contains("【get_clipboard 剪贴板文字（共 250 字，已返回 100 字）】"))
        assertTrue(afterRead.contains("字".repeat(100)))
        assertFalse(afterRead.contains("字".repeat(101)))
        val afterWrite = lastUserPrompt(llm.calls[2])
        assertTrue(afterWrite.contains("【set_clipboard】已将 4 字写入剪贴板"))
    }

    @Test
    fun clipboard_emptyOrUnsupportedReportsHelpfulFailure() = runTest {
        val replies = listOf(
            act("get_clipboard", """{"max_chars":500}"""),
            act("set_clipboard", """{"text":"无法写入"}"""),
            finish("剪贴板不可用")
        )
        val llm = FakeLlm { index, _, _ -> replies[index] }
        val result = engine(llm).run(
            RunParams(
                "读剪贴板",
                settings(),
                pressHomeAtStart = false,
                context = RunContext(readClipboard = { null }, writeClipboard = { false })
            ),
            RecordingListener()
        )
        assertTrue(result is RunResult.Finished)
        assertFalse(result.steps[0].success)
        assertTrue(result.steps[0].result.contains("剪贴板为空或无权读取"))
        assertFalse(result.steps[1].success)
        assertTrue(result.steps[1].result.contains("写入剪贴板失败"))
        val afterRead = lastUserPrompt(llm.calls[1])
        assertTrue(afterRead.contains("【get_clipboard 失败】"))
        assertTrue(afterRead.contains("Android 10+"))
        assertTrue(afterRead.contains("后台读取剪贴板"))

        // 未注入剪贴板回调时明确提示当前环境不支持
        val noneReplies = listOf(act("get_clipboard", "{}"), finish("结束"))
        val noneLlm = FakeLlm { index, _, _ -> noneReplies[index] }
        val noneResult = engine(noneLlm).run(
            RunParams("读剪贴板", settings(), pressHomeAtStart = false, context = RunContext()),
            RecordingListener()
        )
        assertTrue(noneResult is RunResult.Finished)
        assertFalse(noneResult.steps[0].success)
        assertTrue(noneResult.steps[0].result.contains("当前环境不支持读取剪贴板"))
    }

    @Test
    fun setClipboard_rejectedByUserWritesNothingAndStops() = runTest {
        val written = mutableListOf<String>()
        val llm = FakeLlm { _, _, _ -> act("set_clipboard", """{"text":"不要写入"}""") }
        val listener = RecordingListener(confirm = { false })
        val result = engine(llm).run(
            RunParams(
                "写剪贴板",
                settings(confirmMode = ConfirmMode.STRICT),
                pressHomeAtStart = false,
                context = RunContext(writeClipboard = { written.add(it); true })
            ),
            listener
        )
        assertTrue(result is RunResult.Stopped)
        assertTrue(written.isEmpty())
        assertEquals(1, listener.confirmations.size)
    }

    @Test
    fun viewImage_attachesImageToNextRoundOnly() = runTest {
        val dir = Files.createTempDirectory("nova-view-image").toFile()
        try {
            File(dir, "look.png").writeBytes(
                byteArrayOf(
                    0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
                    0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52
                )
            )
            val replies = listOf(
                act("view_image", """{"path":"look.png"}"""),
                act("think", """{"note":"已看到图片"}"""),
                finish("看图完成")
            )
            val llm = FakeLlm { index, _, _ -> replies[index] }
            val loadedPaths = mutableListOf<String>()
            val result = engine(llm).run(
                RunParams(
                    task = "看看 look.png",
                    settings = settings(),
                    pressHomeAtStart = false,
                    context = RunContext(
                        dataDirectory = dir.absolutePath,
                        imageLoader = { path ->
                            loadedPaths.add(path)
                            LlmImage(base64 = "IMG_B64", mimeType = "image/png", label = "loaded-label")
                        }
                    )
                ),
                RecordingListener()
            )
            assertTrue(result is RunResult.Finished)
            assertEquals(2, result.steps.size)
            assertTrue(result.steps[0].success)
            assertTrue(result.steps[0].result.contains("已读取图片「look.png」"))
            assertEquals(1, loadedPaths.size)
            assertTrue(loadedPaths[0].endsWith("look.png"))

            // 下一轮附带图片和工具反馈
            val round2 = lastUser(llm.calls[1])
            assertTrue(round2.content.contains("【view_image】已找到并附带图片「look.png」"))
            assertEquals(1, round2.images.size)
            assertEquals("IMG_B64", round2.images[0].base64)
            assertEquals("image/png", round2.images[0].mimeType)
            assertEquals("loaded-label", round2.images[0].label)

            // 再下一轮不再重复附带（先消费一次）
            val round3 = lastUser(llm.calls[2])
            assertTrue(round3.images.isEmpty())
            assertTrue(round3.content.contains("【上一步工具反馈】\n【think 思考记录】\n已看到图片"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun viewImage_missingFileReportsSearchedDirectories() = runTest {
        val dir = Files.createTempDirectory("nova-view-missing").toFile()
        try {
            val replies = listOf(
                act("view_image", """{"path":"missing.png"}"""),
                finish("未找到图片")
            )
            val llm = FakeLlm { index, _, _ -> replies[index] }
            val result = engine(llm).run(
                RunParams(
                    task = "看 missing.png",
                    settings = settings(),
                    pressHomeAtStart = false,
                    context = RunContext(dataDirectory = dir.absolutePath)
                ),
                RecordingListener()
            )
            assertTrue(result is RunResult.Finished)
            assertEquals(1, result.steps.size)
            assertFalse(result.steps[0].success)
            assertTrue(result.steps[0].result.contains("没有找到图片「missing.png」"))
            val prompt = lastUserPrompt(llm.calls[1])
            assertTrue(prompt.contains("【view_image 失败】"))
            assertTrue(prompt.contains("没有找到图片「missing.png」"))
            assertTrue(prompt.contains(dir.absolutePath))
            assertTrue(lastUser(llm.calls[1]).images.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun userAttachedImages_areSentWithScreenshotAndCappedAtFour() = runTest {
        val photos = (0 until 5).map { i ->
            LlmImage(base64 = "USER$i", mimeType = "image/png", label = "p$i.png")
        }
        val llm = FakeLlm { _, _, _ -> finish("看到图片了") }
        val device = FakeDevice(screenshot = "SHOT")
        val listener = RecordingListener()
        val result = engine(llm, device).run(
            RunParams(
                task = "看看这些图片",
                settings = settings(vision = true),
                pressHomeAtStart = false,
                taskImages = photos
            ),
            listener
        )
        assertTrue(result is RunResult.Finished)
        assertEquals(listOf(true), device.observedRequests)
        assertEquals(1, llm.calls.size)
        val user = lastUser(llm.calls[0])
        assertEquals("SHOT", user.imageBase64)
        assertEquals(4, user.images.size)
        assertEquals(listOf("USER0", "USER1", "USER2", "USER3"), user.images.map { it.base64 })
        assertEquals(listOf("image/png", "image/png", "image/png", "image/png"), user.images.map { it.mimeType })
        assertTrue(listener.notices.isEmpty())
        assertEquals(0, listener.visionUnsupportedCount)
    }

    @Test
    fun userAttachedImages_failClearlyWhenModelRejectsImagesWithoutDisablingVision() = runTest {
        val llm = FakeLlm { _, _, _ ->
            throw ApiException(
                statusCode = 422,
                providerMessage = "image input is not supported by this model",
                retryable = false
            )
        }
        val device = FakeDevice(screenshot = null)
        val listener = RecordingListener()
        val result = engine(llm, device).run(
            RunParams(
                task = "看这张图",
                settings = settings(vision = true),
                pressHomeAtStart = false,
                taskImages = listOf(LlmImage("QUJD", "image/jpeg", "a.jpg"))
            ),
            listener
        )
        assertTrue(result is RunResult.Failed)
        val message = (result as RunResult.Failed).message
        assertTrue(message.contains("不会静默忽略图片"))
        assertTrue(message.contains("支持视觉的模型"))
        assertTrue(result.steps.isEmpty())
        assertEquals(1, llm.calls.size)
        assertTrue("用户附图不支持时不应触发自动关闭视觉回调", listener.visionUnsupportedCount == 0)
        assertTrue(listener.notices.isEmpty())
        assertTrue(listener.confirmations.isEmpty())
        assertTrue(device.executed.isEmpty())
    }

    @Test
    fun consecutiveThink_warnsAfterThreeWithoutAction() = runTest {
        val replies = listOf(
            act("think", """{"note":"第一步思考"}"""),
            act("think", """{"note":"第二步思考"}"""),
            act("think", """{"note":"第三步思考"}"""),
            finish("想清楚了")
        )
        val llm = FakeLlm { index, _, _ -> replies[index] }
        val result = engine(llm).run(
            RunParams("复杂任务", settings(), pressHomeAtStart = false),
            RecordingListener()
        )
        assertTrue(result is RunResult.Finished)
        assertEquals(3, result.steps.size)
        assertFalse(lastUserPrompt(llm.calls[1]).contains("连续思考"))
        assertFalse(lastUserPrompt(llm.calls[2]).contains("连续思考"))
        val afterThird = lastUserPrompt(llm.calls[3])
        assertTrue(afterThird.contains("【提醒】你已经连续思考 3 次没有执行动作"))
        assertTrue(afterThird.contains("不要继续空想"))
    }
}