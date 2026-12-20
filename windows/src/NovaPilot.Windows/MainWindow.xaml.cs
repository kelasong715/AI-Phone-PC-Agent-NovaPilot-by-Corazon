using System.Text;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Threading;
using NovaPilot.Core;
using NovaPilot.Platform;
using NovaPilot.Services;
using NovaPilot.Windows;

namespace NovaPilot;

public partial class MainWindow : Window
{
    private const int HotkeyId = 0x4E50;
    private const uint VkF9 = 0x78;
    private const uint ModNoRepeat = 0x4000;

    private readonly AppController _controller;
    private readonly bool _smokeTest;
    private readonly string? _smokeOutput;
    private HwndSource? _hwndSource;
    private bool _hotkeyOk;
    private bool _navigationReady;
    private string _currentPage = "chat";
    private TaskOverlayWindow? _overlay;
    private DispatcherTimer? _toastTimer;
    private bool _minimizedByTask;
    private WindowState _preTaskWindowState = WindowState.Normal;
    private bool _overlayHiddenForCapture;
    private bool _smokeFinished;

    public bool IsSmokeTest => _smokeTest;

    public MainWindow(bool smokeTest = false, string? smokeOutput = null)
    {
        _smokeTest = smokeTest;
        _smokeOutput = smokeOutput;
        InitializeComponent();

        _controller = new AppController();
        ChatViewControl.Attach(_controller);
        AssetsViewControl.Attach(_controller);
        SettingsViewControl.Attach(_controller);
        ControlCenterViewControl.Attach(_controller);

        _controller.SettingsChanged += OnSettingsChanged;
        _controller.ChatStateChanged += OnChatStateChanged;
        _controller.TaskStateChanged += OnTaskStateChanged;
        _controller.ToastRequested += OnToastRequested;
        _controller.TaskStarted += OnTaskStarted;
        _controller.TaskEnded += OnTaskEnded;

        ChatViewControl.OpenSettingsRequested += () => NavigateTo("settings");
        ChatViewControl.AddProfileRequested += () =>
        {
            NavigateTo("settings");
            SettingsViewControl.AddBlankProfileFromExternal();
        };
        ChatViewControl.HistoryRequested += OnHistoryRequested;
        ChatViewControl.OpenAssetsRequested += () => NavigateTo("assets");
        ControlCenterViewControl.OpenSettingsRequested += () => NavigateTo("settings");

        _controller.BeforeCaptureAsync = BeforeCaptureAsync;
        _controller.AfterCaptureAsync = AfterCaptureAsync;

        SidebarVersionText.Text = $"v{AppVersion.Version} · {AppVersion.Edition}";

        SourceInitialized += OnSourceInitialized;
        Loaded += OnLoaded;
        Closed += OnClosed;
        StateChanged += OnWindowStateChanged;

        _navigationReady = true;
        RefreshSidebar();

        // 适配高 DPI / 小屏：默认窗口尺寸不超过当前工作区
        try
        {
            var area = SystemParameters.WorkArea;
            var w = Math.Min(Width, Math.Max(MinWidth, area.Width - 24));
            var h = Math.Min(Height, Math.Max(MinHeight, area.Height - 24));
            Width = w;
            Height = h;
            WindowStartupLocation = WindowStartupLocation.Manual;
            Left = area.Left + Math.Max(0, (area.Width - w) / 2);
            Top = area.Top + Math.Max(0, (area.Height - h) / 2);
        }
        catch
        {
            // 忽略工作区读取异常
        }

        if (_smokeTest)
        {
            WindowStartupLocation = WindowStartupLocation.Manual;
            Left = -32000;
            Top = -32000;
            ShowInTaskbar = false;
        }
    }

    // ---------- 生命周期 ----------

    private void OnSourceInitialized(object? sender, EventArgs e)
    {
        if (_smokeTest) return;
        try
        {
            var helper = new WindowInteropHelper(this);
            _hwndSource = HwndSource.FromHwnd(helper.Handle);
            _hwndSource?.AddHook(WndProc);
            _hotkeyOk = Win32.RegisterHotKey(helper.Handle, HotkeyId, ModNoRepeat, VkF9);
            _controller.HotkeyRegistered = _hotkeyOk;
        }
        catch
        {
            _hotkeyOk = false;
            _controller.HotkeyRegistered = false;
        }
    }

    private async void OnLoaded(object sender, RoutedEventArgs e)
    {
        RefreshSidebar();
        TitleBarCaption.Text = $"星控 Nova Windows · 对话 · v{AppVersion.Version}";
        ChatViewControl.RefreshAll();
        if (!_controller.HotkeyRegistered && !_smokeTest)
        {
            // 不影响主流程；状态在「操控中心」可见
        }
        if (_smokeTest)
        {
            await RunSmokeTestAsync();
            return;
        }

        if (_controller.FirstRun)
        {
            NavigateTo("settings");
            ShowToast("已预填 DeepSeek 官方接口（https://api.deepseek.com/v1）与 deepseek-flash 模型，填入 API Key 后点「保存设置」即可使用；右上角「+ 添加接口」可再加多套接口。", 9000);
        }
        else if (!string.IsNullOrWhiteSpace(_controller.StartupWarnings))
        {
            ShowToast(_controller.StartupWarnings!, 7000);
        }
        ChatViewControl.FocusInput();
    }

    private void OnClosed(object? sender, EventArgs e)
    {
        if (!_smokeTest && _hotkeyOk && _hwndSource != null)
        {
            try { Win32.UnregisterHotKey(_hwndSource.Handle, HotkeyId); } catch { }
        }
        _hwndSource?.RemoveHook(WndProc);
        _toastTimer?.Stop();
        try
        {
            if (_overlay != null)
            {
                _overlay.Close();
                _overlay = null;
            }
        }
        catch { }
    }

    private IntPtr WndProc(IntPtr hwnd, int msg, IntPtr wParam, IntPtr lParam, ref bool handled)
    {
        if (msg == Win32.WM_HOTKEY && wParam.ToInt32() == HotkeyId)
        {
            handled = true;
            Dispatcher.BeginInvoke(new Action(() =>
            {
                if (_controller.IsTaskActive)
                {
                    _controller.StopTask();
                }
                else if (_controller.IsChatGenerating)
                {
                    _controller.StopChatGeneration();
                }
                else
                {
                    ShowToast("当前没有正在执行的任务或生成中的回复（F9 用于停止任务 / 停止生成）");
                }
            }), DispatcherPriority.Input);
        }
        return IntPtr.Zero;
    }

    // ---------- 窗口按钮 ----------

    private void TitleBar_MouseLeftButtonDown(object sender, MouseButtonEventArgs e)
    {
        if (e.ClickCount == 2)
        {
            ToggleMaximize();
            return;
        }
        if (e.LeftButton == MouseButtonState.Pressed)
        {
            try { DragMove(); } catch { }
        }
    }

    private void MinButton_Click(object sender, RoutedEventArgs e) => WindowState = WindowState.Minimized;

    private void MaxButton_Click(object sender, RoutedEventArgs e) => ToggleMaximize();

    private void CloseButton_Click(object sender, RoutedEventArgs e) => Close();

    private void ToggleMaximize()
    {
        if (_controller.IsTaskActive && WindowState == WindowState.Normal && _minimizedByTask)
        {
            _minimizedByTask = false;
        }
        WindowState = WindowState == WindowState.Maximized ? WindowState.Normal : WindowState.Maximized;
    }

    private void OnWindowStateChanged(object? sender, EventArgs e)
    {
        MaxGlyph.Text = WindowState == WindowState.Maximized ? "\uE923" : "\uE922";
    }

    // ---------- 导航 ----------

    private void Nav_Checked(object sender, RoutedEventArgs e)
    {
        if (!_navigationReady) return;
        if (sender is RadioButton { IsChecked: true, Tag: string page })
        {
            NavigateTo(page);
        }
    }

    private void NavigateTo(string page)
    {
        if (page != "chat" && page != "assets" && page != "settings" && page != "control") page = "chat";
        _currentPage = page;

        ChatViewControl.Visibility = page == "chat" ? Visibility.Visible : Visibility.Collapsed;
        AssetsViewControl.Visibility = page == "assets" ? Visibility.Visible : Visibility.Collapsed;
        SettingsViewControl.Visibility = page == "settings" ? Visibility.Visible : Visibility.Collapsed;
        ControlCenterViewControl.Visibility = page == "control" ? Visibility.Visible : Visibility.Collapsed;

        NavChat.IsChecked = page == "chat";
        NavAssets.IsChecked = page == "assets";
        NavSettings.IsChecked = page == "settings";
        NavControl.IsChecked = page == "control";

        TitleBarCaption.Text = page switch
        {
            "assets" => $"星控 Nova Windows · 资源库 · v{AppVersion.Version}",
            "settings" => $"星控 Nova Windows · 设置 · v{AppVersion.Version}",
            "control" => $"星控 Nova Windows · 操控中心 · v{AppVersion.Version}",
            _ => $"星控 Nova Windows · {_controller.Settings.AssistantMode.Label()} · v{AppVersion.Version}"
        };

        if (page == "assets") AssetsViewControl.RefreshAll();
        else if (page == "settings") SettingsViewControl.RefreshIfClean();
        else if (page == "control") ControlCenterViewControl.RefreshInfo();
        else
        {
            ChatViewControl.RefreshAll();
            if (IsLoaded && !_smokeTest && WindowState != WindowState.Minimized) ChatViewControl.FocusInput();
        }
    }

    private void OnHistoryRequested()
    {
        if (_controller.IsAnyBusy)
        {
            ShowToast("任务或对话进行中，暂时不能切换历史会话");
            return;
        }
        var window = new HistoryWindow(_controller) { Owner = this };
        window.ShowDialog();
        ChatViewControl.RefreshAll();
        if (_currentPage == "chat" && WindowState != WindowState.Minimized) ChatViewControl.FocusInput();
    }

    // ---------- 控制器事件 ----------

    private void OnSettingsChanged()
    {
        RefreshSidebar();
    }

    private void OnChatStateChanged()
    {
        if (!Dispatcher.CheckAccess())
        {
            Dispatcher.BeginInvoke(new Action(OnChatStateChanged));
            return;
        }
        RefreshSidebar();
    }

    private void RefreshSidebar()
    {
        var settings = _controller.Settings;
        var slot = settings.SafeActiveSlot;
        var profile = settings.ActiveProfile;
        SidebarProfileText.Text = profile.DisplayName(slot);
        SidebarProfileText.ToolTip = string.IsNullOrWhiteSpace(profile.BaseUrl) ? null : profile.BaseUrl;
        SidebarModelText.Text = string.IsNullOrWhiteSpace(profile.Model) ? "未选择模型" : profile.Model;
        SidebarModelText.ToolTip = profile.Model;
        var steps = settings.MaxSteps == AppSettings.UnlimitedSteps ? "无上限步数" : $"最多 {settings.MaxSteps} 步";
        var failover = settings.AutoFailover ? " · 自动切换" : "";
        SidebarModeText.Text = $"{settings.AssistantMode.Label()} · {settings.ConfirmMode.Label()} · {steps} · 视觉{(profile.VisionEnabled ? "开" : "关")}{failover}";
        if (_currentPage == "chat")
        {
            TitleBarCaption.Text = $"星控 Nova Windows · {settings.AssistantMode.Label()} · v{AppVersion.Version}";
        }
    }

    private void OnToastRequested(string message)
    {
        ShowToast(message);
    }

    public void ShowToast(string message, int durationMs = 2800)
    {
        if (string.IsNullOrWhiteSpace(message)) return;
        if (!Dispatcher.CheckAccess())
        {
            Dispatcher.BeginInvoke(new Action(() => ShowToast(message, durationMs)));
            return;
        }
        ToastText.Text = message;
        ToastBorder.Visibility = Visibility.Visible;
        _toastTimer?.Stop();
        _toastTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(durationMs) };
        _toastTimer.Tick += (_, _) =>
        {
            _toastTimer?.Stop();
            ToastBorder.Visibility = Visibility.Collapsed;
        };
        _toastTimer.Start();
    }

    private void OnTaskStarted()
    {
        var state = WindowState == WindowState.Minimized ? WindowState.Normal : WindowState;
        _preTaskWindowState = state;
        if (_controller.Settings.AutoMinimize)
        {
            _minimizedByTask = true;
            WindowState = WindowState.Minimized;
        }
        else
        {
            _minimizedByTask = false;
        }
    }

    private void OnTaskEnded(AgentRunStatus status)
    {
        Dispatcher.BeginInvoke(new Action(() =>
        {
            try { _overlay?.SyncWithController(); } catch { }

            if (_minimizedByTask)
            {
                _minimizedByTask = false;
                WindowState = _preTaskWindowState == WindowState.Maximized ? WindowState.Maximized : WindowState.Normal;
                Show();
            }
            if (WindowState != WindowState.Minimized)
            {
                Activate();
                if (_currentPage == "chat") ChatViewControl.FocusInput();
            }
            else if (status != AgentRunStatus.Completed)
            {
                // 用户自己最小化了窗口：只给出任务结束提示（若可见）
            }
        }), DispatcherPriority.ApplicationIdle);
    }

    private void OnTaskStateChanged()
    {
        if (!Dispatcher.CheckAccess())
        {
            Dispatcher.BeginInvoke(new Action(OnTaskStateChanged));
            return;
        }
        if (_controller.IsTaskActive)
        {
            EnsureOverlay();
            _overlay?.SyncWithController();
        }
        else
        {
            _overlay?.SyncWithController();
        }
    }

    private TaskOverlayWindow EnsureOverlay()
    {
        if (_overlay != null) return _overlay;
        _overlay = new TaskOverlayWindow();
        _overlay.Attach(_controller);
        return _overlay;
    }

    private async Task BeforeCaptureAsync()
    {
        if (_overlay != null && _overlay.IsVisible && !_overlay.CaptureExclusionActive)
        {
            _overlayHiddenForCapture = true;
            _overlay.Hide();
            await Task.Delay(90);
        }
    }

    private async Task AfterCaptureAsync()
    {
        if (_overlayHiddenForCapture)
        {
            _overlayHiddenForCapture = false;
            if (_overlay != null && _controller.IsTaskActive)
            {
                _overlay.SyncWithController();
            }
            await Task.CompletedTask;
        }
    }

    // ---------- Smoke test ----------

    private async Task RunSmokeTestAsync()
    {
        try
        {
            await Task.Delay(300);

            NavigateTo("settings");
            await Task.Delay(150);
            if (SettingsViewControl.Visibility != Visibility.Visible)
                throw new InvalidOperationException("设置页未能显示");

            NavigateTo("assets");
            await Task.Delay(160);
            if (AssetsViewControl.Visibility != Visibility.Visible)
                throw new InvalidOperationException("资源库页未能显示");

            NavigateTo("control");
            await Task.Delay(180);
            if (ControlCenterViewControl.Visibility != Visibility.Visible)
                throw new InvalidOperationException("操控中心未能显示");

            var overlay = EnsureOverlay();
            overlay.SyncWithController();
            if (overlay.IsVisible) throw new InvalidOperationException("无任务时悬浮条不应显示");

            NavigateTo("chat");
            await Task.Delay(150);
            if (ChatViewControl.Visibility != Visibility.Visible)
                throw new InvalidOperationException("对话页未能显示");

            var settings = _controller.Settings;
            var profile = settings.ActiveProfile;
            if (profile.ProviderId != ProviderPresets.DeepSeekId)
                throw new InvalidOperationException("默认服务商不是 DeepSeek");
            if (profile.BaseUrl.TrimEnd('/') != ProviderPresets.DeepSeekBaseUrl.TrimEnd('/'))
                throw new InvalidOperationException("默认 Base URL 不是 DeepSeek 官方地址：" + profile.BaseUrl);
            if (profile.Model != ProviderPresets.DeepSeekDefaultModel || profile.Model != "deepseek-flash")
                throw new InvalidOperationException("默认模型不是 deepseek-flash：" + profile.Model);
            if (settings.MaxSteps != AppSettings.UnlimitedSteps)
                throw new InvalidOperationException("默认步数不是无上限");
            if (settings.ApiProfiles.Count != 1)
                throw new InvalidOperationException("默认接口数量异常");
            if (settings.ConfirmMode != ConfirmMode.Smart)
                throw new InvalidOperationException("默认确认模式不是智能确认");
            if (settings.AssistantMode != AssistantMode.Work)
                throw new InvalidOperationException("默认模式不是工作模式");
            if (_controller.Usage == null)
                throw new InvalidOperationException("用量存储未初始化");

            var sb = new StringBuilder();
            sb.AppendLine("SMOKE_OK");
            sb.AppendLine($"version={AppVersion.Version}");
            sb.AppendLine($"dataDir={_controller.DataDirectory}");
            sb.AppendLine($"firstRun={_controller.FirstRun}");
            sb.AppendLine($"provider={profile.ProviderId}");
            sb.AppendLine($"baseUrl={profile.BaseUrl}");
            sb.AppendLine($"model={profile.Model}");
            sb.AppendLine($"vision={profile.VisionEnabled}");
            sb.AppendLine($"maxProfiles={AppSettings.MaxProfiles}");
            sb.AppendLine($"maxSteps={settings.MaxSteps}");
            sb.AppendLine($"confirmMode={settings.ConfirmMode}");
            sb.AppendLine($"assistantMode={settings.AssistantMode}");
            sb.AppendLine($"autoFailover={settings.AutoFailover}");
            sb.AppendLine($"usageStore={_controller.Usage.FilePath}");
            sb.AppendLine($"hotkey={_controller.HotkeyRegistered}");
            sb.AppendLine($"assetCount={_controller.Assets.Count}");
            sb.AppendLine("views=chat,assets,settings,control,overlay");

            WriteSmokeFile(sb.ToString());
            FinishSmoke(0);
        }
        catch (Exception ex)
        {
            FailSmokeTest(ex);
        }
    }

    public void FailSmokeTest(Exception ex)
    {
        if (_smokeFinished) return;
        try
        {
            WriteSmokeFile("SMOKE_FAIL\n" + ex);
        }
        catch { }
        FinishSmoke(1);
    }

    private void WriteSmokeFile(string content)
    {
        var path = string.IsNullOrWhiteSpace(_smokeOutput)
            ? Path.Combine(_controller.DataDirectory, "smoke-result.txt")
            : _smokeOutput!;
        var dir = Path.GetDirectoryName(path);
        if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);
        File.WriteAllText(path, content, new UTF8Encoding(false));
    }

    private void FinishSmoke(int exitCode)
    {
        if (_smokeFinished) return;
        _smokeFinished = true;
        try { Application.Current.Shutdown(exitCode); } catch { }
    }
}