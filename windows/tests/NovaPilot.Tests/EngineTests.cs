using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;
using NovaPilot.Core;
using NovaPilot.Platform;

namespace NovaPilot.Tests;

internal static class EngineTests
{
    public static IEnumerable<TestCase> All()
    {
        yield return T("引擎：点击后完成，截图以 image_url 发给模型并记录步骤", Engine_ClickThenFinish);
        yield return T("引擎：multi_click 多次点击原样传给桌面控制器", Engine_MultiClickPreserved);
        yield return T("引擎：智能确认拒绝后不执行，并把拒绝反馈给模型", Engine_RiskyDeniedFeedsBack);
        yield return T("引擎：智能确认允许后执行并标记 Risky", Engine_RiskyAllowedExecutes);
        yield return T("引擎：接口不支持图片时自动降级为纯控件树模式", Engine_VisionFallback);
        yield return T("引擎：取消令牌触发随时停止", Engine_CancelStops);
        yield return T("引擎：无上限步数连续执行 8 步后完成", Engine_UnlimitedRunsManySteps);
        yield return T("引擎：有限步数达到上限后暂停", Engine_LimitedStopsAtLimit);
        yield return T("引擎：解析失败带反馈重试，3 次仍失败则报错", Engine_ParseFailureFeedbackAndLimit);
        yield return T("引擎：ask_user 返回等待用户状态", Engine_AskUserWaits);
        yield return T("引擎：401 直接报错且不重试", Engine_401StopsWithError);
        yield return T("API 客户端：测试连接与一键扫描模型（成功/404/401/缺 Key）", ApiClient_ConnectionAndModelScan);
        yield return T("输入模拟：已取消令牌在开始前立即中止，不发送任何输入", Input_CancelBeforeStart);
        yield return T("v1.1 引擎：think 规划记录并把计划反馈给下一步", Engine_ThinkPlanFeedback);
        yield return T("v1.1 引擎：web_search / web_fetch 工具结果回传模型", Engine_WebToolsFeedback);
        yield return T("v1.1 引擎：use_asset 读取文本资源与图片资源（下一轮附图）", Engine_UseAssetTextAndImage);
        yield return T("v1.1 引擎：view_image 按文件名找图并附带", Engine_ViewImageByName);
        yield return T("v1.1 引擎：get_clipboard / set_clipboard 协作外部工具", Engine_ClipboardTools);
        yield return T("v1.1 引擎：用户发图遇到不支持图片的模型时给出明确提示（不静默降级）", Engine_UserImageVisionUnsupportedMessage);
    }

    private static TestCase T(string name, Func<Task> run) => new(name, run);

    private sealed record StubResponse(int Status, string Body, int DelayMs = 0);

    private sealed record StubRequest(string Method, string Path, string Body, string Authorization);

    private sealed class ScriptedHttpServer : IDisposable
    {
        private readonly TcpListener _listener;
        private readonly CancellationTokenSource _cts = new();
        private readonly Queue<StubResponse> _scripts = new();
        private readonly List<StubRequest> _requests = new();
        private readonly object _gate = new();
        private readonly Task _acceptLoop;

        public int Port { get; }
        public string BaseUrl => $"http://127.0.0.1:{Port}/v1";

        public ScriptedHttpServer()
        {
            _listener = new TcpListener(IPAddress.Loopback, 0);
            _listener.Start();
            Port = ((IPEndPoint)_listener.LocalEndpoint).Port;
            _acceptLoop = Task.Run(AcceptLoopAsync);
        }

        public IReadOnlyList<StubRequest> Requests
        {
            get { lock (_gate) return _requests.ToList(); }
        }

        public void EnqueueReply(string content, int delayMs = 0) =>
            EnqueueRaw(200, ChatCompletionJson(content), delayMs);

        public void EnqueueChatError(int status, string message, int delayMs = 0) =>
            EnqueueRaw(status, JsonSerializer.Serialize(new { error = new { message } }), delayMs);

        public void EnqueueRaw(int status, string body, int delayMs = 0)
        {
            lock (_gate) _scripts.Enqueue(new StubResponse(status, body, delayMs));
        }

        private static string ChatCompletionJson(string content) => JsonSerializer.Serialize(new
        {
            id = "chatcmpl-test",
            @object = "chat.completion",
            choices = new[]
            {
                new
                {
                    index = 0,
                    message = new { role = "assistant", content },
                    finish_reason = "stop"
                }
            }
        });

        private async Task AcceptLoopAsync()
        {
            while (!_cts.IsCancellationRequested)
            {
                TcpClient client;
                try
                {
                    client = await _listener.AcceptTcpClientAsync(_cts.Token).ConfigureAwait(false);
                }
                catch
                {
                    break;
                }
                _ = Task.Run(() => HandleConnectionAsync(client));
            }
        }

        private async Task HandleConnectionAsync(TcpClient client)
        {
            try
            {
                using (client)
                using (var stream = client.GetStream())
                {
                    stream.ReadTimeout = 8000;
                    var headerBytes = new List<byte>();
                    var match = 0;
                    while (match < 4)
                    {
                        var b = stream.ReadByte();
                        if (b < 0) return;
                        headerBytes.Add((byte)b);
                        if (match == 0 || match == 2)
                            match = b == '\r' ? match + 1 : 0;
                        else
                            match = b == '\n' ? match + 1 : (b == '\r' ? 1 : 0);
                    }
                    var headers = Encoding.ASCII.GetString(headerBytes.ToArray());
                    var lines = headers.Split(new[] { "\r\n" }, StringSplitOptions.RemoveEmptyEntries);
                    if (lines.Length == 0) return;
                    var parts = lines[0].Split(' ');
                    var method = parts.Length > 0 ? parts[0] : "";
                    var path = parts.Length > 1 ? parts[1] : "";
                    var contentLength = 0;
                    var auth = "";
                    for (var i = 1; i < lines.Length; i++)
                    {
                        if (lines[i].StartsWith("Content-Length:", StringComparison.OrdinalIgnoreCase))
                        {
                            int.TryParse(lines[i]["Content-Length:".Length..].Trim(), out contentLength);
                        }
                        else if (lines[i].StartsWith("Authorization:", StringComparison.OrdinalIgnoreCase))
                        {
                            auth = lines[i]["Authorization:".Length..].Trim();
                        }
                    }
                    var bodyBytes = new byte[contentLength];
                    var read = 0;
                    while (read < contentLength)
                    {
                        var n = await stream.ReadAsync(bodyBytes.AsMemory(read, contentLength - read)).ConfigureAwait(false);
                        if (n <= 0) break;
                        read += n;
                    }
                    var body = Encoding.UTF8.GetString(bodyBytes, 0, read);
                    lock (_gate) _requests.Add(new StubRequest(method, path, body, auth));

                    StubResponse response;
                    lock (_gate)
                    {
                        response = _scripts.Count > 0
                            ? _scripts.Dequeue()
                            : new StubResponse(400, JsonSerializer.Serialize(new { error = new { message = "没有更多脚本响应" } }));
                    }
                    if (response.DelayMs > 0) await Task.Delay(response.DelayMs).ConfigureAwait(false);

                    var bodyOut = Encoding.UTF8.GetBytes(response.Body);
                    var reason = response.Status switch
                    {
                        200 => "OK",
                        400 => "Bad Request",
                        401 => "Unauthorized",
                        404 => "Not Found",
                        _ => "Status"
                    };
                    var head = $"HTTP/1.1 {response.Status} {reason}\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: {bodyOut.Length}\r\nConnection: close\r\n\r\n";
                    var headBytes = Encoding.ASCII.GetBytes(head);
                    await stream.WriteAsync(headBytes).ConfigureAwait(false);
                    await stream.WriteAsync(bodyOut).ConfigureAwait(false);
                    await stream.FlushAsync().ConfigureAwait(false);
                }
            }
            catch
            {
                // 测试桩忽略单连接异常（例如客户端取消导致连接关闭）
            }
        }

        public void Dispose()
        {
            try { _cts.Cancel(); } catch { }
            try { _listener.Stop(); } catch { }
            try { _acceptLoop.Wait(500); } catch { }
            _cts.Dispose();
        }
    }

    private sealed class FakeDesktop : IDesktopController
    {
        public List<AgentDecision> Executed { get; } = new();

        public Func<AgentDecision, ActionResult>? Handler { get; set; }

        public Task<ActionResult> ExecuteAsync(AgentDecision decision, DesktopObservation observation, CancellationToken ct)
        {
            lock (Executed) Executed.Add(decision);
            var result = Handler?.Invoke(decision) ?? ActionResult.Ok($"已执行 {decision.Action}");
            return Task.FromResult(result);
        }
    }

    private sealed class EngineHarness
    {
        public required ScriptedHttpServer Server { get; init; }
        public required AgentRunContext Context { get; init; }
        public required FakeDesktop Desktop { get; init; }
        public required ChatMessage ActiveMessage { get; init; }
        public required List<bool> VisionFlags { get; init; }
        public required List<ConfirmationRequest> Confirmations { get; init; }
        public int VisionUnsupportedCount { get; set; }
    }

    private sealed class HarnessOptions
    {
        public ConfirmMode ConfirmMode { get; init; } = ConfirmMode.Smart;
        public int MaxSteps { get; init; } = AppSettings.UnlimitedSteps;
        public Func<bool, DesktopObservation>? Observation { get; init; }
        public Func<ConfirmationRequest, CancellationToken, Task<bool>>? Confirm { get; init; }
        public FakeDesktop? Desktop { get; init; }
        public string? UserContent { get; init; }
        public List<AttachmentRef>? UserAttachments { get; init; }
        public IReadOnlyList<AssetItem>? Assets { get; init; }
        public IWebToolService? WebTools { get; init; }
        public Func<CancellationToken, Task<string>>? ReadClipboard { get; init; }
        public Func<string, CancellationToken, Task<bool>>? WriteClipboard { get; init; }
        public IEnumerable<string>? ExtraImageSearchDirectories { get; init; }
        public string DataDirectory { get; init; } = "";
    }

    private sealed class FakeWebTools : IWebToolService
    {
        public List<string> Queries { get; } = new();
        public List<string> Urls { get; } = new();
        public ToolResult SearchResult { get; set; } = ToolResult.Ok("搜索结果：示例标题\n链接：https://example.com/result\n摘要：示例摘要");
        public ToolResult FetchResult { get; set; } = ToolResult.Ok("网页正文：这是抓取到的详细资料。");

        public Task<ToolResult> SearchAsync(string query, CancellationToken ct)
        {
            Queries.Add(query);
            return Task.FromResult(SearchResult);
        }

        public Task<ToolResult> FetchAsync(string url, CancellationToken ct)
        {
            Urls.Add(url);
            return Task.FromResult(FetchResult);
        }
    }

    private static class TestImages
    {
        public static byte[] TinyPng() => TestUtil.TinyPngBytes();
    }

    private static EngineHarness NewHarness(ScriptedHttpServer server, HarnessOptions? options = null)
    {
        options ??= new HarnessOptions();
        var settings = new AppSettings
        {
            ApiProfiles = new List<ApiProfile>
            {
                new()
                {
                    ProviderId = ProviderPresets.CustomId,
                    BaseUrl = server.BaseUrl,
                    ApiKey = "sk-test-key",
                    Model = "test-model",
                    VisionEnabled = true,
                    Remark = "本地测试桩"
                }
            },
            ActiveSlot = 0,
            ConfirmMode = options.ConfirmMode,
            MaxSteps = options.MaxSteps,
            StepDelayMs = 0,
            RequestTimeoutSec = 15,
            Temperature = 0.2,
            AutoMinimize = false
        }.Sanitized();

        var conv = new Conversation { Title = "引擎测试" };
        conv.Messages.Add(new ChatMessage
        {
            Role = MessageRole.User,
            Content = options.UserContent ?? "帮我操作桌面",
            Attachments = options.UserAttachments ?? new List<AttachmentRef>()
        });
        var active = new ChatMessage { Role = MessageRole.Assistant, Status = MessageStatus.Running };
        conv.Messages.Add(active);

        var visionFlags = new List<bool>();
        var confirmations = new List<ConfirmationRequest>();
        var desktop = options.Desktop ?? new FakeDesktop();
        var obsFactory = options.Observation ?? (vision => new DesktopObservation
        {
            ScreenWidth = 1920,
            ScreenHeight = 1080,
            ScreenshotIncluded = vision,
            ScreenshotWidth = vision ? 960 : 0,
            ScreenshotHeight = vision ? 540 : 0,
            ScreenshotBase64 = vision ? "AAAA" : null,
            ForegroundTitle = "记事本 - 无标题",
            ForegroundProcess = "notepad.exe",
            VisibleWindows = { "记事本 - 无标题" }
        });

        EngineHarness? harness = null;
        var ctx = new AgentRunContext
        {
            Settings = settings,
            Profile = settings.ActiveProfile,
            Conversation = conv,
            AssistantMessageId = active.Id,
            CurrentSteps = active.Steps,
            Api = new ChatApiClient(),
            Desktop = desktop,
            CaptureObservation = vision =>
            {
                lock (visionFlags) visionFlags.Add(vision);
                return Task.FromResult(obsFactory(vision));
            },
            RequestConfirmation = (request, ct) =>
            {
                lock (confirmations) confirmations.Add(request);
                if (options.Confirm != null) return options.Confirm(request, ct);
                return Task.FromResult(true);
            },
            OnVisionUnsupported = () =>
            {
                if (harness != null) harness.VisionUnsupportedCount++;
                return Task.CompletedTask;
            },
            Assets = options.Assets ?? Array.Empty<AssetItem>(),
            DataDirectory = options.DataDirectory,
            WebTools = options.WebTools,
            ReadClipboard = options.ReadClipboard,
            WriteClipboard = options.WriteClipboard,
            ExtraImageSearchDirectories = options.ExtraImageSearchDirectories,
            OnStep = step => active.Steps.Add(step)
        };
        harness = new EngineHarness
        {
            Server = server,
            Context = ctx,
            Desktop = desktop,
            ActiveMessage = active,
            VisionFlags = visionFlags,
            Confirmations = confirmations
        };
        return harness;
    }

    private static JsonElement ParseBody(StubRequest request) => JsonDocument.Parse(request.Body).RootElement.Clone();

    private static string LastUserText(JsonElement body)
    {
        var messages = body.GetProperty("messages");
        var last = messages[messages.GetArrayLength() - 1];
        var content = last.GetProperty("content");
        if (content.ValueKind == JsonValueKind.String) return content.GetString() ?? "";
        if (content.ValueKind == JsonValueKind.Array)
        {
            var sb = new StringBuilder();
            foreach (var part in content.EnumerateArray())
            {
                if (part.TryGetProperty("text", out var t) && t.ValueKind == JsonValueKind.String) sb.Append(t.GetString());
            }
            return sb.ToString();
        }
        return "";
    }

    private static bool LastUserHasImage(JsonElement body) => LastUserImageUrls(body).Count > 0;

    private static List<string> LastUserImageUrls(JsonElement body)
    {
        var urls = new List<string>();
        var messages = body.GetProperty("messages");
        var last = messages[messages.GetArrayLength() - 1];
        if (!last.TryGetProperty("content", out var content) || content.ValueKind != JsonValueKind.Array) return urls;
        foreach (var part in content.EnumerateArray())
        {
            if (part.TryGetProperty("type", out var type) && type.GetString() == "image_url")
                urls.Add(part.GetProperty("image_url").GetProperty("url").GetString() ?? "");
        }
        return urls;
    }

    private static async Task Engine_ClickThenFinish()
    {
        using var server = new ScriptedHttpServer();
        server.EnqueueReply("""{"thought":"点击按钮","action":"click","args":{"x":100,"y":200}}""");
        server.EnqueueReply("""{"action":"finish","args":{"message":"任务完成啦"}}""");
        var h = NewHarness(server);

        var result = await new AgentEngine().RunAsync(h.Context, CancellationToken.None);
        Assert.Equal(AgentRunStatus.Completed, result.Status, "点击后 finish 应完成");
        Assert.Equal("任务完成啦", result.FinalText, "最终文案来自 finish");
        Assert.Equal(1, h.Desktop.Executed.Count, "桌面动作执行 1 次");
        var d = h.Desktop.Executed[0];
        Assert.Equal(AgentActions.Click, d.Action, "执行 click");
        Assert.Equal(100, d.GetInt("x"), "x 坐标传递");
        Assert.Equal(200, d.GetInt("y"), "y 坐标传递");

        Assert.Equal(2, h.ActiveMessage.Steps.Count, "实时步骤含 click 与 finish");
        Assert.Equal("click", h.ActiveMessage.Steps[0].ActionType, "步骤 1 为 click");
        Assert.True(h.ActiveMessage.Steps[0].Success, "步骤 1 成功");
        Assert.Contains("左键点击 (100, 200)", h.ActiveMessage.Steps[0].ActionSummary, "步骤 1 摘要");
        Assert.Equal(1, h.ActiveMessage.Steps[0].Index, "步骤编号从 1 开始");
        Assert.Equal("finish", h.ActiveMessage.Steps[1].ActionType, "步骤 2 为 finish");
        Assert.Equal(2, h.ActiveMessage.Steps[1].Index, "步骤编号递增");
        Assert.Equal(MessageStatus.Running, h.ActiveMessage.Status, "引擎不直接改消息终态（由上层负责）");

        var requests = server.Requests;
        Assert.Equal(2, requests.Count, "共 2 次模型请求");
        var first = requests[0];
        Assert.Equal("POST", first.Method, "使用 POST");
        Assert.Equal("/v1/chat/completions", first.Path, "请求路径");
        Assert.Equal("Bearer sk-test-key", first.Authorization, "Bearer 传递 API Key");
        var body1 = ParseBody(first);
        Assert.Equal("test-model", body1.GetProperty("model").GetString(), "model 字段");
        Assert.Equal(0.2, body1.GetProperty("temperature").GetDouble(), "temperature 字段");
        Assert.False(body1.GetProperty("stream").GetBoolean(), "stream=false");
        var msgs1 = body1.GetProperty("messages");
        Assert.Equal(3, msgs1.GetArrayLength(), "system + 历史 user + 当前观察");
        Assert.Equal("system", msgs1[0].GetProperty("role").GetString(), "首条 system");
        Assert.Equal("user", msgs1[1].GetProperty("role").GetString(), "历史用户消息");
        Assert.Equal("帮我操作桌面", msgs1[1].GetProperty("content").GetString(), "历史内容");
        Assert.True(LastUserHasImage(body1), "视觉开启时附带 image_url");
        var lastContent = msgs1[2].GetProperty("content");
        Assert.Equal("data:image/jpeg;base64,AAAA", lastContent[1].GetProperty("image_url").GetProperty("url").GetString(), "截图 data URL");
        Assert.Contains("帮我操作桌面", LastUserText(body1) + msgs1[1].GetProperty("content").GetString(), "请求包含用户目标");

        var body2 = ParseBody(requests[1]);
        var text2 = LastUserText(body2);
        Assert.Contains("【本轮已执行的步骤】", text2, "第二次请求包含步骤记录");
        Assert.Contains("左键点击 (100, 200)", text2, "第二次请求包含已执行点击");
        Assert.True(h.VisionFlags.SequenceEqual(new[] { true, true }), "每轮按视觉开关观察");
    }

    private static async Task Engine_MultiClickPreserved()
    {
        using var server = new ScriptedHttpServer();
        server.EnqueueReply("""{"thought":"边跑边用技能","action":"multi_click","args":{"x":320,"y":480,"count":8,"interval_ms":80}}""");
        server.EnqueueReply("""{"action":"finish","args":{"message":"连点完成"}}""");
        var h = NewHarness(server);

        var result = await new AgentEngine().RunAsync(h.Context, CancellationToken.None);
        Assert.Equal(AgentRunStatus.Completed, result.Status, "multi_click 后完成");
        Assert.Equal(1, h.Desktop.Executed.Count, "执行 1 次 multi_click");
        var d = h.Desktop.Executed[0];
        Assert.Equal(AgentActions.MultiClick, d.Action, "动作保持 multi_click");
        Assert.Equal(320, d.GetInt("x"), "x");
        Assert.Equal(480, d.GetInt("y"), "y");
        Assert.Equal(8, d.GetInt("count"), "连点次数 8 保留");
        Assert.Equal(80, d.GetInt("interval_ms"), "间隔 80ms 保留");
        Assert.Equal("左键连点 8 次 (320, 480)，间隔 80 ms", h.ActiveMessage.Steps[0].ActionSummary, "步骤显示多次点击信息");
    }

    private static async Task Engine_RiskyDeniedFeedsBack()
    {
        using var server = new ScriptedHttpServer();
        server.EnqueueReply("""{"thought":"发送消息","action":"key","args":{"keys":"Enter"}}""");
        server.EnqueueReply("""{"action":"finish","args":{"message":"已改用安全方式"}}""");
        var h = NewHarness(server, new HarnessOptions
        {
            ConfirmMode = ConfirmMode.Smart,
            Observation = _ => new DesktopObservation
            {
                ScreenWidth = 1920, ScreenHeight = 1080,
                ForegroundTitle = "微信", ForegroundProcess = "weixin.exe"
            },
            Confirm = (_, _) => Task.FromResult(false)
        });

        var result = await new AgentEngine().RunAsync(h.Context, CancellationToken.None);
        Assert.Equal(AgentRunStatus.Completed, result.Status, "拒绝后模型改用其他方式并完成");
        Assert.Equal(1, h.Confirmations.Count, "敏感按键触发一次确认");
        Assert.Contains("按 Enter", h.Confirmations[0].Reason, "确认原因说明聊天软件 Enter 风险");
        Assert.Contains("按键 Enter", h.Confirmations[0].ActionSummary, "确认框动作摘要");
        Assert.Equal(0, h.Desktop.Executed.Count, "被拒绝的操作不执行");
        Assert.Equal(2, h.ActiveMessage.Steps.Count, "拒绝记录 + finish 记录，共 2 步");
        Assert.Equal("key", h.ActiveMessage.Steps[0].ActionType, "拒绝记录保留动作类型");
        Assert.False(h.ActiveMessage.Steps[0].Success, "拒绝记录标记失败");
        Assert.True(h.ActiveMessage.Steps[0].Risky, "拒绝记录标记风险步骤");
        Assert.Contains("你拒绝了该操作，未执行", h.ActiveMessage.Steps[0].Result, "拒绝结果文案");
        Assert.Equal("finish", h.ActiveMessage.Steps[1].ActionType, "第二步为 finish");
        var secondText = LastUserText(ParseBody(server.Requests[1]));
        Assert.Contains("用户拒绝执行上一步操作", secondText, "拒绝后向模型反馈原因");
        Assert.Contains("按键 Enter", secondText, "反馈包含被拒绝的动作摘要");
    }

    private static async Task Engine_RiskyAllowedExecutes()
    {
        using var server = new ScriptedHttpServer();
        server.EnqueueReply("""{"action":"key","args":{"keys":"Alt+F4"}}""");
        server.EnqueueReply("""{"action":"finish","args":{"message":"关闭完成"}}""");
        var h = NewHarness(server, new HarnessOptions
        {
            ConfirmMode = ConfirmMode.Smart,
            Confirm = (_, _) => Task.FromResult(true)
        });

        var result = await new AgentEngine().RunAsync(h.Context, CancellationToken.None);
        Assert.Equal(AgentRunStatus.Completed, result.Status, "允许后完成");
        Assert.Equal(1, h.Confirmations.Count, "Alt+F4 触发确认");
        Assert.Contains("关闭窗口", h.Confirmations[0].Reason, "确认原因");
        Assert.Equal(1, h.Desktop.Executed.Count, "允许后执行");
        Assert.Equal("Alt+F4", h.Desktop.Executed[0].GetString("keys"), "按键参数传递");
        Assert.Equal(2, h.ActiveMessage.Steps.Count, "执行步骤 + finish 步骤");
        Assert.True(h.ActiveMessage.Steps[0].Risky, "步骤标记为 Risky");
        Assert.True(h.ActiveMessage.Steps[0].Success, "步骤成功");
    }

    private static async Task Engine_VisionFallback()
    {
        using var server = new ScriptedHttpServer();
        server.EnqueueChatError(400, "image input is not supported");
        server.EnqueueReply("""{"action":"finish","args":{"message":"纯文本模式完成"}}""");
        var h = NewHarness(server);

        var result = await new AgentEngine().RunAsync(h.Context, CancellationToken.None);
        Assert.Equal(AgentRunStatus.Completed, result.Status, "视觉降级后继续并完成");
        Assert.Equal(1, h.VisionUnsupportedCount, "通知上层关闭视觉一次");
        Assert.True(h.VisionFlags.SequenceEqual(new[] { true, false }), "降级后观察不再请求截图");
        Assert.Equal(2, h.ActiveMessage.Steps.Count, "降级提示步骤 + finish 步骤");
        Assert.Equal("vision_fallback", h.ActiveMessage.Steps[0].ActionType, "记录 vision_fallback 步骤");
        Assert.True(h.ActiveMessage.Steps[0].Success, "降级提示标记成功");
        Assert.Contains("已自动关闭视觉模式", h.ActiveMessage.Steps[0].Result, "步骤说明自动降级");

        var requests = server.Requests;
        Assert.Equal(2, requests.Count, "两次请求");
        var body1 = ParseBody(requests[0]);
        Assert.True(LastUserHasImage(body1), "首次请求附带截图");
        var body2 = ParseBody(requests[1]);
        Assert.False(LastUserHasImage(body2), "降级后请求不再携带图片");
        var text2 = LastUserText(body2);
        Assert.Contains("当前接口视觉模式已关闭", text2, "提示模型视觉已关闭");
        Assert.Contains("不支持图片输入", text2 + h.ActiveMessage.Steps[0].Result, "说明接口不支持图片");
    }

    private static async Task Engine_CancelStops()
    {
        using var server = new ScriptedHttpServer();
        server.EnqueueReply("""{"action":"click","args":{"x":1,"y":2}}""", delayMs: 900);
        var h = NewHarness(server);
        using var cts = new CancellationTokenSource(180);

        var result = await new AgentEngine().RunAsync(h.Context, cts.Token);
        Assert.Equal(AgentRunStatus.Stopped, result.Status, "取消后返回 Stopped");
        Assert.Contains("已手动停止任务", result.FinalText, "停止文案");
        Assert.Equal(0, h.Desktop.Executed.Count, "取消后不执行动作");
        Assert.Equal(0, h.ActiveMessage.Steps.Count, "取消后没有步骤记录");
    }

    private static async Task Engine_UnlimitedRunsManySteps()
    {
        using var server = new ScriptedHttpServer();
        for (var i = 0; i < 8; i++)
        {
            server.EnqueueReply($"{{\"action\":\"click\",\"args\":{{\"x\":{10 + i},\"y\":{20 + i}}}}}");
        }
        server.EnqueueReply("""{"action":"finish","args":{"message":"8 步完成"}}""");
        var h = NewHarness(server, new HarnessOptions { MaxSteps = AppSettings.UnlimitedSteps });

        var result = await new AgentEngine().RunAsync(h.Context, CancellationToken.None);
        Assert.Equal(AgentRunStatus.Completed, result.Status, "无上限模式可连续执行多步");
        Assert.Equal("8 步完成", result.FinalText, "最终文案");
        Assert.Equal(8, h.Desktop.Executed.Count, "连续执行 8 步动作");
        Assert.Equal(9, h.ActiveMessage.Steps.Count, "8 步动作 + finish");
        Assert.Equal(9, server.Requests.Count, "共 9 次模型请求");
    }

    private static async Task Engine_LimitedStopsAtLimit()
    {
        using var server = new ScriptedHttpServer();
        for (var i = 0; i < 7; i++)
        {
            server.EnqueueReply($"{{\"action\":\"click\",\"args\":{{\"x\":{i + 1},\"y\":{i + 2}}}}}");
        }
        var h = NewHarness(server, new HarnessOptions { MaxSteps = 5 });

        var result = await new AgentEngine().RunAsync(h.Context, CancellationToken.None);
        Assert.Equal(AgentRunStatus.StepLimit, result.Status, "有限步数达到上限后暂停");
        Assert.Contains("5 步上限", result.FinalText, "提示达到 5 步上限");
        Assert.Equal(5, h.Desktop.Executed.Count, "最多执行 5 步");
        Assert.Equal(5, server.Requests.Count, "达到上限后不再请求模型");
        Assert.Equal(5, h.ActiveMessage.Steps.Count, "记录 5 个步骤");
    }

    private static async Task Engine_ParseFailureFeedbackAndLimit()
    {
        using var server1 = new ScriptedHttpServer();
        server1.EnqueueReply("这不是 JSON");
        server1.EnqueueReply("""{"action":"finish","args":{"message":"重试成功"}}""");
        var h1 = NewHarness(server1);
        var r1 = await new AgentEngine().RunAsync(h1.Context, CancellationToken.None);
        Assert.Equal(AgentRunStatus.Completed, r1.Status, "一次解析失败后可重试成功");
        Assert.Equal("重试成功", r1.FinalText, "重试后的最终文案");
        Assert.Equal(2, h1.ActiveMessage.Steps.Count, "解析失败步骤 + finish 步骤");
        Assert.Equal("parse_error", h1.ActiveMessage.Steps[0].ActionType, "记录 parse_error");
        Assert.False(h1.ActiveMessage.Steps[0].Success, "parse_error 标记失败");
        var request2 = ParseBody(server1.Requests[1]);
        Assert.Contains("无法解析为动作", LastUserText(request2), "第二次请求附带解析失败反馈");

        using var server2 = new ScriptedHttpServer();
        server2.EnqueueReply("坏一");
        server2.EnqueueReply("坏二");
        server2.EnqueueReply("坏三");
        server2.EnqueueReply("""{"action":"finish","args":{"message":"不应到达"}}""");
        var h2 = NewHarness(server2);
        var r2 = await new AgentEngine().RunAsync(h2.Context, CancellationToken.None);
        Assert.Equal(AgentRunStatus.Error, r2.Status, "连续 3 次解析失败应报错");
        Assert.Contains("连续 3 次", r2.FinalText, "错误文案说明连续 3 次");
        Assert.Equal(3, server2.Requests.Count, "3 次失败后停止请求");
        Assert.Equal(3, h2.ActiveMessage.Steps.Count, "记录 3 条 parse_error");
        Assert.Equal(0, h2.Desktop.Executed.Count, "没有执行任何动作");
    }

    private static async Task Engine_AskUserWaits()
    {
        using var server = new ScriptedHttpServer();
        server.EnqueueReply("""{"action":"ask_user","args":{"question":"请先手动登录账号"}}""");
        var h = NewHarness(server);
        var result = await new AgentEngine().RunAsync(h.Context, CancellationToken.None);
        Assert.Equal(AgentRunStatus.WaitingUser, result.Status, "ask_user 返回 WaitingUser");
        Assert.Equal("请先手动登录账号", result.FinalText, "返回问题文本");
        Assert.Equal(1, h.ActiveMessage.Steps.Count, "记录询问步骤");
        Assert.Equal("ask_user", h.ActiveMessage.Steps[0].ActionType, "步骤类型");
        Assert.Equal(0, h.Desktop.Executed.Count, "不执行桌面动作");
    }

    private static async Task Engine_401StopsWithError()
    {
        using var server = new ScriptedHttpServer();
        server.EnqueueChatError(401, "invalid api key");
        var h = NewHarness(server);
        var result = await new AgentEngine().RunAsync(h.Context, CancellationToken.None);
        Assert.Equal(AgentRunStatus.Error, result.Status, "401 返回 Error");
        Assert.Contains("API Key 无效或已过期（HTTP 401）", result.FinalText, "401 中文错误");
        Assert.Contains("invalid api key", result.FinalText, "附带服务端信息");
        Assert.Equal(1, server.Requests.Count, "401 不重试");
        Assert.Equal(0, h.Desktop.Executed.Count, "不执行动作");
        Assert.Equal(0, h.ActiveMessage.Steps.Count, "不记录动作步骤");
    }

    private static async Task ApiClient_ConnectionAndModelScan()
    {
        using var server = new ScriptedHttpServer();
        var api = new ChatApiClient();
        var profile = new ApiProfile
        {
            ProviderId = ProviderPresets.CustomId,
            BaseUrl = server.BaseUrl,
            ApiKey = "sk-scan-key",
            Model = "test-model"
        };

        // 测试连接成功
        server.EnqueueReply("连接成功");
        var ok = await api.TestConnectionAsync(profile, 15);
        Assert.True(ok.Success, "测试连接应成功：" + ok.Message);
        Assert.Contains("连接成功", ok.Message, "回显模型回复");
        Assert.Contains("test-model", ok.Message, "包含模型名");
        Assert.True(ok.LatencyMs >= 0, "延迟时间非负");
        var connReq = server.Requests[0];
        Assert.Equal("/v1/chat/completions", connReq.Path, "测试连接请求地址");
        Assert.Equal("Bearer sk-scan-key", connReq.Authorization, "测试连接携带 Key");
        Assert.Contains("请只回复四个字：连接成功", connReq.Body, "测试连接发送极短提示");

        // 扫描模型成功（模型为空时允许扫描）
        server.EnqueueRaw(200, """{"object":"list","data":[{"id":"z-model"},{"id":"a-model"},{"id":"a-model"}]}""");
        var scanProfile = profile with { Model = "" };
        var scan = await api.ListModelsAsync(scanProfile, 15);
        Assert.True(scan.Success, "扫描模型成功：" + scan.Message);
        Assert.Equal("a-model,z-model", string.Join(",", scan.Models), "模型排序去重");
        Assert.Contains("扫描到 2 个模型", scan.Message, "扫描数量提示");
        Assert.Equal<object?>(null, scan.HttpStatus, "成功时无错误状态码");
        var modelsReq = server.Requests[1];
        Assert.Equal("GET", modelsReq.Method, "扫描模型使用 GET");
        Assert.Equal("/v1/models", modelsReq.Path, "模型列表地址补全 /v1/models");
        Assert.Equal("Bearer sk-scan-key", modelsReq.Authorization, "扫描携带 Key");

        // 404：提示该服务未提供 /models
        server.EnqueueRaw(404, """{"error":{"message":"not found"}}""");
        var notFound = await api.ListModelsAsync(scanProfile, 15);
        Assert.False(notFound.Success, "404 应失败");
        Assert.Contains("未提供 /models", notFound.Message, "404 提示手动填写模型");
        Assert.Equal(404, notFound.HttpStatus, "返回 HTTP 404");

        // 401：提示 Key 无效
        server.EnqueueChatError(401, "bad scan key");
        var unauthorized = await api.ListModelsAsync(scanProfile, 15);
        Assert.False(unauthorized.Success, "401 应失败");
        Assert.Contains("API Key 无效或已过期（HTTP 401）", unauthorized.Message, "401 中文提示");
        Assert.Contains("bad scan key", unauthorized.Message, "401 服务端信息");
        Assert.Equal(401, unauthorized.HttpStatus, "返回 HTTP 401");

        // 缺少 Key：不发请求
        var before = server.Requests.Count;
        var noKey = await api.ListModelsAsync(scanProfile with { ApiKey = "" }, 15);
        Assert.False(noKey.Success, "缺 Key 失败");
        Assert.Equal("请先填写 API Key", noKey.Message, "缺 Key 提示");
        Assert.Equal(before, server.Requests.Count, "缺 Key 不发网络请求");

        var connNoKey = await api.TestConnectionAsync(profile with { ApiKey = " " }, 15);
        Assert.False(connNoKey.Success, "缺 Key 测试连接失败");
        Assert.Equal("请先填写 API Key", connNoKey.Message, "测试连接缺 Key 提示");
    }

    private static async Task Engine_ThinkPlanFeedback()
    {
        using var server = new ScriptedHttpServer();
        server.EnqueueReply("""{"thought":"先规划","action":"think","args":{"note":"先搜索资料，再整理成表格给用户"}}""");
        server.EnqueueReply("""{"action":"finish","args":{"message":"规划并完成"}}""");
        var h = NewHarness(server, new HarnessOptions { UserContent = "帮我整理资料" });

        var result = await new AgentEngine().RunAsync(h.Context, CancellationToken.None);
        Assert.Equal(AgentRunStatus.Completed, result.Status, "think 后可继续完成");
        Assert.Equal(0, h.Desktop.Executed.Count, "think 不操作桌面");
        Assert.Equal(2, h.ActiveMessage.Steps.Count, "步骤 = think + finish");
        Assert.Equal(AgentActions.Think, h.ActiveMessage.Steps[0].ActionType, "步骤类型 think");
        Assert.True(h.ActiveMessage.Steps[0].Success, "think 成功");
        Assert.Contains("思考与规划", h.ActiveMessage.Steps[0].ActionSummary, "think 摘要");
        Assert.Contains("先搜索资料", h.ActiveMessage.Steps[0].Result, "步骤记录计划内容");
        Assert.Equal(0, h.Confirmations.Count, "think 不弹确认");

        var requests = server.Requests;
        Assert.Equal(2, requests.Count, "共 2 次模型请求");
        var body1 = ParseBody(requests[0]);
        var sys = body1.GetProperty("messages")[0].GetProperty("content").GetString() ?? "";
        Assert.Contains("web_search", sys, "系统提示列出联网搜索");
        Assert.Contains("use_asset", sys, "系统提示列出资源库工具");
        Assert.Contains("个人资源库", sys, "系统提示说明资源库");
        Assert.Contains("豆包", sys, "系统提示说明可借用豆包等工具");

        var text2 = LastUserText(ParseBody(requests[1]));
        Assert.Contains("【你的思考/计划】", text2, "第二轮把计划作为反馈带入");
        Assert.Contains("先搜索资料，再整理成表格给用户", text2, "反馈包含计划全文");
    }

    private static async Task Engine_WebToolsFeedback()
    {
        using var server = new ScriptedHttpServer();
        server.EnqueueReply("""{"thought":"先查资料","action":"web_search","args":{"query":"Nova 升级 内容"}}""");
        server.EnqueueReply("""{"action":"web_fetch","args":{"url":"https://example.com/page"}}""");
        server.EnqueueReply("""{"action":"finish","args":{"message":"资料整理完成"}}""");
        var fake = new FakeWebTools();
        var h = NewHarness(server, new HarnessOptions { WebTools = fake });

        var result = await new AgentEngine().RunAsync(h.Context, CancellationToken.None);
        Assert.Equal(AgentRunStatus.Completed, result.Status, "搜索与读网页后完成");
        Assert.Equal(0, h.Desktop.Executed.Count, "联网工具不操作桌面");
        Assert.Equal(0, h.Confirmations.Count, "只读联网工具不弹确认");
        Assert.Equal("Nova 升级 内容", string.Join(",", fake.Queries), "web_search 关键词传递");
        Assert.Equal("https://example.com/page", string.Join(",", fake.Urls), "web_fetch 地址传递");
        Assert.Equal(3, h.ActiveMessage.Steps.Count, "步骤 = 搜索 + 读网页 + finish");
        Assert.Equal(AgentActions.WebSearch, h.ActiveMessage.Steps[0].ActionType, "步骤 1 为 web_search");
        Assert.True(h.ActiveMessage.Steps[0].Success, "web_search 成功");
        Assert.Contains("示例标题", h.ActiveMessage.Steps[0].Result, "步骤记录搜索结果");
        Assert.Equal(AgentActions.WebFetch, h.ActiveMessage.Steps[1].ActionType, "步骤 2 为 web_fetch");
        Assert.True(h.ActiveMessage.Steps[1].Success, "web_fetch 成功");

        var r1 = LastUserText(ParseBody(server.Requests[1]));
        Assert.Contains("【web_search 工具返回】", r1, "第二轮带上搜索工具返回");
        Assert.Contains("示例摘要", r1, "搜索摘要进入模型上下文");
        var r2 = LastUserText(ParseBody(server.Requests[2]));
        Assert.Contains("【web_fetch 工具返回】", r2, "第三轮带上网页正文");
        Assert.Contains("抓取到的详细资料", r2, "网页正文进入模型上下文");
    }

    private static async Task Engine_UseAssetTextAndImage()
    {
        var dir = TestUtil.NewTempDir("engine-assets");
        try
        {
            var png = TestUtil.WriteTinyPng(dir, "封面.png");
            var assets = new List<AssetItem>
            {
                new() { Id = "t1", Name = "周报模板", Category = "写作", Kind = AssetKind.Text, Content = "本周完成：Nova 升级" },
                new() { Id = "i1", Name = "封面参考", Category = "设计", Kind = AssetKind.Image, ImagePath = png, Content = "蓝色科技风" }
            };
            using var server = new ScriptedHttpServer();
            server.EnqueueReply("""{"action":"use_asset","args":{"name":"周报模板"}}""");
            server.EnqueueReply("""{"action":"use_asset","args":{"name":"封面参考"}}""");
            server.EnqueueReply("""{"action":"finish","args":{"message":"已按资源完成"}}""");
            var h = NewHarness(server, new HarnessOptions { Assets = assets, DataDirectory = dir });

            var result = await new AgentEngine().RunAsync(h.Context, CancellationToken.None);
            Assert.Equal(AgentRunStatus.Completed, result.Status, "调用文本和图片资源后完成");
            Assert.Equal(0, h.Desktop.Executed.Count, "资源工具不操作桌面");
            Assert.Equal(3, h.ActiveMessage.Steps.Count, "步骤 = 文本资源 + 图片资源 + finish");
            Assert.Equal(AgentActions.UseAsset, h.ActiveMessage.Steps[0].ActionType, "步骤 1 为 use_asset");
            Assert.True(h.ActiveMessage.Steps[0].Success, "读取文本资源成功");
            Assert.Contains("调用资源库：周报模板", h.ActiveMessage.Steps[0].ActionSummary, "步骤摘要显示资源名");
            Assert.True(h.ActiveMessage.Steps[1].Success, "读取图片资源成功");

            var r1 = LastUserText(ParseBody(server.Requests[1]));
            Assert.Contains("【use_asset 资源「周报模板」的完整内容】", r1, "第二轮包含文本资源内容");
            Assert.Contains("本周完成：Nova 升级", r1, "文本资源正文进入模型上下文");
            var r2 = LastUserText(ParseBody(server.Requests[2]));
            Assert.Contains("图片已随下一轮观察附带", r2, "第三轮提示图片资源已附带");
            var urls = LastUserImageUrls(ParseBody(server.Requests[2]));
            Assert.Equal(2, urls.Count, "第三轮附带图片资源图 + 屏幕截图");
            Assert.True(urls[0].StartsWith("data:image/png;base64,", StringComparison.Ordinal), "图片资源以 PNG data URL 放在前面");
            Assert.Equal("data:image/jpeg;base64,AAAA", urls[1], "屏幕截图仍为 JPEG 放在最后");
        }
        finally
        {
            TestUtil.CleanDir(dir);
        }
    }

    private static async Task Engine_ViewImageByName()
    {
        var dir = TestUtil.NewTempDir("engine-viewimg");
        try
        {
            TestUtil.WriteTinyPng(dir, "任务图.png");
            using var server = new ScriptedHttpServer();
            server.EnqueueReply("""{"action":"view_image","args":{"path":"任务图.png"}}""");
            server.EnqueueReply("""{"action":"finish","args":{"message":"看清图片并完成"}}""");
            var h = NewHarness(server, new HarnessOptions
            {
                DataDirectory = dir,
                ExtraImageSearchDirectories = new[] { dir }
            });

            var result = await new AgentEngine().RunAsync(h.Context, CancellationToken.None);
            Assert.Equal(AgentRunStatus.Completed, result.Status, "view_image 后完成");
            Assert.Equal(AgentActions.ViewImage, h.ActiveMessage.Steps[0].ActionType, "步骤为 view_image");
            Assert.True(h.ActiveMessage.Steps[0].Success, "按文件名找到图片");
            Assert.Contains("查看图片：任务图.png", h.ActiveMessage.Steps[0].ActionSummary, "摘要显示图片名");
            Assert.Equal(2, server.Requests.Count, "共 2 次请求");
            var urls = LastUserImageUrls(ParseBody(server.Requests[1]));
            Assert.Equal(2, urls.Count, "下一轮附带找到的图片 + 屏幕截图");
            Assert.True(urls[0].StartsWith("data:image/png;base64,", StringComparison.Ordinal), "找到的图片以 PNG 发出");
        }
        finally
        {
            TestUtil.CleanDir(dir);
        }
    }

    private static async Task Engine_ClipboardTools()
    {
        using var server = new ScriptedHttpServer();
        server.EnqueueReply("""{"action":"get_clipboard","args":{}}""");
        server.EnqueueReply("""{"action":"set_clipboard","args":{"text":"请把结果粘贴到浏览器"}}""");
        server.EnqueueReply("""{"action":"finish","args":{"message":"协作完成"}}""");
        var written = new List<string>();
        var h = NewHarness(server, new HarnessOptions
        {
            ReadClipboard = _ => Task.FromResult("来自豆包的答复：这是整理好的资料"),
            WriteClipboard = (text, _) => { written.Add(text); return Task.FromResult(true); }
        });

        var result = await new AgentEngine().RunAsync(h.Context, CancellationToken.None);
        Assert.Equal(AgentRunStatus.Completed, result.Status, "剪贴板工具后完成");
        Assert.Equal(0, h.Desktop.Executed.Count, "剪贴板工具不操作桌面");
        Assert.Equal(0, h.Confirmations.Count, "智能模式下剪贴板工具不弹确认");
        Assert.Equal(3, h.ActiveMessage.Steps.Count, "步骤 = 读剪贴板 + 写剪贴板 + finish");
        Assert.Equal(AgentActions.GetClipboard, h.ActiveMessage.Steps[0].ActionType, "步骤 1 get_clipboard");
        Assert.Contains("来自豆包的答复", h.ActiveMessage.Steps[0].Result, "步骤记录剪贴板内容");
        Assert.Equal(AgentActions.SetClipboard, h.ActiveMessage.Steps[1].ActionType, "步骤 2 set_clipboard");
        Assert.Equal("请把结果粘贴到浏览器", string.Join("", written), "写入剪贴板的文字正确");
        var r1 = LastUserText(ParseBody(server.Requests[1]));
        Assert.Contains("【get_clipboard 返回的剪贴板文字】", r1, "第二轮带上剪贴板内容");
        Assert.Contains("这是整理好的资料", r1, "剪贴板正文进入模型上下文");
        var r2 = LastUserText(ParseBody(server.Requests[2]));
        Assert.Contains("已把 10 个字符写入剪贴板", r2, "第三轮确认写入剪贴板");
    }

    private static async Task Engine_UserImageVisionUnsupportedMessage()
    {
        var dir = TestUtil.NewTempDir("engine-userimg");
        try
        {
            var png = TestUtil.WriteTinyPng(dir, "用户图.png");
            using var server = new ScriptedHttpServer();
            server.EnqueueChatError(400, "image_url is not supported by this model");
            var h = NewHarness(server, new HarnessOptions
            {
                UserContent = "把图片上的按钮点了",
                UserAttachments = new List<AttachmentRef>
                {
                    new() { FileName = "用户图.png", LocalPath = png, MimeType = "image/png", Source = "user" }
                }
            });

            var result = await new AgentEngine().RunAsync(h.Context, CancellationToken.None);
            Assert.Equal(AgentRunStatus.Error, result.Status, "用户发图 + 模型不支持图片应报错");
            Assert.Contains("当前接口或模型不支持图片输入", result.FinalText, "给出明确的中文原因");
            Assert.Contains("支持视觉的模型", result.FinalText, "提示切换视觉模型");
            Assert.Contains("image_url is not supported", result.FinalText, "附带服务端原始信息");
            Assert.Equal(1, server.Requests.Count, "不再自动降级重试");
            Assert.Equal(0, h.VisionUnsupportedCount, "不触发截图降级回调");
            Assert.Equal(0, h.Desktop.Executed.Count, "不执行任何桌面动作");
            Assert.Equal(0, h.ActiveMessage.Steps.Count, "不记录动作步骤");
            Assert.Contains("data:image/png;base64,", server.Requests[0].Body, "用户附图以 PNG data URL 随请求发送");
        }
        finally
        {
            TestUtil.CleanDir(dir);
        }
    }

    private static Task Input_CancelBeforeStart()
    {
        using var cts = new CancellationTokenSource();
        cts.Cancel();
        Assert.Throws<OperationCanceledException>(
            () => InputSimulator.Click(10, 10, "left", 20, 2000, cts.Token),
            "已取消的多次点击应立即中止");
        Assert.Throws<OperationCanceledException>(
            () => InputSimulator.Drag(10, 10, 20, 20, 1000, cts.Token),
            "已取消的拖拽应立即中止");
        return Task.CompletedTask;
    }
}