package com.novapilot.agent.accessibility

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import com.novapilot.agent.core.AnnotationShape
import com.novapilot.agent.core.LiveAnnotation
import com.novapilot.agent.core.LiveOrbMotion
import com.novapilot.agent.core.LivePhase
import com.novapilot.agent.core.LiveUiState
import com.novapilot.agent.core.LiveVisualMode
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * 实时互动悬浮层（v1.8.4 星轨悬浮球）：
 * 1) 左上角只有一颗 64dp 的透明悬浮球（星球 + 3 条星轨，无任何对话框/胶囊背景/文字/按钮）：
 *    - 倾听（接收语音）：不旋转，整颗星球与星轨做呼吸式放大/缩小；播报转紫、呼吸略快；
 *    - 思考/干活（连接、思考、执行）：星轨各自以不同速度、相反方向旋转；
 *    - 暂停：灰蓝静止；出错/待确认：红橙或琥珀色脉冲；
 *    - 单指拖动可移动位置，单击打开 App 的实时页面（控制按钮在通知栏与实时页内）。
 * 2) 全屏透明标注层（不拦截触摸）：绘制 AI 通过 annotate 动作发来的圆圈/方框/箭头/标点及文字。
 * 使用 TYPE_ACCESSIBILITY_OVERLAY，无需普通悬浮窗权限。
 */
@SuppressLint("ClickableViewAccessibility")
private const val STAR_ORB_RADIUS_RATIO = 0.175f

class LiveHudOverlay(
    private val service: AccessibilityService,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onOpenLive()
    }

    private val wm: WindowManager = service.getSystemService(WindowManager::class.java)
    private val density = service.resources.displayMetrics.density

    private val starOrb = StarOrbHudView(service)
    private val annotationCanvas = AnnotationCanvasView(service)

    private val orbSize = dp(64)

    private val hudParams = WindowManager.LayoutParams().apply {
        type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        format = PixelFormat.TRANSLUCENT
        flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        gravity = Gravity.TOP or Gravity.START
        width = orbSize
        height = orbSize
        x = dp(8)
        y = dp(40)
    }

    private val annotationParams = WindowManager.LayoutParams().apply {
        type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        format = PixelFormat.TRANSLUCENT
        flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        gravity = Gravity.TOP or Gravity.START
        width = WindowManager.LayoutParams.MATCH_PARENT
        height = WindowManager.LayoutParams.MATCH_PARENT
    }

    private var hudAdded = false
    private var annotationAdded = false

    fun render(state: LiveUiState) {
        if (!state.active) {
            hideHud()
            if (state.annotations.isEmpty()) hideAnnotations() else annotationCanvas.setAnnotations(emptyList())
            return
        }
        showHud()
        starOrb.setOrbMode(resolveMode(state))
        if (state.annotations.isNotEmpty()) {
            showAnnotations()
            annotationCanvas.setAnnotations(state.annotations)
        } else {
            hideAnnotations()
        }
    }

    private fun resolveMode(state: LiveUiState): OrbMode = when {
        state.pendingConfirmation != null && !state.paused && state.phase != LivePhase.ERROR -> OrbMode.CONFIRM
        state.paused || state.phase == LivePhase.PAUSED -> OrbMode.PAUSED
        state.phase == LivePhase.ERROR -> OrbMode.ERROR
        state.phase == LivePhase.LISTENING && state.speaking -> OrbMode.SPEAKING
        state.phase == LivePhase.LISTENING || state.phase == LivePhase.IDLE -> OrbMode.LISTENING
        else -> OrbMode.WORKING
    }

    private fun showHud() {
        if (hudAdded) return
        // 每次开始实时互动都回到左上角；用户拖动后只在本次会话内记住位置。
        hudParams.x = dp(8)
        hudParams.y = dp(40)
        runCatching {
            wm.addView(starOrb, hudParams)
            hudAdded = true
        }.onFailure { hudAdded = false }
    }

    private fun hideHud() {
        if (!hudAdded) return
        runCatching { wm.removeView(starOrb) }
        hudAdded = false
        starOrb.setOrbMode(OrbMode.IDLE)
    }

    private fun showAnnotations() {
        if (annotationAdded) return
        runCatching {
            wm.addView(annotationCanvas, annotationParams)
            annotationAdded = true
        }.onFailure { annotationAdded = false }
    }

    private fun hideAnnotations() {
        if (!annotationAdded) return
        annotationCanvas.setAnnotations(emptyList())
        runCatching { wm.removeView(annotationCanvas) }
        annotationAdded = false
    }

    fun destroy() {
        hideHud()
        hideAnnotations()
    }

    private fun dp(value: Int): Int = (value * density + 0.5f).toInt()

    private enum class OrbMode { IDLE, LISTENING, SPEAKING, WORKING, PAUSED, ERROR, CONFIRM }

    private data class OrbPalette(
        val light: Int,
        val mid: Int,
        val deep: Int,
        val rim: Int,
        val glow: Int,
        val glowAlpha: Int,
        val ring: Int,
        val ringAlpha: Int,
        val satellite: Int,
        val glyph: Int
    )

    private fun orbPalette(mode: OrbMode): OrbPalette = when (mode) {
        OrbMode.LISTENING -> OrbPalette(
            light = 0xFFDDFBFF.toInt(), mid = 0xFF57D2FF.toInt(), deep = 0xFF1F4CE0.toInt(),
            rim = 0xFFE9FDFF.toInt(), glow = 0xFF5FE8FF.toInt(), glowAlpha = 96,
            ring = 0xFF7FEFFF.toInt(), ringAlpha = 155, satellite = 0xFFF2FFFF.toInt(), glyph = 0xFF08204D.toInt()
        )
        OrbMode.SPEAKING -> OrbPalette(
            light = 0xFFF3E9FF.toInt(), mid = 0xFFB39BFF.toInt(), deep = 0xFF5241D8.toInt(),
            rim = 0xFFF7F0FF.toInt(), glow = 0xFFB79CFF.toInt(), glowAlpha = 100,
            ring = 0xFFC9B8FF.toInt(), ringAlpha = 165, satellite = 0xFFFAF5FF.toInt(), glyph = 0xFF1B0D52.toInt()
        )
        OrbMode.WORKING -> OrbPalette(
            light = 0xFFDFFFFC.toInt(), mid = 0xFF5AE8FF.toInt(), deep = 0xFF2A45EE.toInt(),
            rim = 0xFFE4FEFF.toInt(), glow = 0xFF4BEAFF.toInt(), glowAlpha = 112,
            ring = 0xFF8CF5FF.toInt(), ringAlpha = 190, satellite = 0xFFFFFFFF.toInt(), glyph = 0xFF071A4E.toInt()
        )
        OrbMode.IDLE -> OrbPalette(
            light = 0xFFEAF9FF.toInt(), mid = 0xFF7DD2FF.toInt(), deep = 0xFF4063DF.toInt(),
            rim = 0xFFE8F8FF.toInt(), glow = 0xFF6FD8FF.toInt(), glowAlpha = 72,
            ring = 0xFF9BDCFF.toInt(), ringAlpha = 125, satellite = 0xFFF0FBFF.toInt(), glyph = 0xFF0D1E4B.toInt()
        )
        OrbMode.PAUSED -> OrbPalette(
            light = 0xFFF0F5FB.toInt(), mid = 0xFFB5C4D8.toInt(), deep = 0xFF61728D.toInt(),
            rim = 0xFFE6EEF8.toInt(), glow = 0xFF9FB2CC.toInt(), glowAlpha = 44,
            ring = 0xFFB6C4D8.toInt(), ringAlpha = 100, satellite = 0xFFE7EEF8.toInt(), glyph = 0xFF1B2A42.toInt()
        )
        OrbMode.ERROR -> OrbPalette(
            light = 0xFFFFE4E6.toInt(), mid = 0xFFFF8D9B.toInt(), deep = 0xFFC93656.toInt(),
            rim = 0xFFFFEFF0.toInt(), glow = 0xFFFF6F80.toInt(), glowAlpha = 104,
            ring = 0xFFFF98A5.toInt(), ringAlpha = 160, satellite = 0xFFFFF3F4.toInt(), glyph = 0xFFFFFFFF.toInt()
        )
        OrbMode.CONFIRM -> OrbPalette(
            light = 0xFFFFF6DE.toInt(), mid = 0xFFFFCB66.toInt(), deep = 0xFFD98918.toInt(),
            rim = 0xFFFFF8E8.toInt(), glow = 0xFFFFBE4F.toInt(), glowAlpha = 96,
            ring = 0xFFFFD587.toInt(), ringAlpha = 165, satellite = 0xFFFFFCF2.toInt(), glyph = 0xFF4A2A00.toInt()
        )
    }

    /**
     * 悬浮星轨球（64dp 透明窗口内自绘，无背景框、无文字、无按钮）：
     * - 中心是一颗径向渐变星球（球体高光 + 亮边）；
     * - 外圈 3 条不同倾角的椭圆星轨，每条星轨上各有一颗卫星光点；
     * - 倾听/播报：星轨静止，整颗星球与星轨随呼吸放大缩小（播报偏紫、更快）；
     * - 思考/干活：三条星轨以不同周期（2s / 3s / 4s）相反方向相对旋转；
     * - 暂停/出错/待确认：灰蓝静止、红橙/琥珀脉冲，并在星球中心显示暂停条或感叹号。
     */
    private inner class StarOrbHudView(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val oval = RectF()

        private var mode = OrbMode.IDLE
        private var animating = false
        private var palette = orbPalette(OrbMode.IDLE)
        private val coreShaders = HashMap<OrbMode, Shader>()
        private val glowShaders = HashMap<OrbMode, Shader>()
        private var sizedW = 0
        private var sizedH = 0
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private var startRawX = 0f
        private var startRawY = 0f
        private var startX = 0
        private var startY = 0
        private var downAt = 0L
        private var dragging = false

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startRawX = event.rawX
                    startRawY = event.rawY
                    startX = hudParams.x
                    startY = hudParams.y
                    downAt = SystemClock.uptimeMillis()
                    dragging = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - startRawX
                    val dy = event.rawY - startRawY
                    if (!dragging && hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                        dragging = true
                    }
                    if (dragging) {
                        val metrics = service.resources.displayMetrics
                        val maxX = (metrics.widthPixels - orbSize).coerceAtLeast(0)
                        val maxY = (metrics.heightPixels - orbSize).coerceAtLeast(0)
                        hudParams.x = (startX + dx.toInt()).coerceIn(0, maxX)
                        hudParams.y = (startY + dy.toInt()).coerceIn(0, maxY)
                        if (hudAdded) runCatching { wm.updateViewLayout(this@StarOrbHudView, hudParams) }
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragging) {
                        if (SystemClock.uptimeMillis() - downAt < 420L) performClick()
                    }
                    dragging = false
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        override fun performClick(): Boolean {
            super.performClick()
            callbacks.onOpenLive()
            return true
        }

        fun setOrbMode(newMode: OrbMode) {
            if (mode == newMode) return
            mode = newMode
            palette = orbPalette(newMode)
            animating = newMode != OrbMode.IDLE && newMode != OrbMode.PAUSED
            contentDescription = when (newMode) {
                OrbMode.LISTENING -> "星控实时悬浮球：正在接收语音"
                OrbMode.SPEAKING -> "星控实时悬浮球：正在播报"
                OrbMode.WORKING -> "星控实时悬浮球：正在思考"
                OrbMode.PAUSED -> "星控实时悬浮球：已暂停"
                OrbMode.ERROR -> "星控实时悬浮球：出错"
                OrbMode.CONFIRM -> "星控实时悬浮球：等待确认，点击打开实时页面"
                OrbMode.IDLE -> "星控实时悬浮球"
            }
            invalidate()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            sizedW = w
            sizedH = h
            coreShaders.clear()
            glowShaders.clear()
            val cx = w / 2f
            val cy = h / 2f
            val orbR = min(w, h) * STAR_ORB_RADIUS_RATIO
            for (m in OrbMode.values()) {
                val p = orbPalette(m)
                coreShaders[m] = RadialGradient(
                    cx - orbR * 0.34f,
                    cy - orbR * 0.38f,
                    orbR * 1.75f,
                    intArrayOf(p.light, p.mid, p.deep),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP
                )
                val alpha = (p.glowAlpha.coerceIn(0, 255) shl 24) or (p.glow and 0x00FFFFFF)
                glowShaders[m] = RadialGradient(
                    cx, cy, min(w, h) * 0.45f,
                    intArrayOf(alpha, p.glow and 0x00FFFFFF),
                    floatArrayOf(0.22f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val s = min(w, h)
            if (s <= 0f || sizedW != width || sizedH != height) return
            val cx = w / 2f
            val cy = h / 2f
            val now = SystemClock.uptimeMillis()
            val visualMode = when (mode) {
                OrbMode.LISTENING -> LiveVisualMode.LISTENING
                OrbMode.SPEAKING -> LiveVisualMode.LISTENING
                OrbMode.WORKING -> LiveVisualMode.WORKING
                OrbMode.PAUSED -> LiveVisualMode.PAUSED
                OrbMode.ERROR -> LiveVisualMode.ERROR
                OrbMode.CONFIRM -> LiveVisualMode.IDLE
                OrbMode.IDLE -> LiveVisualMode.IDLE
            }
            val effectiveMode = if (mode == OrbMode.CONFIRM) LiveVisualMode.ERROR else visualMode
            val speaking = mode == OrbMode.SPEAKING
            val periodMs = if (mode == OrbMode.CONFIRM) {
                900
            } else {
                LiveOrbMotion.breathPeriodMs(effectiveMode, speaking)
            }
            val breath = ((sin(now.toDouble() / periodMs * Math.PI * 2.0) + 1.0) / 2.0).toFloat()
            val motionScale = LiveOrbMotion.scaleFor(effectiveMode, breath, speaking)
            // 悬浮球很小，把呼吸幅度放大 1.8 倍让“放大/缩小”一眼可见；思考时只保留极轻呼吸，主要靠星轨旋转表达。
            val gain = when (mode) {
                OrbMode.LISTENING -> 1.9f
                OrbMode.SPEAKING -> 1.8f
                OrbMode.WORKING -> 1.25f
                OrbMode.CONFIRM -> 1.4f
                OrbMode.ERROR -> 1.2f
                else -> 1.0f
            }
            val scale = 1f + (motionScale - 1f) * gain

            canvas.save()
            canvas.scale(scale, scale, cx, cy)

            // 1) 柔光外晕
            glowPaint.shader = glowShaders[mode]
            canvas.drawCircle(cx, cy, s * 0.45f, glowPaint)
            glowPaint.shader = null

            // 2) 三条星轨（不同倾角、不同长短轴；思考时各自相对旋转）
            val ringMajor = floatArrayOf(0.405f, 0.360f, 0.305f)
            val ringMinor = floatArrayOf(0.135f, 0.112f, 0.092f)
            val baseTilt = floatArrayOf(-24f, 42f, 84f)
            for (index in 0 until 3) {
                val spin = LiveOrbMotion.ringRotationDegrees(visualMode, now, index)
                val angle = baseTilt[index] + spin
                val a = s * ringMajor[index]
                val b = s * ringMinor[index]
                canvas.save()
                canvas.rotate(angle, cx, cy)

                ringPaint.color = palette.ring
                ringPaint.alpha = when (mode) {
                    OrbMode.WORKING -> palette.ringAlpha
                    OrbMode.LISTENING, OrbMode.SPEAKING -> (palette.ringAlpha * (0.72f + 0.28f * breath)).toInt()
                    OrbMode.IDLE -> (palette.ringAlpha * 0.8f).toInt()
                    else -> palette.ringAlpha
                }.coerceIn(0, 255)
                ringPaint.strokeWidth = max(1.05f * density, s * (if (index == 0) 0.026f else 0.020f))
                oval.set(cx - a, cy - b, cx + a, cy + b)
                canvas.drawOval(oval, ringPaint)

                // 星轨上的卫星光点（贴在本轨最外侧点，随轨道一起转）
                val dotX = cx + a * 0.96f
                val dotY = cy
                val dotR = s * (if (index == 0) 0.035f else if (index == 1) 0.029f else 0.025f)
                dotPaint.color = palette.glow
                dotPaint.alpha = 95
                canvas.drawCircle(dotX, dotY, dotR * 2.1f, dotPaint)
                dotPaint.color = palette.satellite
                dotPaint.alpha = when (mode) {
                    OrbMode.PAUSED -> 150
                    OrbMode.LISTENING, OrbMode.SPEAKING -> (190 + 60 * breath).toInt().coerceAtMost(255)
                    else -> 255
                }
                canvas.drawCircle(dotX, dotY, dotR, dotPaint)

                // 第二颗更小的尾迹光点（强调旋转方向）
                val tailAngle = -0.34f
                val tailX = cx + a * cos(tailAngle.toDouble()).toFloat()
                val tailY = cy + b * sin(tailAngle.toDouble()).toFloat()
                dotPaint.color = palette.ring
                dotPaint.alpha = if (mode == OrbMode.WORKING) 150 else 85
                canvas.drawCircle(tailX, tailY, dotR * 0.48f, dotPaint)

                canvas.restore()
            }

            // 3) 中心星球（球体径向渐变 + 亮边 + 左上方高光）
            val orbR = s * STAR_ORB_RADIUS_RATIO
            corePaint.shader = coreShaders[mode]
            corePaint.alpha = 255
            canvas.drawCircle(cx, cy, orbR, corePaint)
            corePaint.shader = null

            ringPaint.color = palette.rim
            ringPaint.alpha = 220
            ringPaint.strokeWidth = max(1.25f * density, orbR * 0.11f)
            canvas.drawCircle(cx, cy, orbR, ringPaint)

            dotPaint.color = Color.WHITE
            dotPaint.alpha = if (mode == OrbMode.PAUSED) 120 else 175
            canvas.drawCircle(cx - orbR * 0.34f, cy - orbR * 0.38f, orbR * 0.17f, dotPaint)

            // 4) 中心符号：暂停 / 出错 / 待确认
            when (mode) {
                OrbMode.PAUSED -> drawPause(canvas, cx, cy, orbR)
                OrbMode.ERROR, OrbMode.CONFIRM -> drawExclamation(canvas, cx, cy, orbR)
                else -> Unit
            }

            canvas.restore()
            if (animating) postInvalidateOnAnimation()
        }

        private fun drawPause(canvas: Canvas, cx: Float, cy: Float, r: Float) {
            glyphPaint.color = palette.glyph
            glyphPaint.alpha = 255
            val barW = r * 0.20f
            val barH = r * 0.64f
            val offset = r * 0.25f
            for (sign in listOf(-1f, 1f)) {
                val left = cx + sign * offset - barW / 2f
                canvas.drawRoundRect(
                    left, cy - barH / 2f, left + barW, cy + barH / 2f,
                    barW / 2f, barW / 2f, glyphPaint
                )
            }
        }

        private fun drawExclamation(canvas: Canvas, cx: Float, cy: Float, r: Float) {
            glyphPaint.color = palette.glyph
            glyphPaint.alpha = 255
            val barW = r * 0.21f
            canvas.drawRoundRect(
                cx - barW / 2f, cy - r * 0.42f, cx + barW / 2f, cy + r * 0.12f,
                barW / 2f, barW / 2f, glyphPaint
            )
            canvas.drawCircle(cx, cy + r * 0.34f, r * 0.12f, glyphPaint)
        }

    }

    private class AnnotationCanvasView(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private var annotations: List<LiveAnnotation> = emptyList()
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.2f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 9f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            alpha = 62
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 13.5f * density
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#E8121C31")
        }
        private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.2f * density
        }
        private val path = Path()
        private val rect = RectF()
        private var shownAt = SystemClock.uptimeMillis()

        fun setAnnotations(list: List<LiveAnnotation>) {
            annotations = list
            shownAt = SystemClock.uptimeMillis()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (annotations.isEmpty()) return
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            // 进入时轻微缩放/淡入，突出显示位置
            val elapsed = (SystemClock.uptimeMillis() - shownAt).coerceIn(0L, 180L)
            val entrance = 0.86f + 0.14f * (elapsed / 180f)
            annotations.forEach { annotation ->
                drawAnnotation(canvas, annotation, w, h, entrance)
            }
        }

        private fun drawAnnotation(canvas: Canvas, a: LiveAnnotation, w: Float, h: Float, scale: Float) {
            val color = runCatching { Color.parseColor(a.colorHex) }.getOrDefault(Color.parseColor("#5FE8FF"))
            strokePaint.color = color
            glowPaint.color = color
            pillStrokePaint.color = color
            val x1 = a.x1 * w
            val y1 = a.y1 * h
            val x2 = (a.x2 ?: (a.x1 + 0.16f).coerceAtMost(0.95f)) * w
            val y2 = (a.y2 ?: (a.y1 - 0.07f).coerceAtLeast(0.08f)) * h
            val baseRadius = min(w, h) * 0.065f
            val labelAnchor: Pair<Float, Float>

            when (a.shape) {
                AnnotationShape.POINT -> {
                    val r = (baseRadius * 0.48f * scale).coerceAtLeast(22f * density)
                    fillPaint.color = Color.argb(58, Color.red(color), Color.green(color), Color.blue(color))
                    canvas.drawCircle(x1, y1, r, fillPaint)
                    canvas.drawCircle(x1, y1, r, glowPaint)
                    canvas.drawCircle(x1, y1, r, strokePaint)
                    canvas.drawCircle(x1, y1, 5.5f * density, fillPaint.apply { this.color = color })
                    labelAnchor = x1 to (y1 - r - 8f * density)
                }

                AnnotationShape.CIRCLE -> {
                    val r = max(baseRadius * scale, 34f * density)
                    canvas.drawCircle(x1, y1, r, glowPaint)
                    canvas.drawCircle(x1, y1, r, strokePaint)
                    // 中心小十字
                    val tick = 8f * density
                    canvas.drawLine(x1 - tick, y1, x1 + tick, y1, strokePaint)
                    canvas.drawLine(x1, y1 - tick, x1, y1 + tick, strokePaint)
                    labelAnchor = x1 to (y1 - r - 10f * density)
                }

                AnnotationShape.BOX -> {
                    val left = min(x1, x2)
                    val right = max(x1, x2)
                    val top = min(y1, y2)
                    val bottom = max(y1, y2)
                    val pad = 12f * density
                    val halfW = ((right - left) / 2f + pad).coerceAtLeast(34f * density)
                    val halfH = ((bottom - top) / 2f + pad).coerceAtLeast(26f * density)
                    val cx = (left + right) / 2f
                    val cy = (top + bottom) / 2f
                    rect.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
                    val corner = 14f * density
                    canvas.drawRoundRect(rect, corner, corner, glowPaint)
                    canvas.drawRoundRect(rect, corner, corner, strokePaint)
                    labelAnchor = cx to (rect.top - 8f * density)
                }

                AnnotationShape.ARROW -> {
                    val dx = x2 - x1
                    val dy = y2 - y1
                    val angle = atan2(dy, dx)
                    val length = max(1f, hypot(dx.toDouble(), dy.toDouble()).toFloat())
                    val startX = x1
                    val startY = y1
                    val endX = startX + (dx / length) * (length * scale)
                    val endY = startY + (dy / length) * (length * scale)
                    path.reset()
                    path.moveTo(startX, startY)
                    path.lineTo(endX, endY)
                    canvas.drawPath(path, glowPaint)
                    canvas.drawPath(path, strokePaint)
                    val head = 17f * density
                    val a1 = angle + Math.toRadians(150.0)
                    val a2 = angle - Math.toRadians(150.0)
                    path.reset()
                    path.moveTo(endX + head * cos(a1).toFloat(), endY + head * sin(a1).toFloat())
                    path.lineTo(endX, endY)
                    path.lineTo(endX + head * cos(a2).toFloat(), endY + head * sin(a2).toFloat())
                    canvas.drawPath(path, strokePaint)
                    fillPaint.color = color
                    canvas.drawCircle(startX, startY, 6f * density, fillPaint)
                    labelAnchor = (startX + endX) / 2f to (min(startY, endY) - 14f * density)
                }
            }

            if (a.label.isNotBlank()) {
                drawLabel(canvas, a.label.take(24), labelAnchor.first, labelAnchor.second, w, h)
            }
        }

        private fun drawLabel(canvas: Canvas, text: String, anchorX: Float, anchorY: Float, w: Float, h: Float) {
            val maxTextWidth = (w * 0.72f).coerceAtLeast(120f * density)
            val ellipsized = TextUtils.ellipsize(text, android.text.TextPaint(textPaint), maxTextWidth, TextUtils.TruncateAt.END).toString()
            val textWidth = textPaint.measureText(ellipsized)
            val fm = textPaint.fontMetrics
            val padH = 10f * density
            val padV = 6f * density
            val boxW = textWidth + padH * 2
            val boxH = (fm.descent - fm.ascent) + padV * 2
            val left = (anchorX - boxW / 2).coerceIn(8f * density, w - boxW - 8f * density)
            val top = (anchorY - boxH).coerceIn(26f * density, h - boxH - 8f * density)
            rect.set(left, top, left + boxW, top + boxH)
            val corner = boxH / 2f
            canvas.drawRoundRect(rect, corner, corner, pillPaint)
            canvas.drawRoundRect(rect, corner, corner, pillStrokePaint)
            val baseline = top + padV - fm.ascent
            canvas.drawText(ellipsized, left + padH, baseline, textPaint)
        }
    }
}