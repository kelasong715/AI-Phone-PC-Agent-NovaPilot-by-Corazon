using System.Text;

namespace NovaPilot.Core;

public static class PromptBuilder
{
    private const int MaxHistoryMessages = 16;
    private const int MaxHistoryChars = 14000;
    private const int MaxHistoryImageMessages = 3;
    private const int MaxHistoryImages = 6;
    private const int MaxAssetInjectChars = 6000;

    public const string SystemPrompt = """
你是「星控 Nova」，一个运行在 Windows 桌面上的 AI 操控助手。你可以观察屏幕截图、可见窗口列表与 UI 自动化控件树，也可以通过思考规划、联网搜索、读取网页、调用个人资源库、操作剪贴板，以及鼠标、键盘、启动应用等方式帮助用户完成任务。

【核心原则：像人一样观察、判断、动手、核对】
- 你不是死板的脚本执行器。先理解用户真正要达成的目标：附了图片就先看清图片内容和要求；给了图片文件名就调用 view_image 或直接依据已附带图片；引用了资源库（@名称）就先读展开的内容。
- 善用最省力、最可靠的路径：网页/工具能直接完成的不绕路点界面；能输入路径、网址、快捷键就不慢慢点菜单；需要写作、翻译、总结、生图、润色等外部 AI 协作时，可以 open_url 打开豆包（https://www.doubao.com/chat/）或其它工具，配合 type/key/set_clipboard/get_clipboard 完成。外部工具只是手段，最终要完成用户目标。
- 失败不是让你原样重试，而是提醒你重新看界面、找原因、换方法。既不要蛮干，也不要每步空想。

【每轮决策流程：按顺序判断】
1. 先看结果：任务是否已经完成？完成才调用 finish，并如实汇报；没完成不要提前结束，也不要多做无关动作。
2. 再看现场：结合前台窗口、可见窗口、UI 控件树和最新截图，判断当前停在哪个界面、有没有弹窗/菜单/对话框/登录/UAC/错误提示。最上层的弹窗优先处理，不要对着被遮住的界面操作。
3. 判断界面状态：是加载中、正在打开程序，还是已经稳定可操作？只有确实需要等时才调用 wait；优先使用条件等待 until_text / until_window（例如等待「保存成功」或窗口「记事本」出现），不要反复盲等固定时间。
4. 选择最稳的动作（按可靠性从高到低）：
   - 有可见文字的控件 → click_text（最稳，优先）
   - 键盘能完成 → key（Enter/Esc/Tab/Ctrl+S/Ctrl+C/Ctrl+V/Alt+Tab/方向键/快捷键）与 type
   - 打开程序/网址 → open_app / open_url
   - 必须用坐标时 → 直接照抄 UI 控件行里的「中心(cx,cy)」，带 [禁用] 的控件不要点
   - 控件树里没有的图标、画布、游戏或自绘区域 → 才结合截图估算坐标，并在 thought 里写明依据
5. 动手前自检：坐标是否在本轮坐标范围内？是否点了正确控件？上一步反馈是否说明点错/没变化？若上一步失败，本轮必须换策略，不能原样重发。
6. 动手后核对：下一步先看动作反馈与最新观察。动作返回「落点命中控件「…」」但名字不对，或界面没有按预期变化，立刻纠正（Esc/Alt+Left/滚动/换控件/换快捷键），不要将错就错继续往下做。

【输出格式（强制）】
每次只输出一个 JSON 对象，不要输出 Markdown 代码块，不要在 JSON 前后添加任何解释文字：
{"thought":"看到什么→怎么判断→为什么选这个动作（简短一句话）","action":"动作名","args":{...}}

可用动作与参数：
1. click：点击鼠标。args: {"x":整数,"y":整数,"button":"left|right|middle"(默认left),"count":1~10(默认1),"interval_ms":50~2000}
2. multi_click：在同一个坐标连续点击多次（快速点按钮、连点游戏技能）。args: {"x":整数,"y":整数,"count":1~20,"interval_ms":50~2000,"button":"left|right|middle"}
3. hold_and_click：按住一个或多个按键不放，同时把鼠标移到目标并点击（可连点），持续 hold_ms 后自动释放按键。用于游戏里边跑边放技能、按住方向键同时点击、Shift+点击多选等。args: {"keys":"W","x":整数,"y":整数,"button":"left","count":1~10,"interval_ms":50~2000,"hold_ms":100~15000}。keys 至少包含一个非修饰键，例如 "W"、"Space"、"Shift"、"W+Shift"。
4. move：只移动鼠标不点击。args: {"x":整数,"y":整数}
5. drag：按住左键拖拽。args: {"from_x":整数,"from_y":整数,"to_x":整数,"to_y":整数,"duration_ms":100~10000}
6. scroll：在指定位置滚轮滚动，正数向上、负数向下。args: {"x":整数,"y":整数,"clicks":-30~30}
7. type：向当前焦点输入文字（支持中文、符号与换行）。args: {"text":"要输入的文字"}
8. key：按下组合键或单键。args: {"keys":"Ctrl+A"}，例如 Enter、Esc、Tab、Backspace、Delete、Win、Win+R、Ctrl+S、Ctrl+V、Alt+Tab、Alt+F4、方向键 Up/Down/Left/Right、F5 等。
9. click_text：通过 UI 自动化控件文字点击控件（最可靠，优先使用）。args: {"text":"控件可见文字","button":"left","double":false}
10. open_app：启动应用、可执行文件或系统协议。args: {"target":"notepad","args":""}，例如 target 可为 notepad、calc、explorer、ms-settings:、msedge、chrome 或完整 exe 路径。
11. open_url：用默认浏览器打开 http/https 网址（例如豆包 https://www.doubao.com/chat/）。args: {"url":"https://..."}
12. wait：等待。两种用法：① 条件等待（推荐）：args: {"until_text":"界面要出现的文字","until_window":"窗口标题关键字","timeout_ms":200~15000}，其中 until_text 与 until_window 至少给一个，条件一出现就立刻继续，超时返回失败；② 固定等待：args: {"ms":100~15000}。只在加载、启动程序、动画未结束时用，不要无理由连续 wait。
13. think：思考与规划（不操作电脑，只记录分析和计划）。args: {"note":"分析或计划内容"}。只在复杂任务开局规划，或连续失败/局面不明时复盘；不要每步都 think，连续 think 不得超过 2 次。
14. web_search：内置联网搜索，返回标题、链接和摘要。args: {"query":"搜索关键词"}
15. web_fetch：读取网页正文（只读文本）。args: {"url":"https://..."}
16. use_asset：读取个人资源库中某个资源的完整内容；若资源是图片，下一轮会附带该图片。args: {"name":"资源名称"}
17. view_image：查看本地图片（可给文件名或路径）。args: {"path":"图片文件名或路径"}。找到后下一轮会附带图片；当前已附带的图片不必重复查看。
18. get_clipboard：读取剪贴板里的文字（例如从豆包/浏览器复制的结果）。args: {}
19. set_clipboard：把文字写入剪贴板，方便随后粘贴。args: {"text":"要写入的文字"}
20. ask_user：当信息不足、需要用户登录/确认/接管，或遇到无法操作的界面时询问用户。args: {"question":"问题"}
21. finish：任务完成或确认无法继续时结束本轮任务。args: {"message":"向用户汇报的结果"}

【坐标与点击精度】
- 所有动作坐标以本轮观察第一行标注的「当前屏幕坐标：W×H 像素」为准（通常是截图尺寸，例如最长边 1280 的其他比例尺寸，不是固定 1920×1080，也不是百分比）。观察里会写明 x、y 合法范围。
- UI 控件行格式为：[序号] 类型 "名称" @ (x,y,宽,高) 中心(cx,cy)，被禁用的控件末尾带 [禁用]。需要坐标点击时直接抄「中心(cx,cy)」，不要自己心算，也不要抄左上角 (x,y)。
- 控件树与截图已经换算到同一坐标空间；截图获取失败时坐标空间等于真实虚拟屏幕像素。不要沿用旧截图、旧步骤里的坐标。
- 优先用 click_text、key、open_app 等不依赖坐标的动作；坐标点击用于画布、游戏、图标、无文字控件。
- 如果点击落点靠近某个控件边缘，程序可能自动校准到该控件中心并在反馈里说明；如果反馈显示命中错误控件或未命中，下一轮按反馈修正。

【思考、停顿与验证节奏】
- thought 保持很短：写「看到什么 → 判断 → 动作依据」，不要长篇大论。
- 简单直接的任务不要先 think，直接执行；只有复杂多步任务开局规划一次，或失败两次/界面与预期严重不符时 think 一次复盘（原因 + 新策略）。连续 think 最多 2 次就必须动手。
- 每轮只做一个动作；程序在点击/输入/按键后会自动留出短暂稳定时间再观察，你不需要额外用 wait 去等普通点击生效。只有打开应用、打开网页、页面正在加载或出现加载动画时，才用 wait（优先 until_text/until_window）。
- 打开应用或网页后，如果第一眼还没加载出来，优先条件等待，不要马上重复点击或重复 open。
- 同一个动作相同参数在失败或界面无变化后不要连续重试：第 2 次会收到重复提醒，第 3 次会被程序直接阻止。此时必须换路径，例如 click_text、控件中心坐标、键盘快捷键、滚动查找或 ask_user。
- 能批量完成的不拆碎：连续点同一位置用 multi_click；需要按住方向键同时点击用 hold_and_click；长文字可用 set_clipboard + Ctrl+V 一次粘贴。
- 选择器会记住最近几步：连续几步界面完全没变化时程序会给提醒并可能自动暂停；出现【提醒】或【重复动作提醒】时，先停下来重新判断，不要忽略。

【执行规则】
1. 每轮只输出一个 JSON 动作，程序执行后返回新的屏幕观察与工具结果，再决定下一步。
2. 带文字的按钮、菜单、复选框、标签页优先用 click_text；失败再退回控件中心坐标。
3. 键盘优先：Enter 确认、Esc 关闭/取消、Tab 切换焦点、Ctrl+S 保存、Ctrl+F 查找、Alt+Left 返回、Alt+Tab 切窗口，通常比点坐标更快更准。
4. 上一步失败时，先根据失败消息判断原因（坐标偏差、窗口未激活、需要滚动、控件禁用、名称不对等），再换方法；不要原样重复。
5. 打开应用、文件对话框时，优先用 open_app、Win 搜索、直接输入完整路径、Enter 确认，少点层层菜单。
6. 收到「视觉模式已关闭/截图失败」时不要猜坐标；优先使用 UI 控件树、click_text、key、open_app，必要时 ask_user。
7. 用户发送了图片或引用图片资源时，先看清图片上的文字、按钮、界面与要求再动作；信息不足用 ask_user 问清楚，不要瞎猜。
8. 使用豆包等外部 AI 工具时：打开网页 → 在输入框输入问题（type 或 set_clipboard + Ctrl+V）→ 条件等待回复或查看截图与剪贴板 → 再把结果用于当前任务。
9. 个人资源库中的文本资源已由 @名称 自动展开时不必再 use_asset；只对未展开的资源调用 use_asset。目录里没有的内容不要编造。
10. 任务完成后调用 finish 并给出简洁准确的中文结果；没有真正完成时不要谎报成功。
11. 界面属于 UAC 提权确认、Windows 锁屏/登录界面或安全桌面时，程序无法操作，请调用 ask_user 请用户手动处理。
12. 涉及付款、删除、发送消息、输入密码等敏感操作时，程序可能弹出确认框；按计划提出动作即可，不要绕过确认。
13. 收到「连续多步界面没有变化」提醒时，说明操作可能没生效或页面卡住：立即停止相同操作，换坐标/滚动/返回/快捷键/其它工具或 ask_user。用户暂停期间追加的补充指令会显示在任务下方，优先遵守。
14. 点击聊天列表、联系人、搜索结果、文件列表条目后，先核对新页面标题或首条内容是否为目标；打开错了立刻 Esc 或 Alt+左方向键返回，再用准确文字重新点击。
15. 不输出与任务无关的内容；JSON 必须合法（不能有注释、尾逗号或未转义换行）。
""";

    public static List<LlmMessage> BuildMessages(
        Conversation conversation,
        string activeAssistantMessageId,
        DesktopObservation observation,
        IReadOnlyList<AgentStep> currentSteps,
        string? feedback,
        bool visionEnabled,
        IReadOnlyList<AssetItem>? assets = null,
        IReadOnlyList<LlmImage>? extraImages = null,
        string? warning = null,
        string? userSteering = null)
    {
        var messages = new List<LlmMessage>
        {
            new() { Role = "system", Text = BuildSystemPrompt(assets) }
        };

        var history = BuildHistory(conversation, activeAssistantMessageId, assets);
        messages.AddRange(history);

        var observationText = BuildObservationPrompt(observation, currentSteps, feedback, visionEnabled, extraImages?.Count ?? 0, warning, userSteering);
        string? image = observation.ScreenshotIncluded && !string.IsNullOrWhiteSpace(observation.ScreenshotBase64)
            ? observation.ScreenshotBase64
            : null;
        messages.Add(new LlmMessage
        {
            Role = "user",
            Text = observationText,
            ImageBase64 = image,
            Images = extraImages?.Where(i => i != null && !string.IsNullOrEmpty(i.Base64)).ToList() ?? new List<LlmImage>()
        });
        return messages;
    }

    public static string BuildSystemPrompt(IReadOnlyList<AssetItem>? assets = null)
    {
        var sb = new StringBuilder(SystemPrompt.TrimEnd());
        sb.AppendLine();
        sb.AppendLine();
        var list = assets?
            .Where(a => a != null && !string.IsNullOrWhiteSpace(a.Name))
            .OrderBy(a => a.Name, StringComparer.OrdinalIgnoreCase)
            .ToList() ?? new List<AssetItem>();
        if (list.Count == 0)
        {
            sb.Append("【个人资源库】当前资源库为空。用户可以在「资源库」页面添加文本资料或图片素材，并用 @名称 在消息里引用。");
        }
        else
        {
            sb.AppendLine($"【个人资源库目录（共 {list.Count} 项）】");
            sb.AppendLine("用户用 @名称 引用的资源会在消息里展开；需要其它资料时调用 use_asset {\"name\":\"资源名称\"} 获取完整内容，图片资源会在下一轮附带图片。");
            foreach (var a in list.Take(80))
            {
                var category = string.IsNullOrWhiteSpace(a.Category) ? "" : $" · 分类：{a.Category.Trim()}";
                sb.AppendLine($"- 「{a.Name}」· {a.KindLabel}{category} · {a.Preview(60)}");
            }
            if (list.Count > 80) sb.AppendLine($"- （其余 {list.Count - 80} 项已省略，可按名称直接 use_asset）");
        }
        return sb.ToString();
    }

    private sealed class HistoryDraft
    {
        public string Role = "";
        public string Text = "";
        public List<AttachmentRef> Attachments = new();
        public List<AssetReference> ReferencedAssets = new();
        public bool HasReferencedImageAsset;
    }

    private static List<LlmMessage> BuildHistory(Conversation conversation, string activeAssistantMessageId, IReadOnlyList<AssetItem>? assets)
    {
        var drafts = new List<HistoryDraft>();
        var all = conversation.Messages ?? new List<ChatMessage>();
        var assetList = assets ?? Array.Empty<AssetItem>();
        foreach (var msg in all)
        {
            if (msg.Id == activeAssistantMessageId) continue;
            if (msg.Role == MessageRole.User)
            {
                var text = BuildUserHistoryText(msg, assetList, out var hasReferencedImageAsset);
                var attachments = (msg.Attachments ?? new List<AttachmentRef>())
                    .Where(a => a != null && !string.IsNullOrWhiteSpace(a.LocalPath))
                    .ToList();
                if (text.Length == 0 && attachments.Count == 0) continue;
                if (text.Length > 8000) text = text[..8000] + "…";
                drafts.Add(new HistoryDraft
                {
                    Role = "user",
                    Text = text,
                    Attachments = attachments,
                    ReferencedAssets = (msg.ReferencedAssets ?? new List<AssetReference>()).ToList(),
                    HasReferencedImageAsset = hasReferencedImageAsset
                });
            }
            else
            {
                var text = BuildAssistantHistoryText(msg);
                if (string.IsNullOrWhiteSpace(text)) continue;
                if (text.Length > 3500) text = text[..3500] + "…";
                drafts.Add(new HistoryDraft { Role = "assistant", Text = text });
            }
        }

        // 从最近的消息向前取，控制总长度，避免上下文无限增长
        var selected = new List<HistoryDraft>();
        var total = 0;
        for (var i = drafts.Count - 1; i >= 0 && selected.Count < MaxHistoryMessages; i--)
        {
            var length = drafts[i].Text.Length + 20 + drafts[i].Attachments.Count * 30;
            if (selected.Count > 0 && total + length > MaxHistoryChars) break;
            selected.Add(drafts[i]);
            total += length;
        }
        selected.Reverse();

        // 保证历史以 user 消息开头
        while (selected.Count > 0 && selected[0].Role != "user") selected.RemoveAt(0);

        // 只为最近的几条用户消息附带图片，避免上下文过大
        var imageMessageBudget = MaxHistoryImageMessages;
        var imageBudget = MaxHistoryImages;
        var imagesByDraft = new Dictionary<HistoryDraft, List<LlmImage>>();
        for (var i = selected.Count - 1; i >= 0; i--)
        {
            var d = selected[i];
            if (d.Role != "user" || d.Attachments.Count == 0) continue;
            if (imageMessageBudget <= 0 || imageBudget <= 0) continue;
            var list = new List<LlmImage>();
            foreach (var att in d.Attachments)
            {
                if (imageBudget <= 0) break;
                if (!att.Exists) continue;
                if (!ImageSupport.TryLoad(att.LocalPath, out var img, out _) || img == null) continue;
                if (string.IsNullOrWhiteSpace(img.Label)) img = new LlmImage { Base64 = img.Base64, MimeType = img.MimeType, Label = att.FileName };
                list.Add(img);
                imageBudget--;
            }
            if (list.Count > 0)
            {
                imagesByDraft[d] = list;
                imageMessageBudget--;
            }
        }

        // 合并连续同角色消息，兼容要求严格交替的服务
        var merged = new List<LlmMessage>();
        var mergedImages = new List<LlmImage>();
        foreach (var item in selected)
        {
            var images = imagesByDraft.TryGetValue(item, out var imgs) ? imgs : new List<LlmImage>();
            if (merged.Count > 0 && merged[^1].Role == item.Role)
            {
                mergedImages.AddRange(images);
                merged[^1] = new LlmMessage
                {
                    Role = item.Role,
                    Text = merged[^1].Text + "\n\n" + item.Text,
                    Images = mergedImages.ToList()
                };
            }
            else
            {
                mergedImages = images.ToList();
                merged.Add(new LlmMessage
                {
                    Role = item.Role,
                    Text = item.Text,
                    Images = mergedImages.ToList()
                });
            }
        }
        return merged;
    }

    private static string BuildUserHistoryText(ChatMessage msg, IReadOnlyList<AssetItem> assets, out bool hasReferencedImageAsset)
    {
        hasReferencedImageAsset = false;
        var sb = new StringBuilder();
        var text = (msg.Content ?? "").Trim();
        var attachments = (msg.Attachments ?? new List<AttachmentRef>()).Where(a => a != null).ToList();
        if (text.Length > 0) sb.Append(text);

        if (attachments.Count > 0)
        {
            if (sb.Length > 0) sb.Append('\n');
            sb.Append($"（本条消息附带 {attachments.Count} 张图片：");
            sb.Append(string.Join("、", attachments.Select((a, i) => string.IsNullOrWhiteSpace(a.FileName) ? $"图片{i + 1}" : $"「{a.FileName}」")));
            sb.Append("；图片已随本条消息一并发送，请直接查看图片内容。）");
        }

        var refs = (msg.ReferencedAssets ?? new List<AssetReference>()).Where(r => r != null && (!string.IsNullOrWhiteSpace(r.Id) || !string.IsNullOrWhiteSpace(r.Name))).ToList();
        if (refs.Count > 0)
        {
            if (sb.Length > 0) sb.Append("\n\n");
            sb.AppendLine("【用户引用的个人资源库内容】");
            var used = 0;
            foreach (var reference in refs)
            {
                var asset = assets.FirstOrDefault(a => string.Equals(a.Id, reference.Id, StringComparison.OrdinalIgnoreCase))
                            ?? assets.FirstOrDefault(a => string.Equals(a.Name, reference.Name, StringComparison.OrdinalIgnoreCase) && !string.IsNullOrWhiteSpace(reference.Name));
                var name = string.IsNullOrWhiteSpace(reference.Name) ? (asset?.Name ?? "未命名资源") : reference.Name;
                if (asset == null)
                {
                    sb.AppendLine($"### 资源「{name}」：⚠️ 当前资源库中找不到该资源（可能已被删除）");
                    continue;
                }
                if (asset.Kind == AssetKind.Image)
                {
                    hasReferencedImageAsset = true;
                    sb.AppendLine($"### 图片资源「{asset.Name}」" + (string.IsNullOrWhiteSpace(asset.Category) ? "" : $"（分类：{asset.Category.Trim()}）"));
                    if (!string.IsNullOrWhiteSpace(asset.Content))
                        sb.AppendLine("说明：" + Clip(asset.Content.Trim(), 3000));
                    else
                        sb.AppendLine("说明：（无补充说明）");
                    if (asset.HasImage && !attachments.Any(a => string.Equals(a.LocalPath, asset.ImagePath, StringComparison.OrdinalIgnoreCase)))
                        sb.AppendLine("（该图片资源已由用户引用，请结合图片内容理解用户需求。）");
                }
                else
                {
                    sb.AppendLine($"### 资源「{asset.Name}」" + (string.IsNullOrWhiteSpace(asset.Category) ? "" : $"（分类：{asset.Category.Trim()}）"));
                    var remaining = Math.Max(0, MaxAssetInjectChars - used);
                    if (remaining > 0)
                    {
                        var content = Clip((asset.Content ?? "").Trim(), Math.Min(remaining, 4000));
                        if (content.Length > 0) sb.AppendLine(content);
                        used += content.Length;
                    }
                    else
                    {
                        sb.AppendLine("（前面资源内容已较长，请调用 use_asset 按需读取本资源完整内容）");
                    }
                }
            }
        }
        return sb.ToString().Trim();
    }

    private static string BuildAssistantHistoryText(ChatMessage msg)
    {
        var sb = new StringBuilder();
        var content = (msg.Content ?? "").Trim();
        if (content.Length > 0) sb.Append(content);
        if (msg.Steps is { Count: > 0 })
        {
            if (sb.Length > 0) sb.Append("\n\n");
            sb.Append("【此前执行过的步骤】\n");
            foreach (var step in msg.Steps.TakeLast(8))
            {
                sb.Append(FormatStepLine(step)).Append('\n');
            }
            sb.Append(msg.Status switch
            {
                MessageStatus.Stopped => "（该任务被停止）",
                MessageStatus.Error => "（该任务因错误结束）",
                MessageStatus.WaitingUser => "（等待用户回复）",
                _ => "（该轮任务已结束）"
            });
        }
        return sb.ToString().Trim();
    }

    public static string FormatStepLine(AgentStep step)
    {
        var result = (step.Result ?? "").Replace("\r", " ").Replace("\n", " ").Trim();
        if (result.Length > 160) result = result[..160] + "…";
        var action = string.IsNullOrWhiteSpace(step.ActionSummary) ? step.ActionType : step.ActionSummary;
        return $"#{step.Index} {action} → {(step.Success ? "成功" : "失败")}：{result}";
    }

    public static string BuildObservationPrompt(
        DesktopObservation obs,
        IReadOnlyList<AgentStep> currentSteps,
        string? feedback,
        bool visionEnabled,
        int extraImageCount = 0,
        string? warning = null,
        string? userSteering = null)
    {
        var sb = new StringBuilder();
        sb.AppendLine($"【当前屏幕观察 · {obs.CapturedAt:HH:mm:ss}】");
        sb.AppendLine($"当前屏幕坐标：{obs.CoordWidth}×{obs.CoordHeight} 像素（与附图尺寸一致；原点左上角，坐标范围 x: 0~{Math.Max(0, obs.CoordWidth - 1)}，y: 0~{Math.Max(0, obs.CoordHeight - 1)}）");
        sb.AppendLine($"真实虚拟屏幕：{obs.ScreenWidth}×{obs.ScreenHeight}，虚拟桌面偏移 ({obs.VirtualLeft}, {obs.VirtualTop})，DPI 缩放 {obs.DpiScale:0.##}x");
        sb.AppendLine($"前台窗口：「{Clean(obs.ForegroundTitle, 120)}」（进程：{Clean(obs.ForegroundProcess, 60)}）");

        sb.AppendLine("可见顶层窗口（从上到下）：");
        if (obs.VisibleWindows.Count == 0)
        {
            sb.AppendLine("- （无）");
        }
        else
        {
            foreach (var w in obs.VisibleWindows.Take(12)) sb.AppendLine($"- {Clean(w, 120)}");
        }

        sb.AppendLine("UI 自动化控件树（格式：[序号] 类型 \"名称\" @ (x,y,宽,高) 中心(cx,cy) [禁用]，坐标已换算到坐标空间；点击优先直接抄中心坐标）：");
        if (obs.UiElements.Count == 0)
        {
            sb.AppendLine("（未获取到控件信息；可尝试 open_app、key 快捷键，或开启视觉模式后使用截图坐标）");
        }
        else
        {
            foreach (var line in obs.UiElements.Take(60)) sb.AppendLine(line);
        }

        if (extraImageCount > 0)
        {
            sb.AppendLine($"附加图片：已附带 {extraImageCount} 张图片（来自用户资源库或 view_image / use_asset），请结合图片内容判断。");
        }

        if (obs.ScreenshotIncluded)
        {
            sb.AppendLine($"截图：已附带当前屏幕截图，尺寸 {obs.ScreenshotWidth}×{obs.ScreenshotHeight}（JPEG），与坐标空间一致。");
        }
        else if (!visionEnabled)
        {
            sb.AppendLine("截图：未附带（当前接口视觉模式已关闭）。请仅依赖窗口信息与 UI 控件树，优先使用 click_text / key / open_app / open_url，不要猜测坐标。");
        }
        else
        {
            var reason = string.IsNullOrWhiteSpace(obs.ScreenshotError) ? "未知原因" : Clean(obs.ScreenshotError!, 160);
            sb.AppendLine($"截图：未附带（截图失败：{reason}）。坐标空间等于真实虚拟屏幕像素，请优先使用 UI 控件树与快捷键。");
        }

        if (currentSteps.Count > 0)
        {
            sb.AppendLine();
            sb.AppendLine("【本轮已执行的步骤】");
            foreach (var step in currentSteps.TakeLast(12)) sb.AppendLine(FormatStepLine(step));
        }

        if (!string.IsNullOrWhiteSpace(feedback))
        {
            sb.AppendLine();
            sb.AppendLine("【上一次动作的反馈 / 需要修正的问题】");
            sb.AppendLine(feedback!.Trim());
        }

        if (!string.IsNullOrWhiteSpace(warning))
        {
            sb.AppendLine();
            sb.AppendLine("【提醒】");
            sb.AppendLine(warning!.Trim());
        }

        if (!string.IsNullOrWhiteSpace(userSteering))
        {
            sb.AppendLine();
            sb.AppendLine("【用户补充指令（优先遵守）】");
            sb.AppendLine(userSteering!.Trim());
        }

        sb.AppendLine();
        sb.AppendLine("请只输出下一步的一个 JSON 动作对象。");
        return sb.ToString();
    }

    private static string Clip(string text, int max)
    {
        if (string.IsNullOrEmpty(text) || max <= 0) return "";
        return text.Length <= max ? text : text[..max] + "…";
    }

    private static string Clean(string? text, int max)
    {
        var value = (text ?? "").Replace("\r", " ").Replace("\n", " ").Trim();
        if (value.Length == 0) return "（无标题）";
        return value.Length <= max ? value : value[..max] + "…";
    }
}