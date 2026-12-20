namespace NovaPilot.Core;

/// <summary>
/// Base URL 规范化：统一生成 Chat Completions 地址与 GET /models 模型列表地址。
/// 支持：
///  - https://api.openai.com                -> https://api.openai.com/v1/chat/completions
///  - https://api.openai.com/v1             -> https://api.openai.com/v1/chat/completions
///  - https://api.openai.com/v1/chat/completions -> 原样保留
///  - api.example.com/v1                    -> https://api.example.com/v1/chat/completions
/// </summary>
public static class UrlNormalizer
{
    public static string NormalizeBase(string? raw)
    {
        var value = (raw ?? "").Trim();
        if (value.Length == 0) return "";
        var hasExplicitScheme = System.Text.RegularExpressions.Regex.IsMatch(
            value, "^[a-zA-Z][a-zA-Z0-9+.-]*://");
        if (!hasExplicitScheme) value = "https://" + value;
        return value.TrimEnd('/');
    }

    public static string ChatEndpoint(string? rawBase)
    {
        var baseUrl = NormalizeBase(rawBase);
        if (baseUrl.Length == 0) return "";
        if (baseUrl.EndsWith("/chat/completions", StringComparison.OrdinalIgnoreCase)) return baseUrl;
        var path = GetPath(baseUrl);
        return path.Length == 0 ? $"{baseUrl}/v1/chat/completions" : $"{baseUrl}/chat/completions";
    }

    public static string ModelsEndpoint(string? rawBase)
    {
        var baseUrl = NormalizeBase(rawBase);
        if (baseUrl.Length == 0) return "";
        if (baseUrl.EndsWith("/models", StringComparison.OrdinalIgnoreCase)) return baseUrl;
        var withoutChat = baseUrl.EndsWith("/chat/completions", StringComparison.OrdinalIgnoreCase)
            ? baseUrl[..^"/chat/completions".Length].TrimEnd('/')
            : baseUrl;
        var path = GetPath(withoutChat);
        return path.Length == 0 ? $"{withoutChat}/v1/models" : $"{withoutChat}/models";
    }

    private static string GetPath(string url)
    {
        if (Uri.TryCreate(url, UriKind.Absolute, out var uri))
        {
            return uri.AbsolutePath.TrimEnd('/');
        }
        return "";
    }

    /// <summary>返回 null 表示合法，否则返回可直接展示给用户的中文错误。</summary>
    public static string? Validate(string? rawBase)
    {
        var baseUrl = NormalizeBase(rawBase);
        if (baseUrl.Length == 0) return "Base URL 不能为空";
        // 统一用带路径的绝对地址校验，避免 "https:" 之类被 Uri 当成合法形式
        if (!Uri.TryCreate(baseUrl, UriKind.Absolute, out var uri)) return "Base URL 格式不正确";
        var scheme = uri.Scheme.ToLowerInvariant();
        if (scheme != "http" && scheme != "https") return "Base URL 只支持 http:// 或 https://";
        if (string.IsNullOrWhiteSpace(uri.Host)) return "Base URL 缺少有效的主机名";
        if (!string.IsNullOrEmpty(uri.Query) || !string.IsNullOrEmpty(uri.Fragment))
        {
            return "Base URL 不能包含 ? 查询参数或 # 片段，请填写接口根地址";
        }
        return null;
    }

    public static bool IsInsecureHttp(string? rawBase) =>
        NormalizeBase(rawBase).StartsWith("http://", StringComparison.OrdinalIgnoreCase);
}