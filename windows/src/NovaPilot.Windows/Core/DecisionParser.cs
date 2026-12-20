using System.Globalization;
using System.Text.Json;

namespace NovaPilot.Core;

public static class AgentActions
{
    public const string Click = "click";
    public const string MultiClick = "multi_click";
    public const string HoldAndClick = "hold_and_click";
    public const string Move = "move";
    public const string Drag = "drag";
    public const string Scroll = "scroll";
    public const string Type = "type";
    public const string Key = "key";
    public const string ClickText = "click_text";
    public const string OpenApp = "open_app";
    public const string OpenUrl = "open_url";
    public const string Wait = "wait";
    public const string Think = "think";
    public const string WebSearch = "web_search";
    public const string WebFetch = "web_fetch";
    public const string UseAsset = "use_asset";
    public const string ViewImage = "view_image";
    public const string GetClipboard = "get_clipboard";
    public const string SetClipboard = "set_clipboard";
    public const string AskUser = "ask_user";
    public const string Finish = "finish";

    public static readonly IReadOnlyList<string> All = new[]
    {
        Click, MultiClick, HoldAndClick, Move, Drag, Scroll, Type, Key, ClickText,
        OpenApp, OpenUrl, Wait, Think, WebSearch, WebFetch, UseAsset, ViewImage,
        GetClipboard, SetClipboard, AskUser, Finish
    };

    public static bool IsDeviceAction(string action) =>
        action is Click or MultiClick or HoldAndClick or Move or Drag or Scroll or Type or Key
            or ClickText or OpenApp or OpenUrl;

    public static bool IsToolAction(string action) =>
        action is Think or WebSearch or WebFetch or UseAsset or ViewImage or GetClipboard or SetClipboard;

    public static bool IsMutating(string action) =>
        action is Click or MultiClick or HoldAndClick or Drag or Scroll or Type or Key or ClickText or OpenApp or OpenUrl or SetClipboard;
}

public sealed class AgentDecision
{
    public string Thought { get; init; } = "";
    public string Action { get; init; } = "";
    public IReadOnlyDictionary<string, object?> Args { get; init; } = new Dictionary<string, object?>();
    public string Summary { get; init; } = "";

    public string? GetString(string key) =>
        Args.TryGetValue(key, out var value) && value != null ? value.ToString() : null;

    public int GetInt(string key, int fallback = 0)
    {
        if (!Args.TryGetValue(key, out var value) || value == null) return fallback;
        return value switch
        {
            int i => i,
            long l => (int)l,
            double d => (int)Math.Round(d),
            _ => int.TryParse(value.ToString(), NumberStyles.Integer, CultureInfo.InvariantCulture, out var parsed) ? parsed : fallback
        };
    }

    public bool GetBool(string key, bool fallback = false)
    {
        if (!Args.TryGetValue(key, out var value) || value == null) return fallback;
        return value switch
        {
            bool b => b,
            string s when bool.TryParse(s, out var parsed) => parsed,
            long l => l != 0,
            _ => fallback
        };
    }
}

public sealed record DecisionParseResult(bool Success, AgentDecision? Decision, string Error)
{
    public static DecisionParseResult Ok(AgentDecision decision) => new(true, decision, "");
    public static DecisionParseResult Fail(string error) => new(false, null, error);
}

public static class DecisionParser
{
    private static readonly Dictionary<string, string> Aliases = new(StringComparer.OrdinalIgnoreCase)
    {
        ["tap"] = AgentActions.Click,
        ["left_click"] = AgentActions.Click,
        ["right_click"] = AgentActions.Click,
        ["rightclick"] = AgentActions.Click,
        ["middle_click"] = AgentActions.Click,
        ["middleclick"] = AgentActions.Click,
        ["double_click"] = AgentActions.Click,
        ["doubleclick"] = AgentActions.Click,
        ["double_tap"] = AgentActions.Click,
        ["multi_tap"] = AgentActions.MultiClick,
        ["multiclick"] = AgentActions.MultiClick,
        ["repeated_click"] = AgentActions.MultiClick,
        ["hold_click"] = AgentActions.HoldAndClick,
        ["key_click"] = AgentActions.HoldAndClick,
        ["combo_click"] = AgentActions.HoldAndClick,
        ["move_while_click"] = AgentActions.HoldAndClick,
        ["mouse_move"] = AgentActions.Move,
        ["mouse_drag"] = AgentActions.Drag,
        ["type_text"] = AgentActions.Type,
        ["input_text"] = AgentActions.Type,
        ["input"] = AgentActions.Type,
        ["press_key"] = AgentActions.Key,
        ["key_combo"] = AgentActions.Key,
        ["shortcut"] = AgentActions.Key,
        ["hotkey"] = AgentActions.Key,
        ["press"] = AgentActions.Key,
        ["click_element"] = AgentActions.ClickText,
        ["find_and_click"] = AgentActions.ClickText,
        ["launch_app"] = AgentActions.OpenApp,
        ["open_program"] = AgentActions.OpenApp,
        ["start_app"] = AgentActions.OpenApp,
        ["browse_url"] = AgentActions.OpenUrl,
        ["open_browser"] = AgentActions.OpenUrl,
        ["wait_ms"] = AgentActions.Wait,
        ["wait_for"] = AgentActions.Wait,
        ["wait_until"] = AgentActions.Wait,
        ["sleep"] = AgentActions.Wait,
        ["ask"] = AgentActions.AskUser,
        ["clarify"] = AgentActions.AskUser,
        ["plan"] = AgentActions.Think,
        ["reason"] = AgentActions.Think,
        ["reflect"] = AgentActions.Think,
        ["planning"] = AgentActions.Think,
        ["search"] = AgentActions.WebSearch,
        ["websearch"] = AgentActions.WebSearch,
        ["search_web"] = AgentActions.WebSearch,
        ["fetch"] = AgentActions.WebFetch,
        ["fetch_url"] = AgentActions.WebFetch,
        ["read_url"] = AgentActions.WebFetch,
        ["read_webpage"] = AgentActions.WebFetch,
        ["asset"] = AgentActions.UseAsset,
        ["read_asset"] = AgentActions.UseAsset,
        ["load_asset"] = AgentActions.UseAsset,
        ["look_image"] = AgentActions.ViewImage,
        ["view_img"] = AgentActions.ViewImage,
        ["read_image"] = AgentActions.ViewImage,
        ["getclipboard"] = AgentActions.GetClipboard,
        ["read_clipboard"] = AgentActions.GetClipboard,
        ["clipboard_read"] = AgentActions.GetClipboard,
        ["setclipboard"] = AgentActions.SetClipboard,
        ["copy_clipboard"] = AgentActions.SetClipboard,
        ["clipboard_write"] = AgentActions.SetClipboard,
        ["done"] = AgentActions.Finish,
        ["complete"] = AgentActions.Finish,
        ["task_done"] = AgentActions.Finish
    };

    public static DecisionParseResult Parse(string? raw)
    {
        var text = (raw ?? "").Trim();
        if (text.Length == 0) return DecisionParseResult.Fail("模型返回了空内容，没有给出 JSON 动作");

        var candidate = ExtractJsonObject(text);
        if (candidate == null)
        {
            return DecisionParseResult.Fail("回复中没有找到 JSON 对象，请只输出一个 JSON 对象，不要输出其他文字或 Markdown 代码块");
        }

        JsonDocument doc;
        try
        {
            doc = JsonDocument.Parse(candidate);
        }
        catch (JsonException ex)
        {
            return DecisionParseResult.Fail($"JSON 解析失败：{ex.Message}；请只输出一个合法 JSON 对象");
        }

        using (doc)
        {
            var root = doc.RootElement;
            if (root.ValueKind != JsonValueKind.Object)
            {
                return DecisionParseResult.Fail("JSON 顶层必须是对象，例如 {\"thought\":\"...\",\"action\":\"click\",\"args\":{...}}");
            }
            var rawAction = ApiResponseParser.OptString(root, "action");
            if (string.IsNullOrWhiteSpace(rawAction))
            {
                rawAction = ApiResponseParser.OptString(root, "type") ?? ApiResponseParser.OptString(root, "name");
            }
            if (string.IsNullOrWhiteSpace(rawAction))
            {
                return DecisionParseResult.Fail("缺少 action 字段；可用动作：" + string.Join("、", AgentActions.All));
            }

            var action = NormalizeAction(rawAction.Trim());
            if (!AgentActions.All.Contains(action))
            {
                return DecisionParseResult.Fail(
                    $"不支持的动作「{rawAction}」；可用动作：{string.Join("、", AgentActions.All)}");
            }

            var thought = (ApiResponseParser.OptString(root, "thought")
                           ?? ApiResponseParser.OptString(root, "reason")
                           ?? ApiResponseParser.OptString(root, "thinking")
                           ?? "").Trim();
            if (thought.Length > 600) thought = thought[..600] + "…";

            var args = ReadArgs(root);
            if (args == null)
            {
                return DecisionParseResult.Fail("args 必须是 JSON 对象，例如 {\"x\":100,\"y\":200}");
            }

            var normalized = NormalizeArgs(action, args, rawAction, out var error);
            if (error != null) return DecisionParseResult.Fail(error!);

            var decision = new AgentDecision
            {
                Thought = thought,
                Action = action,
                Args = normalized!,
                Summary = Describe(action, normalized!)
            };
            return DecisionParseResult.Ok(decision);
        }
    }

    private static string NormalizeAction(string raw)
    {
        var key = raw.Trim().ToLowerInvariant().Replace("-", "_").Replace(" ", "_");
        if (key == "scroll_up")
        {
            return AgentActions.Scroll;
        }
        if (key == "scroll_down")
        {
            return AgentActions.Scroll;
        }
        if (Aliases.TryGetValue(key, out var mapped)) return mapped;
        return key;
    }

    private static string? ExtractJsonObject(string text)
    {
        var trimmed = text.Trim();
        if (trimmed.StartsWith("```", StringComparison.Ordinal))
        {
            var firstNewline = trimmed.IndexOf('\n');
            if (firstNewline >= 0)
            {
                var end = trimmed.LastIndexOf("```", StringComparison.Ordinal);
                if (end > firstNewline)
                {
                    trimmed = trimmed[(firstNewline + 1)..end].Trim();
                }
            }
        }
        if (trimmed.StartsWith('{') && trimmed.EndsWith('}')) return trimmed;
        var start = trimmed.IndexOf('{');
        var last = trimmed.LastIndexOf('}');
        if (start >= 0 && last > start) return trimmed[start..(last + 1)];
        return null;
    }

    private static Dictionary<string, object?>? ReadArgs(JsonElement root)
    {
        var result = new Dictionary<string, object?>(StringComparer.OrdinalIgnoreCase);
        if (root.TryGetProperty("args", out var argsEl) || root.TryGetProperty("arguments", out argsEl))
        {
            if (argsEl.ValueKind == JsonValueKind.Null) return result;
            if (argsEl.ValueKind != JsonValueKind.Object) return null;
            foreach (var prop in argsEl.EnumerateObject())
            {
                result[prop.Name] = ConvertValue(prop.Value);
            }
            return result;
        }
        // 兼容模型把参数直接写在顶层的情况
        foreach (var prop in root.EnumerateObject())
        {
            var name = prop.Name;
            if (name.Equals("thought", StringComparison.OrdinalIgnoreCase)
                || name.Equals("reason", StringComparison.OrdinalIgnoreCase)
                || name.Equals("thinking", StringComparison.OrdinalIgnoreCase)
                || name.Equals("action", StringComparison.OrdinalIgnoreCase)
                || name.Equals("type", StringComparison.OrdinalIgnoreCase)
                || name.Equals("name", StringComparison.OrdinalIgnoreCase)
                || name.Equals("args", StringComparison.OrdinalIgnoreCase)
                || name.Equals("arguments", StringComparison.OrdinalIgnoreCase))
                continue;
            result[name] = ConvertValue(prop.Value);
        }
        return result;
    }

    private static object? ConvertValue(JsonElement value) => value.ValueKind switch
    {
        JsonValueKind.String => value.GetString(),
        JsonValueKind.Number => value.TryGetInt64(out var l) ? l : value.GetDouble(),
        JsonValueKind.True => true,
        JsonValueKind.False => false,
        JsonValueKind.Array => value.EnumerateArray()
            .Select(v => v.ValueKind == JsonValueKind.String ? v.GetString() : v.GetRawText())
            .Where(v => !string.IsNullOrWhiteSpace(v))
            .Select(v => v!.Trim())
            .ToList(),
        JsonValueKind.Null => null,
        _ => value.GetRawText()
    };

    private static string? FirstString(IReadOnlyDictionary<string, object?> args, params string[] keys)
    {
        foreach (var key in keys)
        {
            if (!args.TryGetValue(key, out var value) || value == null) continue;
            if (value is string s) return s;
            if (value is List<string> list) return string.Join("+", list);
            if (value is long or double or bool) return Convert.ToString(value, CultureInfo.InvariantCulture);
        }
        return null;
    }

    private static bool TryInt(IReadOnlyDictionary<string, object?> args, string key, out int value)
    {
        value = 0;
        if (!args.TryGetValue(key, out var raw) || raw == null) return false;
        switch (raw)
        {
            case long l when l >= int.MinValue && l <= int.MaxValue:
                value = (int)l;
                return true;
            case double d when !double.IsNaN(d) && !double.IsInfinity(d):
                value = (int)Math.Round(d);
                return true;
            case string s when int.TryParse(s.Trim(), NumberStyles.Integer, CultureInfo.InvariantCulture, out var parsed):
                value = parsed;
                return true;
            default:
                return false;
        }
    }

    private static bool Has(IReadOnlyDictionary<string, object?> args, string key, out object? value) =>
        args.TryGetValue(key, out value) && value != null;

    private static string? RequireCoord(
        IReadOnlyDictionary<string, object?> args,
        string keyX, string keyY, string label,
        Dictionary<string, object?> output,
        out int x, out int y)
    {
        x = y = 0;
        if (!TryInt(args, keyX, out x)) return $"动作缺少整数参数 {keyX}（{label} 的横坐标，单位为屏幕像素）";
        if (!TryInt(args, keyY, out y)) return $"动作缺少整数参数 {keyY}（{label} 的纵坐标，单位为屏幕像素）";
        if (x < 0 || y < 0) return $"{label}坐标不能为负数";
        if (x > 100000 || y > 100000) return $"{label}坐标超出合理范围";
        output[keyX] = x;
        output[keyY] = y;
        return null;
    }

    private static string ParseButton(IReadOnlyDictionary<string, object?> args, Dictionary<string, object?> output)
    {
        var raw = (FirstString(args, "button") ?? "left").Trim().ToLowerInvariant();
        var button = raw switch
        {
            "left" or "l" or "" or "左键" or "左" => "left",
            "right" or "r" or "右键" or "右" => "right",
            "middle" or "m" or "中键" or "中" or "wheel" => "middle",
            _ => null
        };
        var value = button ?? "left";
        output["button"] = value;
        return value;
    }

    /// <summary>别名 right_click / middle_click 的按钮优先级高于 args.button 缺省值。</summary>
    private static void ApplyButtonAlias(string lowerAction, Dictionary<string, object?> output)
    {
        if (lowerAction is "right_click" or "rightclick") output["button"] = "right";
        else if (lowerAction is "middle_click" or "middleclick") output["button"] = "middle";
    }

    private static string? NormalizeKeyChord(
        IReadOnlyDictionary<string, object?> args,
        Dictionary<string, object?> output,
        string actionName)
    {
        var keys = FirstString(args, "keys", "key", "combo", "hold", "hold_keys", "text", "value");
        if (string.IsNullOrWhiteSpace(keys))
            return $"{actionName} 需要字符串参数 keys，例如 \"W\"、\"Shift\" 或 \"Ctrl+Shift\"";
        keys = string.Join("+", keys.Split('+', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries));
        if (keys.Length == 0 || keys.Contains("++"))
            return $"{actionName} 的 keys 格式不正确，多个键用 + 连接";
        if (keys.Length > 80)
            return $"{actionName} 的 keys 过长（最多 80 个字符）";
        output["keys"] = keys;
        return null;
    }

    private static Dictionary<string, object?>? NormalizeArgs(
        string action,
        Dictionary<string, object?> args,
        string rawAction,
        out string? error)
    {
        error = null;
        var o = new Dictionary<string, object?>(StringComparer.OrdinalIgnoreCase);
        var lowerAction = rawAction.Trim().ToLowerInvariant();

        switch (action)
        {
            case AgentActions.Click:
            {
                var err = RequireCoord(args, "x", "y", "点击", o, out _, out _);
                if (err != null) { error = err; return null; }
                ParseButton(args, o);
                ApplyButtonAlias(lowerAction, o);
                int count = 1;
                if (Has(args, "count", out _) && !TryInt(args, "count", out count))
                {
                    error = "参数 count 必须是 1~10 的整数";
                    return null;
                }
                var isDouble = lowerAction is "double_click" or "doubleclick" or "double_tap";
                if (Has(args, "double", out _))
                {
                    isDouble = args["double"] is true || (args["double"] is string ds && ds.Equals("true", StringComparison.OrdinalIgnoreCase));
                }
                if (isDouble) count = Math.Max(count, 2);
                if (count < 1 || count > 10)
                {
                    error = "参数 count 必须是 1~10 的整数（多次连续点击请用 multi_click，最多 20 次）";
                    return null;
                }
                int interval = 100;
                if (Has(args, "interval_ms", out _) && !TryInt(args, "interval_ms", out interval))
                {
                    error = "参数 interval_ms 必须是 50~2000 的整数（毫秒）";
                    return null;
                }
                interval = Math.Clamp(interval, 50, 2000);
                o["count"] = count;
                o["interval_ms"] = interval;
                break;
            }
            case AgentActions.MultiClick:
            {
                var err = RequireCoord(args, "x", "y", "多次点击", o, out _, out _);
                if (err != null) { error = err; return null; }
                ParseButton(args, o);
                ApplyButtonAlias(lowerAction, o);
                if (!TryInt(args, "count", out var count) && !TryInt(args, "times", out count))
                {
                    error = "multi_click 需要整数参数 count（连续点击次数，1~20）";
                    return null;
                }
                if (count < 1 || count > 20)
                {
                    error = "multi_click 的 count 必须是 1~20 的整数";
                    return null;
                }
                int interval = 100;
                if (Has(args, "interval_ms", out _) && !TryInt(args, "interval_ms", out interval))
                {
                    error = "参数 interval_ms 必须是 50~2000 的整数（毫秒）";
                    return null;
                }
                interval = Math.Clamp(interval, 50, 2000);
                o["count"] = count;
                o["interval_ms"] = interval;
                break;
            }
            case AgentActions.HoldAndClick:
            {
                var keyErr = NormalizeKeyChord(args, o, "hold_and_click");
                if (keyErr != null) { error = keyErr; return null; }
                var err = RequireCoord(args, "x", "y", "按住并点击", o, out _, out _);
                if (err != null) { error = err; return null; }
                ParseButton(args, o);
                ApplyButtonAlias(lowerAction, o);
                int count = 1;
                if (Has(args, "count", out _) && !TryInt(args, "count", out count))
                {
                    error = "hold_and_click 的 count 必须是 1~10 的整数";
                    return null;
                }
                count = Math.Clamp(count, 1, 10);
                int interval = 100;
                if (Has(args, "interval_ms", out _) && !TryInt(args, "interval_ms", out interval))
                {
                    error = "hold_and_click 的 interval_ms 必须是 50~2000 的整数（毫秒）";
                    return null;
                }
                interval = Math.Clamp(interval, 50, 2000);
                int holdMs = 500;
                var hasHold = Has(args, "hold_ms", out _);
                var hasDuration = Has(args, "duration_ms", out _);
                if (hasHold && !TryInt(args, "hold_ms", out holdMs)
                    || !hasHold && hasDuration && !TryInt(args, "duration_ms", out holdMs))
                {
                    error = "hold_and_click 的 hold_ms 必须是 100~15000 的整数（毫秒）";
                    return null;
                }
                holdMs = Math.Clamp(holdMs, 100, 15000);
                o["count"] = count;
                o["interval_ms"] = interval;
                o["hold_ms"] = holdMs;
                break;
            }
            case AgentActions.Move:
            {
                var err = RequireCoord(args, "x", "y", "移动鼠标", o, out _, out _);
                if (err != null) { error = err; return null; }
                break;
            }
            case AgentActions.Drag:
            {
                var err = RequireCoord(args, "from_x", "from_y", "拖拽起点", o, out _, out _);
                if (err != null) { error = err; return null; }
                err = RequireCoord(args, "to_x", "to_y", "拖拽终点", o, out _, out _);
                if (err != null) { error = err; return null; }
                int duration = 600;
                if (Has(args, "duration_ms", out _) && !TryInt(args, "duration_ms", out duration))
                {
                    error = "参数 duration_ms 必须是 100~10000 的整数（毫秒）";
                    return null;
                }
                duration = Math.Clamp(duration, 100, 10000);
                o["duration_ms"] = duration;
                ParseButton(args, o);
                break;
            }
            case AgentActions.Scroll:
            {
                var err = RequireCoord(args, "x", "y", "滚动", o, out _, out _);
                if (err != null) { error = err; return null; }
                int amount;
                if (!TryInt(args, "clicks", out amount)
                    && !TryInt(args, "amount", out amount)
                    && !TryInt(args, "delta", out amount))
                {
                    if (lowerAction == "scroll_up") amount = 3;
                    else if (lowerAction == "scroll_down") amount = -3;
                    else
                    {
                        error = "scroll 需要整数参数 clicks（正数向上滚，负数向下滚，范围 -30~30）";
                        return null;
                    }
                }
                if (lowerAction == "scroll_up") amount = Math.Abs(amount);
                if (lowerAction == "scroll_down") amount = -Math.Abs(amount);
                if (amount == 0)
                {
                    error = "scroll 的滚动量不能为 0";
                    return null;
                }
                if (amount < -30 || amount > 30)
                {
                    error = "scroll 的滚动量必须在 -30~30 之间（每格约 120 像素）";
                    return null;
                }
                o["clicks"] = amount;
                break;
            }
            case AgentActions.Type:
            {
                var text = FirstString(args, "text", "content", "value");
                if (text == null)
                {
                    error = "type 需要字符串参数 text（要输入的文字）";
                    return null;
                }
                if (text.Length == 0)
                {
                    error = "type 的 text 不能为空";
                    return null;
                }
                if (text.Length > 5000)
                {
                    error = "type 的 text 过长（最多 5000 个字符），请分多次输入";
                    return null;
                }
                o["text"] = text;
                break;
            }
            case AgentActions.Key:
            {
                var keyErr = NormalizeKeyChord(args, o, "key");
                if (keyErr != null) { error = keyErr; return null; }
                break;
            }
            case AgentActions.ClickText:
            {
                var text = FirstString(args, "text", "name", "value");
                if (string.IsNullOrWhiteSpace(text))
                {
                    error = "click_text 需要字符串参数 text（要点击的控件可见文字）";
                    return null;
                }
                text = text.Trim();
                if (text.Length > 120)
                {
                    error = "click_text 的 text 过长（最多 120 个字符）";
                    return null;
                }
                o["text"] = text;
                ParseButton(args, o);
                ApplyButtonAlias(lowerAction, o);
                var isDouble = (FirstString(args, "double") ?? "").Equals("true", StringComparison.OrdinalIgnoreCase);
                o["count"] = isDouble ? 2 : 1;
                o["interval_ms"] = 100;
                break;
            }
            case AgentActions.OpenApp:
            {
                var target = (FirstString(args, "target", "app", "name", "path", "command") ?? "").Trim();
                if (target.Length == 0)
                {
                    error = "open_app 需要字符串参数 target（应用名称、可执行文件路径或协议，例如 notepad、calc、ms-settings:）";
                    return null;
                }
                if (target.Length > 500)
                {
                    error = "open_app 的 target 过长（最多 500 个字符）";
                    return null;
                }
                o["target"] = target;
                var appArgs = FirstString(args, "args", "arguments") ?? "";
                if (appArgs.Length > 1000)
                {
                    error = "open_app 的参数过长（最多 1000 个字符）";
                    return null;
                }
                o["args"] = appArgs;
                break;
            }
            case AgentActions.OpenUrl:
            {
                var url = (FirstString(args, "url", "target", "href") ?? "").Trim();
                if (url.Length == 0)
                {
                    error = "open_url 需要字符串参数 url，且只支持 http:// 或 https:// 地址";
                    return null;
                }
                if (url.Length > 2048)
                {
                    error = "open_url 的 url 过长（最多 2048 个字符）";
                    return null;
                }
                if (!Uri.TryCreate(url, UriKind.Absolute, out var uri)
                    || (uri.Scheme != Uri.UriSchemeHttp && uri.Scheme != Uri.UriSchemeHttps))
                {
                    error = "open_url 只允许 http:// 或 https:// 开头的合法网址";
                    return null;
                }
                o["url"] = uri.AbsoluteUri;
                break;
            }
            case AgentActions.Wait:
            {
                // 条件等待：until_text / until_window 出现即提前结束，超时才失败；原有固定等待完全兼容
                var untilText = FirstString(args, "until_text", "until", "expect_text", "expect", "text")?.Trim();
                var untilWindow = FirstString(args, "until_window", "window", "until_title", "title")?.Trim();
                if (!string.IsNullOrEmpty(untilText) || !string.IsNullOrEmpty(untilWindow))
                {
                    if (untilText is { Length: > 120 }) untilText = untilText[..120];
                    if (untilWindow is { Length: > 120 }) untilWindow = untilWindow[..120];
                    int timeout = 8000;
                    if (Has(args, "timeout_ms", out _) && !TryInt(args, "timeout_ms", out timeout)
                        || Has(args, "timeout", out _) && !TryInt(args, "timeout", out timeout))
                    {
                        error = "wait 的 timeout_ms 必须是 200~15000 的整数（毫秒）";
                        return null;
                    }
                    timeout = Math.Clamp(timeout, 200, 15000);
                    int poll = 250;
                    if (Has(args, "poll_ms", out _) && !TryInt(args, "poll_ms", out poll)) poll = 250;
                    poll = Math.Clamp(poll, 100, 1500);
                    if (!string.IsNullOrEmpty(untilText)) o["until_text"] = untilText;
                    if (!string.IsNullOrEmpty(untilWindow)) o["until_window"] = untilWindow;
                    o["timeout_ms"] = timeout;
                    o["poll_ms"] = poll;
                    o["ms"] = timeout;
                    break;
                }
                int ms;
                if (!TryInt(args, "ms", out ms) && !TryInt(args, "milliseconds", out ms) && !TryInt(args, "duration_ms", out ms))
                {
                    if (TryInt(args, "seconds", out var seconds)) ms = seconds * 1000;
                    else
                    {
                        error = "wait 需要整数参数 ms（等待毫秒数，范围 100~15000），或提供 until_text / until_window 做条件等待";
                        return null;
                    }
                }
                if (ms < 100 || ms > 15000)
                {
                    error = "wait 的等待时间必须在 100~15000 毫秒之间";
                    return null;
                }
                o["ms"] = ms;
                break;
            }
            case AgentActions.Think:
            {
                var note = FirstString(args, "plan", "note", "text", "content", "reason", "thinking", "steps");
                if (string.IsNullOrWhiteSpace(note)) note = FirstString(args, "goal", "summary");
                if (string.IsNullOrWhiteSpace(note))
                {
                    error = "think 需要字符串参数 note 或 plan（你的分析/计划）";
                    return null;
                }
                note = note.Trim();
                if (note.Length > 1500) note = note[..1500];
                o["note"] = note;
                break;
            }
            case AgentActions.WebSearch:
            {
                var query = FirstString(args, "query", "q", "keyword", "keywords", "text");
                if (string.IsNullOrWhiteSpace(query))
                {
                    error = "web_search 需要字符串参数 query（搜索关键词）";
                    return null;
                }
                query = query.Trim();
                if (query.Length > 200)
                {
                    error = "web_search 的 query 过长（最多 200 个字符）";
                    return null;
                }
                o["query"] = query;
                break;
            }
            case AgentActions.WebFetch:
            {
                var url = (FirstString(args, "url", "href", "link", "target") ?? "").Trim();
                if (url.Length == 0 || !Uri.TryCreate(url, UriKind.Absolute, out var fetchUri)
                    || (fetchUri.Scheme != Uri.UriSchemeHttp && fetchUri.Scheme != Uri.UriSchemeHttps))
                {
                    error = "web_fetch 需要 http:// 或 https:// 开头的合法网址 url";
                    return null;
                }
                if (url.Length > 2048)
                {
                    error = "web_fetch 的 url 过长（最多 2048 个字符）";
                    return null;
                }
                o["url"] = fetchUri.AbsoluteUri;
                break;
            }
            case AgentActions.UseAsset:
            {
                var name = (FirstString(args, "name", "asset", "title", "id", "query", "text") ?? "").Trim();
                if (name.Length == 0)
                {
                    error = "use_asset 需要字符串参数 name（资源库中的资源名称）";
                    return null;
                }
                if (name.Length > 80) name = name[..80];
                o["name"] = name;
                break;
            }
            case AgentActions.ViewImage:
            {
                var path = (FirstString(args, "path", "name", "file", "filename", "image", "query", "text") ?? "").Trim();
                if (path.Length == 0)
                {
                    error = "view_image 需要字符串参数 path（图片文件名或路径）";
                    return null;
                }
                if (path.Length > 500) path = path[..500];
                o["path"] = path;
                break;
            }
            case AgentActions.GetClipboard:
            {
                o["max_chars"] = 6000;
                if (Has(args, "max_chars", out _) && TryInt(args, "max_chars", out var maxChars) && maxChars > 0)
                    o["max_chars"] = Math.Clamp(maxChars, 100, 20000);
                break;
            }
            case AgentActions.SetClipboard:
            {
                var text = FirstString(args, "text", "content", "value");
                if (text == null)
                {
                    error = "set_clipboard 需要字符串参数 text（要写入剪贴板的文字）";
                    return null;
                }
                if (text.Length > 20000)
                {
                    error = "set_clipboard 的 text 过长（最多 20000 个字符）";
                    return null;
                }
                o["text"] = text;
                break;
            }
            case AgentActions.AskUser:
            {
                var question = (FirstString(args, "question", "text", "message") ?? "").Trim();
                if (question.Length == 0)
                {
                    error = "ask_user 需要字符串参数 question（要向用户询问的问题）";
                    return null;
                }
                if (question.Length > 1000) question = question[..1000];
                o["question"] = question;
                break;
            }
            case AgentActions.Finish:
            {
                var message = (FirstString(args, "message", "text", "summary") ?? "任务已完成").Trim();
                if (message.Length == 0) message = "任务已完成";
                if (message.Length > 2000) message = message[..2000];
                o["message"] = message;
                break;
            }
            default:
                error = $"不支持的动作「{rawAction}」";
                return null;
        }

        return o;
    }

    public static string Describe(string action, IReadOnlyDictionary<string, object?> args)
    {
        string S(string key) => args.TryGetValue(key, out var v) && v != null ? v.ToString() ?? "" : "";
        int I(string key, int fallback = 0)
        {
            if (!args.TryGetValue(key, out var v) || v == null) return fallback;
            return v switch
            {
                int i => i,
                long l => (int)l,
                double d => (int)Math.Round(d),
                _ => int.TryParse(v.ToString(), out var p) ? p : fallback
            };
        }
        string ButtonLabel(string b) => b switch { "right" => "右键", "middle" => "中键", _ => "左键" };
        string Btn() => ButtonLabel(string.IsNullOrEmpty(S("button")) ? "left" : S("button"));
        string Short(string text, int max) =>
            text.Length <= max ? text : text[..max] + "…";

        return action switch
        {
            AgentActions.Click => I("count", 1) > 1
                ? $"{Btn()}连点 {I("count", 1)} 次 ({I("x")}, {I("y")})"
                : $"{Btn()}点击 ({I("x")}, {I("y")})",
            AgentActions.MultiClick =>
                $"{Btn()}连点 {I("count", 1)} 次 ({I("x")}, {I("y")})，间隔 {I("interval_ms", 100)} ms",
            AgentActions.HoldAndClick =>
                $"按住 {S("keys")} 并{Btn()}点击 ({I("x")}, {I("y")}) {I("count", 1)} 次（按住 {I("hold_ms", 500)} ms）",
            AgentActions.Move => $"移动鼠标到 ({I("x")}, {I("y")})",
            AgentActions.Drag => $"从 ({I("from_x")}, {I("from_y")}) 拖拽到 ({I("to_x")}, {I("to_y")})",
            AgentActions.Scroll => I("clicks") >= 0
                ? $"在 ({I("x")}, {I("y")}) 向上滚动 {I("clicks")} 格"
                : $"在 ({I("x")}, {I("y")}) 向下滚动 {Math.Abs(I("clicks"))} 格",
            AgentActions.Type => $"输入文字「{Short(S("text").Replace("\r", "").Replace("\n", "↵"), 40)}」",
            AgentActions.Key => $"按键 {S("keys")}",
            AgentActions.ClickText => $"点击文字为「{Short(S("text"), 40)}」的控件",
            AgentActions.OpenApp => string.IsNullOrEmpty(S("args"))
                ? $"打开应用 {Short(S("target"), 60)}"
                : $"打开应用 {Short(S("target"), 40)} {Short(S("args"), 40)}",
            AgentActions.OpenUrl => $"打开网址 {Short(S("url"), 80)}",
            AgentActions.Wait => !string.IsNullOrEmpty(S("until_text")) || !string.IsNullOrEmpty(S("until_window"))
                ? $"等待条件：{(!string.IsNullOrEmpty(S("until_text")) ? $"出现文字「{Short(S("until_text"), 30)}」" : "")}{(!string.IsNullOrEmpty(S("until_window")) ? $"{(!string.IsNullOrEmpty(S("until_text")) ? " 或 " : "")}窗口「{Short(S("until_window"), 30)}」" : "")}（最多 {I("timeout_ms", 8000)} ms）"
                : $"等待 {I("ms")} 毫秒",
            AgentActions.Think => $"思考与规划：{Short(S("note"), 60)}",
            AgentActions.WebSearch => $"联网搜索：{Short(S("query"), 60)}",
            AgentActions.WebFetch => $"读取网页：{Short(S("url"), 80)}",
            AgentActions.UseAsset => $"调用资源库：{Short(S("name"), 50)}",
            AgentActions.ViewImage => $"查看图片：{Short(S("path"), 60)}",
            AgentActions.GetClipboard => "读取剪贴板文字",
            AgentActions.SetClipboard => $"写入剪贴板：{Short(S("text"), 50)}",
            AgentActions.AskUser => $"询问用户：{Short(S("question"), 60)}",
            AgentActions.Finish => $"完成任务：{Short(S("message"), 60)}",
            _ => action
        };
    }
}