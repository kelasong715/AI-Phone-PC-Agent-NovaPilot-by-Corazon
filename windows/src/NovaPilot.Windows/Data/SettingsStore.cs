using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Serialization;
using NovaPilot.Core;

namespace NovaPilot.Data;

public sealed class SettingsDto
{
    public int SchemaVersion { get; set; } = 2;
    public string AssistantMode { get; set; } = nameof(NovaPilot.Core.AssistantMode.Work);
    public int ActiveSlot { get; set; }
    public bool AutoFailover { get; set; }
    public string ConfirmMode { get; set; } = "Smart";
    public int MaxSteps { get; set; } = AppSettings.UnlimitedSteps;
    public int StepDelayMs { get; set; } = 500;
    public int RequestTimeoutSec { get; set; } = 90;
    public double Temperature { get; set; } = 0.2;
    public bool AutoMinimize { get; set; } = true;
    public List<ProfileDto> Profiles { get; set; } = new();
}

public sealed class ProfileDto
{
    public string ProviderId { get; set; } = ProviderPresets.DeepSeekId;
    public string BaseUrl { get; set; } = ProviderPresets.DeepSeekBaseUrl;
    public string Model { get; set; } = ProviderPresets.DeepSeekDefaultModel;
    public bool VisionEnabled { get; set; } = true;
    public string Remark { get; set; } = "";
    public double InputPricePerMillion { get; set; }
    public double OutputPricePerMillion { get; set; }
}

public sealed class SettingsStore
{
    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        WriteIndented = true,
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true,
        Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping,
        DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull
    };

    private readonly ISecretProtector _protector;
    private readonly object _gate = new();
    private AppSettings _current = new AppSettings().Sanitized();
    private Dictionary<string, string> _storedSecrets = new();

    public string DataDirectory { get; }
    public string SettingsPath => Path.Combine(DataDirectory, "settings.json");
    public string SecretsPath => Path.Combine(DataDirectory, "secrets.json");
    public string? LastLoadWarning { get; private set; }

    public SettingsStore(string dataDirectory, ISecretProtector? protector = null)
    {
        DataDirectory = Path.GetFullPath(dataDirectory);
        Directory.CreateDirectory(DataDirectory);
        _protector = protector ?? new DpapiSecretProtector();
    }

    public AppSettings Load()
    {
        lock (_gate)
        {
            LastLoadWarning = null;
            AppSettings settings;
            if (!File.Exists(SettingsPath))
            {
                settings = new AppSettings().Sanitized();
            }
            else
            {
                try
                {
                    var json = File.ReadAllText(SettingsPath, Encoding.UTF8);
                    settings = ReadSettings(json);
                }
                catch (Exception ex) when (ex is JsonException or FormatException or IOException or InvalidOperationException)
                {
                    BackupCorrupt(SettingsPath);
                    LastLoadWarning = $"设置文件读取失败（{ex.Message}），已备份损坏文件并恢复默认设置。";
                    settings = new AppSettings().Sanitized();
                }
            }

            settings = LoadSecrets(settings);
            _current = settings.Sanitized();
            return _current;
        }
    }

    public AppSettings Current
    {
        get { lock (_gate) return _current; }
    }

    public void Save(AppSettings settings)
    {
        lock (_gate)
        {
            var sanitized = settings.Sanitized();
            var old = _current;
            var secrets = new Dictionary<string, string>(_storedSecrets, StringComparer.Ordinal);
            var warnings = new List<string>();

            // 先清理已删除槽位的密钥
            for (var slot = sanitized.ApiProfiles.Count; slot < AppSettings.MaxProfiles; slot++)
            {
                secrets.Remove(slot.ToString());
            }

            for (var slot = 0; slot < sanitized.ApiProfiles.Count; slot++)
            {
                var key = sanitized.ApiProfiles[slot].ApiKey ?? "";
                var oldKey = slot < old.ApiProfiles.Count ? (old.ApiProfiles[slot].ApiKey ?? "") : null;
                var keyId = slot.ToString();
                if (oldKey == key && secrets.ContainsKey(keyId) == !string.IsNullOrEmpty(key))
                {
                    continue;
                }
                if (string.IsNullOrEmpty(key))
                {
                    secrets.Remove(keyId);
                }
                else
                {
                    secrets[keyId] = _protector.Protect(key);
                }
            }

            var dto = ToDto(sanitized);
            var settingsJson = JsonSerializer.Serialize(dto, JsonOptions);
            var secretsJson = JsonSerializer.Serialize(secrets, new JsonSerializerOptions
            {
                WriteIndented = true,
                Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping
            });

            AtomicWrite(SecretsPath, secretsJson);
            AtomicWrite(SettingsPath, settingsJson);
            _storedSecrets = secrets;
            _current = sanitized;
            if (warnings.Count > 0) LastLoadWarning = string.Join(" ", warnings);
        }
    }

    private AppSettings LoadSecrets(AppSettings settings)
    {
        _storedSecrets = new Dictionary<string, string>(StringComparer.Ordinal);
        if (!File.Exists(SecretsPath)) return settings;
        try
        {
            var json = File.ReadAllText(SecretsPath, Encoding.UTF8);
            var parsed = JsonSerializer.Deserialize<Dictionary<string, string>>(json);
            if (parsed != null)
            {
                foreach (var kv in parsed)
                {
                    if (kv.Key is "0" or "1" or "2" or "3" or "4" or "5" && !string.IsNullOrWhiteSpace(kv.Value))
                    {
                        _storedSecrets[kv.Key] = kv.Value;
                    }
                }
            }
        }
        catch (Exception ex) when (ex is JsonException or IOException or NotSupportedException)
        {
            BackupCorrupt(SecretsPath);
            LastLoadWarning = AppendWarning(LastLoadWarning, $"密钥文件读取失败（{ex.Message}），已备份损坏文件，请重新填写 API Key。");
            return settings;
        }

        var result = settings;
        for (var slot = 0; slot < result.ApiProfiles.Count; slot++)
        {
            if (!_storedSecrets.TryGetValue(slot.ToString(), out var stored)) continue;
            if (_protector.TryUnprotect(stored, out var plain, out var error))
            {
                var updated = new List<ApiProfile>(result.ApiProfiles);
                updated[slot] = updated[slot] with { ApiKey = plain };
                result = result with { ApiProfiles = updated };
            }
            else
            {
                LastLoadWarning = AppendWarning(
                    LastLoadWarning,
                    $"第 {slot + 1} 套接口的 API Key 无法解密（{error}），请重新填写。");
            }
        }
        return result;
    }

    private static string AppendWarning(string? existing, string warning) =>
        string.IsNullOrEmpty(existing) ? warning : existing + " " + warning;

    private AppSettings ReadSettings(string json)
    {
        using var doc = JsonDocument.Parse(json);
        var root = doc.RootElement;
        if (root.ValueKind != JsonValueKind.Object) throw new FormatException("设置文件顶层不是 JSON 对象");

        var profiles = new List<ApiProfile>();
        if (TryGet(root, "profiles", out var profilesEl) && profilesEl.ValueKind == JsonValueKind.Array)
        {
            foreach (var el in profilesEl.EnumerateArray().Take(AppSettings.MaxProfiles))
            {
                if (el.ValueKind != JsonValueKind.Object) continue;
                profiles.Add(ReadProfile(el));
            }
        }
        if (profiles.Count == 0) profiles.Add(new ApiProfile());

        var confirmMode = ConfirmMode.Smart;
        var modeRaw = GetString(root, "confirmMode");
        if (!string.IsNullOrWhiteSpace(modeRaw) && Enum.TryParse<ConfirmMode>(modeRaw, true, out var parsedMode))
        {
            confirmMode = parsedMode;
        }

        var assistantMode = AssistantMode.Work;
        var assistantModeRaw = GetString(root, "assistantMode");
        if (!string.IsNullOrWhiteSpace(assistantModeRaw) && Enum.TryParse<AssistantMode>(assistantModeRaw, true, out var parsedAssistantMode))
        {
            assistantMode = parsedAssistantMode;
        }

        var loaded = new AppSettings
        {
            AssistantMode = assistantMode,
            ApiProfiles = profiles,
            ActiveSlot = GetInt(root, "activeSlot", 0),
            AutoFailover = GetBool(root, "autoFailover", false),
            ConfirmMode = confirmMode,
            MaxSteps = GetInt(root, "maxSteps", AppSettings.UnlimitedSteps),
            StepDelayMs = GetInt(root, "stepDelayMs", 500),
            RequestTimeoutSec = GetInt(root, "requestTimeoutSec", 90),
            Temperature = GetDouble(root, "temperature", 0.2),
            AutoMinimize = GetBool(root, "autoMinimize", true)
        };
        return loaded.Sanitized();
    }

    private static ApiProfile ReadProfile(JsonElement el)
    {
        var providerId = GetString(el, "providerId") ?? ProviderPresets.CustomId;
        var preset = ProviderPresets.All.FirstOrDefault(p => p.Id == providerId);
        var baseUrl = GetString(el, "baseUrl") ?? preset?.BaseUrl ?? "";
        var model = GetString(el, "model") ?? preset?.DefaultModels.FirstOrDefault() ?? "";
        return new ApiProfile
        {
            ProviderId = preset?.Id ?? ProviderPresets.CustomId,
            BaseUrl = baseUrl,
            Model = model,
            VisionEnabled = GetBool(el, "visionEnabled", true),
            Remark = GetString(el, "remark") ?? "",
            InputPricePerMillion = GetDouble(el, "inputPricePerMillion", 0),
            OutputPricePerMillion = GetDouble(el, "outputPricePerMillion", 0),
            ApiKey = ""
        };
    }

    private static SettingsDto ToDto(AppSettings settings) => new()
    {
        SchemaVersion = 2,
        AssistantMode = settings.AssistantMode.ToString(),
        ActiveSlot = settings.ActiveSlot,
        AutoFailover = settings.AutoFailover,
        ConfirmMode = settings.ConfirmMode.ToString(),
        MaxSteps = settings.MaxSteps,
        StepDelayMs = settings.StepDelayMs,
        RequestTimeoutSec = settings.RequestTimeoutSec,
        Temperature = settings.Temperature,
        AutoMinimize = settings.AutoMinimize,
        Profiles = settings.ApiProfiles.Select(p => new ProfileDto
        {
            ProviderId = p.ProviderId,
            BaseUrl = p.BaseUrl,
            Model = p.Model,
            VisionEnabled = p.VisionEnabled,
            Remark = p.Remark,
            InputPricePerMillion = p.InputPricePerMillion,
            OutputPricePerMillion = p.OutputPricePerMillion
        }).ToList()
    };

    private static bool TryGet(JsonElement obj, string key, out JsonElement value) =>
        obj.TryGetProperty(key, out value) || obj.TryGetProperty(CamelCase(key), out value);

    private static string CamelCase(string key) => char.ToLowerInvariant(key[0]) + key[1..];

    private static string? GetString(JsonElement obj, string key) =>
        TryGet(obj, key, out var el) && el.ValueKind == JsonValueKind.String ? el.GetString() : null;

    private static int GetInt(JsonElement obj, string key, int fallback)
    {
        if (!TryGet(obj, key, out var el)) return fallback;
        return el.ValueKind switch
        {
            JsonValueKind.Number when el.TryGetInt32(out var i) => i,
            JsonValueKind.Number => (int)Math.Round(el.GetDouble()),
            _ => fallback
        };
    }

    private static double GetDouble(JsonElement obj, string key, double fallback)
    {
        if (!TryGet(obj, key, out var el)) return fallback;
        return el.ValueKind switch
        {
            JsonValueKind.Number => el.GetDouble(),
            JsonValueKind.String when double.TryParse(el.GetString(), System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out var d) => d,
            _ => fallback
        };
    }

    private static bool GetBool(JsonElement obj, string key, bool fallback)
    {
        if (!TryGet(obj, key, out var el)) return fallback;
        return el.ValueKind switch
        {
            JsonValueKind.True => true,
            JsonValueKind.False => false,
            _ => fallback
        };
    }

    private static void AtomicWrite(string path, string content)
    {
        var dir = Path.GetDirectoryName(path)!;
        Directory.CreateDirectory(dir);
        var temp = Path.Combine(dir, "." + Path.GetFileName(path) + "." + Guid.NewGuid().ToString("N") + ".tmp");
        File.WriteAllText(temp, content, new UTF8Encoding(encoderShouldEmitUTF8Identifier: false));
        File.Move(temp, path, overwrite: true);
    }

    private static void BackupCorrupt(string path)
    {
        try
        {
            if (!File.Exists(path)) return;
            var backup = path + ".corrupt-" + DateTime.Now.ToString("yyyyMMdd-HHmmss");
            File.Copy(path, backup, overwrite: true);
        }
        catch
        {
            // 备份失败不影响启动
        }
    }
}