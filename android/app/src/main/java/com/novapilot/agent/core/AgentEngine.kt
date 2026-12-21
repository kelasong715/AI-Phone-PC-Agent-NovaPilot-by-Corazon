package com.novapilot.agent.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

interface DeviceController {
    /** 任务开始时回到桌面，避免模型观察 NovaPilot 自身界面。 */
    suspend fun pressHomeForPreparation()

    suspend fun observe(includeScreenshot: Boolean): ScreenObservation

    suspend fun execute(action: AgentAction): ActionResult
}

interface EngineListener {
    fun onPhase(phase: TaskPhase, statusText: String, currentStep: Int, maxSteps: Int)
    fun onStep(step: AgentStep)
    fun onNotice(text: String) {}
    /** 模型明确不支持图片输入时回调，宿主可据此持久化关闭视觉模式，避免每次任务都重复失败一次。 */
    fun onVisionUnsupported() {}
    /** 每次模型请求完成后回调本次 Token 用量与耗时（没有 usage 字段时可能为零）。 */
    fun onUsage(usage: TokenUsage, latencyMs: Long) {}
    suspend fun requestConfirmation(request: PendingConfirmation): Boolean
}

/**
 * 宿主提供给引擎的运行控制：暂停/继续、暂停期间追加指令，以及检测到原地打转时自动暂停等待用户决定。
 * 所有方法都有默认空实现，旧宿主和单元测试无需改动。
 */
interface EngineControl {
    /** 如果任务处于暂停状态，在这里挂起，直到用户点击继续或停止。 */
    suspend fun awaitResume() {}

    /** 界面连续多步没有变化时调用：宿主应进入暂停状态并等待用户确认是否继续。 */
    suspend fun pauseForStagnation(streak: Int, stepNo: Int) {}

    /** 取出用户在暂停期间追加的指令文本（取走即清空）；没有时返回 null。 */
    fun consumeSteeringInstruction(): String? = null
}

/**
 * 纯 Kotlin 的 ReAct 执行循环：观察 → 决策 → 安全确认 → 执行（界面动作或本地工具）→ 再观察。
 * 不依赖 Android API，便于用本地 JVM 单元测试做完整回归。
 */
class AgentEngine(
    private val llm: LlmClient,
    private val device: DeviceController,
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
    private val maxRetries: Int = 2,
    private val maxParseRetries: Int = 2,
    private val heartbeatIntervalMs: Long = DEFAULT_HEARTBEAT_INTERVAL_MS,
    private val control: EngineControl? = null
) {
    private data class ToolExecution(
        val result: ActionResult,
        val feedback: String,
        val displayMessage: String
    )

    suspend fun run(params: RunParams, listener: EngineListener): RunResult {
        val settings = params.settings.sanitized()
        val limit = settings.maxSteps
        val context = params.context
        val taskImages = params.taskImages.filter { it.base64.isNotBlank() }.take(ImageSupport.MAX_IMAGES_PER_MESSAGE)
        val pendingToolImages = ArrayList<LlmImage>()
        val steps = ArrayList<AgentStep>()
        val stepLog = ArrayDeque<String>()

        var currentStep = 0
        var visionBlocked = false
        var parseRetriesUsed = 0
        var correction: String? = null
        var warning: String? = null
        var policyWarning: String? = null
        var toolFeedback: String? = null
        var consecutiveThink = 0
        val steeringNotes = ArrayList<String>()
        var stagnationWarning: String? = null
        var lastUiFingerprint: String? = null
        var lastActionExpectedScreenChange = false
        var lastScreenUnchanged = false
        var lastActionFailed = false
        var noProgressStreak = 0
        val loopGuard = DecisionLoopGuard()

        listener.onPhase(TaskPhase.PREPARING, "已收到指令，正在准备手机屏幕（还没开始思考）…", 1, limit)
        if (params.pressHomeAtStart) {
            try {
                device.pressHomeForPreparation()
            } catch (e: CancellationException) {
                throw e
            } catch (e: DeviceUnavailableException) {
                return RunResult.Failed(e.message ?: "无障碍服务不可用", steps.toList())
            } catch (e: Throwable) {
                return RunResult.Failed("无法回到桌面：${e.message ?: e.javaClass.simpleName}", steps.toList())
            }
            sleeper(PREPARE_DELAY_MS)
        }

        while (limit <= 0 || currentStep < limit) {
            currentCoroutineContext().ensureActive()
            control?.awaitResume()
            control?.consumeSteeringInstruction()?.trim()?.takeIf { it.isNotEmpty() }?.let { steering ->
                steeringNotes.add(steering.take(800))
                warning = null
            }
            val stepNo = currentStep + 1
            listener.onPhase(TaskPhase.PREPARING, "正在读取屏幕（还没开始思考）…", stepNo, limit)

            var observation = try {
                device.observe(settings.visionEnabled && !visionBlocked)
            } catch (e: CancellationException) {
                throw e
            } catch (e: DeviceUnavailableException) {
                return RunResult.Failed(e.message ?: "无障碍服务不可用", steps.toList())
            } catch (e: Throwable) {
                return RunResult.Failed("读取屏幕失败：${e.message ?: e.javaClass.simpleName}", steps.toList())
            }

            // 2.5) 界面变化检测：控件树 + 截图哈希（游戏/画布也能识别画面变化）；连续无变化提醒/暂停仅在宿主提供控制时启用
            val fingerprint = DecisionPolicy.uiFingerprint(observation)
            if (fingerprint == null) {
                lastUiFingerprint = null
                lastScreenUnchanged = false
                if (control != null) {
                    noProgressStreak = 0
                    stagnationWarning = null
                }
            } else {
                val previous = lastUiFingerprint
                if (previous != null && lastActionExpectedScreenChange) {
                    lastActionExpectedScreenChange = false
                    val unchanged = fingerprint == previous
                    lastScreenUnchanged = unchanged
                    if (control != null) {
                        if (unchanged) {
                            noProgressStreak++
                        } else {
                            noProgressStreak = 0
                            stagnationWarning = null
                        }
                    }
                }
                lastUiFingerprint = fingerprint
                if (control != null) {
                    if (noProgressStreak >= STAGNATION_WARN_THRESHOLD) {
                        stagnationWarning =
                            "连续 $noProgressStreak 步操作后界面完全没有变化，可能操作未生效或页面已卡住。" +
                                "不要继续重复同样的点击/滑动，请更换坐标、改用 tap_text、滚动、返回上一页或 ask_user；" +
                                "如果确实在等待加载，可以 wait 一次。"
                    }
                    if (noProgressStreak >= STAGNATION_PAUSE_THRESHOLD) {
                        val streakBeforePause = noProgressStreak
                        listener.onPhase(
                            TaskPhase.PAUSED,
                            "连续 $streakBeforePause 步界面没有变化，已暂停，等待你确认是否继续…",
                            stepNo,
                            limit
                        )
                        control.pauseForStagnation(streakBeforePause, stepNo)
                        control.awaitResume()
                        control.consumeSteeringInstruction()?.trim()?.takeIf { it.isNotEmpty() }?.let { steering ->
                            steeringNotes.add(steering.take(800))
                        }
                        noProgressStreak = 0
                        lastActionExpectedScreenChange = false
                        lastScreenUnchanged = false
                        stagnationWarning = "用户已确认继续。此前连续 $streakBeforePause 步界面没有变化，" +
                            "请立刻换一种做法，不要重复刚才的操作。"
                    }
                }
            }

            // 上一轮工具查看的图片只附带一次；本轮内网络重试、视觉降级、格式纠正重试都复用同一批图片
            val roundToolImages = pendingToolImages.toList()
            pendingToolImages.clear()
            val roundFeedback = toolFeedback
            toolFeedback = null
            val combinedWarning = listOfNotNull(warning, stagnationWarning, policyWarning)
                .filter { it.isNotBlank() }
                .joinToString("\n")
                .takeIf { it.isNotBlank() }
            policyWarning = null

            // 1) 请求模型并解析动作；格式纠正重试复用同一份屏幕观察与截图，不重新截屏
            var decision: AgentDecision? = null
            while (decision == null) {
                var rawResponse: String? = null
                while (rawResponse == null) {
                    currentCoroutineContext().ensureActive()
                    val image = observation.screenshotBase64?.takeIf {
                        settings.visionEnabled && !visionBlocked && it.isNotBlank()
                    }
                    val userImages = (taskImages + roundToolImages)
                        .filter { it.base64.isNotBlank() }
                        .take(ImageSupport.MAX_IMAGES_PER_MESSAGE)
                    val prompt = PromptBuilder.buildCurrentUserPrompt(
                        task = params.task,
                        observation = observation,
                        stepLog = stepLog.toList(),
                        correction = correction,
                        warning = combinedWarning,
                        feedback = roundFeedback,
                        userSteering = steeringNotes.joinToString("\n").takeIf { it.isNotBlank() },
                        liveMode = params.liveMode
                    )
                    val messages = PromptBuilder.buildApiMessages(
                        history = params.history,
                        currentPrompt = prompt,
                        imageBase64 = image,
                        images = userImages,
                        assets = context.assets,
                        liveMode = params.liveMode,
                        liveProactiveAnnotate = params.liveProactiveAnnotate
                    )
                    try {
                        // 到这里屏幕观察与提示词已准备好，真正向大模型发出请求：从“准备中”切到“思考中”
                        listener.onPhase(TaskPhase.THINKING, "大模型思考中…", stepNo, limit)
                        rawResponse = callModelWithRetry(settings, messages, listener, stepNo, limit, params.liveMode)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: ApiException) {
                        val imageRejected = !image.isNullOrBlank() || userImages.isNotEmpty()
                        if (imageRejected && e.isLikelyVisionUnsupported()) {
                            if (userImages.isNotEmpty()) {
                                // 用户附图不能被静默丢弃：明确报错并提示切换支持视觉的模型
                                return RunResult.Failed(
                                    "当前接口或模型不支持图片输入（${e.friendlyMessage()}）。" +
                                        "你本轮发送了用户附图，系统不会静默忽略图片；请切换到支持视觉的模型" +
                                        "（例如 qwen-vl-max、gpt-4o、glm-4v-plus、gemini-2.5-pro 等），或移除图片后重试。",
                                    steps.toList()
                                )
                            }
                            if (!image.isNullOrBlank() && !visionBlocked) {
                                visionBlocked = true
                                listener.onVisionUnsupported()
                                listener.onNotice("当前模型不支持图片输入，已自动切换为纯控件树模式，并已在设置中关闭视觉模式。")
                                listener.onPhase(TaskPhase.PREPARING, "切换为纯控件模式，重新读取屏幕…", stepNo, limit)
                                observation = try {
                                    device.observe(false)
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (t: Throwable) {
                                    return RunResult.Failed(
                                        "切换为纯控件模式后读取屏幕失败：${t.message ?: t.javaClass.simpleName}",
                                        steps.toList()
                                    )
                                }
                                lastUiFingerprint = null
                                lastActionExpectedScreenChange = false
                                lastScreenUnchanged = false
                                continue
                            }
                        }
                        return RunResult.Failed(e.friendlyMessage(), steps.toList())
                    } catch (e: Throwable) {
                        return RunResult.Failed(
                            "调用模型时出现异常：${e.message ?: e.javaClass.simpleName}",
                            steps.toList()
                        )
                    }
                }

                val outcome = DecisionParser.parse(rawResponse)
                if (!outcome.isSuccess) {
                    parseRetriesUsed++
                    correction = outcome.error ?: "输出格式不正确"
                    if (parseRetriesUsed > maxParseRetries) {
                        return RunResult.Failed(
                            "模型连续 $parseRetriesUsed 次返回了无法解析的内容（${correction.take(120)}）。" +
                                "请确认所选模型支持指令遵循，或在设置中更换模型后重试。",
                            steps.toList()
                        )
                    }
                    listener.onPhase(
                        TaskPhase.THINKING,
                        "模型输出格式异常，正在复用当前画面重试（$parseRetriesUsed/$maxParseRetries）…",
                        stepNo,
                        limit
                    )
                    continue
                }
                parseRetriesUsed = 0
                correction = null
                decision = outcome.decision
            }

            val resolvedDecision: AgentDecision = decision
            when (resolvedDecision) {
                is AgentDecision.Finish -> {
                    val message = resolvedDecision.message.trim().ifBlank { "任务已完成。" }
                    return RunResult.Finished(message, steps.toList())
                }

                is AgentDecision.AskUser -> {
                    return RunResult.AskUser(resolvedDecision.question.trim(), steps.toList())
                }

                is AgentDecision.Act -> {
                    var action = resolvedDecision.action
                    val thought = resolvedDecision.thought.trim().take(160)
                    var snapNote: String? = null
                    var summary = action.summary()

                    // 2.8) 暂停检查：若模型思考期间用户暂停，先等待继续；暂停期间收到补充指令则取消原动作重新决策
                    control?.awaitResume()
                    val steeringBeforeAction = control?.consumeSteeringInstruction()?.trim()?.takeIf { it.isNotEmpty() }
                    if (steeringBeforeAction != null) {
                        steeringNotes.add(steeringBeforeAction.take(800))
                        val cancelNote = "步骤$stepNo：暂停期间收到用户补充指令，已取消原定操作「$summary」并重新规划。"
                        stepLog.addLast(cancelNote)
                        while (stepLog.size > MAX_STEP_LOG) stepLog.removeFirst()
                        warning = "用户在你暂停期间补充了指令，原定操作「$summary」已取消，请按补充指令重新决策。"
                        lastUiFingerprint = null
                        lastActionExpectedScreenChange = false
                        lastScreenUnchanged = false
                        continue
                    }

                    // 2.9) 决策优化：点击靠近控件边缘时校准到中心，并在真正执行前检查重复动作保护
                    if (action.isDeviceAction()) {
                        val optimization = DecisionPolicy.optimizeClick(action, observation)
                        if (optimization.adjusted) {
                            action = optimization.action
                            snapNote = optimization.note
                            summary = action.summary()
                        }
                        val guard = loopGuard.inspect(action, lastActionFailed || lastScreenUnchanged)
                        if (guard.blocked) {
                            val guardFeedback = guard.feedback ?: "同一个动作连续无效，已阻止重复执行。"
                            val blockedStep = AgentStep(
                                index = stepNo,
                                thought = thought,
                                actionType = "decision_guard",
                                actionSummary = "阻止重复动作：$summary",
                                result = guardFeedback,
                                success = false,
                                risky = false
                            )
                            steps.add(blockedStep)
                            listener.onStep(blockedStep)
                            val compactGuard = guardFeedback.replace(Regex("\\s+"), " ").take(220)
                            stepLog.addLast(
                                buildString {
                                    append("步骤").append(stepNo).append("：")
                                    if (thought.isNotBlank()) append(thought.take(70)).append(" → ")
                                    append(summary).append(" ⇒ 被程序阻止：").append(compactGuard)
                                }
                            )
                            while (stepLog.size > MAX_STEP_LOG) stepLog.removeFirst()
                            policyWarning = guardFeedback
                            lastActionFailed = true
                            lastScreenUnchanged = false
                            lastActionExpectedScreenChange = false
                            currentStep = stepNo
                            if (limit > 0 && currentStep >= limit) break
                            continue
                        }
                        policyWarning = guard.warning
                    }
                    listener.onPhase(TaskPhase.ACTING, "准备执行：$summary", stepNo, limit)

                    // 3) 安全确认策略
                    val safety = SafetyPolicy.decide(action, observation, settings.confirmMode)
                    if (safety.requireConfirmation) {
                        val pending = PendingConfirmation(
                            stepIndex = stepNo,
                            actionType = action.typeName,
                            actionSummary = summary,
                            riskReason = safety.reason ?: "此操作需要你的确认。"
                        )
                        listener.onPhase(TaskPhase.WAITING_CONFIRM, "等待你的确认：$summary", stepNo, limit)
                        val approved = try {
                            listener.requestConfirmation(pending)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            false
                        }
                        if (!approved) {
                            val rejected = AgentStep(
                                index = stepNo,
                                thought = thought,
                                actionType = action.typeName,
                                actionSummary = summary,
                                result = "你拒绝了这次操作，未执行。",
                                success = false,
                                risky = true
                            )
                            steps.add(rejected)
                            listener.onStep(rejected)
                            return RunResult.Stopped("你已拒绝这次操作，任务已停止。", steps.toList())
                        }
                    }

                    // 4) 执行动作：本地工具由引擎直接完成，其余交给无障碍设备
                    control?.awaitResume()
                    val steeringAfterConfirm = control?.consumeSteeringInstruction()?.trim()?.takeIf { it.isNotEmpty() }
                    if (steeringAfterConfirm != null) {
                        steeringNotes.add(steeringAfterConfirm.take(800))
                        stepLog.addLast("步骤$stepNo：暂停期间收到用户补充指令，已取消已确认的原操作「$summary」并重新规划。")
                        while (stepLog.size > MAX_STEP_LOG) stepLog.removeFirst()
                        warning = "用户在你暂停期间补充了指令，原定操作「$summary」已取消，请按补充指令重新决策。"
                        lastUiFingerprint = null
                        lastActionExpectedScreenChange = false
                        lastScreenUnchanged = false
                        continue
                    }
                    listener.onPhase(TaskPhase.ACTING, "正在执行：$summary", stepNo, limit)
                    var feedbackForNext: String? = null
                    val result = try {
                        when {
                            action is AgentAction.Wait -> {
                                consecutiveThink = 0
                                executeWait(action)
                            }

                            action.isLocalTool() -> {
                                if (action is AgentAction.Think) consecutiveThink++ else consecutiveThink = 0
                                val execution = executeLocalTool(
                                    action = action,
                                    context = context,
                                    pendingImages = pendingToolImages,
                                    imageCountSoFar = taskImages.size,
                                    consecutiveThink = consecutiveThink
                                )
                                feedbackForNext = execution.feedback.take(MAX_TOOL_FEEDBACK_CHARS)
                                ActionResult(execution.result.success, execution.displayMessage)
                            }

                            else -> {
                                consecutiveThink = 0
                                device.execute(action)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: DeviceUnavailableException) {
                        return RunResult.Failed(e.message ?: "无障碍服务已断开", steps.toList())
                    } catch (e: Throwable) {
                        ActionResult(false, "执行异常：${e.message ?: e.javaClass.simpleName}")
                    }

                    val resultText = result.message.trim()
                        .ifBlank { if (result.success) "执行成功" else "执行失败" }
                        .take(600)
                    val step = AgentStep(
                        index = stepNo,
                        thought = thought,
                        actionType = action.typeName,
                        actionSummary = summary,
                        result = resultText,
                        success = result.success,
                        risky = safety.requireConfirmation
                    )
                    steps.add(step)
                    listener.onStep(step)

                    val compactResult = resultText.replace(Regex("\\s+"), " ").take(220)
                    val logLine = buildString {
                        append("步骤").append(stepNo).append("：")
                        if (thought.isNotBlank()) append(thought.take(70)).append(" → ")
                        append(summary).append(" ⇒ ")
                        append(if (result.success) "成功" else "失败").append("：").append(compactResult)
                    }
                    stepLog.addLast(logLine)
                    while (stepLog.size > MAX_STEP_LOG) stepLog.removeFirst()

                    val deviceAction = action.isDeviceAction()
                    if (deviceAction) loopGuard.record(action)

                    if (result.success) {
                        warning = null
                    }
                    if (!action.isLocalTool()) {
                        feedbackForNext = if (result.success) {
                            when {
                                !snapNote.isNullOrBlank() ->
                                    "决策优化：$snapNote。请在下一步核对这次点击是否点中了目标控件。"
                                action is AgentAction.Tap && resultText.contains("落点") ->
                                    "上一步点击反馈：$resultText。请核对命中的控件是否就是目标；如果不是，立刻用 press_back 纠正，" +
                                        "并改用 tap_text 或控件中心坐标。"
                                else -> feedbackForNext
                            }
                        } else {
                            val noteSuffix = if (!snapNote.isNullOrBlank()) "（$snapNote）" else ""
                            "上一步「$summary」执行失败：$resultText$noteSuffix。请先分析原因（坐标是否正确、是否需要滚动、" +
                                "控件是否禁用、是否该改用 tap_text 或其它动作），换一种方式重试，不要原样重复。"
                        }
                    }
                    // 工具反馈或点击/失败反馈交给下一轮；普通界面动作只回到屏幕观察
                    toolFeedback = feedbackForNext
                    // 供下一步判断「操作后界面是否发生变化」；wait 与本地工具不参与防打转比较
                    lastActionFailed = !result.success
                    lastScreenUnchanged = false
                    lastActionExpectedScreenChange = deviceAction

                    currentStep = stepNo
                    // limit <= 0 表示无上限：不主动停下，直到任务完成、向用户提问或用户点击停止
                    if (limit > 0 && currentStep >= limit) break
                    listener.onPhase(TaskPhase.PREPARING, "查看界面变化（还没开始思考）…", currentStep + 1, limit)
                    settleAfterAction(
                        action = action,
                        liveMode = params.liveMode,
                        stepDelayMs = settings.stepDelayMs,
                        beforeFingerprint = DecisionPolicy.uiFingerprint(observation.copy(screenshotBase64 = null)),
                        beforeElementsCount = observation.elements.size
                    )
                }
            }
        }

        return RunResult.Failed(
            "已达到最大执行步数（$limit），任务已自动停止。你可以继续发送消息让它接着完成。",
            steps.toList()
        )
    }

    /**
     * 动作执行后的停顿：
     * - 普通任务沿用按动作自适应的固定停顿；
     * - 实时任务使用 [LiveStepOptimizer.settlePlan]：极短起始等待后每 55ms 盯控件树，
     *   发现界面变化并留 45ms 尾停顿就立刻进入下一轮，不盲等长加载；
     *   游戏/画布等无控件树时只做起始短等待，避免无意义轮询。
     */
    private suspend fun settleAfterAction(
        action: AgentAction,
        liveMode: Boolean,
        stepDelayMs: Long,
        beforeFingerprint: String?,
        beforeElementsCount: Int
    ) {
        if (!liveMode) {
            val settleMs = DecisionPolicy.settleDelayMs(action, stepDelayMs)
            if (settleMs > 0) sleeper(settleMs)
            return
        }
        val plan = LiveStepOptimizer.settlePlan(action, stepDelayMs)
        if (plan.baseDelayMs > 0) sleeper(plan.baseDelayMs)
        if (!plan.shouldPoll || beforeFingerprint == null || beforeElementsCount == 0) return
        var waited = plan.baseDelayMs
        while (waited < plan.maxWaitMs) {
            currentCoroutineContext().ensureActive()
            sleeper(plan.pollIntervalMs)
            waited += plan.pollIntervalMs
            val peek = try {
                device.observe(false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: DeviceUnavailableException) {
                throw e
            } catch (_: Throwable) {
                return
            }
            val nextFingerprint = DecisionPolicy.uiFingerprint(peek) ?: continue
            if (nextFingerprint != beforeFingerprint) {
                if (plan.settleTailMs > 0) sleeper(plan.settleTailMs)
                return
            }
        }
    }

    /** 执行 wait：固定等待或条件等待（界面出现指定文字/应用即继续，超时失败）。 */
    private suspend fun executeWait(action: AgentAction.Wait): ActionResult {
        if (!action.isConditional) {
            val ms = action.ms.coerceIn(100L, 15000L)
            sleeper(ms)
            return ActionResult(true, "已等待 $ms 毫秒")
        }

        val timeout = action.timeoutMs.coerceIn(200L, 15000L)
        val poll = action.pollMs.coerceIn(100L, 1500L)
        val targetText = action.untilText?.trim()?.takeIf { it.isNotEmpty() }
        val targetApp = action.untilApp?.trim()?.takeIf { it.isNotEmpty() }
        var waited = 0L
        var lastReadError: String? = null
        while (true) {
            currentCoroutineContext().ensureActive()
            try {
                val current = device.observe(false)
                val matchedText = targetText != null && waitTextMatched(current, targetText)
                val matchedApp = targetApp != null && waitAppMatched(current, targetApp)
                if (matchedText || matchedApp) {
                    val what = buildList {
                        if (matchedText) add("文字「${targetText!!.take(40)}」")
                        if (matchedApp) add("应用「${targetApp!!.take(40)}」")
                    }.joinToString(" 和 ")
                    return ActionResult(true, "等待成功：已检测到$what（等待 ${waited}ms）")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: DeviceUnavailableException) {
                throw e
            } catch (e: Throwable) {
                lastReadError = e.message ?: e.javaClass.simpleName
            }
            if (waited >= timeout) {
                val desc = buildList {
                    targetText?.let { add("文字「${it.take(40)}」") }
                    targetApp?.let { add("应用「${it.take(40)}」") }
                }.joinToString(" 或 ")
                val errorNote = lastReadError?.let { "；最近一次读屏错误：$it" }.orEmpty()
                return ActionResult(
                    false,
                    "等待超时：${timeout}ms 内未检测到$desc$errorNote。请先观察当前界面，不要原样重复等待。"
                )
            }
            val sleepMs = poll.coerceAtMost(timeout - waited)
            sleeper(sleepMs)
            waited += sleepMs
        }
    }

    private fun waitTextMatched(observation: ScreenObservation, query: String): Boolean {
        if (query.isBlank()) return false
        if (observation.appLabel.contains(query, ignoreCase = true)) return true
        return observation.elements.any { el ->
            el.text?.contains(query, ignoreCase = true) == true ||
                el.description?.contains(query, ignoreCase = true) == true ||
                el.hint?.contains(query, ignoreCase = true) == true
        }
    }

    private fun waitAppMatched(observation: ScreenObservation, query: String): Boolean {
        if (query.isBlank()) return false
        return observation.appLabel.contains(query, ignoreCase = true) ||
            observation.packageName.contains(query, ignoreCase = true)
    }

    private suspend fun executeLocalTool(
        action: AgentAction,
        context: RunContext,
        pendingImages: MutableList<LlmImage>,
        imageCountSoFar: Int,
        consecutiveThink: Int
    ): ToolExecution {
        fun ok(display: String, feedback: String) =
            ToolExecution(ActionResult(true, display), feedback, display)
        fun failed(display: String, feedback: String = display) =
            ToolExecution(ActionResult(false, display), "【${action.typeName} 失败】\n$feedback", display)

        return when (action) {
            is AgentAction.Think -> {
                val note = action.note.trim().take(1500)
                val urge = if (consecutiveThink >= 3) {
                    "\n\n【提醒】你已经连续思考 $consecutiveThink 次没有执行动作。不要继续空想，请立即调用一个实际动作（如 tap_text、web_search、use_asset、open_url 等）或 finish。"
                } else {
                    ""
                }
                ok(
                    "已记录思考（${note.length} 字）",
                    "【think 思考记录】\n$note$urge"
                )
            }

            is AgentAction.WebSearch -> {
                val web = context.webTools
                    ?: return failed("联网搜索不可用（未配置网络工具）")
                val tr = runCatching { web.search(action.query) }.getOrElse {
                    ToolResult(false, it.message ?: it.javaClass.simpleName)
                }
                if (tr.success) {
                    ok("联网搜索完成", "【web_search 搜索结果】\n${tr.content.take(MAX_TOOL_FEEDBACK_CHARS)}")
                } else {
                    failed("联网搜索失败：${tr.content.take(220)}", tr.content)
                }
            }

            is AgentAction.WebFetch -> {
                val web = context.webTools
                    ?: return failed("网页读取不可用（未配置网络工具）")
                val tr = runCatching { web.fetch(action.url) }.getOrElse {
                    ToolResult(false, it.message ?: it.javaClass.simpleName)
                }
                if (tr.success) {
                    ok("已读取网页正文（${tr.content.length} 字）", "【web_fetch 网页正文】\n${tr.content.take(MAX_TOOL_FEEDBACK_CHARS)}")
                } else {
                    failed("读取网页失败：${tr.content.take(220)}", tr.content)
                }
            }

            is AgentAction.UseAsset -> {
                val query = action.name.trim().removePrefix("@").trim()
                val assets = context.assets
                val exact = assets.filter {
                    it.id.equals(query, ignoreCase = true) || it.name.equals(query, ignoreCase = true)
                }
                val fuzzy = if (exact.isEmpty() && query.length >= 2) {
                    assets.filter { it.name.contains(query, ignoreCase = true) || query.contains(it.name, ignoreCase = true) }
                } else emptyList()
                val candidates = exact.ifEmpty { fuzzy }
                val asset = when {
                    candidates.size == 1 -> candidates.first()
                    candidates.size > 1 -> {
                        return failed(
                            "资源名称「$query」匹配到多项：${candidates.take(8).joinToString("、") { it.name }}。请写完整名称。",
                            "匹配到多个资源，无法确定要读取哪一个：\n" + candidates.take(20).joinToString("\n") {
                                "- ${it.name}（${it.kind.label}）"
                            }
                        )
                    }
                    else -> {
                        val names = assets.take(20).joinToString("、") { it.name }.ifBlank { "（资源库为空）" }
                        return failed(
                            "资源库中没有找到「$query」。",
                            "未找到资源「$query」。当前资源库可用资源：$names。也可以请用户先在「资源库」页面添加。"
                        )
                    }
                }
                if (asset.kind == AssetKind.TEXT) {
                    val body = asset.content.trim().take(6000)
                    val feedback = buildString {
                        append("【use_asset：@").append(asset.name).append("】")
                        if (asset.category.isNotBlank()) append("（分类：").append(asset.category).append("）")
                        append("\n").append(body)
                        if (asset.content.trim().length > 6000) append("\n…（内容较长已截断）")
                    }
                    return ok("已读取资源「${asset.name}」（${asset.content.length} 字）", feedback)
                }
                if (asset.imagePath.isBlank() || !File(asset.imagePath).isFile) {
                    return failed("图片资源「${asset.name}」的文件不存在或已被移动。")
                }
                attachImage(
                    file = File(asset.imagePath),
                    context = context,
                    pendingImages = pendingImages,
                    imageCountSoFar = imageCountSoFar,
                    label = asset.name,
                    kindLabel = "use_asset"
                ) { attached ->
                    if (attached) {
                        val note = asset.content.trim().take(300)
                        ok(
                            "已读取图片资源「${asset.name}」，图片将在下一轮附带",
                            "【use_asset：@${asset.name}】图片已加入下一轮消息，你将在下一轮看到该图片。" +
                                if (note.isNotEmpty()) "资源说明：$note" else ""
                        )
                    } else {
                        failed("图片资源「${asset.name}」无法读取或本轮附图已达上限。")
                    }
                }
            }

            is AgentAction.ViewImage -> {
                val file = ImageReferenceResolver.tryResolveImagePath(
                    reference = action.path,
                    dataDirectory = context.dataDirectory,
                    extraDirectories = context.extraImageDirectories,
                    assets = context.assets
                )
                if (file == null) {
                    val dirs = buildList {
                        context.dataDirectory?.let { add(File(it).absolutePath + "\\attachments、assets") }
                        addAll(context.extraImageDirectories.filter { it.isNotBlank() })
                    }.joinToString("；").ifBlank { "应用私有目录" }
                    return failed(
                        "没有找到图片「${action.path}」。",
                        "没有找到图片「${action.path}」。可在应用私有目录、资源库图片与以下目录中按文件名查找：$dirs。" +
                            "如果图片在相册中，请让用户直接在对话里选择图片发送。"
                    )
                }
                attachImage(
                    file = file,
                    context = context,
                    pendingImages = pendingImages,
                    imageCountSoFar = imageCountSoFar,
                    label = file.name,
                    kindLabel = "view_image"
                ) { attached ->
                    if (attached) {
                        ok(
                            "已读取图片「${file.name}」，图片将在下一轮附带",
                            "【view_image】已找到并附带图片「${file.name}」（路径：${file.absolutePath}）。图片会在下一轮消息中发送给你，请直接查看，无需重复调用。"
                        )
                    } else {
                        failed("图片「${file.name}」无法读取或本轮附图已达上限。")
                    }
                }
            }

            is AgentAction.GetClipboard -> {
                val reader = context.readClipboard
                    ?: return failed("当前环境不支持读取剪贴板。")
                val text = try {
                    reader()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    return failed("读取剪贴板失败：${e.message ?: e.javaClass.simpleName}")
                }
                if (text.isNullOrBlank()) {
                    return failed(
                        "剪贴板为空或无权读取剪贴板。",
                        "剪贴板中没有可读取的文字。Android 10+ 在后台读取剪贴板可能被系统拦截；请先切回 NovaPilot 前台，或让用户手动复制文字后重试。"
                    )
                }
                val maxChars = action.maxChars.coerceIn(100, 20000)
                val clipped = text.take(maxChars)
                ok(
                    "已读取剪贴板（${text.length} 字，返回 ${clipped.length} 字）",
                    "【get_clipboard 剪贴板文字（共 ${text.length} 字，已返回 ${clipped.length} 字）】\n$clipped"
                )
            }

            is AgentAction.SetClipboard -> {
                val writer = context.writeClipboard
                    ?: return failed("当前环境不支持写入剪贴板。")
                val text = action.text.take(20000)
                val success = try {
                    writer(text)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    return failed("写入剪贴板失败：${e.message ?: e.javaClass.simpleName}")
                }
                if (success) {
                    ok(
                        "已写入剪贴板（${text.length} 字）",
                        "【set_clipboard】已将 ${text.length} 字写入剪贴板。下一步可以在输入框长按选择「粘贴」，或让用户手动粘贴。"
                    )
                } else {
                    failed("写入剪贴板失败。", "系统拒绝了写入剪贴板的操作。")
                }
            }

            else -> failed("「${action.typeName}」不是本地工具。")
        }
    }

    private suspend fun attachImage(
        file: File,
        context: RunContext,
        pendingImages: MutableList<LlmImage>,
        imageCountSoFar: Int,
        label: String,
        kindLabel: String,
        onDone: (Boolean) -> ToolExecution
    ): ToolExecution {
        if (imageCountSoFar + pendingImages.size >= ImageSupport.MAX_IMAGES_PER_MESSAGE) {
            return ToolExecution(
                ActionResult(
                    false,
                    "本轮附图已达 ${ImageSupport.MAX_IMAGES_PER_MESSAGE} 张上限，无法再附带「${label}」。请先利用已有图片或先完成当前步骤。"
                ),
                "【$kindLabel 失败】本轮附图已达 ${ImageSupport.MAX_IMAGES_PER_MESSAGE} 张上限，图片「$label」未附带。",
                "本轮附图已达上限"
            )
        }
        val loaded = runCatching { context.imageLoader?.invoke(file.absolutePath) }.getOrNull()
            ?: ImageSupport.loadFileAsLlmImage(file.absolutePath, label)
        if (loaded == null) {
            return ToolExecution(
                ActionResult(false, "图片「${label}」无法读取（格式不支持、文件损坏或超过 12MB）。"),
                "【$kindLabel 失败】图片「${file.absolutePath}」无法读取，可能格式不支持、已损坏或超过 12MB 限制。",
                "图片「$label」无法读取或本轮附图已达上限。"
            )
        }
        val image = if (loaded.label.isBlank()) loaded.copy(label = label) else loaded
        pendingImages.add(image)
        return onDone(true)
    }

    private suspend fun callModelWithRetry(
        settings: AppSettings,
        messages: List<ApiMessage>,
        listener: EngineListener,
        stepNo: Int,
        limit: Int,
        liveMode: Boolean = false
    ): String {
        var lastError: ApiException? = null
        for (attempt in 0..maxRetries) {
            currentCoroutineContext().ensureActive()
            try {
                val completion = awaitModelWithHeartbeat(settings, messages, listener, stepNo, limit)
                listener.onUsage(completion.usage, completion.latencyMs)
                return completion.content
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                lastError = e
                if (!e.retryable || attempt >= maxRetries) throw e
                val backoffMs = if (liveMode) {
                    LiveStepOptimizer.liveRetryBackoffMs(attempt)
                } else {
                    (1200L shl attempt).coerceAtMost(6000L)
                }
                val waitMs = maxOf(backoffMs, (e.retryAfterSeconds ?: 0L) * 1000L).coerceAtMost(10_000L)
                val waitSeconds = ((waitMs + 500L) / 1000L).coerceAtLeast(1L)
                listener.onPhase(
                    TaskPhase.THINKING,
                    "模型服务暂时不可用，${waitSeconds} 秒后重试（${attempt + 1}/$maxRetries）…",
                    stepNo,
                    limit
                )
                sleeper(waitMs)
            }
        }
        throw lastError ?: ApiException(null, "调用模型失败", retryable = false)
    }

    /** 等待模型响应期间定期更新状态栏耗时，避免用户误以为卡死；外层取消时子协程同步取消并断开连接。 */
    private suspend fun awaitModelWithHeartbeat(
        settings: AppSettings,
        messages: List<ApiMessage>,
        listener: EngineListener,
        stepNo: Int,
        limit: Int
    ): LlmCompletion {
        if (heartbeatIntervalMs <= 0L) return llm.completeDetailed(settings, messages)
        return coroutineScope {
            val startedAt = System.currentTimeMillis()
            val heartbeat = launch {
                while (isActive) {
                    delay(heartbeatIntervalMs)
                    val seconds = ((System.currentTimeMillis() - startedAt) / 1000L).coerceAtLeast(1L)
                    listener.onPhase(
                        TaskPhase.THINKING,
                        "模型思考中，已等待模型响应 ${seconds} 秒（点「暂停」或「停止」可随时操作）…",
                        stepNo,
                        limit
                    )
                }
            }
            try {
                llm.completeDetailed(settings, messages)
            } finally {
                heartbeat.cancel()
            }
        }
    }

    companion object {
        const val MAX_STEP_LOG = 24
        const val PREPARE_DELAY_MS = 550L
        const val MAX_TOOL_FEEDBACK_CHARS = 7000
        const val DEFAULT_HEARTBEAT_INTERVAL_MS = 2_000L
        const val STAGNATION_WARN_THRESHOLD = 3
        const val STAGNATION_PAUSE_THRESHOLD = 6
    }
}