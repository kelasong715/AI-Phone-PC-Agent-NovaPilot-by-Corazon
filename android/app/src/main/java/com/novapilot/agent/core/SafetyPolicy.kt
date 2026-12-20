package com.novapilot.agent.core

data class SafetyDecision(
    val requireConfirmation: Boolean,
    val reason: String? = null
)

object SafetyPolicy {
    private val actionTargetRiskWords = listOf(
        "确认支付", "立即支付", "确认付款", "立即付款", "免密支付",
        "转账", "汇款", "提现", "充值", "购买", "下单", "提交订单", "确认订单",
        "开通会员", "自动续费", "确认转账",
        "删除", "清空", "卸载", "格式化", "恢复出厂", "清除数据", "注销", "解绑", "退出登录",
        "发送", "立即发送", "确认发送", "拨打电话", "立即拨打", "拨打",
        "支付密码", "验证码", "发送验证码"
    )

    private val screenCriticalWords = listOf(
        "确认支付", "立即支付", "确认付款", "立即付款", "免密支付",
        "确认转账", "确认删除", "恢复出厂", "格式化", "清除数据",
        "确认卸载", "立即发送", "确认发送", "允许并继续", "开通并支付"
    )

    private val longPressRiskWords = screenCriticalWords + listOf("删除", "卸载", "退出登录", "注销")

    private val credentialWords = listOf(
        "密码", "验证码", "银行卡", "身份证", "支付密码", "安全码", "校验码", "pin"
    )

    private val safeTargetWords = listOf(
        "取消", "返回", "关闭", "暂不", "以后再说", "放弃", "拒绝", "不同意", "不保存", "算了"
    )

    private val sensitivePackages = setOf(
        "com.eg.android.alipaygphone",
        "com.unionpay",
        "com.icbc",
        "com.chinamworld.main",
        "com.android.bankabc",
        "com.ccb.mobilebank",
        "com.bankcomm.bankcomm",
        "cmb.pb",
        "com.cgbchina.xpt",
        "com.ecitic.bank.mobile",
        "com.spdb.mobilebank.per",
        "com.psbc.mobilebank",
        "com.cmbchina.ccd.pluto.cmbactivity",
        "com.pingan.paces.ccms"
    )

    fun decide(action: AgentAction, observation: ScreenObservation, mode: ConfirmMode): SafetyDecision {
        // 只读本地工具不会直接改动屏幕或外部状态，任何确认模式下都直接执行
        if (isReadOnlyTool(action)) return SafetyDecision(false)
        if (action is AgentAction.SetClipboard && mode == ConfirmMode.STRICT) {
            return SafetyDecision(true, "当前为「逐步确认」模式：写入剪贴板前需要确认。")
        }
        return when (mode) {
            ConfirmMode.AUTO -> SafetyDecision(false)
            ConfirmMode.STRICT -> SafetyDecision(
                true,
                "当前为「逐步确认」模式：每个操作执行前都会先征得你的同意。"
            )
            ConfirmMode.SMART -> {
                val reason = assessRisk(action, observation)
                SafetyDecision(reason != null, reason)
            }
        }
    }

    fun isReadOnlyTool(action: AgentAction): Boolean =
        action is AgentAction.Think ||
            action is AgentAction.WebSearch ||
            action is AgentAction.WebFetch ||
            action is AgentAction.UseAsset ||
            action is AgentAction.ViewImage ||
            action is AgentAction.GetClipboard

    /** 返回风险说明；null 表示普通操作，可直接执行。 */
    fun assessRisk(action: AgentAction, observation: ScreenObservation): String? {
        // 这些动作不直接触碰界面内容
        if (isReadOnlyTool(action) ||
            action is AgentAction.SetClipboard ||
            action is AgentAction.OpenApp ||
            action is AgentAction.Wait ||
            action is AgentAction.PressBack ||
            action is AgentAction.PressHome ||
            action is AgentAction.PressRecents ||
            action is AgentAction.Notifications ||
            action is AgentAction.QuickSettings ||
            action is AgentAction.ClearText
        ) {
            return null
        }

        // 目标明显是“取消/返回/关闭”等安全动作时，不打扰用户
        if (action is AgentAction.TapText && isSafeTarget(action.text)) {
            return null
        }

        val screenText = observationText(observation)

        if (isSensitivePackage(observation.packageName)) {
            val appName = observation.appLabel.ifBlank { observation.packageName }
            return "当前位于银行或支付类应用「$appName」，继续操作前请确认。"
        }

        return when (action) {
            is AgentAction.TapText -> {
                val matched = firstMatch(normalize(action.text), actionTargetRiskWords)
                if (matched != null) {
                    return "即将点击「${action.text.take(24)}」，检测到敏感关键词「$matched」，请确认。"
                }
                val critical = firstMatch(screenText, screenCriticalWords)
                if (critical != null) {
                    return "当前界面包含敏感操作「$critical」，点击前请确认。"
                }
                null
            }

            is AgentAction.Tap -> {
                val critical = firstMatch(screenText, screenCriticalWords)
                if (critical != null) {
                    return "当前界面包含敏感操作「$critical」，坐标点击前请确认。"
                }
                null
            }

            is AgentAction.LongPress -> {
                val matched = firstMatch(screenText, longPressRiskWords)
                if (matched != null) {
                    return "当前界面包含「$matched」相关内容，长按可能触发敏感菜单，请确认。"
                }
                null
            }

            is AgentAction.MultiTap -> {
                val critical = firstMatch(screenText, longPressRiskWords)
                if (critical != null) {
                    return "当前界面包含敏感操作「$critical」，连续点击可能重复触发，请确认。"
                }
                null
            }

            is AgentAction.Combo -> {
                val critical = firstMatch(screenText, longPressRiskWords)
                if (critical != null) {
                    return "当前界面包含敏感操作「$critical」，组合手势可能触发危险操作，请确认。"
                }
                null
            }

            is AgentAction.TypeText -> {
                val hasPasswordField = observation.elements.any {
                    it.editable && (it.password || normalize(it.className.orEmpty()).contains("password"))
                }
                val fromScreen = firstMatch(screenText, credentialWords)
                val fromTarget = action.target?.let { firstMatch(normalize(it), credentialWords) }
                val matched = fromScreen ?: fromTarget
                if (hasPasswordField || matched != null) {
                    val detail = matched?.let { "「$it」" } ?: "密码输入框"
                    return "当前界面涉及${detail}等敏感信息，写入文字前请确认。"
                }
                null
            }

            is AgentAction.Swipe, is AgentAction.Scroll -> {
                val critical = firstMatch(screenText, screenCriticalWords)
                if (critical != null) {
                    return "当前界面包含敏感操作「$critical」，滑动前请确认。"
                }
                null
            }

            is AgentAction.OpenUrl -> {
                if (action.url.startsWith("http://", ignoreCase = true)) {
                    "即将打开非加密的 HTTP 网页，请确认链接可信。"
                } else {
                    null
                }
            }

            else -> null
        }
    }

    fun isSensitivePackage(packageName: String): Boolean {
        val pkg = packageName.trim().lowercase()
        if (pkg.isEmpty()) return false
        if (pkg in sensitivePackages) return true
        return pkg.contains("bank") || pkg.contains("mobilebank") || pkg.contains("banking")
    }

    private fun observationText(observation: ScreenObservation): String {
        val joined = observation.elements.joinToString(" ") { el ->
            listOf(el.text.orEmpty(), el.description.orEmpty(), el.hint.orEmpty()).joinToString(" ")
        }
        return normalize(joined)
    }

    private fun normalize(text: String): String =
        text.replace(Regex("\\s+"), "").lowercase()

    private fun isSafeTarget(text: String): Boolean {
        val t = normalize(text)
        return safeTargetWords.any { t.contains(it) }
    }

    private fun firstMatch(normalizedText: String, words: List<String>): String? {
        if (normalizedText.isEmpty()) return null
        return words.firstOrNull { normalizedText.contains(normalize(it)) }
    }
}