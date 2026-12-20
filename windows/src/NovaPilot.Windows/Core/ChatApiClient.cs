using System.Diagnostics;
using System.Net;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;

namespace NovaPilot.Core;

public enum ApiErrorKind
{
    Config,
    Network,
    Timeout,
    Api,
    Format
}

public sealed class ApiException : Exception
{
    public ApiErrorKind Kind { get; }
    public int? StatusCode { get; }
    public string ProviderMessage { get; }
    public bool Retryable { get; }

    public ApiException(ApiErrorKind kind, string message, int? statusCode = null, string? providerMessage = null, bool retryable = false, Exception? inner = null)
        : base(message, inner)
    {
        Kind = kind;
        StatusCode = statusCode;
        ProviderMessage = providerMessage ?? "";
        Retryable = retryable;
    }

    public bool IsLikelyVisionUnsupported
    {
        get
        {
            if (Kind != ApiErrorKind.Api || StatusCode == null) return false;
            if (StatusCode is not (400 or 415 or 422)) return false;
            var text = (ProviderMessage + " " + Message).ToLowerInvariant();
            string[] hints =
            {
                "image", "vision", "multimodal", "multi-modal", "image_url", "图片", "视觉", "多模态",
                "content must be a string", "expected a string", "invalid type", "unsupported content",
                "does not support", "not support", "text only", "text-only", "input should be a string"
            };
            return hints.Any(h => text.Contains(h, StringComparison.OrdinalIgnoreCase));
        }
    }
}

public sealed record ConnectionTestResult(bool Success, string Message, long LatencyMs)
{
    public static ConnectionTestResult Ok(string message, long latencyMs) => new(true, message, latencyMs);
    public static ConnectionTestResult Fail(string message, long latencyMs = 0) => new(false, message, latencyMs);
}

public sealed record ModelListResult(bool Success, IReadOnlyList<string> Models, string Message, int? HttpStatus = null)
{
    public static ModelListResult Ok(IReadOnlyList<string> models, string message) => new(true, models, message);
    public static ModelListResult Fail(string message, int? status = null) => new(false, Array.Empty<string>(), message, status);
}

/// <summary>一次模型对话请求的结果：正文、服务端返回的 Token 用量与本地计时耗时。</summary>
public sealed record LlmCompletion(string Content, TokenUsage Usage, long LatencyMs);

public sealed class ChatApiClient
{
    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping,
        DefaultIgnoreCondition = System.Text.Json.Serialization.JsonIgnoreCondition.WhenWritingNull
    };

    private static readonly HttpClient Http = CreateHttpClient();

    private static HttpClient CreateHttpClient()
    {
        var handler = new HttpClientHandler
        {
            AllowAutoRedirect = false,
            AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Deflate
        };
        var client = new HttpClient(handler) { Timeout = Timeout.InfiniteTimeSpan };
        client.DefaultRequestHeaders.UserAgent.ParseAdd("NovaPilot-Windows/1.1.0");
        return client;
    }

    public static bool SupportsTemperature(string? model)
    {
        var m = (model ?? "").Trim().ToLowerInvariant();
        if (m.Length == 0) return true;
        var leaf = m.Contains('/') ? m[(m.LastIndexOf('/') + 1)..] : m;
        if (leaf.Contains("reasoner")) return false;
        if (leaf.StartsWith("o1") || leaf.StartsWith("o3") || leaf.StartsWith("o4")) return false;
        if (leaf.StartsWith("gpt-5")) return false;
        return true;
    }

    /// <summary>校验接口配置；返回 null 表示通过，否则返回用户可读的错误。</summary>
    public static string? ValidateProfile(ApiProfile profile, bool requireModel = true, bool requireKey = true)
    {
        var urlError = UrlNormalizer.Validate(profile.BaseUrl);
        if (urlError != null) return urlError;
        if (requireKey && string.IsNullOrWhiteSpace(profile.ApiKey)) return "请先填写 API Key";
        if (requireModel && string.IsNullOrWhiteSpace(profile.Model)) return "请先填写或选择模型名称";
        return null;
    }

    public async Task<ConnectionTestResult> TestConnectionAsync(ApiProfile profile, int timeoutSec, CancellationToken ct = default)
    {
        var sw = Stopwatch.StartNew();
        var error = ValidateProfile(profile, requireModel: true, requireKey: true);
        if (error != null) return ConnectionTestResult.Fail(error, sw.ElapsedMilliseconds);

        try
        {
            var messages = new List<LlmMessage>
            {
                new() { Role = "user", Text = "请只回复四个字：连接成功" }
            };
            var content = await CompleteAsync(profile, messages, 0.0, timeoutSec, ct).ConfigureAwait(false);
            sw.Stop();
            var preview = ApiResponseParser.Truncate(content.Replace("\r", " ").Replace("\n", " ").Trim(), 24);
            return ConnectionTestResult.Ok(
                $"连接成功 · 模型 {profile.Model} · {sw.ElapsedMilliseconds} ms（回复：{preview}）",
                sw.ElapsedMilliseconds);
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            throw;
        }
        catch (ApiException ex)
        {
            sw.Stop();
            return ConnectionTestResult.Fail(ex.Message, sw.ElapsedMilliseconds);
        }
        catch (Exception ex)
        {
            sw.Stop();
            return ConnectionTestResult.Fail("测试连接失败：" + ex.Message, sw.ElapsedMilliseconds);
        }
    }

    public async Task<ModelListResult> ListModelsAsync(ApiProfile profile, int timeoutSec, CancellationToken ct = default)
    {
        var error = ValidateProfile(profile, requireModel: false, requireKey: true);
        if (error != null) return ModelListResult.Fail(error);

        var url = UrlNormalizer.ModelsEndpoint(profile.BaseUrl);
        if (string.IsNullOrWhiteSpace(url)) return ModelListResult.Fail("Base URL 无效，无法生成模型列表地址");

        using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        timeoutCts.CancelAfter(TimeSpan.FromSeconds(Math.Clamp(timeoutSec, 15, 60)));
        try
        {
            using var response = await SendWithRedirectsAsync(
                () => CreateRequest(HttpMethod.Get, url, profile.ApiKey),
                HttpMethod.Get,
                allowGetRedirect: true,
                timeoutCts.Token,
                ct).ConfigureAwait(false);
            var body = await response.Content.ReadAsStringAsync(timeoutCts.Token).ConfigureAwait(false);
            var status = (int)response.StatusCode;

            if (status is 404 or 405 or 501)
            {
                var provider = ApiResponseParser.ExtractErrorMessage(body, "");
                var detail = string.IsNullOrWhiteSpace(provider) ? "" : $"（服务端信息：{ApiResponseParser.Truncate(provider, 120)}）";
                return ModelListResult.Fail(
                    $"该服务未提供 /models 模型列表接口（HTTP {status}）{detail}，请在设置中手动填写模型名称。",
                    status);
            }
            if (!response.IsSuccessStatusCode)
            {
                var ex = BuildApiException(status, body, timeoutSec);
                return ModelListResult.Fail(ex.Message, status);
            }
            var parsed = ApiResponseParser.ParseModelList(body);
            if (!parsed.Success) return ModelListResult.Fail(parsed.Error, status);
            return ModelListResult.Ok(parsed.Models, $"扫描到 {parsed.Models.Count} 个模型");
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            throw;
        }
        catch (OperationCanceledException)
        {
            return ModelListResult.Fail($"扫描超时（超过 {Math.Clamp(timeoutSec, 15, 60)} 秒），请检查网络或中转服务状态后重试。");
        }
        catch (ApiException ex)
        {
            return ModelListResult.Fail(ex.Message, ex.StatusCode);
        }
        catch (Exception ex)
        {
            return ModelListResult.Fail("扫描模型失败：" + ex.Message);
        }
    }

    public async Task<string> CompleteAsync(
        ApiProfile profile,
        IReadOnlyList<LlmMessage> messages,
        double temperature,
        int timeoutSec,
        CancellationToken ct = default)
    {
        var completion = await CompleteDetailedAsync(profile, messages, temperature, timeoutSec, ct).ConfigureAwait(false);
        return completion.Content;
    }

    public async Task<LlmCompletion> CompleteDetailedAsync(
        ApiProfile profile,
        IReadOnlyList<LlmMessage> messages,
        double temperature,
        int timeoutSec,
        CancellationToken ct = default)
    {
        var error = ValidateProfile(profile, requireModel: true, requireKey: true);
        if (error != null) throw new ApiException(ApiErrorKind.Config, error);

        var url = UrlNormalizer.ChatEndpoint(profile.BaseUrl);
        var payload = BuildChatPayload(profile.Model, messages, temperature);
        var json = JsonSerializer.Serialize(payload, JsonOptions);
        var stopwatch = Stopwatch.StartNew();

        using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        timeoutCts.CancelAfter(TimeSpan.FromSeconds(Math.Clamp(timeoutSec, 15, 300)));
        try
        {
            using var response = await SendWithRedirectsAsync(
                () =>
                {
                    var request = CreateRequest(HttpMethod.Post, url, profile.ApiKey);
                    request.Content = new StringContent(json, Encoding.UTF8, "application/json");
                    return request;
                },
                HttpMethod.Post,
                allowGetRedirect: false,
                timeoutCts.Token,
                ct).ConfigureAwait(false);
            var body = await response.Content.ReadAsStringAsync(timeoutCts.Token).ConfigureAwait(false);
            var status = (int)response.StatusCode;
            if (!response.IsSuccessStatusCode)
            {
                throw BuildApiException(status, body, timeoutSec);
            }
            var parsed = ApiResponseParser.ParseChatSuccess(body);
            if (!parsed.Success)
            {
                throw new ApiException(ApiErrorKind.Format, parsed.Error, status, retryable: parsed.Retryable);
            }
            stopwatch.Stop();
            return new LlmCompletion(parsed.Content, parsed.Usage ?? new TokenUsage(), stopwatch.ElapsedMilliseconds);
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            throw;
        }
        catch (OperationCanceledException ex)
        {
            throw new ApiException(
                ApiErrorKind.Timeout,
                $"请求超时（超过 {Math.Clamp(timeoutSec, 15, 300)} 秒）。可能是网络或中转站响应较慢，可在设置中增大请求超时。",
                retryable: true,
                inner: ex);
        }
        catch (HttpRequestException ex)
        {
            throw new ApiException(
                ApiErrorKind.Network,
                $"无法连接模型接口：{ex.Message}。请检查网络、Base URL 或代理设置。",
                retryable: true,
                inner: ex);
        }
    }

    public static Dictionary<string, object?> BuildChatPayload(string model, IReadOnlyList<LlmMessage> messages, double temperature)
    {
        var msgList = new List<Dictionary<string, object?>>();
        foreach (var message in messages)
        {
            var item = new Dictionary<string, object?> { ["role"] = message.Role };
            var images = new List<LlmImage>();
            if (message.Images != null) images.AddRange(message.Images.Where(img => img != null && !string.IsNullOrEmpty(img.Base64)));
            if (!string.IsNullOrEmpty(message.ImageBase64))
            {
                images.Add(new LlmImage { Base64 = message.ImageBase64!, MimeType = "image/jpeg", Label = "屏幕截图" });
            }
            if (images.Count > 0)
            {
                var parts = new List<object>
                {
                    new Dictionary<string, object?>
                    {
                        ["type"] = "text",
                        ["text"] = message.Text
                    }
                };
                foreach (var img in images)
                {
                    var mime = string.IsNullOrWhiteSpace(img.MimeType) ? "image/jpeg" : img.MimeType;
                    parts.Add(new Dictionary<string, object?>
                    {
                        ["type"] = "image_url",
                        ["image_url"] = new Dictionary<string, object?>
                        {
                            ["url"] = $"data:{mime};base64,{img.Base64}",
                            ["detail"] = "auto"
                        }
                    });
                }
                item["content"] = parts.ToArray();
            }
            else
            {
                item["content"] = message.Text;
            }
            msgList.Add(item);
        }

        var payload = new Dictionary<string, object?>
        {
            ["model"] = model,
            ["messages"] = msgList,
            ["stream"] = false
        };
        if (SupportsTemperature(model))
        {
            payload["temperature"] = Math.Clamp(temperature, 0.0, 1.0);
        }
        return payload;
    }

    private static HttpRequestMessage CreateRequest(HttpMethod method, string url, string apiKey)
    {
        var request = new HttpRequestMessage(method, url);
        request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", apiKey.Trim());
        request.Headers.Accept.Add(new MediaTypeWithQualityHeaderValue("application/json"));
        return request;
    }

    private static async Task<HttpResponseMessage> SendWithRedirectsAsync(
        Func<HttpRequestMessage> requestFactory,
        HttpMethod method,
        bool allowGetRedirect,
        CancellationToken timeoutToken,
        CancellationToken userToken)
    {
        var currentUrl = requestFactory().RequestUri!;
        for (var attempt = 0; attempt < 3; attempt++)
        {
            var request = requestFactory();
            var response = await Http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, timeoutToken).ConfigureAwait(false);
            var status = (int)response.StatusCode;
            if (status is 301 or 302 or 303 or 307 or 308
                && response.Headers.Location != null)
            {
                var location = response.Headers.Location.IsAbsoluteUri
                    ? response.Headers.Location
                    : new Uri(currentUrl, response.Headers.Location);
                var isGet = method == HttpMethod.Get;
                var canFollow = (status is 307 or 308) || (isGet && allowGetRedirect && status is 301 or 302);
                if (!canFollow)
                {
                    var body = await response.Content.ReadAsStringAsync(timeoutToken).ConfigureAwait(false);
                    var ex = BuildApiException(status, body, 0);
                    response.Dispose();
                    throw ex;
                }
                if (location.Scheme != Uri.UriSchemeHttp && location.Scheme != Uri.UriSchemeHttps)
                {
                    response.Dispose();
                    throw new ApiException(ApiErrorKind.Api, "接口返回了不支持的跳转地址（非 http/https），已停止请求以保护 API Key。", status);
                }
                // 跨域跳转时不携带 API Key，避免凭据泄露
                if (!string.Equals(location.Host, currentUrl.Host, StringComparison.OrdinalIgnoreCase)
                    || !string.Equals(location.Scheme, currentUrl.Scheme, StringComparison.OrdinalIgnoreCase))
                {
                    response.Dispose();
                    throw new ApiException(
                        ApiErrorKind.Api,
                        $"接口返回了跨域重定向（{currentUrl.Host} -> {location.Host}）。为避免 API Key 泄露，请直接把 Base URL 填写为最终地址。",
                        status);
                }
                response.Dispose();
                currentUrl = location;
                continue;
            }
            return response;
        }
        throw new ApiException(ApiErrorKind.Api, "接口重定向次数过多，请检查 Base URL 是否正确。");
    }

    public static ApiException BuildApiException(int status, string body, int timeoutSec)
    {
        var provider = ApiResponseParser.ExtractErrorMessage(body, "");
        var detail = string.IsNullOrWhiteSpace(provider) ? "" : $"服务端信息：{provider}";
        string message;
        bool retryable;
        switch (status)
        {
            case 400:
                message = "请求参数不被接口接受（HTTP 400）。" + detail;
                retryable = false;
                break;
            case 401:
                message = "API Key 无效或已过期（HTTP 401）。请检查 API Key 是否填写正确、是否属于当前接口。" + detail;
                retryable = false;
                break;
            case 403:
                message = "API Key 没有访问权限或账户受限（HTTP 403）。" + detail;
                retryable = false;
                break;
            case 404:
                message = "接口地址或模型不存在（HTTP 404）。请检查 Base URL 与模型名称。" + detail;
                retryable = false;
                break;
            case 408:
                message = "模型服务请求超时（HTTP 408）。" + detail;
                retryable = true;
                break;
            case 413:
                message = "请求内容过大（HTTP 413），可能是截图或历史消息太长。" + detail;
                retryable = false;
                break;
            case 429:
                message = "请求过于频繁或账户额度不足（HTTP 429）。" + detail;
                retryable = true;
                break;
            case >= 500:
                message = $"模型服务暂时不可用（HTTP {status}）。" + detail;
                retryable = true;
                break;
            default:
                message = $"模型接口返回 HTTP {status}。" + detail;
                retryable = false;
                break;
        }
        return new ApiException(ApiErrorKind.Api, message.Trim(), status, provider, retryable);
    }
}