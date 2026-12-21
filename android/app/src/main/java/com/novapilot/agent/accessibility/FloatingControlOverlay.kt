package com.novapilot.agent.accessibility

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.novapilot.agent.core.TaskPhase
import com.novapilot.agent.core.TaskUiState
import kotlin.math.abs
import kotlin.math.min

/**
 * 通过 TYPE_ACCESSIBILITY_OVERLAY 显示在其它应用上方的悬浮胶囊（无需额外悬浮窗权限）。
 * - 可自由拖动，点「—」收起成小圆球，点圆球展开，避免遮挡游戏/应用按钮
 * - 任务期间窗口带 FLAG_KEEP_SCREEN_ON，防止息屏导致截屏与手势失败
 * - 支持暂停 / 继续（暂停时显示暂停原因）
 * - 等待确认时展开敏感操作摘要与「拒绝 / 允许一次」按钮
 */
class FloatingControlOverlay(
    private val context: Context,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onStop()
        fun onPauseOrResume()
        fun onApprove()
        fun onReject()
    }

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    private var root: FrameLayout? = null
    private var card: LinearLayout? = null
    private var ball: TextView? = null
    private var dot: View? = null
    private var titleText: TextView? = null
    private var statusText: TextView? = null
    private var pauseButton: TextView? = null
    private var stopButton: TextView? = null
    private var confirmGroup: LinearLayout? = null
    private var confirmSummary: TextView? = null
    private var confirmReason: TextView? = null
    private var denyButton: TextView? = null
    private var allowButton: TextView? = null
    private var pulse: ObjectAnimator? = null
    private var attached = false
    private var layoutParams: WindowManager.LayoutParams? = null
    private var collapsed = false
    private var lastState: TaskUiState? = null
    private var posX = -1
    private var posY = -1
    private var downRawX = 0f
    private var downRawY = 0f
    private var downX = 0
    private var downY = 0
    private var dragging = false
    private var dragMoved = false

    @SuppressLint("SetTextI18n")
    fun render(state: TaskUiState) {
        val pending = state.pendingConfirmation
        val shouldShow = when (state.phase) {
            TaskPhase.PREPARING, TaskPhase.THINKING, TaskPhase.ACTING, TaskPhase.PAUSED -> true
            TaskPhase.WAITING_CONFIRM -> pending != null
            TaskPhase.IDLE, TaskPhase.WAITING_USER, TaskPhase.DONE, TaskPhase.STOPPED, TaskPhase.ERROR -> false
        }
        if (!shouldShow) {
            hide()
            return
        }
        lastState = state
        if (!ensureAttached()) return
        val waitingConfirm = state.phase == TaskPhase.WAITING_CONFIRM && pending != null
        if (waitingConfirm && collapsed) setCollapsed(false)
        if (waitingConfirm && pending != null) {
            titleText?.text = "等待你确认"
            statusText?.text = "有敏感操作需要你允许"
            confirmGroup?.visibility = View.VISIBLE
            confirmSummary?.text = pending.actionSummary
            confirmReason?.text = pending.riskReason
            denyButton?.isEnabled = true
            allowButton?.isEnabled = true
            pauseButton?.visibility = View.GONE
            stopButton?.text = "停止"
            updateCardStyle(accent = COLOR_CORAL)
            setPulsing(false)
        } else {
            confirmGroup?.visibility = View.GONE
            val paused = state.phase == TaskPhase.PAUSED
            val stepPrefix = if (state.currentStep > 0) state.stepProgressText() else "准备中"
            val text = when {
                paused -> state.pauseReason?.takeIf { it.isNotBlank() }
                    ?: "任务已暂停，点「继续」接着执行。"
                state.statusText.isNotBlank() -> state.statusText.trim()
                state.phase == TaskPhase.PREPARING -> "正在读取屏幕，还没开始思考…"
                state.phase == TaskPhase.THINKING -> "大模型思考中…"
                else -> "正在执行操作…"
            }
            titleText?.text = if (paused) "任务已暂停" else "星控 Nova · $stepPrefix"
            statusText?.text = text
            stopButton?.text = "停止"
            pauseButton?.visibility = View.VISIBLE
            pauseButton?.text = if (paused) "▶ 继续" else "Ⅱ 暂停"
            stylePauseButton(paused)
            updateCardStyle(accent = if (paused) COLOR_AMBER else COLOR_CYAN)
            setPulsing(!paused)
        }
        updateBall(state)
    }

    fun hide() {
        pulse?.cancel()
        pulse = null
        val view = root
        if (attached && view != null) {
            runCatching { windowManager?.removeViewImmediate(view) }
            attached = false
        }
        root = null
        card = null
        ball = null
        lastState = null
        collapsed = false
        dragging = false
        dragMoved = false
    }

    private fun ensureAttached(): Boolean {
        if (attached && root != null) return true
        val wm = windowManager ?: return false
        val view = buildView()
        val params = buildLayoutParams()
        return try {
            wm.addView(view, params)
            root = view
            layoutParams = params
            attached = true
            applyCollapsedLayout()
            true
        } catch (_: Throwable) {
            root = null
            card = null
            ball = null
            attached = false
            false
        }
    }

    private fun buildLayoutParams(): WindowManager.LayoutParams {
        val statusBarHeight = statusBarHeightPx()
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (posX >= 0 && posY >= 0) {
                x = posX
                y = posY
            } else {
                x = (screenWidth() - expandedWidth() - dp(10)).coerceAtLeast(dp(4))
                y = statusBarHeight + dp(8)
            }
        }
    }

    private fun buildView(): FrameLayout {
        val wrapper = FrameLayout(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            clipChildren = false
            clipToPadding = false
        }

        val ballView = TextView(context).apply {
            text = "N"
            setTextColor(Color.parseColor("#081120"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                orientation = GradientDrawable.Orientation.TL_BR
                colors = intArrayOf(Color.parseColor("#5FE8FF"), Color.parseColor("#8B7CFF"))
            }
            elevation = dp(10).toFloat()
            isClickable = true
            isFocusable = true
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnClickListener { if (!dragMoved) setCollapsed(false) }
            setOnTouchListener(makeDragListener(isBall = true) { setCollapsed(false) })
        }
        wrapper.addView(ballView, FrameLayout.LayoutParams(dp(50), dp(50), Gravity.TOP or Gravity.START))

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(13), dp(10), dp(13), dp(10))
            background = cardBackground(COLOR_CYAN)
            elevation = dp(10).toFloat()
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            setOnTouchListener(makeDragListener(isBall = false, onClick = null))
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val dotView = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLOR_CYAN)
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        header.addView(dotView, LinearLayout.LayoutParams(dp(9), dp(9)).apply { marginEnd = dp(8) })

        val texts = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        val title = TextView(context).apply {
            setTextColor(Color.parseColor("#EAF2FF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        texts.addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val status = TextView(context).apply {
            setTextColor(Color.parseColor("#C8D5F2"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.12f)
            setPadding(0, dp(2), 0, 0)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        texts.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        header.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val collapse = TextView(context).apply {
            text = "—"
            contentDescription = "收起悬浮窗"
            setTextColor(Color.parseColor("#C6D4F4"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = rounded(Color.parseColor("#14FFFFFF"), 10f, 1f, Color.parseColor("#33FFFFFF"))
            isClickable = true
            isFocusable = true
            setPadding(dp(8), dp(3), dp(8), dp(3))
            setOnClickListener { setCollapsed(true) }
        }
        header.addView(collapse, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(8)
        })
        container.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        val pause = TextView(context).apply {
            text = "Ⅱ 暂停"
            setTextColor(Color.parseColor("#DDEBFF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = rounded(Color.parseColor("#1F8B7CFF"), 12f, 1f, Color.parseColor("#667C9DFF"))
            isClickable = true
            isFocusable = true
            setOnClickListener { callbacks.onPauseOrResume() }
        }
        actions.addView(pause, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(8)
        })
        val stop = TextView(context).apply {
            text = "停止"
            setTextColor(Color.parseColor("#FFE8F1FF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(13), dp(6), dp(13), dp(6))
            background = rounded(Color.parseColor("#33FF5C7A"), 12f, 1f, Color.parseColor("#80FF7AD9"))
            isClickable = true
            isFocusable = true
            setOnClickListener { callbacks.onStop() }
        }
        actions.addView(stop, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        container.addView(actions, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val confirm = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(8), 0, 0)
        }
        val summary = TextView(context).apply {
            setTextColor(Color.parseColor("#F4F8FF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        confirm.addView(summary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val reason = TextView(context).apply {
            setTextColor(Color.parseColor("#B7C4E2"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(4), 0, 0)
        }
        confirm.addView(reason, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        var allowRef: TextView? = null
        val deny = TextView(context).apply {
            text = "拒绝"
            setTextColor(Color.parseColor("#FFD9E4FF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, dp(7), 0, dp(7))
            background = rounded(Color.parseColor("#1FFFFFFF"), 12f, 1f, Color.parseColor("#55FFFFFF"))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                isEnabled = false
                allowRef?.isEnabled = false
                callbacks.onReject()
            }
        }
        buttons.addView(deny, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        val allow = TextView(context).apply {
            text = "允许一次"
            setTextColor(Color.parseColor("#081120"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, dp(7), 0, dp(7))
            background = GradientDrawable().apply {
                orientation = GradientDrawable.Orientation.LEFT_RIGHT
                colors = intArrayOf(Color.parseColor("#5FE8FF"), Color.parseColor("#8B7CFF"))
                cornerRadius = dp(12).toFloat()
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                isEnabled = false
                deny.isEnabled = false
                callbacks.onApprove()
            }
        }
        allowRef = allow
        buttons.addView(allow, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f))
        confirm.addView(buttons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        container.addView(confirm, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        wrapper.addView(
            container,
            FrameLayout.LayoutParams(expandedWidth(), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START)
        )

        card = container
        ball = ballView
        dot = dotView
        titleText = title
        statusText = status
        pauseButton = pause
        stopButton = stop
        confirmGroup = confirm
        confirmSummary = summary
        confirmReason = reason
        denyButton = deny
        allowButton = allow
        return wrapper
    }

    private fun updateCardStyle(accent: Int) {
        card?.background = cardBackground(accent)
        dot?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(accent)
        }
    }

    private fun cardBackground(accent: Int): GradientDrawable = GradientDrawable().apply {
        orientation = GradientDrawable.Orientation.TL_BR
        colors = intArrayOf(Color.parseColor("#F2131C31"), Color.parseColor("#F20A1020"))
        cornerRadius = dp(18).toFloat()
        setStroke(dp(1).coerceAtLeast(1), withAlpha(accent, 0x66))
    }

    private fun stylePauseButton(paused: Boolean) {
        val button = pauseButton ?: return
        if (paused) {
            button.setTextColor(Color.parseColor("#061220"))
            button.background = GradientDrawable().apply {
                orientation = GradientDrawable.Orientation.LEFT_RIGHT
                colors = intArrayOf(Color.parseColor("#5FE8FF"), Color.parseColor("#7FE7D0"))
                cornerRadius = dp(12).toFloat()
            }
        } else {
            button.setTextColor(Color.parseColor("#DDEBFF"))
            button.background = rounded(Color.parseColor("#1F8B7CFF"), 12f, 1f, Color.parseColor("#667C9DFF"))
        }
    }

    @SuppressLint("SetTextI18n")
    private fun updateBall(state: TaskUiState) {
        val circle = ball ?: return
        val waiting = state.phase == TaskPhase.WAITING_CONFIRM && state.pendingConfirmation != null
        val paused = state.phase == TaskPhase.PAUSED
        circle.text = when {
            waiting -> "!"
            paused -> "▶"
            else -> "N"
        }
        circle.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            orientation = GradientDrawable.Orientation.TL_BR
            when {
                waiting -> colors = intArrayOf(Color.parseColor("#FF8A9A"), Color.parseColor("#FF5C7A"))
                paused -> colors = intArrayOf(Color.parseColor("#FFD27A"), Color.parseColor("#FFB454"))
                else -> colors = intArrayOf(Color.parseColor("#5FE8FF"), Color.parseColor("#8B7CFF"))
            }
        }
        circle.visibility = if (collapsed) View.VISIBLE else View.GONE
        card?.visibility = if (collapsed) View.GONE else View.VISIBLE
    }

    private fun setCollapsed(value: Boolean) {
        if (collapsed == value) return
        collapsed = value
        applyCollapsedLayout()
        lastState?.let { updateBall(it) }
    }

    private fun applyCollapsedLayout() {
        val rootView = root ?: return
        val params = layoutParams ?: return
        card?.visibility = if (collapsed) View.GONE else View.VISIBLE
        ball?.visibility = if (collapsed) View.VISIBLE else View.GONE
        if (collapsed) {
            val ballSize = dp(50)
            if (posX < 0) {
                params.x = (screenWidth() - ballSize - dp(10)).coerceAtLeast(dp(4))
                params.y = statusBarHeightPx() + dp(8)
            } else {
                params.x = params.x.coerceIn(0, (screenWidth() - ballSize).coerceAtLeast(0))
                params.y = params.y.coerceIn(statusBarHeightPx(), (screenHeight() - ballSize - dp(24)).coerceAtLeast(0))
            }
        } else {
            val width = expandedWidth()
            params.x = params.x.coerceIn(0, (screenWidth() - width).coerceAtLeast(0))
            params.y = params.y.coerceIn(statusBarHeightPx(), (screenHeight() - dp(120)).coerceAtLeast(0))
        }
        posX = params.x
        posY = params.y
        runCatching { windowManager?.updateViewLayout(rootView, params) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makeDragListener(isBall: Boolean, onClick: (() -> Unit)?): View.OnTouchListener =
        View.OnTouchListener { view, event ->
            val params = layoutParams ?: return@OnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    downX = params.x
                    downY = params.y
                    dragging = true
                    dragMoved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging) return@OnTouchListener false
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (!dragMoved && abs(dx) + abs(dy) > dp(6)) dragMoved = true
                    if (dragMoved) {
                        val currentWidth = if (collapsed) dp(50) else expandedWidth()
                        val maxX = (screenWidth() - currentWidth).coerceAtLeast(0)
                        val maxY = (screenHeight() - dp(90)).coerceAtLeast(statusBarHeightPx())
                        params.x = (downX + dx).coerceIn(0, maxX)
                        params.y = (downY + dy).coerceIn(statusBarHeightPx(), maxY)
                        posX = params.x
                        posY = params.y
                        runCatching { windowManager?.updateViewLayout(root, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val wasMoved = dragMoved
                    dragging = false
                    if (!wasMoved && event.actionMasked == MotionEvent.ACTION_UP) {
                        if (isBall) onClick?.invoke() else view.performClick()
                    }
                    dragMoved = false
                    true
                }
                else -> false
            }
        }

    private fun setPulsing(on: Boolean) {
        val target = dot ?: return
        if (on) {
            if (pulse?.isStarted == true) return
            pulse = ObjectAnimator.ofFloat(target, View.ALPHA, 1f, 0.35f).apply {
                duration = 700L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                start()
            }
        } else {
            pulse?.cancel()
            pulse = null
            target.alpha = 1f
        }
    }

    private fun rounded(fill: Int, radiusDp: Float, strokeDp: Float = 0f, strokeColor: Int = Color.TRANSPARENT): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeDp > 0f) setStroke(dp(strokeDp).toInt().coerceAtLeast(1), strokeColor)
        }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or ((alpha and 0xFF) shl 24)

    private fun expandedWidth(): Int {
        val screen = screenWidth()
        return min(dp(318), (screen - dp(20)).coerceAtLeast(dp(220)))
    }

    private fun screenWidth(): Int = context.resources.displayMetrics.widthPixels
    private fun screenHeight(): Int = context.resources.displayMetrics.heightPixels

    private fun statusBarHeightPx(): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = windowManager
            if (wm != null) {
                val inset = runCatching {
                    wm.currentWindowMetrics.windowInsets
                        .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars())
                        .top
                }.getOrDefault(0)
                if (inset > 0) return inset
            }
        }
        return dp(28)
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        context.resources.displayMetrics
    ).toInt().coerceAtLeast(1)

    private fun dp(value: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value,
        context.resources.displayMetrics
    )

    companion object {
        private val COLOR_CYAN = Color.parseColor("#5FE8FF")
        private val COLOR_AMBER = Color.parseColor("#FFBE5C")
        private val COLOR_CORAL = Color.parseColor("#FF6B86")
    }
}