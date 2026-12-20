using System.Globalization;
using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Serialization;
using NovaPilot.Core;

namespace NovaPilot.Data;

/// <summary>单个接口槽位的累计 Token 用量（全部时间 + 当天）。</summary>
public sealed class UsageStats
{
    public int Slot { get; set; }
    public int Requests { get; set; }
    public long PromptTokens { get; set; }
    public long CompletionTokens { get; set; }
    public long ElapsedMs { get; set; }
    public string TodayDate { get; set; } = "";
    public int TodayRequests { get; set; }
    public long TodayPromptTokens { get; set; }
    public long TodayCompletionTokens { get; set; }
    public long TodayElapsedMs { get; set; }

    [JsonIgnore]
    public long TotalTokens => PromptTokens + CompletionTokens;

    [JsonIgnore]
    public long TodayTotalTokens => TodayPromptTokens + TodayCompletionTokens;

    public double EstimatedCost(ApiProfile? profile) => profile == null
        ? 0
        : TaskUsage.CostYuan(PromptTokens, CompletionTokens, profile.InputPricePerMillion, profile.OutputPricePerMillion);

    public double TodayEstimatedCost(ApiProfile? profile) => profile == null
        ? 0
        : TaskUsage.CostYuan(TodayPromptTokens, TodayCompletionTokens, profile.InputPricePerMillion, profile.OutputPricePerMillion);

    public UsageStats Clone() => new()
    {
        Slot = Slot,
        Requests = Requests,
        PromptTokens = PromptTokens,
        CompletionTokens = CompletionTokens,
        ElapsedMs = ElapsedMs,
        TodayDate = TodayDate,
        TodayRequests = TodayRequests,
        TodayPromptTokens = TodayPromptTokens,
        TodayCompletionTokens = TodayCompletionTokens,
        TodayElapsedMs = TodayElapsedMs
    };
}

/// <summary>
/// 按接口槽位持久化模型调用统计（usage_stats.json）。
/// 只保存 Token 数与调用次数，不保存任何对话内容或 Key。
/// </summary>
public sealed class UsageStore
{
    public const string FileName = "usage_stats.json";

    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        WriteIndented = true,
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true,
        Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping,
        DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull
    };

    private readonly object _gate = new();
    private readonly Func<DateTimeOffset> _clock;
    private Dictionary<int, UsageStats> _stats;

    public string FilePath { get; }
    public string? LastLoadWarning { get; private set; }

    public UsageStore(string dataDirectory, Func<DateTimeOffset>? clock = null)
    {
        FilePath = Path.Combine(Path.GetFullPath(dataDirectory), FileName);
        _clock = clock ?? (() => DateTimeOffset.Now);
        _stats = LoadFromDisk();
    }

    public static string DayKey(DateTimeOffset now) => now.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);

    /// <summary>记录一次模型请求（没有 usage 字段时 Token 为零，仍计入请求次数与耗时）。</summary>
    public void Record(int slot, TokenUsage? usage, long latencyMs)
    {
        if (slot < 0 || slot >= 32) return;
        usage ??= new TokenUsage();
        lock (_gate)
        {
            var today = DayKey(_clock());
            var map = NormalizeMap(_stats, today);
            if (!map.TryGetValue(slot, out var old)) old = new UsageStats { Slot = slot };
            var sameDay = old.TodayDate == today;
            var prompt = Math.Max(0, usage.PromptTokens);
            var completion = Math.Max(0, usage.CompletionTokens);
            var elapsed = Math.Max(0, latencyMs);
            map[slot] = new UsageStats
            {
                Slot = slot,
                Requests = old.Requests + 1,
                PromptTokens = old.PromptTokens + prompt,
                CompletionTokens = old.CompletionTokens + completion,
                ElapsedMs = old.ElapsedMs + elapsed,
                TodayDate = today,
                TodayRequests = (sameDay ? old.TodayRequests : 0) + 1,
                TodayPromptTokens = (sameDay ? old.TodayPromptTokens : 0) + prompt,
                TodayCompletionTokens = (sameDay ? old.TodayCompletionTokens : 0) + completion,
                TodayElapsedMs = (sameDay ? old.TodayElapsedMs : 0) + elapsed
            };
            _stats = map;
            Persist(map, today);
        }
    }

    public void Reset(int slot)
    {
        lock (_gate)
        {
            var today = DayKey(_clock());
            var map = NormalizeMap(_stats, today);
            if (!map.Remove(slot)) return;
            _stats = map;
            Persist(map, today);
        }
    }

    public void ResetAll()
    {
        lock (_gate)
        {
            var today = DayKey(_clock());
            _stats = new Dictionary<int, UsageStats>();
            Persist(_stats, today);
        }
    }

    /// <summary>读取时把跨天的当日统计归零，避免界面显示昨天数据。</summary>
    public Dictionary<int, UsageStats> Normalized()
    {
        lock (_gate)
        {
            return NormalizeMap(_stats, DayKey(_clock()))
                .ToDictionary(kv => kv.Key, kv => kv.Value.Clone());
        }
    }

    public UsageStats Get(int slot) =>
        Normalized().TryGetValue(slot, out var item) ? item : new UsageStats { Slot = slot };

    private static Dictionary<int, UsageStats> NormalizeMap(Dictionary<int, UsageStats> source, string today)
    {
        var map = new Dictionary<int, UsageStats>();
        foreach (var (slot, raw) in source)
        {
            if (slot < 0 || slot >= 32) continue;
            var item = raw.Clone();
            item.Slot = slot;
            if (item.TodayDate != today)
            {
                item.TodayDate = today;
                item.TodayRequests = 0;
                item.TodayPromptTokens = 0;
                item.TodayCompletionTokens = 0;
                item.TodayElapsedMs = 0;
            }
            map[slot] = item;
        }
        return map;
    }

    private Dictionary<int, UsageStats> LoadFromDisk()
    {
        LastLoadWarning = null;
        if (!File.Exists(FilePath)) return new Dictionary<int, UsageStats>();
        try
        {
            var json = File.ReadAllText(FilePath, Encoding.UTF8);
            var dto = JsonSerializer.Deserialize<UsageFileDto>(json, JsonOptions);
            var map = new Dictionary<int, UsageStats>();
            foreach (var item in dto?.Slots ?? new List<UsageStats>())
            {
                if (item == null || item.Slot < 0 || item.Slot >= 32) continue;
                map[item.Slot] = Sanitize(item);
            }
            return NormalizeMap(map, DayKey(_clock()));
        }
        catch (Exception ex) when (ex is JsonException or IOException or NotSupportedException)
        {
            LastLoadWarning = $"用量统计文件读取失败（{ex.Message}），已重新开始统计（不影响会话与设置）。";
            try
            {
                if (File.Exists(FilePath))
                    File.Copy(FilePath, FilePath + ".corrupt-" + DateTime.Now.ToString("yyyyMMdd-HHmmss"), overwrite: true);
            }
            catch { }
            return new Dictionary<int, UsageStats>();
        }
    }

    private static UsageStats Sanitize(UsageStats item) => new()
    {
        Slot = item.Slot,
        Requests = Math.Max(0, item.Requests),
        PromptTokens = Math.Max(0, item.PromptTokens),
        CompletionTokens = Math.Max(0, item.CompletionTokens),
        ElapsedMs = Math.Max(0, item.ElapsedMs),
        TodayDate = item.TodayDate ?? "",
        TodayRequests = Math.Max(0, item.TodayRequests),
        TodayPromptTokens = Math.Max(0, item.TodayPromptTokens),
        TodayCompletionTokens = Math.Max(0, item.TodayCompletionTokens),
        TodayElapsedMs = Math.Max(0, item.TodayElapsedMs)
    };

    private void Persist(Dictionary<int, UsageStats> map, string today)
    {
        try
        {
            var normalized = NormalizeMap(map, today);
            var dto = new UsageFileDto
            {
                Version = 1,
                Day = today,
                Slots = normalized.Values.OrderBy(s => s.Slot).ToList()
            };
            var json = JsonSerializer.Serialize(dto, JsonOptions);
            var dir = Path.GetDirectoryName(FilePath)!;
            Directory.CreateDirectory(dir);
            var temp = Path.Combine(dir, "." + Path.GetFileName(FilePath) + "." + Guid.NewGuid().ToString("N") + ".tmp");
            File.WriteAllText(temp, json, new UTF8Encoding(false));
            File.Move(temp, FilePath, overwrite: true);
            _stats = normalized;
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            LastLoadWarning = "保存用量统计失败：" + ex.Message;
        }
    }

    private sealed class UsageFileDto
    {
        public int Version { get; set; } = 1;
        public string Day { get; set; } = "";
        public List<UsageStats> Slots { get; set; } = new();
    }
}