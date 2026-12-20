using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media.Imaging;
using NovaPilot.Core;
using NovaPilot.Platform;
using NovaPilot.Services;

namespace NovaPilot.Views;

public partial class ControlCenterView : UserControl
{
    private AppController? _controller;
    private bool _capturing;

    public event Action? OpenSettingsRequested;

    public ControlCenterView()
    {
        InitializeComponent();
    }

    public void Attach(AppController controller)
    {
        if (_controller != null) return;
        _controller = controller;
        _controller.SettingsChanged += RefreshInfo;
        IsVisibleChanged += (_, _) =>
        {
            if (IsVisible) RefreshInfo();
        };
        RefreshInfo();
    }

    public void RefreshInfo()
    {
        if (_controller == null) return;
        var s = _controller.Settings;
        var idx = s.SafeActiveSlot;
        var p = s.ActiveProfile;
        var provider = ProviderPresets.ById(p.ProviderId);
        ProfileNameText.Text = p.DisplayName(idx) + (string.IsNullOrWhiteSpace(p.Remark) ? "（未填写备注）" : $"（备注：{p.Remark}）");
        ModelText.Text = $"{provider.Name} · {(string.IsNullOrWhiteSpace(p.Model) ? "未选择模型" : p.Model)}";
        EndpointText.Text = string.IsNullOrWhiteSpace(p.BaseUrl)
            ? "尚未填写 Base URL"
            : (UrlNormalizer.Validate(p.BaseUrl) is { } err ? "地址待完善：" + err : UrlNormalizer.ChatEndpoint(p.BaseUrl));
        var keyEmpty = string.IsNullOrWhiteSpace(p.ApiKey);
        KeyStatusText.Text = keyEmpty ? "未填写（请到设置填写 API Key）" : "已配置（Windows DPAPI 加密保存）";
        KeyStatusText.Foreground = keyEmpty ? (System.Windows.Media.Brush)FindResource("WarnBrush") : (System.Windows.Media.Brush)FindResource("SuccessBrush");
        VisionStatusText.Text = p.VisionEnabled ? "开启 · 每步附带截图" : "关闭 · 纯控件树模式";

        try
        {
            var snap = WindowInspector.Capture(includeUiTree: false);
            ScreenText.Text = $"{snap.ScreenWidth}×{snap.ScreenHeight}（DPI 缩放 {snap.DpiScale:0.##}x，虚拟桌面偏移 {snap.VirtualLeft},{snap.VirtualTop}）";
        }
        catch (Exception ex)
        {
            ScreenText.Text = "获取屏幕信息失败：" + ex.Message;
        }
        var isAdmin = AppController.IsAdministrator();
        AdminText.Text = isAdmin
            ? "是（可以操控以管理员身份运行的程序）"
            : "否（无法操控管理员权限窗口；需要时请以管理员身份重新启动本程序）";
        HotkeyText.Text = _controller.HotkeyRegistered
            ? "F9 已注册（全局停止当前任务 / 停止对话生成）"
            : "F9 未注册（可能被其它程序占用；仍可点击顶部悬浮条停止）";
        try
        {
            OsText.Text = $"{RuntimeInformation.OSDescription.Trim()} · .NET {Environment.Version}";
        }
        catch
        {
            OsText.Text = $"Windows · .NET {Environment.Version}";
        }
        DataDirText.Text = _controller.DataDirectory;
    }

    private void OpenSettings_Click(object sender, RoutedEventArgs e) => OpenSettingsRequested?.Invoke();

    private async void TestCapture_Click(object sender, RoutedEventArgs e)
    {
        if (_controller == null || _capturing) return;
        _capturing = true;
        TestCaptureButton.IsEnabled = false;
        TestCaptureButtonText.Text = "截图中…";
        CaptureStatusText.Foreground = (System.Windows.Media.Brush)FindResource("SubTextBrush");
        CaptureStatusText.Text = "正在截取当前虚拟桌面…";
        try
        {
            var cap = await Task.Run(() => DesktopCapture.CaptureVirtualScreen(1100, 74));
            if (cap.Success && !string.IsNullOrEmpty(cap.Base64))
            {
                var bytes = Convert.FromBase64String(cap.Base64);
                var image = new BitmapImage();
                using (var ms = new MemoryStream(bytes))
                {
                    image.BeginInit();
                    image.CacheOption = BitmapCacheOption.OnLoad;
                    image.StreamSource = ms;
                    image.EndInit();
                }
                image.Freeze();
                ScreenshotImage.Source = image;
                PreviewBorder.Visibility = Visibility.Visible;
                CaptureStatusText.Foreground = (System.Windows.Media.Brush)FindResource("SuccessBrush");
                CaptureStatusText.Text = $"✓ 截图成功：{cap.Width}×{cap.Height} · {cap.LatencyMs} ms。预览仅在本机显示，未发送到任何服务器。";
            }
            else
            {
                PreviewBorder.Visibility = Visibility.Collapsed;
                CaptureStatusText.Foreground = (System.Windows.Media.Brush)FindResource("DangerBrush");
                CaptureStatusText.Text = "✗ 截图失败：" + (cap.Error ?? "未知错误");
            }
        }
        catch (Exception ex)
        {
            CaptureStatusText.Foreground = (System.Windows.Media.Brush)FindResource("DangerBrush");
            CaptureStatusText.Text = "✗ 截图失败：" + ex.Message;
        }
        finally
        {
            _capturing = false;
            TestCaptureButton.IsEnabled = true;
            TestCaptureButtonText.Text = "测试截图";
        }
    }

    private void OpenDataDir_Click(object sender, RoutedEventArgs e)
    {
        if (_controller == null) return;
        try
        {
            Process.Start(new ProcessStartInfo
            {
                FileName = "explorer.exe",
                Arguments = $"\"{_controller.DataDirectory}\"",
                UseShellExecute = true
            });
        }
        catch (Exception ex)
        {
            _controller.Toast("打开数据目录失败：" + ex.Message);
        }
    }
}