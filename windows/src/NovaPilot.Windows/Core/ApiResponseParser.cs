using System.Text.Json;

namespace NovaPilot.Core;

public sealed record ApiParseResult(bool Success, string Content = "", string? FinishReason = null, string Error = "", bool Retryable = false, TokenUsage? Usage = null)
{
    public static ApiParseResult Ok(string content, string? finishReason = null, TokenUsage? usage = null) =>
        new(true, content, finishReason, Usage: usage);

    public static ApiParseResult Fail(string message, bool retryable = false) =>
        new(false, Error: message, Retryable: retryable);
}

public sealed record ModelListParseResult(bool Success, IReadOnlyList<string> Models, string Error = "")
{
    public static ModelListParseResult Ok(IReadOnlyList<string> models) => new(true, models);
    public static ModelListParseResult Fail(string message) => new(false, Array.Empty<string>(), message);
}

public static class ApiResponseParser
{
    private static readonly string[] ErrorKeys = { "error", "message", "msg", "detail", "error_msg" };

    public static ApiParseResult ParseChatSuccess(string body)
    {
        JsonDocument doc;
        try
        {
            doc = JsonDocument.Parse(body);
        }
        catch (JsonException)
        {
            return ApiParseResult.Fail("模型接口返回了无法解析的内容（不是合法 JSON）", retryable: true);
        }

        using (doc)
        {
            var root = doc.RootElement;
            if (root.ValueKind != JsonValueKind.Object)
            {
                return ApiParseResult.Fail("模型接口响应的 JSON 格式异常", retryable: false);
            }
            if (!root.TryGetProperty("choices", out var choices) || choices.ValueKind != JsonValueKind.Array || choices.GetArrayLength() == 0)
            {
                if (HasErrorField(root))
                {
                    return ApiParseResult.Fail(ExtractErrorMessage(body, "模型接口返回错误"), retryable: false);
                }
                return ApiParseResult.Fail("模型接口响应缺少 choices 字段", retryable: false);
            }

            var first = choices[0];
            if (first.ValueKind != JsonValueKind.Object)
            {
                return ApiParseResult.Fail("模型接口响应的 choices[0] 格式异常", retryable: false);
            }
            var finishReason = OptString(first, "finish_reason");
            string? refusal = null;
            string? content = null;
            if (first.TryGetProperty("message", out var message) && message.ValueKind == JsonValueKind.Object)
            {
                refusal = OptString(message, "refusal");
                if (message.TryGetProperty("content", out var contentEl))
                {
                    content = ExtractContent(contentEl);
                }
            }
            if (string.IsNullOrWhiteSpace(content) && first.TryGetProperty("text", out var textEl))
            {
                content = textEl.ValueKind == JsonValueKind.String ? textEl.GetString() : null;
            }
            if (!string.IsNullOrWhiteSpace(content))
            {
                return ApiParseResult.Ok(content!.Trim(), finishReason, ParseUsage(root));
            }

            if (finishReason == "content_filter")
            {
                return ApiParseResult.Fail("模型因内容安全策略拒绝了本次请求", retryable: false);
            }
            if (finishReason == "length")
            {
                return ApiParseResult.Fail("模型输出因长度限制被截断，未能生成完整动作", retryable: true);
            }
            if (!string.IsNullOrWhiteSpace(refusal))
            {
                return ApiParseResult.Fail($"模型拒绝回答：{Truncate(refusal!, 300)}", retryable: false);
            }
            return ApiParseResult.Fail("模型返回了空内容", retryable: true);
        }
    }

    public static ModelListParseResult ParseModelList(string body)
    {
        var trimmed = (body ?? "").Trim();
        if (trimmed.Length == 0)
        {
            return ModelListParseResult.Fail("接口返回了空内容，无法解析模型列表");
        }

        JsonDocument? doc = null;
        try
        {
            doc = JsonDocument.Parse(trimmed);
        }
        catch (JsonException)
        {
            doc = null;
        }

        if (doc == null)
        {
            return ModelListParseResult.Fail("模型列表不是合法 JSON，请检查 Base URL 是否正确或该服务是否兼容 OpenAI 接口");
        }

        using (doc)
        {
            var root = doc.RootElement;
            JsonElement? array = null;
            if (root.ValueKind == JsonValueKind.Array)
            {
                array = root;
            }
            else if (root.ValueKind == JsonValueKind.Object)
            {
                if (root.TryGetProperty("data", out var data))
                {
                    if (data.ValueKind == JsonValueKind.Array) array = data;
                    else if (data.ValueKind == JsonValueKind.Object)
                    {
                        if (data.TryGetProperty("models", out var nestedModels) && nestedModels.ValueKind == JsonValueKind.Array) array = nestedModels;
                        else if (data.TryGetProperty("data", out var nestedData) && nestedData.ValueKind == JsonValueKind.Array) array = nestedData;
                    }
                }
                if (array == null && root.TryGetProperty("models", out var models) && models.ValueKind == JsonValueKind.Array)
                {
                    array = models;
                }
                if (array == null)
                {
                    if (HasErrorField(root))
                    {
                        return ModelListParseResult.Fail(ExtractErrorMessage(trimmed, "接口返回错误"));
                    }
                    return ModelListParseResult.Fail("模型列表响应缺少 data 字段，该服务可能不支持 /models 接口");
                }
            }
            else
            {
                return ModelListParseResult.Fail("模型列表响应格式异常，该服务可能不支持 /models 接口");
            }

            var set = new HashSet<string>(StringComparer.Ordinal);
            foreach (var item in array!.Value.EnumerateArray())
            {
                string? id = null;
                if (item.ValueKind == JsonValueKind.String)
                {
                    id = item.GetString();
                }
                else if (item.ValueKind == JsonValueKind.Object)
                {
                    id = OptString(item, "id") ?? OptString(item, "model") ?? OptString(item, "name");
                }
                if (!string.IsNullOrWhiteSpace(id)) set.Add(id.Trim());
            }
            if (set.Count == 0)
            {
                return ModelListParseResult.Fail("接口返回的模型列表为空，请确认该 API Key 有可用模型，或检查 Base URL 是否正确");
            }
            var sorted = set.OrderBy(s => s.ToLowerInvariant(), StringComparer.Ordinal)
                .ThenBy(s => s, StringComparer.Ordinal)
                .ToList();
            return ModelListParseResult.Ok(sorted);
        }
    }

    public static string ExtractErrorMessage(string? body, string fallback)
    {
        var trimmed = (body ?? "").Trim();
        if (trimmed.Length == 0) return fallback;
        try
        {
            using var doc = JsonDocument.Parse(trimmed);
            var root = doc.RootElement;
            if (root.ValueKind == JsonValueKind.Object)
            {
                foreach (var key in ErrorKeys)
                {
                    if (!root.TryGetProperty(key, out var value)) continue;
                    if (value.ValueKind == JsonValueKind.Null) continue;
                    string text = value.ValueKind switch
                    {
                        JsonValueKind.Object => OptString(value, "message")
                            ?? OptString(value, "msg")
                            ?? OptString(value, "detail")
                            ?? OptString(value, "code")
                            ?? value.GetRawText(),
                        JsonValueKind.Array => ExtractContent(value) ?? value.GetRawText(),
                        JsonValueKind.String => value.GetString() ?? "",
                        _ => value.GetRawText()
                    };
                    text = text.Trim();
                    if (text.Length > 0 && text != "null") return Truncate(text, 400);
                }
            }
        }
        catch (JsonException)
        {
            if (trimmed.StartsWith('<'))
            {
                return string.IsNullOrWhiteSpace(fallback) ? "服务端返回了 HTML 错误页，请检查 Base URL" : fallback;
            }
            return Truncate(trimmed, 300);
        }
        return string.IsNullOrWhiteSpace(fallback) ? "未知错误" : fallback;
    }

    public static string? ExtractContent(JsonElement element)
    {
        switch (element.ValueKind)
        {
            case JsonValueKind.String:
                return element.GetString();
            case JsonValueKind.Array:
            {
                var parts = new List<string>();
                foreach (var item in element.EnumerateArray())
                {
                    var piece = (ExtractContent(item) ?? "").Trim();
                    if (piece.Length > 0) parts.Add(piece);
                }
                return parts.Count == 0 ? null : string.Join("\n", parts);
            }
            case JsonValueKind.Object:
            {
                if (element.TryGetProperty("text", out var text))
                {
                    if (text.ValueKind == JsonValueKind.String) return text.GetString();
                    if (text.ValueKind == JsonValueKind.Object)
                    {
                        return OptString(text, "value") ?? OptString(text, "text");
                    }
                }
                return OptString(element, "content") ?? OptString(element, "value");
            }
            case JsonValueKind.Number:
            case JsonValueKind.True:
            case JsonValueKind.False:
                return element.GetRawText();
            default:
                return null;
        }
    }

    public static string? OptString(JsonElement obj, string key)
    {
        if (obj.ValueKind != JsonValueKind.Object || !obj.TryGetProperty(key, out var value)) return null;
        return value.ValueKind switch
        {
            JsonValueKind.String => value.GetString(),
            JsonValueKind.Number => value.GetRawText(),
            JsonValueKind.True => "true",
            JsonValueKind.False => "false",
            _ => null
        };
    }

    private static bool HasErrorField(JsonElement root)
    {
        foreach (var key in ErrorKeys)
        {
            if (root.TryGetProperty(key, out var value) && value.ValueKind != JsonValueKind.Null) return true;
        }
        return false;
    }

    public static TokenUsage ParseUsage(JsonElement root)
    {
        if (root.ValueKind != JsonValueKind.Object || !root.TryGetProperty("usage", out var usage) || usage.ValueKind != JsonValueKind.Object)
        {
            return new TokenUsage();
        }
        var prompt = Math.Max(0, GetLong(usage, "prompt_tokens", "input_tokens"));
        var completion = Math.Max(0, GetLong(usage, "completion_tokens", "output_tokens"));
        var total = Math.Max(0, GetLong(usage, "total_tokens", "total"));
        if (total == 0) total = prompt + completion;
        return new TokenUsage { PromptTokens = prompt, CompletionTokens = completion, TotalTokens = total };
    }

    private static long GetLong(JsonElement obj, string key, string fallbackKey)
    {
        foreach (var name in new[] { key, fallbackKey })
        {
            if (!obj.TryGetProperty(name, out var value)) continue;
            if (value.ValueKind == JsonValueKind.Number && value.TryGetInt64(out var number)) return number;
            if (value.ValueKind == JsonValueKind.String && long.TryParse(value.GetString(), out var parsed)) return parsed;
        }
        return 0;
    }

    public static string Truncate(string text, int max) =>
        text.Length <= max ? text : text[..max] + "…";
}