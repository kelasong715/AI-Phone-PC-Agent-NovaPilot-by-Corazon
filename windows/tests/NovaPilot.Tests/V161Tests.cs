using NovaPilot.Core;
using NovaPilot.Data;
using NovaPilot.Platform;

namespace NovaPilot.Tests;

internal static class V161Tests
{
    public static IEnumerable<TestCase> All()
    {
        yield return T("v1.6.1 设置存储：双模式/自动切换/单价与旧版兼容", Settings_DualModeFailoverPricing);
        yield return T("v1.6.1 会话存储：双模式各保留 40 条并保留关联字段", Conversations_PerModeLimitAndLinks);
        yield return T("v1.6.1 用量统计：记录/跨天归零/费用估算/损坏恢复", Usage_RecordRolloverResetAndRecovery);
        yield return T("v1.6.1 响应解析与故障转移：usage 解析与选槽规则", ParserAndFailover_UsageAndSelection);
        yield return T("v1.6.1 长期记忆与对话提示词：统计/摘要/过滤/资源展开/报告", ChatPrompt_MemoryDigestAndReport);
        yield return T("v1.6.1 引擎控制：暂停/继续/补充指令/取消", EngineControl_PauseResumeSteeringCancel);
        yield return T("v1.6.1 引擎：暂停后注入补充指令并回调用量与接口槽", Engine_PauseSteeringAndUsageCallback);
        yield return T("v1.6.1 引擎：连续界面无变化警告并在 6 步自动暂停", Engine_StagnationWarnAndAutoPause);
        yield return T("v1.6.1 点击落点反馈：命中控件与未命中提示", Desktop_ClickLandingFeedback);
    }

    private static TestCase T(string name, Func<Task> run) => new(name, run);

    // ---------- 1. 设置存储 ----------

    private static Task Settings_DualModeFailoverPricing()
    {
        var dir = TestUtil.NewTempDir("v161-settings");
        try
        {
            var oldJson = """
            {
              "schemaVersion": 1,
              "activeSlot": 0,
              "confirmMode": "Smart",
              "maxSteps": 0,
              "profiles": [
                { "providerId": "deepseek", "baseUrl": "https://api.deepseek.com/v1", "model": "deepseek-flash", "visionEnabled": true, "remark": "旧版备注" }
              ]
            }
            """;
            File.WriteAllText(Path.Combine(dir, "settings.json"), oldJson);
            var legacy = new SettingsStore(dir).Load();
            Assert.Equal(AssistantMode.Work, legacy.AssistantMode, "旧设置默认工作模式");
            Assert.False(legacy.AutoFailover, "旧设置默认不自动切换");
            Assert.Equal(0, legacy.ActiveProfile.InputPricePerMillion, "旧设置单价默认 0");
            Assert.Equal("旧版备注", legacy.ActiveProfile.Remark, "旧备注保留");

            var updated = legacy with
            {
                AssistantMode = AssistantMode.Chat,
                AutoFailover = true,
                ApiProfiles = new List<ApiProfile>
                {
                    legacy.ActiveProfile with { InputPricePerMillion = 2.5, OutputPricePerMillion = 8 }
                }
            };
            var store = new SettingsStore(dir);
            store.Load();
            store.Save(updated);
            var raw = File.ReadAllText(Path.Combine(dir, "settings.json"));
            Assert.Contains("\"schemaVersion\": 2", raw, "写入 schemaVersion 2");
            Assert.False(raw.Contains("sk-", StringComparison.Ordinal), "设置文件不落明文 Key");

            var reloaded = new SettingsStore(dir).Load();
            Assert.Equal(AssistantMode.Chat, reloaded.AssistantMode, "模式往返");
            Assert.True(reloaded.AutoFailover, "自动切换往返");
            Assert.Equal(2.5, reloaded.ActiveProfile.InputPricePerMillion, "输入单价往返");
            Assert.Equal(8.0, reloaded.ActiveProfile.OutputPricePerMillion, "输出单价往返");
            Assert.True(reloaded.ActiveProfile.HasPricing, "HasPricing 为真");

            var clamped = (legacy.ActiveProfile with { InputPricePerMillion = double.NaN, OutputPricePerMillion = 999999 }).Sanitized();
            Assert.Equal(0.0, clamped.InputPricePerMillion, "NaN 单价归零");
            Assert.Equal(100000.0, clamped.OutputPricePerMillion, "超大单价截断");
        }
        finally
        {
            TestUtil.CleanDir(dir);
        }
        return Task.CompletedTask;
    }

    // ---------- 2. 会话存储 ----------

    private static Task Conversations_PerModeLimitAndLinks()
    {
        var dir = TestUtil.NewTempDir("v161-conversations");
        try
        {
            var store = new ConversationStore(dir);
            var baseTime = DateTimeOffset.Now.AddMinutes(-200);
            var list = new List<Conversation>();
            for (var i = 0; i < 45; i++)
            {
                list.Add(MakeConversation($"w{i:00}", AssistantMode.Work, baseTime.AddMinutes(i)));
                list.Add(MakeConversation($"c{i:00}", AssistantMode.Chat, baseTime.AddMinutes(100 + i)));
            }
            var linked = list.First(c => c.Id == "c44");
            linked.LinkedWorkConversationId = "w44";
            linked.LinkedWorkMessageId = "aw44";
            linked.Messages[1].Meta = "来自工作记录";
            linked.Messages[1].Usage = new TaskUsage
            {
                PromptTokens = 120, CompletionTokens = 30, TotalTokens = 150, ApiCalls = 1, ElapsedMs = 800, ProfileSlot = 1
            };

            store.SaveAll(list);
            var loaded = store.LoadAll();
            Assert.Equal(80, loaded.Count, "两个模式合计最多 80 条");
            Assert.Equal(40, loaded.Count(c => c.Mode == AssistantMode.Work), "工作模式保留 40 条");
            Assert.Equal(40, loaded.Count(c => c.Mode == AssistantMode.Chat), "对话模式保留 40 条");
            Assert.False(loaded.Any(c => c.Id == "w00" || c.Id == "w04"), "较早工作会话被裁剪");
            Assert.False(loaded.Any(c => c.Id == "c00" || c.Id == "c04"), "较早对话会话被裁剪");
            Assert.True(loaded.Any(c => c.Id == "w44") && loaded.Any(c => c.Id == "c44"), "最新会话保留");

            var reloadedChat = loaded.First(c => c.Id == "c44");
            Assert.Equal("w44", reloadedChat.LinkedWorkConversationId, "关联工作会话保留");
            Assert.Equal("aw44", reloadedChat.LinkedWorkMessageId, "关联工作消息保留");
            Assert.Equal("来自工作记录", reloadedChat.Messages[1].Meta, "Meta 保留");
            Assert.Equal(1, reloadedChat.Messages[1].Usage!.ProfileSlot, "用量 ProfileSlot 保留");
            Assert.Equal(150, reloadedChat.Messages[1].Usage!.TotalTokens, "用量 Token 保留");

            // 旧数据没有 mode 字段时默认工作模式
            File.WriteAllText(store.FilePath, """{ "schemaVersion": 1, "conversations": [ { "id": "legacy1", "title": "旧会话", "messages": [] } ] }""");
            var legacyLoaded = new ConversationStore(dir).LoadAll();
            Assert.Equal(1, legacyLoaded.Count, "旧会话可读取");
            Assert.Equal(AssistantMode.Work, legacyLoaded[0].Mode, "旧会话视为工作模式");
        }
        finally
        {
            TestUtil.CleanDir(dir);
        }
        return Task.CompletedTask;
    }

    private static Conversation MakeConversation(string id, AssistantMode mode, DateTimeOffset time) => new()
    {
        Id = id,
        Title = id,
        Mode = mode,
        CreatedAt = time,
        UpdatedAt = time,
        Messages = new List<ChatMessage>
        {
            new() { Id = "u" + id, Role = MessageRole.User, Content = "内容 " + id, Status = MessageStatus.Done, Timestamp = time },
            new() { Id = "a" + id, Role = MessageRole.Assistant, Content = "回复 " + id, Status = MessageStatus.Done, Timestamp = time.AddSeconds(1) }
        }
    };

    // ---------- 3. 用量统计 ----------

    private static Task Usage_RecordRolloverResetAndRecovery()
    {
        var dir = TestUtil.NewTempDir("v161-usage");
        try
        {
            var now = new DateTimeOffset(2026, 12, 20, 10, 0, 0, TimeSpan.FromHours(8));
            var store = new UsageStore(dir, () => now);
            Assert.Equal(0L, store.Get(1).TotalTokens, "容量外槽位返回空统计");

            store.Record(0, new TokenUsage { PromptTokens = 1_000_000, CompletionTokens = 500_000, TotalTokens = 1_500_000 }, 4000);
            store.Record(0, new TokenUsage { PromptTokens = 200_000, CompletionTokens = 100_000 }, 2000);
            var profile = new ApiProfile { InputPricePerMillion = 2, OutputPricePerMillion = 8 };
            var stat = store.Get(0);
            Assert.Equal(2, stat.Requests, "请求次数累计");
            Assert.Equal(1_800_000L, stat.TotalTokens, "两次调用的 prompt+completion 累计");
            Assert.Equal(1_800_000L, stat.TodayTotalTokens, "今日 Token 累计");
            Assert.Equal(6000L, stat.ElapsedMs, "耗时累计");
            var expectedCost = 2 * 1.2 + 8 * 0.6;
            Assert.True(Math.Abs(stat.EstimatedCost(profile) - expectedCost) < 1e-9, "累计费用估算");
            Assert.True(Math.Abs(stat.TodayEstimatedCost(profile) - expectedCost) < 1e-9, "今日费用估算");

            var reloaded = new UsageStore(dir, () => now);
            Assert.Equal(2, reloaded.Get(0).Requests, "重启后用量保留");

            now = now.AddDays(1);
            var nextDay = reloaded.Normalized();
            var day2 = nextDay[0];
            Assert.Equal(2, day2.Requests, "跨天后累计保留");
            Assert.Equal(0, day2.TodayRequests, "跨天后今日请求归零");
            Assert.Equal(0, day2.TodayTotalTokens, "跨天后今日 Token 归零");
            Assert.Equal(6000L, reloaded.Get(0).ElapsedMs, "累计耗时保留");

            reloaded.Record(0, new TokenUsage { PromptTokens = 100, CompletionTokens = 50 }, 500);
            Assert.Equal(3, reloaded.Get(0).Requests, "新一天请求延续累计");
            Assert.Equal(1, reloaded.Get(0).TodayRequests, "新一天今日请求为 1");
            Assert.Equal(150, reloaded.Get(0).TodayTotalTokens, "新一天今日 Token 为 150");

            reloaded.Reset(0);
            Assert.Equal(0, reloaded.Get(0).Requests, "单槽清零");
            Assert.Equal(0, reloaded.Get(0).TotalTokens, "单槽 Token 清零");

            reloaded.Record(1, new TokenUsage { PromptTokens = 10, CompletionTokens = 5 }, 100);
            reloaded.ResetAll();
            Assert.True(reloaded.Normalized().Count == 0, "全部清零后无记录");

            File.WriteAllText(reloaded.FilePath, "{ broken json");
            var corrupted = new UsageStore(dir, () => now);
            Assert.Equal(0, corrupted.Normalized().Count, "损坏文件按空统计处理");
            Assert.False(string.IsNullOrWhiteSpace(corrupted.LastLoadWarning), "损坏文件给出提示");
            Assert.True(Directory.GetFiles(dir, "usage_stats.json.corrupt-*").Length == 1, "损坏文件已备份");
        }
        finally
        {
            TestUtil.CleanDir(dir);
        }
        return Task.CompletedTask;
    }

    // ---------- 4. 响应解析与故障转移 ----------

    private static Task ParserAndFailover_UsageAndSelection()
    {
        var body = """
        {
          "choices": [ { "message": { "role": "assistant", "content": "你好" }, "finish_reason": "stop" } ],
          "usage": { "prompt_tokens": 123, "completion_tokens": 45, "total_tokens": 168 }
        }
        """;
        var parsed = ApiResponseParser.ParseChatSuccess(body);
        Assert.True(parsed.Success, "解析成功");
        Assert.Equal("你好", parsed.Content, "正文");
        Assert.True(parsed.Usage != null, "解析出 usage");
        Assert.Equal(123L, parsed.Usage!.PromptTokens, "prompt tokens");
        Assert.Equal(45L, parsed.Usage!.CompletionTokens, "completion tokens");
        Assert.Equal(168L, parsed.Usage!.TotalTokens, "total tokens");
        Assert.Equal(168L, parsed.Usage!.EffectiveTotal, "EffectiveTotal");

        var noUsage = ApiResponseParser.ParseChatSuccess("""{ "choices": [ { "message": { "content": "ok" } } ] }""");
        Assert.True(noUsage.Success, "无 usage 仍成功");
        Assert.Equal(0L, noUsage.Usage!.EffectiveTotal, "无 usage 为 0");

        var altUsage = ApiResponseParser.ParseChatSuccess("""{ "choices": [ { "message": { "content": "ok" } } ], "usage": { "input_tokens": 7, "output_tokens": 3 } }""");
        Assert.Equal(10L, altUsage.Usage!.EffectiveTotal, "input/output 字段求和");

        ApiException Api(int status) => new(ApiErrorKind.Api, "err", status);
        foreach (var status in new[] { 401, 402, 403, 429 })
        {
            Assert.True(ProfileFailover.IsEligible(Api(status)), $"HTTP {status} 应触发自动切换");
        }
        Assert.False(ProfileFailover.IsEligible(Api(500)), "HTTP 500 不自动切换");
        Assert.False(ProfileFailover.IsEligible(Api(400)), "HTTP 400 不自动切换");
        Assert.False(ProfileFailover.IsEligible(new ApiException(ApiErrorKind.Timeout, "timeout")), "超时不自动切换，按原接口重试");

        var cfg = new ApiProfile { ProviderId = ProviderPresets.CustomId, BaseUrl = "https://a.example/v1", ApiKey = "k1", Model = "m1", VisionEnabled = true };
        var unconfigured = ApiProfile.BlankCustom();
        var textOnly = new ApiProfile { ProviderId = ProviderPresets.CustomId, BaseUrl = "https://b.example/v1", ApiKey = "k2", Model = "m2", VisionEnabled = false };
        var vision = new ApiProfile { ProviderId = ProviderPresets.CustomId, BaseUrl = "https://c.example/v1", ApiKey = "k3", Model = "m3", VisionEnabled = true };
        var settings = new AppSettings
        {
            ApiProfiles = new List<ApiProfile> { cfg, unconfigured, textOnly, vision },
            ActiveSlot = 0
        }.Sanitized();

        Assert.Equal(3, ProfileFailover.PickNextSlot(settings, 0, hasImages: true), "有图片时跳过无视觉接口与未配置接口");
        Assert.Equal(2, ProfileFailover.PickNextSlot(settings, 0, hasImages: false), "纯文本任务可选无视觉接口");
        Assert.Equal(3, ProfileFailover.PickNextSlot(settings, 2, hasImages: false), "从第 3 套继续找下一套可用接口");
        Assert.Equal(0, ProfileFailover.PickNextSlot(settings, 3, hasImages: false), "循环回到第一个接口");
        var onlyOne = new AppSettings { ApiProfiles = new List<ApiProfile> { cfg } }.Sanitized();
        Assert.Equal(null, ProfileFailover.PickNextSlot(onlyOne, 0, hasImages: false), "只有一套可用接口时返回 null");
        return Task.CompletedTask;
    }

    // ---------- 5. 长期记忆与对话提示词 ----------

    private static Task ChatPrompt_MemoryDigestAndReport()
    {
        var now = DateTimeOffset.Now;
        var work = new Conversation
        {
            Id = "work1",
            Title = "整理桌面文件",
            Mode = AssistantMode.Work,
            UpdatedAt = now.AddMinutes(-10),
            Messages = new List<ChatMessage>
            {
                new() { Id = "wu1", Role = MessageRole.User, Content = "请把下载目录里的图片按日期归档", Status = MessageStatus.Done, Timestamp = now.AddMinutes(-10) },
                new()
                {
                    Id = "wa1", Role = MessageRole.Assistant, Content = "已经把 12 张图片按日期分好文件夹", Status = MessageStatus.Done, Timestamp = now.AddMinutes(-9),
                    Steps = new List<AgentStep>
                    {
                        new() { Index = 1, Thought = "先打开资源管理器", ActionType = AgentActions.Key, ActionSummary = "按下 Win+E", Result = "已按下 Win+E", Success = true, Timestamp = now.AddMinutes(-9) }
                    }
                }
            }
        };
        var chat = new Conversation
        {
            Id = "chat1",
            Title = "聊习惯",
            Mode = AssistantMode.Chat,
            UpdatedAt = now.AddMinutes(-5),
            Messages = new List<ChatMessage>
            {
                new() { Id = "cu1", Role = MessageRole.User, Content = "我喜欢简洁的步骤说明", Status = MessageStatus.Done, Timestamp = now.AddMinutes(-5) },
                new() { Id = "ca1", Role = MessageRole.Assistant, Content = "记住了，下次直接给可执行清单", Status = MessageStatus.Done, Timestamp = now.AddMinutes(-4) },
                new() { Id = "ca2", Role = MessageRole.Assistant, Content = "不应进入记忆的错误消息", Status = MessageStatus.Error, Timestamp = now.AddMinutes(-3) },
                new() { Id = "ca3", Role = MessageRole.Assistant, Content = "不应进入记忆的运行中消息", Status = MessageStatus.Running, Timestamp = now.AddMinutes(-2) }
            }
        };
        var current = new Conversation
        {
            Id = "chat-current",
            Title = "当前对话",
            Mode = AssistantMode.Chat,
            UpdatedAt = now,
            Messages = new List<ChatMessage>
            {
                new() { Id = "x1", Role = MessageRole.User, Content = "当前对话秘密不应出现在摘要", Status = MessageStatus.Done, Timestamp = now }
            }
        };
        var all = new List<Conversation> { work, chat, current };

        var stats = MemoryDigestBuilder.ComputeStats(all);
        Assert.Equal(1, stats.ChatConversations, "只有包含有效助手回复的对话才计入");
        Assert.Equal(2, stats.ChatMessages, "只统计有效对话消息（当前会话尚未有回复，不计入）");
        Assert.Equal(1, stats.WorkConversations, "工作会话数");
        Assert.Equal(1, stats.WorkTasks, "工作记录数");
        Assert.Equal(1, stats.WorkSteps, "操作观察步数");
        Assert.True(stats.HasAnyRecord, "存在可参考记录");
        Assert.Contains("段对话", stats.Compact(), "Compact 摘要");
        Assert.Contains("次操控记录", stats.Compact(), "Compact 含操控记录");

        var digest = MemoryDigestBuilder.BuildDigest(all, excludeConversationId: current.Id, excludeWorkConversationId: null, maxChars: 6000);
        Assert.Contains("【长期记忆", digest, "摘要标题");
        Assert.Contains("一、电脑操控记录", digest, "包含工作记录块");
        Assert.Contains("二、历史对话摘录", digest, "包含对话块");
        Assert.Contains("整理桌面文件", digest, "包含工作标题");
        Assert.Contains("按日期归档", digest, "包含任务内容");
        Assert.Contains("12 张图片", digest, "包含工作结果");
        Assert.Contains("喜欢简洁的步骤说明", digest, "包含有效对话消息");
        Assert.NotContains("不应进入记忆的错误消息", digest, "过滤 Error 消息");
        Assert.NotContains("不应进入记忆的运行中消息", digest, "过滤 Running 消息");
        Assert.NotContains("当前对话秘密不应出现在摘要", digest, "排除当前会话");

        var workContext = MemoryDigestBuilder.BuildWorkContext(work, "wa1");
        Assert.True(workContext != null, "工作上下文可生成");
        Assert.Contains("【本次正在讨论的工作记录】", workContext!, "工作上下文标题");
        Assert.Contains("请把下载目录里的图片按日期归档", workContext!, "工作上下文包含原任务");
        Assert.Contains("按日期归档", workContext, "工作上下文包含任务文本");
        Assert.Contains("Win+E", workContext, "工作上下文包含步骤");
        Assert.Contains("并不是实时屏幕", workContext, "明确提示不是实时屏幕");

        var reportPrompt = ChatPromptBuilder.BuildSystemPrompt(Array.Empty<AssetItem>(), digest, workContext, reportMode: true);
        Assert.Contains("个人观察报告", reportPrompt, "报告模式附加要求");
        Assert.Contains("总体印象", reportPrompt, "报告结构");
        Assert.Contains("不能操控电脑", reportPrompt, "对话模式不能操控电脑");
        Assert.Contains("整理桌面文件", reportPrompt, "报告提示词包含记忆");

        var normalPrompt = ChatPromptBuilder.BuildSystemPrompt(Array.Empty<AssetItem>(), null, null, reportMode: false);
        Assert.NotContains("个人观察报告", normalPrompt, "普通对话不附加报告要求");

        var asset = new AssetItem { Id = "asset1", Name = "表格", Kind = AssetKind.Text, Content = "A1=42；B1=星控", Category = "资料" };
        var refs = new List<AssetReference> { new() { Id = "asset1", Name = "表格" } };
        var userContent = ChatPromptBuilder.BuildCurrentUserContent("看看 @表格", new[] { asset }, Array.Empty<AttachmentRef>(), refs);
        Assert.Contains("A1=42；B1=星控", userContent, "引用资源内容展开");
        Assert.Contains("【引用资源：@表格", userContent, "引用资源标记");

        var conversation = new Conversation
        {
            Id = "chat2",
            Mode = AssistantMode.Chat,
            LinkedWorkConversationId = work.Id,
            LinkedWorkMessageId = "wa1",
            Messages = new List<ChatMessage>
            {
                new() { Id = "old-u", Role = MessageRole.User, Content = "之前的问题", Status = MessageStatus.Done, Timestamp = now.AddMinutes(-20) },
                new() { Id = "old-a", Role = MessageRole.Assistant, Content = "之前的回答", Status = MessageStatus.Done, Timestamp = now.AddMinutes(-19) },
                new() { Id = "current-u", Role = MessageRole.User, Content = "看看 @表格", Status = MessageStatus.Done, Timestamp = now }
            }
        };
        var messages = ChatPromptBuilder.BuildMessages(
            conversation,
            new List<Conversation> { work, chat, conversation },
            new[] { asset },
            currentUserMessageId: "current-u",
            currentUserText: userContent,
            currentImages: Array.Empty<LlmImage>(),
            reportMode: false);
        Assert.Equal("system", messages[0].Role, "首条为系统提示词");
        Assert.Contains("本次正在讨论的工作记录", messages[0].Text, "关联工作上下文注入系统提示词");
        Assert.Equal(4, messages.Count, "system + 历史 2 条 + 当前 user");
        Assert.Equal("之前的问题", messages[1].Text, "保留历史 user");
        Assert.Contains("A1=42；B1=星控", messages[^1].Text, "当前消息含展开后的资源内容");

        var opening = ChatPromptBuilder.BuildWorkChatOpening(work, "wa1");
        Assert.Contains("整理桌面文件", opening, "开场白提到任务标题");
        Assert.Contains("对话模式", opening, "开场白提示已切换对话模式");
        Assert.Contains("12 张图片", opening, "开场白包含结果摘要");
        return Task.CompletedTask;
    }

    // ---------- 6. 引擎控制 ----------

    private static async Task EngineControl_PauseResumeSteeringCancel()
    {
        var control = new EngineControl();
        Assert.False(control.IsPaused, "初始未暂停");
        control.Pause();
        Assert.True(control.IsPaused, "Pause 后为暂停");
        var wait = control.WaitIfPausedAsync(CancellationToken.None);
        await Task.Delay(60);
        Assert.False(wait.IsCompleted, "暂停期间等待不返回");
        control.Resume("先用快捷键试试");
        await wait.WaitAsync(TimeSpan.FromSeconds(2));
        Assert.False(control.IsPaused, "Resume 后恢复");
        var steering = control.ConsumeSteering();
        Assert.Equal("先用快捷键试试", steering, "补充指令可消费");
        Assert.Equal(null, control.ConsumeSteering(), "补充指令只消费一次");

        control.Pause();
        control.Resume("  ");
        Assert.Equal(null, control.ConsumeSteering(), "空白补充指令忽略");

        control.Resume(new string('长', 1000));
        var clipped = control.ConsumeSteering();
        Assert.True(clipped != null && clipped.Length <= 800, "补充指令最长 800 字");

        control.Pause();
        using var cts = new CancellationTokenSource();
        var canceledWait = control.WaitIfPausedAsync(cts.Token);
        control.Cancel();
        await Assert.ThrowsAsync<OperationCanceledException>(async () => await canceledWait, "Cancel 应解除暂停等待");
        Assert.False(control.IsPaused, "Cancel 后不处于暂停");
    }

    // ---------- 7. 引擎：暂停 + 补充指令 + 用量回调 ----------

    private static async Task Engine_PauseSteeringAndUsageCallback()
    {
        var control = new EngineControl();
        var profile = new ApiProfile { ProviderId = ProviderPresets.CustomId, BaseUrl = "https://example.test/v1", ApiKey = "k", Model = "m", VisionEnabled = false };
        var settings = new AppSettings { StepDelayMs = 0, ConfirmMode = ConfirmMode.Auto, MaxSteps = AppSettings.UnlimitedSteps }.Sanitized();
        var pausedSignal = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        var callTexts = new List<string>();
        var callCount = 0;
        var usageCalls = new List<(TokenUsage Usage, long Latency, int Slot, string Model)>();
        var steps = new List<AgentStep>();

        var conv = MakeWorkConversationForEngine("帮我打开记事本");

        Task<ModelCallResult> Complete(IReadOnlyList<LlmMessage> messages, CancellationToken ct)
        {
            callCount++;
            callTexts.Add(string.Join("\n---\n", messages.Select(m => m.Text)));
            if (callCount == 1)
            {
                control.Pause();
                pausedSignal.TrySetResult(true);
                return Task.FromResult(new ModelCallResult(profile,
                    new LlmCompletion("""{"thought":"点一下开始菜单","action":"click","args":{"x":100,"y":100}}""",
                        new TokenUsage { PromptTokens = 100, CompletionTokens = 20, TotalTokens = 120 }, 55), 1));
            }
            return Task.FromResult(new ModelCallResult(profile,
                new LlmCompletion("""{"action":"finish","args":{"message":"已按快捷键方式完成"}}""",
                    new TokenUsage { PromptTokens = 150, CompletionTokens = 30, TotalTokens = 180 }, 65), 1));
        }

        var ctx = MakeEngineContext(profile, settings, conv, steps,
            complete: Complete,
            control: control,
            onUsage: (p, usage, latency, slot) => usageCalls.Add((usage, latency, slot, p.Model)),
            // 空白界面 + 无控件、无截图：不触发防打转，专注验证暂停与补充指令
            observationFactory: () => new DesktopObservation { ScreenWidth = 1920, ScreenHeight = 1080, ForegroundTitle = "桌面" });

        var run = new AgentEngine().RunAsync(ctx, CancellationToken.None);
        await pausedSignal.Task.WaitAsync(TimeSpan.FromSeconds(2));
        await Task.Delay(120);
        Assert.False(run.IsCompleted, "暂停后引擎不应继续执行动作或请求模型");
        Assert.Equal(1, callCount, "暂停期间没有发出第二次模型请求");
        control.Resume("优先用快捷键，不要慢慢找菜单");
        var result = await run.WaitAsync(TimeSpan.FromSeconds(3));

        Assert.Equal(AgentRunStatus.Completed, result.Status, "继续后任务完成");
        Assert.Equal("已按快捷键方式完成", result.FinalText, "最终回复");
        Assert.Equal(2, callCount, "恢复后继续调用模型");
        Assert.Contains("用户补充指令", callTexts[1], "第二轮提示词包含补充指令小节");
        Assert.Contains("优先用快捷键，不要慢慢找菜单", callTexts[1], "补充指令原文注入");
        Assert.Contains("左键点击 (100, 100)", callTexts[1], "第二轮提示词包含已执行步骤");
        Assert.Equal(2, usageCalls.Count, "每次模型调用都回调用量");
        Assert.Equal(120L, usageCalls[0].Usage.TotalTokens, "第一次用量");
        Assert.Equal(55L, usageCalls[0].Latency, "第一次耗时");
        Assert.Equal(1, usageCalls[0].Slot, "第一次接口槽");
        Assert.Equal(180L, usageCalls[1].Usage.TotalTokens, "第二次用量");
        Assert.Equal(65L, usageCalls[1].Latency, "第二次耗时");
        Assert.Equal("m", usageCalls[1].Model, "回调携带实际使用的接口模型");
    }

    // ---------- 8. 引擎：防打转警告 + 自动暂停 ----------

    private static async Task Engine_StagnationWarnAndAutoPause()
    {
        var control = new EngineControl();
        var profile = new ApiProfile { ProviderId = ProviderPresets.CustomId, BaseUrl = "https://example.test/v1", ApiKey = "k", Model = "m", VisionEnabled = false };
        var settings = new AppSettings { StepDelayMs = 0, ConfirmMode = ConfirmMode.Auto, MaxSteps = AppSettings.UnlimitedSteps }.Sanitized();
        var calls = 0;
        var callTexts = new List<string>();
        var autoPaused = new TaskCompletionSource<(int Streak, int Step)>(TaskCreationOptions.RunContinuationsAsynchronously);
        var autoResumeCount = 0;
        var steps = new List<AgentStep>();
        var conv = MakeWorkConversationForEngine("一直点击同一个位置");

        Task<ModelCallResult> Complete(IReadOnlyList<LlmMessage> messages, CancellationToken ct)
        {
            calls++;
            callTexts.Add(string.Join("\n", messages.Select(m => m.Text)));
            var x = 200 + calls * 2;
            var json = calls <= 6
                ? $"{{\"thought\":\"再点一次\",\"action\":\"click\",\"args\":{{\"x\":{x},\"y\":200}}}}"
                : """{"action":"finish","args":{"message":"换个方法完成了"}}""";
            return Task.FromResult(new ModelCallResult(profile,
                new LlmCompletion(json, new TokenUsage { PromptTokens = 10, CompletionTokens = 5 }, 10), 0));
        }

        var obs = new DesktopObservation
        {
            ScreenWidth = 1920,
            ScreenHeight = 1080,
            ForegroundTitle = "记事本",
            UiElements = new List<string> { "[1] Button \"确定\" @ (100,100,50,30)" }
        };

        var ctx = MakeEngineContext(profile, settings, conv, steps,
            complete: Complete,
            control: control,
            onAutoPause: (streak, step) => autoPaused.TrySetResult((streak, step)),
            onAutoResume: () => autoResumeCount++,
            observationFactory: () => obs);

        var run = new AgentEngine().RunAsync(ctx, CancellationToken.None);
        var pausedInfo = await autoPaused.Task.WaitAsync(TimeSpan.FromSeconds(3));
        Assert.Equal(AgentEngine.StagnationPauseThreshold, pausedInfo.Streak, "达到 6 步无变化触发自动暂停");
        await Task.Delay(100);
        Assert.False(run.IsCompleted, "自动暂停后等待用户继续");
        Assert.Equal(6, calls, "自动暂停前没有发出第 7 次请求");
        Assert.True(callTexts[3].Contains("连续 3 步操作后界面完全没有变化", StringComparison.Ordinal), "第 4 次请求开始带防打转警告");
        Assert.True(callTexts[5].Contains("连续 5 步操作后界面完全没有变化", StringComparison.Ordinal), "第 6 次请求带当前连续无变化步数");

        control.Resume("确认继续，换一种方式");
        var result = await run.WaitAsync(TimeSpan.FromSeconds(3));
        Assert.Equal(AgentRunStatus.Completed, result.Status, "确认继续后完成");
        Assert.Equal(1, autoResumeCount, "触发一次自动恢复回调");
        Assert.Equal(7, calls, "恢复后发出第 7 次请求并完成");
        Assert.Contains("用户已确认继续", callTexts[6], "恢复后提示词提醒换方法");
        Assert.Contains("确认继续，换一种方式", callTexts[6], "恢复时补充指令注入");
        Assert.Contains("连续 6 步", callTexts[6], "恢复提示包含此前无变化步数");
    }

    private static Conversation MakeWorkConversationForEngine(string userText)
    {
        var now = DateTimeOffset.Now;
        return new Conversation
        {
            Id = "conv-engine",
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
        EngineControl control,
        Action<ApiProfile, TokenUsage, long, int>? onUsage = null,
        Action<int, int>? onAutoPause = null,
        Action? onAutoResume = null,
        Func<DesktopObservation>? observationFactory = null)
    {
        Func<DesktopObservation> factory = observationFactory ?? (() => new DesktopObservation { ScreenWidth = 1920, ScreenHeight = 1080 });
        return new AgentRunContext
        {
            Settings = settings,
            Profile = profile,
            Conversation = conv,
            AssistantMessageId = "a1",
            CurrentSteps = steps,
            Api = new ChatApiClient(),
            Desktop = new FakeDesktop(),
            CaptureObservation = _ => Task.FromResult(factory()),
            RequestConfirmation = (_, _) => Task.FromResult(true),
            OnVisionUnsupported = () => Task.CompletedTask,
            OnStep = step => steps.Add(step),
            Control = control,
            CompleteModel = complete,
            OnUsage = onUsage,
            OnAutoPause = onAutoPause,
            OnAutoResume = onAutoResume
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

    // ---------- 9. 点击落点反馈 ----------

    private static Task Desktop_ClickLandingFeedback()
    {
        var obs = new DesktopObservation
        {
            ScreenWidth = 500,
            ScreenHeight = 400,
            UiElements = new List<string>
            {
                "[1] Pane \"聊天区域\" @ (0,0,500,400)",
                "[2] Button \"发送\" @ (100,200,60,30) 中心(130,215)",
                "[3] Edit \"输入框\" @ (10,300,200,40)"
            }
        };
        var hitButton = WindowsDesktopController.DescribeClickTarget(obs, 120, 210);
        Assert.Contains("落点命中控件「发送」", hitButton, "坐标在按钮上应命中最小的按钮控件");
        var hitPane = WindowsDesktopController.DescribeClickTarget(obs, 450, 350);
        Assert.Contains("落点命中控件「聊天区域」", hitPane, "空白区域落在父容器上");
        var miss = WindowsDesktopController.DescribeClickTarget(obs, 900, 900);
        Assert.Contains("未命中", miss, "超出控件时提示未命中");
        var none = WindowsDesktopController.DescribeClickTarget(new DesktopObservation(), 10, 10);
        Assert.Contains("没有控件信息", none, "无控件列表时给出明确提示");
        return Task.CompletedTask;
    }
}