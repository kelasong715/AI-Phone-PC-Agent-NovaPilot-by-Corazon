using System.Text.RegularExpressions;

namespace NovaPilot.Core;

public sealed record ResolvedImageReference(string SourcePath, string DisplayName, string Source);

/// <summary>
/// 从用户输入的文字中识别图片文件名/路径，也用于模型 view_image 动作按名字找本地图片。
/// 既支持绝对/相对路径，也会在资源库图片、数据目录以及桌面/图片/下载/文档目录里按文件名查找。
/// </summary>
public static class ImageReferenceResolver
{
    private const string ExtPattern = @"png|jpe?g|webp|bmp|gif";

    private static readonly Regex ExplicitPathRegex = new(
        $@"""(?<p1>[^""\r\n]+?\.(?:{ExtPattern}))""|'(?<p2>[^'\r\n]+?\.(?:{ExtPattern}))'|(?<p3>[A-Za-z]:[\\/][^<>:""|?*\r\n]+?\.(?:{ExtPattern}))|(?<p4>(?:\.{{1,2}}[\\/]|[\\/])[^<>:""|?*\r\n]+?\.(?:{ExtPattern}))",
        RegexOptions.IgnoreCase | RegexOptions.Compiled);

    private static readonly Regex QuotedAnyRegex = new(
        $@"[「《【\[""'](?<p>[^」》】\]""'\r\n]+?\.(?:{ExtPattern}))[」》】\]""']",
        RegexOptions.IgnoreCase | RegexOptions.Compiled);

    public static List<string> DefaultSearchDirectories()
    {
        var dirs = new List<string>();
        void Add(string? dir)
        {
            if (!string.IsNullOrWhiteSpace(dir) && Directory.Exists(dir) && !dirs.Contains(dir!, StringComparer.OrdinalIgnoreCase))
                dirs.Add(dir!);
        }
        try { Add(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory)); } catch { }
        try { Add(Environment.GetFolderPath(Environment.SpecialFolder.MyPictures)); } catch { }
        try
        {
            var profile = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
            if (!string.IsNullOrWhiteSpace(profile)) Add(Path.Combine(profile, "Downloads"));
        }
        catch { }
        try { Add(Environment.GetFolderPath(Environment.SpecialFolder.MyDocuments)); } catch { }
        try { Add(AppContext.BaseDirectory); } catch { }
        return dirs;
    }

    /// <summary>识别文字中提到的已存在图片（显式路径优先，其次按文件名匹配已知图片和图片资源）。</summary>
    public static List<ResolvedImageReference> ResolveFromText(
        string? text,
        string? dataDirectory,
        IReadOnlyList<AssetItem>? assets = null,
        IEnumerable<string>? extraSearchDirectories = null,
        int maxResults = ImageSupport.MaxImagesPerMessage)
    {
        var results = new List<ResolvedImageReference>();
        if (string.IsNullOrWhiteSpace(text) || maxResults <= 0) return results;
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var assetList = assets ?? Array.Empty<AssetItem>();

        void AddPath(string path, string source)
        {
            if (results.Count >= maxResults) return;
            string full;
            try { full = Path.GetFullPath(path); } catch { return; }
            if (!File.Exists(full) || !ImageSupport.IsSupportedImagePath(full)) return;
            if (!seen.Add(full)) return;
            results.Add(new ResolvedImageReference(full, Path.GetFileName(full), source));
        }

        // 1) 引号包起来的路径或文件名（允许空格）
        foreach (Match m in QuotedAnyRegex.Matches(text))
        {
            var token = (m.Groups["p"].Value ?? "").Trim();
            if (TryResolveFilePath(token, dataDirectory, assetList, extraSearchDirectories, out var resolved) && resolved != null)
                AddPath(resolved, "image_ref");
        }

        // 2) 显式路径：带盘符 / 引号 / 以斜杠开头
        foreach (Match m in ExplicitPathRegex.Matches(text))
        {
            var token = "";
            foreach (var name in new[] { "p1", "p2", "p3", "p4" })
            {
                var g = m.Groups[name];
                if (g.Success && !string.IsNullOrWhiteSpace(g.Value)) { token = g.Value.Trim(); break; }
            }
            if (token.Length == 0) continue;
            if (TryResolveFilePath(token, dataDirectory, assetList, extraSearchDirectories, out var resolved) && resolved != null)
                AddPath(resolved, "image_ref");
        }

        // 3) 已知图片文件名：扫描数据目录与常用目录，若文字里出现完整文件名就自动附带
        var known = CollectKnownFiles(dataDirectory, assetList, extraSearchDirectories)
            .OrderByDescending(f => Path.GetFileName(f).Length)
            .ToList();
        foreach (var file in known)
        {
            if (results.Count >= maxResults) break;
            var name = Path.GetFileName(file);
            if (name.Length < 3) continue;
            if (text.Contains(name, StringComparison.OrdinalIgnoreCase))
                AddPath(file, "image_ref");
        }

        // 4) 图片资源名：直接提到资源名，或 @资源名
        foreach (var asset in assetList.Where(a => a.Kind == AssetKind.Image && a.HasImage)
                     .OrderByDescending(a => a.Name.Length))
        {
            if (results.Count >= maxResults) break;
            var name = (asset.Name ?? "").Trim();
            if (name.Length < 2) continue;
            if (text.Contains("@" + name, StringComparison.OrdinalIgnoreCase)
                || text.Contains(name, StringComparison.OrdinalIgnoreCase))
            {
                AddPath(asset.ImagePath, "asset");
            }
        }
        return results;
    }

    /// <summary>按名字/路径找到一张本地图片（供 view_image 动作使用）。</summary>
    public static bool TryResolveImagePath(
        string? reference,
        string? dataDirectory,
        IReadOnlyList<AssetItem>? assets,
        IEnumerable<string>? extraSearchDirectories,
        out string fullPath,
        out string error)
    {
        fullPath = "";
        error = "";
        var token = (reference ?? "").Trim().Trim('"', '\'', '「', '」', '《', '》', '【', '】');
        if (token.Length == 0)
        {
            error = "缺少图片名称或路径";
            return false;
        }
        var assetList = assets ?? Array.Empty<AssetItem>();
        if (TryResolveFilePath(token, dataDirectory, assetList, extraSearchDirectories, out var resolved) && resolved != null)
        {
            fullPath = resolved;
            return true;
        }

        // 模糊匹配：资源名/文件名包含关键词，且唯一时才使用
        var matches = new List<string>();
        foreach (var asset in assetList.Where(a => a.Kind == AssetKind.Image && a.HasImage))
        {
            if (asset.Name.Contains(token, StringComparison.OrdinalIgnoreCase)
                || Path.GetFileName(asset.ImagePath).Contains(token, StringComparison.OrdinalIgnoreCase))
                matches.Add(asset.ImagePath);
        }
        foreach (var file in CollectKnownFiles(dataDirectory, assetList, extraSearchDirectories))
        {
            if (Path.GetFileName(file).Contains(token, StringComparison.OrdinalIgnoreCase))
                matches.Add(file);
        }
        var unique = matches
            .Select(p => { try { return Path.GetFullPath(p); } catch { return p; } })
            .Distinct(StringComparer.OrdinalIgnoreCase)
            .ToList();
        if (unique.Count == 1)
        {
            fullPath = unique[0];
            return true;
        }
        error = unique.Count > 1
            ? $"找到多张匹配「{token}」的图片，请给出更完整的文件名或路径"
            : $"没有找到名为「{token}」的图片。已查找资源库图片、数据目录以及桌面/图片/下载/文档目录";
        return false;
    }

    private static bool TryResolveFilePath(
        string token,
        string? dataDirectory,
        IReadOnlyList<AssetItem> assets,
        IEnumerable<string>? extraSearchDirectories,
        out string? fullPath)
    {
        fullPath = null;
        if (string.IsNullOrWhiteSpace(token)) return false;
        if (ImageSupport.IsSupportedImagePath(token) && File.Exists(token))
        {
            fullPath = Path.GetFullPath(token);
            return true;
        }
        // 资源库图片名或 ID
        var byAsset = assets.FirstOrDefault(a =>
            a.Kind == AssetKind.Image && a.HasImage
            && (string.Equals(a.Name, token, StringComparison.OrdinalIgnoreCase)
                || string.Equals(a.Id, token, StringComparison.OrdinalIgnoreCase)));
        if (byAsset != null)
        {
            fullPath = Path.GetFullPath(byAsset.ImagePath);
            return true;
        }
        // 相对数据目录
        if (!string.IsNullOrWhiteSpace(dataDirectory))
        {
            try
            {
                var candidate = Path.Combine(dataDirectory!, token);
                if (File.Exists(candidate) && ImageSupport.IsSupportedImagePath(candidate))
                {
                    fullPath = Path.GetFullPath(candidate);
                    return true;
                }
            }
            catch { }
        }
        // 只按文件名在已知目录中查找
        if (token.IndexOfAny(new[] { '\\', '/' }) < 0)
        {
            foreach (var file in CollectKnownFiles(dataDirectory, assets, extraSearchDirectories))
            {
                if (string.Equals(Path.GetFileName(file), token, StringComparison.OrdinalIgnoreCase))
                {
                    fullPath = file;
                    return true;
                }
            }
        }
        return false;
    }

    public static List<string> CollectKnownFiles(
        string? dataDirectory,
        IReadOnlyList<AssetItem>? assets,
        IEnumerable<string>? extraSearchDirectories = null)
    {
        var files = new List<string>();
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        void AddFile(string? path)
        {
            if (string.IsNullOrWhiteSpace(path)) return;
            try
            {
                var full = Path.GetFullPath(path!);
                if (File.Exists(full) && ImageSupport.IsSupportedImagePath(full) && seen.Add(full))
                    files.Add(full);
            }
            catch { }
        }

        if (assets != null)
        {
            foreach (var asset in assets.Where(a => a.Kind == AssetKind.Image)) AddFile(asset.ImagePath);
        }

        var dirs = new List<string>();
        if (!string.IsNullOrWhiteSpace(dataDirectory))
        {
            dirs.Add(Path.Combine(dataDirectory!, "assets"));
            dirs.Add(Path.Combine(dataDirectory!, "attachments"));
        }
        if (extraSearchDirectories != null) dirs.AddRange(extraSearchDirectories);
        else dirs.AddRange(DefaultSearchDirectories());

        foreach (var dir in dirs.Where(d => !string.IsNullOrWhiteSpace(d) && Directory.Exists(d)).Distinct(StringComparer.OrdinalIgnoreCase))
        {
            try
            {
                foreach (var file in Directory.EnumerateFiles(dir, "*", SearchOption.TopDirectoryOnly))
                {
                    AddFile(file);
                    if (files.Count > 4000) return files;
                }
            }
            catch
            {
                // 目录无权限或不存在时跳过
            }
        }
        return files;
    }
}