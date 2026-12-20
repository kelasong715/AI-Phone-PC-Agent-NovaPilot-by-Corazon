using System.Text.Json;
using NovaPilot.Core;
using NovaPilot.Services;

namespace NovaPilot.Tests;

internal static class CoreTests
{
    public static IEnumerable<TestCase> All()
    {
        yield return T("默认配置：DeepSeek 官方预填、无上限步数、最多 6 套", Defaults_DeepSeekAndUnlimited);
        yield return T("接口管理：最多 6 套、自定义备注、切换与删除", Profiles_ManageRemarkAndSwitch);
        yield return T("设置清洗：步数/延迟/超时/温度范围", Settings_SanitizeRanges);
        yield return T("Base URL 规范化：对话与模型地址", Url_NormalizeAndEndpoints);
        yield return T("Base URL 校验：空/协议/查询参数/合法地址", Url_Validate);
        yield return T("接口响应解析：对话正文、错误、截断、拒绝", ApiParser_ChatResponses);
        yield return T("模型列表解析：多种格式、去重排序与错误", ApiParser_ModelList);
        yield return T("动作解析：click/多击别名/代码块包裹/坐标校验", Decision_ClickAndWrapping);
        yield return T("动作解析：multi_click 次数与间隔", Decision_MultiClick);
        yield return T("动作解析：其余动作与参数校验", Decision_OtherActions);
        yield return T("安全策略：自动/逐步/智能确认与敏感场景", SafetyPolicy_AllModes);
        yield return T("提示词构建：坐标空间、历史裁剪与视觉提示", PromptBuilder_HistoryObservation);
        yield return T("桌面观察：坐标空间与上下文文本", Observation_CoordSpace);
        yield return T("请求负载与配置校验：图文消息、温度开关、错误映射", ApiClient_PayloadAndErrors);
        yield return T("v1.1 动作解析与安全策略：think/搜索/资源库/图片/剪贴板", Decision_V11ToolsAndSafety);
        yield return T("v1.1 图片支持与图片名识别：加载校验、文件名/路径/资源名解析", ImageSupport_LoadAndResolveByText);
        yield return T("v1.1 提示词与多模态负载：附图、@资源展开、资源目录与多图 image_url", PromptBuilder_ImagesAssetsAndMultiImagePayload);
        yield return T("v1.1 资源引用解析：@名称边界、最长优先与去重", AssetRefs_ResolveBoundaries);
    }

    private static TestCase T(string name, Action run) => new(name, () => { run(); return Task.CompletedTask; });

    private static void Defaults_DeepSeekAndUnlimited()
    {
        var settings = new AppSettings().Sanitized();
        Assert.Equal(1, settings.ApiProfiles.Count, "默认应有 1 套接口");
        var p = settings.ActiveProfile;
        Assert.Equal(ProviderPresets.DeepSeekId, p.ProviderId, "默认服务商应为 DeepSeek");
        Assert.Equal("https://api.deepseek.com/v1", p.BaseUrl, "默认 Base URL");
        Assert.Equal("deepseek-flash", p.Model, "默认模型应为 deepseek-flash");
        Assert.Equal("", p.ApiKey, "默认不带 API Key");
        Assert.Equal("", p.Remark, "默认不带预置备注");
        Assert.True(p.VisionEnabled, "默认开启视觉");
        Assert.Equal("接口 1", p.DisplayName(0), "未填备注时显示 接口 N");
        Assert.False(p.IsConfigured, "未填 Key 时不应视为已配置");
        Assert.Equal(AppSettings.UnlimitedSteps, settings.MaxSteps, "默认步数应为 0（无上限）");
        Assert.Equal(ConfirmMode.Smart, settings.ConfirmMode, "默认智能确认");
        Assert.Equal(6, AppSettings.MaxProfiles, "最多 6 套接口");
        Assert.Equal("https://api.deepseek.com/v1/chat/completions", p.Endpoint, "官方默认 Endpoint");
        Assert.Equal("deepseek-flash", ProviderPresets.DeepSeekDefaultModel, "默认模型常量");
        Assert.Equal("deepseek-v4-pro", ProviderPresets.DeepSeekProModel, "Pro 模型常量");

        var configured = p with { ApiKey = "sk-abc123" };
        Assert.True(configured.IsConfigured, "填写 Key 后应视为已配置");
        Assert.False((configured with { Model = " " }).IsConfigured, "缺少模型不应视为已配置");
        Assert.False((configured with { BaseUrl = "" }).IsConfigured, "缺少 Base URL 不应视为已配置");
    }

    private static void Profiles_ManageRemarkAndSwitch()
    {
        var s = new AppSettings().Sanitized();
        for (var i = 0; i < 10; i++) s = s.AddProfile();
        Assert.Equal(6, s.ApiProfiles.Count, "最多只能保留 6 套接口");
        Assert.Equal(6, s.AddProfile().ApiProfiles.Count, "超过 6 套后 AddProfile 应无效果");

        var longRemark = "  " + new string('甲', 30) + "  ";
        s = s.WithSlot(1, ApiProfile.BlankCustom() with
        {
            ProviderId = "deepseek",
            BaseUrl = " https://api.deepseek.com/v1 ",
            ApiKey = " sk-test ",
            Model = " deepseek-flash ",
            Remark = longRemark
        });
        var p1 = s.Profile(1);
        Assert.Equal(24, p1.Remark.Length, "备注应截断到 24 字");
        Assert.Equal("甲", p1.Remark[..1], "备注内容应保留");
        Assert.Equal(p1.Remark, p1.DisplayName(1), "有备注时显示备注");
        Assert.Equal("接口 3", s.Profile(2).DisplayName(2), "无备注时显示接口序号");
        Assert.Equal("https://api.deepseek.com/v1", p1.BaseUrl, "Base URL 已去空白");
        Assert.Equal("sk-test", p1.ApiKey, "Key 已去空白");
        Assert.Equal("deepseek-flash", p1.Model, "模型已去空白");
        Assert.Equal("deepseek", p1.ProviderId, "已知服务商保留");

        var unknownProvider = s.WithSlot(2, ApiProfile.BlankCustom() with { ProviderId = "unknown-x" }).Profile(2);
        Assert.Equal(ProviderPresets.CustomId, unknownProvider.ProviderId, "未知服务商归一为自定义");

        var switched = s.SwitchToSlot(3);
        Assert.Equal(3, switched.ActiveSlot, "SwitchToSlot 应切换当前接口");
        Assert.Equal(3, switched.SwitchToSlot(99).ActiveSlot, "越界切换保持当前接口");
        var s1 = s.SwitchToSlot(1);
        Assert.Equal(1, s1.ActiveSlot, "切到接口 2");

        var afterRemoveBefore = s1.SwitchToSlot(2).RemoveProfile(0);
        Assert.Equal(5, afterRemoveBefore.ApiProfiles.Count, "删除后剩 5 套");
        Assert.Equal(1, afterRemoveBefore.ActiveSlot, "删除当前接口之前的槽位时 ActiveSlot 前移");

        var two = new AppSettings { ApiProfiles = new List<ApiProfile> { new(), new() }, ActiveSlot = 1 }.Sanitized();
        var afterRemoveCurrent = two.RemoveProfile(1);
        Assert.Equal(1, afterRemoveCurrent.ApiProfiles.Count, "只剩 1 套");
        Assert.Equal(0, afterRemoveCurrent.ActiveSlot, "删除当前接口后回落到相邻槽位");
        Assert.Equal(1, afterRemoveCurrent.RemoveProfile(0).ApiProfiles.Count, "最后一套接口不可删除");
        Assert.Equal("接口 1", afterRemoveCurrent.Profile(0).DisplayName(0), "剩余接口显示正常");
    }

    private static void Settings_SanitizeRanges()
    {
        Assert.Equal(0, new AppSettings { MaxSteps = -5 }.Sanitized().MaxSteps, "负数步数归一为无上限");
        Assert.Equal(5, new AppSettings { MaxSteps = 1 }.Sanitized().MaxSteps, "低于最小有限步数钳制为 5");
        Assert.Equal(5, new AppSettings { MaxSteps = 3 }.Sanitized().MaxSteps, "步数 3 钳制为 5");
        Assert.Equal(30, new AppSettings { MaxSteps = 30 }.Sanitized().MaxSteps, "有限步数保留");
        Assert.Equal(60, new AppSettings { MaxSteps = 999 }.Sanitized().MaxSteps, "步数上限 60");

        var s = new AppSettings { StepDelayMs = -100, RequestTimeoutSec = 1, Temperature = 9 }.Sanitized();
        Assert.Equal(0, s.StepDelayMs, "步骤延迟下限 0");
        Assert.Equal(15, s.RequestTimeoutSec, "超时下限 15 秒");
        Assert.Equal(1.0, s.Temperature, "温度上限 1.0");
        var s2 = new AppSettings { StepDelayMs = 99999, RequestTimeoutSec = 9999, Temperature = -3 }.Sanitized();
        Assert.Equal(3000, s2.StepDelayMs, "步骤延迟上限 3000");
        Assert.Equal(300, s2.RequestTimeoutSec, "超时上限 300 秒");
        Assert.Equal(0.0, s2.Temperature, "温度下限 0.0");

        var emptyList = new AppSettings { ApiProfiles = new List<ApiProfile>() }.Sanitized();
        Assert.Equal(1, emptyList.ApiProfiles.Count, "空接口列表应回退到默认 1 套");
        Assert.Equal(ProviderPresets.DeepSeekId, emptyList.ApiProfiles[0].ProviderId, "空列表回退后仍是 DeepSeek 默认");
        var withNull = new AppSettings { ApiProfiles = new List<ApiProfile> { null! } }.Sanitized();
        Assert.Equal(1, withNull.ApiProfiles.Count, "非法空元素替换为 1 套空白自定义接口");
        Assert.Equal(ProviderPresets.CustomId, withNull.ApiProfiles[0].ProviderId, "空元素归一为自定义空白接口");
        Assert.Equal(0, withNull.ActiveSlot, "ActiveSlot 钳制到有效范围");
    }

    private static void Url_NormalizeAndEndpoints()
    {
        Assert.Equal("https://api.deepseek.com", UrlNormalizer.NormalizeBase(" https://api.deepseek.com/ "), "去首尾空白和尾部斜杠");
        Assert.Equal("https://api.example.com/v1", UrlNormalizer.NormalizeBase("api.example.com/v1"), "缺少协议自动补 https");
        Assert.Equal("", UrlNormalizer.NormalizeBase("   "), "空串仍为空");

        var cases = new (string Input, string Chat, string Models)[]
        {
            ("https://api.deepseek.com", "https://api.deepseek.com/v1/chat/completions", "https://api.deepseek.com/v1/models"),
            ("https://api.deepseek.com/v1", "https://api.deepseek.com/v1/chat/completions", "https://api.deepseek.com/v1/models"),
            ("https://api.deepseek.com/v1/", "https://api.deepseek.com/v1/chat/completions", "https://api.deepseek.com/v1/models"),
            ("https://x.com/v1/chat/completions", "https://x.com/v1/chat/completions", "https://x.com/v1/models"),
            ("api.example.com/v1", "https://api.example.com/v1/chat/completions", "https://api.example.com/v1/models"),
            ("http://127.0.0.1:18765/v1", "http://127.0.0.1:18765/v1/chat/completions", "http://127.0.0.1:18765/v1/models"),
            ("https://x.com/custom", "https://x.com/custom/chat/completions", "https://x.com/custom/models")
        };
        foreach (var c in cases)
        {
            Assert.Equal(c.Chat, UrlNormalizer.ChatEndpoint(c.Input), $"ChatEndpoint({c.Input})");
            Assert.Equal(c.Models, UrlNormalizer.ModelsEndpoint(c.Input), $"ModelsEndpoint({c.Input})");
        }
        Assert.Equal("", UrlNormalizer.ChatEndpoint(""), "空地址 ChatEndpoint 为空");
        Assert.Equal("", UrlNormalizer.ModelsEndpoint("   "), "空地址 ModelsEndpoint 为空");
        Assert.True(UrlNormalizer.IsInsecureHttp("http://192.168.1.2:8080/v1"), "http 应识别为非加密");
        Assert.False(UrlNormalizer.IsInsecureHttp("https://api.deepseek.com/v1"), "https 不应识别为非加密");
    }

    private static void Url_Validate()
    {
        Assert.Equal("Base URL 不能为空", UrlNormalizer.Validate(""), "空地址提示");
        Assert.Equal("Base URL 不能为空", UrlNormalizer.Validate(null), "null 地址提示");
        Assert.Equal("Base URL 只支持 http:// 或 https://", UrlNormalizer.Validate("ftp://example.com/v1"), "ftp 拒绝");
        Assert.Equal("Base URL 只支持 http:// 或 https://", UrlNormalizer.Validate("file:///c:/x"), "file 拒绝");
        Assert.Contains("不能包含 ? 查询参数", UrlNormalizer.Validate("https://example.com/v1?key=abc") ?? "", "查询参数拒绝");
        Assert.Contains("不能包含 ? 查询参数", UrlNormalizer.Validate("https://example.com/v1#frag") ?? "", "片段拒绝");
        Assert.Equal<object?>(null, UrlNormalizer.Validate("https://api.deepseek.com/v1"), "合法 https 地址");
        Assert.Equal<object?>(null, UrlNormalizer.Validate("http://127.0.0.1:8080/v1"), "合法 http 地址");
        Assert.Equal<object?>(null, UrlNormalizer.Validate("api.example.com/v1"), "无协议合法地址自动补全后通过");
    }

    private static void ApiParser_ChatResponses()
    {
        var ok = ApiResponseParser.ParseChatSuccess("""{"choices":[{"message":{"role":"assistant","content":" 你好 "},"finish_reason":"stop"}]}""");
        Assert.True(ok.Success, "标准回复应解析成功");
        Assert.Equal("你好", ok.Content, "content 去空白");
        Assert.Equal("stop", ok.FinishReason, "finish_reason 保留");

        var parts = ApiResponseParser.ParseChatSuccess("""{"choices":[{"message":{"content":[{"type":"text","text":"A"},{"type":"text","text":" B "}]}}]}""");
        Assert.True(parts.Success, "数组 content 应拼接成功");
        Assert.Equal("A\nB", parts.Content, "数组 content 按行拼接");

        var err = ApiResponseParser.ParseChatSuccess("""{"error":{"message":"额度不足"}}""");
        Assert.False(err.Success, "错误响应应失败");
        Assert.Equal("额度不足", err.Error, "提取 error.message");
        Assert.False(err.Retryable, "带 error 字段的响应不重试");

        var badJson = ApiResponseParser.ParseChatSuccess("<html>502 Bad Gateway</html>");
        Assert.False(badJson.Success, "非 JSON 响应失败");
        Assert.Contains("不是合法 JSON", badJson.Error, "提示非 JSON");
        Assert.True(badJson.Retryable, "非 JSON 响应允许重试");

        var length = ApiResponseParser.ParseChatSuccess("""{"choices":[{"message":{"content":""},"finish_reason":"length"}]}""");
        Assert.False(length.Success, "空内容 + length 失败");
        Assert.Contains("长度限制", length.Error, "提示长度截断");
        Assert.True(length.Retryable, "length 可重试");

        var filtered = ApiResponseParser.ParseChatSuccess("""{"choices":[{"message":{"content":null},"finish_reason":"content_filter"}]}""");
        Assert.False(filtered.Success, "content_filter 失败");
        Assert.Contains("内容安全策略", filtered.Error, "提示安全策略");

        var refusal = ApiResponseParser.ParseChatSuccess("""{"choices":[{"message":{"content":null,"refusal":"我不能帮助"}}]}""");
        Assert.False(refusal.Success, "refusal 失败");
        Assert.Contains("模型拒绝回答：我不能帮助", refusal.Error, "返回 refusal 文本");
        Assert.False(refusal.Retryable, "refusal 不重试");

        var empty = ApiResponseParser.ParseChatSuccess("""{"choices":[{"message":{"content":"   "}}]}""");
        Assert.False(empty.Success, "空内容失败");
        Assert.True(empty.Retryable, "空内容可重试");

        var missing = ApiResponseParser.ParseChatSuccess("""{"foo":"bar"}""");
        Assert.False(missing.Success, "缺少 choices 失败");
        Assert.Contains("缺少 choices", missing.Error, "提示缺少 choices");

        Assert.Equal("bad", ApiResponseParser.ExtractErrorMessage("""{"error":{"message":"bad"}}""", "fb"), "嵌套错误信息");
        Assert.Equal("m", ApiResponseParser.ExtractErrorMessage("""{"message":"m"}""", "fb"), "顶层 message");
        Assert.Equal("fb", ApiResponseParser.ExtractErrorMessage("<html>500</html>", "fb"), "HTML 错误页回退 fallback");
        Assert.Equal("oops", ApiResponseParser.ExtractErrorMessage("oops", "fb"), "纯文本错误直接返回");
        Assert.Equal("", ApiResponseParser.ExtractErrorMessage("   ", ""), "空响应且无 fallback 时返回空串");
        Assert.Equal("abcd…", ApiResponseParser.Truncate("abcdef", 4), "截断加省略号");
        Assert.Equal("abcd", ApiResponseParser.Truncate("abcd", 4), "等长不截断");
    }

    private static void ApiParser_ModelList()
    {
        var r1 = ApiResponseParser.ParseModelList("""{"object":"list","data":[{"id":"b"},{"id":"A"},{"id":"b"},{"model":"c"}]}""");
        Assert.True(r1.Success, "标准 data 列表解析成功");
        Assert.Equal("A,b,c", string.Join(",", r1.Models), "去重并按字母排序");

        var r2 = ApiResponseParser.ParseModelList("""{"models":["z","x"]}""");
        Assert.True(r2.Success, "models 字段解析成功");
        Assert.Equal("x,z", string.Join(",", r2.Models), "models 字段排序");

        var r3 = ApiResponseParser.ParseModelList("""["qwen-plus","deepseek-v4-pro"]""");
        Assert.True(r3.Success, "顶层数组解析成功");
        Assert.Equal("deepseek-v4-pro,qwen-plus", string.Join(",", r3.Models), "顶层数组排序");

        var r4 = ApiResponseParser.ParseModelList("""{"data":{"models":[{"name":"m1"},{"id":"m2"}]}}""");
        Assert.True(r4.Success, "data.models 嵌套解析成功");
        Assert.Equal("m1,m2", string.Join(",", r4.Models), "嵌套列表去重排序");

        var empty = ApiResponseParser.ParseModelList("""{"data":[]}""");
        Assert.False(empty.Success, "空列表失败");
        Assert.Contains("为空", empty.Error, "提示列表为空");

        var err = ApiResponseParser.ParseModelList("""{"error":{"message":"unauthorized"}}""");
        Assert.False(err.Success, "错误响应失败");
        Assert.Equal("unauthorized", err.Error, "提取错误信息");

        var notJson = ApiResponseParser.ParseModelList("<html>hi</html>");
        Assert.False(notJson.Success, "非 JSON 失败");
        Assert.Contains("不是合法 JSON", notJson.Error, "提示非 JSON");

        var emptyBody = ApiResponseParser.ParseModelList("  ");
        Assert.False(emptyBody.Success, "空响应失败");
        Assert.Contains("空内容", emptyBody.Error, "提示空内容");
    }

    private static void Decision_ClickAndWrapping()
    {
        var wrapped = DecisionParser.Parse("好的，下一步：\n```json\n{\"thought\":\"点击按钮\",\"action\":\"click\",\"args\":{\"x\":\"120\",\"y\":240,\"button\":\"右键\",\"count\":3,\"interval_ms\":20}}\n```\n希望有帮助");
        Assert.True(wrapped.Success, "代码块包裹的 JSON 应能解析：" + wrapped.Error);
        var d = wrapped.Decision!;
        Assert.Equal(AgentActions.Click, d.Action, "action=click");
        Assert.Equal("点击按钮", d.Thought, "thought 解析");
        Assert.Equal(120, d.GetInt("x"), "字符串坐标转整数");
        Assert.Equal(240, d.GetInt("y"), "y 坐标");
        Assert.Equal("right", d.GetString("button"), "右键归一为 right");
        Assert.Equal(3, d.GetInt("count"), "count 保留");
        Assert.Equal(50, d.GetInt("interval_ms"), "interval_ms 下限 50");
        Assert.Contains("右键连点 3 次 (120, 240)", d.Summary, "Summary 描述多次点击");
        Assert.Equal("right", d.GetString("button"), "button 字段存在");

        var tap = DecisionParser.Parse("""{"action":"tap","args":{"x":10,"y":20}}""");
        Assert.True(tap.Success, "tap 别名应解析");
        Assert.Equal(AgentActions.Click, tap.Decision!.Action, "tap -> click");
        Assert.Equal(1, tap.Decision.GetInt("count"), "默认点击 1 次");
        Assert.Equal("left", tap.Decision.GetString("button"), "默认左键");
        Assert.Contains("左键点击 (10, 20)", tap.Decision.Summary, "单击描述");

        var dbl = DecisionParser.Parse("""{"action":"double_click","args":{"x":5,"y":6}}""");
        Assert.True(dbl.Success, "double_click 别名应解析");
        Assert.Equal(2, dbl.Decision!.GetInt("count"), "双击自动 count=2");
        Assert.Contains("连点 2 次", dbl.Decision.Summary, "双击描述为连点 2 次");

        var dblFlag = DecisionParser.Parse("""{"action":"click","args":{"x":5,"y":6,"double":"true"}}""");
        Assert.True(dblFlag.Success, "double 字符串 true 应识别");
        Assert.Equal(2, dblFlag.Decision!.GetInt("count"), "double=true 时 count=2");

        var neg = DecisionParser.Parse("""{"action":"click","args":{"x":-1,"y":6}}""");
        Assert.False(neg.Success, "负坐标应失败");
        Assert.Contains("不能为负数", neg.Error, "提示负坐标");

        var missingY = DecisionParser.Parse("""{"action":"click","args":{"x":5}}""");
        Assert.False(missingY.Success, "缺少 y 应失败");
        Assert.Contains("缺少整数参数 y", missingY.Error, "提示缺少 y");

        var count0 = DecisionParser.Parse("""{"action":"click","args":{"x":5,"y":6,"count":0}}""");
        Assert.False(count0.Success, "click count=0 应失败");
        Assert.Contains("1~10", count0.Error, "提示 click count 范围");

        var count11 = DecisionParser.Parse("""{"action":"click","args":{"x":5,"y":6,"count":11}}""");
        Assert.False(count11.Success, "click count=11 应失败");

        var badButton = DecisionParser.Parse("""{"action":"click","args":{"x":5,"y":6,"button":"侧键"}}""");
        Assert.True(badButton.Success, "未知按键回退左键");
        Assert.Equal("left", badButton.Decision!.GetString("button"), "未知按键归一 left");
    }

    private static void Decision_MultiClick()
    {
        var mc = DecisionParser.Parse("""{"thought":"连点加技能","action":"multi_click","args":{"x":10,"y":20,"times":5,"interval_ms":9999}}""");
        Assert.True(mc.Success, "multi_click 解析成功：" + mc.Error);
        Assert.Equal(AgentActions.MultiClick, mc.Decision!.Action, "action=multi_click");
        Assert.Equal(5, mc.Decision.GetInt("count"), "times 别名映射到 count");
        Assert.Equal(2000, mc.Decision.GetInt("interval_ms"), "interval_ms 上限 2000");
        Assert.Equal("左键连点 5 次 (10, 20)，间隔 2000 ms", mc.Decision.Summary, "multi_click Summary");

        var mc2 = DecisionParser.Parse("""{"action":"multiclick","args":{"x":11,"y":22,"count":20,"interval_ms":50}}""");
        Assert.True(mc2.Success, "multiclick 别名与边界值应成功");
        Assert.Equal(20, mc2.Decision!.GetInt("count"), "count=20 合法");
        Assert.Equal(50, mc2.Decision.GetInt("interval_ms"), "interval_ms=50 合法");

        var noCount = DecisionParser.Parse("""{"action":"multi_click","args":{"x":1,"y":2}}""");
        Assert.False(noCount.Success, "缺少 count 应失败");
        Assert.Contains("count（连续点击次数", noCount.Error, "提示需要 count");

        var tooMany = DecisionParser.Parse("""{"action":"multi_click","args":{"x":1,"y":2,"count":21}}""");
        Assert.False(tooMany.Success, "count=21 应失败");
        Assert.Contains("1~20", tooMany.Error, "提示 1~20 范围");

        var zero = DecisionParser.Parse("""{"action":"multi_click","args":{"x":1,"y":2,"count":0}}""");
        Assert.False(zero.Success, "count=0 应失败");

        var noCoord = DecisionParser.Parse("""{"action":"multi_click","args":{"count":3}}""");
        Assert.False(noCoord.Success, "缺少坐标应失败");
        Assert.Contains("缺少整数参数 x", noCoord.Error, "提示缺少 x");
    }

    private static void Decision_OtherActions()
    {
        var move = Dec("""{"action":"move","args":{"x":30,"y":40}}""");
        Assert.Equal(AgentActions.Move, move.Action, "move");
        Assert.Contains("移动鼠标到 (30, 40)", move.Summary, "move Summary");

        var drag = Dec("""{"action":"drag","args":{"from_x":1,"from_y":2,"to_x":3,"to_y":4,"duration_ms":10}}""");
        Assert.Equal(100, drag.GetInt("duration_ms"), "drag duration 下限 100");
        Assert.Contains("从 (1, 2) 拖拽到 (3, 4)", drag.Summary, "drag Summary");

        var scrollUp = Dec("""{"action":"scroll_up","args":{"x":5,"y":6}}""");
        Assert.Equal(AgentActions.Scroll, scrollUp.Action, "scroll_up 归一 scroll");
        Assert.Equal(3, scrollUp.GetInt("clicks"), "scroll_up 默认 3 格");
        Assert.Contains("向上滚动 3 格", scrollUp.Summary, "向上滚动描述");

        var scrollDown = Dec("""{"action":"scroll_down","args":{"x":5,"y":6,"amount":5}}""");
        Assert.Equal(-5, scrollDown.GetInt("clicks"), "scroll_down 取负");
        Assert.Contains("向下滚动 5 格", scrollDown.Summary, "向下滚动描述");

        Assert.False(DecisionParser.Parse("""{"action":"scroll","args":{"x":5,"y":6}}""").Success, "scroll 缺少滚动量应失败");
        Assert.False(DecisionParser.Parse("""{"action":"scroll","args":{"x":5,"y":6,"clicks":0}}""").Success, "scroll 0 应失败");
        var scrollBig = DecisionParser.Parse("""{"action":"scroll","args":{"x":5,"y":6,"clicks":31}}""");
        Assert.False(scrollBig.Success, "scroll 超出 30 应失败");
        Assert.Contains("-30~30", scrollBig.Error, "提示滚动范围");

        var type = Dec("""{"action":"type_text","args":{"content":"你好 Nova"}}""");
        Assert.Equal(AgentActions.Type, type.Action, "type_text 别名");
        Assert.Equal("你好 Nova", type.GetString("text"), "content 映射到 text");
        Assert.Contains("输入文字「你好 Nova」", type.Summary, "type Summary");
        Assert.False(DecisionParser.Parse("""{"action":"type","args":{"text":""}}""").Success, "空文本应失败");
        var longType = DecisionParser.Parse("{\"action\":\"type\",\"args\":{\"text\":\"" + new string('a', 5001) + "\"}}");
        Assert.False(longType.Success, "超长文本应失败");
        Assert.Contains("5000", longType.Error, "提示长度上限");

        var key = Dec("""{"action":"key_combo","args":{"keys":"Ctrl + Shift + Esc"}}""");
        Assert.Equal(AgentActions.Key, key.Action, "key_combo 别名");
        Assert.Equal("Ctrl+Shift+Esc", key.GetString("keys"), "按键组合去空格并规范化");
        Assert.Equal("按键 Ctrl+Shift+Esc", key.Summary, "key Summary");
        Assert.False(DecisionParser.Parse("""{"action":"press_key","args":{"keys":"   "}}""").Success, "空按键应失败");

        var ct = Dec("""{"action":"click_element","args":{"text":" 确定 ","double":true}}""");
        Assert.Equal(AgentActions.ClickText, ct.Action, "click_element 别名");
        Assert.Equal("确定", ct.GetString("text"), "控件文字去空白");
        Assert.Equal(2, ct.GetInt("count"), "click_text double=true -> 2");
        Assert.Contains("点击文字为「确定」的控件", ct.Summary, "click_text Summary");
        Assert.False(DecisionParser.Parse("""{"action":"click_text","args":{"text":"  "}}""").Success, "空白控件文字失败");

        var app = Dec("""{"action":"open_app","args":{"app":"notepad","args":"-x"}}""");
        Assert.Equal(AgentActions.OpenApp, app.Action, "open_app");
        Assert.Equal("notepad", app.GetString("target"), "app 别名映射 target");
        Assert.Equal("-x", app.GetString("args"), "args 保留");
        Assert.False(DecisionParser.Parse("""{"action":"open_app","args":{}}""").Success, "缺少应用目标失败");

        var url = Dec("""{"action":"open_url","args":{"href":"https://example.com/a b"}}""");
        Assert.Equal(AgentActions.OpenUrl, url.Action, "open_url");
        Assert.Equal("https://example.com/a%20b", url.GetString("url"), "url 规范化为 AbsoluteUri");
        var badUrl = DecisionParser.Parse("""{"action":"open_url","args":{"url":"file:///C:/Windows"}}""");
        Assert.False(badUrl.Success, "非 http/https 网址应拒绝");
        Assert.Contains("只允许 http:// 或 https://", badUrl.Error, "提示协议限制");
        Assert.False(DecisionParser.Parse("""{"action":"open_url","args":{"url":"javascript:alert(1)"}}""").Success, "javascript 协议拒绝");

        var wait = Dec("""{"action":"sleep","args":{"seconds":2}}""");
        Assert.Equal(AgentActions.Wait, wait.Action, "sleep 别名");
        Assert.Equal(2000, wait.GetInt("ms"), "seconds 转 ms");
        Assert.False(DecisionParser.Parse("""{"action":"wait","args":{"ms":50}}""").Success, "等待时间过短失败");
        Assert.False(DecisionParser.Parse("""{"action":"wait","args":{"ms":15001}}""").Success, "等待时间过长失败");

        var ask = Dec("""{"action":"clarify","args":{"message":"请确认要打开哪个文件"}}""");
        Assert.Equal(AgentActions.AskUser, ask.Action, "clarify 别名");
        Assert.Equal("请确认要打开哪个文件", ask.GetString("question"), "message 映射 question");
        Assert.False(DecisionParser.Parse("""{"action":"ask_user","args":{}}""").Success, "缺少问题文本失败");

        var finishDefault = Dec("""{"action":"done","args":{}}""");
        Assert.Equal(AgentActions.Finish, finishDefault.Action, "done 别名");
        Assert.Equal("任务已完成", finishDefault.GetString("message"), "finish 默认文案");
        var finish = Dec("""{"action":"finish","args":{"summary":"全部完成啦"}}""");
        Assert.Equal("全部完成啦", finish.GetString("message"), "summary 映射 message");

        Assert.False(DecisionParser.Parse("").Success, "空回复失败");
        Assert.Contains("空内容", DecisionParser.Parse("").Error, "空回复提示");
        Assert.False(DecisionParser.Parse("这里没有 JSON").Success, "无 JSON 失败");
        Assert.Contains("没有找到 JSON 对象", DecisionParser.Parse("这里没有 JSON").Error, "提示缺少 JSON");
        Assert.False(DecisionParser.Parse("{not valid json}").Success, "非法 JSON 失败");
        Assert.Contains("JSON 解析失败", DecisionParser.Parse("{not valid json}").Error, "提示 JSON 解析失败");
        Assert.False(DecisionParser.Parse("""{"thought":"x"}""").Success, "缺少 action 失败");
        Assert.Contains("缺少 action 字段", DecisionParser.Parse("""{"thought":"x"}""").Error, "提示缺少 action");
        var unknown = DecisionParser.Parse("""{"action":"fly","args":{}}""");
        Assert.False(unknown.Success, "未知动作失败");
        Assert.Contains("不支持的动作", unknown.Error, "提示不支持的动作");
        var badArgs = DecisionParser.Parse("""{"action":"click","args":[1,2]}""");
        Assert.False(badArgs.Success, "args 为数组应失败");
        Assert.Contains("args 必须是 JSON 对象", badArgs.Error, "提示 args 类型");
        var typeAlias = DecisionParser.Parse("""{"type":"tap","args":{"x":7,"y":8}}""");
        Assert.True(typeAlias.Success, "type 字段可作为 action 别名");
        Assert.Equal(AgentActions.Click, typeAlias.Decision!.Action, "type=tap -> click");
    }

    private static void SafetyPolicy_AllModes()
    {
        var safeObs = new DesktopObservation
        {
            ForegroundTitle = "记事本 - 无标题",
            ForegroundProcess = "notepad.exe",
            VisibleWindows = { "记事本 - 无标题" }
        };
        var click = Dec("""{"action":"click","args":{"x":10,"y":20}}""");
        var keyAltF4 = Dec("""{"action":"key","args":{"keys":"Alt+F4"}}""");
        var keyEnter = Dec("""{"action":"key","args":{"keys":"Enter"}}""");
        var keyDelete = Dec("""{"action":"key","args":{"keys":"Delete"}}""");
        var keyCopy = Dec("""{"action":"key","args":{"keys":"Ctrl+C"}}""");
        var move = Dec("""{"action":"move","args":{"x":1,"y":2}}""");
        var wait = Dec("""{"action":"wait","args":{"ms":500}}""");
        var finish = Dec("""{"action":"finish","args":{"message":"ok"}}""");
        var ask = Dec("""{"action":"ask_user","args":{"question":"q"}}""");

        Assert.False(SafetyPolicy.Assess(click, safeObs, ConfirmMode.Auto).NeedsConfirmation, "Auto 点击不确认");
        Assert.False(SafetyPolicy.Assess(keyAltF4, safeObs, ConfirmMode.Auto).NeedsConfirmation, "Auto Alt+F4 不确认");
        Assert.False(SafetyPolicy.Assess(move, safeObs, ConfirmMode.Auto).NeedsConfirmation, "Auto 移动不确认");

        var strictClick = SafetyPolicy.Assess(click, safeObs, ConfirmMode.Strict);
        Assert.True(strictClick.NeedsConfirmation, "Strict 每个点击都确认");
        Assert.Contains("逐步确认模式", strictClick.Reason, "Strict 原因");
        Assert.True(SafetyPolicy.Assess(move, safeObs, ConfirmMode.Strict).NeedsConfirmation, "Strict 移动也确认");
        Assert.False(SafetyPolicy.Assess(wait, safeObs, ConfirmMode.Strict).NeedsConfirmation, "Strict 等待不确认");
        Assert.False(SafetyPolicy.Assess(finish, safeObs, ConfirmMode.Strict).NeedsConfirmation, "Strict 完成不确认");
        Assert.False(SafetyPolicy.Assess(ask, safeObs, ConfirmMode.Strict).NeedsConfirmation, "Strict 询问不确认");

        // Smart 基础
        Assert.False(SafetyPolicy.Assess(click, safeObs, ConfirmMode.Smart).NeedsConfirmation, "Smart 普通点击不确认");
        Assert.False(SafetyPolicy.Assess(keyCopy, safeObs, ConfirmMode.Smart).NeedsConfirmation, "Smart Ctrl+C 不确认");

        var httpUrl = Dec("""{"action":"open_url","args":{"url":"http://example.com"}}""");
        var httpsUrl = Dec("""{"action":"open_url","args":{"url":"https://example.com"}}""");
        var httpRisk = SafetyPolicy.Assess(httpUrl, safeObs, ConfirmMode.Smart);
        Assert.True(httpRisk.NeedsConfirmation, "Smart http 网址需确认");
        Assert.Contains("非加密的 http 网址", httpRisk.Reason, "http 风险原因");
        Assert.False(SafetyPolicy.Assess(httpsUrl, safeObs, ConfirmMode.Smart).NeedsConfirmation, "Smart https 网址不确认");

        var openCmd = Dec("""{"action":"open_app","args":{"target":"cmd.exe"}}""");
        var openNote = Dec("""{"action":"open_app","args":{"target":"notepad"}}""");
        var cmdRisk = SafetyPolicy.Assess(openCmd, safeObs, ConfirmMode.Smart);
        Assert.True(cmdRisk.NeedsConfirmation, "Smart 打开 cmd 需确认");
        Assert.Contains("系统工具", cmdRisk.Reason, "系统工具原因");
        Assert.False(SafetyPolicy.Assess(openNote, safeObs, ConfirmMode.Smart).NeedsConfirmation, "Smart 打开记事本不确认");

        var altF4Risk = SafetyPolicy.Assess(keyAltF4, safeObs, ConfirmMode.Smart);
        Assert.True(altF4Risk.NeedsConfirmation, "Smart Alt+F4 需确认");
        Assert.Contains("关闭窗口", altF4Risk.Reason, "Alt+F4 原因");
        Assert.True(SafetyPolicy.Assess(keyDelete, safeObs, ConfirmMode.Smart).NeedsConfirmation, "Smart Delete 需确认");

        var typePwd = Dec("""{"action":"type","args":{"text":"我的密码是 123456"}}""");
        var typeHello = Dec("""{"action":"type","args":{"text":"hello world"}}""");
        var pwdRisk = SafetyPolicy.Assess(typePwd, safeObs, ConfirmMode.Smart);
        Assert.True(pwdRisk.NeedsConfirmation, "Smart 输入密码需确认");
        Assert.Contains("密码或敏感凭据", pwdRisk.Reason, "密码提示原因");
        Assert.False(SafetyPolicy.Assess(typeHello, safeObs, ConfirmMode.Smart).NeedsConfirmation, "普通输入不确认");

        // 敏感标题（支付）
        var payObs = new DesktopObservation
        {
            ForegroundTitle = "支付宝 - 收银台",
            ForegroundProcess = "chrome.exe",
            VisibleWindows = { "支付宝 - 收银台" }
        };
        var payRisk = SafetyPolicy.Assess(click, payObs, ConfirmMode.Smart);
        Assert.True(payRisk.NeedsConfirmation, "Smart 支付标题页面点击需确认");
        Assert.Contains("敏感字样", payRisk.Reason, "标题敏感词原因");
        Assert.False(SafetyPolicy.Assess(Dec("""{"action":"scroll","args":{"x":5,"y":6,"clicks":-2}}"""), payObs, ConfirmMode.Smart).NeedsConfirmation, "敏感标题页面滚动不确认");

        // 敏感进程
        var bankObs = new DesktopObservation { ForegroundTitle = "首页", ForegroundProcess = "alipay.exe" };
        var bankRisk = SafetyPolicy.Assess(click, bankObs, ConfirmMode.Smart);
        Assert.True(bankRisk.NeedsConfirmation, "Smart 支付类进程点击需确认");
        Assert.Contains("支付/银行类应用", bankRisk.Reason, "敏感进程原因");
        Assert.False(SafetyPolicy.Assess(Dec("""{"action":"scroll","args":{"x":5,"y":6,"clicks":2}}"""), bankObs, ConfirmMode.Smart).NeedsConfirmation, "敏感进程滚动不确认");

        // 强敏感短语
        var phraseObs = new DesktopObservation
        {
            ForegroundTitle = "记事本",
            ForegroundProcess = "notepad.exe",
            UiElements = { "[1] Button \"确认支付\"" }
        };
        var clickTextPay = Dec("""{"action":"click_text","args":{"text":"确认支付"}}""");
        var phraseRisk = SafetyPolicy.Assess(clickTextPay, phraseObs, ConfirmMode.Smart);
        Assert.True(phraseRisk.NeedsConfirmation, "Smart UI 出现确认支付时点击需确认");
        Assert.Contains("确认支付", phraseRisk.Reason, "强敏感短语原因");
        Assert.False(SafetyPolicy.Assess(Dec("""{"action":"scroll","args":{"x":5,"y":6,"clicks":1}}"""), phraseObs, ConfirmMode.Smart).NeedsConfirmation, "滚动不因强敏感短语确认");

        // 聊天/邮件按 Enter
        var chatObs = new DesktopObservation { ForegroundTitle = "微信", ForegroundProcess = "weixin.exe" };
        var enterRisk = SafetyPolicy.Assess(keyEnter, chatObs, ConfirmMode.Smart);
        Assert.True(enterRisk.NeedsConfirmation, "Smart 微信按 Enter 需确认");
        Assert.Contains("按 Enter", enterRisk.Reason, "聊天软件 Enter 原因");
        Assert.False(SafetyPolicy.Assess(keyCopy, chatObs, ConfirmMode.Smart).NeedsConfirmation, "聊天软件 Ctrl+C 不确认");

        var riskKeyword = SafetyPolicy.FindRiskKeyword("这里有确认删除按钮");
        Assert.Contains("删除", riskKeyword ?? "", "风险关键字查找命中删除类敏感词");
        Assert.Equal<object?>(null, SafetyPolicy.FindRiskKeyword("普通文字"), "普通文字无风险关键字");
    }

    private static void PromptBuilder_HistoryObservation()
    {
        var conv = new Conversation { Title = "记事本" };
        conv.Messages.Add(new ChatMessage { Role = MessageRole.User, Content = "帮我打开记事本" });
        conv.Messages.Add(new ChatMessage { Role = MessageRole.Assistant, Content = "已打开", Status = MessageStatus.Done });
        conv.Messages.Add(new ChatMessage { Role = MessageRole.User, Content = "在里面输入你好" });
        var active = new ChatMessage { Role = MessageRole.Assistant, Status = MessageStatus.Running };
        conv.Messages.Add(active);

        var obs = new DesktopObservation
        {
            ScreenWidth = 1920,
            ScreenHeight = 1080,
            ScreenshotIncluded = true,
            ScreenshotWidth = 960,
            ScreenshotHeight = 540,
            ScreenshotBase64 = "AAAA",
            ForegroundTitle = "记事本",
            ForegroundProcess = "notepad.exe",
            VisibleWindows = { "记事本 - 无标题" },
            UiElements = { "[1] Edit \"文本编辑器\"" }
        };
        var steps = new List<AgentStep>
        {
            new() { Index = 1, ActionType = "click", ActionSummary = "左键点击 (1, 2)", Result = "成功", Success = true }
        };
        var messages = PromptBuilder.BuildMessages(conv, active.Id, obs, steps, "上一步失败原因", visionEnabled: true);
        Assert.Equal(5, messages.Count, "system + 3 条历史 + 当前观察");
        Assert.Equal("system", messages[0].Role, "首条为 system");
        Assert.Contains("JSON", messages[0].Text, "system 提示包含 JSON 要求");
        Assert.Equal("user", messages[1].Role, "历史第一条为 user");
        Assert.Equal("帮我打开记事本", messages[1].Text, "历史用户消息 1");
        Assert.Equal("assistant", messages[2].Role, "历史第二条为 assistant");
        Assert.Equal("已打开", messages[2].Text, "历史助手消息");
        Assert.Equal("user", messages[3].Role, "历史第三条为 user");
        Assert.Equal("在里面输入你好", messages[3].Text, "历史用户消息 2");

        var last = messages[^1];
        Assert.Equal("user", last.Role, "最后一条为当前观察 user 消息");
        Assert.Contains("当前屏幕坐标：960×540 像素", last.Text, "坐标空间取截图尺寸");
        Assert.Contains("x: 0~959，y: 0~539", last.Text, "坐标范围提示");
        Assert.Contains("前台窗口：「记事本」（进程：notepad.exe）", last.Text, "前台窗口与进程");
        Assert.Contains("【本轮已执行的步骤】", last.Text, "包含本轮步骤");
        Assert.Contains("左键点击 (1, 2) → 成功：成功", last.Text, "步骤行格式化");
        Assert.Contains("【上一次动作的反馈 / 需要修正的问题】", last.Text, "包含反馈区");
        Assert.Contains("上一步失败原因", last.Text, "包含反馈内容");
        Assert.Contains("截图：已附带当前屏幕截图，尺寸 960×540", last.Text, "包含截图说明");
        Assert.Equal("AAAA", last.ImageBase64, "视觉开启时附带截图 Base64");

        var noShotObs = obs with { ScreenshotIncluded = false, ScreenshotBase64 = null };
        var noVision = PromptBuilder.BuildMessages(conv, active.Id, noShotObs, steps, null, visionEnabled: false);
        Assert.Equal<object?>(null, noVision[^1].ImageBase64, "视觉关闭时不附带截图");
        Assert.Contains("当前接口视觉模式已关闭", noVision[^1].Text, "视觉关闭提示");
        Assert.NotContains("【上一次动作的反馈", noVision[^1].Text, "无反馈时不显示反馈区");

        var failedShot = PromptBuilder.BuildMessages(conv, active.Id, noShotObs with { ScreenshotError = "截图失败X" }, steps, null, visionEnabled: true);
        Assert.Contains("截图失败：截图失败X", failedShot[^1].Text, "截图失败原因进入提示");

        // 历史：开头 assistant 被移除、连续 user 合并、执行中的 active 消息被排除
        var conv2 = new Conversation();
        conv2.Messages.Add(new ChatMessage { Role = MessageRole.Assistant, Content = "没有对应用户的旧回答" });
        conv2.Messages.Add(new ChatMessage { Role = MessageRole.User, Content = "问题1" });
        conv2.Messages.Add(new ChatMessage { Role = MessageRole.User, Content = "问题2" });
        var active2 = new ChatMessage { Role = MessageRole.Assistant, Status = MessageStatus.Running, Content = "不应出现在历史里" };
        conv2.Messages.Add(active2);
        var m2 = PromptBuilder.BuildMessages(conv2, active2.Id, noShotObs, new List<AgentStep>(), null, false);
        Assert.Equal(3, m2.Count, "system + 合并后的 user 历史 + 当前观察");
        Assert.Equal("user", m2[1].Role, "历史应以 user 开头");
        Assert.Equal("问题1\n\n问题2", m2[1].Text, "连续同角色历史消息合并");
        Assert.NotContains("不应出现在历史里", string.Join("\n", m2.Select(m => m.Text)), "当前执行消息不得进入历史");

        // 历史助手消息携带步骤与状态
        var conv3 = new Conversation();
        conv3.Messages.Add(new ChatMessage { Role = MessageRole.User, Content = "做一件事" });
        conv3.Messages.Add(new ChatMessage
        {
            Role = MessageRole.Assistant,
            Content = "",
            Status = MessageStatus.Stopped,
            Steps = { new AgentStep { Index = 1, ActionType = "click", ActionSummary = "左键点击 (1, 2)", Result = "失败", Success = false } }
        });
        var active3 = new ChatMessage { Role = MessageRole.Assistant, Status = MessageStatus.Running };
        conv3.Messages.Add(active3);
        var m3 = PromptBuilder.BuildMessages(conv3, active3.Id, noShotObs, new List<AgentStep>(), null, false);
        Assert.Equal(4, m3.Count, "system + user + assistant(步骤) + 当前观察");
        Assert.Contains("【此前执行过的步骤】", m3[2].Text, "助手历史包含步骤标题");
        Assert.Contains("（该任务被停止）", m3[2].Text, "助手历史携带停止状态");

        var line = PromptBuilder.FormatStepLine(new AgentStep
        {
            Index = 3, ActionSummary = "左键点击 (1, 2)", ActionType = "click", Result = "ok\nline", Success = true
        });
        Assert.Equal("#3 左键点击 (1, 2) → 成功：ok line", line, "FormatStepLine 清理换行");
        var emptySummary = PromptBuilder.FormatStepLine(new AgentStep { Index = 4, ActionType = "wait", Result = "ok", Success = false });
        Assert.Equal("#4 wait → 失败：ok", emptySummary, "无 Summary 时回退 ActionType");
    }

    private static void Observation_CoordSpace()
    {
        var obs = new DesktopObservation { ScreenWidth = 1920, ScreenHeight = 1080 };
        Assert.Equal(1920, obs.CoordWidth, "无截图时坐标宽度=屏幕宽度");
        Assert.Equal(1080, obs.CoordHeight, "无截图时坐标高度=屏幕高度");
        var shot = obs with { ScreenshotIncluded = true, ScreenshotWidth = 1280, ScreenshotHeight = 720 };
        Assert.Equal(1280, shot.CoordWidth, "有截图时坐标宽度=截图宽度");
        Assert.Equal(720, shot.CoordHeight, "有截图时坐标高度=截图高度");
        Assert.Equal(1920, (obs with { ScreenshotIncluded = true, ScreenshotWidth = 0 }).CoordWidth, "截图为 0 时回退屏幕宽度");
        var ctxObs = new DesktopObservation
        {
            ForegroundTitle = "T",
            ForegroundProcess = "p",
            VisibleWindows = { "W" },
            UiElements = { "E" }
        };
        var ctx = ctxObs.ContextText();
        Assert.Contains("T", ctx, "上下文包含标题");
        Assert.Contains("p", ctx, "上下文包含进程");
        Assert.Contains("W", ctx, "上下文包含可见窗口");
        Assert.Contains("E", ctx, "上下文包含控件名称");
    }

    private static void ApiClient_PayloadAndErrors()
    {
        var messages = new List<LlmMessage>
        {
            new() { Role = "system", Text = "sys" },
            new() { Role = "user", Text = "看图", ImageBase64 = "AAAA" },
            new() { Role = "user", Text = "纯文本" }
        };
        var payload = ChatApiClient.BuildChatPayload("deepseek-flash", messages, 0.3);
        Assert.Equal("deepseek-flash", payload["model"], "payload.model");
        Assert.Equal(false, payload["stream"], "payload.stream=false");
        Assert.True(payload.ContainsKey("temperature"), "普通模型带 temperature");
        Assert.Equal(0.3, payload["temperature"], "temperature 保留");
        var root = JsonSerializer.SerializeToElement(payload);
        var arr = root.GetProperty("messages");
        Assert.Equal(3, arr.GetArrayLength(), "消息数量");
        Assert.Equal("sys", arr[0].GetProperty("content").GetString(), "纯文本消息 content 为字符串");
        Assert.Equal(JsonValueKind.String, arr[0].GetProperty("content").ValueKind, "纯文本类型");
        var imgMsg = arr[1];
        Assert.Equal("user", imgMsg.GetProperty("role").GetString(), "图文消息角色");
        var content = imgMsg.GetProperty("content");
        Assert.Equal(JsonValueKind.Array, content.ValueKind, "图文消息 content 为数组");
        Assert.Equal(2, content.GetArrayLength(), "图文消息包含 text + image_url");
        Assert.Equal("text", content[0].GetProperty("type").GetString(), "第一段 type=text");
        Assert.Equal("看图", content[0].GetProperty("text").GetString(), "第一段文本");
        Assert.Equal("image_url", content[1].GetProperty("type").GetString(), "第二段 type=image_url");
        Assert.Equal("data:image/jpeg;base64,AAAA", content[1].GetProperty("image_url").GetProperty("url").GetString(), "图片 data URL");
        Assert.Equal("纯文本", arr[2].GetProperty("content").GetString(), "第二条纯文本消息不受影响");

        var reasonerPayload = ChatApiClient.BuildChatPayload("deepseek-reasoner", messages, 0.5);
        Assert.False(reasonerPayload.ContainsKey("temperature"), "reasoner 不带 temperature");
        Assert.False(ChatApiClient.SupportsTemperature("deepseek-reasoner"), "deepseek-reasoner 不支持 temperature");
        Assert.False(ChatApiClient.SupportsTemperature("openai/o3-mini"), "o3 不支持 temperature");
        Assert.False(ChatApiClient.SupportsTemperature("gpt-5"), "gpt-5 不支持 temperature");
        Assert.True(ChatApiClient.SupportsTemperature("deepseek-flash"), "deepseek-flash 支持 temperature");
        Assert.True(ChatApiClient.SupportsTemperature(""), "空模型按支持处理");

        Assert.Equal("Base URL 不能为空", ChatApiClient.ValidateProfile(new ApiProfile { BaseUrl = "", ApiKey = "k", Model = "m" }), "空地址校验");
        Assert.Equal("请先填写 API Key", ChatApiClient.ValidateProfile(new ApiProfile { BaseUrl = "https://x.com/v1", ApiKey = "", Model = "m" }), "缺 Key 校验");
        Assert.Equal("请先填写或选择模型名称", ChatApiClient.ValidateProfile(new ApiProfile { BaseUrl = "https://x.com/v1", ApiKey = "k", Model = "" }), "缺模型校验");
        Assert.Equal<object?>(null, ChatApiClient.ValidateProfile(new ApiProfile { BaseUrl = "https://x.com/v1", ApiKey = "k", Model = "" }, requireModel: false), "扫描模型时可跳过模型校验");
        Assert.Equal<object?>(null, ChatApiClient.ValidateProfile(new ApiProfile { BaseUrl = "https://x.com/v1", ApiKey = "k", Model = "deepseek-flash" }), "合法配置通过");

        var ex401 = ChatApiClient.BuildApiException(401, """{"error":{"message":"bad key"}}""", 15);
        Assert.Contains("API Key 无效或已过期（HTTP 401）", ex401.Message, "401 中文映射");
        Assert.Contains("服务端信息：bad key", ex401.Message, "401 附带服务端信息");
        Assert.False(ex401.Retryable, "401 不重试");
        var ex429 = ChatApiClient.BuildApiException(429, """{"error":{"message":"quota"}}""", 15);
        Assert.True(ex429.Retryable, "429 可重试");
        Assert.Contains("请求过于频繁或账户额度不足", ex429.Message, "429 中文映射");
        var ex500 = ChatApiClient.BuildApiException(500, "oops", 15);
        Assert.True(ex500.Retryable, "500 可重试");
        Assert.Contains("模型服务暂时不可用（HTTP 500）", ex500.Message, "500 中文映射");
        var ex404 = ChatApiClient.BuildApiException(404, "", 15);
        Assert.False(ex404.Retryable, "404 不重试");
        Assert.Contains("接口地址或模型不存在（HTTP 404）", ex404.Message, "404 中文映射");

        var vision = ChatApiClient.BuildApiException(400, """{"error":{"message":"image input is not supported"}}""", 15);
        Assert.True(vision.IsLikelyVisionUnsupported, "400 + image/not support 判定为视觉不支持");
        Assert.False(ChatApiClient.BuildApiException(400, """{"error":{"message":"bad request"}}""", 15).IsLikelyVisionUnsupported, "普通 400 不判定为视觉问题");
        Assert.False(ChatApiClient.BuildApiException(401, """{"error":{"message":"image not supported"}}""", 15).IsLikelyVisionUnsupported, "401 不判定为视觉问题");
    }

    private static void Decision_V11ToolsAndSafety()
    {
        var think = Dec("""{"action":"plan","args":{"note":"先搜索资料，再整理成表格"}}""");
        Assert.Equal(AgentActions.Think, think.Action, "plan 别名归一到 think");
        Assert.Equal("先搜索资料，再整理成表格", think.GetString("note"), "think 保留 note");
        Assert.Contains("思考与规划", think.Summary, "think 摘要");

        var think2 = Dec("""{"action":"reason","args":{"plan":"打开豆包并复制回答"}}""");
        Assert.Equal(AgentActions.Think, think2.Action, "reason 别名");
        Assert.Equal("打开豆包并复制回答", think2.GetString("note"), "plan 参数映射到 note");
        var badThink = DecisionParser.Parse("""{"action":"think","args":{}}""");
        Assert.False(badThink.Success, "think 缺 note 应失败");
        Assert.Contains("think 需要", badThink.Error ?? "", "think 错误提示");

        var search = Dec("""{"action":"search","args":{"q":"DeepSeek 官方模型 1214"}}""");
        Assert.Equal(AgentActions.WebSearch, search.Action, "search 别名");
        Assert.Equal("DeepSeek 官方模型 1214", search.GetString("query"), "q 映射到 query");
        var badSearch = DecisionParser.Parse("""{"action":"web_search","args":{}}""");
        Assert.False(badSearch.Success, "web_search 缺 query 失败");
        Assert.Contains("web_search", badSearch.Error ?? "", "搜索错误提示");

        var fetch = Dec("""{"action":"fetch_url","args":{"link":"https://example.com/a?b=1"}}""");
        Assert.Equal(AgentActions.WebFetch, fetch.Action, "fetch_url 别名");
        Assert.Equal("https://example.com/a?b=1", fetch.GetString("url"), "link 映射 url");
        var badFetch = DecisionParser.Parse("""{"action":"web_fetch","args":{"url":"file:///C:/secret.txt"}}""");
        Assert.False(badFetch.Success, "web_fetch 拒绝非 http(s) 地址");

        var useAsset = Dec("""{"action":"asset","args":{"title":"周报模板"}}""");
        Assert.Equal(AgentActions.UseAsset, useAsset.Action, "asset 别名");
        Assert.Equal("周报模板", useAsset.GetString("name"), "title 映射 name");
        var badAsset = DecisionParser.Parse("""{"action":"use_asset","args":{"name":""}}""");
        Assert.False(badAsset.Success, "use_asset 缺 name 失败");

        var view = Dec("""{"action":"look_image","args":{"file":"界面截图.png"}}""");
        Assert.Equal(AgentActions.ViewImage, view.Action, "look_image 别名");
        Assert.Equal("界面截图.png", view.GetString("path"), "file 映射 path");

        var getClip = Dec("""{"action":"read_clipboard","args":{"max_chars":50}}""");
        Assert.Equal(AgentActions.GetClipboard, getClip.Action, "read_clipboard 别名");
        Assert.Equal(100, getClip.GetInt("max_chars"), "max_chars 下限裁剪到 100");
        var setClip = Dec("""{"action":"copy_clipboard","args":{"content":"复制到剪贴板"}}""");
        Assert.Equal(AgentActions.SetClipboard, setClip.Action, "copy_clipboard 别名");
        Assert.Equal("复制到剪贴板", setClip.GetString("text"), "content 映射 text");
        var badSet = DecisionParser.Parse("""{"action":"set_clipboard","args":{}}""");
        Assert.False(badSet.Success, "set_clipboard 缺 text 失败");

        var obs = new DesktopObservation { ForegroundTitle = "设置", ForegroundProcess = "SystemSettings.exe" };
        foreach (var action in new[] { AgentActions.Think, AgentActions.WebSearch, AgentActions.WebFetch, AgentActions.UseAsset, AgentActions.ViewImage, AgentActions.GetClipboard })
        {
            var d = action switch
            {
                AgentActions.Think => Dec("""{"action":"think","args":{"note":"想"}}"""),
                AgentActions.WebSearch => Dec("""{"action":"web_search","args":{"query":"abc"}}"""),
                AgentActions.WebFetch => Dec("""{"action":"web_fetch","args":{"url":"https://example.com"}}"""),
                AgentActions.UseAsset => Dec("""{"action":"use_asset","args":{"name":"资料"}}"""),
                AgentActions.ViewImage => Dec("""{"action":"view_image","args":{"path":"a.png"}}"""),
                _ => Dec("""{"action":"get_clipboard","args":{}}""")
            };
            Assert.False(SafetyPolicy.Assess(d, obs, ConfirmMode.Strict).NeedsConfirmation, action + " 在逐步确认模式下也应免确认");
            Assert.True(AgentActions.IsToolAction(action), action + " 属于工具动作");
        }
        var setDecision = Dec("""{"action":"set_clipboard","args":{"text":"hello"}}""");
        Assert.True(SafetyPolicy.Assess(setDecision, obs, ConfirmMode.Strict).NeedsConfirmation, "set_clipboard 在逐步确认模式下需确认");
        Assert.False(SafetyPolicy.Assess(setDecision, obs, ConfirmMode.Smart).NeedsConfirmation, "set_clipboard 在智能模式下直接执行");
    }

    private static void ImageSupport_LoadAndResolveByText()
    {
        var dir = TestUtil.NewTempDir("imgref");
        try
        {
            var png = TestUtil.WriteTinyPng(dir, "界面 截图.png");
            var fake = Path.Combine(dir, "假图片.png");
            File.WriteAllText(fake, "this is not a png");

            Assert.True(ImageSupport.IsSupportedImagePath(png), "png 是支持的图片扩展名");
            Assert.False(ImageSupport.IsSupportedImagePath(Path.Combine(dir, "a.txt")), "txt 不是图片");
            Assert.True(ImageSupport.TryLoad(png, out var img, out var err), "有效 PNG 可加载：" + err);
            Assert.Equal("image/png", img!.MimeType, "MIME 按扩展名映射");
            Assert.Equal("界面 截图.png", img.Label, "Label 为文件名");
            Assert.Equal(Convert.ToBase64String(TestUtil.TinyPngBytes()), img.Base64, "Base64 内容一致");
            Assert.False(ImageSupport.TryLoad(fake, out _, out var fakeErr), "伪造 PNG 应加载失败");
            Assert.Contains("不是有效的图片", fakeErr, "失败原因说明内容无效");
            Assert.False(ImageSupport.TryLoad(Path.Combine(dir, "不存在.png"), out _, out var missingErr), "不存在文件应失败");
            Assert.Contains("找不到图片文件", missingErr, "缺失文件提示");

            var dirs = new[] { dir };
            var r1 = ImageReferenceResolver.ResolveFromText("帮我把 界面 截图.png 上的按钮点了", dir, Array.Empty<AssetItem>(), dirs);
            Assert.Equal(1, r1.Count, "文字中写图片文件名应自动识别");
            Assert.Equal(Path.GetFullPath(png), r1[0].SourcePath, "识别到正确文件");
            Assert.Equal("image_ref", r1[0].Source, "来源标记为 image_ref");

            var r2 = ImageReferenceResolver.ResolveFromText($"处理这张 \"{png}\" 图片", dir, Array.Empty<AssetItem>(), dirs);
            Assert.Equal(1, r2.Count, "带空格引号路径应识别");
            Assert.Equal(Path.GetFullPath(png), r2[0].SourcePath, "路径解析正确");

            var imageAsset = new AssetItem { Id = "img1", Name = "封面参考", Kind = AssetKind.Image, ImagePath = png, Content = "蓝色科技风" };
            var r3 = ImageReferenceResolver.ResolveFromText("参考 @封面参考 做一张海报", dir, new[] { imageAsset }, dirs);
            Assert.Equal(1, r3.Count, "提到图片资源名应识别");
            Assert.Equal("asset", r3[0].Source, "来源标记为 asset");
            Assert.Equal(Path.GetFullPath(png), r3[0].SourcePath, "资源图片路径正确");

            var r4 = ImageReferenceResolver.ResolveFromText("把这张图处理一下", dir, new[] { imageAsset }, dirs);
            Assert.Equal(0, r4.Count, "没有图片名/路径时不应乱附带");

            Assert.True(ImageReferenceResolver.TryResolveImagePath("界面 截图", dir, new[] { imageAsset }, dirs, out var fuzzyPath, out var fuzzyErr), "view_image 支持模糊匹配唯一图片：" + fuzzyErr);
            Assert.Equal(Path.GetFullPath(png), fuzzyPath, "模糊匹配返回正确路径");
            Assert.True(ImageReferenceResolver.TryResolveImagePath("封面参考", dir, new[] { imageAsset }, dirs, out var assetPath, out _), "view_image 支持按图片资源名查找");
            Assert.Equal(Path.GetFullPath(png), assetPath, "按资源名找到图片");
            Assert.False(ImageReferenceResolver.TryResolveImagePath("完全没有的图片", dir, new[] { imageAsset }, dirs, out _, out var missErr), "找不到图片应失败");
            Assert.Contains("没有找到", missErr, "找不到图片的提示");
        }
        finally
        {
            TestUtil.CleanDir(dir);
        }
    }

    private static void PromptBuilder_ImagesAssetsAndMultiImagePayload()
    {
        var dir = TestUtil.NewTempDir("promptv11");
        try
        {
            var png1 = TestUtil.WriteTinyPng(dir, "截图 一.png");
            var png2 = TestUtil.WriteTinyPng(dir, "素材.png");
            var assets = new List<AssetItem>
            {
                new() { Id = "a1", Name = "周报模板", Category = "写作", Kind = AssetKind.Text, Content = "本周完成：Nova 升级" },
                new() { Id = "a2", Name = "封面参考", Category = "设计", Kind = AssetKind.Image, ImagePath = png2, Content = "蓝色科技风" }
            };
            var conv = new Conversation { Title = "多模态测试" };
            conv.Messages.Add(new ChatMessage
            {
                Role = MessageRole.User,
                Content = "结合 @周报模板 和 @封面参考 参考 截图 一.png 帮我写周报",
                Attachments = new List<AttachmentRef>
                {
                    new() { FileName = "截图 一.png", LocalPath = png1, MimeType = "image/png", Source = "user" },
                    new() { FileName = "素材.png", LocalPath = png2, MimeType = "image/png", Source = "asset" }
                },
                ReferencedAssets = new List<AssetReference>
                {
                    new() { Id = "a1", Name = "周报模板" },
                    new() { Id = "a2", Name = "封面参考" }
                }
            });
            var active = new ChatMessage { Role = MessageRole.Assistant, Status = MessageStatus.Running };
            conv.Messages.Add(active);
            var obs = new DesktopObservation
            {
                ScreenWidth = 1920, ScreenHeight = 1080,
                ScreenshotIncluded = true, ScreenshotWidth = 960, ScreenshotHeight = 540,
                ScreenshotBase64 = "AAAA", ForegroundTitle = "记事本", ForegroundProcess = "notepad.exe"
            };
            var extra = new LlmImage { Base64 = "BBBB", MimeType = "image/png", Label = "额外图片" };
            var msgs = PromptBuilder.BuildMessages(conv, active.Id, obs, new List<AgentStep>(), null, true, assets, new[] { extra });
            Assert.Equal(3, msgs.Count, "system + user 历史 + 当前观察");

            var sys = msgs[0].Text;
            Assert.Contains("个人资源库目录", sys, "系统提示包含资源库目录");
            Assert.Contains("「周报模板」", sys, "目录列出文本资源");
            Assert.Contains("「封面参考」", sys, "目录列出图片资源");
            Assert.Contains("web_search", sys, "系统提示包含联网搜索");
            Assert.Contains("use_asset", sys, "系统提示包含资源库工具");
            Assert.Contains("think", sys, "系统提示包含思考规划");
            Assert.Contains("豆包", sys, "系统提示引导借用豆包等外部工具");
            Assert.Contains("当前资源库为空", PromptBuilder.BuildSystemPrompt(null), "无资源时给出空库提示");

            var history = msgs[1];
            Assert.Contains("用户引用的个人资源库内容", history.Text, "用户消息展开引用资源");
            Assert.Contains("本周完成：Nova 升级", history.Text, "注入文本资源正文");
            Assert.Contains("图片资源「封面参考」", history.Text, "注入图片资源标题");
            Assert.Contains("蓝色科技风", history.Text, "注入图片资源说明");
            Assert.Contains("附带 2 张图片", history.Text, "历史消息标注附带图片数量");
            Assert.Equal(2, history.Images.Count, "两张附图都进入模型历史消息");
            Assert.Equal("image/png", history.Images[0].MimeType, "附图 MIME 为 png");
            Assert.Equal(Convert.ToBase64String(TestUtil.TinyPngBytes()), history.Images[0].Base64, "附图内容正确");

            var last = msgs[2];
            Assert.Equal("AAAA", last.ImageBase64, "截图仍通过 ImageBase64 传递");
            Assert.Equal(1, last.Images.Count, "额外图片放在 Images");
            Assert.Equal("BBBB", last.Images[0].Base64, "额外图片内容正确");

            var payload = ChatApiClient.BuildChatPayload("test-model", msgs, 0.2);
            var json = JsonSerializer.Serialize(payload);
            Assert.Contains("data:image/png;base64,", json, "请求负载包含 png 图片 data URL");
            Assert.Contains("data:image/jpeg;base64,AAAA", json, "请求负载包含截图 data URL");
            Assert.Contains("data:image/png;base64,BBBB", json, "请求负载包含额外图片 data URL");
            using var doc = JsonDocument.Parse(json);
            var arr = doc.RootElement.GetProperty("messages");
            var histContent = arr[1].GetProperty("content");
            Assert.Equal(JsonValueKind.Array, histContent.ValueKind, "带图历史消息为多段 content");
            Assert.Equal(3, histContent.GetArrayLength(), "历史消息 = 文本 + 2 张图片");
            var lastContent = arr[2].GetProperty("content");
            Assert.Equal(3, lastContent.GetArrayLength(), "当前观察 = 文本 + 额外图片 + 截图");
            Assert.Equal("data:image/png;base64,BBBB", lastContent[1].GetProperty("image_url").GetProperty("url").GetString(), "额外图片在截图之前");
            Assert.Equal("data:image/jpeg;base64,AAAA", lastContent[2].GetProperty("image_url").GetProperty("url").GetString(), "截图排在最后");
        }
        finally
        {
            TestUtil.CleanDir(dir);
        }
    }

    private static void AssetRefs_ResolveBoundaries()
    {
        var assets = new List<AssetItem>
        {
            new() { Id = "1", Name = "周报模板", Kind = AssetKind.Text, Content = "a" },
            new() { Id = "2", Name = "模板", Kind = AssetKind.Text, Content = "b" },
            new() { Id = "3", Name = "周报", Kind = AssetKind.Text, Content = "c" }
        };
        var refs = AppController.ResolveAssetReferences("用 @周报模板 和 @模板，再提一次 @周报模板 结束 @模板2 不算", assets);
        Assert.Equal(2, refs.Count, "@引用只匹配有边界的资源名且不重复");
        Assert.Equal("周报模板", refs[0].Name, "最长名称优先匹配 @周报模板（不会误算 @周报）");
        Assert.Equal("模板", refs[1].Name, "@模板 后接中文标点应匹配");
        var refs2 = AppController.ResolveAssetReferences("看 @周报。", assets);
        Assert.Equal(1, refs2.Count, "@周报 后接句号可匹配");
        Assert.Equal("周报", refs2[0].Name, "匹配 @周报");
        Assert.Equal(0, AppController.ResolveAssetReferences("没有引用任何资源", assets).Count, "无 @ 不引用");
    }

    private static AgentDecision Dec(string json)
    {
        var result = DecisionParser.Parse(json);
        if (!result.Success || result.Decision == null) throw new Exception("测试用例动作 JSON 解析失败：" + result.Error + " / " + json);
        return result.Decision;
    }
}