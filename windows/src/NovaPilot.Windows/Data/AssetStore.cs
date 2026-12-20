using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Serialization;
using NovaPilot.Core;

namespace NovaPilot.Data;

public sealed class AssetStore
{
    public const int MaxAssets = 200;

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
    public string AssetsDirectory => Path.Combine(DataDirectory, "assets");
    public string FilePath => Path.Combine(DataDirectory, "assets.json");
    public string? LastLoadWarning { get; private set; }

    public AssetStore(string dataDirectory)
    {
        DataDirectory = Path.GetFullPath(dataDirectory);
        Directory.CreateDirectory(DataDirectory);
        Directory.CreateDirectory(AssetsDirectory);
    }

    public List<AssetItem> LoadAll()
    {
        lock (_gate)
        {
            LastLoadWarning = null;
            if (!File.Exists(FilePath)) return new List<AssetItem>();
            try
            {
                var json = File.ReadAllText(FilePath, Encoding.UTF8);
                using var doc = JsonDocument.Parse(json);
                List<AssetItem>? list;
                if (doc.RootElement.ValueKind == JsonValueKind.Array)
                {
                    list = JsonSerializer.Deserialize<List<AssetItem>>(json, JsonOptions);
                }
                else
                {
                    list = doc.RootElement.TryGetProperty("assets", out var arr)
                        ? JsonSerializer.Deserialize<List<AssetItem>>(arr.GetRawText(), JsonOptions)
                        : new List<AssetItem>();
                }
                return Sanitize(list ?? new List<AssetItem>());
            }
            catch (Exception ex) when (ex is JsonException or IOException or NotSupportedException or InvalidOperationException)
            {
                BackupCorrupt();
                LastLoadWarning = $"资源库文件读取失败（{ex.Message}），已备份损坏文件并重新开始。";
                return new List<AssetItem>();
            }
        }
    }

    public void SaveAll(IReadOnlyList<AssetItem> assets)
    {
        lock (_gate)
        {
            var cleaned = Sanitize(assets);
            var payload = new Dictionary<string, object?>
            {
                ["schemaVersion"] = 1,
                ["assets"] = cleaned
            };
            var json = JsonSerializer.Serialize(payload, JsonOptions);
            var dir = Path.GetDirectoryName(FilePath)!;
            Directory.CreateDirectory(dir);
            var temp = Path.Combine(dir, "." + Path.GetFileName(FilePath) + "." + Guid.NewGuid().ToString("N") + ".tmp");
            File.WriteAllText(temp, json, new UTF8Encoding(false));
            File.Move(temp, FilePath, overwrite: true);
        }
    }

    /// <summary>把用户选择的图片复制到数据目录 assets 下，返回复制后的完整路径。</summary>
    public string ImportImage(string sourcePath)
    {
        var src = (sourcePath ?? "").Trim();
        if (src.Length == 0) throw new InvalidOperationException("请先选择一张图片");
        if (!File.Exists(src)) throw new InvalidOperationException("找不到图片文件：" + src);
        if (!ImageSupport.IsSupportedImagePath(src))
            throw new InvalidOperationException("不支持的图片格式（支持 png / jpg / jpeg / webp / bmp / gif）");
        var info = new FileInfo(src);
        if (info.Length <= 0) throw new InvalidOperationException("图片文件是空的");
        if (info.Length > ImageSupport.MaxImageBytes)
            throw new InvalidOperationException($"图片过大（{info.Length / 1024d / 1024d:0.0} MB，单张上限 {ImageSupport.MaxImageBytes / 1024 / 1024} MB）");
        var header = new byte[16];
        int read;
        using (var fs = new FileStream(src, FileMode.Open, FileAccess.Read, FileShare.ReadWrite))
        {
            read = fs.Read(header, 0, header.Length);
        }
        if (read < 4 || !ImageSupport.LooksLikeImage(read == header.Length ? header : header[..read]))
            throw new InvalidOperationException("文件内容不是有效的图片，或格式与扩展名不一致");

        Directory.CreateDirectory(AssetsDirectory);
        var ext = ImageSupport.SafeExtension(src);
        var dest = Path.Combine(AssetsDirectory, Guid.NewGuid().ToString("N") + ext);
        File.Copy(src, dest, overwrite: false);
        return dest;
    }

    public static List<AssetItem> Sanitize(IEnumerable<AssetItem>? source)
    {
        var result = new List<AssetItem>();
        var seenIds = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var seenNames = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var raw in (source ?? Array.Empty<AssetItem>()).Where(a => a != null))
        {
            var item = raw.Sanitized();
            if (!seenIds.Add(item.Id)) item.Id = Guid.NewGuid().ToString("N");
            // 同名资源只保留第一个，避免 @名称 引用产生歧义
            if (!seenNames.Add(item.Name)) continue;
            result.Add(item);
            if (result.Count >= MaxAssets) break;
        }
        return result.OrderByDescending(a => a.UpdatedAt).ToList();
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