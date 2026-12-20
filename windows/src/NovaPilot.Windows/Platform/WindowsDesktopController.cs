using System.ComponentModel;
using System.Diagnostics;
using System.Text.RegularExpressions;
using System.Windows;
using System.Windows.Automation;
using NovaPilot.Core;

namespace NovaPilot.Platform;

public sealed class WindowsDesktopController : IDesktopController
{
    public Task<ActionResult> ExecuteAsync(AgentDecision decision, DesktopObservation observation, CancellationToken ct)
    {
        return Task.Run(() => ExecuteSync(decision, observation, ct), ct);
    }

    private static ActionResult ExecuteSync(AgentDecision decision, DesktopObservation observation, CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        try
        {
            switch (decision.Action)
            {
                case AgentActions.Click:
                case AgentActions.MultiClick:
                {
                    var err = ToPhysical(observation, decision.GetInt("x"), decision.GetInt("y"), out var px, out var py);
                    if (err != null) return ActionResult.Fail(err);
                    var button = decision.GetString("button") ?? "left";
                    var count = Math.Max(1, decision.GetInt("count", 1));
                    var interval = Math.Max(50, decision.GetInt("interval_ms", 100));
                    InputSimulator.Click(px, py, button, count, interval, ct);
                    var hit = DescribeClickTarget(observation, decision.GetInt("x"), decision.GetInt("y"));
                    return ActionResult.Ok(count > 1
                        ? $"已在 ({decision.GetInt("x")}, {decision.GetInt("y")}) {ButtonLabel(button)}连点 {count} 次；{hit}"
                        : $"已在 ({decision.GetInt("x")}, {decision.GetInt("y")}) {ButtonLabel(button)}单击；{hit}");
                }
                case AgentActions.HoldAndClick:
                {
                    var err = ToPhysical(observation, decision.GetInt("x"), decision.GetInt("y"), out var px, out var py);
                    if (err != null) return ActionResult.Fail(err);
                    var keys = decision.GetString("keys") ?? "";
                    var button = decision.GetString("button") ?? "left";
                    var count = Math.Max(1, decision.GetInt("count", 1));
                    var interval = Math.Max(50, decision.GetInt("interval_ms", 100));
                    var holdMs = Math.Max(100, decision.GetInt("hold_ms", 500));
                    InputSimulator.HoldKeysAndClick(keys, px, py, button, count, interval, holdMs, ct);
                    var hit = DescribeClickTarget(observation, decision.GetInt("x"), decision.GetInt("y"));
                    return ActionResult.Ok($"已按住 {keys} 并{ButtonLabel(button)}点击 ({decision.GetInt("x")}, {decision.GetInt("y")}) {count} 次，持续 {holdMs} ms（已释放按键）；{hit}");
                }
                case AgentActions.Move:
                {
                    var err = ToPhysical(observation, decision.GetInt("x"), decision.GetInt("y"), out var px, out var py);
                    if (err != null) return ActionResult.Fail(err);
                    InputSimulator.MoveTo(px, py);
                    return ActionResult.Ok($"鼠标已移动到 ({decision.GetInt("x")}, {decision.GetInt("y")})");
                }
                case AgentActions.Drag:
                {
                    var err = ToPhysical(observation, decision.GetInt("from_x"), decision.GetInt("from_y"), out var fx, out var fy);
                    if (err != null) return ActionResult.Fail(err);
                    err = ToPhysical(observation, decision.GetInt("to_x"), decision.GetInt("to_y"), out var tx, out var ty);
                    if (err != null) return ActionResult.Fail(err);
                    InputSimulator.Drag(fx, fy, tx, ty, decision.GetInt("duration_ms", 600), ct);
                    return ActionResult.Ok($"已从 ({decision.GetInt("from_x")}, {decision.GetInt("from_y")}) 拖拽到 ({decision.GetInt("to_x")}, {decision.GetInt("to_y")})");
                }
                case AgentActions.Scroll:
                {
                    var err = ToPhysical(observation, decision.GetInt("x"), decision.GetInt("y"), out var px, out var py);
                    if (err != null) return ActionResult.Fail(err);
                    var clicks = decision.GetInt("clicks");
                    InputSimulator.Scroll(px, py, clicks);
                    return ActionResult.Ok(clicks > 0
                        ? $"已在 ({decision.GetInt("x")}, {decision.GetInt("y")}) 向上滚动 {clicks} 格"
                        : $"已在 ({decision.GetInt("x")}, {decision.GetInt("y")}) 向下滚动 {Math.Abs(clicks)} 格");
                }
                case AgentActions.Type:
                {
                    var text = decision.GetString("text") ?? "";
                    if (text.Length == 0) return ActionResult.Fail("没有可输入的文字");
                    InputSimulator.TypeText(text);
                    return ActionResult.Ok($"已输入 {text.Length} 个字符");
                }
                case AgentActions.Key:
                {
                    var keys = decision.GetString("keys") ?? "";
                    InputSimulator.SendKeyChord(keys);
                    return ActionResult.Ok($"已按下 {keys}");
                }
                case AgentActions.ClickText:
                {
                    var text = decision.GetString("text") ?? "";
                    var button = decision.GetString("button") ?? "left";
                    var count = Math.Max(1, decision.GetInt("count", 1));
                    var interval = Math.Max(50, decision.GetInt("interval_ms", 100));
                    return ClickByText(text, button, count, interval, ct);
                }
                case AgentActions.OpenApp:
                {
                    var target = (decision.GetString("target") ?? "").Trim();
                    var args = decision.GetString("args") ?? "";
                    if (target.Length == 0) return ActionResult.Fail("open_app 缺少 target");
                    try
                    {
                        var psi = new ProcessStartInfo
                        {
                            FileName = target,
                            Arguments = args,
                            UseShellExecute = true
                        };
                        var proc = Process.Start(psi);
                        Thread.Sleep(120);
                        return ActionResult.Ok($"已请求打开应用「{target}」" + (proc != null ? $"（PID {proc.Id}）" : ""));
                    }
                    catch (Exception ex) when (ex is Win32Exception or InvalidOperationException or FileNotFoundException)
                    {
                        return ActionResult.Fail($"无法打开「{target}」：{ex.Message}。请确认应用名称/路径正确，或改用 Win 搜索（key: Win）后输入应用名。");
                    }
                }
                case AgentActions.OpenUrl:
                {
                    var url = decision.GetString("url") ?? "";
                    if (!Uri.TryCreate(url, UriKind.Absolute, out var uri)
                        || (uri.Scheme != Uri.UriSchemeHttp && uri.Scheme != Uri.UriSchemeHttps))
                    {
                        return ActionResult.Fail("open_url 只允许 http:// 或 https:// 地址");
                    }
                    try
                    {
                        Process.Start(new ProcessStartInfo(uri.AbsoluteUri) { UseShellExecute = true });
                        Thread.Sleep(120);
                        return ActionResult.Ok($"已请求用默认浏览器打开 {uri.AbsoluteUri}");
                    }
                    catch (Exception ex) when (ex is Win32Exception or InvalidOperationException)
                    {
                        return ActionResult.Fail($"无法打开网址：{ex.Message}");
                    }
                }
                default:
                    return ActionResult.Fail($"Windows 桌面控制器不支持动作：{decision.Action}");
            }
        }
        catch (OperationCanceledException)
        {
            throw;
        }
        catch (Exception ex)
        {
            return ActionResult.Fail("桌面操作失败：" + ex.Message);
        }
    }

    private static readonly Regex UiElementLineRegex = new(
        @"^\[\d+\]\s+\S+\s+""(?<name>[^""]*)""\s+@\s+\((?<x>-?\d+),(?<y>-?\d+),(?<w>\d+),(?<h>\d+)\)",
        RegexOptions.Compiled);

    /// <summary>
    /// 用点击前那一帧观察里的 UI 控件列表（与截图同一坐标空间）判断落点落在哪个控件上，
    /// 返回「落点命中控件「…」」或未命中提示，供模型核对是否点错。
    /// </summary>
    public static string DescribeClickTarget(DesktopObservation obs, int x, int y)
        => DecisionPolicy.DescribeClickTarget(obs, x, y);

    private static string ButtonLabel(string button) => button switch
    {
        "right" => "右键",
        "middle" => "中键",
        _ => "左键"
    };

    /// <summary>把模型使用的「坐标空间」坐标换算成物理屏幕坐标。</summary>
    public static string? ToPhysical(DesktopObservation obs, int x, int y, out int physicalX, out int physicalY)
    {
        physicalX = 0;
        physicalY = 0;
        var coordW = Math.Max(1, obs.CoordWidth);
        var coordH = Math.Max(1, obs.CoordHeight);
        if (x < 0 || y < 0 || x >= coordW || y >= coordH)
        {
            return $"坐标 ({x}, {y}) 超出当前坐标空间 {coordW}×{coordH}（允许范围 x: 0~{coordW - 1}，y: 0~{coordH - 1}）";
        }
        var screenW = Math.Max(1, obs.ScreenWidth);
        var screenH = Math.Max(1, obs.ScreenHeight);
        var px = obs.VirtualLeft + (int)Math.Round(x * screenW / (double)coordW);
        var py = obs.VirtualTop + (int)Math.Round(y * screenH / (double)coordH);
        physicalX = Math.Clamp(px, obs.VirtualLeft, obs.VirtualLeft + screenW - 1);
        physicalY = Math.Clamp(py, obs.VirtualTop, obs.VirtualTop + screenH - 1);
        return null;
    }

    private static ActionResult ClickByText(string text, string button, int count, int intervalMs, CancellationToken ct)
    {
        var target = (text ?? "").Trim();
        if (target.Length == 0) return ActionResult.Fail("click_text 缺少要点击的文字");
        var fg = Win32.GetForegroundWindow();
        if (fg == IntPtr.Zero) return ActionResult.Fail("没有找到前台窗口，无法按文字查找控件");

        try
        {
            var root = AutomationElement.FromHandle(fg);
            if (root == null) return ActionResult.Fail("无法访问前台窗口的 UI 自动化树");
            var walker = TreeWalker.ControlViewWalker;
            var sw = Stopwatch.StartNew();
            var seenNames = new List<string>();
            var visited = 0;
            AutomationElement? best = null;
            var bestScore = int.MinValue;
            string bestName = "";

            void Walk(AutomationElement node, int depth)
            {
                if (depth > 8 || visited >= 600 || sw.ElapsedMilliseconds > 1400 || bestScore >= 1000) return;
                ct.ThrowIfCancellationRequested();
                AutomationElement? child;
                try { child = walker.GetFirstChild(node); }
                catch { return; }
                while (child != null)
                {
                    visited++;
                    if (visited >= 600 || sw.ElapsedMilliseconds > 1400 || bestScore >= 1000) break;
                    AutomationElement? next;
                    try { next = walker.GetNextSibling(child); } catch { next = null; }
                    try
                    {
                        var name = (child.Current.Name ?? "").Replace("\r", " ").Replace("\n", " ").Trim();
                        if (!string.IsNullOrEmpty(name) && !child.Current.IsOffscreen)
                        {
                            if (seenNames.Count < 8 && name.Length <= 24
                                && !seenNames.Contains(name, StringComparer.OrdinalIgnoreCase))
                                seenNames.Add(name);
                            var score = -1;
                            if (name.Equals(target, StringComparison.OrdinalIgnoreCase)) score = 1000;
                            else if (name.StartsWith(target, StringComparison.OrdinalIgnoreCase)) score = 800 - Math.Min(200, name.Length - target.Length);
                            else if (name.Contains(target, StringComparison.OrdinalIgnoreCase)) score = 600 - Math.Min(200, name.Length - target.Length);
                            if (score > bestScore)
                            {
                                var rect = child.Current.BoundingRectangle;
                                if (!rect.IsEmpty && rect.Width >= 1 && rect.Height >= 1)
                                {
                                    best = child;
                                    bestScore = score;
                                    bestName = name;
                                }
                            }
                        }
                    }
                    catch
                    {
                        // 忽略失效节点
                    }
                    Walk(child, depth + 1);
                    child = next;
                }
            }

            Walk(root, 0);
            if (best == null)
            {
                var candidates = seenNames.Count > 0
                    ? $"当前窗口可见控件示例：{string.Join("、", seenNames.Select(n => $"「{n}」"))}。"
                    : "";
                return ActionResult.Fail($"当前前台窗口中没有找到文字包含「{text}」的可见控件。{candidates}请改用这些控件的准确文字或结合截图坐标点击，也可以先滚动/切换窗口后再试。");
            }

            // 双击 / 连点 / 非左键：直接鼠标点击控件中心
            if (count == 1 && button == "left")
            {
                try
                {
                    if (best.TryGetCurrentPattern(InvokePattern.Pattern, out var patternObj) && patternObj is InvokePattern invoke)
                    {
                        invoke.Invoke();
                        Thread.Sleep(60);
                        return ActionResult.Ok($"已通过 UI 自动化调用控件「{bestName}」");
                    }
                }
                catch
                {
                    // Invoke 失败时退回鼠标点击
                }
            }

            var bounds = best.Current.BoundingRectangle;
            var cx = (int)Math.Round(bounds.Left + bounds.Width / 2);
            var cy = (int)Math.Round(bounds.Top + bounds.Height / 2);
            InputSimulator.Click(cx, cy, button, count, intervalMs, ct);
            return ActionResult.Ok($"已{ButtonLabel(button)}点击控件「{bestName}」{ (count > 1 ? $" {count} 次" : "") }");
        }
        catch (OperationCanceledException)
        {
            throw;
        }
        catch (Exception ex)
        {
            return ActionResult.Fail("按文字点击失败：" + ex.Message);
        }
    }
}