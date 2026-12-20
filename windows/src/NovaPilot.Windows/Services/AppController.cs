using System.Security.Principal;
using System.Text.RegularExpressions;
using System.Windows;
using System.Windows.Threading;
using NovaPilot.Core;
using NovaPilot.Data;
using NovaPilot.Platform;

namespace NovaPilot.Services;

public sealed class AppController
{
    private readonly SettingsStore _settingsStore;
    private readonly ConversationStore _conversationStore;
    private readonly AssetStore _assetStore;
    private readonly UsageStore _usageStore;
    private readonly Dispatcher _dispatcher;
    private CancellationTokenSource? _taskCts;
    private CancellationTokenSource? _chatCts;
    private EngineControl? _engineControl;
    private TaskUsage? _taskUsage;
    private string? _activeWorkConversationId;
    private string? _activeChatConversationId;
    private TaskCompletionSource<bool>? _confirmationTcs;
    private IntPtr _foregroundBeforeConfirm = IntPtr.Zero;
    private string? _lastSaveWarning;

    public string DataDirectory { get; }
    public string AttachmentsDirectory => Path.Combine(DataDirectory, "attachments");
    public AppSettings Settings { get; private set; }
    public List<Conversation> Conversations { get; private set; }
    public List<AssetItem> Assets { get; private set; }
    public Conversation CurrentConversation { get; private set; }
    public UsageStore Usage { get; }
    public bool IsTaskActive { get; private set; }
    public bool IsTaskPaused { get; private set; }
    public bool IsChatGenerating { get; private set; }
    public bool IsAnyBusy => IsTaskActive || IsChatGenerating;
    public string ChatStatusText { get; private set; } = "";
    public Task? CurrentChatTask { get; private set; }
    public string TaskPhaseText { get; private set; } = "";
    public string TaskStepText { get; private set; } = "";
    public ConfirmationRequest? PendingConfirmation { get; private set; }
    public bool HotkeyRegistered { get; set; }
    public bool FirstRun { get; private set; }
    public string? StartupWarnings { get; private set; }

    public ChatApiClient Api { get; } = new();
    public WindowsDesktopController Desktop { get; } = new();
    public AgentEngine Engine { get; }
    public string DataPathNote =>
        DataDirectory.StartsWith(AppContext.BaseDirectory, StringComparison.OrdinalIgnoreCase)
            ? "数据保存在程序目录 data 文件夹（便携模式）"
            : $"数据保存在 {DataDirectory}";

    /// <summary>截图前隐藏任务悬浮条（由主窗口注入）。</summary>
    public Func<Task>? BeforeCaptureAsync { get; set; }
    /// <summary>截图后恢复任务悬浮条。</summary>
    public Func<Task>? AfterCaptureAsync { get; set; }

    public event Action? SettingsChanged;
    public event Action? ConversationChanged;
    public event Action? AssetsChanged;
    public event Action? TaskStateChanged;
    public event Action? ChatStateChanged;
    public event Action<string>? ToastRequested;
    public event Action? TaskStarted;
    public event Action<AgentRunStatus>? TaskEnded;

    public AppController(string? dataDirectoryOverride = null)
    {
        _dispatcher = Application.Current?.Dispatcher ?? Dispatcher.CurrentDispatcher;
        DataDirectory = AppPaths.ResolveDataDirectory(dataDirectoryOverride);
        _settingsStore = new SettingsStore(DataDirectory);
        FirstRun = !File.Exists(_settingsStore.SettingsPath);
        Settings = _settingsStore.Load();
        _conversationStore = new ConversationStore(DataDirectory);
        Conversations = _conversationStore.LoadAll();
        if (Conversations.Count == 0)
        {
            CurrentConversation = CreateBlankConversation(Settings.AssistantMode);
            Conversations.Add(CurrentConversation);
        }
        else
        {
            var preferred = Conversations.FirstOrDefault(c => c.Mode == Settings.AssistantMode) ?? Conversations[0];
            CurrentConversation = preferred;
        }
        RememberActiveConversation(CurrentConversation);
        _assetStore = new AssetStore(DataDirectory);
        Assets = _assetStore.LoadAll();
        _usageStore = new UsageStore(DataDirectory);
        Usage = _usageStore;
        Engine = new AgentEngine(Api);

        var warnings = new List<string>();
        if (!string.IsNullOrWhiteSpace(_settingsStore.LastLoadWarning)) warnings.Add(_settingsStore.LastLoadWarning!);
        if (!string.IsNullOrWhiteSpace(_conversationStore.LastLoadWarning)) warnings.Add(_conversationStore.LastLoadWarning!);
        if (!string.IsNullOrWhiteSpace(_assetStore.LastLoadWarning)) warnings.Add(_assetStore.LastLoadWarning!);
        if (!string.IsNullOrWhiteSpace(_usageStore.LastLoadWarning)) warnings.Add(_usageStore.LastLoadWarning!);
        StartupWarnings = warnings.Count > 0 ? string.Join(" ", warnings) : null;
    }

    private void RememberActiveConversation(Conversation conversation)
    {
        if (conversation.Mode == AssistantMode.Chat) _activeChatConversationId = conversation.Id;
        else _activeWorkConversationId = conversation.Id;
    }

    public static bool IsAdministrator()
    {
        try
        {
            using var identity = WindowsIdentity.GetCurrent();
            var principal = new WindowsPrincipal(identity);
            return principal.IsInRole(WindowsBuiltInRole.Administrator);
        }
        catch
        {
            return false;
        }
    }

    public string? ValidateCanStart()
    {
        if (IsAnyBusy) return "当前有任务或对话正在进行中，请先等待完成或点击停止。";
        var profile = Settings.ActiveProfile;
        var error = ChatApiClient.ValidateProfile(profile, requireModel: true, requireKey: true);
        if (error != null)
        {
            var name = profile.DisplayName(Settings.SafeActiveSlot);
            return $"当前接口「{name}」尚未配置完整：{error}。请先到「设置」填写后再试。";
        }
        return null;
    }

    // ---------- 会话管理 ----------

    private static Conversation CreateBlankConversation(AssistantMode mode = AssistantMode.Work) => new()
    {
        Id = Guid.NewGuid().ToString("N"),
        Title = mode == AssistantMode.Chat ? "新对话" : "新任务",
        Mode = mode,
        CreatedAt = DateTimeOffset.Now,
        UpdatedAt = DateTimeOffset.Now
    };

    /// <summary>当前模式下的历史会话（按更新时间倒序）。</summary>
    public List<Conversation> ConversationsForMode(AssistantMode? mode = null)
    {
        var target = mode ?? Settings.AssistantMode;
        return Conversations.Where(c => c.Mode == target).OrderByDescending(c => c.UpdatedAt).ToList();
    }

    public bool SwitchMode(AssistantMode mode)
    {
        if (IsAnyBusy)
        {
            Toast("任务或对话进行中，暂时不能切换模式");
            return false;
        }
        if (Settings.AssistantMode == mode) return true;
        try
        {
            _settingsStore.Save(Settings with { AssistantMode = mode });
            Settings = _settingsStore.Current;
        }
        catch (Exception ex)
        {
            Toast("切换模式失败：" + ex.Message);
            return false;
        }
        var rememberedId = mode == AssistantMode.Chat ? _activeChatConversationId : _activeWorkConversationId;
        var target = Conversations.FirstOrDefault(c => c.Id == rememberedId && c.Mode == mode)
                     ?? Conversations.Where(c => c.Mode == mode).OrderByDescending(c => c.UpdatedAt).FirstOrDefault();
        if (target == null)
        {
            target = CreateBlankConversation(mode);
            Conversations.Insert(0, target);
            SaveConversationsSafe();
        }
        CurrentConversation = target;
        RememberActiveConversation(target);
        SettingsChanged?.Invoke();
        ConversationChanged?.Invoke();
        return true;
    }

    public void NewConversation()
    {
        if (IsAnyBusy)
        {
            Toast("任务或对话进行中，暂时不能新建会话");
            return;
        }
        var created = CreateBlankConversation(Settings.AssistantMode);
        CurrentConversation = created;
        RememberActiveConversation(created);
        Conversations.Insert(0, created);
        SaveConversationsSafe();
        ConversationChanged?.Invoke();
    }

    public void SelectConversation(string id)
    {
        if (IsAnyBusy)
        {
            Toast("任务或对话进行中，暂时不能切换会话");
            return;
        }
        var target = Conversations.FirstOrDefault(c => c.Id == id);
        if (target == null) return;
        if (target.Mode != Settings.AssistantMode)
        {
            try
            {
                _settingsStore.Save(Settings with { AssistantMode = target.Mode });
                Settings = _settingsStore.Current;
                SettingsChanged?.Invoke();
            }
            catch (Exception ex)
            {
                Toast("切换会话模式失败：" + ex.Message);
                return;
            }
        }
        CurrentConversation = target;
        RememberActiveConversation(target);
        ConversationChanged?.Invoke();
    }

    public void DeleteConversation(string id)
    {
        if (IsAnyBusy)
        {
            Toast("任务或对话进行中，暂时不能删除会话");
            return;
        }
        var target = Conversations.FirstOrDefault(c => c.Id == id);
        if (target == null) return;
        Conversations.Remove(target);
        if (CurrentConversation.Id == id)
        {
            var replacement = Conversations.Where(c => c.Mode == Settings.AssistantMode)
                                .OrderByDescending(c => c.UpdatedAt).FirstOrDefault();
            if (replacement == null)
            {
                replacement = CreateBlankConversation(Settings.AssistantMode);
                Conversations.Insert(0, replacement);
            }
            CurrentConversation = replacement;
            RememberActiveConversation(replacement);
        }
        SaveConversationsSafe();
        ConversationChanged?.Invoke();
    }

    public void ClearAllConversations()
    {
        if (IsAnyBusy)
        {
            Toast("任务或对话进行中，暂时不能清空会话");
            return;
        }
        Conversations.Clear();
        CurrentConversation = CreateBlankConversation(Settings.AssistantMode);
        RememberActiveConversation(CurrentConversation);
        Conversations.Add(CurrentConversation);
        SaveConversationsSafe();
        ConversationChanged?.Invoke();
        Toast("已清空全部历史会话");
    }

    private void SortConversations()
    {
        Conversations = Conversations.OrderByDescending(c => c.UpdatedAt).ToList();
    }

    private void SaveConversationsSafe()
    {
        try
        {
            _lastSaveWarning = null;
            _conversationStore.SaveAll(Conversations);
        }
        catch (Exception ex)
        {
            if (_lastSaveWarning != ex.Message)
            {
                _lastSaveWarning = ex.Message;
                Toast("保存会话失败：" + ex.Message);
            }
        }
    }

    // ---------- 设置与接口 ----------

    public bool SaveSettings(AppSettings newSettings)
    {
        if (IsAnyBusy)
        {
            Toast("任务或对话进行中，暂时不能修改设置");
            return false;
        }
        try
        {
            _settingsStore.Save(newSettings);
            Settings = _settingsStore.Current;
            SettingsChanged?.Invoke();
            return true;
        }
        catch (Exception ex)
        {
            Toast("保存设置失败：" + ex.Message);
            return false;
        }
    }

    public bool SwitchApiSlot(int slot)
    {
        if (IsAnyBusy)
        {
            Toast("任务或对话进行中，暂时不能切换接口");
            return false;
        }
        if (slot < 0 || slot >= Settings.ApiProfiles.Count) return false;
        try
        {
            _settingsStore.Save(Settings.SwitchToSlot(slot));
            Settings = _settingsStore.Current;
            SettingsChanged?.Invoke();
            Toast($"已切换到「{Settings.ActiveProfile.DisplayName(Settings.SafeActiveSlot)}」· {Settings.ActiveProfile.Model}");
            return true;
        }
        catch (Exception ex)
        {
            Toast("切换接口失败：" + ex.Message);
            return false;
        }
    }

    public Task<ConnectionTestResult> TestConnectionAsync(ApiProfile profile, CancellationToken ct) =>
        Api.TestConnectionAsync(profile.Sanitized(), Settings.RequestTimeoutSec, ct);

    public Task<ModelListResult> ScanModelsAsync(ApiProfile profile, CancellationToken ct) =>
        Api.ListModelsAsync(profile.Sanitized(), Settings.RequestTimeoutSec, ct);

    // ---------- 个人资源库 ----------

    public bool SaveAsset(AssetItem draft, out string error)
    {
        error = "";
        if (IsAnyBusy)
        {
            error = "任务或对话进行中，暂时不能修改资源库";
            Toast(error);
            return false;
        }
        if (draft == null) { error = "资源内容为空"; return false; }
        if (string.IsNullOrWhiteSpace(draft.Name)) { error = "请填写资源名称"; return false; }
        var item = draft.Sanitized();
        if (item.Kind == AssetKind.Image)
        {
            if (string.IsNullOrWhiteSpace(item.ImagePath) || !File.Exists(item.ImagePath))
            {
                error = "请选择一张有效的图片";
                return false;
            }
        }
        else if (string.IsNullOrWhiteSpace(item.Content))
        {
            error = "请填写资源内容（文本资料不能为空）";
            return false;
        }
        if (Assets.Any(a => !string.Equals(a.Id, item.Id, StringComparison.OrdinalIgnoreCase)
                            && string.Equals(a.Name, item.Name, StringComparison.OrdinalIgnoreCase)))
        {
            error = $"已有同名资源「{item.Name}」，请换一个名称（对话时用 @名称 引用，名称不能重复）";
            return false;
        }

        var now = DateTimeOffset.Now;
        var existing = Assets.FirstOrDefault(a => string.Equals(a.Id, item.Id, StringComparison.OrdinalIgnoreCase));
        item.UpdatedAt = now;
        item.CreatedAt = existing?.CreatedAt ?? now;
        var list = Assets.ToList();
        if (existing != null)
        {
            var index = list.FindIndex(a => string.Equals(a.Id, existing.Id, StringComparison.OrdinalIgnoreCase));
            list[index] = item;
        }
        else
        {
            if (list.Count >= AssetStore.MaxAssets)
            {
                error = $"资源库最多保存 {AssetStore.MaxAssets} 项资源";
                return false;
            }
            list.Add(item);
        }
        try
        {
            _assetStore.SaveAll(list);
            Assets = _assetStore.LoadAll();
            AssetsChanged?.Invoke();
            return true;
        }
        catch (Exception ex)
        {
            error = "保存资源库失败：" + ex.Message;
            return false;
        }
    }

    public bool DeleteAsset(string id)
    {
        if (IsAnyBusy)
        {
            Toast("任务或对话进行中，暂时不能修改资源库");
            return false;
        }
        var target = Assets.FirstOrDefault(a => string.Equals(a.Id, id, StringComparison.OrdinalIgnoreCase));
        if (target == null) return false;
        var list = Assets.Where(a => !string.Equals(a.Id, id, StringComparison.OrdinalIgnoreCase)).ToList();
        try
        {
            _assetStore.SaveAll(list);
            // 只清理由资源库自己复制到 data/assets 下的图片，不动用户原始文件
            if (target.Kind == AssetKind.Image && !string.IsNullOrWhiteSpace(target.ImagePath) && File.Exists(target.ImagePath))
            {
                try
                {
                    var assetsRoot = Path.GetFullPath(_assetStore.AssetsDirectory).TrimEnd(Path.DirectorySeparatorChar) + Path.DirectorySeparatorChar;
                    var full = Path.GetFullPath(target.ImagePath);
                    if (full.StartsWith(assetsRoot, StringComparison.OrdinalIgnoreCase)) File.Delete(full);
                }
                catch { }
            }
            Assets = _assetStore.LoadAll();
            AssetsChanged?.Invoke();
            Toast($"已删除资源「{target.Name}」");
            return true;
        }
        catch (Exception ex)
        {
            Toast("删除资源失败：" + ex.Message);
            return false;
        }
    }

    public string? ImportAssetImage(string sourcePath, out string error)
    {
        error = "";
        try
        {
            return _assetStore.ImportImage(sourcePath);
        }
        catch (Exception ex) when (ex is InvalidOperationException or IOException or UnauthorizedAccessException or NotSupportedException)
        {
            error = ex.Message;
            return null;
        }
    }

    public static List<AssetReference> ResolveAssetReferences(string text, IReadOnlyList<AssetItem> assets)
    {
        var result = new List<AssetReference>();
        if (string.IsNullOrWhiteSpace(text) || assets == null || assets.Count == 0) return result;
        foreach (var asset in assets.Where(a => a != null && !string.IsNullOrWhiteSpace(a.Name))
                     .OrderByDescending(a => a.Name.Length))
        {
            var pattern = "@" + Regex.Escape(asset.Name.Trim()) + @"(?=$|[\s\p{P}])";
            if (Regex.IsMatch(text, pattern, RegexOptions.IgnoreCase | RegexOptions.CultureInvariant))
            {
                if (!result.Any(r => string.Equals(r.Id, asset.Id, StringComparison.OrdinalIgnoreCase)))
                    result.Add(new AssetReference { Id = asset.Id, Name = asset.Name.Trim() });
            }
        }
        return result;
    }

    private bool TryCreateAttachment(string sourcePath, string sourceKind, out AttachmentRef? attachment, out string error)
    {
        attachment = null;
        if (!ImageSupport.TryLoad(sourcePath, out _, out error)) return false;
        try
        {
            Directory.CreateDirectory(AttachmentsDirectory);
            var dest = Path.Combine(AttachmentsDirectory, "att_" + Guid.NewGuid().ToString("N") + ImageSupport.SafeExtension(sourcePath));
            File.Copy(sourcePath, dest, overwrite: false);
            attachment = new AttachmentRef
            {
                FileName = Path.GetFileName(sourcePath),
                LocalPath = dest,
                MimeType = ImageSupport.MimeFor(dest),
                Source = sourceKind
            };
            return true;
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or NotSupportedException)
        {
            error = "保存图片附件失败：" + ex.Message;
            return false;
        }
    }

    // ---------- 任务执行 ----------

    public async Task<bool> StartTaskAsync(string userInput, IReadOnlyList<string>? pendingImagePaths = null)
    {
        var text = (userInput ?? "").Trim();
        var pending = (pendingImagePaths ?? Array.Empty<string>())
            .Where(p => !string.IsNullOrWhiteSpace(p))
            .Select(p => p.Trim())
            .Distinct(StringComparer.OrdinalIgnoreCase)
            .ToList();
        if (text.Length == 0 && pending.Count == 0) return false;
        if (IsAnyBusy) return false;
        if (Settings.AssistantMode != AssistantMode.Work)
        {
            Toast("当前是「对话模式」，不会操控电脑。请先切换到「工作模式」再下发任务。");
            return false;
        }
        var blocked = ValidateCanStart();
        if (blocked != null)
        {
            Toast(blocked);
            return false;
        }
        if (pending.Count > 0 && !Settings.ActiveProfile.VisionEnabled)
        {
            Toast("当前接口的视觉模式已关闭，无法发送图片。请先在「设置」中开启视觉模式，或切换到支持图片的模型后再试。");
            return false;
        }
        if (pending.Count > ImageSupport.MaxImagesPerMessage)
        {
            Toast($"每条消息最多附带 {ImageSupport.MaxImagesPerMessage} 张图片，请分次发送。");
            return false;
        }

        var assetsSnapshot = Assets.ToList();
        var attachments = new List<AttachmentRef>();
        var usedSources = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var path in pending)
        {
            if (!TryCreateAttachment(path, "user", out var att, out var attError) || att == null)
            {
                Toast($"添加图片「{Path.GetFileName(path)}」失败：{attError}");
                return false;
            }
            attachments.Add(att);
            try { usedSources.Add(Path.GetFullPath(path)); } catch { }
        }

        var refs = ResolveAssetReferences(text, assetsSnapshot);
        // 被 @ 引用的图片资源自动附带图片
        foreach (var assetRef in refs)
        {
            if (attachments.Count >= ImageSupport.MaxImagesPerMessage) break;
            var asset = assetsSnapshot.FirstOrDefault(a => string.Equals(a.Id, assetRef.Id, StringComparison.OrdinalIgnoreCase));
            if (asset is not { Kind: AssetKind.Image, HasImage: true }) continue;
            string full;
            try { full = Path.GetFullPath(asset.ImagePath); } catch { continue; }
            if (attachments.Any(a => string.Equals(a.LocalPath, full, StringComparison.OrdinalIgnoreCase))) continue;
            attachments.Add(new AttachmentRef
            {
                FileName = asset.Name.Trim() + ImageSupport.SafeExtension(full),
                LocalPath = full,
                MimeType = ImageSupport.MimeFor(full),
                Source = "asset"
            });
            usedSources.Add(full);
        }

        // 文字里直接写了图片文件名/路径（例如「帮我把 截图.png 里的按钮点了」）时自动识别并附带
        var remaining = ImageSupport.MaxImagesPerMessage - attachments.Count;
        if (remaining > 0)
        {
            var imageRefs = ImageReferenceResolver.ResolveFromText(text, DataDirectory, assetsSnapshot, null, remaining);
            var resolvedNames = new List<string>();
            foreach (var rr in imageRefs)
            {
                if (attachments.Count >= ImageSupport.MaxImagesPerMessage) break;
                string full;
                try { full = Path.GetFullPath(rr.SourcePath); } catch { continue; }
                if (usedSources.Contains(full) || attachments.Any(a => string.Equals(a.LocalPath, full, StringComparison.OrdinalIgnoreCase))) continue;
                if (TryCreateAttachment(full, "image_ref", out var att, out _) && att != null)
                {
                    att.FileName = rr.DisplayName;
                    attachments.Add(att);
                    usedSources.Add(full);
                    resolvedNames.Add(rr.DisplayName);
                }
            }
            if (resolvedNames.Count > 0)
                Toast($"已自动识别并附带图片：{string.Join("、", resolvedNames)}");
        }

        if (attachments.Count > 0 && !Settings.ActiveProfile.VisionEnabled)
        {
            Toast("识别到图片内容，但当前接口的视觉模式已关闭。请开启视觉模式或切换支持图片的模型。");
            return false;
        }

        var conv = CurrentConversation;
        if (conv.Mode != AssistantMode.Work)
        {
            conv = CreateBlankConversation(AssistantMode.Work);
            Conversations.Insert(0, conv);
            CurrentConversation = conv;
        }
        conv.Mode = AssistantMode.Work;
        RememberActiveConversation(conv);
        if (conv.Messages.Count == 0)
            conv.Title = text.Length > 0 ? ConversationStore.MakeTitle(text) : "图片任务";
        conv.Messages.Add(new ChatMessage
        {
            Role = MessageRole.User,
            Content = text,
            Status = MessageStatus.Done,
            Timestamp = DateTimeOffset.Now,
            Attachments = attachments,
            ReferencedAssets = refs
        });
        var assistant = new ChatMessage
        {
            Role = MessageRole.Assistant,
            Content = "",
            Status = MessageStatus.Running,
            Timestamp = DateTimeOffset.Now
        };
        conv.Messages.Add(assistant);
        conv.UpdatedAt = DateTimeOffset.Now;
        SortConversations();
        SaveConversationsSafe();
        ConversationChanged?.Invoke();

        var settingsSnapshot = Settings;
        var profileSnapshot = settingsSnapshot.ActiveProfile;
        var currentSlot = settingsSnapshot.SafeActiveSlot;
        _taskCts = new CancellationTokenSource();
        var ct = _taskCts.Token;
        _engineControl = new EngineControl();
        _taskUsage = new TaskUsage();
        IsTaskActive = true;
        IsTaskPaused = false;
        TaskPhaseText = "准备启动";
        TaskStepText = "正在最小化窗口并等待桌面就绪…";
        TaskStateChanged?.Invoke();
        TaskStarted?.Invoke();

        var ctx = new AgentRunContext
        {
            Settings = settingsSnapshot,
            Profile = profileSnapshot,
            Conversation = conv,
            AssistantMessageId = assistant.Id,
            CurrentSteps = assistant.Steps,
            Api = Api,
            Desktop = Desktop,
            CaptureObservation = CaptureForTaskAsync,
            PeekObservation = () => Task.Run(() => ObservationProvider.Capture(false)),
            RequestConfirmation = RequestConfirmationAsync,
            OnVisionUnsupported = HandleVisionUnsupportedAsync,
            Assets = assetsSnapshot,
            DataDirectory = DataDirectory,
            WebTools = WebToolService.Shared,
            ReadClipboard = ct =>
            {
                var textValue = ClipboardHelper.TryGetText(out var clip, out _) ? clip : "";
                return Task.FromResult(textValue);
            },
            WriteClipboard = (value, ct) => Task.FromResult(ClipboardHelper.TrySetText(value, out _)),
            Control = _engineControl,
            CompleteModel = (messages, token) => CompleteWithFailoverAsync(
                settingsSnapshot,
                currentSlot,
                messages,
                hasImages: true,
                onSwitched: slot =>
                {
                    currentSlot = slot;
                    if (IsTaskActive)
                    {
                        TaskStepText = $"已自动切换到「{Settings.ActiveProfile.DisplayName(Settings.SafeActiveSlot)}」继续执行…";
                        TaskStateChanged?.Invoke();
                    }
                },
                token),
            OnUsage = (usedProfile, usage, latencyMs, slot) =>
            {
                if (_taskUsage == null) return;
                _taskUsage.Add(usage, latencyMs);
                _taskUsage.ProfileSlot = slot >= 0 ? slot : currentSlot;
                assistant.Usage = _taskUsage.Clone();
                Usage.Record(slot >= 0 ? slot : currentSlot, usage, latencyMs);
            },
            OnAutoPause = (streak, stepNo) =>
            {
                IsTaskPaused = true;
                TaskPhaseText = "已自动暂停";
                TaskStepText = $"连续 {streak} 步界面没有变化，已暂停，等待你确认是否继续…";
                TaskStateChanged?.Invoke();
            },
            OnAutoResume = () =>
            {
                IsTaskPaused = false;
                TaskPhaseText = "正在继续任务";
                TaskStepText = "已确认继续，正在换一种做法尝试…";
                TaskStateChanged?.Invoke();
            },
            OnNotice = message =>
            {
                TaskStepText = message;
                TaskStateChanged?.Invoke();
            },
            OnStep = step =>
            {
                assistant.Steps.Add(step);
                conv.UpdatedAt = DateTimeOffset.Now;
                var failed = step.Success ? "" : "（失败，继续调整）";
                TaskStepText = $"第 {step.Index} 步 · {step.ActionSummary}{failed}";
                SaveConversationsSafe();
                ConversationChanged?.Invoke();
                TaskStateChanged?.Invoke();
            }
        };

        AgentRunResult result;
        try
        {
            if (settingsSnapshot.AutoMinimize)
            {
                // 给主窗口最小化动画留出时间，避免第一张截图仍拍到本程序
                await Task.Delay(420, ct);
            }
            result = await Engine.RunAsync(ctx, ct);
        }
        catch (OperationCanceledException)
        {
            result = new AgentRunResult(AgentRunStatus.Stopped, "已手动停止任务。");
        }
        catch (Exception ex)
        {
            result = new AgentRunResult(AgentRunStatus.Error, "执行任务时发生未预期错误：" + ex.Message);
        }

        _confirmationTcs?.TrySetCanceled();
        _confirmationTcs = null;
        PendingConfirmation = null;

        assistant.Content = result.FinalText;
        assistant.Status = result.Status switch
        {
            AgentRunStatus.Completed => MessageStatus.Done,
            AgentRunStatus.WaitingUser => MessageStatus.WaitingUser,
            AgentRunStatus.Error => MessageStatus.Error,
            AgentRunStatus.Stopped => MessageStatus.Stopped,
            AgentRunStatus.StepLimit => MessageStatus.Stopped,
            _ => MessageStatus.Done
        };
        if (_taskUsage != null && !_taskUsage.IsEmpty) assistant.Usage = _taskUsage.Clone();
        assistant.Timestamp = DateTimeOffset.Now;
        conv.UpdatedAt = DateTimeOffset.Now;
        SortConversations();
        SaveConversationsSafe();

        _engineControl = null;
        _taskUsage = null;
        _taskCts.Dispose();
        _taskCts = null;
        IsTaskActive = false;
        IsTaskPaused = false;
        TaskPhaseText = "";
        TaskStepText = "";
        ConversationChanged?.Invoke();
        TaskStateChanged?.Invoke();
        TaskEnded?.Invoke(result.Status);
        return true;
    }

    public void PauseTask()
    {
        if (!IsTaskActive || IsTaskPaused) return;
        _engineControl?.Pause();
        IsTaskPaused = true;
        TaskPhaseText = "已暂停";
        TaskStepText = "任务已暂停。可以输入补充指令并继续，或直接点击继续。";
        TaskStateChanged?.Invoke();
    }

    public void ResumeTask(string? instruction = null)
    {
        if (!IsTaskActive) return;
        var text = (instruction ?? "").Trim();
        _engineControl?.Resume(text);
        IsTaskPaused = false;
        TaskPhaseText = "正在继续任务";
        TaskStepText = text.Length > 0 ? "已收到补充指令，下一轮会优先按你的要求继续…" : "继续执行任务…";
        TaskStateChanged?.Invoke();
    }

    public void StopTask()
    {
        if (!IsTaskActive) return;
        TaskPhaseText = "正在停止";
        TaskStepText = "收到停止指令，正在结束当前任务…";
        TaskStateChanged?.Invoke();
        try
        {
            _taskCts?.Cancel();
            _engineControl?.Cancel();
            _confirmationTcs?.TrySetCanceled();
        }
        catch
        {
            // 忽略取消时的异常
        }
    }

    public void ResolveConfirmation(bool allow)
    {
        var tcs = _confirmationTcs;
        if (tcs == null) return;
        var foreground = _foregroundBeforeConfirm;
        _foregroundBeforeConfirm = IntPtr.Zero;
        if (allow && foreground != IntPtr.Zero)
        {
            // 悬浮条使用 WS_EX_NOACTIVATE 不抢焦点；这里再恢复一次此前的前台窗口作为兜底
            WindowInspector.TryRestoreForeground(foreground);
        }
        PendingConfirmation = null;
        TaskStateChanged?.Invoke();
        tcs.TrySetResult(allow);
    }

    private async Task<DesktopObservation> CaptureForTaskAsync(bool includeVision)
    {
        TaskPhaseText = "正在观察屏幕";
        TaskStateChanged?.Invoke();
        if (BeforeCaptureAsync != null)
        {
            try { await BeforeCaptureAsync(); } catch { }
        }
        try
        {
            var obs = await Task.Run(() => ObservationProvider.Capture(includeVision));
            TaskPhaseText = "等待模型决策";
            TaskStateChanged?.Invoke();
            return obs;
        }
        finally
        {
            if (AfterCaptureAsync != null)
            {
                try { await AfterCaptureAsync(); } catch { }
            }
        }
    }

    private async Task<bool> RequestConfirmationAsync(ConfirmationRequest request, CancellationToken ct)
    {
        var tcs = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        _confirmationTcs = tcs;
        _foregroundBeforeConfirm = WindowInspector.GetForegroundWindowHandle();
        PendingConfirmation = request;
        TaskPhaseText = "等待你的确认";
        TaskStepText = request.ActionSummary;
        TaskStateChanged?.Invoke();
        using var registration = ct.Register(() => tcs.TrySetCanceled(ct));
        try
        {
            return await tcs.Task;
        }
        finally
        {
            if (ReferenceEquals(_confirmationTcs, tcs))
            {
                _confirmationTcs = null;
                PendingConfirmation = null;
                TaskStateChanged?.Invoke();
            }
        }
    }

    private Task HandleVisionUnsupportedAsync()
    {
        try
        {
            var updated = Settings.WithActiveProfile(p => p with { VisionEnabled = false });
            _settingsStore.Save(updated);
            Settings = _settingsStore.Current;
            SettingsChanged?.Invoke();
            Toast("当前接口不支持图片输入，已自动关闭视觉模式并继续任务。");
        }
        catch (Exception ex)
        {
            Toast("自动关闭视觉模式失败：" + ex.Message);
        }
        return Task.CompletedTask;
    }

    // ---------- 对话模式、个人观察报告与任务复盘 ----------

    /// <summary>从一条已经结束的工作记录进入对话模式：新建（或复用）关联会话，生成一条本地开场白后由用户继续反馈。</summary>
    public bool StartChatAboutWork(string workConversationId, string? assistantMessageId = null)
    {
        if (IsAnyBusy)
        {
            Toast("任务或对话进行中，暂时不能发起复盘");
            return false;
        }
        var work = Conversations.FirstOrDefault(c => c.Id == workConversationId && c.Mode == AssistantMode.Work);
        if (work == null) return false;
        var messages = work.Messages ?? new List<ChatMessage>();
        var focusAssistant = messages.FirstOrDefault(m => m.Id == assistantMessageId && m.Role == MessageRole.Assistant && m.Status != MessageStatus.Running)
                             ?? messages.LastOrDefault(m => m.Role == MessageRole.Assistant && m.Status != MessageStatus.Running);
        var focusId = focusAssistant?.Id;
        var existingChat = Conversations.FirstOrDefault(c =>
            c.Mode == AssistantMode.Chat &&
            c.LinkedWorkConversationId == work.Id &&
            (focusId == null || c.LinkedWorkMessageId == focusId));
        if (existingChat != null)
        {
            ActivateModeAndConversation(AssistantMode.Chat, existingChat.Id);
            return true;
        }

        var now = DateTimeOffset.Now;
        var opening = ChatPromptBuilder.BuildWorkChatOpening(work, focusId);
        var title = "聊聊：" + ConversationStore.MakeTitle(string.IsNullOrWhiteSpace(work.Title) ? "刚才的任务" : work.Title);
        if (title.Length > 24) title = title[..24];
        var chat = new Conversation
        {
            Id = Guid.NewGuid().ToString("N"),
            Title = title,
            Mode = AssistantMode.Chat,
            LinkedWorkConversationId = work.Id,
            LinkedWorkMessageId = focusId,
            CreatedAt = now,
            UpdatedAt = now,
            Messages = new List<ChatMessage>
            {
                new()
                {
                    Role = MessageRole.Assistant,
                    Content = opening,
                    Status = MessageStatus.Done,
                    Timestamp = now,
                    Meta = "来自工作记录 · 可以直接反馈或追问"
                }
            }
        };
        Conversations.Insert(0, chat);
        ActivateModeAndConversation(AssistantMode.Chat, chat.Id, saveList: true);
        return true;
    }

    private void ActivateModeAndConversation(AssistantMode mode, string conversationId, bool saveList = false)
    {
        var target = Conversations.FirstOrDefault(c => c.Id == conversationId && c.Mode == mode);
        if (target == null) return;
        if (Settings.AssistantMode != mode)
        {
            try
            {
                _settingsStore.Save(Settings with { AssistantMode = mode });
                Settings = _settingsStore.Current;
                SettingsChanged?.Invoke();
            }
            catch (Exception ex)
            {
                Toast("切换对话模式失败：" + ex.Message);
            }
        }
        CurrentConversation = target;
        RememberActiveConversation(target);
        if (saveList) { SortConversations(); SaveConversationsSafe(); }
        ConversationChanged?.Invoke();
    }

    private bool TryPrepareChatAttachments(
        string text,
        IReadOnlyList<string> pending,
        IReadOnlyList<AssetItem> assetsSnapshot,
        out List<AttachmentRef> attachments,
        out List<AssetReference> refs,
        out List<LlmImage> images,
        out string error)
    {
        attachments = new List<AttachmentRef>();
        images = new List<LlmImage>();
        error = "";
        refs = ResolveAssetReferences(text, assetsSnapshot);
        if (pending.Count > ImageSupport.MaxImagesPerMessage)
        {
            error = $"每条消息最多附带 {ImageSupport.MaxImagesPerMessage} 张图片，请分次发送。";
            return false;
        }
        var usedSources = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var path in pending)
        {
            if (!TryCreateAttachment(path, "user", out var att, out var attError) || att == null)
            {
                error = $"添加图片「{Path.GetFileName(path)}」失败：{attError}";
                return false;
            }
            attachments.Add(att);
            try { usedSources.Add(Path.GetFullPath(path)); } catch { }
        }
        foreach (var assetRef in refs)
        {
            if (attachments.Count >= ImageSupport.MaxImagesPerMessage) break;
            var asset = assetsSnapshot.FirstOrDefault(a => string.Equals(a.Id, assetRef.Id, StringComparison.OrdinalIgnoreCase));
            if (asset is not { Kind: AssetKind.Image, HasImage: true }) continue;
            string full;
            try { full = Path.GetFullPath(asset.ImagePath); } catch { continue; }
            if (attachments.Any(a => string.Equals(a.LocalPath, full, StringComparison.OrdinalIgnoreCase))) continue;
            attachments.Add(new AttachmentRef
            {
                FileName = asset.Name.Trim() + ImageSupport.SafeExtension(full),
                LocalPath = full,
                MimeType = ImageSupport.MimeFor(full),
                Source = "asset"
            });
            usedSources.Add(full);
        }
        var remaining = ImageSupport.MaxImagesPerMessage - attachments.Count;
        if (remaining > 0)
        {
            var imageRefs = ImageReferenceResolver.ResolveFromText(text, DataDirectory, assetsSnapshot, null, remaining);
            var resolvedNames = new List<string>();
            foreach (var rr in imageRefs)
            {
                if (attachments.Count >= ImageSupport.MaxImagesPerMessage) break;
                string full;
                try { full = Path.GetFullPath(rr.SourcePath); } catch { continue; }
                if (usedSources.Contains(full) || attachments.Any(a => string.Equals(a.LocalPath, full, StringComparison.OrdinalIgnoreCase))) continue;
                if (TryCreateAttachment(full, "image_ref", out var att, out _) && att != null)
                {
                    att.FileName = rr.DisplayName;
                    attachments.Add(att);
                    usedSources.Add(full);
                    resolvedNames.Add(rr.DisplayName);
                }
            }
            if (resolvedNames.Count > 0) Toast($"已自动识别并附带图片：{string.Join("、", resolvedNames)}");
        }
        if (attachments.Count > 0 && !Settings.ActiveProfile.VisionEnabled)
        {
            error = "当前接口的视觉模式已关闭，无法发送图片。请先在「设置」中开启视觉模式，或切换到支持图片的模型后再试。";
            return false;
        }
        foreach (var att in attachments)
        {
            if (!ImageSupport.TryLoad(att.LocalPath, out var img, out var loadError) || img == null)
            {
                error = $"加载图片「{att.FileName}」失败：{loadError}";
                return false;
            }
            images.Add(new LlmImage { Base64 = img.Base64, MimeType = img.MimeType, Label = att.FileName });
        }
        return true;
    }

    /// <summary>在对话模式发送一条消息（可带图片或 @资源库）。返回 true 表示已开始生成，生成过程通过事件更新。</summary>
    public Task<bool> StartChatMessageAsync(string userInput, IReadOnlyList<string>? pendingImagePaths = null)
    {
        var text = (userInput ?? "").Trim();
        var pending = (pendingImagePaths ?? Array.Empty<string>())
            .Where(p => !string.IsNullOrWhiteSpace(p))
            .Select(p => p.Trim())
            .Distinct(StringComparer.OrdinalIgnoreCase)
            .ToList();
        if (text.Length == 0 && pending.Count == 0) return Task.FromResult(false);
        if (IsAnyBusy)
        {
            Toast("当前有任务或对话正在进行中，请先等待完成或点击停止。");
            return Task.FromResult(false);
        }
        if (Settings.AssistantMode != AssistantMode.Chat)
        {
            Toast("当前不是对话模式，请先切换到「对话模式」再聊天。");
            return Task.FromResult(false);
        }
        var blocked = ValidateCanStart();
        if (blocked != null)
        {
            Toast(blocked);
            return Task.FromResult(false);
        }
        if (pending.Count > ImageSupport.MaxImagesPerMessage)
        {
            Toast($"每条消息最多附带 {ImageSupport.MaxImagesPerMessage} 张图片，请分次发送。");
            return Task.FromResult(false);
        }

        var assetsSnapshot = Assets.ToList();
        if (!TryPrepareChatAttachments(text, pending, assetsSnapshot, out var attachments, out var refs, out var images, out var prepError))
        {
            Toast(prepError);
            return Task.FromResult(false);
        }

        var conv = CurrentConversation;
        if (conv.Mode != AssistantMode.Chat)
        {
            conv = CreateBlankConversation(AssistantMode.Chat);
            Conversations.Insert(0, conv);
            CurrentConversation = conv;
        }
        conv.Mode = AssistantMode.Chat;
        RememberActiveConversation(conv);
        var titleSeed = text.Length > 0 ? text : "图片对话";
        if (conv.Messages.Count == 0 || string.IsNullOrWhiteSpace(conv.Title) || conv.Title == "新对话" || conv.Title == "新任务")
        {
            if (conv.Messages.Count == 0) conv.Title = ConversationStore.MakeTitle(titleSeed);
        }
        var now = DateTimeOffset.Now;
        var userMessage = new ChatMessage
        {
            Id = Guid.NewGuid().ToString("N"),
            Role = MessageRole.User,
            Content = text,
            Status = MessageStatus.Done,
            Timestamp = now,
            Attachments = attachments,
            ReferencedAssets = refs
        };
        var assistant = new ChatMessage
        {
            Id = Guid.NewGuid().ToString("N"),
            Role = MessageRole.Assistant,
            Content = "",
            Status = MessageStatus.Running,
            Timestamp = now.AddMilliseconds(1)
        };
        conv.Messages.Add(userMessage);
        conv.Messages.Add(assistant);
        conv.UpdatedAt = now.AddMilliseconds(1);
        var currentUserContent = ChatPromptBuilder.BuildCurrentUserContent(text, assetsSnapshot, attachments, refs);
        var settingsSnapshot = Settings;
        BeginChatRun(conv, userMessage.Id, assistant, currentUserContent, images, reportMode: false, assetsSnapshot, settingsSnapshot, settingsSnapshot.SafeActiveSlot);
        return Task.FromResult(true);
    }

    /// <summary>生成《个人观察报告》：结合历史对话与工作记录，保存为一条可继续追问的对话会话。</summary>
    public Task<bool> StartReportGenerationAsync()
    {
        if (IsAnyBusy)
        {
            Toast("当前有任务或对话正在进行中，请稍候再生成报告。");
            return Task.FromResult(false);
        }
        var blocked = ValidateCanStart();
        if (blocked != null)
        {
            Toast(blocked);
            return Task.FromResult(false);
        }
        var stats = MemoryDigestBuilder.ComputeStats(Conversations);
        if (!stats.HasAnyRecord)
        {
            Toast("还没有可参考的记录：先和星控聊几句，或完成一次工作模式任务，再生成观察报告。");
            return Task.FromResult(false);
        }
        var now = DateTimeOffset.Now;
        var stamp = now.ToString("MM-dd HH:mm", System.Globalization.CultureInfo.InvariantCulture);
        var userMessage = new ChatMessage
        {
            Id = Guid.NewGuid().ToString("N"),
            Role = MessageRole.User,
            Content = ChatPromptBuilder.ReportRequestText,
            Status = MessageStatus.Done,
            Timestamp = now
        };
        var assistant = new ChatMessage
        {
            Id = Guid.NewGuid().ToString("N"),
            Role = MessageRole.Assistant,
            Content = "",
            Status = MessageStatus.Running,
            Timestamp = now.AddMilliseconds(1)
        };
        var conv = new Conversation
        {
            Id = Guid.NewGuid().ToString("N"),
            Title = "个人观察报告 · " + stamp,
            Mode = AssistantMode.Chat,
            CreatedAt = now,
            UpdatedAt = now.AddMilliseconds(1),
            Messages = new List<ChatMessage> { userMessage, assistant }
        };
        Conversations.Insert(0, conv);
        if (Settings.AssistantMode != AssistantMode.Chat)
        {
            try
            {
                _settingsStore.Save(Settings with { AssistantMode = AssistantMode.Chat });
                Settings = _settingsStore.Current;
                SettingsChanged?.Invoke();
            }
            catch (Exception ex)
            {
                Toast("切换对话模式失败：" + ex.Message);
            }
        }
        CurrentConversation = conv;
        RememberActiveConversation(conv);
        var assetsSnapshot = Assets.ToList();
        var settingsSnapshot = Settings;
        BeginChatRun(conv, userMessage.Id, assistant, ChatPromptBuilder.ReportRequestText,
            Array.Empty<LlmImage>(), reportMode: true, assetsSnapshot, settingsSnapshot, settingsSnapshot.SafeActiveSlot,
            statusText: $"正在整理 {stats.ChatConversations} 段对话和 {stats.WorkTasks} 次操控记录，撰写观察报告…");
        return Task.FromResult(true);
    }

    private void BeginChatRun(
        Conversation conversation,
        string userMessageId,
        ChatMessage assistant,
        string currentUserContent,
        IReadOnlyList<LlmImage> images,
        bool reportMode,
        IReadOnlyList<AssetItem> assetsSnapshot,
        AppSettings settingsSnapshot,
        int startSlot,
        string? statusText = null)
    {
        var apiMessages = ChatPromptBuilder.BuildMessages(
            conversation,
            Conversations.ToList(),
            assetsSnapshot,
            userMessageId,
            currentUserContent,
            images,
            reportMode);
        IsChatGenerating = true;
        ChatStatusText = statusText ?? (images.Count > 0 ? "正在看图并思考…" : "正在思考…");
        _chatCts?.Dispose();
        _chatCts = new CancellationTokenSource();
        var token = _chatCts.Token;
        SortConversations();
        SaveConversationsSafe();
        ChatStateChanged?.Invoke();
        ConversationChanged?.Invoke();
        CurrentChatTask = RunChatCompletionAsync(conversation, assistant, apiMessages, images.Count > 0, settingsSnapshot, startSlot, token);
    }

    private async Task RunChatCompletionAsync(
        Conversation conversation,
        ChatMessage assistant,
        List<LlmMessage> apiMessages,
        bool hasImages,
        AppSettings settingsSnapshot,
        int startSlot,
        CancellationToken token)
    {
        try
        {
            token.ThrowIfCancellationRequested();
            var call = await CompleteWithFailoverAsync(
                settingsSnapshot,
                startSlot,
                apiMessages,
                hasImages,
                slot =>
                {
                    ChatStatusText = "已切换接口，继续生成…";
                    ChatStateChanged?.Invoke();
                },
                token);
            token.ThrowIfCancellationRequested();
            var content = (call.Completion.Content ?? "").Trim();
            assistant.Content = content.Length > 0 ? content : "（模型返回了空内容，请稍后重试）";
            assistant.Status = MessageStatus.Done;
            assistant.Usage = new TaskUsage
            {
                PromptTokens = Math.Max(0, call.Completion.Usage.PromptTokens),
                CompletionTokens = Math.Max(0, call.Completion.Usage.CompletionTokens),
                TotalTokens = Math.Max(0, call.Completion.Usage.EffectiveTotal),
                ApiCalls = 1,
                ElapsedMs = Math.Max(0, call.Completion.LatencyMs),
                ProfileSlot = call.Slot >= 0 ? call.Slot : startSlot
            };
            Usage.Record(call.Slot >= 0 ? call.Slot : startSlot, call.Completion.Usage, call.Completion.LatencyMs);
        }
        catch (OperationCanceledException)
        {
            assistant.Content = "已停止生成。";
            assistant.Status = MessageStatus.Stopped;
        }
        catch (ApiException ex)
        {
            assistant.Content = ex.Message;
            assistant.Status = MessageStatus.Error;
        }
        catch (Exception ex)
        {
            assistant.Content = "生成回复时发生错误：" + ex.Message;
            assistant.Status = MessageStatus.Error;
        }
        finally
        {
            assistant.Timestamp = DateTimeOffset.Now;
            conversation.UpdatedAt = DateTimeOffset.Now;
            SortConversations();
            SaveConversationsSafe();
            IsChatGenerating = false;
            ChatStatusText = "";
            _chatCts?.Dispose();
            _chatCts = null;
            ConversationChanged?.Invoke();
            ChatStateChanged?.Invoke();
        }
    }

    public void StopChatGeneration()
    {
        if (!IsChatGenerating) return;
        ChatStatusText = "正在停止生成…";
        ChatStateChanged?.Invoke();
        try { _chatCts?.Cancel(); } catch { }
    }

    /// <summary>模型调用（含可重试错误的重试）在额度/限流类错误时按设置自动切换到下一套备用接口。</summary>
    private async Task<ModelCallResult> CompleteWithFailoverAsync(
        AppSettings settings,
        int startSlot,
        IReadOnlyList<LlmMessage> messages,
        bool hasImages,
        Action<int>? onSwitched,
        CancellationToken ct)
    {
        var profiles = settings.ApiProfiles ?? new List<ApiProfile>();
        var firstSlot = Math.Clamp(startSlot, 0, Math.Max(0, profiles.Count - 1));
        var tried = new HashSet<int>();
        var slot = firstSlot;
        ApiException? firstEligibleError = null;
        while (true)
        {
            tried.Add(slot);
            var profile = settings.Profile(slot);
            ApiException? slotError = null;
            for (var attempt = 0; ; attempt++)
            {
                try
                {
                    var completion = await Api.CompleteDetailedAsync(
                        profile,
                        messages,
                        settings.Temperature,
                        settings.RequestTimeoutSec,
                        ct);
                    if (slot != firstSlot) ApplyFailoverSwitch(slot, profile, onSwitched);
                    return new ModelCallResult(profile, completion, slot);
                }
                catch (OperationCanceledException)
                {
                    throw;
                }
                catch (ApiException ex) when (ex.Retryable && !ProfileFailover.IsEligible(ex) && attempt < 2)
                {
                    await Task.Delay(1200 * (attempt + 1), ct);
                }
                catch (ApiException ex)
                {
                    slotError = ex;
                    break;
                }
            }
            if (slotError == null) throw new InvalidOperationException("模型调用失败");
            if (firstEligibleError == null && ProfileFailover.IsEligible(slotError)) firstEligibleError = slotError;
            if (!settings.AutoFailover || !ProfileFailover.IsEligible(slotError)) throw slotError;
            int? next = null;
            for (var offset = 1; offset < profiles.Count; offset++)
            {
                var idx = ((slot + offset) % profiles.Count + profiles.Count) % profiles.Count;
                if (tried.Contains(idx)) continue;
                var candidate = profiles[idx];
                if (candidate == null || !candidate.IsConfigured) continue;
                if (hasImages && !candidate.VisionEnabled) continue;
                next = idx;
                break;
            }
            if (next == null) throw firstEligibleError ?? slotError;
            slot = next.Value;
        }
    }

    private void ApplyFailoverSwitch(int slot, ApiProfile profile, Action<int>? onSwitched)
    {
        void Apply()
        {
            try
            {
                _settingsStore.Save(Settings.SwitchToSlot(slot));
                Settings = _settingsStore.Current;
                SettingsChanged?.Invoke();
            }
            catch (Exception ex)
            {
                Toast("自动切换接口后保存设置失败：" + ex.Message);
            }
            onSwitched?.Invoke(slot);
        }
        if (_dispatcher.CheckAccess()) Apply();
        else _dispatcher.Invoke(Apply);
        Toast($"已自动切换到备用接口「{profile.DisplayName(slot)}」· {profile.Model} 继续。");
    }

    public void Toast(string message)
    {
        if (string.IsNullOrWhiteSpace(message)) return;
        if (_dispatcher.CheckAccess()) ToastRequested?.Invoke(message);
        else _dispatcher.BeginInvoke(() => ToastRequested?.Invoke(message));
    }
}