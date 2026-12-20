package com.novapilot.agent.core

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 统一「模型看到的坐标空间」与「设备真实屏幕像素」。
 *
 * 无障碍服务返回的控件 bounds 和真正派发触摸都需要真实屏幕像素；
 * 但发给模型的截图为了控制请求体积会把最长边缩放到 [MAX_DIMENSION]。
 * 如果观察文本仍报真实尺寸（例如 1264×2800）而附图只有 578×1280，
 * 模型按截图估出来的坐标就会整体偏小/错位，表现为「大部分时候准、个别行点错」。
 *
 * 这里引入与截图完全一致的「观察画布」：
 * - 屏幕最长边 <= [MAX_DIMENSION] 时画布就是真实像素；
 * - 超过时按比例等比缩放，观察尺寸、控件中心与截图尺寸全部使用画布坐标；
 * - 执行 tap / long_press / multi_tap / combo / swipe 前再把画布坐标映射回真实像素。
 */
object ScreenCoordinateSpace {
    const val MAX_DIMENSION = 1280

    data class Canvas(val width: Int, val height: Int) {
        fun contains(x: Int, y: Int): Boolean = x in 0 until width && y in 0 until height
    }

    fun canvasSize(screenWidth: Int, screenHeight: Int): Canvas {
        val w = screenWidth.coerceAtLeast(1)
        val h = screenHeight.coerceAtLeast(1)
        val longest = max(w, h)
        if (longest <= MAX_DIMENSION) return Canvas(w, h)
        val scale = MAX_DIMENSION.toFloat() / longest
        return Canvas(
            (w * scale).roundToInt().coerceAtLeast(1),
            (h * scale).roundToInt().coerceAtLeast(1)
        )
    }

    /** 把真实屏幕上的控件边界缩放到观察画布，坐标始终落在画布范围内。 */
    fun scaleBounds(bounds: IntBounds, screenWidth: Int, screenHeight: Int): IntBounds {
        val sw = screenWidth.coerceAtLeast(1)
        val sh = screenHeight.coerceAtLeast(1)
        val canvas = canvasSize(sw, sh)
        val left = bounds.left.coerceIn(0, sw - 1)
        val top = bounds.top.coerceIn(0, sh - 1)
        val right = bounds.right.coerceIn(left + 1, sw)
        val bottom = bounds.bottom.coerceIn(top + 1, sh)
        if (canvas.width == sw && canvas.height == sh) {
            return IntBounds(left, top, right, bottom)
        }
        val sx = canvas.width.toFloat() / sw
        val sy = canvas.height.toFloat() / sh
        val cLeft = (left * sx).roundToInt().coerceIn(0, canvas.width - 1)
        val cTop = (top * sy).roundToInt().coerceIn(0, canvas.height - 1)
        val cRight = (right * sx).roundToInt().coerceIn(cLeft + 1, canvas.width)
        val cBottom = (bottom * sy).roundToInt().coerceIn(cTop + 1, canvas.height)
        return IntBounds(cLeft, cTop, cRight, cBottom)
    }

    fun scaleElement(element: ScreenElement, screenWidth: Int, screenHeight: Int): ScreenElement {
        return element.copy(bounds = scaleBounds(element.bounds, screenWidth, screenHeight))
    }

    /** 画布坐标 → 真实屏幕坐标（用于派发触摸，结果限制在屏幕内）。 */
    fun toScreenX(canvasX: Float, canvasWidth: Int, screenWidth: Int): Float {
        if (canvasWidth <= 0 || screenWidth <= 0) return 0f
        return (canvasX * screenWidth / canvasWidth.toFloat()).coerceIn(0f, (screenWidth - 1).toFloat())
    }

    fun toScreenY(canvasY: Float, canvasHeight: Int, screenHeight: Int): Float {
        if (canvasHeight <= 0 || screenHeight <= 0) return 0f
        return (canvasY * screenHeight / canvasHeight.toFloat()).coerceIn(0f, (screenHeight - 1).toFloat())
    }

    /** 真实屏幕坐标 → 画布坐标（用于单测与把节点中心换算到观察空间）。 */
    fun toCanvasX(screenX: Float, screenWidth: Int, canvasWidth: Int): Float {
        if (screenWidth <= 0 || canvasWidth <= 0) return 0f
        return (screenX * canvasWidth / screenWidth.toFloat()).coerceIn(0f, (canvasWidth - 1).toFloat())
    }

    fun toCanvasY(screenY: Float, screenHeight: Int, canvasHeight: Int): Float {
        if (screenHeight <= 0 || canvasHeight <= 0) return 0f
        return (screenY * canvasHeight / screenHeight.toFloat()).coerceIn(0f, (canvasHeight - 1).toFloat())
    }

    /**
     * 查找画布坐标命中的已知控件（多个重叠时取面积最小、有文字/描述的那个）。
     * 仅用于给模型补充落点反馈，不参与点击坐标计算，命中不到也不影响操作。
     */
    fun hitElement(elements: List<ScreenElement>, canvasX: Int, canvasY: Int): ScreenElement? {
        val hits = elements.filter { el ->
            val b = el.bounds
            canvasX in b.left until b.right && canvasY in b.top until b.bottom
        }
        if (hits.isEmpty()) return null
        val labeled = hits.filter { !it.text.isNullOrBlank() || !it.description.isNullOrBlank() }
        val pool = labeled.ifEmpty { hits }
        return pool.minByOrNull { it.bounds.width.toLong() * it.bounds.height.toLong() }
    }

    fun labelOf(element: ScreenElement): String {
        return element.text?.trim().takeUnless { it.isNullOrEmpty() }
            ?: element.description?.trim().takeUnless { it.isNullOrEmpty() }
            ?: element.hint?.trim().orEmpty()
    }
}