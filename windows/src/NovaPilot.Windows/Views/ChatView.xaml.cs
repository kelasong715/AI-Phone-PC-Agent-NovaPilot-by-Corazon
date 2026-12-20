using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using Microsoft.Win32;
using NovaPilot.Core;
using NovaPilot.Services;

namespace NovaPilot.Views;

public partial class ChatView : UserControl
{
    private AppController? _controller;
    private bool _loadedOnce;
    private readonly List<string> _pendingImages = new();
    private bool _atPopupActive;
    private bool _updatingModeUi;

    public event Action? OpenSettingsRequested;
    public event Action? AddProfileRequested;
    public event Action? HistoryRequested;
    public event Action? OpenAssetsRequested;

    public ChatView()
    {
        InitializeComponent();
        Loaded += OnLoaded;
    }

    public void Attach(AppController controller)
    {
        if (_controller != null) return;
        _controller = controller;
        _controller.ConversationChanged += OnConversationChanged;
        _controller.SettingsChanged += OnSettingsChanged;
        _controller.TaskStateChanged += OnTaskStateChanged;
        _controller.TaskEnded += OnTaskEnded;
        _controller.AssetsChanged += OnAssetsChanged;
        _controller.ChatStateChanged += OnChatStateChanged;
    }

    private void OnChatStateChanged()
    {
        if (!Dispatcher.CheckAccess())
        {
            Dispatcher.BeginInvoke(new Action(OnChatStateChanged));
            return;
        }
        RenderMessages();
        UpdateTaskUi();
    }

    private void OnAssetsChanged()
    {
        if (!Dispatcher.CheckAccess())
        {
            Dispatcher.BeginInvoke(new Action(OnAssetsChanged));
            return;
        }
        if (AssetRefPopup.IsOpen) BuildAssetPopup((AssetSearchBox.Text ?? "").Trim());
    }

    private void OnLoaded(object sender, RoutedEventArgs e)
    {
        if (_controller == null || _loadedOnce) return;
        _loadedOnce = true;
        RefreshAll();
    }

    public void RefreshAll()
    {
        UpdateHeaderStatus();
        UpdateModeUi();
        RenderMessages();
        UpdateTaskUi();
    }

    public void FocusInput()
    {
        if (_controller?.IsAnyBusy == true) return;
        Dispatcher.BeginInvoke(new Action(() =>
        {
            if (!IsVisible) return;
            InputBox.Focus();
            Keyboard.Focus(InputBox);
        }), DispatcherPriority.Input);
    }

    private void OnConversationChanged()
    {
        UpdateModeUi();
        RenderMessages();
        UpdateTaskUi();
    }

    private void OnSettingsChanged()
    {
        UpdateHeaderStatus();
        UpdateModeUi();
        UpdateTaskUi();
        if (ProfilePopup.IsOpen) BuildProfilePopup();
    }

    private void OnTaskStateChanged() => UpdateTaskUi();

    private void OnTaskEnded(AgentRunStatus status)
    {
        Dispatcher.BeginInvoke(new Action(() =>
        {
            RenderMessages();
            UpdateModeUi();
            UpdateTaskUi();
            FocusInput();
        }), DispatcherPriority.Background);
    }

    // ---------- 状态卡与接口胶囊 ----------

    private void UpdateHeaderStatus()
    {
        if (_controller == null) return;
        var s = _controller.Settings;
        var idx = s.SafeActiveSlot;
        var p = s.ActiveProfile;
        var display = p.DisplayName(idx);
        var modelShort = p.Model.Length > 20 ? p.Model[..20] + "…" : p.Model;
        ProfilePillText.Text = $"{display} · {(modelShort.Length == 0 ? "未选择模型" : modelShort)}";
        ProfilePillButton.ToolTip = $"{ProviderPresets.ById(p.ProviderId).Name}\n{UrlNormalizer.ChatEndpoint(p.BaseUrl)}\n模型：{(p.Model.Length == 0 ? "未填写" : p.Model)}";

        StatusProfileText.Text = $"{display} · {(p.Model.Length == 0 ? "未选择模型" : p.Model)}";
        StatusProfileText.ToolTip = ProfilePillButton.ToolTip;
        StatusVisionText.Text = p.VisionEnabled ? "开启 · 附带截图" : "关闭 · 纯控件树";
        StatusStepsText.Text = s.MaxSteps == AppSettings.UnlimitedSteps
            ? "无上限 · 随时可停"
            : $"最多 {s.MaxSteps} 步";
        StatusSafetyText.Text = s.ConfirmMode.Label();
        StatusSafetyText.ToolTip = s.ConfirmMode.Summary();
    }

    private void UpdateModeUi()
    {
        if (_controller == null) return;
        var mode = _controller.Settings.AssistantMode;
        var isWork = mode == AssistantMode.Work;
        _updatingModeUi = true;
        try
        {
            ModeWorkRadio.IsChecked = isWork;
            ModeChatRadio.IsChecked = !isWork;
        }
        finally
        {
            _updatingModeUi = false;
        }
        PageTitleText.Text = isWork ? "工作模式" : "对话模式";
        PageSubtitleText.Text = isWork
            ? "说出目标，可附带图片、引用资源库；星控会思考规划并操作 Windows 桌面，一步步替你完成"
            : "只聊天、不动电脑：星控记得历史对话与工作操控记录，可以复盘任务、接受反馈、生成个人观察报告";
        ModeDescriptionText.Text = isWork
            ? "可操控电脑 · 完成后可点「和星控聊聊这次任务」"
            : "不会操控电脑 · 支持复盘、反馈、个人观察报告";
        NewChatButtonText.Text = isWork ? "新任务" : "新对话";
        WorkExamplesPanel.Visibility = isWork ? Visibility.Visible : Visibility.Collapsed;
        ChatExamplesPanel.Visibility = isWork ? Visibility.Collapsed : Visibility.Visible;
        EmptyStateWorkContent.Visibility = isWork ? Visibility.Visible : Visibility.Collapsed;
        EmptyStateChatContent.Visibility = isWork ? Visibility.Collapsed : Visibility.Visible;
        InputPlaceholder.Text = isWork
            ? "描述你的目标，例如「帮我把图片上的表格转成 Excel」「用豆包帮我查份资料」；输入 @ 引用资源库"
            : "和星控聊聊，例如「复盘一下刚才的任务」「你还记得我哪些习惯？」；也可以附图片或输入 @ 引用资源库";
        InputHintText.Text = isWork
            ? "Ctrl+Enter 发送 · Enter 换行 · 可拖入图片或写图片名 · F9 停止 / 暂停"
            : "Ctrl+Enter 发送 · Enter 换行 · 可附图片或 @资源 · F9 停止生成";
        if (!isWork)
        {
            var stats = MemoryDigestBuilder.ComputeStats(_controller.Conversations);
            MemoryStatsText.Text = stats.HasAnyRecord
                ? $"星控目前记得：{stats.Compact()}。记录只存本机，生成回复时会随问题带上摘要。"
                : "还没有可参考的历史记录：先在对话模式聊几句，或去工作模式完成一次任务。";
            MemoryHintText.Text = "对话 / 工作模式各保留最近 40 条会话，记忆只存在本机。";
        }
        UpdateInputPlaceholder();
    }

    private void ModeRadio_Checked(object sender, RoutedEventArgs e)
    {
        if (_updatingModeUi || _controller == null) return;
        if (sender is not RadioButton { Tag: string tag } || !Enum.TryParse<AssistantMode>(tag, true, out var mode)) return;
        if (_controller.Settings.AssistantMode == mode) return;
        if (_controller.IsAnyBusy)
        {
            _controller.Toast("当前有任务或对话正在进行中，请先完成或停止后再切换模式。");
            UpdateModeUi();
            return;
        }
        _pendingImages.Clear();
        RenderPendingAttachments();
        InputBox.Text = "";
        if (!_controller.SwitchMode(mode))
        {
            UpdateModeUi();
            return;
        }
        FocusInput();
    }

    private void UpdateProfilePillEnabled()
    {
        var busy = _controller?.IsAnyBusy == true;
        ProfilePillButton.IsEnabled = !busy;
        HistoryButton.IsEnabled = !busy;
        NewChatButton.IsEnabled = !busy;
        ModeChatRadio.IsEnabled = !busy;
        ModeWorkRadio.IsEnabled = !busy;
    }

    private void UpdateTaskUi()
    {
        if (_controller == null) return;
        var active = _controller.IsTaskActive;
        var generating = _controller.IsChatGenerating;
        var busy = active || generating;
        InputBox.IsEnabled = !busy;
        SendButton.Visibility = busy ? Visibility.Collapsed : Visibility.Visible;
        StopButton.Visibility = busy ? Visibility.Visible : Visibility.Collapsed;
        StopButtonText.Text = generating ? "停止生成" : "停止";
        PauseButton.Visibility = active ? Visibility.Visible : Visibility.Collapsed;
        var paused = active && _controller.IsTaskPaused;
        PauseButtonText.Text = paused ? "继续" : "暂停";
        PauseButtonIcon.Text = paused ? "\uE768" : "\uE769";
        PausePanel.Visibility = paused ? Visibility.Visible : Visibility.Collapsed;
        if (!active)
        {
            SteerBox.Text = "";
        }
        AttachButton.IsEnabled = !busy;
        ReferenceButton.IsEnabled = !busy;
        ReportButton.IsEnabled = !busy;
        if (busy) { AssetRefPopup.IsOpen = false; _atPopupActive = false; }
        UpdateProfilePillEnabled();
        if (active)
        {
            var stepText = string.IsNullOrWhiteSpace(_controller.TaskStepText) ? _controller.TaskPhaseText : _controller.TaskStepText;
            TaskIndicatorText.Text = (paused ? "⏸ " : "● ") + stepText;
        }
        else if (generating)
        {
            var status = string.IsNullOrWhiteSpace(_controller.ChatStatusText) ? "正在思考…" : _controller.ChatStatusText;
            TaskIndicatorText.Text = "● " + status;
        }
        else
        {
            TaskIndicatorText.Text = "";
        }
    }

    private void ProfilePillButton_Click(object sender, RoutedEventArgs e)
    {
        if (_controller == null) return;
        if (_controller.IsAnyBusy)
        {
            _controller.Toast("任务或对话进行中，暂时不能切换接口");
            return;
        }
        BuildProfilePopup();
        ProfilePopup.IsOpen = true;
    }

    private void BuildProfilePopup()
    {
        if (_controller == null) return;
        ProfilePopupPanel.Children.Clear();
        var s = _controller.Settings;
        var activeSlot = s.SafeActiveSlot;

        ProfilePopupPanel.Children.Add(new TextBlock
        {
            Text = "切换接口",
            Style = (Style)FindResource("CaptionText"),
            Margin = new Thickness(8, 6, 8, 6)
        });

        for (var i = 0; i < s.ApiProfiles.Count; i++)
        {
            var slot = i;
            var profile = s.ApiProfiles[i];
            var providerName = ProviderPresets.ById(profile.ProviderId).Name;
            var button = new Button
            {
                Style = (Style)FindResource("MenuItemButton"),
                HorizontalContentAlignment = HorizontalAlignment.Stretch,
                IsEnabled = !_controller.IsAnyBusy,
                Tag = slot
            };
            var grid = new Grid();
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            var textPanel = new StackPanel { Margin = new Thickness(0, 0, 8, 0) };
            textPanel.Children.Add(new TextBlock
            {
                Text = profile.DisplayName(i),
                FontSize = 13.5,
                FontWeight = FontWeights.SemiBold,
                TextTrimming = TextTrimming.CharacterEllipsis
            });
            var model = string.IsNullOrWhiteSpace(profile.Model) ? "未选择模型" : profile.Model;
            textPanel.Children.Add(new TextBlock
            {
                Text = $"{providerName} · {model}",
                FontSize = 11.5,
                Foreground = (Brush)FindResource("MutedBrush"),
                TextTrimming = TextTrimming.CharacterEllipsis,
                Margin = new Thickness(0, 2, 0, 0)
            });
            Grid.SetColumn(textPanel, 0);
            grid.Children.Add(textPanel);

            var right = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
            if (!profile.IsConfigured)
            {
                right.Children.Add(new TextBlock
                {
                    Text = "未配置完成",
                    FontSize = 10.5,
                    Foreground = (Brush)FindResource("WarnBrush"),
                    VerticalAlignment = VerticalAlignment.Center,
                    Margin = new Thickness(0, 0, 6, 0)
                });
            }
            if (i == activeSlot)
            {
                right.Children.Add(new TextBlock
                {
                    Text = "\uE73E",
                    FontFamily = new FontFamily("Segoe MDL2 Assets"),
                    FontSize = 12,
                    Foreground = (Brush)FindResource("AccentBrush"),
                    VerticalAlignment = VerticalAlignment.Center
                });
            }
            Grid.SetColumn(right, 1);
            grid.Children.Add(right);
            button.Content = grid;
            button.Click += (_, _) =>
            {
                ProfilePopup.IsOpen = false;
                _controller.SwitchApiSlot(slot);
            };
            ProfilePopupPanel.Children.Add(button);
        }

        ProfilePopupPanel.Children.Add(new Border
        {
            Height = 1,
            Background = (Brush)FindResource("LineBrush"),
            Margin = new Thickness(6, 5, 6, 5)
        });

        var addButton = new Button
        {
            Style = (Style)FindResource("MenuItemButton"),
            HorizontalContentAlignment = HorizontalAlignment.Stretch,
            IsEnabled = s.ApiProfiles.Count < AppSettings.MaxProfiles && !_controller.IsAnyBusy
        };
        var addPanel = new StackPanel { Orientation = Orientation.Horizontal };
        addPanel.Children.Add(new TextBlock
        {
            Text = "\uE710",
            FontFamily = new FontFamily("Segoe MDL2 Assets"),
            FontSize = 11,
            VerticalAlignment = VerticalAlignment.Center,
            Margin = new Thickness(0, 0, 9, 0),
            Foreground = (Brush)FindResource("AccentBrush")
        });
        addPanel.Children.Add(new TextBlock
        {
            Text = s.ApiProfiles.Count >= AppSettings.MaxProfiles ? "添加新接口（已达 6 套上限）" : "添加新接口…",
            VerticalAlignment = VerticalAlignment.Center
        });
        addButton.Content = addPanel;
        addButton.Click += (_, _) =>
        {
            ProfilePopup.IsOpen = false;
            AddProfileRequested?.Invoke();
        };
        ProfilePopupPanel.Children.Add(addButton);

        var manageButton = new Button
        {
            Style = (Style)FindResource("MenuItemButton"),
            HorizontalContentAlignment = HorizontalAlignment.Stretch,
            IsEnabled = !_controller.IsAnyBusy
        };
        var managePanel = new StackPanel { Orientation = Orientation.Horizontal };
        managePanel.Children.Add(new TextBlock
        {
            Text = "\uE713",
            FontFamily = new FontFamily("Segoe MDL2 Assets"),
            FontSize = 11,
            VerticalAlignment = VerticalAlignment.Center,
            Margin = new Thickness(0, 0, 9, 0),
            Foreground = (Brush)FindResource("SubTextBrush")
        });
        managePanel.Children.Add(new TextBlock { Text = "管理全部接口", VerticalAlignment = VerticalAlignment.Center });
        manageButton.Content = managePanel;
        manageButton.Click += (_, _) =>
        {
            ProfilePopup.IsOpen = false;
            OpenSettingsRequested?.Invoke();
        };
        ProfilePopupPanel.Children.Add(manageButton);
    }

    // ---------- 消息渲染 ----------

    private void RenderMessages()
    {
        if (_controller == null) return;
        MessagesPanel.Children.Clear();
        var conv = _controller.CurrentConversation;
        var messages = conv?.Messages ?? new List<ChatMessage>();
        EmptyStateScroll.Visibility = messages.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        if (messages.Count == 0) return;

        foreach (var msg in messages)
        {
            if (msg.Role == MessageRole.User)
            {
                MessagesPanel.Children.Add(BuildUserBubble(msg));
            }
            else
            {
                MessagesPanel.Children.Add(BuildAssistantBubble(msg));
            }
        }
        Dispatcher.BeginInvoke(new Action(() => ChatScroll.ScrollToEnd()), DispatcherPriority.Background);
    }

    private static SolidColorBrush Frozen(byte r, byte g, byte b, byte a = 255)
    {
        var brush = new SolidColorBrush(Color.FromArgb(a, r, g, b));
        brush.Freeze();
        return brush;
    }

    private UIElement BuildUserBubble(ChatMessage msg)
    {
        var hasAttachments = (msg.Attachments ?? new List<AttachmentRef>()).Count > 0;
        var hasRefs = (msg.ReferencedAssets ?? new List<AssetReference>()).Count > 0;
        var hasText = !string.IsNullOrWhiteSpace(msg.Content);
        var border = new Border
        {
            HorizontalAlignment = HorizontalAlignment.Right,
            MaxWidth = hasAttachments || hasRefs ? 660 : 620,
            CornerRadius = new CornerRadius(18, 18, 4, 18),
            Padding = new Thickness(15, 11, 15, 11),
            Margin = new Thickness(56, 0, 0, 12),
            Background = (Brush)FindResource("UserBubbleBrush")
        };
        var stack = new StackPanel();

        if (hasAttachments)
        {
            var wrap = new WrapPanel { Margin = new Thickness(0, 0, 0, 8) };
            foreach (var att in msg.Attachments!)
            {
                wrap.Children.Add(BuildAttachmentPreview(att));
            }
            stack.Children.Add(wrap);
        }

        if (hasText)
        {
            stack.Children.Add(new TextBlock
            {
                Text = msg.Content,
                TextWrapping = TextWrapping.Wrap,
                FontSize = 14,
                LineHeight = 22,
                Foreground = (Brush)FindResource("TextBrush")
            });
        }

        if (hasRefs)
        {
            var wrap = new WrapPanel { Margin = new Thickness(0, hasText || hasAttachments ? 8 : 0, 0, 0) };
            foreach (var reference in msg.ReferencedAssets!)
            {
                var asset = _controller?.Assets.FirstOrDefault(a => string.Equals(a.Id, reference.Id, StringComparison.OrdinalIgnoreCase));
                var label = asset == null ? $"⚠ @{reference.Name}（资源已删除）" : $"@{(asset.Name.Length > 0 ? asset.Name : reference.Name)} · {asset.KindLabel}";
                var pill = new Border
                {
                    Background = new SolidColorBrush(Color.FromArgb(36, 63, 233, 255)),
                    BorderBrush = new SolidColorBrush(Color.FromArgb(70, 63, 233, 255)),
                    BorderThickness = new Thickness(1),
                    CornerRadius = new CornerRadius(9),
                    Padding = new Thickness(8, 3, 8, 3),
                    Margin = new Thickness(0, 0, 6, 4),
                    Child = new TextBlock
                    {
                        Text = "引用资源：" + label,
                        FontSize = 11,
                        Foreground = new SolidColorBrush(Color.FromRgb(158, 244, 255))
                    }
                };
                wrap.Children.Add(pill);
            }
            stack.Children.Add(wrap);
        }
        border.Child = stack;
        return border;
    }

    private UIElement BuildAttachmentPreview(AttachmentRef att)
    {
        var border = new Border
        {
            Width = 156,
            Height = 112,
            CornerRadius = new CornerRadius(10),
            Background = new SolidColorBrush(Color.FromArgb(22, 255, 255, 255)),
            BorderBrush = new SolidColorBrush(Color.FromArgb(34, 255, 255, 255)),
            BorderThickness = new Thickness(1),
            Margin = new Thickness(0, 0, 8, 8),
            ClipToBounds = true,
            ToolTip = $"{att.FileName}\n{att.LocalPath}"
        };
        var grid = new Grid();
        try
        {
            if (att.Exists)
            {
                var bmp = new BitmapImage();
                bmp.BeginInit();
                bmp.CacheOption = BitmapCacheOption.OnLoad;
                bmp.CreateOptions = BitmapCreateOptions.IgnoreImageCache;
                bmp.DecodePixelWidth = 320;
                bmp.UriSource = new Uri(Path.GetFullPath(att.LocalPath));
                bmp.EndInit();
                bmp.Freeze();
                grid.Children.Add(new Image { Source = bmp, Stretch = Stretch.UniformToFill });
            }
            else
            {
                grid.Children.Add(new TextBlock
                {
                    Text = "图片文件已失效",
                    FontSize = 11,
                    Foreground = (Brush)FindResource("MutedBrush"),
                    HorizontalAlignment = HorizontalAlignment.Center,
                    VerticalAlignment = VerticalAlignment.Center
                });
            }
        }
        catch
        {
            grid.Children.Add(new TextBlock
            {
                Text = "无法预览",
                FontSize = 11,
                Foreground = (Brush)FindResource("MutedBrush"),
                HorizontalAlignment = HorizontalAlignment.Center,
                VerticalAlignment = VerticalAlignment.Center
            });
        }
        border.Child = grid;
        return border;
    }

    private UIElement BuildAssistantBubble(ChatMessage msg)
    {
        Brush borderBrush;
        Color badgeBg;
        Color badgeFg;
        string statusLabel;
        switch (msg.Status)
        {
            case MessageStatus.Running:
                borderBrush = Frozen(63, 233, 255, 120);
                badgeBg = Color.FromArgb(44, 63, 233, 255);
                badgeFg = Color.FromRgb(158, 244, 255);
                statusLabel = "执行中";
                break;
            case MessageStatus.WaitingUser:
                borderBrush = Frozen(255, 200, 87, 130);
                badgeBg = Color.FromArgb(44, 255, 200, 87);
                badgeFg = Color.FromRgb(255, 224, 163);
                statusLabel = "等待你的回复";
                break;
            case MessageStatus.Error:
                borderBrush = Frozen(255, 107, 130, 140);
                badgeBg = Color.FromArgb(48, 255, 93, 115);
                badgeFg = Color.FromRgb(255, 194, 205);
                statusLabel = "出错";
                break;
            case MessageStatus.Stopped:
                borderBrush = Frozen(255, 255, 255, 38);
                badgeBg = Color.FromArgb(26, 255, 255, 255);
                badgeFg = Color.FromRgb(167, 184, 212);
                statusLabel = "已停止";
                break;
            default:
                borderBrush = (Brush)FindResource("LineBrush");
                badgeBg = Color.FromArgb(36, 73, 230, 162);
                badgeFg = Color.FromRgb(130, 242, 199);
                statusLabel = "已完成";
                break;
        }

        var outer = new Border
        {
            HorizontalAlignment = HorizontalAlignment.Left,
            MaxWidth = 780,
            Margin = new Thickness(0, 0, 36, 16),
            CornerRadius = new CornerRadius(4, 18, 18, 18),
            Padding = new Thickness(16, 12, 16, 14),
            Background = (Brush)FindResource("CardBrush"),
            BorderBrush = borderBrush,
            BorderThickness = new Thickness(1)
        };
        var stack = new StackPanel();

        // 头部
        var header = new Grid();
        header.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        header.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        header.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var leftHeader = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
        leftHeader.Children.Add(new TextBlock
        {
            Text = "✦",
            FontSize = 13,
            Foreground = (Brush)FindResource("AccentBrush"),
            VerticalAlignment = VerticalAlignment.Center,
            Margin = new Thickness(0, 0, 6, 0)
        });
        leftHeader.Children.Add(new TextBlock
        {
            Text = "星控 Nova",
            FontSize = 13,
            FontWeight = FontWeights.SemiBold,
            VerticalAlignment = VerticalAlignment.Center
        });
        var badge = new Border
        {
            Background = new SolidColorBrush(badgeBg),
            CornerRadius = new CornerRadius(10),
            Padding = new Thickness(8, 3, 8, 3),
            Margin = new Thickness(9, 0, 0, 0),
            VerticalAlignment = VerticalAlignment.Center,
            Child = new TextBlock
            {
                Text = statusLabel,
                FontSize = 10.5,
                Foreground = new SolidColorBrush(badgeFg)
            }
        };
        leftHeader.Children.Add(badge);
        Grid.SetColumn(leftHeader, 0);
        header.Children.Add(leftHeader);
        var time = new TextBlock
        {
            Text = msg.Timestamp.ToString("HH:mm"),
            FontSize = 10.5,
            Foreground = (Brush)FindResource("MutedBrush"),
            VerticalAlignment = VerticalAlignment.Center
        };
        Grid.SetColumn(time, 2);
        header.Children.Add(time);
        stack.Children.Add(header);

        if (!string.IsNullOrWhiteSpace(msg.Meta))
        {
            stack.Children.Add(new TextBlock
            {
                Text = msg.Meta,
                FontSize = 11,
                Foreground = (Brush)FindResource("AccentBrush"),
                Margin = new Thickness(0, 6, 0, 0),
                TextWrapping = TextWrapping.Wrap
            });
        }

        // 步骤时间线
        if (msg.Steps.Count > 0)
        {
            var stepsPanel = new StackPanel { Margin = new Thickness(0, 10, 0, 0) };
            const int maxVisibleSteps = 40;
            var hiddenCount = Math.Max(0, msg.Steps.Count - maxVisibleSteps);
            if (hiddenCount > 0)
            {
                stepsPanel.Children.Add(new TextBlock
                {
                    Text = $"前面 {hiddenCount} 步已折叠（完整步骤已保存到会话文件）",
                    FontSize = 11,
                    Foreground = (Brush)FindResource("MutedBrush"),
                    Margin = new Thickness(33, 0, 0, 7)
                });
            }
            foreach (var step in msg.Steps.Skip(hiddenCount))
            {
                stepsPanel.Children.Add(BuildStepRow(step));
            }
            stack.Children.Add(stepsPanel);
        }

        // 正文 / 状态
        if (msg.Status == MessageStatus.Running)
        {
            stack.Children.Add(new TextBlock
            {
                Text = msg.Steps.Count == 0 ? "正在观察桌面并思考下一步…" : "正在继续观察并执行下一步…",
                FontSize = 12.5,
                Foreground = (Brush)FindResource("AccentBrush"),
                Margin = new Thickness(0, msg.Steps.Count > 0 ? 6 : 8, 0, 0),
                TextWrapping = TextWrapping.Wrap
            });
        }
        else if (!string.IsNullOrWhiteSpace(msg.Content))
        {
            var contentBrush = msg.Status switch
            {
                MessageStatus.Error => Frozen(255, 194, 205),
                MessageStatus.Stopped => (Brush)FindResource("SubTextBrush"),
                _ => (Brush)FindResource("TextBrush")
            };
            stack.Children.Add(new TextBlock
            {
                Text = msg.Content,
                FontSize = 14.5,
                LineHeight = 23,
                TextWrapping = TextWrapping.Wrap,
                Foreground = contentBrush,
                Margin = new Thickness(0, msg.Steps.Count > 0 ? 10 : 8, 0, 0)
            });
        }

        // 用量与估算费用底栏
        if (msg.Usage != null && !msg.Usage.IsEmpty)
        {
            var usage = msg.Usage;
            var settings = _controller!.Settings;
            var profile = usage.ProfileSlot >= 0 && usage.ProfileSlot < settings.ApiProfiles.Count
                ? settings.Profile(usage.ProfileSlot)
                : settings.ActiveProfile;
            var tokenPart = usage.PromptTokens > 0 || usage.CompletionTokens > 0
                ? $"输入 {usage.PromptTokens:N0} · 输出 {usage.CompletionTokens:N0} Tokens"
                : $"{usage.TotalTokens:N0} Tokens";
            var costPart = profile.HasPricing ? $" · 估算 ¥{FormatCost(usage.CostYuan(profile))}" : "";
            stack.Children.Add(new TextBlock
            {
                Text = $"{tokenPart} · {usage.ApiCalls} 次请求 · {usage.ElapsedMs / 1000.0:0.0} 秒{costPart}",
                FontSize = 10.5,
                Foreground = (Brush)FindResource("MutedBrush"),
                Margin = new Thickness(0, 10, 0, 0),
                TextWrapping = TextWrapping.Wrap,
                ToolTip = profile.HasPricing
                    ? $"按「{profile.DisplayName(usage.ProfileSlot >= 0 ? usage.ProfileSlot : _controller.Settings.SafeActiveSlot)}」填写的单价估算：输入 ¥{profile.InputPricePerMillion:0.####} / 输出 ¥{profile.OutputPricePerMillion:0.####} 每百万 Token（仅本机估算）"
                    : "在「设置」里填写接口单价后，这里会显示估算费用（仅本机估算，不影响请求）"
            });
        }

        // 工作模式任务结束后：进入对话模式复盘、反馈
        if (_controller != null && msg.Status != MessageStatus.Running && _controller.CurrentConversation.Mode == AssistantMode.Work)
        {
            var workConversationId = _controller.CurrentConversation.Id;
            var workMessageId = msg.Id;
            var feedbackButton = new Button
            {
                Style = (Style)FindResource("SecondaryButton"),
                HorizontalAlignment = HorizontalAlignment.Left,
                Padding = new Thickness(12, 7, 12, 7),
                FontSize = 12,
                Margin = new Thickness(0, 11, 0, 0),
                ToolTip = "切到对话模式，带上这次任务的记录，直接反馈或追问；对话模式不会操控电脑",
                Content = "💬  和星控聊聊这次任务"
            };
            feedbackButton.Click += (_, _) => StartChatAboutMessage(workConversationId, workMessageId);
            stack.Children.Add(feedbackButton);
        }

        outer.Child = stack;
        return outer;
    }

    private static string FormatCost(double cost) =>
        cost >= 0.01 ? cost.ToString("0.00") : cost.ToString("0.0000");

    private void StartChatAboutMessage(string conversationId, string messageId)
    {
        if (_controller == null || _controller.IsAnyBusy) return;
        if (!_controller.StartChatAboutWork(conversationId, messageId)) return;
        _pendingImages.Clear();
        RenderPendingAttachments();
        InputBox.Text = "";
        UpdateModeUi();
        RenderMessages();
        UpdateTaskUi();
        FocusInput();
    }

    private UIElement BuildStepRow(AgentStep step)
    {
        var row = new Grid { Margin = new Thickness(0, 0, 0, 9) };
        row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });

        Color bg;
        Color fg;
        if (!step.Success)
        {
            bg = Color.FromArgb(54, 255, 93, 115);
            fg = Color.FromRgb(255, 194, 205);
        }
        else if (step.Risky)
        {
            bg = Color.FromArgb(54, 255, 200, 87);
            fg = Color.FromRgb(255, 224, 163);
        }
        else
        {
            bg = Color.FromArgb(40, 63, 233, 255);
            fg = Color.FromRgb(158, 244, 255);
        }

        var indexText = step.Index > 999 ? "999+" : step.Index.ToString();
        var badge = new Border
        {
            Width = 24,
            Height = 24,
            CornerRadius = new CornerRadius(12),
            Background = new SolidColorBrush(bg),
            VerticalAlignment = VerticalAlignment.Top,
            Margin = new Thickness(0, 1, 9, 0),
            Child = new TextBlock
            {
                Text = indexText,
                FontSize = indexText.Length >= 4 ? 8.5 : 10.5,
                FontWeight = FontWeights.SemiBold,
                Foreground = new SolidColorBrush(fg),
                HorizontalAlignment = HorizontalAlignment.Center,
                VerticalAlignment = VerticalAlignment.Center
            }
        };
        Grid.SetColumn(badge, 0);
        row.Children.Add(badge);

        var content = new StackPanel();
        if (!string.IsNullOrWhiteSpace(step.Thought))
        {
            content.Children.Add(new TextBlock
            {
                Text = "思考：" + Truncate(step.Thought, 220),
                FontSize = 11.5,
                Foreground = (Brush)FindResource("MutedBrush"),
                TextWrapping = TextWrapping.Wrap,
                LineHeight = 17,
                Margin = new Thickness(0, 0, 0, 3)
            });
        }

        var summaryText = string.IsNullOrWhiteSpace(step.ActionSummary) ? step.ActionType : step.ActionSummary;
        var summaryRow = new TextBlock
        {
            FontSize = 12.5,
            FontWeight = FontWeights.SemiBold,
            TextWrapping = TextWrapping.Wrap,
            Foreground = step.Success ? (Brush)FindResource("TextBrush") : Frozen(255, 194, 205)
        };
        summaryRow.Inlines.Add(new System.Windows.Documents.Run(summaryText));
        if (step.Risky)
        {
            summaryRow.Inlines.Add(new System.Windows.Documents.Run("  · 已确认")
            {
                FontSize = 10.5,
                FontWeight = FontWeights.Normal,
                Foreground = (Brush)FindResource("WarnBrush")
            });
        }
        content.Children.Add(summaryRow);

        var result = (step.Result ?? "").Trim();
        if (step.ActionType == AgentActions.Finish) result = "已生成最终回复";
        else if (step.ActionType == AgentActions.AskUser) result = "等待你的回复";
        if (result.Length > 0)
        {
            var resultBrush = step.Success ? (Brush)FindResource("SubTextBrush") : Frozen(255, 194, 205);
            content.Children.Add(new TextBlock
            {
                Text = Truncate(result, 600),
                FontSize = 12,
                Foreground = resultBrush,
                TextWrapping = TextWrapping.Wrap,
                LineHeight = 18,
                Margin = new Thickness(0, 3, 0, 0)
            });
        }

        Grid.SetColumn(content, 1);
        row.Children.Add(content);
        return row;
    }

    private static string Truncate(string text, int max) =>
        text.Length <= max ? text : text[..max] + "…";

    // ---------- 输入与按钮 ----------

    private async void SendButton_Click(object sender, RoutedEventArgs e) => await SendCurrentInputAsync();

    private async void InputBox_KeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.Enter && Keyboard.Modifiers.HasFlag(ModifierKeys.Control))
        {
            e.Handled = true;
            await SendCurrentInputAsync();
        }
    }

    private async Task SendCurrentInputAsync()
    {
        if (_controller == null || _controller.IsAnyBusy) return;
        var text = InputBox.Text.Trim();
        if (text.Length == 0 && _pendingImages.Count == 0)
        {
            FocusInput();
            return;
        }
        var blocked = _controller.ValidateCanStart();
        if (blocked != null)
        {
            _controller.Toast(blocked);
            if (blocked.Contains("尚未配置完整", StringComparison.Ordinal))
            {
                OpenSettingsRequested?.Invoke();
            }
            return;
        }
        if (_pendingImages.Count > 0 && !_controller.Settings.ActiveProfile.VisionEnabled)
        {
            _controller.Toast("当前接口的视觉模式已关闭，无法发送图片。请先在「设置」中开启视觉模式，或切换到支持图片的模型后再试。");
            return;
        }
        var images = _pendingImages.ToList();
        var isChat = _controller.Settings.AssistantMode == AssistantMode.Chat;
        var started = isChat
            ? await _controller.StartChatMessageAsync(text, images)
            : await _controller.StartTaskAsync(text, images);
        if (!started)
        {
            // 发送失败（配置/图片校验/连接被占用等）时保留输入，方便修改后重试
            return;
        }
        InputBox.Text = "";
        _pendingImages.Clear();
        RenderPendingAttachments();
        AssetRefPopup.IsOpen = false;
        UpdateTaskUi();
        FocusInput();
    }

    private void StopButton_Click(object sender, RoutedEventArgs e)
    {
        if (_controller == null) return;
        if (_controller.IsChatGenerating) _controller.StopChatGeneration();
        else _controller.StopTask();
    }

    private void PauseButton_Click(object sender, RoutedEventArgs e)
    {
        if (_controller == null || !_controller.IsTaskActive) return;
        if (_controller.IsTaskPaused)
        {
            ResumeFromUi();
            return;
        }
        _controller.PauseTask();
        UpdateTaskUi();
        Dispatcher.BeginInvoke(new Action(() =>
        {
            SteerBox.Focus();
            Keyboard.Focus(SteerBox);
        }), DispatcherPriority.Input);
    }

    private void ResumeTaskButton_Click(object sender, RoutedEventArgs e) => ResumeFromUi();

    private void SteerBox_KeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.Enter && !Keyboard.Modifiers.HasFlag(ModifierKeys.Shift))
        {
            e.Handled = true;
            ResumeFromUi();
        }
    }

    private void ResumeFromUi()
    {
        if (_controller == null || !_controller.IsTaskActive) return;
        var instruction = SteerBox.Text;
        _controller.ResumeTask(instruction);
        SteerBox.Text = "";
        UpdateTaskUi();
    }

    private async void ReportButton_Click(object sender, RoutedEventArgs e)
    {
        if (_controller == null || _controller.IsAnyBusy) return;
        var started = await _controller.StartReportGenerationAsync();
        if (!started) return;
        UpdateModeUi();
        RenderMessages();
        UpdateTaskUi();
    }

    private void SampleChip_Click(object sender, RoutedEventArgs e)
    {
        if (sender is Button { Content: string sample })
        {
            InputBox.Text = sample;
            InputBox.CaretIndex = InputBox.Text.Length;
            FocusInput();
        }
    }

    private void GoSettingsButton_Click(object sender, RoutedEventArgs e) => OpenSettingsRequested?.Invoke();
    private void HistoryButton_Click(object sender, RoutedEventArgs e) => HistoryRequested?.Invoke();

    private void NewChatButton_Click(object sender, RoutedEventArgs e)
    {
        if (_controller == null) return;
        _controller.NewConversation();
        _pendingImages.Clear();
        RenderPendingAttachments();
        InputBox.Text = "";
        FocusInput();
    }

    // ---------- 图片附件 ----------

    private void AttachImage_Click(object sender, RoutedEventArgs e)
    {
        if (_controller == null || _controller.IsAnyBusy) return;
        var dlg = new OpenFileDialog
        {
            Title = "选择要发给星控的图片",
            Filter = "图片文件|*.png;*.jpg;*.jpeg;*.webp;*.bmp;*.gif|所有文件|*.*",
            Multiselect = true,
            CheckFileExists = true
        };
        if (dlg.ShowDialog() == true) AddPendingImages(dlg.FileNames);
    }

    private void ChatView_DragOver(object sender, DragEventArgs e)
    {
        if (_controller == null || _controller.IsAnyBusy) return;
        if (e.Data.GetDataPresent(DataFormats.FileDrop))
        {
            var files = e.Data.GetData(DataFormats.FileDrop) as string[] ?? Array.Empty<string>();
            e.Effects = files.Any(ImageSupport.IsSupportedImagePath) ? DragDropEffects.Copy : DragDropEffects.None;
            e.Handled = true;
        }
    }

    private void ChatView_Drop(object sender, DragEventArgs e)
    {
        if (_controller == null || _controller.IsAnyBusy) return;
        if (!e.Data.GetDataPresent(DataFormats.FileDrop)) return;
        var files = e.Data.GetData(DataFormats.FileDrop) as string[] ?? Array.Empty<string>();
        var images = files.Where(ImageSupport.IsSupportedImagePath).ToList();
        if (images.Count == 0)
        {
            _controller.Toast("请拖入图片文件（支持 png / jpg / jpeg / webp / bmp / gif）");
            return;
        }
        AddPendingImages(images);
        e.Handled = true;
    }

    private void AddPendingImages(IEnumerable<string> paths)
    {
        if (_controller == null) return;
        var added = 0;
        foreach (var raw in paths)
        {
            var path = (raw ?? "").Trim();
            if (path.Length == 0) continue;
            string full;
            try { full = Path.GetFullPath(path); } catch { continue; }
            if (_pendingImages.Any(p => string.Equals(p, full, StringComparison.OrdinalIgnoreCase))) continue;
            if (_pendingImages.Count >= ImageSupport.MaxImagesPerMessage)
            {
                _controller.Toast($"每条消息最多附带 {ImageSupport.MaxImagesPerMessage} 张图片，多余的已忽略。");
                break;
            }
            if (!ImageSupport.TryLoad(full, out _, out var error))
            {
                _controller.Toast($"无法添加「{Path.GetFileName(full)}」：{error}");
                continue;
            }
            _pendingImages.Add(full);
            added++;
        }
        if (added > 0) RenderPendingAttachments();
    }

    private void RenderPendingAttachments()
    {
        PendingPanel.Children.Clear();
        PendingPanel.Visibility = _pendingImages.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        foreach (var path in _pendingImages)
        {
            var chip = new Border
            {
                Background = new SolidColorBrush(Color.FromArgb(20, 255, 255, 255)),
                BorderBrush = new SolidColorBrush(Color.FromArgb(36, 255, 255, 255)),
                BorderThickness = new Thickness(1),
                CornerRadius = new CornerRadius(10),
                Padding = new Thickness(5, 5, 7, 5),
                Margin = new Thickness(0, 0, 7, 6),
                ToolTip = path
            };
            var panel = new StackPanel { Orientation = Orientation.Horizontal };
            var thumbBorder = new Border
            {
                Width = 42,
                Height = 42,
                CornerRadius = new CornerRadius(7),
                Background = new SolidColorBrush(Color.FromArgb(24, 255, 255, 255)),
                ClipToBounds = true
            };
            try
            {
                var bmp = new BitmapImage();
                bmp.BeginInit();
                bmp.CacheOption = BitmapCacheOption.OnLoad;
                bmp.CreateOptions = BitmapCreateOptions.IgnoreImageCache;
                bmp.DecodePixelWidth = 120;
                bmp.UriSource = new Uri(path);
                bmp.EndInit();
                bmp.Freeze();
                thumbBorder.Child = new Image { Source = bmp, Stretch = Stretch.UniformToFill };
            }
            catch
            {
                thumbBorder.Child = new TextBlock
                {
                    Text = "图",
                    FontSize = 12,
                    Foreground = (Brush)FindResource("MutedBrush"),
                    HorizontalAlignment = HorizontalAlignment.Center,
                    VerticalAlignment = VerticalAlignment.Center
                };
            }
            panel.Children.Add(thumbBorder);
            var name = Path.GetFileName(path);
            panel.Children.Add(new TextBlock
            {
                Text = name.Length > 18 ? name[..17] + "…" : name,
                FontSize = 11.5,
                MaxWidth = 130,
                TextTrimming = TextTrimming.CharacterEllipsis,
                VerticalAlignment = VerticalAlignment.Center,
                Margin = new Thickness(7, 0, 4, 0),
                Foreground = (Brush)FindResource("SubTextBrush")
            });
            var remove = new Button
            {
                Content = "✕",
                Width = 22,
                Height = 22,
                Padding = new Thickness(0),
                FontSize = 10,
                Background = Brushes.Transparent,
                BorderThickness = new Thickness(0),
                Foreground = (Brush)FindResource("MutedBrush"),
                Cursor = Cursors.Hand,
                ToolTip = "移除这张图片",
                Focusable = false
            };
            remove.Click += (_, _) =>
            {
                _pendingImages.Remove(path);
                RenderPendingAttachments();
            };
            panel.Children.Add(remove);
            chip.Child = panel;
            PendingPanel.Children.Add(chip);
        }
    }

    // ---------- 资源库引用 ----------

    private void ReferenceButton_Click(object sender, RoutedEventArgs e)
    {
        if (_controller == null || _controller.IsAnyBusy) return;
        if (AssetRefPopup.IsOpen)
        {
            AssetRefPopup.IsOpen = false;
            return;
        }
        _atPopupActive = false;
        AssetSearchBox.Text = "";
        BuildAssetPopup("");
        AssetRefPopup.IsOpen = true;
        Dispatcher.BeginInvoke(new Action(() =>
        {
            AssetSearchBox.Focus();
            Keyboard.Focus(AssetSearchBox);
        }), DispatcherPriority.Input);
    }

    private void AssetRefPopup_Closed(object? sender, EventArgs e)
    {
        _atPopupActive = false;
    }

    private void AssetSearchBox_TextChanged(object sender, TextChangedEventArgs e)
    {
        if (!IsLoaded || !AssetRefPopup.IsOpen) return;
        BuildAssetPopup((AssetSearchBox.Text ?? "").Trim());
    }

    private void ManageAssets_Click(object sender, RoutedEventArgs e)
    {
        AssetRefPopup.IsOpen = false;
        _atPopupActive = false;
        OpenAssetsRequested?.Invoke();
    }

    private void BuildAssetPopup(string filter)
    {
        if (_controller == null) return;
        AssetPopupPanel.Children.Clear();
        var all = _controller.Assets;
        if (all.Count == 0)
        {
            AssetPopupPanel.Children.Add(new TextBlock
            {
                Text = "资源库还是空的。可以先在「资源库」页面添加常用文本资料或图片素材，对话时就能用 @名称 引用。",
                FontSize = 12,
                Foreground = (Brush)FindResource("SubTextBrush"),
                TextWrapping = TextWrapping.Wrap,
                LineHeight = 18,
                Margin = new Thickness(6, 6, 6, 8)
            });
            var go = new Button
            {
                Style = (Style)FindResource("SecondaryButton"),
                Content = "去资源库添加",
                Padding = new Thickness(12, 7, 12, 7),
                HorizontalAlignment = HorizontalAlignment.Left,
                Margin = new Thickness(4, 0, 4, 4)
            };
            go.Click += (_, _) =>
            {
                AssetRefPopup.IsOpen = false;
                _atPopupActive = false;
                OpenAssetsRequested?.Invoke();
            };
            AssetPopupPanel.Children.Add(go);
            return;
        }
        var list = all.Where(a => filter.Length == 0
                                  || a.Name.Contains(filter, StringComparison.OrdinalIgnoreCase)
                                  || a.Category.Contains(filter, StringComparison.OrdinalIgnoreCase)
                                  || a.Content.Contains(filter, StringComparison.OrdinalIgnoreCase))
            .ToList();
        if (list.Count == 0)
        {
            AssetPopupPanel.Children.Add(new TextBlock
            {
                Text = "没有匹配的资源",
                FontSize = 12,
                Foreground = (Brush)FindResource("MutedBrush"),
                Margin = new Thickness(6, 8, 6, 8)
            });
            return;
        }
        foreach (var asset in list.Take(40))
        {
            var item = asset;
            var button = new Button
            {
                Style = (Style)FindResource("MenuItemButton"),
                HorizontalContentAlignment = HorizontalAlignment.Stretch,
                Margin = new Thickness(0, 0, 0, 3),
                ToolTip = "点击插入 @" + asset.Name
            };
            var panel = new StackPanel();
            var header = new StackPanel { Orientation = Orientation.Horizontal };
            header.Children.Add(new TextBlock
            {
                Text = "@" + asset.Name,
                FontSize = 13,
                FontWeight = FontWeights.SemiBold,
                Foreground = (Brush)FindResource("TextBrush")
            });
            header.Children.Add(new Border
            {
                Background = asset.Kind == AssetKind.Image
                    ? new SolidColorBrush(Color.FromArgb(34, 139, 123, 255))
                    : new SolidColorBrush(Color.FromArgb(30, 63, 233, 255)),
                CornerRadius = new CornerRadius(6),
                Padding = new Thickness(5, 1, 5, 1),
                Margin = new Thickness(7, 0, 0, 0),
                VerticalAlignment = VerticalAlignment.Center,
                Child = new TextBlock
                {
                    Text = asset.KindLabel + (string.IsNullOrWhiteSpace(asset.Category) ? "" : " · " + asset.Category),
                    FontSize = 10,
                    Foreground = asset.Kind == AssetKind.Image
                        ? new SolidColorBrush(Color.FromRgb(192, 182, 255))
                        : (Brush)FindResource("AccentBrush")
                }
            });
            panel.Children.Add(header);
            panel.Children.Add(new TextBlock
            {
                Text = asset.Preview(56),
                FontSize = 11,
                Foreground = (Brush)FindResource("MutedBrush"),
                TextTrimming = TextTrimming.CharacterEllipsis,
                Margin = new Thickness(0, 2, 0, 0)
            });
            button.Content = panel;
            button.Click += (_, _) =>
            {
                InsertAssetToken(item.Name);
                AssetRefPopup.IsOpen = false;
                _atPopupActive = false;
            };
            AssetPopupPanel.Children.Add(button);
        }
    }

    private void InsertAssetToken(string name)
    {
        var token = "@" + name + " ";
        var text = InputBox.Text ?? "";
        var caret = Math.Clamp(InputBox.CaretIndex, 0, text.Length);
        var updated = text.Insert(caret, token);
        InputBox.Text = updated;
        InputBox.CaretIndex = caret + token.Length;
        UpdateInputPlaceholder();
        FocusInput();
    }

    private void InputBox_TextChanged(object sender, TextChangedEventArgs e)
    {
        UpdateInputPlaceholder();
        if (_controller == null || _controller.IsAnyBusy) return;
        var text = InputBox.Text ?? "";
        if (!_atPopupActive)
        {
            // 刚输入一个 @ 时自动弹出资源选择
            if (e.Changes.Any(c => c.AddedLength == 1 && c.Offset >= 0 && c.Offset < text.Length && text[c.Offset] == '@')
                && _controller.Assets.Count > 0)
            {
                _atPopupActive = true;
                AssetSearchBox.Text = "";
                BuildAssetPopup("");
                AssetRefPopup.IsOpen = true;
            }
            return;
        }
        var token = GetAtTokenBeforeCaret(text);
        if (token == null)
        {
            _atPopupActive = false;
            AssetRefPopup.IsOpen = false;
            return;
        }
        AssetSearchBox.Text = token;
        BuildAssetPopup(token);
    }

    private string? GetAtTokenBeforeCaret(string text)
    {
        var caret = Math.Clamp(InputBox.CaretIndex, 0, text.Length);
        var before = text[..caret];
        var at = before.LastIndexOf('@');
        if (at < 0) return null;
        var token = before[(at + 1)..];
        if (token.Any(ch => char.IsWhiteSpace(ch) || ch == '@' || ch == '，' || ch == '。' || ch == '；' || ch == '！' || ch == '？' || ch == ',' || ch == '.' || ch == ';' || ch == '!' || ch == '?'))
            return null;
        return token;
    }

    private void UpdateInputPlaceholder()
    {
        if (InputPlaceholder == null) return;
        InputPlaceholder.Visibility = string.IsNullOrEmpty(InputBox.Text) ? Visibility.Visible : Visibility.Collapsed;
    }
}