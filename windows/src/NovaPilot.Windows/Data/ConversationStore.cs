using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Serialization;
using NovaPilot.Core;

namespace NovaPilot.Data;

public sealed class ConversationStore
{
    /// <summary>每个模式（工作 / 对话）各保留最近 40 条会话，合计最多 80 条。</summary>
    public const int MaxConversations = 40;
    public const int MaxTotalConversations = MaxConversations * 2;

    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        WriteIndented = true,
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true,
        Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping,
        Converters = { new JsonStringEnumConverter() }
    };

    private readonly object _gate = new();
    public string DataDirectory { get; }
    public string FilePath => Path.Combine(DataDirectory, "conversations.json");
    public string? LastLoadWarning { get; private set; }

    public ConversationStore(string dataDirectory)
    {
        DataDirectory = Path.GetFullPath(dataDirectory);
        Directory.CreateDirectory(DataDirectory);
    }

    public List<Conversation> LoadAll()
    {
        lock (_gate)
        {
            LastLoadWarning = null;
            if (!File.Exists(FilePath)) return new List<Conversation>();
            try
            {
                var json = File.ReadAllText(FilePath, Encoding.UTF8);
                using var doc = JsonDocument.Parse(json);
                List<Conversation>? list;
                if (doc.RootElement.ValueKind == JsonValueKind.Array)
                {
                    list = JsonSerializer.Deserialize<List<Conversation>>(json, JsonOptions);
                }
                else
                {
                    list = doc.RootElement.TryGetProperty("conversations", out var arr)
                        ? JsonSerializer.Deserialize<List<Conversation>>(arr.GetRawText(), JsonOptions)
                        : new List<Conversation>();
                }
                return Normalize(list ?? new List<Conversation>());
            }
            catch (Exception ex) when (ex is JsonException or IOException or NotSupportedException or InvalidOperationException)
            {
                BackupCorrupt();
                LastLoadWarning = $"历史会话文件读取失败（{ex.Message}），已备份损坏文件并重新开始。";
                return new List<Conversation>();
            }
        }
    }

    public void SaveAll(IReadOnlyList<Conversation> conversations)
    {
        lock (_gate)
        {
            // 保存时做快照：不能对运行中的会话对象调用 Normalize，否则会把正在执行的 Running 消息误改成 Stopped
            var normalized = SnapshotForSave(conversations);
            var payload = new Dictionary<string, object?>
            {
                ["schemaVersion"] = 1,
                ["conversations"] = normalized
            };
            var json = JsonSerializer.Serialize(payload, JsonOptions);
            var dir = Path.GetDirectoryName(FilePath)!;
            Directory.CreateDirectory(dir);
            var temp = Path.Combine(dir, "." + Path.GetFileName(FilePath) + "." + Guid.NewGuid().ToString("N") + ".tmp");
            File.WriteAllText(temp, json, new UTF8Encoding(false));
            File.Move(temp, FilePath, overwrite: true);
        }
    }

    /// <summary>为写盘创建深拷贝快照：按模式各保留最近 40 条并补齐空标题，但不改动内存中的运行状态。</summary>
    private static List<Conversation> SnapshotForSave(IReadOnlyList<Conversation> conversations)
    {
        return TrimPerMode(conversations.Where(c => c != null).OrderByDescending(c => c.UpdatedAt))
            .Select(c => new Conversation
            {
                Id = c.Id,
                Title = string.IsNullOrWhiteSpace(c.Title) ? "新对话" : c.Title,
                Mode = c.Mode,
                LinkedWorkConversationId = string.IsNullOrWhiteSpace(c.LinkedWorkConversationId) ? null : c.LinkedWorkConversationId,
                LinkedWorkMessageId = string.IsNullOrWhiteSpace(c.LinkedWorkMessageId) ? null : c.LinkedWorkMessageId,
                CreatedAt = c.CreatedAt,
                UpdatedAt = c.UpdatedAt,
                Messages = (c.Messages ?? new List<ChatMessage>()).Select(m => new ChatMessage
                {
                    Id = m.Id,
                    Role = m.Role,
                    Content = m.Content,
                    Status = m.Status,
                    Timestamp = m.Timestamp,
                    Meta = m.Meta,
                    Usage = m.Usage?.Clone(),
                    Steps = (m.Steps ?? new List<AgentStep>()).Select(s => new AgentStep
                    {
                        Index = s.Index,
                        Thought = s.Thought,
                        ActionType = s.ActionType,
                        ActionSummary = s.ActionSummary,
                        Result = s.Result,
                        Success = s.Success,
                        Risky = s.Risky,
                        Timestamp = s.Timestamp
                    }).ToList(),
                    Attachments = (m.Attachments ?? new List<AttachmentRef>()).Where(a => a != null).Select(a => new AttachmentRef
                    {
                        FileName = a.FileName,
                        LocalPath = a.LocalPath,
                        MimeType = a.MimeType,
                        Source = a.Source
                    }).ToList(),
                    ReferencedAssets = (m.ReferencedAssets ?? new List<AssetReference>()).Where(r => r != null).Select(r => new AssetReference
                    {
                        Id = r.Id,
                        Name = r.Name
                    }).ToList()
                }).ToList()
            })
            .ToList();
    }

    /// <summary>清洗数据：修复上次异常中断时残留的 Running 状态、旧版会话视为工作模式，并按模式各保留最近 40 条。</summary>
    public static List<Conversation> Normalize(List<Conversation> source)
    {
        var result = new List<Conversation>();
        foreach (var conv in source.Where(c => c != null))
        {
            conv.Messages ??= new List<ChatMessage>();
            foreach (var msg in conv.Messages)
            {
                msg.Steps ??= new List<AgentStep>();
                msg.Attachments ??= new List<AttachmentRef>();
                msg.ReferencedAssets ??= new List<AssetReference>();
                if (msg.Status == MessageStatus.Running)
                {
                    msg.Status = MessageStatus.Stopped;
                    if (string.IsNullOrWhiteSpace(msg.Content))
                    {
                        msg.Content = "（上次任务运行中意外中断，已自动标记为已停止）";
                    }
                }
            }
            if (string.IsNullOrWhiteSpace(conv.Title)) conv.Title = "新对话";
            if (!Enum.IsDefined(typeof(AssistantMode), conv.Mode)) conv.Mode = AssistantMode.Work;
            if (string.IsNullOrWhiteSpace(conv.LinkedWorkConversationId)) conv.LinkedWorkConversationId = null;
            if (string.IsNullOrWhiteSpace(conv.LinkedWorkMessageId)) conv.LinkedWorkMessageId = null;
            result.Add(conv);
        }
        return TrimPerMode(result.OrderByDescending(c => c.UpdatedAt)).ToList();
    }

    /// <summary>输入需已按 UpdatedAt 倒序；每个模式各保留最近 40 条，再按更新时间排序返回。</summary>
    private static IEnumerable<Conversation> TrimPerMode(IEnumerable<Conversation> sortedDesc)
    {
        var work = 0;
        var chat = 0;
        var kept = new List<Conversation>();
        foreach (var conv in sortedDesc)
        {
            if (conv.Mode == AssistantMode.Chat)
            {
                if (chat >= MaxConversations) continue;
                chat++;
            }
            else
            {
                if (work >= MaxConversations) continue;
                work++;
            }
            kept.Add(conv);
        }
        return kept.OrderByDescending(c => c.UpdatedAt);
    }

    public static string MakeTitle(string firstUserMessage)
    {
        var text = (firstUserMessage ?? "").Replace("\r", " ").Replace("\n", " ").Trim();
        if (text.Length == 0) return "新对话";
        return text.Length <= 18 ? text : text[..18] + "…";
    }

    private void BackupCorrupt()
    {
        try
        {
            if (!File.Exists(FilePath)) return;
            var backup = FilePath + ".corrupt-" + DateTime.Now.ToString("yyyyMMdd-HHmmss");
            File.Copy(FilePath, backup, overwrite: true);
        }
        catch
        {
            // 备份失败不影响启动
        }
    }
}