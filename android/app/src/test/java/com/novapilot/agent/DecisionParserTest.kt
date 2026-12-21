package com.novapilot.agent

import com.novapilot.agent.core.AgentAction
import com.novapilot.agent.core.AgentDecision
import com.novapilot.agent.core.ComboTapTarget
import com.novapilot.agent.core.DecisionParser
import com.novapilot.agent.core.HoldTarget
import com.novapilot.agent.core.ParseOutcome
import com.novapilot.agent.core.ScrollDirection
import com.novapilot.agent.core.TapTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DecisionParserTest {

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

    @Test
    fun parsesTapAndNumericStrings() {
        assertEquals(
            AgentDecision.Act("点搜索", AgentAction.Tap(540, 180)),
            ok("""{"thought":"点搜索","action":"tap","args":{"x":540,"y":180}}""")
        )
        assertEquals(
            AgentDecision.Act("点搜索", AgentAction.Tap(540, 180)),
            ok("""{"thought":"点搜索","action":"tap","args":{"x":"540.0","y":"180"}}""")
        )
    }

    @Test
    fun rejectsInvalidTapNumbers() {
        assertTrue(err("""{"action":"tap","args":{"x":10.5,"y":20}}""").contains("整数"))
        assertTrue(err("""{"action":"tap","args":{"x":-1,"y":20}}""").contains("负数"))
        assertTrue(err("""{"action":"tap","args":{"x":"abc","y":20}}""").contains("数字"))
        assertTrue(err("""{"action":"tap","args":{"x":10}}""").contains("需要整数"))
        assertTrue(err("""{"action":"tap","args":{"x":true,"y":20}}""").contains("数字"))
    }

    @Test
    fun parsesMarkdownFenceWithSurroundingProse() {
        val raw = """
            好的，我来打开微信：
            ```json
            {"thought":"先打开微信","action":"open_app","args":{"app":"微信"}}
            ```
            请稍等。
        """.trimIndent()
        assertEquals(
            AgentDecision.Act("先打开微信", AgentAction.OpenApp("微信", null)),
            ok(raw)
        )
    }

    @Test
    fun findsBalancedObjectWithBracesInsideStrings() {
        val raw = """好的，下一步：{"thought":"点击含有 } 的「更多」","action":"tap_text","args":{"text":"更多"}} 完成"""
        assertEquals(
            AgentDecision.Act("点击含有 } 的「更多」", AgentAction.TapText("更多")),
            ok(raw)
        )
    }

    @Test
    fun handlesEscapedQuotesAndBackslashes() {
        val raw = """{"thought":"输入 C:\\Users\\a 和 \"引号\"","action":"type","args":{"text":"C:\\temp\\\"x\"","target":"路径"}}"""
        assertEquals(
            AgentDecision.Act("输入 C:\\Users\\a 和 \"引号\"", AgentAction.TypeText("C:\\temp\\\"x\"", "路径")),
            ok(raw)
        )
    }

    @Test
    fun parsesAliasesAndTopLevelArgs() {
        assertEquals(AgentDecision.Act("", AgentAction.Tap(100, 200)), ok("""{"action":"click","x":100,"y":200}"""))
        assertEquals(AgentDecision.Act("", AgentAction.TapText("搜索")), ok("""{"action":"click_text","args":{"label":"搜索"}}"""))
        assertEquals(AgentDecision.Act("", AgentAction.TypeText("你好", null)), ok("""{"action":"input_text","args":{"content":"你好"}}"""))
        assertEquals(AgentDecision.Act("", AgentAction.PressBack), ok("""{"action":"back"}"""))
        assertEquals(AgentDecision.Act("", AgentAction.PressHome), ok("""{"action":"home","args":{}}"""))
        assertEquals(AgentDecision.Act("", AgentAction.LongPress(10, 20, 600)), ok("""{"action":"long_click","args":{"x":10,"y":20}}"""))
        assertEquals(AgentDecision.Act("", AgentAction.ClearText), ok("""{"action":"clear"}"""))
    }

    @Test
    fun parsesStringifiedArgsObject() {
        assertEquals(
            AgentDecision.Act("", AgentAction.Tap(1, 2)),
            ok("""{"action":"tap","args":"{\"x\":1,\"y\":2}"}""")
        )
    }

    @Test
    fun parsesFinishAndAskUserVariants() {
        assertEquals(
            AgentDecision.Finish("完成", "已经打开设置"),
            ok("""{"thought":"完成","action":"finish","args":{"message":"已经打开设置"}}""")
        )
        assertEquals(
            AgentDecision.Finish("", "顶层消息"),
            ok("""{"action":"done","message":"顶层消息"}""")
        )
        assertTrue(err("""{"action":"finish","args":{}}""").contains("message"))

        assertEquals(
            AgentDecision.AskUser("需要确认", "要允许吗？"),
            ok("""{"thought":"需要确认","action":"ask_user","args":{"question":"要允许吗？"}}""")
        )
        assertEquals(
            AgentDecision.AskUser("", "顶层问题"),
            ok("""{"action":"ask","question":"顶层问题"}""")
        )
        assertTrue(err("""{"action":"ask_user","args":{}}""").contains("question"))
    }

    @Test
    fun validatesOpenApp() {
        assertEquals(
            AgentDecision.Act("", AgentAction.OpenApp(null, "com.tencent.mm")),
            ok("""{"action":"open_app","args":{"package":"com.tencent.mm"}}""")
        )
        assertTrue(err("""{"action":"open_app","args":{}}""").contains("app"))
        assertTrue(err("""{"action":"open_app","args":{"package":"com bad"}}""").contains("不合法"))
    }

    @Test
    fun typePreservesContentAndValidatesEmpty() {
        assertEquals(
            AgentDecision.Act("", AgentAction.TypeText("  hello world  ", "搜索框")),
            ok("""{"action":"type","args":{"text":"  hello world  ","target":"搜索框"}}""")
        )
        assertTrue(err("""{"action":"type","args":{"text":""}}""").contains("clear_text"))
        assertTrue(err("""{"action":"type","args":{}}""").contains("text"))
        assertEquals(
            AgentDecision.Act("", AgentAction.TypeText("123", null)),
            ok("""{"action":"type","args":{"text":123}}""")
        )
    }

    @Test
    fun parsesSwipeWithClampedDuration() {
        assertEquals(
            AgentDecision.Act("", AgentAction.Swipe(1, 2, 3, 4, 300)),
            ok("""{"action":"drag","args":{"x1":"1","y1":"2","x2":"3","y2":"4"}}""")
        )
        assertEquals(
            AgentDecision.Act("", AgentAction.Swipe(1, 2, 3, 4, 80)),
            ok("""{"action":"swipe","args":{"x1":1,"y1":2,"x2":3,"y2":4,"duration_ms":1}}""")
        )
        assertEquals(
            AgentDecision.Act("", AgentAction.Swipe(1, 2, 3, 4, 5000)),
            ok("""{"action":"swipe","args":{"x1":1,"y1":2,"x2":3,"y2":4,"duration_ms":999999}}""")
        )
        assertTrue(err("""{"action":"swipe","args":{"x1":1,"y1":2}}""").contains("x1"))
        assertTrue(err("""{"action":"swipe","args":{"x1":-1,"y1":2,"x2":3,"y2":4}}""").contains("负数"))
    }

    @Test
    fun parsesScrollDirectionsAndClampsAmount() {
        assertEquals(
            AgentDecision.Act("", AgentAction.Scroll(ScrollDirection.UP, 0.5f)),
            ok("""{"action":"scroll","args":{"direction":"up"}}""")
        )
        assertEquals(
            AgentDecision.Act("", AgentAction.Scroll(ScrollDirection.DOWN, 0.85f)),
            ok("""{"action":"scroll","args":{"direction":"down","amount":5}}""")
        )
        assertEquals(
            AgentDecision.Act("", AgentAction.Scroll(ScrollDirection.LEFT, 0.15f)),
            ok("""{"action":"scroll","args":{"direction":"左","amount":"0.01"}}""")
        )
        assertTrue(err("""{"action":"scroll","args":{}}""").contains("direction"))
        assertTrue(err("""{"action":"scroll","args":{"direction":"diagonal"}}""").contains("up/down"))
        assertTrue(err("""{"action":"scroll","args":{"direction":"up","amount":"x"}}""").contains("数字"))
    }

    @Test
    fun parsesNavigationActionsWithoutArgs() {
        assertEquals(AgentDecision.Act("", AgentAction.PressRecents), ok("""{"action":"press_recents"}"""))
        assertEquals(AgentDecision.Act("", AgentAction.Notifications), ok("""{"action":"open_notifications","args":{}}"""))
        assertEquals(AgentDecision.Act("", AgentAction.QuickSettings), ok("""{"action":"quick_settings"}"""))
    }

    @Test
    fun parsesAndValidatesOpenUrl() {
        assertEquals(
            AgentDecision.Act("", AgentAction.OpenUrl("https://www.example.com/a?b=1")),
            ok("""{"action":"open_url","args":{"url":"https://www.example.com/a?b=1"}}""")
        )
        assertTrue(err("""{"action":"open_url","args":{"url":"javascript:alert(1)"}}""").contains("http"))
        assertTrue(err("""{"action":"open_url","args":{"url":"https://"}}""").isNotEmpty())
        assertTrue(err("""{"action":"open_url","args":{"url":""}}""").contains("url"))
    }

    @Test
    fun parsesMultiTapSinglePointAndAliases() {
        assertEquals(
            AgentDecision.Act(
                "连点技能键",
                AgentAction.MultiTap(listOf(TapTarget(540, 1800, 5, 80)), tapDurationMs = 45)
            ),
            ok("""{"thought":"连点技能键","action":"multi_tap","args":{"x":540,"y":1800,"count":5,"interval_ms":80}}""")
        )
        assertEquals(
            AgentDecision.Act("", AgentAction.MultiTap(listOf(TapTarget(540, 1800, 3, 80)), tapDurationMs = 45)),
            ok("""{"action":"连点","args":{"x":540,"y":1800}}""")
        )
        assertEquals(
            AgentDecision.Act("", AgentAction.MultiTap(listOf(TapTarget(540, 1800, 8, 60)), tapDurationMs = 30)),
            ok("""{"action":"rapid_tap","args":{"x":"540","y":1800,"count":"8","interval_ms":60,"tap_duration_ms":30}}""")
        )
    }

    @Test
    fun parsesMultiTapPointArrayWithPerPointInterval() {
        val decision = ok(
            """{"action":"multi_tap","args":{"points":[{"x":10,"y":20,"count":2,"interval_ms":60},{"x":30,"y":40,"count":3}],"interval_ms":100,"tap_ms":50,"duration_ms":999}}"""
        ) as AgentDecision.Act
        assertEquals(
            AgentAction.MultiTap(
                listOf(TapTarget(10, 20, 2, 60), TapTarget(30, 40, 3, 100)),
                tapDurationMs = 50
            ),
            decision.action
        )
    }

    @Test
    fun rejectsInvalidMultiTapArguments() {
        assertTrue(err("""{"action":"multi_tap","args":{}}""").contains("points"))
        assertTrue(err("""{"action":"multi_tap","args":{"points":[]}}""").contains("不能为空"))
        assertTrue(err("""{"action":"multi_tap","args":{"points":"abc"}}""").contains("数组"))
        assertTrue(err("""{"action":"multi_tap","args":{"points":[1,2]}}""").contains("必须是对象"))
        assertTrue(err("""{"action":"multi_tap","args":{"points":[{"x":-1,"y":2}]}}""").contains("负数"))
        assertTrue(err("""{"action":"multi_tap","args":{"x":10,"y":"abc","count":2}}""").contains("数字"))
        assertTrue(err("""{"action":"multi_tap","args":{"x":10,"y":20,"count":0}}""").contains("1..30"))
        assertTrue(err("""{"action":"multi_tap","args":{"x":10,"y":20,"count":31}}""").contains("1..30"))
        assertTrue(
            err("""{"action":"multi_tap","args":{"points":[{"x":1,"y":2,"count":20},{"x":3,"y":4,"count":20}]}}""")
                .contains("总点击次数最多 30")
        )
        assertTrue(
            err("""{"action":"multi_tap","args":{"x":1,"y":2,"count":20,"interval_ms":2000}}""")
                .contains("总时长超过")
        )
    }

    @Test
    fun parsesComboAndTopLevelDefaults() {
        val decision = ok(
            """{"thought":"边跑边放技能","action":"combo","args":{"holds":[{"x":200,"y":1700,"duration_ms":2500}],"taps":[{"x":930,"y":1800,"count":5,"interval_ms":450,"start_ms":250},{"x":830,"y":1750,"count":2}],"interval_ms":500,"start_ms":100,"tap_ms":40}}"""
        ) as AgentDecision.Act
        assertEquals("边跑边放技能", decision.thought)
        assertEquals(
            AgentAction.Combo(
                holds = listOf(HoldTarget(200, 1700, 2500)),
                taps = listOf(
                    ComboTapTarget(930, 1800, 5, 450, 250),
                    ComboTapTarget(830, 1750, 2, 500, 100)
                ),
                tapDurationMs = 40
            ),
            decision.action
        )
        val alias = ok(
            """{"action":"连招","args":{"holds":[{"x":1,"y":2}],"taps":[{"x":3,"y":4}]}}"""
        ) as AgentDecision.Act
        assertEquals(
            AgentAction.Combo(
                holds = listOf(HoldTarget(1, 2, 3000)),
                taps = listOf(ComboTapTarget(3, 4, 1, 400, 0)),
                tapDurationMs = 50
            ),
            alias.action
        )
    }

    @Test
    fun rejectsInvalidComboArguments() {
        assertTrue(err("""{"action":"combo","args":{}}""").contains("holds"))
        assertTrue(err("""{"action":"combo","args":{"holds":[]}}""").contains("holds"))
        assertTrue(err("""{"action":"combo","args":{"holds":"abc","taps":[{"x":1,"y":2}]}}""").contains("数组"))
        assertTrue(err("""{"action":"combo","args":{"holds":[{"x":1,"y":2}],"taps":[]}}""").contains("taps"))
        assertTrue(err("""{"action":"combo","args":{"holds":[{"x":-1,"y":2}],"taps":[{"x":3,"y":4}]}}""").contains("负数"))
        assertTrue(
            err("""{"action":"combo","args":{"holds":[{"x":1,"y":2},{"x":3,"y":4},{"x":5,"y":6}],"taps":[{"x":7,"y":8}]}}""")
                .contains("最多支持 2 个按住点")
        )
        assertTrue(
            err("""{"action":"combo","args":{"holds":[{"x":1,"y":2}],"taps":[{"x":3,"y":4,"count":9}]}}""")
                .contains("1..8")
        )
        assertTrue(
            err("""{"action":"combo","args":{"holds":[{"x":1,"y":2,"duration_ms":14000}],"taps":[{"x":3,"y":4,"count":2,"interval_ms":600,"start_ms":14500}]}}""")
                .contains("总时长超过")
        )
    }

    @Test
    fun parsesWaitAndClampsRange() {
        assertEquals(AgentDecision.Act("", AgentAction.Wait(800)), ok("""{"action":"wait","args":{}}"""))
        assertEquals(AgentDecision.Act("", AgentAction.Wait(100)), ok("""{"action":"wait","args":{"ms":1}}"""))
        assertEquals(AgentDecision.Act("", AgentAction.Wait(15000)), ok("""{"action":"wait","args":{"ms":99999}}"""))
        assertTrue(err("""{"action":"wait","args":{"ms":"soon"}}""").contains("数字"))
    }

    @Test
    fun reportsUnknownAndMalformedOutputs() {
        assertTrue(err("""{"action":"teleport","args":{}}""").contains("不支持"))
        assertTrue(err("""{"foo":"bar"}""").contains("缺少 action"))
        assertTrue(err("not json at all").contains("JSON"))
        assertTrue(err("   ").contains("空"))
        assertTrue(err("""{"action":"tap","args":{"x":1,"y":2}""").contains("JSON"))
        assertTrue(err("x".repeat(130_000)).contains("过长"))
    }

    @Test
    fun outcomeHelpersWork() {
        val ok = ParseOutcome.ok(AgentDecision.Finish("", "done"))
        assertTrue(ok.isSuccess)
        assertTrue(ok.error == null)
        val fail = ParseOutcome.fail("bad")
        assertFalse(fail.isSuccess)
        assertEquals("bad", fail.error)
    }
}