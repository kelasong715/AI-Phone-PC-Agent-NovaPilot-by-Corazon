namespace NovaPilot.Core;

public static class ImageSupport
{
    public const int MaxImageBytes = 12 * 1024 * 1024;
    public const int MaxImagesPerMessage = 4;

    private static readonly HashSet<string> SupportedExtensions = new(StringComparer.OrdinalIgnoreCase)
    {
        ".png", ".jpg", ".jpeg", ".webp", ".bmp", ".gif"
    };

    public static bool IsSupportedImagePath(string? path)
    {
        if (string.IsNullOrWhiteSpace(path)) return false;
        var ext = Path.GetExtension(path.Trim());
        return !string.IsNullOrEmpty(ext) && SupportedExtensions.Contains(ext);
    }

    public static string MimeFor(string path)
    {
        var ext = (Path.GetExtension(path) ?? "").ToLowerInvariant();
        return ext switch
        {
            ".png" => "image/png",
            ".webp" => "image/webp",
            ".bmp" => "image/bmp",
            ".gif" => "image/gif",
            _ => "image/jpeg"
        };
    }

    public static string SafeExtension(string path)
    {
        var ext = (Path.GetExtension(path) ?? "").ToLowerInvariant();
        return SupportedExtensions.Contains(ext) ? ext : ".png";
    }

    /// <summary>把本地图片读取为可直接放入多模态请求的 LlmImage；失败时返回中文原因。</summary>
    public static bool TryLoad(string path, out LlmImage? image, out string error)
    {
        image = null;
        error = "";
        if (string.IsNullOrWhiteSpace(path))
        {
            error = "图片路径为空";
            return false;
        }
        var full = path.Trim();
        if (!File.Exists(full))
        {
            error = $"找不到图片文件：{full}";
            return false;
        }
        if (!IsSupportedImagePath(full))
        {
            error = "不支持的图片格式（支持 png / jpg / jpeg / webp / bmp / gif）";
            return false;
        }
        try
        {
            var info = new FileInfo(full);
            if (info.Length <= 0)
            {
                error = "图片文件是空的";
                return false;
            }
            if (info.Length > MaxImageBytes)
            {
                error = $"图片过大（{info.Length / 1024d / 1024d:0.0} MB，单张上限 {MaxImageBytes / 1024 / 1024} MB）";
                return false;
            }
            byte[] bytes;
            using (var fs = new FileStream(full, FileMode.Open, FileAccess.Read, FileShare.ReadWrite))
            {
                bytes = new byte[info.Length];
                var read = 0;
                while (read < bytes.Length)
                {
                    var n = fs.Read(bytes, read, bytes.Length - read);
                    if (n <= 0) break;
                    read += n;
                }
                if (read != bytes.Length) Array.Resize(ref bytes, read);
            }
            if (!LooksLikeImage(bytes))
            {
                error = "文件内容不是有效的图片，或格式与扩展名不一致";
                return false;
            }
            image = new LlmImage
            {
                Base64 = Convert.ToBase64String(bytes),
                MimeType = MimeFor(full),
                Label = Path.GetFileName(full)
            };
            return true;
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or NotSupportedException)
        {
            error = "读取图片失败：" + ex.Message;
            return false;
        }
    }

    public static bool LooksLikeImage(byte[] bytes)
    {
        if (bytes == null || bytes.Length < 4) return false;
        // PNG
        if (bytes[0] == 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4E && bytes[3] == 0x47) return true;
        // JPEG
        if (bytes[0] == 0xFF && bytes[1] == 0xD8 && bytes[2] == 0xFF) return true;
        // GIF
        if (bytes[0] == 0x47 && bytes[1] == 0x49 && bytes[2] == 0x46 && bytes[3] == 0x38) return true;
        // BMP
        if (bytes[0] == 0x42 && bytes[1] == 0x4D) return true;
        // WEBP: RIFF....WEBP
        if (bytes.Length >= 12 && bytes[0] == 0x52 && bytes[1] == 0x49 && bytes[2] == 0x46 && bytes[3] == 0x46
            && bytes[8] == 0x57 && bytes[9] == 0x45 && bytes[10] == 0x42 && bytes[11] == 0x50) return true;
        return false;
    }
}