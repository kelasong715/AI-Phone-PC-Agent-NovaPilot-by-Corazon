using System.Globalization;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Threading;
using NovaPilot.Core;
using NovaPilot.Data;
using NovaPilot.Services;
using NovaPilot.Windows;

namespace NovaPilot.Views;

public partial class SettingsView : UserControl
{
    private AppController? _controller;
    private AppSettings _draft = new AppSettings().Sanitized();
    private int _editingSlot;
    private bool _loadingEditor;
    private bool _syncingKey;
    private bool _updatingExecution;
    private bool _savingSelf;
    private bool _keyVisible;

    private CancellationTokenSource? _scanCts;
    private CancellationTokenSource? _testCts;
    private ModelListResult? _scanResult;
    private string? _scanSnapshotKey;
    private string? _testSnapshotKey;
    private bool _scanning;
    private bool _testing;

    private static readonly SolidColorBrush SelectedChipBg = Frozen(34, 63, 233, 255);
    private static readonly SolidColorBrush SelectedChipBorder = Frozen(99, 235, 255, 200);
    private static readonly SolidColorBrush WarnBorder = Frozen(255, 200, 87, 130);
    private static readonly SolidColorBrush SuccessBorder = Frozen(73, 230, 162, 110);
    private static readonly SolidColorBrush NeutralBorder = Frozen(255, 255, 255, 40);
    private static readonly SolidColorBrush OkText = Frozen(130, 242, 199);
    private static readonly SolidColorBrush FailText = Frozen(255, 194, 205);

    public SettingsView()
    {
        InitializeComponent();
    }

    public void Attach(AppController controller)
    {
        if (_controller != null) return;
        _controller = controller;
        _controller.SettingsChanged += OnExternalSettingsChanged;
        _controller.TaskStateChanged += OnTaskStateChanged;
        LoadDraftFromSettings(controller.Settings, controller.Settings.SafeActiveSlot);
        UpdateTaskLock();
    }

    private static SolidColorBrush Frozen(byte r, byte g, byte b, byte a = 255)
    {
        var brush = new SolidColorBrush(Color.FromArgb(a, r, g, b));
        brush.Freeze();
        return brush;
    }

    private static AppSettings CloneSettings(AppSettings s) =>
        s with { ApiProfiles = s.ApiProfiles.ToList() };

    private static bool AreSettingsEqual(AppSettings a, AppSettings b)
    {
        if (a.ActiveSlot != b.ActiveSlot) return false;
        if (a.AssistantMode != b.AssistantMode) return false;
        if (a.AutoFailover != b.AutoFailover) return false;
        if (a.ConfirmMode != b.ConfirmMode) return false;
        if (a.MaxSteps != b.MaxSteps) return false;
        if (a.StepDelayMs != b.StepDelayMs) return false;
        if (a.RequestTimeoutSec != b.RequestTimeoutSec) return false;
        if (Math.Abs(a.Temperature - b.Temperature) > 1e-9) return false;
        if (a.AutoMinimize != b.AutoMinimize) return false;
        if (a.ApiProfiles.Count != b.ApiProfiles.Count) return false;
        for (var i = 0; i < a.ApiProfiles.Count; i++)
        {
            if (a.ApiProfiles[i].Sanitized() != b.ApiProfiles[i].Sanitized()) return false;
        }
        return true;
    }

    private bool HasUnsavedChanges =>
        _controller != null && !AreSettingsEqual(_draft, _controller.Settings);

    // ---------- 外部事件 ----------

    private void OnTaskStateChanged()
    {
        UpdateTaskLock();
        if (_controller?.IsTaskActive == false && !_controller.IsAnyBusy)
        {
            UpdateRequestButtons();
        }
    }

    private void OnExternalSettingsChanged()
    {
        if (_controller == null || _savingSelf) return;
        var saved = _controller.Settings;
        if (!HasUnsavedChanges)
        {
            var keep = Math.Min(_editingSlot, saved.ApiProfiles.Count - 1);
            LoadDraftFromSettings(saved, keep);
            UpdateTaskLock();
            return;
        }
        // 草稿有未保存修改：只同步被外部改变的当前接口槽位，避免覆盖用户输入
        _draft = _draft with { ActiveSlot = saved.ActiveSlot, AssistantMode = saved.AssistantMode };
        if (_controller.IsAnyBusy)
        {
            var activeIdx = saved.SafeActiveSlot;
            if (activeIdx < _draft.ApiProfiles.Count && activeIdx < saved.ApiProfiles.Count)
            {
                var draftProfile = _draft.ApiProfiles[activeIdx];
                var savedProfile = saved.ApiProfiles[activeIdx];
                if (draftProfile.VisionEnabled != savedProfile.VisionEnabled)
                {
                    var list = _draft.ApiProfiles.ToList();
                    list[activeIdx] = draftProfile with { VisionEnabled = savedProfile.VisionEnabled };
                    _draft = _draft with { ApiProfiles = list };
                    if (activeIdx == _editingSlot)
                    {
                        _loadingEditor = true;
                        VisionCheckBox.IsChecked = savedProfile.VisionEnabled;
                        _loadingEditor = false;
                    }
                }
            }
        }
        UpdateEditorHeader();
        RebuildProfileCards();
        UpdateDirtyState();
    }

    public void RefreshIfClean()
    {
        if (_controller == null) return;
        UpdateTaskLock();
        if (!HasUnsavedChanges && !_controller.IsAnyBusy)
        {
            LoadDraftFromSettings(_controller.Settings, Math.Min(_editingSlot, _controller.Settings.ApiProfiles.Count - 1));
        }
    }

    public void AddBlankProfileFromExternal()
    {
        if (_controller == null) return;
        if (_controller.IsAnyBusy)
        {
            _controller.Toast("任务执行中，暂时不能添加接口");
            return;
        }
        if (_draft.ApiProfiles.Count >= AppSettings.MaxProfiles)
        {
            _controller.Toast("最多只能添加 6 套接口");
            return;
        }
        AddBlankProfileInternal();
    }

    // ---------- 草稿与编辑器 ----------

    private void LoadDraftFromSettings(AppSettings saved, int? preferredSlot = null)
    {
        CancelPendingRequests(clearResults: true);
        _draft = CloneSettings(saved);
        _editingSlot = Math.Clamp(preferredSlot ?? _draft.SafeActiveSlot, 0, _draft.ApiProfiles.Count - 1);
        LoadEditorFromDraft();
        RebuildProfileCards();
        UpdateExecutionControls();
        RefreshUsagePanel();
        UpdateDirtyState();
    }

    private void LoadEditorFromDraft()
    {
        if (_controller == null) return;
        CancelPendingRequests(clearResults: true);
        if (_editingSlot < 0 || _editingSlot >= _draft.ApiProfiles.Count) _editingSlot = 0;
        var profile = _draft.Profile(_editingSlot);
        _loadingEditor = true;
        _syncingKey = true;
        try
        {
            RemarkBox.Text = profile.Remark;
            BaseUrlBox.Text = profile.BaseUrl;
            ModelBox.Text = profile.Model;
            ApiKeyPasswordBox.Password = profile.ApiKey;
            ApiKeyPlainBox.Text = profile.ApiKey;
            InputPriceBox.Text = profile.InputPricePerMillion > 0
                ? profile.InputPricePerMillion.ToString("0.####", CultureInfo.InvariantCulture) : "";
            OutputPriceBox.Text = profile.OutputPricePerMillion > 0
                ? profile.OutputPricePerMillion.ToString("0.####", CultureInfo.InvariantCulture) : "";
            VisionCheckBox.IsChecked = profile.VisionEnabled;
            ApiKeyPasswordBox.Visibility = _keyVisible ? Visibility.Collapsed : Visibility.Visible;
            ApiKeyPlainBox.Visibility = _keyVisible ? Visibility.Visible : Visibility.Collapsed;
            ToggleKeyVisibilityButton.Content = _keyVisible ? "隐藏" : "显示";
        }
        finally
        {
            _syncingKey = false;
            _loadingEditor = false;
        }
        RebuildProviderChips();
        RebuildModelChips();
        UpdateEditorHeader();
        UpdateEndpointHint();
        UpdateRequestButtons();
    }

    private void UpdateEditorHeader()
    {
        if (_controller == null) return;
        var profile = _draft.Profile(_editingSlot);
        var provider = ProviderPresets.ById(profile.ProviderId);
        EditorTitle.Text = $"编辑 {profile.DisplayName(_editingSlot)}";
        EditorSubtitle.Text = (_editingSlot == _draft.SafeActiveSlot ? "当前使用中" : "尚未启用，可点击右侧「设为当前接口」")
                              + $" · {provider.Name} · {(profile.Model.Length == 0 ? "未选择模型" : profile.Model)}";
        EditorSubtitle.ToolTip = profile.Remark.Length > 0 ? $"自定义备注：{profile.Remark}" : "未填写备注，显示默认名称";
        SetActiveButton.Visibility = _editingSlot == _draft.SafeActiveSlot ? Visibility.Collapsed : Visibility.Visible;
        SetActiveButton.IsEnabled = !_controller.IsAnyBusy;
    }

    private void UpdateEndpointHint()
    {
        var raw = BaseUrlBox.Text.Trim();
        if (raw.Length == 0)
        {
            EndpointHintText.Text = "填写接口根地址，例如 DeepSeek 官方：https://api.deepseek.com/v1；程序会自动补全请求路径。";
            EndpointHintText.Foreground = (Brush)FindResource("MutedBrush");
            return;
        }
        var err = UrlNormalizer.Validate(raw);
        if (err != null)
        {
            EndpointHintText.Text = "地址提示：" + err;
            EndpointHintText.Foreground = (Brush)FindResource("WarnBrush");
        }
        else
        {
            EndpointHintText.Text = $"实际对话请求：{UrlNormalizer.ChatEndpoint(raw)}\n模型扫描地址：{UrlNormalizer.ModelsEndpoint(raw)}";
            EndpointHintText.Foreground = (Brush)FindResource("MutedBrush");
        }
    }

    private void UpdateProfileFromFields(bool affectsRequest)
    {
        if (_controller == null || _loadingEditor) return;
        var current = _draft.Profile(_editingSlot);
        var updated = current with
        {
            Remark = RemarkBox.Text,
            BaseUrl = BaseUrlBox.Text,
            Model = ModelBox.Text,
            ApiKey = ApiKeyPasswordBox.Password,
            InputPricePerMillion = ParsePrice(InputPriceBox.Text),
            OutputPricePerMillion = ParsePrice(OutputPriceBox.Text)
        };
        _draft = _draft.WithSlot(_editingSlot, updated);
        if (affectsRequest) CancelPendingRequests(clearResults: true);
        else UpdateRequestButtons();
        UpdateEditorHeader();
        UpdateEndpointHint();
        RebuildProfileCards();
        UpdateDirtyState();
    }

    private void RebuildProviderChips()
    {
        ProviderChipsPanel.Children.Clear();
        var currentId = _draft.Profile(_editingSlot).ProviderId;
        foreach (var preset in ProviderPresets.All)
        {
            var button = new Button
            {
                Style = (Style)FindResource("ChipButton"),
                Content = preset.Name,
                Margin = new Thickness(0, 0, 7, 7),
                Tag = preset.Id
            };
            if (preset.Id == currentId)
            {
                button.Background = SelectedChipBg;
                button.BorderBrush = SelectedChipBorder;
                button.Foreground = Brushes.White;
                button.FontWeight = FontWeights.SemiBold;
            }
            var id = preset.Id;
            button.Click += (_, _) => SelectProvider(id);
            ProviderChipsPanel.Children.Add(button);
        }
        ProviderHintText.Text = "预设说明：" + ProviderPresets.ById(currentId).KeyHint;
    }

    private void RebuildModelChips()
    {
        ModelChipsPanel.Children.Clear();
        var profile = _draft.Profile(_editingSlot);
        var preset = ProviderPresets.ById(profile.ProviderId);
        if (preset.DefaultModels.Count == 0)
        {
            ModelChipsPanel.Children.Add(new TextBlock
            {
                Text = "自定义服务没有预置模型：请点击「一键扫描模型」，或直接手动填写模型 ID。",
                Style = (Style)FindResource("CaptionText"),
                Margin = new Thickness(2, 0, 0, 0)
            });
            return;
        }
        foreach (var model in preset.DefaultModels)
        {
            var button = new Button
            {
                Style = (Style)FindResource("ChipButton"),
                Content = model,
                Margin = new Thickness(0, 0, 7, 7),
                Tag = model
            };
            var modelId = model;
            button.Click += (_, _) =>
            {
                if (_controller?.IsTaskActive == true) return;
                ModelBox.Text = modelId;
                ModelBox.CaretIndex = ModelBox.Text.Length;
            };
            ModelChipsPanel.Children.Add(button);
        }
    }

    private void SelectProvider(string id)
    {
        if (_controller == null || _controller.IsAnyBusy || _loadingEditor) return;
        var current = _draft.Profile(_editingSlot);
        if (current.ProviderId == id) return;
        var preset = ProviderPresets.ById(id);
        ApiProfile updated;
        if (id == ProviderPresets.CustomId)
        {
            updated = current with { ProviderId = id, BaseUrl = "", Model = "" };
        }
        else
        {
            updated = current with
            {
                ProviderId = id,
                BaseUrl = preset.BaseUrl,
                Model = preset.DefaultModels.FirstOrDefault() ?? ""
            };
        }
        _draft = _draft.WithSlot(_editingSlot, updated);
        LoadEditorFromDraft();
        RebuildProfileCards();
        UpdateDirtyState();
    }

    private void RebuildProfileCards()
    {
        ProfilesPanel.Children.Clear();
        var savedActive = _controller?.Settings.SafeActiveSlot ?? 0;
        for (var i = 0; i < _draft.ApiProfiles.Count; i++)
        {
            var slot = i;
            var profile = _draft.ApiProfiles[i];
            var provider = ProviderPresets.ById(profile.ProviderId);
            var isSelected = i == _editingSlot;
            var isActive = i == savedActive;

            var card = new Border
            {
                CornerRadius = new CornerRadius(13),
                Padding = new Thickness(11, 10, 9, 10),
                Margin = new Thickness(0, 0, 0, 8),
                Cursor = Cursors.Hand,
                Background = isSelected ? Frozen(34, 63, 233, 255) : Frozen(255, 255, 255, 14),
                BorderBrush = isSelected ? Frozen(63, 233, 255, 170) : Frozen(255, 255, 255, 30),
                BorderThickness = new Thickness(1)
            };
            var grid = new Grid();
            grid.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            grid.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            grid.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });

            // 第一行：名称 + 当前徽标 + 删除按钮
            var row0 = new Grid();
            row0.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            row0.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            row0.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            var nameStack = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
            nameStack.Children.Add(new TextBlock
            {
                Text = profile.DisplayName(i),
                FontSize = 13.5,
                FontWeight = FontWeights.SemiBold,
                TextTrimming = TextTrimming.CharacterEllipsis,
                MaxWidth = 126,
                VerticalAlignment = VerticalAlignment.Center
            });
            if (isActive)
            {
                nameStack.Children.Add(new Border
                {
                    Background = Frozen(255, 255, 255, 40),
                    CornerRadius = new CornerRadius(8),
                    Padding = new Thickness(6, 2, 6, 2),
                    Margin = new Thickness(6, 0, 0, 0),
                    VerticalAlignment = VerticalAlignment.Center,
                    Child = new TextBlock
                    {
                        Text = "当前",
                        FontSize = 9.5,
                        Foreground = Brushes.White
                    }
                });
            }
            Grid.SetColumn(nameStack, 0);
            row0.Children.Add(nameStack);

            var deleteButton = new Button
            {
                Style = (Style)FindResource("IconButton"),
                Content = "\uE74D",
                FontSize = 10,
                Width = 24,
                Height = 24,
                Foreground = (Brush)FindResource("MutedBrush"),
                ToolTip = _draft.ApiProfiles.Count <= 1 ? "至少保留一套接口" : "从草稿移除（保存后生效）",
                IsEnabled = _draft.ApiProfiles.Count > 1 && _controller?.IsTaskActive != true
            };
            deleteButton.Click += (_, e) =>
            {
                e.Handled = true;
                DeleteProfile(slot);
            };
            Grid.SetColumn(deleteButton, 2);
            row0.Children.Add(deleteButton);
            Grid.SetRow(row0, 0);
            grid.Children.Add(row0);

            // 第二行：服务商 · 模型
            var providerModel = new TextBlock
            {
                Text = $"{provider.Name} · {(string.IsNullOrWhiteSpace(profile.Model) ? "未选择模型" : profile.Model)}",
                FontSize = 11.5,
                Foreground = (Brush)FindResource("SubTextBrush"),
                TextTrimming = TextTrimming.CharacterEllipsis,
                Margin = new Thickness(0, 4, 0, 0)
            };
            Grid.SetRow(providerModel, 1);
            grid.Children.Add(providerModel);

            // 第三行：配置状态
            var keyEmpty = string.IsNullOrWhiteSpace(profile.ApiKey);
            var urlError = UrlNormalizer.Validate(profile.BaseUrl);
            string statusText;
            Brush statusBrush;
            if (keyEmpty)
            {
                statusText = "未填写 API Key";
                statusBrush = (Brush)FindResource("WarnBrush");
            }
            else if (urlError != null)
            {
                statusText = "Base URL 待完善";
                statusBrush = (Brush)FindResource("WarnBrush");
            }
            else if (string.IsNullOrWhiteSpace(profile.Model))
            {
                statusText = "尚未选择模型";
                statusBrush = (Brush)FindResource("WarnBrush");
            }
            else
            {
                statusText = $"已配置 · 视觉{(profile.VisionEnabled ? "开" : "关")}";
                statusBrush = (Brush)FindResource("SuccessBrush");
            }
            var statusLine = new TextBlock
            {
                Text = statusText,
                FontSize = 10.5,
                Foreground = statusBrush,
                Margin = new Thickness(0, 4, 0, 0)
            };
            Grid.SetRow(statusLine, 2);
            grid.Children.Add(statusLine);

            card.Child = grid;
            card.MouseLeftButtonDown += (_, e) =>
            {
                if (FindAncestorButton(e.OriginalSource as DependencyObject) != null) return;
                if (_controller?.IsTaskActive == true) return;
                SelectProfile(slot);
            };
            ProfilesPanel.Children.Add(card);
        }
        ProfileCountText.Text = $"{_draft.ApiProfiles.Count} / {AppSettings.MaxProfiles}";
        AddProfileButton.IsEnabled = _draft.ApiProfiles.Count < AppSettings.MaxProfiles && _controller?.IsTaskActive != true;
    }

    private static Button? FindAncestorButton(DependencyObject? source)
    {
        var current = source;
        while (current != null)
        {
            if (current is Button) return (Button)current;
            current = current is Visual or System.Windows.Media.Media3D.Visual3D
                ? VisualTreeHelper.GetParent(current)
                : LogicalTreeHelper.GetParent(current);
        }
        return null;
    }

    private void SelectProfile(int slot)
    {
        if (_controller == null || _controller.IsAnyBusy) return;
        if (slot < 0 || slot >= _draft.ApiProfiles.Count || slot == _editingSlot)
        {
            RebuildProfileCards();
            return;
        }
        _editingSlot = slot;
        LoadEditorFromDraft();
        RebuildProfileCards();
        UpdateDirtyState();
    }

    private void AddBlankProfileInternal()
    {
        _draft = _draft.AddProfile(ApiProfile.BlankCustom());
        _editingSlot = _draft.ApiProfiles.Count - 1;
        _keyVisible = false;
        LoadEditorFromDraft();
        RebuildProfileCards();
        UpdateDirtyState();
        SettingsScroll.ScrollToTop();
        Dispatcher.BeginInvoke(new Action(() => RemarkBox.Focus()), DispatcherPriority.Input);
    }

    private void DeleteProfile(int slot)
    {
        if (_controller == null || _controller.IsAnyBusy) return;
        if (_draft.ApiProfiles.Count <= 1)
        {
            _controller.Toast("至少保留一套接口");
            return;
        }
        if (slot < 0 || slot >= _draft.ApiProfiles.Count) return;
        var removedName = _draft.Profile(slot).DisplayName(slot);
        _draft = _draft.RemoveProfile(slot);
        if (slot < _editingSlot) _editingSlot--;
        else if (slot == _editingSlot) _editingSlot = Math.Min(_editingSlot, _draft.ApiProfiles.Count - 1);
        _editingSlot = Math.Clamp(_editingSlot, 0, _draft.ApiProfiles.Count - 1);
        LoadEditorFromDraft();
        RebuildProfileCards();
        UpdateDirtyState();
        _controller.Toast($"已从草稿移除「{removedName}」，保存后生效");
    }

    // ---------- 字段事件 ----------

    private void RemarkBox_TextChanged(object sender, TextChangedEventArgs e)
    {
        if (_loadingEditor) return;
        UpdateProfileFromFields(affectsRequest: false);
    }

    private void PriceBox_TextChanged(object sender, TextChangedEventArgs e)
{
        if (_loadingEditor) return;
        UpdateProfileFromFields(affectsRequest: false);
    }

    private static double ParsePrice(string? text)
    {
        var value = (text ?? "").Trim();
        if (value.Length == 0) return 0;
        return double.TryParse(value, NumberStyles.Float, CultureInfo.InvariantCulture, out var parsed) && double.IsFinite(parsed)
            ? Math.Clamp(parsed, 0, 100000)
            : 0;
    }

    private void BaseUrlBox_TextChanged(object sender, TextChangedEventArgs e)
    {
        if (_loadingEditor) return;
        UpdateProfileFromFields(affectsRequest: true);
    }

    private void ModelBox_TextChanged(object sender, TextChangedEventArgs e)
    {
        if (_loadingEditor) return;
        UpdateProfileFromFields(affectsRequest: true);
    }

    private void ApiKeyPasswordBox_PasswordChanged(object sender, RoutedEventArgs e)
    {
        if (_loadingEditor || _syncingKey) return;
        _syncingKey = true;
        try { ApiKeyPlainBox.Text = ApiKeyPasswordBox.Password; }
        finally { _syncingKey = false; }
        UpdateProfileFromFields(affectsRequest: true);
    }

    private void ApiKeyPlainBox_TextChanged(object sender, TextChangedEventArgs e)
    {
        if (_loadingEditor || _syncingKey) return;
        _syncingKey = true;
        try { ApiKeyPasswordBox.Password = ApiKeyPlainBox.Text; }
        finally { _syncingKey = false; }
        UpdateProfileFromFields(affectsRequest: true);
    }

    private void ToggleKeyVisibility_Click(object sender, RoutedEventArgs e)
    {
        _keyVisible = !_keyVisible;
        _loadingEditor = true;
        _syncingKey = true;
        try
        {
            if (_keyVisible)
            {
                ApiKeyPlainBox.Text = ApiKeyPasswordBox.Password;
                ApiKeyPasswordBox.Visibility = Visibility.Collapsed;
                ApiKeyPlainBox.Visibility = Visibility.Visible;
                ToggleKeyVisibilityButton.Content = "隐藏";
            }
            else
            {
                ApiKeyPasswordBox.Password = ApiKeyPlainBox.Text;
                ApiKeyPlainBox.Visibility = Visibility.Collapsed;
                ApiKeyPasswordBox.Visibility = Visibility.Visible;
                ToggleKeyVisibilityButton.Content = "显示";
            }
        }
        finally
        {
            _syncingKey = false;
            _loadingEditor = false;
        }
    }

    private void VisionCheckBox_Click(object sender, RoutedEventArgs e)
    {
        if (_loadingEditor || _controller == null || _controller.IsAnyBusy) return;
        var profile = _draft.Profile(_editingSlot);
        _draft = _draft.WithSlot(_editingSlot, profile with { VisionEnabled = VisionCheckBox.IsChecked == true });
        UpdateEditorHeader();
        RebuildProfileCards();
        UpdateDirtyState();
    }

    // ---------- 接口按钮 ----------

    private void AddProfile_Click(object sender, RoutedEventArgs e) => AddBlankProfileFromExternal();

    private void SetActiveButton_Click(object sender, RoutedEventArgs e)
    {
        if (_controller == null || _controller.IsAnyBusy) return;
        if (_editingSlot == _draft.SafeActiveSlot) return;
        var name = _draft.Profile(_editingSlot).DisplayName(_editingSlot);
        SaveDraftToController(_editingSlot, $"已将「{name}」设为当前接口");
    }

    private void SaveSettings_Click(object sender, RoutedEventArgs e)
    {
        if (_controller == null || _controller.IsAnyBusy) return;
        var ok = SaveDraftToController(_draft.SafeActiveSlot, "");
        if (!ok) return;
        var active = _controller.Settings.ActiveProfile;
        if (!active.IsConfigured)
        {
            _controller.Toast("设置已保存；当前接口尚未配置完整（缺少 API Key / 模型 / 地址），请补齐后再开始任务。");
        }
        else
        {
            _controller.Toast("设置已保存");
        }
    }

    private bool SaveDraftToController(int activeSlot, string toastMessage)
    {
        if (_controller == null || _controller.IsAnyBusy) return false;
        CancelPendingRequests(clearResults: true);
        _draft = (_draft with { AssistantMode = _controller.Settings.AssistantMode }).SwitchToSlot(activeSlot);
        _savingSelf = true;
        bool ok;
        try
        {
            ok = _controller.SaveSettings(CloneSettings(_draft));
        }
        finally
        {
            _savingSelf = false;
        }
        if (!ok)
        {
            UpdateDirtyState();
            return false;
        }
        if (!string.IsNullOrWhiteSpace(toastMessage)) _controller.Toast(toastMessage);
        var keep = Math.Clamp(_editingSlot, 0, _controller.Settings.ApiProfiles.Count - 1);
        LoadDraftFromSettings(_controller.Settings, keep);
        return true;
    }

    private void UpdateDirtyState()
    {
        if (_controller == null) return;
        var active = _controller.IsAnyBusy;
        var dirty = HasUnsavedChanges;
        SaveSettingsButton.IsEnabled = dirty && !active && !_savingSelf;
        SaveHintText.Text = active ? "任务或对话进行中，设置已锁定" : dirty ? "有未保存的修改" : "所有设置已保存";
        SaveHintText.Foreground = dirty && !active
            ? (Brush)FindResource("WarnBrush")
            : (Brush)FindResource("SubTextBrush");
        SaveBar.BorderBrush = dirty && !active ? WarnBorder : (Brush)FindResource("LineBrush");
    }

    private void UpdateTaskLock()
    {
        if (_controller == null) return;
        var active = _controller.IsAnyBusy;
        SettingsContent.IsEnabled = !active;
        TaskLockBanner.Visibility = active ? Visibility.Visible : Visibility.Collapsed;
        UpdateDirtyState();
        UpdateEditorHeader();
        UpdateRequestButtons();
        if (active)
        {
            MaxStepsSlider.IsEnabled = false;
        }
        else if (_draft.MaxSteps != AppSettings.UnlimitedSteps)
        {
            MaxStepsSlider.IsEnabled = true;
        }
    }

    // ---------- 执行与安全控件 ----------

    private void UpdateExecutionControls()
    {
        if (_controller == null) return;
        _updatingExecution = true;
        try
        {
            var s = _draft;
            ModeSmartRadio.IsChecked = s.ConfirmMode == ConfirmMode.Smart;
            ModeAutoRadio.IsChecked = s.ConfirmMode == ConfirmMode.Auto;
            ModeStrictRadio.IsChecked = s.ConfirmMode == ConfirmMode.Strict;
            ConfirmSummaryText.Text = s.ConfirmMode.Summary();

            var unlimited = s.MaxSteps == AppSettings.UnlimitedSteps;
            UnlimitedStepsCheckBox.IsChecked = unlimited;
            MaxStepsSlider.Value = unlimited ? AppSettings.DefaultLimitedSteps : Math.Clamp(s.MaxSteps, 5, 60);
            MaxStepsSlider.IsEnabled = !unlimited && !_controller.IsAnyBusy;
            MaxStepsValueText.Text = unlimited ? "无上限" : $"最多 {(int)Math.Round(MaxStepsSlider.Value)} 步";

            StepDelaySlider.Value = Math.Clamp(s.StepDelayMs, 0, 3000);
            StepDelayValueText.Text = $"{s.StepDelayMs} ms";
            TimeoutSlider.Value = Math.Clamp(s.RequestTimeoutSec, 15, 300);
            TimeoutValueText.Text = $"{s.RequestTimeoutSec} 秒";
            TempSlider.Value = Math.Clamp(s.Temperature, 0, 1);
            TempValueText.Text = s.Temperature.ToString("0.0", CultureInfo.InvariantCulture);
            AutoMinimizeCheckBox.IsChecked = s.AutoMinimize;
            AutoFailoverCheckBox.IsChecked = s.AutoFailover;
        }
        finally
        {
            _updatingExecution = false;
        }
    }

    private void ConfirmMode_Checked(object sender, RoutedEventArgs e)
    {
        if (_updatingExecution || _controller == null) return;
        if (sender is not RadioButton { Tag: string tag } || !Enum.TryParse<ConfirmMode>(tag, out var mode)) return;
        _draft = _draft with { ConfirmMode = mode };
        ConfirmSummaryText.Text = mode.Summary();
        UpdateDirtyState();
    }

    private void UnlimitedSteps_Click(object sender, RoutedEventArgs e)
    {
        if (_updatingExecution || _controller == null) return;
        if (UnlimitedStepsCheckBox.IsChecked == true)
        {
            _draft = _draft with { MaxSteps = AppSettings.UnlimitedSteps };
            MaxStepsSlider.IsEnabled = false;
            MaxStepsValueText.Text = "无上限";
        }
        else
        {
            var value = (int)Math.Round(MaxStepsSlider.Value);
            if (value < AppSettings.MinStepsLimit) value = AppSettings.DefaultLimitedSteps;
            _draft = _draft with { MaxSteps = value };
            MaxStepsSlider.Value = value;
            MaxStepsSlider.IsEnabled = !_controller.IsAnyBusy;
            MaxStepsValueText.Text = $"最多 {value} 步";
        }
        UpdateDirtyState();
    }

    private void MaxStepsSlider_ValueChanged(object sender, RoutedPropertyChangedEventArgs<double> e)
    {
        if (_updatingExecution || _controller == null) return;
        if (_draft.MaxSteps == AppSettings.UnlimitedSteps) return;
        var value = (int)Math.Round(e.NewValue);
        if (value == _draft.MaxSteps) return;
        _draft = _draft with { MaxSteps = value };
        MaxStepsValueText.Text = $"最多 {value} 步";
        UpdateDirtyState();
    }

    private void StepDelaySlider_ValueChanged(object sender, RoutedPropertyChangedEventArgs<double> e)
    {
        if (_updatingExecution || _controller == null) return;
        var value = (int)Math.Round(e.NewValue);
        if (value == _draft.StepDelayMs) return;
        _draft = _draft with { StepDelayMs = value };
        StepDelayValueText.Text = $"{value} ms";
        UpdateDirtyState();
    }

    private void TimeoutSlider_ValueChanged(object sender, RoutedPropertyChangedEventArgs<double> e)
    {
        if (_updatingExecution || _controller == null) return;
        var value = (int)Math.Round(e.NewValue);
        if (value == _draft.RequestTimeoutSec) return;
        _draft = _draft with { RequestTimeoutSec = value };
        TimeoutValueText.Text = $"{value} 秒";
        UpdateDirtyState();
    }

    private void TempSlider_ValueChanged(object sender, RoutedPropertyChangedEventArgs<double> e)
    {
        if (_updatingExecution || _controller == null) return;
        var value = Math.Round(e.NewValue, 1);
        if (Math.Abs(value - _draft.Temperature) < 1e-9) return;
        _draft = _draft with { Temperature = value };
        TempValueText.Text = value.ToString("0.0", CultureInfo.InvariantCulture);
        UpdateDirtyState();
    }

    private void AutoMinimizeCheckBox_Click(object sender, RoutedEventArgs e)
    {
        if (_updatingExecution || _controller == null) return;
        _draft = _draft with { AutoMinimize = AutoMinimizeCheckBox.IsChecked == true };
        UpdateDirtyState();
    }

    private void AutoFailoverCheckBox_Click(object sender, RoutedEventArgs e)
    {
        if (_updatingExecution || _controller == null) return;
        _draft = _draft with { AutoFailover = AutoFailoverCheckBox.IsChecked == true };
        UpdateDirtyState();
    }

    // ---------- 用量统计 ----------

    public void RefreshUsagePanel()
    {
        if (_controller == null || UsagePanel == null) return;
        UsagePanel.Children.Clear();
        var stats = _controller.Usage.Normalized();
        if (stats.Count == 0)
        {
            UsagePanel.Children.Add(new TextBlock
            {
                Text = "暂无调用记录：完成一次工作模式任务或在对话模式聊几句后，这里会按接口显示请求次数、Token 用量和估算费用。",
                FontSize = 12,
                Foreground = (Brush)FindResource("MutedBrush"),
                TextWrapping = TextWrapping.Wrap,
                LineHeight = 18
            });
            return;
        }
        var profiles = _controller.Settings.ApiProfiles;
        var rows = new List<(int Slot, UsageStats Stat)>();
        foreach (var kv in stats.OrderBy(k => k.Key))
        {
            if (kv.Key < profiles.Count) rows.Add((kv.Key, kv.Value));
        }
        if (rows.Count == 0)
        {
            UsagePanel.Children.Add(new TextBlock
            {
                Text = "暂无当前接口列表内的调用记录。",
                FontSize = 12,
                Foreground = (Brush)FindResource("MutedBrush")
            });
            return;
        }
        foreach (var (slot, stat) in rows)
        {
            var profile = profiles[slot];
            var card = new Border
            {
                Background = new SolidColorBrush(Color.FromArgb(16, 255, 255, 255)),
                BorderBrush = new SolidColorBrush(Color.FromArgb(30, 255, 255, 255)),
                BorderThickness = new Thickness(1),
                CornerRadius = new CornerRadius(11),
                Padding = new Thickness(11, 9, 11, 9),
                Margin = new Thickness(0, 0, 0, 7)
            };
            var grid = new Grid();
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            var text = new StackPanel();
            text.Children.Add(new TextBlock
            {
                Text = $"{profile.DisplayName(slot)} · {(string.IsNullOrWhiteSpace(profile.Model) ? "未选择模型" : profile.Model)}",
                FontSize = 12.5,
                FontWeight = FontWeights.SemiBold,
                Foreground = (Brush)FindResource("TextBrush"),
                TextTrimming = TextTrimming.CharacterEllipsis
            });
            var costAll = stat.EstimatedCost(profile);
            var costToday = stat.TodayEstimatedCost(profile);
            var priceText = profile.HasPricing ? "" : " · 未填单价";
            text.Children.Add(new TextBlock
            {
                Text = $"累计 {stat.Requests} 次 · {stat.TotalTokens:N0} Tokens · 估算 ¥{costAll:0.00}{priceText}\n今日 {stat.TodayRequests} 次 · {stat.TodayTotalTokens:N0} Tokens · 估算 ¥{costToday:0.00}"
                       + (stat.Requests > 0 ? $" · 平均 {stat.ElapsedMs / 1000.0 / stat.Requests:0.0} 秒/次" : ""),
                FontSize = 11.5,
                Foreground = (Brush)FindResource("SubTextBrush"),
                TextWrapping = TextWrapping.Wrap,
                LineHeight = 17,
                Margin = new Thickness(0, 3, 0, 0)
            });
            Grid.SetColumn(text, 0);
            grid.Children.Add(text);
            var reset = new Button
            {
                Style = (Style)FindResource("SecondaryButton"),
                Content = "清零",
                Padding = new Thickness(10, 5, 10, 5),
                FontSize = 11.5,
                VerticalAlignment = VerticalAlignment.Center,
                Tag = slot
            };
            reset.Click += ResetSlotUsage_Click;
            Grid.SetColumn(reset, 1);
            grid.Children.Add(reset);
            card.Child = grid;
            UsagePanel.Children.Add(card);
        }
    }

    private void RefreshUsage_Click(object sender, RoutedEventArgs e) => RefreshUsagePanel();

    private void ResetSlotUsage_Click(object sender, RoutedEventArgs e)
    {
        if (_controller == null || sender is not Button { Tag: int slot }) return;
        _controller.Usage.Reset(slot);
        RefreshUsagePanel();
        _controller.Toast($"已清零「{_controller.Settings.Profile(slot).DisplayName(slot)}」的用量统计");
    }

    private void ResetAllUsage_Click(object sender, RoutedEventArgs e)
    {
        if (_controller == null) return;
        if (MessageBox.Show("确定要清零全部接口的用量统计吗？\n只清除本机调用次数、Token 与估算费用，不影响会话、设置和 API Key。", "清零用量统计",
                MessageBoxButton.YesNo, MessageBoxImage.Question) != MessageBoxResult.Yes) return;
        _controller.Usage.ResetAll();
        RefreshUsagePanel();
        _controller.Toast("已清零全部用量统计");
    }

    // ---------- 扫描模型 / 测试连接 ----------

    private static string ProfileFingerprint(ApiProfile p) =>
        $"{(p.BaseUrl ?? "").Trim()}|{(p.ApiKey ?? "").Trim()}|{(p.Model ?? "").Trim()}";

    private void UpdateRequestButtons()
    {
        if (_controller == null) return;
        var active = _controller.IsAnyBusy;
        var busy = _scanning || _testing;
        ScanModelsButton.IsEnabled = !active && !busy;
        TestConnectionButton.IsEnabled = !active && !busy;
        SetActiveButton.IsEnabled = !active;
        ScanButtonText.Text = _scanning ? "扫描中…" : "一键扫描模型";
        TestButtonText.Text = _testing ? "测试中…" : "测试连接";
        CancelScanButton.Visibility = _scanning ? Visibility.Visible : Visibility.Collapsed;
    }

    private void CancelPendingRequests(bool clearResults)
    {
        try { _scanCts?.Cancel(); } catch { }
        try { _testCts?.Cancel(); } catch { }
        try { _scanCts?.Dispose(); } catch { }
        try { _testCts?.Dispose(); } catch { }
        _scanCts = null;
        _testCts = null;
        _scanning = false;
        _testing = false;
        if (clearResults)
        {
            _scanResult = null;
            _scanSnapshotKey = null;
            _testSnapshotKey = null;
            ScanResultCard.Visibility = Visibility.Collapsed;
            TestResultCard.Visibility = Visibility.Collapsed;
            OpenScanPickerButton.Visibility = Visibility.Collapsed;
            CancelScanButton.Visibility = Visibility.Collapsed;
        }
        if (_controller != null) UpdateRequestButtons();
    }

    private void ShowScanCard(string text, string glyph, Brush glyphBrush, Brush borderBrush, bool showPicker, bool showCancel)
    {
        ScanResultCard.Visibility = Visibility.Visible;
        ScanResultText.Text = text;
        ScanResultIcon.Text = glyph;
        ScanResultIcon.Foreground = glyphBrush;
        ScanResultCard.BorderBrush = borderBrush;
        OpenScanPickerButton.Visibility = showPicker ? Visibility.Visible : Visibility.Collapsed;
        CancelScanButton.Visibility = showCancel ? Visibility.Visible : Visibility.Collapsed;
    }

    private void ShowTestCard(string text, Brush textBrush, Brush borderBrush)
    {
        TestResultCard.Visibility = Visibility.Visible;
        TestResultText.Text = text;
        TestResultText.Foreground = textBrush;
        TestResultCard.BorderBrush = borderBrush;
    }

    private async void ScanModels_Click(object sender, RoutedEventArgs e)
    {
        if (_controller == null || _controller.IsAnyBusy || _scanning || _testing) return;
        var profile = _draft.Profile(_editingSlot);
        var validation = ChatApiClient.ValidateProfile(profile, requireModel: false, requireKey: true);
        if (validation != null)
        {
            _scanResult = null;
            ShowScanCard(validation, "\uE7BA", (Brush)FindResource("WarnBrush"), WarnBorder, false, false);
            return;
        }

        CancelPendingRequests(clearResults: true);
        var cts = new CancellationTokenSource();
        _scanCts = cts;
        _scanning = true;
        _scanResult = null;
        _scanSnapshotKey = ProfileFingerprint(profile);
        ShowScanCard("正在扫描当前 API Key 可用的模型列表…", "\uE895", (Brush)FindResource("AccentBrush"), NeutralBorder, false, true);
        UpdateRequestButtons();

        ModelListResult result;
        try
        {
            result = await _controller.ScanModelsAsync(profile, cts.Token);
        }
        catch (OperationCanceledException)
        {
            if (ReferenceEquals(_scanCts, cts))
            {
                _scanCts = null;
                _scanning = false;
                try { cts.Dispose(); } catch { }
                UpdateRequestButtons();
            }
            return;
        }
        catch (Exception ex)
        {
            result = ModelListResult.Fail("扫描模型失败：" + ex.Message);
        }

        if (!ReferenceEquals(_scanCts, cts)) return;
        _scanCts = null;
        _scanning = false;
        try { cts.Dispose(); } catch { }
        if (_scanSnapshotKey != ProfileFingerprint(_draft.Profile(_editingSlot)))
        {
            CancelPendingRequests(clearResults: true);
            return;
        }
        _scanResult = result;
        if (result.Success)
        {
            ShowScanCard(
                $"{result.Message}。点击「选择模型」浏览并点选填入（支持搜索）。",
                "\uE73E",
                (Brush)FindResource("SuccessBrush"),
                SuccessBorder,
                showPicker: true,
                showCancel: false);
        }
        else
        {
            _scanResult = null;
            ShowScanCard(result.Message, "\uE7BA", (Brush)FindResource("WarnBrush"), WarnBorder, false, false);
        }
        UpdateRequestButtons();
    }

    private void CancelScanButton_Click(object sender, RoutedEventArgs e)
    {
        CancelPendingRequests(clearResults: true);
    }

    private void OpenScanPicker_Click(object sender, RoutedEventArgs e)
    {
        if (_controller == null || _scanResult == null || !_scanResult.Success || _scanResult.Models.Count == 0) return;
        var profile = _draft.Profile(_editingSlot);
        if (_scanSnapshotKey != ProfileFingerprint(profile))
        {
            CancelPendingRequests(clearResults: true);
            return;
        }
        var picker = new ModelPickerWindow(_scanResult.Models, profile.Model)
        {
            Owner = Window.GetWindow(this)
        };
        var ok = picker.ShowDialog();
        if (ok == true && !string.IsNullOrWhiteSpace(picker.SelectedModel))
        {
            var selected = picker.SelectedModel!;
            CancelPendingRequests(clearResults: true);
            ModelBox.Text = selected;
            ModelBox.CaretIndex = ModelBox.Text.Length;
            _controller.Toast($"已填入模型：{selected}");
        }
    }

    private async void TestConnection_Click(object sender, RoutedEventArgs e)
    {
        if (_controller == null || _controller.IsAnyBusy || _scanning || _testing) return;
        var profile = _draft.Profile(_editingSlot);
        var validation = ChatApiClient.ValidateProfile(profile, requireModel: true, requireKey: true);
        if (validation != null)
        {
            ShowTestCard(validation, (Brush)FindResource("WarnBrush"), WarnBorder);
            return;
        }

        CancelPendingRequests(clearResults: true);
        var cts = new CancellationTokenSource();
        _testCts = cts;
        _testing = true;
        _testSnapshotKey = ProfileFingerprint(profile);
        ShowTestCard("正在测试连接（会发送一条很短的测试消息，可能需要几秒钟）…", (Brush)FindResource("SubTextBrush"), NeutralBorder);
        UpdateRequestButtons();

        ConnectionTestResult result;
        try
        {
            result = await _controller.TestConnectionAsync(profile, cts.Token);
        }
        catch (OperationCanceledException)
        {
            if (ReferenceEquals(_testCts, cts))
            {
                _testCts = null;
                _testing = false;
                try { cts.Dispose(); } catch { }
                UpdateRequestButtons();
            }
            return;
        }
        catch (Exception ex)
        {
            result = ConnectionTestResult.Fail("测试连接失败：" + ex.Message);
        }

        if (!ReferenceEquals(_testCts, cts)) return;
        _testCts = null;
        _testing = false;
        try { cts.Dispose(); } catch { }
        if (_testSnapshotKey != ProfileFingerprint(_draft.Profile(_editingSlot)))
        {
            CancelPendingRequests(clearResults: true);
            return;
        }
        if (result.Success)
        {
            ShowTestCard("✓ " + result.Message, OkText, SuccessBorder);
        }
        else
        {
            ShowTestCard("✗ " + result.Message, FailText, WarnBorder);
        }
        UpdateRequestButtons();
    }
}