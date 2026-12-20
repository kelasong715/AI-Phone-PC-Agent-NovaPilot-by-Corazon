using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Text;
using System.Windows;
using System.Windows.Automation;
using NovaPilot.Core;

namespace NovaPilot.Platform;

public sealed record WindowSnapshot(
    int VirtualLeft,
    int VirtualTop,
    int ScreenWidth,
    int ScreenHeight,
    double DpiScale,
    string ForegroundTitle,
    string ForegroundProcess,
    List<string> VisibleWindows,
    List<string> UiElements);

public static class WindowInspector
{
    public static IntPtr GetForegroundWindowHandle() => Win32.GetForegroundWindow();

    public static void TryRestoreForeground(IntPtr hwnd)
    {
        try
        {
            if (hwnd != IntPtr.Zero && Win32.IsWindow(hwnd) && Win32.IsWindowVisible(hwnd))
            {
                Win32.SetForegroundWindow(hwnd);
            }
        }
        catch
        {
            // 恢复前台窗口失败不影响任务继续
        }
    }

    public static WindowSnapshot Capture(bool includeUiTree)
    {
        var vx = Win32.GetVirtualLeft();
        var vy = Win32.GetVirtualTop();
        var vw = Win32.GetVirtualWidth();
        var vh = Win32.GetVirtualHeight();
        double dpiScale = 1.0;
        try
        {
            var systemDpi = Win32.GetDpiForSystem();
            if (systemDpi > 0)
            {
                dpiScale = systemDpi / 96.0;
            }
            else
            {
                var dc = Win32.GetDC(IntPtr.Zero);
                if (dc != IntPtr.Zero)
                {
                    var dpi = Win32.GetDeviceCaps(dc, Win32.LOGPIXELSX);
                    if (dpi > 0) dpiScale = dpi / 96.0;
                    Win32.ReleaseDC(IntPtr.Zero, dc);
                }
            }
        }
        catch
        {
            // 获取 DPI 失败不影响主流程
        }

        var foreground = Win32.GetForegroundWindow();
        var fgTitle = foreground != IntPtr.Zero ? GetWindowTitle(foreground) : "";
        var fgProcess = foreground != IntPtr.Zero ? GetProcessName(foreground) : "";

        var windows = new List<string>();
        var ownPid = (uint)Environment.ProcessId;
        Win32.EnumWindows((hWnd, _) =>
        {
            try
            {
                if (!Win32.IsWindowVisible(hWnd)) return true;
                var title = GetWindowTitle(hWnd);
                if (string.IsNullOrWhiteSpace(title)) return true;
                Win32.GetWindowThreadProcessId(hWnd, out var pid);
                if (pid == ownPid) return true;
                var cls = GetClassName(hWnd);
                if (cls is "Progman" or "WorkerW" or "Shell_TrayWnd" or "Shell_SecondaryTrayWnd" or "Windows.UI.Core.CoreWindow")
                {
                    return true;
                }
                var proc = GetProcessNameById(pid);
                var line = proc.Length > 0 ? $"「{title}」（{proc}）" : $"「{title}」";
                if (!windows.Contains(line)) windows.Add(line);
            }
            catch
            {
                // 单个窗口枚举失败不影响其他窗口
            }
            return windows.Count < 16;
        }, IntPtr.Zero);

        var uiElements = new List<string>();
        if (includeUiTree && foreground != IntPtr.Zero)
        {
            uiElements = CollectUiElements(foreground, vx, vy, vw, vh, maxCount: 60);
        }

        return new WindowSnapshot(vx, vy, vw, vh, dpiScale, fgTitle, fgProcess, windows, uiElements);
    }

    private static string GetWindowTitle(IntPtr hWnd)
    {
        var len = Win32.GetWindowTextLengthW(hWnd);
        if (len <= 0) return "";
        var sb = new StringBuilder(Math.Min(len + 2, 512));
        Win32.GetWindowTextW(hWnd, sb, sb.Capacity);
        return sb.ToString().Trim();
    }

    private static string GetClassName(IntPtr hWnd)
    {
        var sb = new StringBuilder(256);
        var len = Win32.GetClassNameW(hWnd, sb, sb.Capacity);
        return len > 0 ? sb.ToString(0, len) : "";
    }

    private static string GetProcessName(IntPtr hWnd)
    {
        Win32.GetWindowThreadProcessId(hWnd, out var pid);
        return GetProcessNameById(pid);
    }

    private static string GetProcessNameById(uint pid)
    {
        if (pid == 0) return "";
        try
        {
            using var proc = Process.GetProcessById((int)pid);
            return proc.ProcessName;
        }
        catch
        {
            return "";
        }
    }

    private static readonly HashSet<string> InteractiveControlTypes = new(StringComparer.OrdinalIgnoreCase)
    {
        "Button", "CheckBox", "RadioButton", "MenuItem", "TabItem", "ComboBox", "Hyperlink",
        "SplitButton", "ListItem", "TreeItem", "Slider", "Spinner", "Edit", "Document", "DataItem"
    };

    private static readonly HashSet<string> ContainerControlTypes = new(StringComparer.OrdinalIgnoreCase)
    {
        "Pane", "Group", "Window", "Custom", "List", "Tree", "MenuBar", "ToolBar", "Tab", "Table"
    };

    /// <summary>
    /// v1.7.0：改为广度优先（BFS）+ 交互控件优先，避免深度优先时左侧第一个分支就把 45 个名额占满，
    /// 导致右侧的「确定/发送/保存」等关键按钮没有出现在观察里。
    /// 每行额外输出「中心(cx,cy)」与禁用标记，模型可直接抄中心坐标，无需自己心算。
    /// </summary>
    private static List<string> CollectUiElements(IntPtr foregroundHwnd, int vx, int vy, int vw, int vh, int maxCount)
    {
        var candidates = new List<(int Priority, int Order, string Line)>();
        var sw = Stopwatch.StartNew();
        try
        {
            var root = AutomationElement.FromHandle(foregroundHwnd);
            if (root == null) return new List<string>();
            var walker = TreeWalker.ControlViewWalker;
            var queue = new Queue<(AutomationElement Node, int Depth)>();
            queue.Enqueue((root, 0));
            var visited = 0;
            var order = 0;
            var seen = new HashSet<string>(StringComparer.Ordinal);
            var containerCount = 0;

            while (queue.Count > 0 && sw.ElapsedMilliseconds <= 1100 && visited < 360)
            {
                var (node, depth) = queue.Dequeue();
                if (depth >= 8) continue;
                AutomationElement? child = null;
                try { child = walker.GetFirstChild(node); }
                catch { continue; }
                while (child != null)
                {
                    if (sw.ElapsedMilliseconds > 1100 || visited >= 360) break;
                    visited++;
                    AutomationElement? next = null;
                    try { next = walker.GetNextSibling(child); } catch { next = null; }

                    try
                    {
                        if (candidates.Count < maxCount * 4)
                            queue.Enqueue((child, depth + 1));

                        if (child.Current.IsOffscreen) { child = next; continue; }
                        var rect = child.Current.BoundingRectangle;
                        if (rect.IsEmpty || rect.Width < 2 || rect.Height < 2
                            || double.IsInfinity(rect.Width) || double.IsInfinity(rect.Height))
                        {
                            child = next;
                            continue;
                        }
                        if (rect.Right < vx || rect.Bottom < vy || rect.Left > vx + vw || rect.Top > vy + vh)
                        {
                            child = next;
                            continue;
                        }

                        var name = (child.Current.Name ?? "").Replace("\r", " ").Replace("\n", " ").Trim();
                        if (name.Length > 42) name = name[..42] + "…";
                        var controlType = child.Current.ControlType?.ProgrammaticName ?? "ControlType.Custom";
                        if (controlType.StartsWith("ControlType.", StringComparison.Ordinal)) controlType = controlType["ControlType.".Length..];
                        var enabled = child.Current.IsEnabled;
                        var include = name.Length > 0 || controlType is "Edit" or "Document" or "ComboBox" or "List";
                        if (!include) { child = next; continue; }

                        var isContainer = ContainerControlTypes.Contains(controlType);
                        // 容器只保留少量（最多 8 个），把名额留给真正可点击的控件
                        if (isContainer && !name.Contains("输入", StringComparison.Ordinal) && containerCount >= 8)
                        {
                            child = next;
                            continue;
                        }

                        var x = (int)Math.Round(rect.Left - vx);
                        var y = (int)Math.Round(rect.Top - vy);
                        var w = Math.Max(1, (int)Math.Round(rect.Width));
                        var h = Math.Max(1, (int)Math.Round(rect.Height));
                        var cx = x + w / 2;
                        var cy = y + h / 2;
                        var displayName = name.Length > 0 ? name : "（未命名）";
                        var disabled = enabled ? "" : " [禁用]";
                        var line = $"{controlType} \"{displayName}\" @ ({x},{y},{w},{h}) 中心({cx},{cy}){disabled}";
                        if (!seen.Add(line)) { child = next; continue; }

                        int priority;
                        if (InteractiveControlTypes.Contains(controlType))
                        {
                            priority = 1000 - depth * 8 + (name.Length > 0 ? 120 : 0) + (enabled ? 20 : -60);
                            if (controlType is "Edit" or "Document" or "ComboBox") priority += 30;
                            if (controlType is "Button" or "MenuItem" or "TabItem" or "Hyperlink" or "SplitButton") priority += 40;
                            if (!enabled) priority -= 120;
                        }
                        else if (controlType is "Text" or "Image")
                        {
                            priority = 200 - depth * 6 + (name.Length > 0 && name.Length <= 16 ? 30 : 0) + (enabled ? 0 : -50);
                        }
                        else if (isContainer)
                        {
                            containerCount++;
                            priority = 20 - depth * 2 + (name.Length > 0 ? 15 : 0);
                        }
                        else
                        {
                            priority = 60 - depth * 4 + (enabled ? 0 : -30);
                        }

                        candidates.Add((priority, order++, line));
                    }
                    catch
                    {
                        // 忽略失效节点
                    }
                    child = next;
                }
            }
        }
        catch
        {
            // UIA 获取失败时返回已收集的内容
        }

        return candidates
            .OrderByDescending(c => c.Priority)
            .ThenBy(c => c.Order)
            .Take(maxCount)
            .Select((c, i) => $"[{i + 1}] {c.Line}")
            .ToList();
    }
}