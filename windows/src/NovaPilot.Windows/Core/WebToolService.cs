using System.Net;
using System.Net.Http;
using System.Text;
using System.Text.RegularExpressions;
using System.Xml.Linq;

namespace NovaPilot.Core;

public sealed record ToolResult(bool Success, string Message)
{
    public static ToolResult Ok(string message) => new(true, message);
    public static ToolResult Fail(string message) => new(false, message);
}

public interface IWebToolService
{
    Task<ToolResult> SearchAsync(string query, CancellationToken ct);
    Task<ToolResult> FetchAsync(string url, CancellationToken ct);
}

/// <summary>
/// 内置联网工具：搜索（必应 RSS，失败时回退到 DuckDuckGo HTML）与网页正文读取。
/// 只做只读网络请求，不需要用户确认；失败时给模型明确提示，让它改用浏览器等其它办法。
/// </summary>
public sealed class WebToolService : IWebToolService
{
    public static WebToolService Shared { get; } = new();

    private const int MaxFetchBytes = 2 * 1024 * 1024;
    private const int MaxFetchChars = 6000;

    private static readonly HttpClient Http = CreateClient();

    private static HttpClient CreateClient()
    {
        var handler = new HttpClientHandler
        {
            AllowAutoRedirect = true,
            AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Deflate,
            MaxAutomaticRedirections = 5
        };
        var client = new HttpClient(handler) { Timeout = Timeout.InfiniteTimeSpan };
        client.DefaultRequestHeaders.UserAgent.ParseAdd("Mozilla/5.0 (Windows NT 10.0; Win64; x64) NovaPilot-Windows/1.1");
        client.DefaultRequestHeaders.Accept.ParseAdd("text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        client.DefaultRequestHeaders.AcceptLanguage.ParseAdd("zh-CN,zh;q=0.9,en;q=0.7");
        return client;
    }

    public async Task<ToolResult> SearchAsync(string query, CancellationToken ct)
    {
        var q = (query ?? "").Trim();
        if (q.Length == 0) return ToolResult.Fail("web_search 需要非空的搜索关键词 query");
        if (q.Length > 200) q = q[..200];

        var errors = new List<string>();
        foreach (var endpoint in new[]
                 {
                     "https://www.bing.com/search?format=rss&count=6&q=" + Uri.EscapeDataString(q),
                     "https://cn.bing.com/search?format=rss&count=6&q=" + Uri.EscapeDataString(q)
                 })
        {
            try
            {
                using var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct);
                timeout.CancelAfter(TimeSpan.FromSeconds(18));
                using var resp = await Http.GetAsync(endpoint, HttpCompletionOption.ResponseHeadersRead, timeout.Token).ConfigureAwait(false);
                if (!resp.IsSuccessStatusCode)
                {
                    errors.Add($"HTTP {(int)resp.StatusCode}");
                    continue;
                }
                var xml = await ReadLimitedAsync(resp, 1024 * 1024, timeout.Token).ConfigureAwait(false);
                var parsed = ParseBingRss(xml, q);
                if (parsed != null) return ToolResult.Ok(parsed);
                errors.Add("返回内容为空或无法解析");
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested)
            {
                throw;
            }
            catch (OperationCanceledException)
            {
                errors.Add("请求超时");
            }
            catch (Exception ex)
            {
                errors.Add(ex.Message);
            }
        }

        // 回退：DuckDuckGo HTML 版
        try
        {
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct);
            timeout.CancelAfter(TimeSpan.FromSeconds(18));
            var ddg = "https://html.duckduckgo.com/html/?q=" + Uri.EscapeDataString(q);
            using var resp = await Http.GetAsync(ddg, HttpCompletionOption.ResponseHeadersRead, timeout.Token).ConfigureAwait(false);
            if (resp.IsSuccessStatusCode)
            {
                var html = await ReadLimitedAsync(resp, 1024 * 1024, timeout.Token).ConfigureAwait(false);
                var parsed = ParseDuckDuckGo(html, q);
                if (parsed != null) return ToolResult.Ok(parsed);
                errors.Add("DuckDuckGo 未返回可解析结果");
            }
            else
            {
                errors.Add($"DuckDuckGo HTTP {(int)resp.StatusCode}");
            }
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            throw;
        }
        catch (Exception ex)
        {
            errors.Add(ex.Message);
        }

        var detail = errors.Count > 0 ? "（" + ApiResponseParser.Truncate(string.Join("；", errors.Distinct()), 160) + "）" : "";
        return ToolResult.Fail(
            $"联网搜索暂时失败{detail}。可以改用 open_url 打开浏览器搜索 {q}，例如 https://www.bing.com/search?q={Uri.EscapeDataString(q)} ，或使用 open_url 打开豆包 https://www.doubao.com/chat/ 等工具协作。");
    }

    public async Task<ToolResult> FetchAsync(string url, CancellationToken ct)
    {
        var raw = (url ?? "").Trim();
        if (!Uri.TryCreate(raw, UriKind.Absolute, out var uri)
            || (uri.Scheme != Uri.UriSchemeHttp && uri.Scheme != Uri.UriSchemeHttps))
        {
            return ToolResult.Fail("web_fetch 只允许 http:// 或 https:// 开头的合法网址");
        }
        try
        {
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct);
            timeout.CancelAfter(TimeSpan.FromSeconds(22));
            using var resp = await Http.GetAsync(uri, HttpCompletionOption.ResponseHeadersRead, timeout.Token).ConfigureAwait(false);
            if (!resp.IsSuccessStatusCode)
            {
                return ToolResult.Fail($"读取网页失败：HTTP {(int)resp.StatusCode}（{uri}）。可以尝试其它来源，或用 open_url 打开浏览器查看。");
            }
            var mediaType = resp.Content.Headers.ContentType?.MediaType ?? "";
            if (mediaType.StartsWith("image/", StringComparison.OrdinalIgnoreCase)
                || mediaType.StartsWith("audio/", StringComparison.OrdinalIgnoreCase)
                || mediaType.StartsWith("video/", StringComparison.OrdinalIgnoreCase))
            {
                return ToolResult.Fail($"该地址是媒体文件（{mediaType}），web_fetch 只能读取网页文本。");
            }
            var content = await ReadLimitedAsync(resp, MaxFetchBytes, timeout.Token).ConfigureAwait(false);
            var title = "";
            var titleMatch = Regex.Match(content, @"<title[^>]*>(.*?)</title>", RegexOptions.IgnoreCase | RegexOptions.Singleline);
            if (titleMatch.Success) title = CleanText(titleMatch.Groups[1].Value);
            var body = mediaType.Contains("html", StringComparison.OrdinalIgnoreCase) || content.Contains("<html", StringComparison.OrdinalIgnoreCase)
                ? HtmlToText(content)
                : content.Trim();
            if (body.Length == 0 && title.Length == 0) return ToolResult.Fail("网页没有可读文本内容。");
            if (body.Length > MaxFetchChars) body = body[..MaxFetchChars] + "…（已截断）";
            var sb = new StringBuilder();
            sb.AppendLine($"网页：{uri.AbsoluteUri}");
            if (title.Length > 0) sb.AppendLine($"标题：{ApiResponseParser.Truncate(title, 160)}");
            sb.AppendLine("正文：");
            sb.Append(body);
            return ToolResult.Ok(sb.ToString());
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            throw;
        }
        catch (OperationCanceledException)
        {
            return ToolResult.Fail("读取网页超时，请换一个更快的网址或改用浏览器打开。");
        }
        catch (Exception ex)
        {
            return ToolResult.Fail("读取网页失败：" + ex.Message);
        }
    }

    private static async Task<string> ReadLimitedAsync(HttpResponseMessage resp, int maxBytes, CancellationToken ct)
    {
        using var stream = await resp.Content.ReadAsStreamAsync(ct).ConfigureAwait(false);
        using var ms = new MemoryStream();
        var buffer = new byte[16384];
        while (true)
        {
            var n = await stream.ReadAsync(buffer.AsMemory(0, buffer.Length), ct).ConfigureAwait(false);
            if (n <= 0) break;
            var remain = maxBytes - (int)ms.Length;
            if (remain <= 0) break;
            ms.Write(buffer, 0, Math.Min(n, remain));
            if (ms.Length >= maxBytes) break;
        }
        var bytes = ms.ToArray();
        var text = Encoding.UTF8.GetString(bytes);
        var head = text.Length > 2048 ? text[..2048] : text;
        var charset = Regex.Match(head, @"charset\s*=\s*[""']?(?<c>[A-Za-z0-9_\-]+)", RegexOptions.IgnoreCase);
        if (charset.Success)
        {
            var cs = charset.Groups["c"].Value;
            if (cs.Contains("gb", StringComparison.OrdinalIgnoreCase))
            {
                try
                {
                    Encoding.RegisterProvider(CodePagesEncodingProvider.Instance);
                    text = Encoding.GetEncoding("GB18030").GetString(bytes);
                }
                catch { }
            }
        }
        return text;
    }

    private static string? ParseBingRss(string xml, string query)
    {
        try
        {
            var doc = XDocument.Parse(xml);
            var items = doc.Descendants("item").Take(6).ToList();
            if (items.Count == 0) return null;
            var sb = new StringBuilder();
            sb.AppendLine($"搜索「{query}」的结果（必应）：");
            var index = 1;
            foreach (var item in items)
            {
                var title = CleanText(item.Element("title")?.Value ?? "");
                var link = (item.Element("link")?.Value ?? "").Trim();
                var desc = CleanText(item.Element("description")?.Value ?? "");
                sb.AppendLine($"{index++}. {ApiResponseParser.Truncate(title, 120)}");
                if (link.Length > 0) sb.AppendLine($"   链接：{link}");
                if (desc.Length > 0) sb.AppendLine($"   摘要：{ApiResponseParser.Truncate(desc, 260)}");
            }
            return sb.ToString().TrimEnd();
        }
        catch
        {
            return null;
        }
    }

    private static string? ParseDuckDuckGo(string html, string query)
    {
        var matches = Regex.Matches(
            html,
            @"<a[^>]+class=""[^""]*result__a[^""]*""[^>]*href=""(?<href>[^""]+)""[^>]*>(?<title>.*?)</a>",
            RegexOptions.IgnoreCase | RegexOptions.Singleline);
        if (matches.Count == 0) return null;
        var sb = new StringBuilder();
        sb.AppendLine($"搜索「{query}」的结果：");
        var index = 1;
        foreach (Match m in matches.Cast<Match>().Take(6))
        {
            var title = CleanText(m.Groups["title"].Value);
            var href = WebUtility.HtmlDecode(m.Groups["href"].Value);
            sb.AppendLine($"{index++}. {ApiResponseParser.Truncate(title, 120)}");
            if (href.Length > 0) sb.AppendLine($"   链接：{ApiResponseParser.Truncate(href, 300)}");
        }
        return sb.ToString().TrimEnd();
    }

    private static string HtmlToText(string html)
    {
        var text = Regex.Replace(html, @"<script[^>]*>.*?</script>", " ", RegexOptions.IgnoreCase | RegexOptions.Singleline);
        text = Regex.Replace(text, @"<style[^>]*>.*?</style>", " ", RegexOptions.IgnoreCase | RegexOptions.Singleline);
        text = Regex.Replace(text, @"<noscript[^>]*>.*?</noscript>", " ", RegexOptions.IgnoreCase | RegexOptions.Singleline);
        text = Regex.Replace(text, @"<(?:br|/p|/div|/li|/h[1-6]|/tr)[^>]*>", "\n", RegexOptions.IgnoreCase);
        text = Regex.Replace(text, @"<[^>]+>", " ");
        text = WebUtility.HtmlDecode(text);
        text = Regex.Replace(text, @"[ \t\f\v\u00A0]+", " ");
        text = Regex.Replace(text, @"(\r?\n\s*){2,}", "\n");
        return text.Trim();
    }

    private static string CleanText(string raw)
    {
        if (string.IsNullOrWhiteSpace(raw)) return "";
        var text = Regex.Replace(raw, @"<[^>]+>", " ");
        text = WebUtility.HtmlDecode(text);
        text = Regex.Replace(text, @"\s+", " ").Trim();
        return text;
    }
}