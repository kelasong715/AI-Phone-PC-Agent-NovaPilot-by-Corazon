package com.novapilot.agent

import com.novapilot.agent.core.IntBounds
import com.novapilot.agent.core.ObservationFormatter
import com.novapilot.agent.core.PromptBuilder
import com.novapilot.agent.core.ScreenCoordinateSpace
import com.novapilot.agent.core.ScreenElement
import com.novapilot.agent.core.ScreenObservation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.6.1：截图、控件中心与手势坐标统一到同一观察画布，修复「个别点击偏到相邻行」。 */
class ClickPrecisionV161Test {

    @Test
    fun canvasMatchesScreenshotLongestEdge() {
        assertEquals(ScreenCoordinateSpace.Canvas(578, 1280), ScreenCoordinateSpace.canvasSize(1264, 2800))
        assertEquals(ScreenCoordinateSpace.Canvas(576, 1280), ScreenCoordinateSpace.canvasSize(1080, 2400))
        assertEquals(ScreenCoordinateSpace.Canvas(720, 1280), ScreenCoordinateSpace.canvasSize(720, 1280))
        assertEquals(ScreenCoordinateSpace.Canvas(360, 640), ScreenCoordinateSpace.canvasSize(360, 640))
        // 横屏/平板也按最长边缩放
        assertEquals(ScreenCoordinateSpace.Canvas(1280, 800), ScreenCoordinateSpace.canvasSize(2560, 1600))
    }

    @Test
    fun realTapPointRoundTripsWithinOnePixelOnCanvas() {
        val realW = 1264
        val realH = 2800
        val canvas = ScreenCoordinateSpace.canvasSize(realW, realH)

        // 微信聊天列表「柯」一行中心 (632, 1400) 在真实屏幕上的坐标
        val cx = ScreenCoordinateSpace.toCanvasX(632f, realW, canvas.width)
        val cy = ScreenCoordinateSpace.toCanvasY(1400f, realH, canvas.height)
        assertEquals(289f, cx, 0.7f)
        assertEquals(640f, cy, 0.7f)

        val backX = ScreenCoordinateSpace.toScreenX(cx, canvas.width, realW)
        val backY = ScreenCoordinateSpace.toScreenY(cy, canvas.height, realH)
        assertEquals(632f, backX, 1.5f)
        assertEquals(1400f, backY, 1.5f)

        // 相邻两行的间距在画布上依然清晰（约 100px 以上），不会被压扁到难以区分
        val nextRowY = ScreenCoordinateSpace.toCanvasY(1720f, realH, canvas.height)
        assertTrue(nextRowY - cy > 100f)
    }

    @Test
    fun elementBoundsAreScaledIntoCanvasAndCentersMatchScreenshot() {
        val bounds = IntBounds(40, 1300, 900, 1500)
        val scaled = ScreenCoordinateSpace.scaleBounds(bounds, 1264, 2800)
        val canvas = ScreenCoordinateSpace.canvasSize(1264, 2800)
        assertTrue(scaled.left >= 0 && scaled.right <= canvas.width)
        assertTrue(scaled.top >= 0 && scaled.bottom <= canvas.height)
        val centerX = ScreenCoordinateSpace.toScreenX(scaled.centerX.toFloat(), canvas.width, 1264)
        val centerY = ScreenCoordinateSpace.toScreenY(scaled.centerY.toFloat(), canvas.height, 2800)
        assertEquals(bounds.centerX.toFloat(), centerX, 2f)
        assertEquals(bounds.centerY.toFloat(), centerY, 2f)
    }

    @Test
    fun scaleElementKeepsIdentityWhenScreenWithinLimit() {
        val element = ScreenElement(index = 1, text = "柯", bounds = IntBounds(10, 20, 110, 80), clickable = true)
        val scaled = ScreenCoordinateSpace.scaleElement(element, 720, 1280)
        assertEquals(element.bounds, scaled.bounds)
        assertEquals(10, scaled.bounds.left)
        assertEquals(80, scaled.bounds.bottom)
    }

    @Test
    fun oldFullScreenPixelCoordinatesAreRejectedByCanvasRange() {
        val canvas = ScreenCoordinateSpace.canvasSize(1264, 2800)
        assertTrue(canvas.contains(289, 640))
        // 模型若误把旧 1080×2400/1264×2800 像素坐标直接发回来，会超出 578×1280 画布并被明确拦截
        assertFalse(canvas.contains(1080, 2400))
        assertFalse(canvas.contains(632, 1400))
        assertFalse(canvas.contains(-1, 10))
        assertFalse(canvas.contains(10, 1280))
    }

    @Test
    fun hitElementFindsSmallestLabeledElementUnderFinger() {
        val rowLabel = ScreenElement(index = 1, text = "柯", bounds = IntBounds(80, 600, 180, 680), clickable = true)
        val rowHint = ScreenElement(index = 2, text = "行", bounds = IntBounds(80, 690, 130, 720))
        val other = ScreenElement(index = 3, text = "JOEBOND", bounds = IntBounds(80, 330, 320, 380), clickable = true)
        val elements = listOf(other, rowLabel, rowHint)

        assertEquals("柯", ScreenCoordinateSpace.labelOf(ScreenCoordinateSpace.hitElement(elements, 120, 640)!!))
        assertNull(ScreenCoordinateSpace.hitElement(elements, 500, 1000))
        // 命中无文字控件的空白区域时不产生误报
        val blankOnly = listOf(ScreenElement(index = 9, bounds = IntBounds(0, 0, 100, 100)))
        assertNotNull(ScreenCoordinateSpace.hitElement(blankOnly, 50, 50))
        assertEquals("", ScreenCoordinateSpace.labelOf(blankOnly.first()))
    }

    @Test
    fun observationFormatterTellsModelScreenshotAndCoordinatesShareSameCanvas() {
        val obs = ScreenObservation(
            width = 578,
            height = 1280,
            packageName = "com.tencent.mm",
            appLabel = "微信",
            elements = listOf(ScreenElement(index = 1, text = "柯", bounds = IntBounds(80, 600, 180, 680), clickable = true)),
            screenshotBase64 = "QUJD"
        )
        val text = ObservationFormatter.format(obs)
        assertTrue(text.startsWith("当前屏幕坐标：578×1280 像素（与附图尺寸一致）｜应用：微信（com.tencent.mm）"))
        assertTrue(text.contains("中心点 (x,y) 均使用上面 578×1280 的坐标范围"))
        assertTrue(text.contains("[1] 「柯」 可点击 中心(130,640)"))
        assertTrue(text.contains("像素尺寸为 578×1280，与上面坐标范围一致"))
    }

    @Test
    fun systemPromptNoLongerHardcodesLargeScreenExamples() {
        val prompt = PromptBuilder.SYSTEM_PROMPT
        assertTrue(prompt.contains("当前屏幕坐标 W×H"))
        assertTrue(prompt.contains("与附图尺寸一致"))
        assertTrue(prompt.contains("不是固定 1080×2400"))
        assertTrue(prompt.contains("落点命中控件"))
        assertTrue(prompt.contains("先确认新页面的标题或首条内容是否就是目标"))
        // 旧的 1080×2400 大坐标示例会诱导小画布模型越界，不应再出现
        listOf("\"x\":930", "\"x\":540", "\"y\":1800", "\"y\":1700", "\"y\":1700").forEach { old ->
            assertFalse("prompt still contains old example $old", prompt.contains(old))
        }
        val ruleExample = Regex("""- tap：点击屏幕坐标，args=\{"x":(\d+),"y":(\d+)\}""").find(prompt)
        assertNotNull(ruleExample)
        val x = ruleExample!!.groupValues[1].toInt()
        val y = ruleExample.groupValues[2].toInt()
        // 示例坐标在最小常见画布 360×640 内也应合法
        assertTrue(ScreenCoordinateSpace.Canvas(360, 640).contains(x, y))
    }
}