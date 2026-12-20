namespace NovaPilot.Core;

public sealed record RiskAssessment(bool NeedsConfirmation, string Reason)
{
    public static readonly RiskAssessment Safe = new(false, "");
    public static RiskAssessment Confirm(string reason) => new(true, reason);
}

/// <summary>
/// 三档确认策略：
///  - 智能确认（默认）：支付/银行/密码等敏感界面、危险快捷键、系统工具、不安全网址前确认；
///  - 全自动：全部直接执行；
///  - 逐步确认：除 wait / finish / ask_user 外的所有操作都先确认。
/// </summary>
public static class SafetyPolicy
{
    /// <summary>出现在前台窗口标题 / 可见窗口标题中的敏感场景词。</summary>
    private static readonly string[] SensitiveTitleKeywords =
    {
        "支付", "付款", "收银台", "转账", "汇款", "提现", "充值", "钱包", "余额", "银行卡", "信用卡",
        "购买", "下单", "订单", "结算", "结账", "删除", "格式化", "卸载", "恢复出厂", "永久删除",
        "密码", "验证码", "授权", "账户安全", "注销",
        "payment", "checkout", "purchase", "transfer money", "bank account", "banking",
        "delete", "format disk", "uninstall", "factory reset", "password", "passcode",
        "credit card", "confirm order", "place order"
    };

    /// <summary>只有出现在 UI 控件名称中才算强敏感短语（避免网页上普通文字误报）。</summary>
    private static readonly string[] StrongPhrases =
    {
        "确认支付", "立即支付", "去支付", "确认付款", "立即付款", "确认转账", "确认下单",
        "提交订单", "确认订单", "确认删除", "永久删除", "删除文件", "清空回收站", "清空对话",
        "恢复出厂", "确认卸载", "确认格式化", "发送消息", "确认发送", "确认提交", "提交表单",
        "确认授权", "输入密码", "支付密码", "确认注销", "确认退出", "退出登录", "立即购买",
        "confirm payment", "pay now", "place order", "confirm order", "confirm delete",
        "delete permanently", "send message", "confirm send", "confirm submit", "factory reset"
    };

    private static readonly string[] SensitiveProcessHints =
    {
        "bank", "alipay", "unionpay", "wallet", "payment", "paypal", "ebank", "icbc", "ccb",
        "abc", "boc", "cmb", "psbc", "banking", "证券", "股票", "交易", "支付", "银行"
    };

    private static readonly string[] ChatMailProcesses =
    {
        "wechat", "weixin", "qq", "telegram", "discord", "outlook", "thunderbird", "mail"
    };

    private static readonly string[] PasswordHints =
    {
        "密码", "支付密码", "password", "passcode", "pin码", "pin 码", "安全码", "cvv"
    };

    public static RiskAssessment Assess(AgentDecision decision, DesktopObservation? observation, ConfirmMode mode)
    {
        if (decision.Action is AgentActions.Wait or AgentActions.Finish or AgentActions.AskUser
            or AgentActions.Think or AgentActions.WebSearch or AgentActions.WebFetch
            or AgentActions.UseAsset or AgentActions.ViewImage or AgentActions.GetClipboard)
        {
            return RiskAssessment.Safe;
        }
        if (decision.Action == AgentActions.SetClipboard)
        {
            return mode == ConfirmMode.Strict
                ? RiskAssessment.Confirm("逐步确认模式：写入剪贴板前需要确认")
                : RiskAssessment.Safe;
        }
        if (decision.Action == AgentActions.Move)
        {
            return mode == ConfirmMode.Strict
                ? RiskAssessment.Confirm("逐步确认模式：移动鼠标前需要确认")
                : RiskAssessment.Safe;
        }
        if (mode == ConfirmMode.Auto)
        {
            return RiskAssessment.Safe;
        }
        if (mode == ConfirmMode.Strict)
        {
            return RiskAssessment.Confirm($"逐步确认模式：执行「{decision.Summary}」前需要确认");
        }

        // ---------- 智能确认（默认模式） ----------
        if (decision.Action == AgentActions.OpenUrl)
        {
            var url = decision.GetString("url") ?? "";
            if (url.StartsWith("http://", StringComparison.OrdinalIgnoreCase))
            {
                return RiskAssessment.Confirm($"即将打开非加密的 http 网址：{ApiResponseParser.Truncate(url, 80)}");
            }
        }
        if (decision.Action == AgentActions.OpenApp)
        {
            var target = (decision.GetString("target") ?? "").ToLowerInvariant();
            if (target.Contains("cmd") || target.Contains("powershell") || target.Contains("regedit")
                || target.Contains("control panel") || target.Contains("taskmgr") || target.Contains("ms-settings:system")
                || target.Contains("mmc"))
            {
                return RiskAssessment.Confirm($"即将打开系统工具「{decision.GetString("target")}」，需要你确认");
            }
        }
        if (decision.Action == AgentActions.Key)
        {
            var keys = (decision.GetString("keys") ?? "").ToLowerInvariant().Replace(" ", "");
            if (keys is "alt+f4" or "win+l" or "ctrl+alt+del" or "alt+shift+tab"
                || keys.Contains("ctrl+shift+esc") || keys.Contains("win+x"))
            {
                return RiskAssessment.Confirm($"快捷键 {decision.GetString("keys")} 可能关闭窗口、锁定或打开系统关键界面");
            }
            if (keys is "delete" or "shift+delete")
            {
                return RiskAssessment.Confirm($"快捷键 {decision.GetString("keys")} 可能删除文件或内容");
            }
        }
        if (decision.Action == AgentActions.Type)
        {
            var text = decision.GetString("text") ?? "";
            if (PasswordHints.Any(h => text.Contains(h, StringComparison.OrdinalIgnoreCase)))
            {
                return RiskAssessment.Confirm("输入内容可能包含密码或敏感凭据");
            }
        }

        var obs = observation ?? new DesktopObservation();
        var foregroundProcess = (obs.ForegroundProcess ?? "").ToLowerInvariant();
        var titles = BuildTitles(obs);
        var strongUiText = string.Join("\n", obs.UiElements ?? new List<string>());

        // 1) 银行 / 支付类进程：所有会改变界面的操作都需要确认（滚动除外）
        if (SensitiveProcessHints.Any(h => foregroundProcess.Contains(h, StringComparison.OrdinalIgnoreCase)))
        {
            if (decision.Action != AgentActions.Scroll)
            {
                return RiskAssessment.Confirm(
                    $"当前前台程序可能是支付/银行类应用（{BuildContextHint(obs)}），需要你确认后再操作");
            }
        }

        // 2) 标题里的敏感场景词（支付、收银台、订单、密码等）
        var titleHit = FindKeyword(titles, SensitiveTitleKeywords);
        if (titleHit != null)
        {
            if (decision.Action is AgentActions.Click or AgentActions.MultiClick or AgentActions.HoldAndClick or AgentActions.ClickText
                or AgentActions.Drag or AgentActions.Type or AgentActions.Key or AgentActions.OpenApp)
            {
                return RiskAssessment.Confirm(
                    $"当前窗口标题包含敏感字样「{titleHit}」（{BuildContextHint(obs)}），执行「{decision.Summary}」前需要你确认");
            }
        }

        // 3) UI 控件中的强敏感短语（如“确认支付”“发送消息”“永久删除”）
        var phraseHit = FindKeyword(strongUiText, StrongPhrases);
        if (phraseHit != null)
        {
            if (decision.Action is AgentActions.Click or AgentActions.MultiClick or AgentActions.HoldAndClick or AgentActions.ClickText
                or AgentActions.Drag or AgentActions.Type or AgentActions.Key)
            {
                return RiskAssessment.Confirm(
                    $"界面上出现了「{phraseHit}」操作，执行「{decision.Summary}」前需要你确认");
            }
        }

        // 4) 聊天/邮件程序：按 Enter 发送前确认
        if (ChatMailProcesses.Any(p => foregroundProcess.Contains(p, StringComparison.OrdinalIgnoreCase))
            && decision.Action == AgentActions.Key
            && (decision.GetString("keys") ?? "").ToLowerInvariant().Replace(" ", "").Contains("enter"))
        {
            return RiskAssessment.Confirm("在聊天/邮件程序中按 Enter 可能会发送消息，需要你确认");
        }

        return RiskAssessment.Safe;
    }

    public static string? FindRiskKeyword(string text)
    {
        if (string.IsNullOrEmpty(text)) return null;
        return FindKeyword(text, SensitiveTitleKeywords) ?? FindKeyword(text, StrongPhrases);
    }

    private static string BuildTitles(DesktopObservation obs)
    {
        var parts = new List<string> { obs.ForegroundTitle ?? "" };
        if (obs.VisibleWindows != null) parts.AddRange(obs.VisibleWindows);
        return string.Join("\n", parts);
    }

    private static string? FindKeyword(string text, IEnumerable<string> keywords)
    {
        if (string.IsNullOrEmpty(text)) return null;
        foreach (var keyword in keywords)
        {
            if (text.Contains(keyword, StringComparison.OrdinalIgnoreCase)) return keyword;
        }
        return null;
    }

    private static string BuildContextHint(DesktopObservation observation)
    {
        var parts = new List<string>();
        if (!string.IsNullOrWhiteSpace(observation.ForegroundTitle))
            parts.Add($"窗口：{ApiResponseParser.Truncate(observation.ForegroundTitle, 36)}");
        if (!string.IsNullOrWhiteSpace(observation.ForegroundProcess))
            parts.Add($"进程：{observation.ForegroundProcess}");
        return parts.Count == 0 ? "未知界面" : string.Join("，", parts);
    }
}