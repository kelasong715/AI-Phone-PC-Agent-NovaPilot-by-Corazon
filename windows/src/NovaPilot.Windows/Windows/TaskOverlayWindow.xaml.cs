using System.Windows;
using System.Windows.Interop;
using System.Windows.Media;
using NovaPilot.Core;
using NovaPilot.Platform;
using NovaPilot.Services;

namespace NovaPilot.Windows;

public partial class TaskOverlayWindow : Window
{
    private AppController? _controller;
    private bool _stylesApplied;

    /// <summary>是否已成功设置 WDA_EXCLUDEFROMCAPTURE（悬浮条不进入任务截图）。</summary>
    public bool CaptureExclusionActive { get; private set; }

    public TaskOverlayWindow()
    {
        InitializeComponent();
        SourceInitialized += OnSourceInitialized;
    }

    public void Attach(AppController controller)
    {
        _controller = controller;
    }

    private void OnSourceInitialized(object? sender, EventArgs e)
    {
        if (_stylesApplied) return;
        _stylesApplied = true;
        try
        {
            var hwnd = new WindowInteropHelper(this).Handle;
            var ex = Win32.GetWindowLongPtr(hwnd, Win32.GWL_EXSTYLE).ToInt64();
            ex |= Win32.WS_EX_NOACTIVATE | Win32.WS_EX_TOOLWINDOW | Win32.WS_EX_TOPMOST;
            Win32.SetWindowLongPtr(hwnd, Win32.GWL_EXSTYLE, new IntPtr(ex));
            // 默认排除在截屏/录屏捕获之外，保证任务截图里不会出现悬浮条自己
            var allowCapture = Environment.GetEnvironmentVariable("NOVAPILOT_TEST_OVERLAY_CAPTURE") == "1";
            CaptureExclusionActive = !allowCapture && Win32.SetWindowDisplayAffinity(hwnd, Win32.WDA_EXCLUDEFROMCAPTURE);
        }
        catch
        {
            CaptureExclusionActive = false;
        }
    }

    public void SyncWithController()
    {
        if (_controller == null) return;
        if (!_controller.IsTaskActive)
        {
            ConfirmPanel.Visibility = Visibility.Collapsed;
            if (IsVisible) Hide();
            return;
        }

        var paused = _controller.IsTaskPaused;
        PauseText.Text = paused ? "继续" : "暂停";
        PauseIcon.Text = paused ? "\uE768" : "\uE769";
        PauseButton.ToolTip = paused ? "继续执行任务（回到主窗口可输入补充指令再继续）" : "暂停后可以回到主窗口输入补充指令再继续（F9 仍是停止）";

        var request = _controller.PendingConfirmation;
        if (request != null)
        {
            ConfirmPanel.Visibility = Visibility.Visible;
            ConfirmActionText.Text = request.ActionSummary;
            var reason = request.Reason;
            if (!string.IsNullOrWhiteSpace(request.Thought))
            {
                reason += "\n思考：" + request.Thought;
            }
            ConfirmReasonText.Text = reason;
            RootBorder.BorderBrush = Frozen(255, 200, 87, 160);
            PhaseText.Text = "等待你的确认";
            StepText.Text = "请在下方选择「拒绝」或「允许一次」";
        }
        else
        {
            ConfirmPanel.Visibility = Visibility.Collapsed;
            RootBorder.BorderBrush = Frozen(63, 233, 255, 120);
            PhaseText.Text = string.IsNullOrWhiteSpace(_controller.TaskPhaseText) ? "正在执行任务" : _controller.TaskPhaseText;
            StepText.Text = string.IsNullOrWhiteSpace(_controller.TaskStepText) ? "准备中…" : _controller.TaskStepText;
        }

        if (!IsVisible)
        {
            PositionTopCenter();
            Show();
        }
        else
        {
            PositionTopCenter();
        }
        Topmost = true;
    }

    public void PositionTopCenter()
    {
        try
        {
            var area = SystemParameters.WorkArea;
            var width = ActualWidth > 0 ? ActualWidth : Width;
            Left = area.Left + Math.Max(0, (area.Width - width) / 2);
            Top = area.Top + 2;
        }
        catch
        {
            // 忽略定位异常
        }
    }

    private static SolidColorBrush Frozen(byte r, byte g, byte b, byte a = 255)
    {
        var brush = new SolidColorBrush(Color.FromArgb(a, r, g, b));
        brush.Freeze();
        return brush;
    }

    private void PauseButton_Click(object sender, RoutedEventArgs e)
    {
        if (_controller == null || !_controller.IsTaskActive) return;
        if (_controller.IsTaskPaused)
        {
            _controller.ResumeTask();
        }
        else
        {
            _controller.PauseTask();
        }
        SyncWithController();
    }

    private void StopButton_Click(object sender, RoutedEventArgs e) => _controller?.StopTask();

    private void AllowButton_Click(object sender, RoutedEventArgs e) => _controller?.ResolveConfirmation(true);

    private void DenyButton_Click(object sender, RoutedEventArgs e) => _controller?.ResolveConfirmation(false);
}