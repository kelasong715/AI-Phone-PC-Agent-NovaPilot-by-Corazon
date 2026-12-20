using System.Diagnostics;
using System.Text;

namespace NovaPilot.Core;

public enum AgentRunStatus
{
    Completed,
    WaitingUser,
    Stopped,
    Error,
    StepLimit
}

public sealed record AgentRunResult(AgentRunStatus Status, string FinalText);

public sealed record ModelCallResult(ApiProfile Profile, LlmCompletion Completion, int Slot = -1);

public sealed record ConfirmationRequest(
    string ActionSummary,
    string Thought,
    string Reason,
    AgentDecision Decision);

public sealed class AgentRunContext
{
    public required AppSettings Settings { get; init; }
    public required ApiProfile Profile { get; init; }
    public required Conversation Conversation { get; init; }
    public required string AssistantMessageId { get; init; }
    public required IReadOnlyList<AgentStep> CurrentSteps { get; init; }
    public required ChatApiClient Api { get; init; }
    public required IDesktopController Desktop { get; init; }
    public required Func<bool, Task<DesktopObservation>> CaptureObservation { get; init; }
    /// <summary>轻量观察（不拍照、不触发界面加载状态），用于 wait 条件轮询；未提供时退回 CaptureObservation(false)。</summary>
    public Func<Task<DesktopObservation>>? PeekObservation { get; init; }
    public required Func<ConfirmationRequest, CancellationToken, Task<bool>> RequestConfirmation { get; init; }
    public required Func<Task> OnVisionUnsupported { get; init; }
    public required Action<AgentStep> OnStep { get; init; }

    // ---------- v1.1.0：资源库、图片与外部工具（均有安全默认值，兼容旧测试） ----------
    public IReadOnlyList<AssetItem> Assets { get; init; } = Array.Empty<AssetItem>();
    public string DataDirectory { get; init; } = "";
    public IWebToolService? WebTools { get; init; }
    public Func<CancellationToken, Task<string>>? ReadClipboard { get; init; }
    public Func<string, CancellationToken, Task<bool>>? WriteClipboard { get; init; }
    public IEnumerable<string>? ExtraImageSearchDirectories { get; init; }

    // ---------- v1.6.1：暂停/补充指令、防打转、用量统计与自动切换接口 ----------
    public EngineControl? Control { get; init; }
    public Action<ApiProfile, TokenUsage, long, int>? OnUsage { get; init; }
    /// <summary>由控制器提供的模型调用（包含重试与自动切换备用接口）；不提供时使用内置重试。</summary>
    public Func<IReadOnlyList<LlmMessage>, CancellationToken, Task<ModelCallResult>>? CompleteModel { get; init; }
    public Action<int, int>? OnAutoPause { get; init; }
    public Action? OnAutoResume { get; init; }
    public Action<string>? OnNotice { get; init; }
}

public sealed class AgentEngine
{
    private const int MaxToolResultDisplay = 1500;
    private const int MaxFeedbackChars = 7000;
    private const int MaxPendingImages = 3;
    public const int StagnationWarnThreshold = 3;
    public const int StagnationPauseThreshold = 6;

    private readonly ChatApiClient _api;

    public AgentEngine(ChatApiClient? api = null)
    {
        _api = api ?? new ChatApiClient();
    }

    public async Task<AgentRunResult> RunAsync(AgentRunContext ctx, CancellationToken ct)
    {
        var settings = ctx.Settings;
        var profile = ctx.Profile;
        var steps = ctx.CurrentSteps.ToList();
        int nextIndex = ctx.CurrentSteps.Count == 0 ? 1 : ctx.CurrentSteps.Max(s => s.Index) + 1;
        int executedActions = 0;
        int parseFailures = 0;
        int consecutiveThink = 0;
        bool visionActive = profile.VisionEnabled;
        string? feedback = null;
        string? stagnationWarning = null;
        string? lastUiFingerprint = null;
        var lastActionExpectedScreenChange = false;
        var noProgressStreak = 0;
        var loopGuard = new DecisionLoopGuard();
        var lastActionFailed = false;
        var lastScreenUnchanged = false;
        string? policyWarning = null;
        var steeringNotes = new List<string>();
        var pendingImages = new List<LlmImage>();

        try
        {
            while (true)
            {
                ct.ThrowIfCancellationRequested();
                await WaitForResumeAndConsumeSteeringAsync(ctx, steeringNotes, ct);

                if (settings.MaxSteps > 0 && executedActions >= settings.MaxSteps)
                {
                    return new AgentRunResult(
                        AgentRunStatus.StepLimit,
                        $"已达到本次任务设置的 {settings.MaxSteps} 步上限，任务已暂停。可以在「设置 → 执行与安全」中开启无上限或调高上限，然后回复「继续」让我接着做。");
                }

                DesktopObservation obs;
                try
                {
                    obs = await ctx.CaptureObservation(visionActive);
                }
                catch (OperationCanceledException)
                {
                    throw;
                }
                catch (Exception ex)
                {
                    obs = new DesktopObservation
                    {
                        ScreenWidth = 1920,
                        ScreenHeight = 1080,
                        ScreenshotError = "观察屏幕失败：" + ex.Message
                    };
                }

                // 界面变化检测：始终计算指纹（UI 控件树 + 截图哈希联合），供重复动作保护使用；
// 连续无变化的提醒与自动暂停仅在提供 Control 时启用（兼容纯单元测试与无控制器的嵌入场景）。
                var fingerprint = UiFingerprint(obs);
                if (fingerprint == null)
                {
                    lastUiFingerprint = null;
                    lastScreenUnchanged = false;
                    if (ctx.Control != null)
                    {
                        noProgressStreak = 0;
                        stagnationWarning = null;
                    }
                }
                else
                {
                    var previous = lastUiFingerprint;
                    if (previous != null && lastActionExpectedScreenChange)
                    {
                        lastActionExpectedScreenChange = false;
                        var unchanged = fingerprint == previous;
                        lastScreenUnchanged = unchanged;
                        if (ctx.Control != null)
                        {
                            if (unchanged)
                            {
                                noProgressStreak++;
                            }
                            else
                            {
                                noProgressStreak = 0;
                                stagnationWarning = null;
                            }
                        }
                    }
                    lastUiFingerprint = fingerprint;

                    if (ctx.Control != null)
                    {
                        if (noProgressStreak >= StagnationWarnThreshold)
                        {
                            stagnationWarning =
                                $"连续 {noProgressStreak} 步操作后界面完全没有变化，可能操作未生效或页面已卡住。" +
                                "不要继续重复同样的点击，请更换坐标、改用 click_text、滚动、切换窗口、按 Esc 或 ask_user；如果确实在等待加载，可以 wait 一次。";
                        }
                        if (noProgressStreak >= StagnationPauseThreshold)
                        {
                            var streakBeforePause = noProgressStreak;
                            var stepNo = steps.Count + 1;
                            ctx.OnAutoPause?.Invoke(streakBeforePause, stepNo);
                            ctx.Control.Pause();
                            await ctx.Control.WaitIfPausedAsync(ct);
                            ctx.OnAutoResume?.Invoke();
                            ConsumeSteeringInto(ctx, steeringNotes);
                            noProgressStreak = 0;
                            lastActionExpectedScreenChange = false;
                            lastScreenUnchanged = false;
                            stagnationWarning =
                                $"用户已确认继续。此前连续 {streakBeforePause} 步界面没有变化，请立刻换一种做法，不要重复刚才的操作。";
                        }
                    }
                }

                var roundImages = pendingImages.ToList();
                pendingImages.Clear();
                var combinedWarning = string.Join("\n", new[] { stagnationWarning, policyWarning }
                    .Where(w => !string.IsNullOrWhiteSpace(w)));
                policyWarning = null;
                var messages = PromptBuilder.BuildMessages(
                    ctx.Conversation,
                    ctx.AssistantMessageId,
                    obs,
                    steps,
                    feedback,
                    visionActive,
                    ctx.Assets,
                    roundImages.Count > 0 ? roundImages : null,
                    string.IsNullOrWhiteSpace(combinedWarning) ? null : combinedWarning,
                    steeringNotes.Count > 0 ? string.Join("\n", steeringNotes) : null);

                string reply;
                try
                {
                    var call = await CompleteWithRetryAsync(ctx, messages, ct);
                    profile = call.Profile;
                    ctx.OnUsage?.Invoke(call.Profile, call.Completion.Usage, call.Completion.LatencyMs, call.Slot);
                    if (visionActive && !profile.VisionEnabled) visionActive = false;
                    reply = call.Completion.Content;
                }
                catch (OperationCanceledException)
                {
                    throw;
                }
                catch (ApiException ex) when (ex.IsLikelyVisionUnsupported && (roundImages.Count > 0 || ConversationHasRecentImages(ctx)))
                {
                    return new AgentRunResult(
                        AgentRunStatus.Error,
                        "当前接口或模型不支持图片输入，无法读取你发送的图片或图片资源。请切换到支持视觉的模型（如 qwen-vl-max、gpt-4o、glm-4v-plus 等），或换用支持图片的接口后再试。\n\n" + ex.Message);
                }
                catch (ApiException ex) when (visionActive && obs.ScreenshotIncluded && ex.IsLikelyVisionUnsupported)
                {
                    visionActive = false;
                    await ctx.OnVisionUnsupported();
                    var notice = new AgentStep
                    {
                        Index = nextIndex++,
                        Thought = "",
                        ActionType = "vision_fallback",
                        ActionSummary = "接口不支持图片输入",
                        Result = "已自动关闭视觉模式，改用窗口信息与 UI 控件树继续任务",
                        Success = true,
                        Risky = false,
                        Timestamp = DateTimeOffset.Now
                    };
                    steps.Add(notice);
                    ctx.OnStep(notice);
                    feedback = "当前接口不支持图片输入，已自动切换为纯控件树模式。请根据可见窗口与 UI 控件树继续，优先使用 click_text、key、open_app、open_url，不要猜测坐标。";
                    lastUiFingerprint = null;
                    lastActionExpectedScreenChange = false;
                    lastActionFailed = false;
                    lastScreenUnchanged = false;
                    noProgressStreak = 0;
                    stagnationWarning = null;
                    continue;
                }
                catch (ApiException ex)
                {
                    return new AgentRunResult(AgentRunStatus.Error, ex.Message);
                }

                var parsed = DecisionParser.Parse(reply);
                if (!parsed.Success || parsed.Decision == null)
                {
                    parseFailures++;
                    var preview = ApiResponseParser.Truncate((reply ?? "").Replace("\r", " ").Replace("\n", " ").Trim(), 120);
                    var failStep = new AgentStep
                    {
                        Index = nextIndex++,
                        Thought = "",
                        ActionType = "parse_error",
                        ActionSummary = "模型回复无法解析为动作",
                        Result = $"{parsed.Error}；原始回复：{preview}",
                        Success = false,
                        Risky = false,
                        Timestamp = DateTimeOffset.Now
                    };
                    steps.Add(failStep);
                    ctx.OnStep(failStep);
                    lastUiFingerprint = null;
                    lastActionExpectedScreenChange = false;
                    lastActionFailed = false;
                    lastScreenUnchanged = false;
                    noProgressStreak = 0;
                    if (parseFailures >= 3)
                    {
                        return new AgentRunResult(
                            AgentRunStatus.Error,
                            $"模型连续 3 次返回了无法解析的内容，任务已结束。最后一次错误：{parsed.Error}\n\n原始回复片段：{preview}");
                    }
                    feedback = $"你上一次的回复无法解析为动作：{parsed.Error}。请只输出一个合法的 JSON 对象（形如 {{\"thought\":\"...\",\"action\":\"click\",\"args\":{{\"x\":100,\"y\":200}}}}），不要输出 Markdown 代码块或其他文字。";
                    continue;
                }

                parseFailures = 0;
                var decision = parsed.Decision;

                if (decision.Action == AgentActions.Finish)
                {
                    var message = decision.GetString("message") ?? "任务已完成";
                    var finishStep = new AgentStep
                    {
                        Index = nextIndex++,
                        Thought = decision.Thought,
                        ActionType = AgentActions.Finish,
                        ActionSummary = "汇报任务结果",
                        Result = message,
                        Success = true,
                        Risky = false,
                        Timestamp = DateTimeOffset.Now
                    };
                    steps.Add(finishStep);
                    ctx.OnStep(finishStep);
                    return new AgentRunResult(AgentRunStatus.Completed, message);
                }

                if (decision.Action == AgentActions.AskUser)
                {
                    var question = decision.GetString("question") ?? "需要你的帮助，请补充信息。";
                    var askStep = new AgentStep
                    {
                        Index = nextIndex++,
                        Thought = decision.Thought,
                        ActionType = AgentActions.AskUser,
                        ActionSummary = "询问用户",
                        Result = question,
                        Success = true,
                        Risky = false,
                        Timestamp = DateTimeOffset.Now
                    };
                    steps.Add(askStep);
                    ctx.OnStep(askStep);
                    return new AgentRunResult(AgentRunStatus.WaitingUser, question);
                }

                // ---------- 内置思考/检索/资源库/图片/剪贴板工具（不走鼠标键盘，也不弹确认） ----------
                if (AgentActions.IsToolAction(decision.Action))
                {
                    if (decision.Action == AgentActions.Think) consecutiveThink++;
                    else consecutiveThink = 0;

                    var (toolResult, toolFeedback) = await ExecuteToolAsync(ctx, decision, pendingImages, ct);
                    executedActions++;
                    lastActionExpectedScreenChange = false;
                    lastActionFailed = !toolResult.Success;
                    lastScreenUnchanged = false;
                    var toolStep = new AgentStep
                    {
                        Index = nextIndex++,
                        Thought = decision.Thought,
                        ActionType = decision.Action,
                        ActionSummary = decision.Summary,
                        Result = Clip(toolResult.Message, MaxToolResultDisplay),
                        Success = toolResult.Success,
                        Risky = false,
                        Timestamp = DateTimeOffset.Now
                    };
                    steps.Add(toolStep);
                    ctx.OnStep(toolStep);

                    if (consecutiveThink >= 3)
                    {
                        feedback = "你已经连续多次 think 而没有采取实际行动。请立即执行一个具体动作（如 web_search、use_asset、open_url、click_text 等），或 finish / ask_user。";
                    }
                    else
                    {
                        feedback = toolFeedback;
                    }
                    await DelayStepAsync(settings.StepDelayMs, ct);
                    continue;
                }

                consecutiveThink = 0;

                // v1.7.0：先做点击自动校准（落点贴近控件边缘时吸附到控件中心），再做重复动作保护
                string? snapNote = null;
                if (AgentActions.IsDeviceAction(decision.Action))
                {
                    var optimization = DecisionPolicy.OptimizeClick(decision, obs);
                    if (optimization.Adjusted)
                    {
                        decision = optimization.Decision;
                        snapNote = optimization.Note;
                    }
                    var guard = loopGuard.Inspect(decision, lastActionFailed || lastScreenUnchanged);
                    if (guard.Blocked)
                    {
                        executedActions++;
                        var guardStep = new AgentStep
                        {
                            Index = nextIndex++,
                            Thought = decision.Thought,
                            ActionType = "decision_guard",
                            ActionSummary = $"阻止重复动作：{decision.Summary}",
                            Result = guard.Feedback ?? "同一个动作连续无效，已阻止重复执行",
                            Success = false,
                            Risky = false,
                            Timestamp = DateTimeOffset.Now
                        };
                        steps.Add(guardStep);
                        ctx.OnStep(guardStep);
                        feedback = guard.Feedback;
                        lastActionFailed = true;
                        lastScreenUnchanged = false;
                        lastActionExpectedScreenChange = false;
                        await DelayStepAsync(180, ct);
                        continue;
                    }
                    policyWarning = guard.Warning;
                }

                var risk = SafetyPolicy.Assess(decision, obs, settings.ConfirmMode);
                if (risk.NeedsConfirmation)
                {
                    var request = new ConfirmationRequest(decision.Summary, decision.Thought, risk.Reason, decision);
                    var allowed = await ctx.RequestConfirmation(request, ct);
                    ct.ThrowIfCancellationRequested();
                    if (!allowed)
                    {
                        executedActions++;
                        var deniedStep = new AgentStep
                        {
                            Index = nextIndex++,
                            Thought = decision.Thought,
                            ActionType = decision.Action,
                            ActionSummary = decision.Summary,
                            Result = "你拒绝了该操作，未执行",
                            Success = false,
                            Risky = true,
                            Timestamp = DateTimeOffset.Now
                        };
                        steps.Add(deniedStep);
                        ctx.OnStep(deniedStep);
                        feedback = $"用户拒绝执行上一步操作「{decision.Summary}」。请不要重复这个操作，改用更安全的方式，或使用 ask_user 询问用户希望怎么做。";
                        lastActionExpectedScreenChange = false;
                        lastActionFailed = true;
                        lastScreenUnchanged = false;
                        await DelayStepAsync(settings.StepDelayMs, ct);
                        continue;
                    }
                }

                // 确认通过后、真正执行前若用户暂停，则先等待；暂停期间追加的指令下一轮交给模型
                await WaitForResumeAndConsumeSteeringAsync(ctx, steeringNotes, ct);

                ActionResult result;
                if (decision.Action == AgentActions.Wait)
                {
                    result = await ExecuteWaitAsync(ctx, decision, ct);
                }
                else
                {
                    lastScreenUnchanged = false;
                    try
                    {
                        result = await ctx.Desktop.ExecuteAsync(decision, obs, ct);
                    }
                    catch (OperationCanceledException)
                    {
                        throw;
                    }
                    catch (Exception ex)
                    {
                        result = ActionResult.Fail("执行动作时出错：" + ex.Message);
                    }
                }

                executedActions++;
                lastActionExpectedScreenChange = decision.Action != AgentActions.Wait && decision.Action != AgentActions.Think;
                lastActionFailed = !result.Success;
                if (decision.Action == AgentActions.Wait)
                {
                    lastActionExpectedScreenChange = false;
                    lastScreenUnchanged = false;
                }
                else if (AgentActions.IsDeviceAction(decision.Action))
                {
                    loopGuard.Record(decision);
                }
                var step = new AgentStep
                {
                    Index = nextIndex++,
                    Thought = decision.Thought,
                    ActionType = decision.Action,
                    ActionSummary = decision.Summary,
                    Result = result.Message,
                    Success = result.Success,
                    Risky = risk.NeedsConfirmation,
                    Timestamp = DateTimeOffset.Now
                };
                steps.Add(step);
                ctx.OnStep(step);

                if (result.Success)
                {
                    if (!string.IsNullOrWhiteSpace(snapNote))
                    {
                        feedback = $"决策优化：{snapNote}。请在下一步核对这次点击是否点中了目标控件。";
                    }
                    else if (AgentActions.IsDeviceAction(decision.Action)
                             && decision.Action is (AgentActions.Click or AgentActions.MultiClick or AgentActions.HoldAndClick)
                             && result.Message.Contains("落点", StringComparison.Ordinal))
                    {
                        feedback = $"上一步点击反馈：{result.Message}。请核对命中的控件是否就是目标；如果不是，立刻用 Esc 或 Alt+Left 纠正，并改用 click_text 或控件中心坐标。";
                    }
                    else
                    {
                        feedback = null;
                    }
                }
                else
                {
                    var optimizedNote = string.IsNullOrWhiteSpace(snapNote) ? "" : $"（{snapNote}）";
                    feedback = $"上一步「{decision.Summary}」执行失败：{result.Message}{optimizedNote}。请先分析原因（坐标是否正确、窗口是否激活、是否需要滚动、控件是否禁用、是否该改用 click_text/快捷键），换一种方式重试，不要原样重复。";
                }

                await DelayStepAsync(DecisionPolicy.SettleDelayMs(decision, settings.StepDelayMs), ct);
            }
        }
        catch (OperationCanceledException)
        {
            return new AgentRunResult(AgentRunStatus.Stopped, "已手动停止任务。");
        }
    }

    private static bool ConversationHasRecentImages(AgentRunContext ctx)
    {
        var userMessages = (ctx.Conversation.Messages ?? new List<ChatMessage>())
            .Where(m => m.Role == MessageRole.User)
            .TakeLast(3)
            .ToList();
        foreach (var msg in userMessages)
        {
            if ((msg.Attachments ?? new List<AttachmentRef>()).Any(a => a != null && a.Exists)) return true;
            foreach (var r in msg.ReferencedAssets ?? new List<AssetReference>())
            {
                var asset = ctx.Assets.FirstOrDefault(a => a.Id == r.Id || string.Equals(a.Name, r.Name, StringComparison.OrdinalIgnoreCase));
                if (asset is { Kind: AssetKind.Image, HasImage: true }) return true;
            }
        }
        return false;
    }

    private static async Task<(ActionResult Result, string Feedback)> ExecuteToolAsync(
        AgentRunContext ctx,
        AgentDecision decision,
        List<LlmImage> pendingImages,
        CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        switch (decision.Action)
        {
            case AgentActions.Think:
            {
                var note = decision.GetString("note") ?? "";
                return (ActionResult.Ok(note), $"【你的思考/计划】\n{Clip(note, 3000)}\n请按计划执行下一步实际行动；如果计划需要修改，可在执行后根据反馈再调整。");
            }
            case AgentActions.WebSearch:
            {
                var query = decision.GetString("query") ?? "";
                var svc = ctx.WebTools ?? WebToolService.Shared;
                var r = await svc.SearchAsync(query, ct);
                if (!r.Success)
                    return (ActionResult.Fail(r.Message), $"web_search 失败：{r.Message}\n请换关键词、改用 web_fetch，或 open_url 打开浏览器/豆包等工具继续完成任务。");
                return (ActionResult.Ok(r.Message), $"【web_search 工具返回】\n{Clip(r.Message, MaxFeedbackChars)}");
            }
            case AgentActions.WebFetch:
            {
                var url = decision.GetString("url") ?? "";
                var svc = ctx.WebTools ?? WebToolService.Shared;
                var r = await svc.FetchAsync(url, ct);
                if (!r.Success)
                    return (ActionResult.Fail(r.Message), $"web_fetch 失败：{r.Message}\n可以换一个来源，或 open_url 用浏览器打开查看。");
                return (ActionResult.Ok(r.Message), $"【web_fetch 工具返回】\n{Clip(r.Message, MaxFeedbackChars)}");
            }
            case AgentActions.UseAsset:
                return UseAsset(ctx, decision, pendingImages);
            case AgentActions.ViewImage:
                return ViewImage(ctx, decision, pendingImages);
            case AgentActions.GetClipboard:
            {
                if (ctx.ReadClipboard == null)
                    return (ActionResult.Fail("当前环境不支持读取剪贴板"), "get_clipboard 不可用：当前环境不支持读取剪贴板。");
                string text;
                try
                {
                    text = await ctx.ReadClipboard(ct) ?? "";
                }
                catch (OperationCanceledException)
                {
                    throw;
                }
                catch (Exception ex)
                {
                    return (ActionResult.Fail("读取剪贴板失败：" + ex.Message), "get_clipboard 失败：" + ex.Message + "。可以改用截图查看或 Ctrl+C 后重试。");
                }
                if (text.Length == 0)
                    return (ActionResult.Fail("剪贴板为空或没有文本内容"), "get_clipboard：剪贴板当前没有文本。请先在目标程序里选中并复制内容，再调用 get_clipboard。");
                var limit = Math.Clamp(decision.GetInt("max_chars", 6000), 100, 20000);
                var clipped = text.Length > limit ? text[..limit] + "…（已截断）" : text;
                return (ActionResult.Ok(clipped), $"【get_clipboard 返回的剪贴板文字】\n{Clip(clipped, MaxFeedbackChars)}");
            }
            case AgentActions.SetClipboard:
            {
                if (ctx.WriteClipboard == null)
                    return (ActionResult.Fail("当前环境不支持写入剪贴板"), "set_clipboard 不可用：当前环境不支持写入剪贴板。");
                var text = decision.GetString("text") ?? "";
                try
                {
                    var ok = await ctx.WriteClipboard(text, ct);
                    if (!ok) return (ActionResult.Fail("写入剪贴板失败"), "set_clipboard 写入失败，可以改用 type 直接输入文字。");
                }
                catch (OperationCanceledException)
                {
                    throw;
                }
                catch (Exception ex)
                {
                    return (ActionResult.Fail("写入剪贴板失败：" + ex.Message), "set_clipboard 失败：" + ex.Message + "。可以改用 type 直接输入文字。");
                }
                return (ActionResult.Ok($"已写入剪贴板（{text.Length} 个字符）"), $"已把 {text.Length} 个字符写入剪贴板，接下来可以用 Ctrl+V 粘贴到目标程序。");
            }
            default:
                return (ActionResult.Fail($"不支持的工具动作：{decision.Action}"), $"未知工具动作：{decision.Action}");
        }
    }

    private static (ActionResult Result, string Feedback) UseAsset(AgentRunContext ctx, AgentDecision decision, List<LlmImage> pendingImages)
    {
        var name = (decision.GetString("name") ?? "").Trim();
        var assets = ctx.Assets ?? Array.Empty<AssetItem>();
        AssetItem? asset = assets.FirstOrDefault(a => string.Equals(a.Id, name, StringComparison.OrdinalIgnoreCase))
                           ?? assets.FirstOrDefault(a => string.Equals(a.Name, name, StringComparison.OrdinalIgnoreCase));
        if (asset == null)
        {
            var fuzzy = assets.Where(a => a.Name.Contains(name, StringComparison.OrdinalIgnoreCase)).ToList();
            if (fuzzy.Count == 1) asset = fuzzy[0];
            else if (fuzzy.Count > 1)
            {
                var names = string.Join("、", fuzzy.Take(8).Select(a => $"「{a.Name}」"));
                var msg = $"资源名称「{name}」匹配到多个资源：{names}。请使用完整名称重新调用 use_asset。";
                return (ActionResult.Fail(msg), msg);
            }
        }
        if (asset == null)
        {
            var available = assets.Count == 0
                ? "（资源库为空）"
                : string.Join("、", assets.Take(30).Select(a => $"「{a.Name}」"));
            var msg = $"资源库中没有找到「{name}」。可用资源：{available}";
            return (ActionResult.Fail(msg), msg);
        }

        if (asset.Kind == AssetKind.Image)
        {
            if (!asset.HasImage)
            {
                var msg = $"图片资源「{asset.Name}」的图片文件不存在（可能已被移动或删除）。";
                return (ActionResult.Fail(msg), msg);
            }
            if (!ImageSupport.TryLoad(asset.ImagePath, out var img, out var loadError) || img == null)
            {
                var msg = $"图片资源「{asset.Name}」加载失败：{loadError}";
                return (ActionResult.Fail(msg), msg);
            }
            img = new LlmImage { Base64 = img.Base64, MimeType = img.MimeType, Label = asset.Name };
            AddPendingImage(pendingImages, img);
            var note = string.IsNullOrWhiteSpace(asset.Content) ? "" : "\n补充说明：" + Clip(asset.Content.Trim(), 3000);
            return (ActionResult.Ok($"已加载图片资源「{asset.Name}」，图片将在下一轮附带{note}"),
                $"【use_asset 图片资源「{asset.Name}」】图片已随下一轮观察附带，请直接查看图片内容后继续任务。{note}");
        }

        var content = (asset.Content ?? "").Trim();
        var body = content.Length == 0 ? "（该文本资源没有正文内容）" : Clip(content, 6000);
        var summary = $"已读取资源「{asset.Name}」（{content.Length} 字）：{Clip(content.Replace("\r", " ").Replace("\n", " "), 200)}";
        return (ActionResult.Ok(summary),
            $"【use_asset 资源「{asset.Name}」的完整内容】\n{body}\n（以上为资源库内容，请据此完成任务；如果还需要其它资源请继续 use_asset。）");
    }

    private static (ActionResult Result, string Feedback) ViewImage(AgentRunContext ctx, AgentDecision decision, List<LlmImage> pendingImages)
    {
        var reference = decision.GetString("path") ?? "";
        if (!ImageReferenceResolver.TryResolveImagePath(reference, ctx.DataDirectory, ctx.Assets, ctx.ExtraImageSearchDirectories,
                out var fullPath, out var error))
        {
            return (ActionResult.Fail(error), $"view_image 失败：{error}。请确认文件名或给出完整路径，或者用 ask_user 请用户提供图片。");
        }
        if (!ImageSupport.TryLoad(fullPath, out var img, out var loadError) || img == null)
        {
            var msg = $"view_image 加载失败：{loadError}";
            return (ActionResult.Fail(msg), msg);
        }
        img = new LlmImage { Base64 = img.Base64, MimeType = img.MimeType, Label = Path.GetFileName(fullPath) };
        AddPendingImage(pendingImages, img);
        var fileName = Path.GetFileName(fullPath);
        return (ActionResult.Ok($"已找到并加载图片「{fileName}」，下一轮附带图片"),
            $"【view_image】已附带图片「{fileName}」（路径：{fullPath}），请查看图片内容后继续完成任务。");
    }

    private static void AddPendingImage(List<LlmImage> pendingImages, LlmImage image)
    {
        pendingImages.Add(image);
        while (pendingImages.Count > MaxPendingImages) pendingImages.RemoveAt(0);
    }

    private static string Clip(string? text, int max)
    {
        var value = text ?? "";
        if (value.Length <= max) return value;
        return value[..max] + "…";
    }

    private static async Task<ActionResult> ExecuteWaitAsync(AgentRunContext ctx, AgentDecision decision, CancellationToken ct)
    {
        var text = decision.GetString("until_text");
        var window = decision.GetString("until_window");
        if (string.IsNullOrWhiteSpace(text) && string.IsNullOrWhiteSpace(window))
        {
            var ms = Math.Clamp(decision.GetInt("ms", 1000), 100, 15000);
            await Task.Delay(ms, ct);
            return ActionResult.Ok($"已等待 {ms} 毫秒");
        }

        var timeout = Math.Clamp(decision.GetInt("timeout_ms", 8000), 200, 15000);
        var poll = Math.Clamp(decision.GetInt("poll_ms", 250), 100, 1500);
        var sw = Stopwatch.StartNew();
        while (true)
        {
            ct.ThrowIfCancellationRequested();
            if (await WaitConditionMetAsync(ctx, text, window, ct))
            {
                var target = !string.IsNullOrWhiteSpace(text)
                    ? $"文字「{text}」" + (!string.IsNullOrWhiteSpace(window) ? $" 或窗口「{window}」" : "")
                    : $"窗口「{window}」";
                return ActionResult.Ok($"等待成功：{target} 已出现（耗时 {sw.ElapsedMilliseconds} 毫秒）");
            }
            var remaining = timeout - sw.ElapsedMilliseconds;
            if (remaining <= 0)
            {
                var target = !string.IsNullOrWhiteSpace(text)
                    ? $"文字「{text}」" + (!string.IsNullOrWhiteSpace(window) ? $" 或窗口「{window}」" : "")
                    : $"窗口「{window}」";
                return ActionResult.Fail(
                    $"等待超时（{timeout} 毫秒）：界面仍未出现{target}。不要原样重复同一个等待，请查看当前界面，改为点击可见控件、滚动、按 Esc 或 ask_user。");
            }
            await Task.Delay((int)Math.Min(poll, remaining), ct);
        }
    }

    private static async Task<bool> WaitConditionMetAsync(AgentRunContext ctx, string? untilText, string? untilWindow, CancellationToken ct)
    {
        DesktopObservation current;
        try
        {
            current = ctx.PeekObservation != null
                ? await ctx.PeekObservation()
                : await ctx.CaptureObservation(false);
        }
        catch (OperationCanceledException)
        {
            throw;
        }
        catch
        {
            return false;
        }
        ct.ThrowIfCancellationRequested();

        var title = current.ForegroundTitle ?? "";
        var windows = current.VisibleWindows ?? new List<string>();
        var ui = string.Join("\n", current.UiElements ?? new List<string>());
        if (!string.IsNullOrWhiteSpace(untilWindow))
        {
            if (title.Contains(untilWindow, StringComparison.OrdinalIgnoreCase)
                || windows.Any(w => w != null && w.Contains(untilWindow, StringComparison.OrdinalIgnoreCase)))
                return true;
        }
        if (!string.IsNullOrWhiteSpace(untilText))
        {
            if (ui.Contains(untilText, StringComparison.OrdinalIgnoreCase)
                || title.Contains(untilText, StringComparison.OrdinalIgnoreCase)
                || windows.Any(w => w != null && w.Contains(untilText, StringComparison.OrdinalIgnoreCase)))
                return true;
        }
        return false;
    }

    private async Task<ModelCallResult> CompleteWithRetryAsync(AgentRunContext ctx, List<LlmMessage> messages, CancellationToken ct)
    {
        if (ctx.CompleteModel != null)
        {
            return await ctx.CompleteModel(messages, ct);
        }
        const int maxRetries = 2;
        for (var attempt = 0; ; attempt++)
        {
            try
            {
                var completion = await _api.CompleteDetailedAsync(
                    ctx.Profile,
                    messages,
                    ctx.Settings.Temperature,
                    ctx.Settings.RequestTimeoutSec,
                    ct);
                return new ModelCallResult(ctx.Profile, completion, ctx.Settings.SafeActiveSlot);
            }
            catch (ApiException ex) when (ex.Retryable && attempt < maxRetries)
            {
                var delayMs = 1200 * (attempt + 1);
                await Task.Delay(delayMs, ct);
            }
        }
    }

    private static async Task DelayStepAsync(int delayMs, CancellationToken ct)
    {
        if (delayMs > 0) await Task.Delay(delayMs, ct);
    }

    private static async Task WaitForResumeAndConsumeSteeringAsync(AgentRunContext ctx, List<string> steeringNotes, CancellationToken ct)
    {
        if (ctx.Control == null) return;
        await ctx.Control.WaitIfPausedAsync(ct);
        ConsumeSteeringInto(ctx, steeringNotes);
    }

    private static void ConsumeSteeringInto(AgentRunContext ctx, List<string> steeringNotes)
    {
        if (ctx.Control == null) return;
        var steering = ctx.Control.ConsumeSteering();
        if (string.IsNullOrWhiteSpace(steering)) return;
        steeringNotes.Add(steering.Trim());
        while (steeringNotes.Count > 6) steeringNotes.RemoveAt(0);
    }

    /// <summary>
    /// 当前界面的指纹：优先用前台窗口 + UI 控件树；没有控件树时，视觉模式下用截图内容哈希。
    /// 两者都没有时返回 null，不参与防打转判断，避免对纯画布/游戏界面误判。
    /// </summary>
    public static string? UiFingerprint(DesktopObservation obs) => DecisionPolicy.UiFingerprint(obs);
}