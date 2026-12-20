using System.Text;
using System.Text.Json;
using NovaPilot.Core;
using NovaPilot.Data;

namespace NovaPilot.Tests;

internal static class StorageTests
{
    public static IEnumerable<TestCase> All()
    {
        yield return T("数据目录：显式/环境变量优先并自动创建", AppPaths_Resolve);
        yield return T("DPAPI：密钥加密往返、格式与篡改校验", Dpapi_Roundtrip);
        yield return T("设置存储：无明文落盘、重启回读、删 Key 清理密文", SettingsStore_PersistNoPlaintext);
        yield return T("设置存储：未修改的 Key 不重复加密，删除接口同步清理", SettingsStore_NoReencryptAndRemoveSlot);
        yield return T("设置存储：损坏文件自动备份并恢复默认", SettingsStore_CorruptFallback);
        yield return T("设置存储：最多 6 套接口的落盘限制", SettingsStore_SixProfiles);
        yield return T("会话存储：运行中保存不污染内存状态，重启后标记停止", ConversationStore_RunningSnapshot);
        yield return T("会话存储：排序、40 条上限、标题与损坏备份", ConversationStore_RoundtripAndLimits);
        yield return T("v1.1 会话存储：附图与引用资源随消息保存并回读", ConversationStore_AttachmentsAndAssetRefs);
        yield return T("v1.1 资源库存储：文本/图片保存回读、图片导入、同名清洗与损坏备份", AssetStore_SaveLoadImportAndSanitize);
    }

    private static TestCase T(string name, Action run) => new(name, () => { run(); return Task.CompletedTask; });

    private static void AppPaths_Resolve()
    {
        var explicitDir = Path.Combine(Path.GetTempPath(), "novapilot-tests", "paths-" + Guid.NewGuid().ToString("N")[..8], "nested");
        try
        {
            Assert.False(Directory.Exists(explicitDir), "测试目录初始不应存在");
            var resolved = AppPaths.ResolveDataDirectory(explicitDir);
            Assert.Equal(Path.GetFullPath(explicitDir), resolved, "显式目录返回完整路径");
            Assert.True(Directory.Exists(explicitDir), "显式目录应自动创建");

            var envDir = Path.Combine(Path.GetTempPath(), "novapilot-tests", "env-" + Guid.NewGuid().ToString("N")[..8]);
            var oldEnv = Environment.GetEnvironmentVariable("NOVAPILOT_DATA_DIR");
            try
            {
                Environment.SetEnvironmentVariable("NOVAPILOT_DATA_DIR", envDir);
                var fromEnv = AppPaths.ResolveDataDirectory();
                Assert.Equal(Path.GetFullPath(envDir), fromEnv, "未传参数时读取 NOVAPILOT_DATA_DIR");
                Assert.True(Directory.Exists(envDir), "环境变量目录应自动创建");
            }
            finally
            {
                Environment.SetEnvironmentVariable("NOVAPILOT_DATA_DIR", oldEnv);
                TestUtil.CleanDir(envDir);
            }
        }
        finally
        {
            TestUtil.CleanDir(Path.GetDirectoryName(explicitDir)!);
        }
    }

    private static void Dpapi_Roundtrip()
    {
        var protector = new DpapiSecretProtector();
        Assert.Equal("", protector.Protect(""), "空字符串加密仍为空");
        var encrypted = protector.Protect("sk-secret-中文-🔑");
        Assert.True(encrypted.StartsWith("dpapi:", StringComparison.Ordinal), "密文带 dpapi: 前缀");
        Assert.NotContains("sk-secret", encrypted, "密文不得包含明文");
        Assert.True(protector.TryUnprotect(encrypted, out var plain, out var error), "合法密文应解密成功：" + error);
        Assert.Equal("sk-secret-中文-🔑", plain, "解密结果一致");
        Assert.Equal<object?>(null, error, "成功时无错误");

        Assert.True(protector.TryUnprotect("", out var empty, out _), "空密文视为空");
        Assert.Equal("", empty, "空密文解密为空");

        Assert.False(protector.TryUnprotect("plain:abc", out _, out var badFormat), "无前缀密文应失败");
        Assert.Contains("格式无法识别", badFormat ?? "", "提示格式无法识别");

        Assert.False(protector.TryUnprotect("dpapi:not-base64!!", out _, out var bad64), "非法 Base64 应失败");
        Assert.Contains("Base64", bad64 ?? "", "提示 Base64 非法");

        Assert.False(protector.TryUnprotect("dpapi:AAAA", out _, out var tampered), "伪造密文应无法解密");
        Assert.Contains("DPAPI 解密失败", tampered ?? "", "提示 DPAPI 解密失败");
    }

    private static void SettingsStore_PersistNoPlaintext()
    {
        var dir = TestUtil.NewTempDir("settings-persist");
        try
        {
            var store = new SettingsStore(dir);
            var defaults = store.Load();
            Assert.Equal(1, defaults.ApiProfiles.Count, "首次加载默认 1 套");
            Assert.Equal(ProviderPresets.DeepSeekId, defaults.ActiveProfile.ProviderId, "首次默认 DeepSeek 官方");
            Assert.Equal(0, defaults.MaxSteps, "首次默认无上限步数");
            Assert.Equal<object?>(null, store.LastLoadWarning, "首次加载无警告");

            var updated = defaults
                .WithSlot(0, defaults.Profile(0) with
                {
                    ApiKey = "sk-plain-secret-123",
                    Remark = "官方极速"
                })
                .AddProfile(new ApiProfile
                {
                    ProviderId = ProviderPresets.CustomId,
                    BaseUrl = "http://relay.local/v1",
                    ApiKey = "sk-relay-secret-456",
                    Model = "relay-model",
                    Remark = "中转便宜",
                    VisionEnabled = false
                })
                .SwitchToSlot(1);
            store.Save(updated);

            var settingsJson = TestUtil.ReadUtf8(store.SettingsPath);
            var secretsJson = TestUtil.ReadUtf8(store.SecretsPath);
            Assert.NotContains("sk-plain-secret-123", settingsJson, "settings.json 不得出现明文 Key");
            Assert.NotContains("sk-relay-secret-456", settingsJson, "settings.json 不得出现中转 Key");
            Assert.NotContains("sk-plain-secret-123", secretsJson, "secrets.json 不得出现明文 Key");
            Assert.NotContains("sk-relay-secret-456", secretsJson, "secrets.json 不得出现中转明文");
            Assert.Contains("官方极速", settingsJson, "settings.json 保存备注");
            Assert.Contains("中转便宜", settingsJson, "settings.json 保存第二套备注");
            Assert.Contains("http://relay.local/v1", settingsJson, "settings.json 保存 Base URL");
            Assert.Contains("\"activeSlot\": 1", settingsJson, "settings.json 保存当前接口");
            Assert.Contains("\"dpapi:", secretsJson, "secrets.json 使用 DPAPI 密文");
            using (var doc = JsonDocument.Parse(secretsJson))
            {
                Assert.True(doc.RootElement.TryGetProperty("0", out _), "secrets 含槽位 0");
                Assert.True(doc.RootElement.TryGetProperty("1", out _), "secrets 含槽位 1");
            }

            var reloaded = new SettingsStore(dir).Load();
            Assert.Equal(1, reloaded.ActiveSlot, "重启后当前接口保持");
            Assert.Equal(2, reloaded.ApiProfiles.Count, "重启后接口数量保持");
            Assert.Equal("sk-plain-secret-123", reloaded.Profile(0).ApiKey, "槽位 0 Key 解密回读");
            Assert.Equal("sk-relay-secret-456", reloaded.Profile(1).ApiKey, "槽位 1 Key 解密回读");
            Assert.Equal("官方极速", reloaded.Profile(0).Remark, "备注回读");
            Assert.Equal("中转便宜", reloaded.Profile(1).Remark, "第二套备注回读");
            Assert.False(reloaded.Profile(1).VisionEnabled, "视觉开关回读");
            Assert.Equal("relay-model", reloaded.Profile(1).Model, "模型回读");

            // 清空第二套 Key 后保存：对应密文应删除，槽位 0 保留
            var cleared = reloaded.WithSlot(1, reloaded.Profile(1) with { ApiKey = "" });
            var store2 = new SettingsStore(dir);
            store2.Load();
            store2.Save(cleared);
            var secretsAfter = TestUtil.ReadUtf8(store2.SecretsPath);
            using (var doc = JsonDocument.Parse(secretsAfter))
            {
                Assert.True(doc.RootElement.TryGetProperty("0", out _), "清空槽位 1 后槽位 0 密文保留");
                Assert.False(doc.RootElement.TryGetProperty("1", out _), "清空槽位 1 后对应密文删除");
            }
            var reloaded2 = new SettingsStore(dir).Load();
            Assert.Equal("sk-plain-secret-123", reloaded2.Profile(0).ApiKey, "槽位 0 Key 仍可回读");
            Assert.Equal("", reloaded2.Profile(1).ApiKey, "清空后的槽位 1 不再有 Key");
        }
        finally
        {
            TestUtil.CleanDir(dir);
        }
    }

    private sealed class FakeProtector : ISecretProtector
    {
        public int ProtectCalls { get; private set; }
        public string Protect(string plain)
        {
            ProtectCalls++;
            return "fake:" + Convert.ToBase64String(Encoding.UTF8.GetBytes(plain));
        }
        public bool TryUnprotect(string stored, out string plain, out string? error)
        {
            plain = "";
            error = null;
            if (!stored.StartsWith("fake:", StringComparison.Ordinal)) { error = "bad"; return false; }
            try { plain = Encoding.UTF8.GetString(Convert.FromBase64String(stored[5..])); return true; }
            catch { error = "bad64"; return false; }
        }
    }

    private static void SettingsStore_NoReencryptAndRemoveSlot()
    {
        var dir = TestUtil.NewTempDir("settings-reencrypt");
        try
        {
            var protector = new FakeProtector();
            var store = new SettingsStore(dir, protector);
            var s = store.Load();
            s = s.WithSlot(0, s.Profile(0) with { ApiKey = "key-zero" })
                 .AddProfile(new ApiProfile { ProviderId = "custom", BaseUrl = "https://b.example/v1", Model = "m1", ApiKey = "key-one" })
                 .AddProfile(new ApiProfile { ProviderId = "custom", BaseUrl = "https://c.example/v1", Model = "m2", ApiKey = "key-two" })
                 .SwitchToSlot(1);
            store.Save(s);
            Assert.Equal(3, protector.ProtectCalls, "首次保存加密 3 个 Key");
            var firstSecrets = TestUtil.ReadUtf8(store.SecretsPath);

            store.Save(s);
            Assert.Equal(3, protector.ProtectCalls, "未改动 Key 再次保存不重复加密");
            Assert.Equal(firstSecrets, TestUtil.ReadUtf8(store.SecretsPath), "未改动时密文文件不变");

            // 只改备注与模型，不碰 Key
            var tweak = s.WithSlot(1, s.Profile(1) with { Remark = "中转", Model = "m1-renamed" });
            store.Save(tweak);
            Assert.Equal(3, protector.ProtectCalls, "只改备注/模型不重新加密 Key");

            // 改一个 Key
            var changed = tweak.WithSlot(2, tweak.Profile(2) with { ApiKey = "key-two-new" });
            store.Save(changed);
            Assert.Equal(4, protector.ProtectCalls, "修改的 Key 重新加密");

            // 删除当前接口前的槽位 0：剩余接口的 Key 应能正确迁移到新槽位
            var removed = changed.RemoveProfile(0);
            store.Save(removed);
            Assert.Equal(2, removed.ApiProfiles.Count, "删除后剩 2 套");
            Assert.Equal(0, removed.ActiveSlot, "当前接口槽位随之前移");
            var reloaded = new SettingsStore(dir, protector).Load();
            Assert.Equal(2, reloaded.ApiProfiles.Count, "重启后剩 2 套");
            Assert.Equal("key-one", reloaded.Profile(0).ApiKey, "原槽位 1 的 Key 迁移到槽位 0");
            Assert.Equal("key-two-new", reloaded.Profile(1).ApiKey, "原槽位 2 的 Key 迁移到槽位 1");
            Assert.Equal("中转", reloaded.Profile(0).Remark, "备注随接口迁移");
            Assert.Equal("m1-renamed", reloaded.Profile(0).Model, "模型随接口迁移");

            var secrets = TestUtil.ReadUtf8(store.SecretsPath);
            using var doc = JsonDocument.Parse(secrets);
            Assert.False(doc.RootElement.TryGetProperty("2", out _), "删除多余槽位后 2 号密文应清理");
        }
        finally
        {
            TestUtil.CleanDir(dir);
        }
    }

    private static void SettingsStore_CorruptFallback()
    {
        var dir = TestUtil.NewTempDir("settings-corrupt");
        try
        {
            File.WriteAllText(Path.Combine(dir, "settings.json"), "{ 这不是合法 JSON", Encoding.UTF8);
            var store = new SettingsStore(dir);
            var loaded = store.Load();
            Assert.Equal(ProviderPresets.DeepSeekId, loaded.ActiveProfile.ProviderId, "损坏后恢复默认 DeepSeek");
            Assert.Equal(0, loaded.MaxSteps, "损坏后恢复无上限步数");
            Assert.Contains("设置文件读取失败", store.LastLoadWarning ?? "", "给出设置读取警告");
            Assert.True(Directory.GetFiles(dir, "settings.json.corrupt-*").Length == 1, "损坏的设置文件应备份");
            store.Save(loaded);
            var rewritten = File.ReadAllText(store.SettingsPath);
            Assert.False(rewritten.StartsWith("{ 这", StringComparison.Ordinal), "保存后 settings.json 已重写为合法设置");
            using (JsonDocument.Parse(rewritten)) { }

            // 密钥文件损坏：设置仍可读，Key 为空并给出警告 + 备份
            var s = loaded.WithSlot(0, loaded.Profile(0) with { ApiKey = "sk-to-be-lost", Remark = "保留备注" });
            store.Save(s);
            File.WriteAllText(store.SecretsPath, "{ 坏的 secrets", Encoding.UTF8);
            var store2 = new SettingsStore(dir);
            var loaded2 = store2.Load();
            Assert.Equal("保留备注", loaded2.Profile(0).Remark, "密钥文件损坏不影响其他设置");
            Assert.Equal("", loaded2.Profile(0).ApiKey, "无法解密的密钥留空");
            Assert.Contains("密钥文件读取失败", store2.LastLoadWarning ?? "", "给出密钥读取警告");
            Assert.True(Directory.GetFiles(dir, "secrets.json.corrupt-*").Length == 1, "损坏的密钥文件应备份");
        }
        finally
        {
            TestUtil.CleanDir(dir);
        }
    }

    private static void SettingsStore_SixProfiles()
    {
        var dir = TestUtil.NewTempDir("settings-six");
        try
        {
            var store = new SettingsStore(dir, new FakeProtector());
            var s = store.Load();
            for (var i = 0; i < 8; i++)
            {
                s = s.AddProfile(new ApiProfile
                {
                    ProviderId = "custom",
                    BaseUrl = $"https://relay{i}.example/v1",
                    Model = $"model-{i}",
                    ApiKey = $"key-{i}",
                    Remark = $"接口备注{i}"
                });
            }
            store.Save(s);
            var json = TestUtil.ReadUtf8(store.SettingsPath);
            using (var doc = JsonDocument.Parse(json))
            {
                Assert.Equal(6, doc.RootElement.GetProperty("profiles").GetArrayLength(), "settings.json 最多保存 6 套接口");
            }
            var reloaded = new SettingsStore(dir, new FakeProtector()).Load();
            Assert.Equal(6, reloaded.ApiProfiles.Count, "重启后最多 6 套接口");
            Assert.Equal("接口备注4", reloaded.Profile(5).Remark, "第 6 套为最后添加的有效接口");
            Assert.Equal("key-4", reloaded.Profile(5).ApiKey, "第 6 套 Key 可解密");
        }
        finally
        {
            TestUtil.CleanDir(dir);
        }
    }

    private static void ConversationStore_RunningSnapshot()
    {
        var dir = TestUtil.NewTempDir("conversations-running");
        try
        {
            var store = new ConversationStore(dir);
            var conv = new Conversation { Title = "运行中任务", UpdatedAt = DateTimeOffset.Now };
            conv.Messages.Add(new ChatMessage { Role = MessageRole.User, Content = "帮我操作" });
            var active = new ChatMessage { Role = MessageRole.Assistant, Status = MessageStatus.Running, Content = "" };
            active.Steps.Add(new AgentStep { Index = 1, ActionType = "click", ActionSummary = "左键点击 (1, 2)", Result = "成功", Success = true });
            conv.Messages.Add(active);

            store.SaveAll(new List<Conversation> { conv });

            Assert.Equal(MessageStatus.Running, active.Status, "保存不得改动内存中的 Running 状态");
            Assert.Equal("", active.Content, "保存不得向运行中消息写入中断文案");
            var saved = TestUtil.ReadUtf8(store.FilePath);
            Assert.Contains("\"status\": \"Running\"", saved, "写盘快照保留 Running 状态");
            Assert.NotContains("上次任务运行中意外中断", saved, "保存时不得误写中断文案");
            Assert.Contains("左键点击 (1, 2)", saved, "步骤快照写入文件");

            // 同一 store 加载（模拟重启）：Running 被修复为 Stopped，并补中断文案
            var loaded = new ConversationStore(dir).LoadAll();
            Assert.Equal(1, loaded.Count, "加载 1 条会话");
            var loadedMsg = loaded[0].Messages[1];
            Assert.Equal(MessageStatus.Stopped, loadedMsg.Status, "重启后残留 Running 标记为 Stopped");
            Assert.Contains("上次任务运行中意外中断", loadedMsg.Content, "空内容补中断提示");
            Assert.Equal(1, loadedMsg.Steps.Count, "步骤保留");
            Assert.Equal("成功", loadedMsg.Steps[0].Result, "步骤结果保留");

            // 有内容的中断消息只改状态、不覆盖内容
            var conv2 = new Conversation { Title = "有内容" };
            var runningWithText = new ChatMessage { Role = MessageRole.Assistant, Status = MessageStatus.Running, Content = "已完成一半" };
            conv2.Messages.Add(runningWithText);
            var normalized = ConversationStore.Normalize(new List<Conversation> { conv2 });
            Assert.Equal(MessageStatus.Stopped, normalized[0].Messages[0].Status, "Normalize 改 Running 为 Stopped");
            Assert.Equal("已完成一半", normalized[0].Messages[0].Content, "已有内容不被覆盖");
        }
        finally
        {
            TestUtil.CleanDir(dir);
        }
    }

    private static void ConversationStore_RoundtripAndLimits()
    {
        var dir = TestUtil.NewTempDir("conversations-limits");
        try
        {
            var store = new ConversationStore(dir);
            var baseTime = new DateTimeOffset(2026, 12, 20, 8, 0, 0, TimeSpan.FromHours(8));
            var list = new List<Conversation>();
            for (var i = 0; i < 45; i++)
            {
                var c = new Conversation
                {
                    Title = i == 44 ? "" : $"会话 {i}",
                    CreatedAt = baseTime.AddMinutes(i),
                    UpdatedAt = baseTime.AddMinutes(i)
                };
                c.Messages.Add(new ChatMessage { Role = MessageRole.User, Content = $"内容 {i}" });
                list.Add(c);
            }
            store.SaveAll(list);

            Assert.Equal("", list[44].Title, "保存快照不改内存对象的空标题");
            var json = TestUtil.ReadUtf8(store.FilePath);
            using (var doc = JsonDocument.Parse(json))
            {
                var arr = doc.RootElement.GetProperty("conversations");
                Assert.Equal(40, arr.GetArrayLength(), "写盘最多保留 40 条会话");
                Assert.Equal("新对话", arr[0].GetProperty("title").GetString(), "空标题保存为 新对话");
                Assert.Equal("会话 43", arr[1].GetProperty("title").GetString(), "按更新时间倒序排列");
                Assert.Equal("内容 44", arr[0].GetProperty("messages")[0].GetProperty("content").GetString(), "消息内容保存");
            }

            var loaded = store.LoadAll();
            Assert.Equal(40, loaded.Count, "加载最多 40 条");
            Assert.Equal("会话 43", loaded[1].Title, "加载顺序保持最新在前");
            Assert.Equal(baseTime.AddMinutes(44), loaded[0].UpdatedAt, "最新会话排第一");

            Assert.Equal("新对话", ConversationStore.MakeTitle("   "), "空消息默认标题");
            Assert.Equal("第一行 第二行", ConversationStore.MakeTitle("第一行\n第二行"), "标题换行替换为空格");
            var exactly18 = new string('字', 18);
            Assert.Equal(exactly18, ConversationStore.MakeTitle(exactly18), "18 字标题不截断");
            Assert.Equal(new string('字', 18) + "…", ConversationStore.MakeTitle(new string('字', 25)), "超长标题截断加省略号");

            // 损坏的会话文件：备份并返回空列表
            File.WriteAllText(store.FilePath, "{ 损坏的会话 JSON", Encoding.UTF8);
            var store2 = new ConversationStore(dir);
            var empty = store2.LoadAll();
            Assert.Equal(0, empty.Count, "损坏时返回空列表");
            Assert.Contains("历史会话文件读取失败", store2.LastLoadWarning ?? "", "给出加载警告");
            Assert.True(Directory.GetFiles(dir, "conversations.json.corrupt-*").Length == 1, "损坏会话文件应备份");
        }
        finally
        {
            TestUtil.CleanDir(dir);
        }
    }

    private static void ConversationStore_AttachmentsAndAssetRefs()
    {
        var dir = TestUtil.NewTempDir("conversations-v11");
        try
        {
            var png = TestUtil.WriteTinyPng(dir, "附件.png");
            var store = new ConversationStore(dir);
            var conv = new Conversation { Title = "图片与资源引用" };
            conv.Messages.Add(new ChatMessage
            {
                Role = MessageRole.User,
                Content = "按 @周报模板 参考这张图处理",
                Attachments = new List<AttachmentRef>
                {
                    new() { FileName = "附件.png", LocalPath = png, MimeType = "image/png", Source = "user" }
                },
                ReferencedAssets = new List<AssetReference>
                {
                    new() { Id = "a1", Name = "周报模板" }
                }
            });
            store.SaveAll(new List<Conversation> { conv });
            var json = TestUtil.ReadUtf8(store.FilePath);
            Assert.Contains("\"attachments\"", json, "会话文件包含附件字段");
            Assert.Contains("\"referencedAssets\"", json, "会话文件包含引用资源字段");

            var loaded = store.LoadAll();
            Assert.Equal(1, loaded.Count, "回读 1 条会话");
            var msg = loaded[0].Messages[0];
            Assert.Equal(1, msg.Attachments.Count, "回读 1 个附件");
            Assert.Equal("附件.png", msg.Attachments[0].FileName, "附件文件名保留");
            Assert.Equal(Path.GetFullPath(png), msg.Attachments[0].LocalPath, "附件路径保留");
            Assert.Equal("user", msg.Attachments[0].Source, "附件来源保留");
            Assert.Equal(1, msg.ReferencedAssets.Count, "回读 1 个引用资源");
            Assert.Equal("a1", msg.ReferencedAssets[0].Id, "引用资源 Id 保留");
            Assert.Equal("周报模板", msg.ReferencedAssets[0].Name, "引用资源名保留");

            // 旧版本 JSON 没有 attachments / referencedAssets 时也能正常加载
            var oldStore = new ConversationStore(TestUtil.NewTempDir("conversations-old"));
            File.WriteAllText(oldStore.FilePath, """{"schemaVersion":1,"conversations":[{"id":"c1","title":"旧会话","messages":[{"id":"m1","role":"User","content":"旧消息","status":"Done"}]}]}""", Encoding.UTF8);
            var oldLoaded = oldStore.LoadAll();
            Assert.Equal(1, oldLoaded.Count, "旧格式会话可加载");
            Assert.Equal(0, oldLoaded[0].Messages[0].Attachments.Count, "旧消息附件列表默认为空");
            Assert.Equal(0, oldLoaded[0].Messages[0].ReferencedAssets.Count, "旧消息引用列表默认为空");
        }
        finally
        {
            TestUtil.CleanDir(dir);
        }
    }

    private static void AssetStore_SaveLoadImportAndSanitize()
    {
        var dir = TestUtil.NewTempDir("assets-v11");
        try
        {
            var sourceDir = Path.Combine(dir, "sources");
            var png = TestUtil.WriteTinyPng(sourceDir, "参考 图.png");
            var badFile = Path.Combine(sourceDir, "bad.png");
            File.WriteAllText(badFile, "not image data");
            var store = new AssetStore(dir);

            var imported = store.ImportImage(png);
            Assert.True(File.Exists(imported), "导入的图片应复制到资源库数据目录");
            Assert.True(imported.StartsWith(Path.GetFullPath(store.AssetsDirectory), StringComparison.OrdinalIgnoreCase), "导入图片位于 data/assets 下");
            Assert.True(File.ReadAllBytes(imported).SequenceEqual(File.ReadAllBytes(png)), "导入后文件内容一致");

            var badEx = Assert.Throws<InvalidOperationException>(() => store.ImportImage(badFile), "伪造图片应拒绝导入");
            Assert.Contains("不是有效的图片", badEx.Message, "拒绝原因说明图片无效");
            var missingEx = Assert.Throws<InvalidOperationException>(() => store.ImportImage(Path.Combine(sourceDir, "无.png")), "不存在图片应拒绝导入");
            Assert.Contains("找不到图片文件", missingEx.Message, "不存在提示");

            var now = DateTimeOffset.Now;
            var list = new List<AssetItem>
            {
                new() { Id = "t1", Name = "  周报模板  ", Category = " 写作 ", Kind = AssetKind.Text, Content = new string('字', AssetItem.MaxContentLength + 50), CreatedAt = now, UpdatedAt = now },
                new() { Id = "t2", Name = "周报模板", Category = "重复", Kind = AssetKind.Text, Content = "重复项应被丢弃", CreatedAt = now, UpdatedAt = now.AddMinutes(1) },
                new() { Id = "i1", Name = "封面参考", Category = "设计", Kind = AssetKind.Image, Content = "蓝色科技风", ImagePath = imported, CreatedAt = now, UpdatedAt = now.AddMinutes(2) },
                new() { Id = "empty", Name = "   ", Kind = AssetKind.Text, Content = "自动命名" }
            };
            store.SaveAll(list);
            var json = TestUtil.ReadUtf8(store.FilePath);
            Assert.Contains("\"schemaVersion\": 1", json, "资源库文件含 schemaVersion");
            Assert.Contains("\"kind\": \"Image\"", json, "资源类型以字符串保存");

            var loaded = store.LoadAll();
            Assert.Equal(3, loaded.Count, "同名去重 + 空名称自动命名，共 3 项");
            Assert.Equal("封面参考", loaded[0].Name, "按更新时间倒序，最新图片资源在前");
            Assert.Equal(AssetKind.Image, loaded[0].Kind, "图片资源类型保留");
            Assert.Equal(imported, loaded[0].ImagePath, "图片路径保留");
            Assert.True(loaded[0].HasImage, "图片文件存在时 HasImage 为真");
            Assert.Equal("图片 · 设计", loaded[0].DisplayMeta, "DisplayMeta 组合类型与分类");
            var text = loaded.First(a => a.Id == "t1");
            Assert.Equal("周报模板", text.Name, "名称去除首尾空白");
            Assert.Equal("写作", text.Category, "分类去除首尾空白");
            Assert.Equal(AssetItem.MaxContentLength, text.Content.Length, "超长正文截断到上限");
            Assert.False(loaded.Any(a => a.Id == "t2"), "同名重复资源被丢弃");
            Assert.True(loaded.Any(a => a.Name == "未命名资源"), "空名称自动命名为未命名资源");

            // 损坏文件：备份并返回空资源库
            File.WriteAllText(store.FilePath, "{ 损坏的资源库 JSON", Encoding.UTF8);
            var store2 = new AssetStore(dir);
            var empty = store2.LoadAll();
            Assert.Equal(0, empty.Count, "损坏的资源库返回空列表");
            Assert.Contains("资源库文件读取失败", store2.LastLoadWarning ?? "", "给出资源库损坏警告");
            Assert.True(Directory.GetFiles(dir, "assets.json.corrupt-*").Length == 1, "损坏资源库文件应备份");
        }
        finally
        {
            TestUtil.CleanDir(dir);
        }
    }
}