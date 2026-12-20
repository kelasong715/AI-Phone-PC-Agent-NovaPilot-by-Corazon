using NovaPilot.Core;

namespace NovaPilot.Tests;

internal static class V170Tests
{
    public static IEnumerable<TestCase> All()
    {
        yield return T("v1.7.0 决策策略：控件中心解析、点击自动校准、最近控件提示", Policy_ClickSnapAndDescribe);
        yield return T("v1.7.0 动作解析：hold_and_click、右键别名、条件等待", Parser_HoldAndClickAndConditionalWait);
        yield return T("v1.7.0 循环保护：重复提醒与第 3 次阻止、A-B-A-B 循环检测", Policy_LoopGuard);
        yield return T("v1.7.0 引擎：自动校准点击 + 重复动作阻止", Engine_AutoSnapAndRepeatGuard);
        yield return T("v1.7.0 引擎：条件等待 until_text 成功与超时", Engine_ConditionalWait);
        yield return T("v1.7.0 指纹：UI 控件树 + 截图哈希联合判断界面变化", Policy_UiFingerprint);
        yield return T("v1.7.0 提示词与安全：新动作、判断流程与敏感场景确认", Policy_PromptSafetyAndPacing);
    }

    private static TestCase T(string name, Func<Task> run) => new(name, run);

    private static async Task Policy_ClickSnapAndDescribe()
    {
        var obs = new DesktopObservation
        {
            ScreenWidth = 1000,
            ScreenHeight = 800,
            UiElements = new List<string>
            {
                "[1] Button \"发送\" @ (100,200,60,30) 中心(130,215)",
                "[2] Edit \"输入框\" @ (10,300,200,40) 中心(110,320) [禁用]"
            }
        };
        var rects = DecisionPolicy.ParseUiRects(obs.UiElements);
        Assert.Equal(2, rects.Count, "应解析出两个控件");
        Assert.Equal(130, rects[0].CenterX, "发送按钮中心 X");
        Assert.Equal(215, rects[0].CenterY, "发送按钮中心 Y");
        Assert.True(rects[0].Enabled, "默认控件可用");
        Assert.False(rects[1].Enabled, "带 [禁用] 的控件应识别为禁用");

        var nearEdge = DecisionParser.Parse("""{"action":"click","args":{"x":97,"y":214}}""").Decision!;
        var snapped = DecisionPolicy.OptimizeClick(nearEdge, obs);
        Assert.True(snapped.Adjusted, "落点距按钮左边缘 3 像素应自动校准");
        Assert.Equal(130, snapped.Decision.GetInt("x"), "校准后 X 为按钮中心");
        Assert.Equal(215, snapped.Decision.GetInt("y"), "校准后 Y 为按钮中心");
        Assert.Contains("发送", snapped.Note ?? "", "校准说明应写出目标控件名");

        var inside = DecisionParser.Parse("""{"action":"click","args":{"x":105,"y":210}}""").Decision!;
        var noAdjust = DecisionPolicy.OptimizeClick(inside, obs);
        Assert.False(noAdjust.Adjusted, "已在控件内部的点击保持原样（尊重滑块/画布定位）");
        Assert.Equal(105, noAdjust.Decision.GetInt("x"), "内部点击 X 不变");

        var nearDisabled = DecisionParser.Parse("""{"action":"click","args":{"x":5,"y":320}}""").Decision!;
        var disabledAdjust = DecisionPolicy.OptimizeClick(nearDisabled, obs);
        Assert.False(disabledAdjust.Adjusted, "禁用的控件不自动吸附");

        var far = DecisionParser.Parse("""{"action":"click","args":{"x":500,"y":500}}""").Decision!;
        Assert.False(DecisionPolicy.OptimizeClick(far, obs).Adjusted, "远离控件时不校准");

        var hit = DecisionPolicy.DescribeClickTarget(obs, 120, 210);
        Assert.Contains("落点命中控件「发送」", hit, "内部落点命中最小控件");
        var missNear = DecisionPolicy.DescribeClickTarget(obs, 95, 215);
        Assert.Contains("落点未命中控件", missNear, "边缘外落点提示未命中");
        Assert.Contains("最近控件「发送」中心(130,215)", missNear, "未命中时给出最近控件和中心坐标");
        var disabledHit = DecisionPolicy.DescribeClickTarget(obs, 50, 320);
        Assert.Contains("禁用", disabledHit, "点到禁用控件给出提示");
        await Task.CompletedTask;
    }

    private static async Task Parser_HoldAndClickAndConditionalWait()
    {
        var hold = DecisionParser.Parse("""{"action":"hold_and_click","args":{"keys":"W","x":100,"y":200,"count":2,"interval_ms":120,"hold_ms":600}}""");
        Assert.True(hold.Success, "hold_and_click 应解析成功：" + hold.Error);
        Assert.Equal(AgentActions.HoldAndClick, hold.Decision!.Action, "动作名");
        Assert.Equal("W", hold.Decision.GetString("keys"), "按住按键");
        Assert.Equal(2, hold.Decision.GetInt("count"), "连点次数");
        Assert.Equal(600, hold.Decision.GetInt("hold_ms"), "按住时长");
        Assert.Contains("按住 W", hold.Decision.Summary, "动作摘要应说明按住 W");
        Assert.True(AgentActions.IsDeviceAction(AgentActions.HoldAndClick), "hold_and_click 是设备动作");
        Assert.True(AgentActions.All.Contains(AgentActions.HoldAndClick), "动作清单包含 hold_and_click");

        var alias = DecisionParser.Parse("""{"action":"key_click","args":{"keys":"Shift","x":10,"y":20}}""");
        Assert.True(alias.Success, "key_click 别名应解析成功：" + alias.Error);
        Assert.Equal(AgentActions.HoldAndClick, alias.Decision!.Action, "别名映射到 hold_and_click");
        Assert.Equal(500, alias.Decision.GetInt("hold_ms"), "未填 hold_ms 时给默认值");

        var missingKeys = DecisionParser.Parse("""{"action":"hold_and_click","args":{"x":10,"y":20}}""");
        Assert.False(missingKeys.Success, "缺少 keys 应失败");
        Assert.Contains("keys", missingKeys.Error, "错误信息应提到 keys");

        var right = DecisionParser.Parse("""{"action":"right_click","args":{"x":10,"y":20,"button":"left"}}""");
        Assert.True(right.Success, "right_click 别名应解析成功：" + right.Error);
        Assert.Equal("right", right.Decision!.GetString("button"), "right_click 强制右键");

        var middle = DecisionParser.Parse("""{"action":"middle_click","args":{"x":10,"y":20}}""");
        Assert.True(middle.Success, "middle_click 别名应解析成功");
        Assert.Equal("middle", middle.Decision!.GetString("button"), "middle_click 强制中键");

        var cond = DecisionParser.Parse("""{"action":"wait_for","args":{"until_text":"加载完成","timeout_ms":3000}}""");
        Assert.True(cond.Success, "条件等待别名应解析成功：" + cond.Error);
        Assert.Equal(AgentActions.Wait, cond.Decision!.Action, "wait_for 映射到 wait");
        Assert.Equal("加载完成", cond.Decision.GetString("until_text"), "until_text 保留");
        Assert.Equal(3000, cond.Decision.GetInt("timeout_ms"), "timeout_ms 保留");
        Assert.Equal(250, cond.Decision.GetInt("poll_ms"), "默认轮询间隔");
        Assert.Contains("等待条件", cond.Decision.Summary, "摘要说明条件等待");

        var clamp = DecisionParser.Parse("""{"action":"wait","args":{"until_window":"记事本","timeout_ms":50}}""");
        Assert.True(clamp.Success, "条件等待窗口标题");
        Assert.Equal(200, clamp.Decision!.GetInt("timeout_ms"), "超时下限钳制为 200ms");
        Assert.Contains("记事本", clamp.Decision.GetString("until_window") ?? "", "窗口关键字保留");

        var fixedWait = DecisionParser.Parse("""{"action":"wait","args":{"ms":800}}""");
        Assert.True(fixedWait.Success, "原有固定等待保持兼容");
        Assert.Equal(800, fixedWait.Decision!.GetInt("ms"), "固定等待毫秒");
        await Task.CompletedTask;
    }

    private static async Task Policy_LoopGuard()
    {
        var a1 = DecisionParser.Parse("""{"thought":"第一次","action":"click","args":{"x":10,"y":20}}""").Decision!;
        var a2 = DecisionParser.Parse("""{"thought":"想法不同但动作一样","action":"click","args":{"x":10,"y":20}}""").Decision!;
        var b = DecisionParser.Parse("""{"action":"press_key","args":{"keys":"Enter"}}""").Decision!;
        Assert.Equal(DecisionPolicy.Signature(a1), DecisionPolicy.Signature(a2), "签名不包含 thought");

        var g1 = new DecisionLoopGuard();
        var r1 = g1.Inspect(a1, false);
        Assert.False(r1.Blocked, "首次点击不阻止");
        g1.Record(a1);
        var r2 = g1.Inspect(a2, false);
        Assert.False(r2.Blocked, "上一次动作成功且界面有变化时允许再次点击同一位置");
        Assert.True(r2.Warning == null, "正常连续点击不报警");
        g1.Record(a2);
        var r3 = g1.Inspect(a1, false);
        Assert.False(r3.Blocked, "界面持续变化时同坐标连续点击不阻止");
        Assert.True(r3.Warning == null, "界面持续变化时不警告");

        var g2 = new DecisionLoopGuard();
        Assert.False(g2.Inspect(a1, false).Blocked, "第 1 次");
        g2.Record(a1);
        var warn = g2.Inspect(a2, true);
        Assert.False(warn.Blocked, "第 2 次相同动作且上次无效：警告但允许");
        Assert.Contains("重复动作提醒", warn.Warning ?? "", "应给出重复提醒");
        g2.Record(a2);
        var blocked = g2.Inspect(a1, true);
        Assert.True(blocked.Blocked, "第 3 次相同动作且上次无效：阻止执行");
        Assert.Contains("已阻止重复执行", blocked.Feedback ?? "", "阻止反馈明确说明原因");

        var g3 = new DecisionLoopGuard();
        Assert.False(g3.Inspect(a1, false).Blocked, "A 1");
        g3.Record(a1);
        Assert.False(g3.Inspect(b, false).Blocked, "B 1");
        g3.Record(b);
        Assert.False(g3.Inspect(a1, false).Blocked, "A 2");
        g3.Record(a1);
        var cycle = g3.Inspect(b, false);
        Assert.False(cycle.Blocked, "循环动作先提醒而不直接阻止");
        Assert.Contains("两步循环", cycle.Warning ?? "", "应提示 A-B-A-B 循环");

        var wait = DecisionParser.Parse("""{"action":"wait","args":{"ms":500}}""").Decision!;
        var g4 = new DecisionLoopGuard();
        for (var i = 0; i < 5; i++)
        {
            var rw = g4.Inspect(wait, true);
            Assert.False(rw.Blocked, "wait 不参与重复动作阻止");
        }
        await Task.CompletedTask;
    }

    private static async Task Engine_AutoSnapAndRepeatGuard()
    {
        var profile = new ApiProfile { ProviderId = ProviderPresets.CustomId, BaseUrl = "https://example.test/v1", ApiKey = "k", Model = "m", VisionEnabled = false };
        var settings = new AppSettings { StepDelayMs = 0, ConfirmMode = ConfirmMode.Auto, MaxSteps = AppSettings.UnlimitedSteps }.Sanitized();
        var obs = new DesktopObservation
        {
            ScreenWidth = 800,
            ScreenHeight = 600,
            ForegroundTitle = "测试窗口",
            UiElements = new List<string> { "[1] Button \"确定\" @ (100,100,50,30) 中心(125,115)" }
        };
        var calls = 0;
        var callTexts = new List<string>();
        var steps = new List<AgentStep>();
        var desktop = new FakeDesktop();
        var conv = MakeWorkConversation("点击确定");

        Task<ModelCallResult> Complete(IReadOnlyList<LlmMessage> messages, CancellationToken ct)
        {
            calls++;
            callTexts.Add(string.Join("\n", messages.Select(m => m.Text)));
            var json = calls switch
            {
                1 => """{"thought":"点按钮边缘","action":"click","args":{"x":98,"y":112}}""",
                2 => """{"thought":"再试一次","action":"click","args":{"x":98,"y":112}}""",
                3 => """{"thought":"还是同一个位置","action":"click","args":{"x":98,"y":112}}""",
                _ => """{"action":"finish","args":{"message":"测试完成"}}"""
            };
            return Task.FromResult(new ModelCallResult(profile,
                new LlmCompletion(json, new TokenUsage { PromptTokens = 10, CompletionTokens = 5 }, 10), 0));
        }

        var ctx = MakeEngineContext(profile, settings, conv, steps,
            complete: Complete,
            desktop: desktop,
            observationFactory: () => obs);

        var result = await new AgentEngine().RunAsync(ctx, CancellationToken.None).WaitAsync(TimeSpan.FromSeconds(5));
        Assert.Equal(AgentRunStatus.Completed, result.Status, "阻止重复后模型换 finish 应正常完成");
        Assert.Equal(2, desktop.Executed.Count, "第 1、2 次点击执行，第 3 次被阻止");
        Assert.Equal(125, desktop.Executed[0].GetInt("x"), "第一次点击已自动校准到控件中心 X");
        Assert.Equal(115, desktop.Executed[0].GetInt("y"), "第一次点击已自动校准到控件中心 Y");
        Assert.Equal(125, desktop.Executed[1].GetInt("x"), "第二次点击同样校准到中心");
        Assert.True(steps.Any(s => s.ActionType == "decision_guard"), "步骤记录应包含 decision_guard 阻止记录");
        Assert.Contains("自动校准到控件中心 (125, 115)", callTexts[1], "下一轮提示包含自动校准备注");
        Assert.Contains("重复动作提醒", callTexts[2], "第 3 次请求前带重复动作提醒");
        Assert.Contains("已阻止重复执行", callTexts[3], "阻止后反馈给模型，要求换策略");
    }

    private static async Task Engine_ConditionalWait()
    {
        var profile = new ApiProfile { ProviderId = ProviderPresets.CustomId, BaseUrl = "https://example.test/v1", ApiKey = "k", Model = "m", VisionEnabled = false };
        var settings = new AppSettings { StepDelayMs = 0, ConfirmMode = ConfirmMode.Auto, MaxSteps = AppSettings.UnlimitedSteps }.Sanitized();

        // 成功：第 3 次轮询看到「加载完成」
        var calls = 0;
        var callTexts = new List<string>();
        var steps = new List<AgentStep>();
        var desktop = new FakeDesktop();
        var loadingObs = new DesktopObservation { ScreenWidth = 800, ScreenHeight = 600, ForegroundTitle = "加载中", UiElements = new List<string> { "[1] Text \"正在加载\" @ (0,0,100,20) 中心(50,10)" } };
        var readyObs = new DesktopObservation { ScreenWidth = 800, ScreenHeight = 600, ForegroundTitle = "记事本", UiElements = new List<string> { "[1] Text \"加载完成\" @ (0,0,100,20) 中心(50,10)" } };
        var peekCount = 0;
        Task<DesktopObservation> Peek()
        {
            peekCount++;
            return Task.FromResult(peekCount >= 3 ? readyObs : loadingObs);
        }
        Task<ModelCallResult> Complete(IReadOnlyList<LlmMessage> messages, CancellationToken ct)
        {
            calls++;
            callTexts.Add(string.Join("\n", messages.Select(m => m.Text)));
            var json = calls == 1
                ? """{"action":"wait","args":{"until_text":"加载完成","timeout_ms":1000,"poll_ms":100}}"""
                : """{"action":"finish","args":{"message":"等到了"}}""";
            return Task.FromResult(new ModelCallResult(profile,
                new LlmCompletion(json, new TokenUsage { PromptTokens = 10, CompletionTokens = 5 }, 10), 0));
        }

        var conv = MakeWorkConversation("等待加载");
        var ctx = MakeEngineContext(profile, settings, conv, steps, Complete, desktop, () => loadingObs, Peek);
        var result = await new AgentEngine().RunAsync(ctx, CancellationToken.None).WaitAsync(TimeSpan.FromSeconds(5));
        Assert.Equal(AgentRunStatus.Completed, result.Status, "条件满足后继续完成");
        Assert.Equal(0, desktop.Executed.Count, "wait 不执行桌面动作");
        Assert.Equal(3, peekCount, "条件等待轮询到第 3 次命中后立即提前结束");
        Assert.Contains("等待成功", steps[0].Result, "步骤结果报告等待成功");
        Assert.Contains("加载完成", steps[0].Result, "说明等到的是哪个文字");
        Assert.True(steps[0].Success, "条件满足时 wait 成功");
        Assert.Contains("等待成功", callTexts[1], "下一轮提示包含等待成功结果");

        // 超时：一直不出现目标文字
        var calls2 = 0;
        var steps2 = new List<AgentStep>();
        var callTexts2 = new List<string>();
        Task<ModelCallResult> Complete2(IReadOnlyList<LlmMessage> messages, CancellationToken ct)
        {
            calls2++;
            callTexts2.Add(string.Join("\n", messages.Select(m => m.Text)));
            var json = calls2 == 1
                ? """{"action":"wait","args":{"until_text":"永远不会出现","timeout_ms":200,"poll_ms":100}}"""
                : """{"action":"finish","args":{"message":"超时后结束"}}""";
            return Task.FromResult(new ModelCallResult(profile,
                new LlmCompletion(json, new TokenUsage { PromptTokens = 10, CompletionTokens = 5 }, 10), 0));
        }
        var conv2 = MakeWorkConversation("等待超时");
        var ctx2 = MakeEngineContext(profile, settings, conv2, steps2, Complete2, new FakeDesktop(), () => loadingObs, () => Task.FromResult(loadingObs));
        var result2 = await new AgentEngine().RunAsync(ctx2, CancellationToken.None).WaitAsync(TimeSpan.FromSeconds(5));
        Assert.Equal(AgentRunStatus.Completed, result2.Status, "超时失败后模型可换策略完成");
        Assert.False(steps2[0].Success, "超时的 wait 标记失败");
        Assert.Contains("等待超时", steps2[0].Result, "超时结果明确");
        Assert.Contains("不要原样重复", steps2[0].Result, "超时提示换策略");
        Assert.Contains("等待超时", callTexts2[1], "下一轮反馈包含超时信息");
    }

    private static async Task Policy_UiFingerprint()
    {
        var shotA = Convert.ToBase64String(new byte[] { 1, 2, 3, 4 });
        var shotB = Convert.ToBase64String(new byte[] { 9, 8, 7, 6 });
        var ui = new List<string> { "[1] Button \"播放\" @ (10,10,40,20) 中心(30,20)" };

        DesktopObservation Make(List<string>? elements, string? shot) => new()
        {
            ScreenWidth = 800,
            ScreenHeight = 600,
            ForegroundTitle = "画布",
            UiElements = elements ?? new List<string>(),
            ScreenshotIncluded = shot != null,
            ScreenshotBase64 = shot ?? ""
        };

        var a1 = Make(ui, shotA);
        var a2 = Make(ui, shotA);
        var a3 = Make(ui, shotB);
        Assert.Equal(AgentEngine.UiFingerprint(a1), AgentEngine.UiFingerprint(a2), "UI 与截图都相同则指纹相同");
        Assert.NotEqual(AgentEngine.UiFingerprint(a1), AgentEngine.UiFingerprint(a3), "控件树相同但截图变化（滚动/画布）时指纹应不同");
        Assert.Equal(AgentEngine.UiFingerprint(Make(null, shotA)), AgentEngine.UiFingerprint(Make(null, shotA)), "无 UI 时同截图指纹相同");
        Assert.NotEqual(AgentEngine.UiFingerprint(Make(null, shotA)), AgentEngine.UiFingerprint(Make(null, shotB)), "无 UI 时不同截图指纹不同");
        Assert.True(AgentEngine.UiFingerprint(Make(null, null)) == null, "无 UI 且无截图返回 null");
        await Task.CompletedTask;
    }

    private static async Task Policy_PromptSafetyAndPacing()
    {
        var prompt = PromptBuilder.BuildSystemPrompt(null);
        Assert.Contains("hold_and_click", prompt, "系统提示词包含按住并点击动作");
        Assert.Contains("until_text", prompt, "系统提示词包含条件等待");
        Assert.Contains("中心(cx,cy)", prompt, "系统提示词强调直接抄控件中心");
        Assert.Contains("每轮决策流程", prompt, "系统提示词重写为分步判断流程");
        Assert.Contains("每轮只做一个动作", prompt, "保留单动作输出约束");
        Assert.Contains("连续 think 最多 2 次", prompt, "限制空想次数");

        var click = DecisionParser.Parse("""{"action":"click","args":{"x":10,"y":20}}""").Decision!;
        var hold = DecisionParser.Parse("""{"action":"hold_and_click","args":{"keys":"W","x":10,"y":20,"hold_ms":400}}""").Decision!;
        Assert.Equal(160, DecisionPolicy.SettleDelayMs(click, 0), "步进间隔为 0 时点击仍保留最短稳定时间");
        Assert.Equal(800, DecisionPolicy.SettleDelayMs(DecisionParser.Parse("""{"action":"open_app","args":{"target":"notepad"}}""").Decision!, 0), "打开应用最短稳定时间");
        Assert.Equal(1200, DecisionPolicy.SettleDelayMs(click, 1200), "用户设置更大时采用用户设置");
        Assert.Equal(500, DecisionPolicy.SettleDelayMs(hold, 500), "用户默认 500ms 时采用用户设置");

        var sensitiveObs = new DesktopObservation
        {
            ScreenWidth = 800,
            ScreenHeight = 600,
            ForegroundTitle = "确认支付",
            UiElements = new List<string> { "[1] Button \"确认支付\" @ (10,10,80,30) 中心(50,25)" }
        };
        var risk = SafetyPolicy.Assess(hold, sensitiveObs, ConfirmMode.Smart);
        Assert.True(risk.NeedsConfirmation, "hold_and_click 在敏感支付窗口应进入确认");
        await Task.CompletedTask;
    }

    private static Conversation MakeWorkConversation(string userText)
    {
        var now = DateTimeOffset.Now;
        return new Conversation
        {
            Id = "conv-v170",
            Title = userText,
            Mode = AssistantMode.Work,
            CreatedAt = now,
            UpdatedAt = now,
            Messages = new List<ChatMessage>
            {
                new() { Id = "u1", Role = MessageRole.User, Content = userText, Status = MessageStatus.Done, Timestamp = now },
                new() { Id = "a1", Role = MessageRole.Assistant, Content = "", Status = MessageStatus.Running, Timestamp = now.AddMilliseconds(1) }
            }
        };
    }

    private static AgentRunContext MakeEngineContext(
        ApiProfile profile,
        AppSettings settings,
        Conversation conv,
        List<AgentStep> steps,
        Func<IReadOnlyList<LlmMessage>, CancellationToken, Task<ModelCallResult>> complete,
        FakeDesktop desktop,
        Func<DesktopObservation> observationFactory,
        Func<Task<DesktopObservation>>? peek = null)
    {
        return new AgentRunContext
        {
            Settings = settings,
            Profile = profile,
            Conversation = conv,
            AssistantMessageId = "a1",
            CurrentSteps = steps,
            Api = new ChatApiClient(),
            Desktop = desktop,
            CaptureObservation = _ => Task.FromResult(observationFactory()),
            PeekObservation = peek,
            RequestConfirmation = (_, _) => Task.FromResult(true),
            OnVisionUnsupported = () => Task.CompletedTask,
            OnStep = step => steps.Add(step),
            CompleteModel = complete
        };
    }

    private sealed class FakeDesktop : IDesktopController
    {
        public List<AgentDecision> Executed { get; } = new();
        public Task<ActionResult> ExecuteAsync(AgentDecision decision, DesktopObservation observation, CancellationToken ct)
        {
            Executed.Add(decision);
            return Task.FromResult(ActionResult.Ok("已执行"));
        }
    }
}