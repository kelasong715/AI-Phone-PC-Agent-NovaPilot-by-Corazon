namespace NovaPilot.Core;

public sealed record DesktopObservation
{
    public int VirtualLeft { get; init; }
    public int VirtualTop { get; init; }
    public int ScreenWidth { get; init; }
    public int ScreenHeight { get; init; }
    public double DpiScale { get; init; } = 1.0;
    public string ForegroundTitle { get; init; } = "";
    public string ForegroundProcess { get; init; } = "";
    public List<string> VisibleWindows { get; init; } = new();
    public List<string> UiElements { get; init; } = new();
    public bool ScreenshotIncluded { get; init; }
    public string? ScreenshotBase64 { get; init; }
    public int ScreenshotWidth { get; init; }
    public int ScreenshotHeight { get; init; }
    public string? ScreenshotError { get; init; }
    public DateTimeOffset CapturedAt { get; init; } = DateTimeOffset.Now;

    /// <summary>
    /// 动作坐标空间宽度：有截图时为模型看到的截图宽度（截图可能按比例缩小），无截图时为物理屏幕宽度。
    /// UIA 控件坐标也会换算到同一坐标空间，模型所有 x/y 都按此空间填写，平台层负责还原到物理像素。
    /// </summary>
    public int CoordWidth => ScreenshotIncluded && ScreenshotWidth > 0 ? ScreenshotWidth : ScreenWidth;

    public int CoordHeight => ScreenshotIncluded && ScreenshotHeight > 0 ? ScreenshotHeight : ScreenHeight;

    /// <summary>供安全判断使用的当前上下文文本（窗口标题、进程名、可见窗口、控件名称）。</summary>
    public string ContextText()
    {
        var parts = new List<string>
        {
            ForegroundTitle,
            ForegroundProcess,
            string.Join(" ", VisibleWindows),
            string.Join(" ", UiElements)
        };
        return string.Join("\n", parts);
    }
}

public interface IDesktopController
{
    Task<ActionResult> ExecuteAsync(AgentDecision decision, DesktopObservation observation, CancellationToken ct);
}

public sealed record ActionResult(bool Success, string Message)
{
    public static ActionResult Ok(string message) => new(true, message);
    public static ActionResult Fail(string message) => new(false, message);
}