package com.novapilot.agent

import com.novapilot.agent.core.AgentAction
import com.novapilot.agent.core.ComboTapTarget
import com.novapilot.agent.core.ConfirmMode
import com.novapilot.agent.core.HoldTarget
import com.novapilot.agent.core.IntBounds
import com.novapilot.agent.core.SafetyPolicy
import com.novapilot.agent.core.ScreenElement
import com.novapilot.agent.core.ScrollDirection
import com.novapilot.agent.core.ScreenObservation
import com.novapilot.agent.core.TapTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyPolicyTest {
    private fun obs(
        pkg: String = "com.tencent.mm",
        label: String = "微信",
        vararg labels: String,
        passwordField: Boolean = false,
        editClass: String = "android.widget.EditText"
    ): ScreenObservation {
        val list = labels.mapIndexed { i, text ->
            ScreenElement(
                index = i + 1,
                text = text,
                bounds = IntBounds(0, i * 100, 500, i * 100 + 90),
                clickable = true
            )
        }.toMutableList()
        if (passwordField) {
            list.add(
                ScreenElement(
                    index = list.size + 1,
                    text = "",
                    hint = "请输入密码",
                    bounds = IntBounds(0, 900, 500, 1000),
                    editable = true,
                    password = true,
                    className = editClass
                )
            )
        }
        return ScreenObservation(width = 1080, height = 2400, packageName = pkg, appLabel = label, elements = list)
    }

    @Test
    fun autoModeNeverRequiresConfirmation() {
        val action = AgentAction.TapText("立即支付")
        val o = obs(labels = arrayOf("确认支付"))
        assertFalse(SafetyPolicy.decide(action, o, ConfirmMode.AUTO).requireConfirmation)
        assertFalse(
            SafetyPolicy.decide(
                AgentAction.Tap(10, 20),
                obs(pkg = "com.eg.android.AlipayGphone", label = "支付宝", passwordField = true),
                ConfirmMode.AUTO
            ).requireConfirmation
        )
    }

    @Test
    fun strictModeRequiresConfirmationForEveryAction() {
        val o = obs()
        val actions = listOf(
            AgentAction.Wait(500),
            AgentAction.OpenApp("微信", null),
            AgentAction.PressHome,
            AgentAction.PressBack,
            AgentAction.ClearText,
            AgentAction.Tap(1, 2)
        )
        actions.forEach { action ->
            val decision = SafetyPolicy.decide(action, o, ConfirmMode.STRICT)
            assertTrue("strict should confirm $action", decision.requireConfirmation)
            assertNotNull(decision.reason)
        }
    }

    @Test
    fun ordinaryActionsPassInSmartMode() {
        val o = obs(labels = arrayOf("搜索", "发现", "通讯录"))
        val actions = listOf(
            AgentAction.OpenApp("微信", null),
            AgentAction.TapText("搜索"),
            AgentAction.Tap(300, 500),
            AgentAction.TypeText("附近的咖啡", null),
            AgentAction.Scroll(ScrollDirection.DOWN),
            AgentAction.Swipe(500, 1800, 500, 600),
            AgentAction.OpenUrl("https://example.com"),
            AgentAction.PressHome,
            AgentAction.PressBack,
            AgentAction.Wait(800),
            AgentAction.ClearText
        )
        actions.forEach { action ->
            assertFalse("smart should allow $action", SafetyPolicy.decide(action, o, ConfirmMode.SMART).requireConfirmation)
        }
    }

    @Test
    fun smartModeFlagsSensitiveTapTextTargets() {
        val o = obs()
        listOf("立即支付", "确认删除", "发送", "退出登录", "立即转账").forEach { label ->
            val decision = SafetyPolicy.decide(AgentAction.TapText(label), o, ConfirmMode.SMART)
            assertTrue("expected risk for $label", decision.requireConfirmation)
            assertTrue(decision.reason!!.contains("敏感"))
        }
    }

    @Test
    fun smartModeAllowsCancelOrBackEvenOnDangerousScreens() {
        val o = obs(labels = arrayOf("确认删除", "取消"))
        val cancel = SafetyPolicy.decide(AgentAction.TapText("取消"), o, ConfirmMode.SMART)
        assertFalse(cancel.requireConfirmation)
        val back = SafetyPolicy.decide(AgentAction.TapText("暂不删除"), o, ConfirmMode.SMART)
        assertFalse(back.requireConfirmation)
        val touchBack = SafetyPolicy.decide(AgentAction.TapText("返回"), o, ConfirmMode.SMART)
        assertFalse(touchBack.requireConfirmation)
    }

    @Test
    fun smartModeFlagsCoordinateTapsOnCriticalScreens() {
        val o = obs(labels = arrayOf("订单确认", "立即 支付"))
        val decision = SafetyPolicy.decide(AgentAction.Tap(540, 2100), o, ConfirmMode.SMART)
        assertTrue(decision.requireConfirmation)
        assertTrue(decision.reason!!.contains("立即支付"))
    }

    @Test
    fun nonCriticalCommerceWordAloneDoesNotBlockTapOrScroll() {
        val o = obs(labels = arrayOf("商品详情", "购买", "加入购物车"))
        assertFalse(SafetyPolicy.decide(AgentAction.Tap(540, 2100), o, ConfirmMode.SMART).requireConfirmation)
        assertFalse(SafetyPolicy.decide(AgentAction.Scroll(ScrollDirection.UP), o, ConfirmMode.SMART).requireConfirmation)
        assertFalse(SafetyPolicy.decide(AgentAction.Swipe(1, 2, 3, 4), o, ConfirmMode.SMART).requireConfirmation)
    }

    @Test
    fun typingNearPasswordOrCredentialContextNeedsConfirmation() {
        val passwordScreen = obs(passwordField = true)
        assertTrue(SafetyPolicy.decide(AgentAction.TypeText("abc123", null), passwordScreen, ConfirmMode.SMART).requireConfirmation)

        val verificationScreen = obs(labels = arrayOf("请输入验证码", "获取验证码"))
        val decision = SafetyPolicy.decide(AgentAction.TypeText("123456", null), verificationScreen, ConfirmMode.SMART)
        assertTrue(decision.requireConfirmation)
        assertTrue(decision.reason!!.contains("验证码"))

        val targetScreen = obs(labels = arrayOf("搜索"))
        assertTrue(
            SafetyPolicy.decide(
                AgentAction.TypeText("abc", target = "支付密码"),
                targetScreen,
                ConfirmMode.SMART
            ).requireConfirmation
        )
    }

    @Test
    fun typingMessageContainingSensitiveWordsIsNotFlaggedByPayloadAlone() {
        val o = obs(labels = arrayOf("给好友发消息", "输入框"))
        val decision = SafetyPolicy.decide(
            AgentAction.TypeText("请帮我删除这段文字后立即发送", null),
            o,
            ConfirmMode.SMART
        )
        assertFalse(decision.requireConfirmation)
    }

    @Test
    fun passwordClassWithoutFlagStillFlagged() {
        val o = obs(passwordField = true, editClass = "android.widget.EditText")
        // 模拟 password 标记被遗漏但类名包含 password 的极端情况
        val modified = o.copy(elements = o.elements.map { if (it.editable) it.copy(password = false, className = "PasswordEditText") else it })
        assertTrue(SafetyPolicy.decide(AgentAction.TypeText("x", null), modified, ConfirmMode.SMART).requireConfirmation)
    }

    @Test
    fun swipeAndLongPressFlagCriticalScreens() {
        val payment = obs(labels = arrayOf("请确认支付"))
        assertTrue(SafetyPolicy.decide(AgentAction.Scroll(ScrollDirection.DOWN), payment, ConfirmMode.SMART).requireConfirmation)
        assertTrue(SafetyPolicy.decide(AgentAction.Swipe(1, 2, 3, 4), payment, ConfirmMode.SMART).requireConfirmation)

        val settings = obs(pkg = "com.android.settings", label = "设置", labels = arrayOf("删除", "存储"))
        assertTrue(SafetyPolicy.decide(AgentAction.LongPress(100, 100), settings, ConfirmMode.SMART).requireConfirmation)
        assertFalse(SafetyPolicy.decide(AgentAction.Scroll(ScrollDirection.DOWN), settings, ConfirmMode.SMART).requireConfirmation)
    }

    @Test
    fun smartModeFlagsMultiGestureOnCriticalScreens() {
        val payment = obs(labels = arrayOf("请确认支付"))
        val game = obs(pkg = "com.example.game", label = "游戏", labels = arrayOf("开始游戏", "技能"))
        val actions = listOf<AgentAction>(
            AgentAction.MultiTap(listOf(TapTarget(100, 100, 5, 80))),
            AgentAction.Combo(
                holds = listOf(HoldTarget(200, 1700, 2000)),
                taps = listOf(ComboTapTarget(900, 1800, 4, 450, 200))
            )
        )
        actions.forEach { action ->
            val risky = SafetyPolicy.decide(action, payment, ConfirmMode.SMART)
            assertTrue("expected confirmation for $action", risky.requireConfirmation)
            assertTrue(risky.reason!!.contains("敏感"))
            assertFalse(
                "game screen should allow $action",
                SafetyPolicy.decide(action, game, ConfirmMode.SMART).requireConfirmation
            )
        }
    }

    @Test
    fun sensitivePackagesAlwaysRequireConfirmationExceptSafeActions() {
        val alipay = obs(pkg = "com.eg.android.AlipayGphone", label = "支付宝", labels = arrayOf("扫一扫"))
        assertTrue(SafetyPolicy.isSensitivePackage("com.eg.android.AlipayGphone"))
        assertTrue(SafetyPolicy.isSensitivePackage("com.icbc"))
        assertTrue(SafetyPolicy.isSensitivePackage("com.foo.mobilebank"))
        assertFalse(SafetyPolicy.isSensitivePackage("com.tencent.mm"))
        assertTrue(SafetyPolicy.decide(AgentAction.Tap(100, 200), alipay, ConfirmMode.SMART).requireConfirmation)
        assertTrue(SafetyPolicy.decide(AgentAction.TapText("扫一扫"), alipay, ConfirmMode.SMART).requireConfirmation)
        assertFalse(SafetyPolicy.decide(AgentAction.TapText("取消"), alipay, ConfirmMode.SMART).requireConfirmation)
        assertFalse(SafetyPolicy.decide(AgentAction.PressBack, alipay, ConfirmMode.SMART).requireConfirmation)
        assertFalse(SafetyPolicy.decide(AgentAction.OpenApp("设置", "com.android.settings"), alipay, ConfirmMode.SMART).requireConfirmation)
    }

    @Test
    fun openUrlFlagsOnlyInsecureHttp() {
        val o = obs()
        val http = SafetyPolicy.decide(AgentAction.OpenUrl("http://example.com"), o, ConfirmMode.SMART)
        assertTrue(http.requireConfirmation)
        assertTrue(http.reason!!.contains("HTTP"))
        assertFalse(SafetyPolicy.decide(AgentAction.OpenUrl("https://example.com"), o, ConfirmMode.SMART).requireConfirmation)
    }

    @Test
    fun whitespaceAndCaseAreNormalized() {
        val o = obs(labels = arrayOf("确认 支付", "PIN Code"))
        assertTrue(SafetyPolicy.decide(AgentAction.Tap(1, 1), o, ConfirmMode.SMART).requireConfirmation)
        val target = obs(labels = arrayOf("Enter PIN"))
        assertTrue(SafetyPolicy.decide(AgentAction.TypeText("1234", null), target, ConfirmMode.SMART).requireConfirmation)
        assertEquals(ConfirmMode.SMART.label, "智能确认")
    }
}