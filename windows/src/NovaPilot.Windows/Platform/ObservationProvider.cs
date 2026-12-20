using System.Text.RegularExpressions;
using NovaPilot.Core;

namespace NovaPilot.Platform;

public static class ObservationProvider
{
    private static readonly Regex RectPattern = new(@"@ \((\d+),(\d+),(\d+),(\d+)\)", RegexOptions.Compiled);

    /// <summary>
    /// 采集一帧桌面观察：窗口信息、UIA 控件树，以及可选的 JPEG 截图。
    /// 所有坐标统一换算到「坐标空间」：有截图时等于截图尺寸，没有截图时等于物理屏幕尺寸。
    /// </summary>
    public static DesktopObservation Capture(bool includeVision, int maxScreenshotWidth = 1280, int jpegQuality = 68)
    {
        var snapshot = WindowInspector.Capture(includeUiTree: true);
        var obs = new DesktopObservation
        {
            VirtualLeft = snapshot.VirtualLeft,
            VirtualTop = snapshot.VirtualTop,
            ScreenWidth = snapshot.ScreenWidth,
            ScreenHeight = snapshot.ScreenHeight,
            DpiScale = snapshot.DpiScale,
            ForegroundTitle = snapshot.ForegroundTitle,
            ForegroundProcess = snapshot.ForegroundProcess,
            VisibleWindows = snapshot.VisibleWindows,
            UiElements = snapshot.UiElements,
            CapturedAt = DateTimeOffset.Now
        };

        if (includeVision)
        {
            var cap = DesktopCapture.CaptureVirtualScreen(maxScreenshotWidth, jpegQuality);
            if (cap.Success && !string.IsNullOrEmpty(cap.Base64) && cap.Width > 0 && cap.Height > 0)
            {
                obs = obs with
                {
                    ScreenshotIncluded = true,
                    ScreenshotBase64 = cap.Base64,
                    ScreenshotWidth = cap.Width,
                    ScreenshotHeight = cap.Height
                };
            }
            else
            {
                obs = obs with { ScreenshotError = cap.Error ?? "未知截图错误" };
            }
        }

        var coordWidth = obs.CoordWidth;
        if (obs.ScreenWidth > 0 && coordWidth > 0 && coordWidth != obs.ScreenWidth)
        {
            var scale = coordWidth / (double)obs.ScreenWidth;
            var scaled = new List<string>(obs.UiElements.Count);
            foreach (var line in obs.UiElements)
            {
                scaled.Add(ScaleLine(line, scale, coordWidth, obs.CoordHeight));
            }
            obs = obs with { UiElements = scaled };
        }
        return obs;
    }

    private static string ScaleLine(string line, double scale, int coordWidth, int coordHeight)
    {
        var match = RectPattern.Match(line);
        if (!match.Success) return line;
        int x = (int)Math.Round(int.Parse(match.Groups[1].Value) * scale);
        int y = (int)Math.Round(int.Parse(match.Groups[2].Value) * scale);
        int w = Math.Max(1, (int)Math.Round(int.Parse(match.Groups[3].Value) * scale));
        int h = Math.Max(1, (int)Math.Round(int.Parse(match.Groups[4].Value) * scale));
        x = Math.Clamp(x, 0, Math.Max(0, coordWidth - 1));
        y = Math.Clamp(y, 0, Math.Max(0, coordHeight - 1));
        var cx = Math.Clamp(x + w / 2, 0, Math.Max(0, coordWidth - 1));
        var cy = Math.Clamp(y + h / 2, 0, Math.Max(0, coordHeight - 1));
        var disabled = line.Contains("[禁用]", StringComparison.Ordinal) ? " [禁用]" : "";
        return line[..match.Index] + $"@ ({x},{y},{w},{h}) 中心({cx},{cy}){disabled}";
    }
}