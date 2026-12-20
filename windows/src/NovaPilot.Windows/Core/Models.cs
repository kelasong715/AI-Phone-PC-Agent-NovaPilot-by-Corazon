using System.Text.Json.Serialization;

namespace NovaPilot.Core;

/// <summary>当前工作台模式：对话模式只聊天与总结，工作模式才允许操控电脑。</summary>
public enum AssistantMode
{
    Chat,
    Work
}

public static class AssistantModeExtensions
{
    public static string Label(this AssistantMode mode) => mode == AssistantMode.Chat ? "对话模式" : "工作模式";
    public static string ShortLabel(this AssistantMode mode) => mode == AssistantMode.Chat ? "对话" : "工作";
    public static string Description(this AssistantMode mode) =>
        mode == AssistantMode.Chat
            ? "聊天、反馈与个人观察总结，不会操控电脑"
            : "操控电脑完成任务，同时记录过程供对话复盘";
}

public enum ConfirmMode
{
    Smart,
    Auto,
    Strict
}

public static class ConfirmModeExtensions
{
    public static string Label(this ConfirmMode mode) => mode switch
    {
        ConfirmMode.Smart => "智能确认",
        ConfirmMode.Auto => "全自动",
        ConfirmMode.Strict => "逐步确认",
        _ => "智能确认"
    };

    public static string Summary(this ConfirmMode mode) => mode switch
    {
        ConfirmMode.Smart => "自动执行普通操作；支付、删除、发送、输入密码等敏感步骤会先请你确认。",
        ConfirmMode.Auto => "所有步骤自动执行，只保留悬浮控制条和 F9 全局热键的停止按钮。",
        ConfirmMode.Strict => "每个操作执行前都需要你点击「允许一次」，适合第一次使用或高风险任务。",
        _ => ""
    };
}

public sealed record ProviderPreset(
    string Id,
    string Name,
    string BaseUrl,
    IReadOnlyList<string> DefaultModels,
    string KeyHint
);

public static class ProviderPresets
{
    public const string CustomId = "custom";
    public const string DeepSeekId = "deepseek";
    public const string DeepSeekBaseUrl = "https://api.deepseek.com/v1";
    public const string DeepSeekDefaultModel = "deepseek-flash";
    public const string DeepSeekProModel = "deepseek-v4-pro";

    public static readonly IReadOnlyList<ProviderPreset> All = new List<ProviderPreset>
    {
        new(
            DeepSeekId,
            "DeepSeek 官方",
            DeepSeekBaseUrl,
            new[] { DeepSeekDefaultModel, DeepSeekProModel },
            "填写 DeepSeek 开放平台官方 API Key（sk-...）"
        ),
        new(
            "openai",
            "OpenAI",
            "https://api.openai.com/v1",
            new[] { "gpt-4o", "gpt-4.1", "gpt-4o-mini" },
            "sk-..."
        ),
        new(
            "qwen",
            "通义千问",
            "https://dashscope.aliyuncs.com/compatible-mode/v1",
            new[] { "qwen-vl-max", "qwen-plus", "qwen-turbo" },
            "sk-..."
        ),
        new(
            "zhipu",
            "智谱 GLM",
            "https://open.bigmodel.cn/api/paas/v4",
            new[] { "glm-4v-plus", "glm-4-plus", "glm-4-flash" },
            "填写智谱开放平台的 API Key"
        ),
        new(
            "siliconflow",
            "硅基流动",
            "https://api.siliconflow.cn/v1",
            new[]
            {
                "Qwen/Qwen2.5-VL-72B-Instruct",
                "Qwen/Qwen2.5-72B-Instruct",
                "deepseek-ai/DeepSeek-V3"
            },
            "sk-..."
        ),
        new(
            "moonshot",
            "Kimi / 月之暗面",
            "https://api.moonshot.cn/v1",
            new[] { "kimi-latest", "moonshot-v1-8k" },
            "sk-..."
        ),
        new(
            "openrouter",
            "OpenRouter",
            "https://openrouter.ai/api/v1",
            new[]
            {
                "openai/gpt-4o",
                "google/gemini-2.0-flash-001",
                "anthropic/claude-3.5-sonnet"
            },
            "sk-or-v1-..."
        ),
        new(
            CustomId,
            "自定义",
            "",
            Array.Empty<string>(),
            "填写任意 OpenAI 兼容服务的 API Key"
        )
    };

    public static ProviderPreset ById(string? id) =>
        All.FirstOrDefault(p => string.Equals(p.Id, id, StringComparison.Ordinal)) ?? All[0];

    public static bool IsCustom(string? id) => string.Equals(id, CustomId, StringComparison.Ordinal);
}

public sealed record ApiProfile
{
    public const int MaxRemarkLength = 24;

    public string ProviderId { get; init; } = ProviderPresets.DeepSeekId;
    public string BaseUrl { get; init; } = ProviderPresets.DeepSeekBaseUrl;
    public string ApiKey { get; init; } = "";
    public string Model { get; init; } = ProviderPresets.DeepSeekDefaultModel;
    public bool VisionEnabled { get; init; } = true;
    /// <summary>用户自定义备注名称；留空时界面显示「接口 N」，不预置任何固定标签。</summary>
    public string Remark { get; init; } = "";
    /// <summary>可选：输入每百万 Token 的单价（人民币元），仅用于本地估算费用，不影响请求。</summary>
    public double InputPricePerMillion { get; init; } = 0;
    /// <summary>可选：输出每百万 Token 的单价（人民币元）。</summary>
    public double OutputPricePerMillion { get; init; } = 0;

    [JsonIgnore]
    public bool HasPricing => InputPricePerMillion > 0 || OutputPricePerMillion > 0;

    [JsonIgnore]
    public string Endpoint => UrlNormalizer.ChatEndpoint(BaseUrl);

    [JsonIgnore]
    public bool IsConfigured =>
        !string.IsNullOrWhiteSpace(ApiKey) &&
        !string.IsNullOrWhiteSpace(Model) &&
        !string.IsNullOrWhiteSpace(UrlNormalizer.NormalizeBase(BaseUrl));

    public string DisplayName(int index) =>
        string.IsNullOrWhiteSpace(Remark) ? $"接口 {index + 1}" : Remark.Trim();

    public ApiProfile Sanitized()
    {
        var providerId = ProviderPresets.All.Any(p => p.Id == ProviderId)
            ? ProviderId
            : ProviderPresets.CustomId;
        var remark = (Remark ?? "").Trim();
        if (remark.Length > MaxRemarkLength) remark = remark[..MaxRemarkLength];
        return this with
        {
            ProviderId = providerId,
            BaseUrl = (BaseUrl ?? "").Trim(),
            ApiKey = (ApiKey ?? "").Trim(),
            Model = (Model ?? "").Trim(),
            Remark = remark,
            InputPricePerMillion = double.IsFinite(InputPricePerMillion) ? Math.Clamp(InputPricePerMillion, 0, 100000) : 0,
            OutputPricePerMillion = double.IsFinite(OutputPricePerMillion) ? Math.Clamp(OutputPricePerMillion, 0, 100000) : 0
        };
    }

    public static ApiProfile BlankCustom() => new()
    {
        ProviderId = ProviderPresets.CustomId,
        BaseUrl = "",
        ApiKey = "",
        Model = "",
        VisionEnabled = true,
        Remark = ""
    };

    public static ApiProfile DefaultDeepSeek() => new();
}

public sealed record AppSettings
{
    public const int MaxProfiles = 6;
    public const int UnlimitedSteps = 0;
    public const int MinStepsLimit = 5;
    public const int MaxStepsLimit = 60;
    public const int DefaultLimitedSteps = 60;

    /// <summary>当前工作台模式：默认工作模式，对话模式不会操控电脑。</summary>
    public AssistantMode AssistantMode { get; init; } = AssistantMode.Work;
    public List<ApiProfile> ApiProfiles { get; init; } = new() { new ApiProfile() };
    public int ActiveSlot { get; init; } = 0;
    /// <summary>额度/限流类错误（HTTP 401/402/403/429）时是否自动切换到下一套可用接口。</summary>
    public bool AutoFailover { get; init; } = false;
    public ConfirmMode ConfirmMode { get; init; } = ConfirmMode.Smart;
    /// <summary>0 表示无上限：任务持续执行直到完成、向用户提问或手动停止。</summary>
    public int MaxSteps { get; init; } = UnlimitedSteps;
    public int StepDelayMs { get; init; } = 500;
    public int RequestTimeoutSec { get; init; } = 90;
    public double Temperature { get; init; } = 0.2;
    public bool AutoMinimize { get; init; } = true;

    [JsonIgnore]
    public int SafeActiveSlot
    {
        get
        {
            var list = ApiProfiles ?? new List<ApiProfile>();
            return Math.Clamp(ActiveSlot, 0, Math.Max(0, list.Count - 1));
        }
    }

    [JsonIgnore]
    public ApiProfile ActiveProfile => Profile(SafeActiveSlot);

    public ApiProfile Profile(int slot)
    {
        var list = ApiProfiles;
        if (list == null || slot < 0 || slot >= list.Count) return ApiProfile.BlankCustom();
        return list[slot];
    }

    public int SlotIndex(int slot) => Math.Clamp(slot, 0, Math.Max(0, (ApiProfiles?.Count ?? 1) - 1));

    public AppSettings WithSlot(int slot, ApiProfile profile)
    {
        var list = ApiProfiles;
        if (list == null || slot < 0 || slot >= list.Count) return this;
        var updated = new List<ApiProfile>(list);
        updated[slot] = profile.Sanitized();
        return (this with { ApiProfiles = updated }).Sanitized();
    }

    public AppSettings WithActiveProfile(Func<ApiProfile, ApiProfile> transform) =>
        WithSlot(SafeActiveSlot, transform(ActiveProfile));

    public AppSettings AddProfile(ApiProfile? profile = null)
    {
        var list = ApiProfiles ?? new List<ApiProfile>();
        if (list.Count >= MaxProfiles) return this;
        var next = new List<ApiProfile>(list) { (profile ?? ApiProfile.BlankCustom()).Sanitized() };
        return (this with { ApiProfiles = next }).Sanitized();
    }

    public AppSettings RemoveProfile(int slot)
    {
        var list = ApiProfiles ?? new List<ApiProfile>();
        if (list.Count <= 1 || slot < 0 || slot >= list.Count) return this;
        var current = SafeActiveSlot;
        int newActive = slot < current
            ? current - 1
            : slot == current
                ? Math.Min(current, list.Count - 2)
                : current;
        var remaining = list.Where((_, index) => index != slot).ToList();
        return (this with { ApiProfiles = remaining, ActiveSlot = newActive }).Sanitized();
    }

    public AppSettings SwitchToSlot(int slot)
    {
        var list = ApiProfiles ?? new List<ApiProfile>();
        if (slot < 0 || slot >= list.Count) return (this with { ActiveSlot = SafeActiveSlot }).Sanitized();
        return (this with { ActiveSlot = slot }).Sanitized();
    }

    public AppSettings Sanitized()
    {
        var source = ApiProfiles ?? new List<ApiProfile>();
        var cleaned = source.Take(MaxProfiles).Select(p => (p ?? ApiProfile.BlankCustom()).Sanitized()).ToList();
        if (cleaned.Count == 0) cleaned.Add(new ApiProfile());
        int maxSteps = MaxSteps <= UnlimitedSteps
            ? UnlimitedSteps
            : Math.Clamp(MaxSteps, MinStepsLimit, MaxStepsLimit);
        return this with
        {
            ApiProfiles = cleaned,
            ActiveSlot = Math.Clamp(ActiveSlot, 0, cleaned.Count - 1),
            MaxSteps = maxSteps,
            StepDelayMs = Math.Clamp(StepDelayMs, 0, 3000),
            RequestTimeoutSec = Math.Clamp(RequestTimeoutSec, 15, 300),
            Temperature = Math.Clamp(Temperature, 0.0, 1.0)
        };
    }
}

// ---------- 会话消息模型 ----------

public enum MessageRole
{
    User,
    Assistant
}

public enum MessageStatus
{
    Done,
    Running,
    Stopped,
    Error,
    WaitingUser
}

public sealed class LlmImage
{
    public string Base64 { get; init; } = "";
    public string MimeType { get; init; } = "image/jpeg";
    public string Label { get; init; } = "";
}

public sealed class LlmMessage
{
    public string Role { get; init; } = "user";
    public string Text { get; init; } = "";
    /// <summary>兼容旧逻辑的截图字段（JPEG）。附加图片请放入 Images。</summary>
    public string? ImageBase64 { get; init; }
    /// <summary>随消息一起发送的图片（用户附图、图片资源等）。</summary>
    public List<LlmImage> Images { get; init; } = new();
}

public sealed class AttachmentRef
{
    public string FileName { get; set; } = "";
    public string LocalPath { get; set; } = "";
    public string MimeType { get; set; } = "image/png";
    /// <summary>来源：user=用户附图，image_ref=文字中的图片名，asset=资源库图片。</summary>
    public string Source { get; set; } = "user";

    [JsonIgnore]
    public bool Exists => !string.IsNullOrWhiteSpace(LocalPath) && File.Exists(LocalPath);
}

public sealed class AssetReference
{
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
}

public enum AssetKind
{
    Text,
    Image
}

public sealed class AssetItem
{
    public const int MaxNameLength = 40;
    public const int MaxCategoryLength = 20;
    public const int MaxContentLength = 20000;

    public string Id { get; set; } = Guid.NewGuid().ToString("N");
    public string Name { get; set; } = "";
    public string Category { get; set; } = "";
    public AssetKind Kind { get; set; } = AssetKind.Text;
    /// <summary>文本资源正文；图片资源为补充说明/备注（可为空）。</summary>
    public string Content { get; set; } = "";
    /// <summary>图片资源在数据目录 assets 下的本地文件路径。</summary>
    public string ImagePath { get; set; } = "";
    public DateTimeOffset CreatedAt { get; set; } = DateTimeOffset.Now;
    public DateTimeOffset UpdatedAt { get; set; } = DateTimeOffset.Now;

    [JsonIgnore]
    public bool HasImage => Kind == AssetKind.Image && !string.IsNullOrWhiteSpace(ImagePath) && File.Exists(ImagePath);

    [JsonIgnore]
    public string KindLabel => Kind == AssetKind.Image ? "图片" : "文本";

    [JsonIgnore]
    public string DisplayMeta
    {
        get
        {
            var parts = new List<string> { KindLabel };
            if (!string.IsNullOrWhiteSpace(Category)) parts.Add(Category.Trim());
            return string.Join(" · ", parts);
        }
    }

    public string Preview(int max = 80)
    {
        var text = (Content ?? "").Replace("\r", " ").Replace("\n", " ").Trim();
        if (text.Length == 0) text = Kind == AssetKind.Image ? "（图片资源）" : "（空）";
        return text.Length <= max ? text : text[..max] + "…";
    }

    public AssetItem Sanitized()
    {
        var name = (Name ?? "").Trim();
        if (name.Length == 0) name = "未命名资源";
        if (name.Length > MaxNameLength) name = name[..MaxNameLength];
        var category = (Category ?? "").Trim();
        if (category.Length > MaxCategoryLength) category = category[..MaxCategoryLength];
        var content = Content ?? "";
        if (content.Length > MaxContentLength) content = content[..MaxContentLength];
        if (string.IsNullOrWhiteSpace(Id)) Id = Guid.NewGuid().ToString("N");
        return new AssetItem
        {
            Id = Id.Trim(),
            Name = name,
            Category = category,
            Kind = Kind,
            Content = content,
            ImagePath = (ImagePath ?? "").Trim(),
            CreatedAt = CreatedAt == default ? DateTimeOffset.Now : CreatedAt,
            UpdatedAt = UpdatedAt == default ? DateTimeOffset.Now : UpdatedAt
        };
    }
}

public sealed class AgentStep
{
    public int Index { get; set; }
    public string Thought { get; set; } = "";
    public string ActionType { get; set; } = "";
    public string ActionSummary { get; set; } = "";
    public string Result { get; set; } = "";
    public bool Success { get; set; }
    public bool Risky { get; set; }
    public DateTimeOffset Timestamp { get; set; } = DateTimeOffset.Now;
}

public sealed class ChatMessage
{
    public string Id { get; set; } = Guid.NewGuid().ToString("N");
    public MessageRole Role { get; set; } = MessageRole.Assistant;
    public string Content { get; set; } = "";
    public MessageStatus Status { get; set; } = MessageStatus.Done;
    public List<AgentStep> Steps { get; set; } = new();
    public List<AttachmentRef> Attachments { get; set; } = new();
    public List<AssetReference> ReferencedAssets { get; set; } = new();
    public DateTimeOffset Timestamp { get; set; } = DateTimeOffset.Now;
    /// <summary>本轮模型的 Token 用量与耗时（服务端未返回 usage 时可能为零）。</summary>
    public TaskUsage? Usage { get; set; }
    /// <summary>附加备注（例如「来自工作记录」）。</summary>
    public string? Meta { get; set; }
}

public sealed class Conversation
{
    public string Id { get; set; } = Guid.NewGuid().ToString("N");
    public string Title { get; set; } = "新对话";
    /// <summary>会话归属：旧版会话没有该字段，读取时一律视为工作模式。</summary>
    public AssistantMode Mode { get; set; } = AssistantMode.Work;
    /// <summary>对话模式会话可关联一条工作记录，方便围绕刚完成的任务继续反馈和追问。</summary>
    public string? LinkedWorkConversationId { get; set; }
    public string? LinkedWorkMessageId { get; set; }
    public DateTimeOffset CreatedAt { get; set; } = DateTimeOffset.Now;
    public DateTimeOffset UpdatedAt { get; set; } = DateTimeOffset.Now;
    public List<ChatMessage> Messages { get; set; } = new();
}

public sealed class TokenUsage
{
    public long PromptTokens { get; init; }
    public long CompletionTokens { get; init; }
    public long TotalTokens { get; init; }

    [JsonIgnore]
    public long EffectiveTotal => TotalTokens > 0 ? TotalTokens : PromptTokens + CompletionTokens;

    [JsonIgnore]
    public bool IsEmpty => PromptTokens <= 0 && CompletionTokens <= 0 && EffectiveTotal <= 0;
}

public sealed class TaskUsage
{
    public long PromptTokens { get; set; }
    public long CompletionTokens { get; set; }
    public long TotalTokens { get; set; }
    public int ApiCalls { get; set; }
    public long ElapsedMs { get; set; }
    /// <summary>最后一次调用使用的接口槽位（用于按对应单价估算费用；-1 表示未知）。</summary>
    public int ProfileSlot { get; set; } = -1;

    [JsonIgnore]
    public bool IsEmpty => ApiCalls <= 0 && TotalTokens <= 0 && PromptTokens <= 0 && CompletionTokens <= 0;

    public void Add(TokenUsage usage, long latencyMs)
    {
        PromptTokens += Math.Max(0, usage.PromptTokens);
        CompletionTokens += Math.Max(0, usage.CompletionTokens);
        TotalTokens += Math.Max(0, usage.EffectiveTotal);
        ApiCalls += 1;
        ElapsedMs += Math.Max(0, latencyMs);
    }

    public TaskUsage Clone() => new()
    {
        PromptTokens = PromptTokens,
        CompletionTokens = CompletionTokens,
        TotalTokens = TotalTokens,
        ApiCalls = ApiCalls,
        ElapsedMs = ElapsedMs,
        ProfileSlot = ProfileSlot
    };

    public static double CostYuan(long promptTokens, long completionTokens, double inputPricePerMillion, double outputPricePerMillion)
    {
        var cost = (Math.Max(0, promptTokens) * Math.Max(0, inputPricePerMillion)
                    + Math.Max(0, completionTokens) * Math.Max(0, outputPricePerMillion)) / 1_000_000.0;
        return double.IsFinite(cost) ? cost : 0;
    }

    public double CostYuan(ApiProfile? profile)
    {
        if (profile == null) return 0;
        return CostYuan(PromptTokens, CompletionTokens, profile.InputPricePerMillion, profile.OutputPricePerMillion);
    }
}

public static class AppVersion
{
    public const string Name = "星控 Nova";
    public const string Edition = "Windows 桌面版";
    public const string Version = "1.7.0";
}