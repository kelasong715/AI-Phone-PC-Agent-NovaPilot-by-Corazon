package com.novapilot.agent

import com.novapilot.agent.core.AgentAction
import com.novapilot.agent.core.AgentDecision
import com.novapilot.agent.core.ConfirmMode
import com.novapilot.agent.core.DecisionParser
import com.novapilot.agent.core.IntBounds
import com.novapilot.agent.core.SafetyPolicy
import com.novapilot.agent.core.ScreenElement
import com.novapilot.agent.core.ScreenObservation
import com.novapilot.agent.core.isLocalTool
import com.novapilot.agent.core.summary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DecisionAndSafetyV15Test {

    private fun ok(raw: String): AgentDecision {
        val outcome = DecisionParser.parse(raw)
        assertTrue("Expected success but got: ${outcome.error}", outcome.isSuccess)
        return outcome.decision!!
    }

    private fun err(raw: String): String {
        val outcome = DecisionParser.parse(raw)
        assertFalse("Expected failure but got: ${outcome.decision}", outcome.isSuccess)
        return outcome.error.orEmpty()
    }

    private val dangerousObservation = ScreenObservation(
        width = 1080,
        height = 2400,
        packageName = "com.eg.android.alipaygphone",
        appLabel = "支付宝",
        elements = listOf(
            ScreenElement(
                index = 1,
                text = "确认支付",
                bounds = IntBounds(0, 0, 300, 100),
                clickable = true
            )
        )
    )

    @Test
    fun parsesThinkPlanAndChineseAliases() {
        assertEquals(
            AgentDecision.Act("先规划", AgentAction.Think("目标：查资料；步骤：搜索→总结")),
            ok("""{"thought":"先规划","action":"think","args":{"note":"目标：查资料；步骤：搜索→总结"}}""")
        )
        assertEquals(
            AgentDecision.Act("", AgentAction.Think("再想想")),
            ok("""{"action":"思考","args":{"content":"再想想"}}""")
        )
        assertEquals(
            AgentDecision.Act("", AgentAction.Think("计划A")),
            ok("""{"action":"plan","args":{"plan":"计划A"}}""")
        )
    }

    @Test
    fun parsesWebSearchAndWebFetchVariants() {
        assertEquals(
            AgentDecision.Act("搜一下", AgentAction.WebSearch("2026 年 AI 新闻")),
            ok("""{"thought":"搜一下","action":"web_search","args":{"query":"2026 年 AI 新闻"}}""")
        )
        assertEquals(
            AgentDecision.Act("", AgentAction.WebSearch("天气")),
            ok("""{"action":"search","args":{"q":"天气"}}""")
        )
        assertEquals(
            AgentDecision.Act("", AgentAction.WebSearch("常州")),
            ok("""{"action":"联网搜索","args":{"keyword":"常州"}}""")
        )
        assertEquals(
            AgentDecision.Act("读网页", AgentAction.WebFetch("https://example.com/a?b=1")),
            ok("""{"thought":"读网页","action":"web_fetch","args":{"url":"https://example.com/a?b=1"}}""")
        )
        assertEquals(
            AgentDecision.Act("", AgentAction.WebFetch("http://example.com/")),
            ok("""{"action":"读取网页","args":{"link":"http://example.com/"}}""")
        )
        assertEquals(
            AgentDecision.Act("", AgentAction.WebFetch("https://example.com/x")),
            ok("""{"action":"fetch_url","args":{"href":"https://example.com/x"}}""")
        )
    }

    @Test
    fun parsesAssetImageAndClipboardActions() {
        assertEquals(
            AgentDecision.Act("", AgentAction.UseAsset("周报模板")),
            ok("""{"action":"use_asset","args":{"name":"@周报模板"}}""")
        )
        assertEquals(
            AgentDecision.Act("", AgentAction.UseAsset("设计稿")),
            ok("""{"action":"读取资源","args":{"asset":"设计稿"}}""")
        )
        assertEquals(
            AgentDecision.Act("", AgentAction.ViewImage("look.png")),
            ok("""{"action":"view_image","args":{"path":"look.png"}}""")
        )
        assertEquals(
            AgentDecision.Act("", AgentAction.ViewImage("截图.jpg")),
            ok("""{"action":"查看图片","args":{"filename":"截图.jpg"}}""")
        )
        // 默认 max_chars=6000，并限制在 100..20000
        assertEquals(
            AgentDecision.Act("", AgentAction.GetClipboard(6000)),
            ok("""{"action":"get_clipboard","args":{}}""")
        )
        assertEquals(
            AgentDecision.Act("", AgentAction.GetClipboard(100)),
            ok("""{"action":"get_clipboard","args":{"max_chars":5}}""")
        )
        assertEquals(
            AgentDecision.Act("", AgentAction.GetClipboard(20000)),
            ok("""{"action":"read_clipboard","args":{"max_length":99999}}""")
        )
        assertEquals(
            AgentDecision.Act("", AgentAction.GetClipboard(800)),
            ok("""{"action":"读取剪贴板","args":{"limit":800}}""")
        )
        // set_clipboard 保留原始空白内容
        assertEquals(
            AgentDecision.Act("", AgentAction.SetClipboard("  第一行\n第二行  ")),
            ok("""{"action":"set_clipboard","args":{"text":"  第一行\n第二行  "}}""")
        )
        assertEquals(
            AgentDecision.Act("", AgentAction.SetClipboard("复制内容")),
            ok("""{"action":"复制到剪贴板","args":{"content":"复制内容"}}""")
        )
    }

    @Test
    fun rejectsInvalidArgumentsForNewTools() {
        assertTrue(err("""{"action":"think","args":{"note":"   "}}""").contains("think"))
        assertTrue(err("""{"action":"think","args":{"note":"${"字".repeat(1501)}"}}""").contains("过长"))

        assertTrue(err("""{"action":"web_search","args":{"query":""}}""").contains("query"))
        assertTrue(err("""{"action":"web_search","args":{"query":"${"词".repeat(201)}"}}""").contains("过长"))

        assertTrue(err("""{"action":"web_fetch","args":{"url":"ftp://example.com/a"}}""").contains("http"))
        assertTrue(err("""{"action":"web_fetch","args":{"url":"file:///etc/passwd"}}""").contains("http"))
        assertTrue(err("""{"action":"web_fetch","args":{"url":"javascript:alert(1)"}}""").contains("http"))
        assertTrue(err("""{"action":"web_fetch","args":{"url":"https:///no-host"}}""").contains("主机名"))
        assertTrue(err("""{"action":"web_fetch","args":{"url":"https://example.com/${"a".repeat(2040)}"}}""").contains("过长"))
        assertTrue(err("""{"action":"web_fetch","args":{"url":""}}""").contains("url"))

        assertTrue(err("""{"action":"use_asset","args":{"name":" @"}}""").contains("name"))
        assertTrue(err("""{"action":"use_asset","args":{"name":"${"名".repeat(81)}"}}""").contains("过长"))

        assertTrue(err("""{"action":"view_image","args":{"path":"  "}}""").contains("path"))
        assertTrue(err("""{"action":"view_image","args":{"path":"${"a".repeat(501)}"}}""").contains("过长"))

        assertTrue(err("""{"action":"set_clipboard","args":{"text":"   "}}""").contains("非空"))
        assertTrue(err("""{"action":"set_clipboard","args":{"text":"${"a".repeat(20001)}"}}""").contains("过长"))
        assertTrue(err("""{"action":"set_clipboard","args":{}}""").contains("非空"))
    }

    @Test
    fun localToolClassificationAndSummaries() {
        val local = listOf(
            AgentAction.Think("规划"),
            AgentAction.WebSearch("天气"),
            AgentAction.WebFetch("https://example.com"),
            AgentAction.UseAsset("模板"),
            AgentAction.ViewImage("a.png"),
            AgentAction.GetClipboard(),
            AgentAction.SetClipboard("内容")
        )
        assertTrue(local.all { it.isLocalTool() })
        val deviceActions = listOf(
            AgentAction.Tap(1, 2),
            AgentAction.TapText("确定"),
            AgentAction.OpenUrl("https://example.com"),
            AgentAction.Wait(300),
            AgentAction.PressHome
        )
        assertTrue(deviceActions.none { it.isLocalTool() })

        assertTrue(AgentAction.Think("步骤A").summary().contains("思考规划"))
        assertTrue(AgentAction.WebSearch("天气").summary().contains("联网搜索「天气」"))
        assertTrue(AgentAction.WebFetch("https://example.com").summary().contains("读取网页"))
        assertTrue(AgentAction.UseAsset("模板").summary().contains("读取资源库「模板」"))
        assertTrue(AgentAction.ViewImage("a.png").summary().contains("查看图片"))
        assertTrue(AgentAction.GetClipboard(500).summary().contains("最多 500 字"))
        assertTrue(AgentAction.SetClipboard("12345").summary().contains("5 字"))
    }

    @Test
    fun readOnlyToolsBypassStrictConfirmationEvenOnBankScreens() {
        val readOnly = listOf(
            AgentAction.Think("分析"),
            AgentAction.WebSearch("天气"),
            AgentAction.WebFetch("https://example.com"),
            AgentAction.UseAsset("模板"),
            AgentAction.ViewImage("a.png"),
            AgentAction.GetClipboard()
        )
        for (action in readOnly) {
            assertTrue(SafetyPolicy.isReadOnlyTool(action))
            assertFalse(
                "只读工具不应在 STRICT 模式要求确认：${action.typeName}",
                SafetyPolicy.decide(action, dangerousObservation, ConfirmMode.STRICT).requireConfirmation
            )
            assertFalse(
                "只读工具不应在银行页面要求确认：${action.typeName}",
                SafetyPolicy.decide(action, dangerousObservation, ConfirmMode.SMART).requireConfirmation
            )
        }
        // 其他普通动作仍按原规则：银行页面 SMART 需要确认
        assertTrue(
            SafetyPolicy.decide(AgentAction.Tap(100, 200), dangerousObservation, ConfirmMode.SMART)
                .requireConfirmation
        )
        assertTrue(
            SafetyPolicy.decide(AgentAction.Tap(100, 200), dangerousObservation, ConfirmMode.STRICT)
                .requireConfirmation
        )
    }

    @Test
    fun setClipboardOnlyRequiresConfirmationInStrictMode() {
        val action = AgentAction.SetClipboard("要粘贴的内容")
        assertFalse(SafetyPolicy.isReadOnlyTool(action))
        assertFalse(SafetyPolicy.decide(action, dangerousObservation, ConfirmMode.AUTO).requireConfirmation)
        assertFalse(SafetyPolicy.decide(action, dangerousObservation, ConfirmMode.SMART).requireConfirmation)
        val strict = SafetyPolicy.decide(action, dangerousObservation, ConfirmMode.STRICT)
        assertTrue(strict.requireConfirmation)
        assertTrue(strict.reason.orEmpty().contains("剪贴板"))
    }
}