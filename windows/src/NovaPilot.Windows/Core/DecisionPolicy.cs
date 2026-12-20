using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;

namespace NovaPilot.Core;

public sealed record ClickOptimization(AgentDecision Decision, bool Adjusted, string? Note);

public sealed record LoopGuardResult(bool Blocked, string? Warning, string? Feedback);

/// <summary>UI 控件行解析后的矩形（坐标与当前观察的坐标空间一致）。</summary>
public sealed record UiTargetRect(string ControlType, string Name, int X, int Y, int W, int H, bool Enabled)
{
    public int CenterX => X + Math.Max(0, W / 2);
    public int CenterY => Y + Math.Max(0, H / 2);
    public long Area => (long)Math.Max(0, W) * Math.Max(0, H);
    public bool Contains(int x, int y) => W > 0 && H > 0 && x >= X && y >= Y && x < X + W && y < Y + H;
}

/// <summary>
/// v1.7.0 决策辅助：把「怎么点、停多久、什么时候判定为打转」从提示词约定变成确定性的程序规则。
/// 所有方法都是纯函数或轻量状态机，方便单元测试，也方便 Android 端按同样规则实现。
/// </summary>
public static class DecisionPolicy
{
    /// <summary>落点不在任何控件内但与控件边缘相距不超过该值（坐标空间像素）时，自动校准到该控件中心。</summary>
    public const int AutoSnapMaxDistance = 18;

    private static readonly Regex UiRectRegex = new(
        @"^\[\d+\]\s+(?<type>\S+)\s+""(?<name>[^""]*)""\s+@\s+\((?<x>-?\d+),(?<y>-?\d+),(?<w>\d+),(?<h>\d+)\)",
        RegexOptions.Compiled);

    /// <summary>解析观察里的 UI 控件行，忽略禁用标记之前的坐标格式变化。</summary>
    public static List<UiTargetRect> ParseUiRects(IReadOnlyList<string>? elements)
    {
        var result = new List<UiTargetRect>();
        if (elements == null) return result;
        foreach (var line in elements)
        {
            if (string.IsNullOrWhiteSpace(line)) continue;
            var m = UiRectRegex.Match(line);
            if (!m.Success) continue;
            if (!int.TryParse(m.Groups["x"].Value, out var x)
                || !int.TryParse(m.Groups["y"].Value, out var y)
                || !int.TryParse(m.Groups["w"].Value, out var w)
                || !int.TryParse(m.Groups["h"].Value, out var h)) continue;
            var name = m.Groups["name"].Value.Trim();
            if (name.Length == 0 || w <= 0 || h <= 0) continue;
            var enabled = !line.Contains("[禁用]", StringComparison.Ordinal);
            result.Add(new UiTargetRect(m.Groups["type"].Value, name, x, y, w, h, enabled));
        }
        return result;
    }

    /// <summary>
    /// 动作执行的推荐最低停顿：打开应用/网页需要更久，点击/按键较短；用户设置的步进间隔作为下限。
    /// 这样用户把间隔调到 0 追求速度时，也不会在应用还没弹出来时立刻截下一帧。
    /// </summary>
    public static int SettleDelayMs(AgentDecision decision, int configuredMinMs)
    {
        var min = decision.Action switch
        {
            AgentActions.OpenApp => 800,
            AgentActions.OpenUrl => 900,
            AgentActions.Click => 160,
            AgentActions.MultiClick => 180,
            AgentActions.ClickText => 180,
            AgentActions.HoldAndClick => 180,
            AgentActions.Key => 140,
            AgentActions.Type => 100,
            AgentActions.Scroll => 180,
            AgentActions.Drag => 80,
            AgentActions.Wait => 0,
            _ => 0
        };
        return Math.Max(Math.Max(0, configuredMinMs), min);
    }

    /// <summary>
    /// 动作签名：用于识别「完全相同的重复动作」。不包含 thought 和自动校准备注，
    /// 坐标、按钮、次数、文字等所有参数排序后拼接。
    /// </summary>
    public static string Signature(AgentDecision decision)
    {
        var sb = new StringBuilder(decision.Action);
        foreach (var kv in decision.Args.OrderBy(k => k.Key, StringComparer.OrdinalIgnoreCase))
        {
            if (kv.Key.Equals("_snap_note", StringComparison.OrdinalIgnoreCase)) continue;
            sb.Append('|').Append(kv.Key.ToLowerInvariant()).Append('=');
            sb.Append(kv.Value switch
            {
                null => "",
                string s => s,
                IEnumerable<string> list => string.Join(",", list),
                IFormattable f => f.ToString(null, CultureInfo.InvariantCulture),
                _ => kv.Value.ToString() ?? ""
            });
        }
        return sb.ToString();
    }

    private static double DistanceToRect(int x, int y, UiTargetRect r)
    {
        if (r.Contains(x, y)) return 0;
        var dx = x < r.X ? r.X - x : (x >= r.X + r.W ? x - (r.X + r.W - 1) : 0);
        var dy = y < r.Y ? r.Y - y : (y >= r.Y + r.H ? y - (r.Y + r.H - 1) : 0);
        return Math.Sqrt(dx * dx + dy * dy);
    }

    /// <summary>
    /// 点击自动校准：如果落点没有落在任何可见控件内，但与某个已命名、未禁用的控件边缘相距很近，
    /// 就把坐标校准到该控件中心，减少「差几像素没点到」的情况。
    /// 已经在控件内部的点击（例如拖动条、画布具体位置）保持原样，不擅自移动。
    /// </summary>
    public static ClickOptimization OptimizeClick(AgentDecision decision, DesktopObservation? obs)
    {
        if (obs == null || decision.Action is not (AgentActions.Click or AgentActions.MultiClick))
            return new ClickOptimization(decision, false, null);

        var x = decision.GetInt("x");
        var y = decision.GetInt("y");
        var coordW = Math.Max(1, obs.CoordWidth);
        var coordH = Math.Max(1, obs.CoordHeight);
        if (x < 0 || y < 0 || x >= coordW || y >= coordH)
            return new ClickOptimization(decision, false, null);

        var rects = ParseUiRects(obs.UiElements);
        if (rects.Count == 0) return new ClickOptimization(decision, false, null);

        // 已经落在某个控件上（包括禁用控件）：尊重模型原始落点，不自动移动
        if (rects.Any(r => r.Contains(x, y))) return new ClickOptimization(decision, false, null);

        UiTargetRect? best = null;
        double bestDist = double.MaxValue;
        long bestArea = long.MaxValue;
        foreach (var r in rects)
        {
            if (!r.Enabled) continue;
            var dist = DistanceToRect(x, y, r);
            if (dist > AutoSnapMaxDistance) continue;
            if (dist < bestDist - 0.001 || (Math.Abs(dist - bestDist) <= 0.001 && r.Area < bestArea))
            {
                best = r;
                bestDist = dist;
                bestArea = r.Area;
            }
        }
        if (best == null) return new ClickOptimization(decision, false, null);

        var cx = best.CenterX;
        var cy = best.CenterY;
        if (cx == x && cy == y) return new ClickOptimization(decision, false, null);
        cx = Math.Clamp(cx, 0, coordW - 1);
        cy = Math.Clamp(cy, 0, coordH - 1);

        var args = new Dictionary<string, object?>(StringComparer.OrdinalIgnoreCase);
        foreach (var kv in decision.Args) args[kv.Key] = kv.Value;
        args["x"] = cx;
        args["y"] = cy;
        var adjusted = new AgentDecision
        {
            Thought = decision.Thought,
            Action = decision.Action,
            Args = args,
            Summary = DecisionParser.Describe(decision.Action, args)
        };
        var note = $"落点 ({x}, {y}) 距控件「{best.Name}」边缘仅 {Math.Max(1, Math.Round(bestDist)):0} 像素，已自动校准到控件中心 ({cx}, {cy})";
        return new ClickOptimization(adjusted, true, note);
    }

    /// <summary>点击落点反馈：优先给出命中的最小控件；未命中时给出 80 像素内最近控件及中心坐标。</summary>
    public static string DescribeClickTarget(DesktopObservation? obs, int x, int y)
    {
        var elements = obs?.UiElements;
        if (elements == null || elements.Count == 0)
            return "落点未命中已列出的控件（当前观察没有控件信息，请结合下一张截图确认）";
        var rects = ParseUiRects(elements);
        UiTargetRect? hit = null;
        foreach (var r in rects)
        {
            if (!r.Contains(x, y)) continue;
            if (hit == null || r.Area < hit.Area) hit = r;
        }
        if (hit != null)
        {
            return hit.Enabled
                ? $"落点命中控件「{hit.Name}」"
                : $"落点命中控件「{hit.Name}」（该控件当前为禁用状态，点击可能无效）";
        }

        UiTargetRect? nearest = null;
        var nearestDist = double.MaxValue;
        foreach (var r in rects)
        {
            if (!r.Enabled) continue;
            var dist = DistanceToRect(x, y, r);
            if (dist < nearestDist)
            {
                nearestDist = dist;
                nearest = r;
            }
        }
        if (nearest != null && nearestDist <= 80)
        {
            return $"落点未命中控件（最近控件「{nearest.Name}」中心({nearest.CenterX},{nearest.CenterY})，相距 {nearestDist:0} 像素；可优先用 click_text 或改点其中心）";
        }
        return "落点未命中已列出的控件（可能点在空白处、图标或自绘区域，请核对下一张截图）";
    }

    /// <summary>
    /// 界面指纹：同时纳入前台窗口、UI 控件树与截图哈希（有截图时）。
    /// 旧版只取控件树，网页滚动/画布变化时控件树不变会被误判为「没有变化」；同时纳入截图后能更真实反映界面是否变化。
    /// </summary>
    public static string? UiFingerprint(DesktopObservation? obs)
    {
        if (obs == null) return null;
        var elements = obs.UiElements ?? new List<string>();
        string? shot = null;
        if (obs.ScreenshotIncluded && !string.IsNullOrWhiteSpace(obs.ScreenshotBase64))
        {
            byte[] bytes;
            try { bytes = Convert.FromBase64String(obs.ScreenshotBase64); }
            catch { bytes = Encoding.UTF8.GetBytes(obs.ScreenshotBase64); }
            shot = Convert.ToHexString(SHA256.HashData(bytes));
        }
        if (elements.Count == 0 && shot == null) return null;

        var sb = new StringBuilder();
        sb.Append("title:").Append(obs.ForegroundTitle ?? "").Append('\n');
        if (elements.Count > 0)
        {
            sb.Append("ui:\n").Append(string.Join("\n", elements));
        }
        if (shot != null)
        {
            sb.Append("\nshot:").Append(shot);
        }
        return Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(sb.ToString())));
    }
}

/// <summary>
/// 循环/重复动作保护：相同动作在失败或界面无变化后连续第 3 次出现时直接阻止执行；
/// 第 2 次给出警告；A→B→A→B 循环给出提醒。
/// </summary>
public sealed class DecisionLoopGuard
{
    public const int RepeatBlockThreshold = 3;
    private const int MaxHistory = 8;

    private string _lastSignature = "";
    private int _sameCount;
    private readonly List<string> _history = new();

    public LoopGuardResult Inspect(AgentDecision decision, bool lastAttemptBad)
    {
        var sig = DecisionPolicy.Signature(decision);
        if (sig == _lastSignature) _sameCount++;
        else
        {
            _lastSignature = sig;
            _sameCount = 1;
        }

        var device = AgentActions.IsDeviceAction(decision.Action);
        if (device && _sameCount >= RepeatBlockThreshold && lastAttemptBad)
        {
            return new LoopGuardResult(
                true,
                null,
                $"决策保护：同一个动作「{decision.Summary}」已经连续 {_sameCount - 1} 次没有产生预期效果，本次已阻止重复执行。请立刻换一种做法：改用 click_text 按文字点击、改点控件的中心坐标、按 Esc/Tab/Enter 等快捷键、滚动查找，或调用 ask_user；不要原样再试。");
        }

        string? warning = null;
        if (device && _sameCount >= 2 && lastAttemptBad)
        {
            warning = $"【重复动作提醒】你上一次执行了相同动作「{decision.Summary}」，但失败或界面没有变化。再次原样执行大概率仍然无效；如果这次还无效，程序会直接阻止第 3 次重复，请准备改换方式。";
        }

        if (device && _history.Count >= 2)
        {
            var seq = _history.TakeLast(5).ToList();
            seq.Add(sig);
            if (seq.Count >= 4)
            {
                var tail = seq.TakeLast(4).ToList();
                if (tail[0] == tail[2] && tail[1] == tail[3])
                {
                    var cycle = "检测到你正在重复一组两步循环操作（A→B→A→B…）。如果界面没有按预期推进，请停止循环、重新分析目标并换一条路径；不要继续重复同样的两步。";
                    warning = warning == null ? cycle : warning + "\n" + cycle;
                }
            }
        }
        return new LoopGuardResult(false, warning, null);
    }

    public void Record(AgentDecision decision)
    {
        _history.Add(DecisionPolicy.Signature(decision));
        while (_history.Count > MaxHistory) _history.RemoveAt(0);
    }

    public void Reset()
    {
        _lastSignature = "";
        _sameCount = 0;
        _history.Clear();
    }
}