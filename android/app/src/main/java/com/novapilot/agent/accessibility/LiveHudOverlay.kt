package com.novapilot.agent.accessibility

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.novapilot.agent.core.AnnotationShape
import com.novapilot.agent.core.LiveAnnotation
import com.novapilot.agent.core.LivePhase
import com.novapilot.agent.core.LiveUiState
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * 实时互动悬浮层：
 * 1) 顶部状态 HUD（可拖动）：呼吸状态灯、实时标题、语音识别中的临时文字、当前步骤、延迟、开麦/静音、暂停/继续、停止；
 *    遇到敏感确认时展开「允许 / 拒绝」。
 * 2) 全屏透明标注层（不拦截触摸）：绘制 AI 通过 annotate 动作发来的圆圈/方框/箭头/标点及文字。
 * 使用 TYPE_ACCESSIBILITY_OVERLAY，无需普通悬浮窗权限。
 */
@SuppressLint("ClickableViewAccessibility", "SetTextI18n")
class LiveHudOverlay(
    private val service: AccessibilityService,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onStop()
        fun onToggleMic()
        fun onTogglePause()
        fun onConfirm(allow: Boolean)
    }

    private val wm: WindowManager = service.getSystemService(WindowManager::class.java)
    private val density = service.resources.displayMetrics.density
    private val screenWidth = service.resources.displayMetrics.widthPixels

    private val pulseDot = LivePulseDotView(service)
    private val titleView = TextView(service)
    private val subtitleView = TextView(service)
    private val metaView = TextView(service)
    private val micButton = TextView(service)
    private val pauseButton = TextView(service)
    private val stopButton = TextView(service)
    private val confirmLabel = TextView(service)
    private val allowButton = TextView(service)
    private val rejectButton = TextView(service)
    private val confirmRow = LinearLayout(service)

    private val dragArea = LinearLayout(service)
    private val root = LinearLayout(service)
    private val annotationCanvas = AnnotationCanvasView(service)

    private val hudParams = WindowManager.LayoutParams().apply {
        type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        format = PixelFormat.TRANSLUCENT
        flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        width = min(screenWidth - dp(24), dp(372)).coerceAtLeast(dp(260))
        height = WindowManager.LayoutParams.WRAP_CONTENT
        y = dp(10)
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

    init {
        buildViews()
    }

    fun render(state: LiveUiState) {
        if (!state.active) {
            hideHud()
            if (state.annotations.isEmpty()) hideAnnotations() else annotationCanvas.setAnnotations(emptyList())
            return
        }
        showHud()
        pulseDot.setPhase(state.phase, state.speaking)
        titleView.text = state.overlayTitle
        titleView.setTextColor(
            when (state.phase) {
                LivePhase.ERROR -> Color.parseColor("#FF8A8A")
                LivePhase.PAUSED -> Color.parseColor("#FFD27A")
                else -> Color.parseColor("#F4FBFF")
            }
        )
        val sub = when {
            state.lastPartial.isNotBlank() -> "听到：${state.lastPartial}"
            state.lastInstruction.isNotBlank() -> "指令：${state.lastInstruction}"
            else -> state.statusText
        }
        subtitleView.text = sub.take(96)
        subtitleView.visibility = if (sub.isBlank()) View.GONE else View.VISIBLE
        metaView.text = buildMeta(state)

        micButton.text = when {
            !state.micEnabled -> "开麦"
            state.micMuted -> "开麦"
            else -> "静音"
        }
        micButton.setTextColor(if (state.micEnabled && !state.micMuted) Color.parseColor("#5FE8FF") else Color.parseColor("#9FB2CC"))
        pauseButton.text = if (state.paused) "继续" else "暂停"
        pauseButton.visibility = if (state.phase == LivePhase.ERROR) View.GONE else View.VISIBLE

        val pending = state.pendingConfirmation
        if (pending != null) {
            confirmRow.visibility = View.VISIBLE
            confirmLabel.text = "需要确认：${pending.actionSummary.take(42)}"
        } else {
            confirmRow.visibility = View.GONE
        }

        if (state.annotations.isNotEmpty()) {
            showAnnotations()
            annotationCanvas.setAnnotations(state.annotations)
        } else {
            hideAnnotations()
        }
    }

    private fun buildMeta(state: LiveUiState): String {
        val parts = ArrayList<String>(3)
        parts.add(
            when (state.visualMode) {
                com.novapilot.agent.core.LiveVisualMode.LISTENING -> if (state.speaking) "播报" else "倾听"
                com.novapilot.agent.core.LiveVisualMode.WORKING -> "干活"
                com.novapilot.agent.core.LiveVisualMode.PAUSED -> "暂停"
                com.novapilot.agent.core.LiveVisualMode.ERROR -> "需处理"
                com.novapilot.agent.core.LiveVisualMode.IDLE -> "待机"
            }
        )
        if (state.currentStep > 0) parts.add("第 ${state.currentStep} 步")
        if (state.lastLatencyMs > 0) parts.add("${state.lastLatencyMs}ms")
        return parts.joinToString(" · ")
    }

    private fun buildViews() {
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(20).toFloat()
            setColor(Color.parseColor("#F2121C31"))
            setStroke(dp(1), Color.parseColor("#555FE8FF"))
        }
        root.orientation = LinearLayout.VERTICAL
        root.background = bg
        root.setPadding(dp(12), dp(9), dp(10), dp(9))
        root.elevation = dp(10).toFloat()

        dragArea.orientation = LinearLayout.HORIZONTAL
        dragArea.gravity = Gravity.CENTER_VERTICAL
        dragArea.setPadding(0, 0, 0, 0)
        dragArea.addView(pulseDot, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(8) })

        val textColumn = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
        }
        titleView.setTextColor(Color.parseColor("#F4FBFF"))
        titleView.textSize = 13.5f
        titleView.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        titleView.maxLines = 1
        titleView.ellipsize = TextUtils.TruncateAt.END
        subtitleView.setTextColor(Color.parseColor("#B9C9E2"))
        subtitleView.textSize = 11f
        subtitleView.maxLines = 1
        subtitleView.ellipsize = TextUtils.TruncateAt.END
        subtitleView.setPadding(0, dp(2), 0, 0)
        textColumn.addView(titleView)
        textColumn.addView(subtitleView)
        dragArea.addView(textColumn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        metaView.setTextColor(Color.parseColor("#7F96B8"))
        metaView.textSize = 10f
        metaView.maxLines = 1
        metaView.setPadding(dp(6), 0, dp(2), 0)
        dragArea.addView(metaView)
        root.addView(dragArea, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val actions = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(7), 0, 0)
        }
        stylePillButton(micButton, "#1C2A42")
        stylePillButton(pauseButton, "#1C2A42")
        stylePillButton(stopButton, "#3B1B24", "#FF9AA5")
        stopButton.text = "停止"
        micButton.setOnClickListener { callbacks.onToggleMic() }
        pauseButton.setOnClickListener { callbacks.onTogglePause() }
        stopButton.setOnClickListener { callbacks.onStop() }
        actions.addView(micButton)
        actions.addView(pauseButton)
        actions.addView(stopButton)
        root.addView(actions, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        confirmRow.orientation = LinearLayout.HORIZONTAL
        confirmRow.gravity = Gravity.CENTER_VERTICAL
        confirmRow.setPadding(0, dp(8), 0, 0)
        confirmRow.visibility = View.GONE
        confirmLabel.setTextColor(Color.parseColor("#FFD27A"))
        confirmLabel.textSize = 11.5f
        confirmLabel.maxLines = 2
        confirmLabel.ellipsize = TextUtils.TruncateAt.END
        confirmRow.addView(confirmLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        stylePillButton(allowButton, "#123B44", "#5FE8FF")
        stylePillButton(rejectButton, "#3B1B24", "#FF9AA5")
        allowButton.text = "允许"
        rejectButton.text = "拒绝"
        allowButton.setOnClickListener { callbacks.onConfirm(true) }
        rejectButton.setOnClickListener { callbacks.onConfirm(false) }
        confirmRow.addView(allowButton)
        confirmRow.addView(rejectButton)
        root.addView(confirmRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // 拖动只绑定在顶部标题区域，避免拦截按钮点击
        dragArea.setOnTouchListener(object : View.OnTouchListener {
            private var startRawX = 0f
            private var startRawY = 0f
            private var startX = 0
            private var startY = 0

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startRawX = event.rawX
                        startRawY = event.rawY
                        startX = hudParams.x
                        startY = hudParams.y
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - startRawX).toInt()
                        val dy = (event.rawY - startRawY).toInt()
                        val maxY = service.resources.displayMetrics.heightPixels - dp(120)
                        hudParams.x = (startX + dx).coerceIn(-screenWidth / 2, screenWidth / 2)
                        hudParams.y = (startY + dy).coerceIn(0, maxY.coerceAtLeast(dp(60)))
                        if (hudAdded) runCatching { wm.updateViewLayout(root, hudParams) }
                        return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> return true
                }
                return false
            }
        })
    }

    private fun stylePillButton(view: TextView, bgColor: String, textColor: String = "#EAF3FF") {
        view.textSize = 11.5f
        view.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        view.setTextColor(Color.parseColor(textColor))
        view.gravity = Gravity.CENTER
        view.setPadding(dp(10), dp(5), dp(10), dp(5))
        val drawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(12).toFloat()
            setColor(Color.parseColor(bgColor))
            setStroke(dp(1), Color.parseColor("#334F7FA8"))
        }
        view.background = drawable
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(6) }
        view.layoutParams = lp
    }

    private fun showHud() {
        if (hudAdded) return
        runCatching {
            wm.addView(root, hudParams)
            hudAdded = true
        }.onFailure { hudAdded = false }
    }

    private fun hideHud() {
        if (!hudAdded) return
        runCatching { wm.removeView(root) }
        hudAdded = false
        pulseDot.setPhase(LivePhase.IDLE)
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

    /**
     * 悬浮条左侧状态点，与主界面 LiveOrb 保持同一套语言：
     * - 倾听：慢速扩散涟漪 + 三根声波短柱（播报时转紫）；
     * - 干活：高速旋转双星环 + 轨道光点（连接/思考/执行统一）；
     * - 待机/暂停/出错：静态标识。
     */
    private class LivePulseDotView(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private var phase = LivePhase.IDLE
        private var speaking = false
        private var color = Color.parseColor("#5FE8FF")
        private var animating = false

        fun setPhase(phase: LivePhase, speaking: Boolean = false) {
            if (this.phase == phase && this.speaking == speaking) return
            this.phase = phase
            this.speaking = speaking
            color = when (phase) {
                LivePhase.LISTENING -> if (speaking) Color.parseColor("#B79CFF") else Color.parseColor("#5FE8FF")
                LivePhase.CONNECTING, LivePhase.THINKING -> Color.parseColor("#5FE8FF")
                LivePhase.ACTING -> Color.parseColor("#8CFFB5")
                LivePhase.PAUSED -> Color.parseColor("#9FB2CC")
                LivePhase.ERROR -> Color.parseColor("#FF7A86")
                LivePhase.IDLE -> Color.parseColor("#627793")
            }
            animating = phase == LivePhase.LISTENING || phase == LivePhase.CONNECTING ||
                phase == LivePhase.THINKING || phase == LivePhase.ACTING
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val s = min(width, height).toFloat()
            val t = (SystemClock.uptimeMillis() % 60_000L) / 1000f
            when (phase) {
                LivePhase.LISTENING -> drawListening(canvas, cx, cy, s, t)
                LivePhase.CONNECTING, LivePhase.THINKING, LivePhase.ACTING -> drawWorking(canvas, cx, cy, s, t)
                LivePhase.PAUSED -> drawPaused(canvas, cx, cy, s)
                LivePhase.ERROR -> drawError(canvas, cx, cy, s)
                LivePhase.IDLE -> drawIdle(canvas, cx, cy, s)
            }
            if (animating) postInvalidateOnAnimation()
        }

        private fun drawListening(canvas: Canvas, cx: Float, cy: Float, s: Float, t: Float) {
            // 两圈慢速扩散涟漪
            for (i in 0 until 2) {
                val fraction = ((t / 1.9f) + i * 0.5f) % 1f
                val radius = s * (0.24f + 0.26f * fraction)
                val alpha = ((1f - fraction) * (if (speaking) 210f else 160f)).toInt().coerceIn(0, 255)
                ringPaint.strokeWidth = 1.3f * density
                ringPaint.color = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
                canvas.drawCircle(cx, cy, radius, ringPaint)
            }
            // 三根对称声波短柱
            val barW = s * 0.10f
            val gap = s * 0.18f
            fillPaint.color = color
            val amp = if (speaking) 1f else 0.72f
            for (i in 0 until 3) {
                val wave = kotlin.math.sin(t * 5.2f + i * 1.1f).toFloat()
                val envelope = 1f - kotlin.math.abs(i - 1) * 0.32f
                val bh = s * (0.14f + amp * 0.26f * (0.4f + 0.6f * kotlin.math.abs(wave)) * envelope)
                val x = cx + (i - 1) * gap
                canvas.drawRoundRect(
                    x - barW / 2f, cy - bh / 2f, x + barW / 2f, cy + bh / 2f,
                    barW / 2f, barW / 2f, fillPaint
                )
            }
        }

        private fun drawWorking(canvas: Canvas, cx: Float, cy: Float, s: Float, t: Float) {
            val r = s * 0.40f
            // 顺时针快速彗尾弧
            ringPaint.strokeWidth = 1.8f * density
            ringPaint.color = color
            canvas.save()
            canvas.rotate((t * 420f) % 360f, cx, cy)
            canvas.drawArc(cx - r, cy - r, cx + r, cy + r, -30f, 168f, false, ringPaint)
            canvas.restore()
            // 逆时针细弧
            ringPaint.strokeWidth = 1.2f * density
            ringPaint.color = Color.argb(185, 167, 139, 250)
            canvas.save()
            canvas.rotate(-(t * 230f) % 360f, cx, cy)
            val r2 = s * 0.30f
            canvas.drawArc(cx - r2, cy - r2, cx + r2, cy + r2, 40f, 120f, false, ringPaint)
            canvas.restore()
            // 中心旋转菱形脉冲核心
            canvas.save()
            canvas.rotate((t * 200f) % 360f, cx, cy)
            val core = s * (0.15f + 0.025f * kotlin.math.sin(t * 6f).toFloat())
            fillPaint.color = color
            canvas.drawRect(cx - core, cy - core, cx + core, cy + core, fillPaint)
            fillPaint.color = Color.parseColor("#0A1222")
            canvas.drawRect(cx - core * 0.45f, cy - core * 0.45f, cx + core * 0.45f, cy + core * 0.45f, fillPaint)
            canvas.restore()
        }

        private fun drawPaused(canvas: Canvas, cx: Float, cy: Float, s: Float) {
            fillPaint.color = color
            val w = s * 0.10f
            val h = s * 0.34f
            canvas.drawRoundRect(cx - s * 0.15f, cy - h / 2f, cx - s * 0.15f + w, cy + h / 2f, w / 2f, w / 2f, fillPaint)
            canvas.drawRoundRect(cx + s * 0.05f, cy - h / 2f, cx + s * 0.05f + w, cy + h / 2f, w / 2f, w / 2f, fillPaint)
        }

        private fun drawError(canvas: Canvas, cx: Float, cy: Float, s: Float) {
            ringPaint.strokeWidth = 1.6f * density
            ringPaint.color = color
            canvas.drawCircle(cx, cy, s * 0.38f, ringPaint)
            fillPaint.color = color
            canvas.drawRoundRect(cx - s * 0.055f, cy - s * 0.24f, cx + s * 0.055f, cy + s * 0.04f, s * 0.055f, s * 0.055f, fillPaint)
            canvas.drawCircle(cx, cy + s * 0.20f, s * 0.06f, fillPaint)
        }

        private fun drawIdle(canvas: Canvas, cx: Float, cy: Float, s: Float) {
            ringPaint.strokeWidth = 1.2f * density
            ringPaint.color = Color.argb(170, Color.red(color), Color.green(color), Color.blue(color))
            canvas.drawCircle(cx, cy, s * 0.34f, ringPaint)
            fillPaint.color = color
            canvas.drawCircle(cx, cy, s * 0.13f, fillPaint)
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
                    val length = max(1f, kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat())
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