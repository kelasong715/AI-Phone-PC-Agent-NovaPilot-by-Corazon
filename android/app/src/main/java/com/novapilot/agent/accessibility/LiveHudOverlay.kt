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
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextPaint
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
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 实时互动悬浮层（v1.8.9 星空质感星轨球 + 常驻阶段文字 + 就地控制面板）：
 * 1) 左上角一颗 72dp 透明悬浮星轨球，下方紧贴一块 226×46dp 的半透明两行文字牌，实时显示当前阶段与细节：
 *    - 倾听（接收语音）：整颗星轨球做呼吸式放大/缩小，同时星轨以 12s～20s 慢周期轻轻转动；文字「正在听你说… / 听到：…」；
 *    - 准备（已收到、读屏/拼提示词，还没请求大模型）：保持呼吸 + 星轨慢转；文字「准备中（还没开始思考）」；
 *    - 播报：偏紫、呼吸略快，星轨同样慢转；文字「正在播报… / 直接说「停」或新指令即可打断」；
 *    - 思考/干活（连接、思考、执行）：三条星轨以 2s / 3s / 4s 周期相反方向快速旋转；文字「大模型思考中…」或「执行动作中…」；
 *    - 暂停：灰蓝静止；出错/待确认：红橙或琥珀色脉冲；
 *    - 单指拖动可移动位置（文字牌跟随）；单击星轨球就地展开一个小巧的「暂停/继续 · 停止」面板，不再直接跳回 App。
 * 2) 全屏透明标注层（不拦截触摸）：绘制 AI 通过 annotate 动作发来的圆圈/方框/箭头/标点及文字。
 * 使用 TYPE_ACCESSIBILITY_OVERLAY，无需普通悬浮窗权限。
 */
@SuppressLint("ClickableViewAccessibility")
private const val STAR_ORB_RADIUS_RATIO = 0.155f

class LiveHudOverlay(
    private val service: AccessibilityService,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onTogglePause()
        fun onStopLive()
    }

    private val wm: WindowManager = service.getSystemService(WindowManager::class.java)
    private val density = service.resources.displayMetrics.density
    private val mainHandler = Handler(Looper.getMainLooper())

    private val starOrb = StarOrbHudView(service)
    private val stageLabel = StageLabelView(service)
    private val controlPanel = OrbControlPanelView(service)
    private val annotationCanvas = AnnotationCanvasView(service)

    private val orbSize = dp(72)
    private val labelWidth = dp(226)
    private val labelHeight = dp(46)
    private val panelWidth = dp(108)
    private val panelHeight = dp(88)

    private val hudParams = WindowManager.LayoutParams().apply {
        type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        format = PixelFormat.TRANSLUCENT
        flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        gravity = Gravity.TOP or Gravity.START
        width = orbSize
        height = orbSize
        x = dp(4)
        y = dp(30)
    }

    private val labelParams = WindowManager.LayoutParams().apply {
        type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        format = PixelFormat.TRANSLUCENT
        flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        gravity = Gravity.TOP or Gravity.START
        width = labelWidth
        height = labelHeight
        x = dp(4)
        y = dp(104)
    }

    private val panelParams = WindowManager.LayoutParams().apply {
        type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        format = PixelFormat.TRANSLUCENT
        flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        gravity = Gravity.TOP or Gravity.START
        width = panelWidth
        height = panelHeight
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
    private var labelAdded = false
    private var annotationAdded = false
    private var panelAdded = false
    private var panelPaused = false

    private val hidePanelTask = Runnable { hidePanel() }

    fun render(state: LiveUiState) {
        if (!state.active) {
            hideHud()
            if (state.annotations.isEmpty()) hideAnnotations() else annotationCanvas.setAnnotations(emptyList())
            return
        }
        showHud()
        val mode = resolveMode(state)
        starOrb.setOrbMode(mode)
        stageLabel.update(
            title = state.stageLabelTitle,
            detail = state.stageLabelDetail,
            accent = stageAccent(state, mode)
        )
        layoutStageLabel()
        val nowPaused = state.paused || state.phase == LivePhase.PAUSED
        if (panelPaused != nowPaused) {
            panelPaused = nowPaused
            controlPanel.setPaused(nowPaused)
        }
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
        // LISTENING=正在接收语音，PREPARING=已收到消息/正在读屏但大模型还没开始思考：都保持呼吸；
        // 只有真正进入 THINKING/ACTING 才切到快速旋转的 WORKING。
        state.phase == LivePhase.LISTENING || state.phase == LivePhase.PREPARING || state.phase == LivePhase.IDLE -> OrbMode.LISTENING
        else -> OrbMode.WORKING
    }

    private fun stageAccent(state: LiveUiState, mode: OrbMode): Int = when {
        state.pendingConfirmation != null -> 0xFFFFC66D.toInt()
        state.paused || state.phase == LivePhase.PAUSED -> 0xFF9FB0C8.toInt()
        state.phase == LivePhase.ERROR -> 0xFFFF8A9A.toInt()
        state.phase == LivePhase.THINKING || state.phase == LivePhase.ACTING || state.phase == LivePhase.CONNECTING -> 0xFFFFD27F.toInt()
        state.phase == LivePhase.PREPARING -> 0xFF8FE9FF.toInt()
        mode == OrbMode.SPEAKING -> 0xFFC6A8FF.toInt()
        else -> 0xFF8FE9FF.toInt()
    }

    private fun showHud() {
        if (hudAdded) return
        // 每次开始实时互动都回到左上角；用户拖动后只在本次会话内记住位置。
        hudParams.x = dp(4)
        hudParams.y = dp(30)
        runCatching {
            wm.addView(starOrb, hudParams)
            hudAdded = true
        }.onFailure { hudAdded = false }
        showStageLabel()
    }

    private fun showStageLabel() {
        if (!hudAdded || labelAdded) return
        layoutStageLabelParams()
        runCatching {
            wm.addView(stageLabel, labelParams)
            labelAdded = true
        }.onFailure { labelAdded = false }
    }

    /** 阶段文字紧贴星轨球：优先放在球下方；球拖到屏幕底部时改放球上方，避免被屏幕边缘裁掉。 */
    private fun layoutStageLabel() {
        if (!hudAdded || !labelAdded) return
        layoutStageLabelParams()
        runCatching { wm.updateViewLayout(stageLabel, labelParams) }
    }

    private fun layoutStageLabelParams() {
        val metrics = service.resources.displayMetrics
        val screenW = metrics.widthPixels
        val screenH = metrics.heightPixels
        val edge = dp(4)
        val gap = dp(2)
        val maxX = (screenW - labelWidth - edge).coerceAtLeast(edge)
        labelParams.x = (hudParams.x + orbSize / 2 - labelWidth / 2).coerceIn(edge, maxX)
        val below = hudParams.y + orbSize + gap
        labelParams.y = if (below + labelHeight <= screenH - edge) {
            below
        } else {
            (hudParams.y - labelHeight - gap).coerceAtLeast(edge)
        }
    }

    private fun hideHud() {
        hidePanel()
        if (labelAdded) {
            runCatching { wm.removeView(stageLabel) }
            labelAdded = false
        }
        if (!hudAdded) return
        runCatching { wm.removeView(starOrb) }
        hudAdded = false
        starOrb.setOrbMode(OrbMode.IDLE)
    }

    private fun togglePanel() {
        if (panelAdded) hidePanel() else showPanel()
    }

    private fun showPanel() {
        if (!hudAdded) return
        controlPanel.setPaused(panelPaused)
        val metrics = service.resources.displayMetrics
        val screenW = metrics.widthPixels
        val screenH = metrics.heightPixels
        val gap = dp(6)
        val rightX = hudParams.x + orbSize + gap
        val leftX = hudParams.x - panelWidth - gap
        panelParams.x = if (rightX + panelWidth <= screenW - gap) {
            rightX
        } else {
            leftX.coerceAtLeast(gap)
        }
        panelParams.y = hudParams.y.coerceIn(gap, (screenH - panelHeight - gap).coerceAtLeast(gap))
        if (!panelAdded) {
            runCatching {
                wm.addView(controlPanel, panelParams)
                panelAdded = true
            }.onFailure { panelAdded = false }
        } else {
            runCatching { wm.updateViewLayout(controlPanel, panelParams) }
        }
        mainHandler.removeCallbacks(hidePanelTask)
        mainHandler.postDelayed(hidePanelTask, if (panelPaused) 14000L else 8000L)
    }

    private fun hidePanel() {
        mainHandler.removeCallbacks(hidePanelTask)
        if (!panelAdded) return
        runCatching { wm.removeView(controlPanel) }
        panelAdded = false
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
        val glyph: Int,
        val accent: Int,
        val accentAlpha: Int
    )

    private fun orbPalette(mode: OrbMode): OrbPalette = when (mode) {
        OrbMode.LISTENING -> OrbPalette(
            light = 0xFFF4FEFF.toInt(), mid = 0xFF4FD6FF.toInt(), deep = 0xFF1436A6.toInt(),
            rim = 0xFFE8FDFF.toInt(), glow = 0xFF3CD6FF.toInt(), glowAlpha = 128,
            ring = 0xFF9CEEFF.toInt(), ringAlpha = 215, satellite = 0xFFFFFFFF.toInt(),
            glyph = 0xFF061A45.toInt(), accent = 0xFF8C7DFF.toInt(), accentAlpha = 70
        )
        OrbMode.SPEAKING -> OrbPalette(
            light = 0xFFFBF2FF.toInt(), mid = 0xFFB493FF.toInt(), deep = 0xFF4322B8.toInt(),
            rim = 0xFFF7ECFF.toInt(), glow = 0xFFB48CFF.toInt(), glowAlpha = 130,
            ring = 0xFFD5BFFF.toInt(), ringAlpha = 215, satellite = 0xFFFFF6FF.toInt(),
            glyph = 0xFF1A0A50.toInt(), accent = 0xFFFF9AD8.toInt(), accentAlpha = 68
        )
        OrbMode.WORKING -> OrbPalette(
            light = 0xFFF4FFFF.toInt(), mid = 0xFF5AE8FF.toInt(), deep = 0xFF1C34C4.toInt(),
            rim = 0xFFE0FDFF.toInt(), glow = 0xFF4BE6FF.toInt(), glowAlpha = 140,
            ring = 0xFF8EF1FF.toInt(), ringAlpha = 230, satellite = 0xFFFFFFFF.toInt(),
            glyph = 0xFF051746.toInt(), accent = 0xFF7C7BFF.toInt(), accentAlpha = 85
        )
        OrbMode.IDLE -> OrbPalette(
            light = 0xFFEFFAFF.toInt(), mid = 0xFF7CD5FF.toInt(), deep = 0xFF3558D0.toInt(),
            rim = 0xFFE8F8FF.toInt(), glow = 0xFF6FD8FF.toInt(), glowAlpha = 82,
            ring = 0xFFA6E2FF.toInt(), ringAlpha = 150, satellite = 0xFFF4FBFF.toInt(),
            glyph = 0xFF0C1D48.toInt(), accent = 0xFF8A9CFF.toInt(), accentAlpha = 42
        )
        OrbMode.PAUSED -> OrbPalette(
            light = 0xFFF2F6FB.toInt(), mid = 0xFFB6C5D9.toInt(), deep = 0xFF5F718C.toInt(),
            rim = 0xFFE6EEF8.toInt(), glow = 0xFF9FB2CC.toInt(), glowAlpha = 48,
            ring = 0xFFB9C7DA.toInt(), ringAlpha = 115, satellite = 0xFFEAF0F8.toInt(),
            glyph = 0xFF1B2A42.toInt(), accent = 0xFF94A6C0.toInt(), accentAlpha = 28
        )
        OrbMode.ERROR -> OrbPalette(
            light = 0xFFFFE9EB.toInt(), mid = 0xFFFF8E9C.toInt(), deep = 0xFFC63252.toInt(),
            rim = 0xFFFFEFF0.toInt(), glow = 0xFFFF6F80.toInt(), glowAlpha = 118,
            ring = 0xFFFFA0AC.toInt(), ringAlpha = 190, satellite = 0xFFFFF2F3.toInt(),
            glyph = 0xFFFFFFFF.toInt(), accent = 0xFFFFB36B.toInt(), accentAlpha = 55
        )
        OrbMode.CONFIRM -> OrbPalette(
            light = 0xFFFFF8E3.toInt(), mid = 0xFFFFCB66.toInt(), deep = 0xFFD58513.toInt(),
            rim = 0xFFFFF9EC.toInt(), glow = 0xFFFFBE4F.toInt(), glowAlpha = 118,
            ring = 0xFFFFD98F.toInt(), ringAlpha = 200, satellite = 0xFFFFFCF3.toInt(),
            glyph = 0xFF4A2A00.toInt(), accent = 0xFFFF9E5E.toInt(), accentAlpha = 55
        )
    }

    /**
     * 悬浮星轨球（72dp 透明窗口内自绘，无背景框、无文字、无按钮）：
     * - 中心是一颗高亮星体（多层径向渐变球体 + 白色星芒 + 柔光日冕）；
     * - 外圈三条不同倾角的椭圆星轨，带彗尾式渐变亮弧、轨道星尘和卫星光点，前弧压在星体前方形成立体感；
     * - 倾听/播报：整颗球呼吸放大缩小，同时星轨慢速旋转；思考/干活：三条星轨快速相对旋转；
     * - 暂停/出错/待确认：灰蓝静止、红橙/琥珀脉冲，并在星体中心显示暂停条或感叹号。
     */
    private inner class StarOrbHudView(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val ringBasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val ringArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val rayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val oval = RectF()
        private val rayPath = Path()
        private val coreRect = RectF()
        private val ringMajor = floatArrayOf(0.415f, 0.355f, 0.292f)
        private val ringMinor = floatArrayOf(0.142f, 0.112f, 0.090f)
        private val ringBaseTilt = floatArrayOf(-26f, 43f, 82f)
        private val ringSpins = FloatArray(3)
        private val ringAngles = FloatArray(3)

        private var mode = OrbMode.IDLE
        private var animating = false
        private var palette = orbPalette(OrbMode.IDLE)
        private val coreShaders = HashMap<OrbMode, Shader>()
        private val haloShaders = HashMap<OrbMode, Shader>()
        private val coronaShaders = HashMap<OrbMode, Shader>()
        private val ringArcShaders = HashMap<OrbMode, Array<Shader>>()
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
                        hidePanel()
                    }
                    if (dragging) {
                        val metrics = service.resources.displayMetrics
                        val maxX = (metrics.widthPixels - orbSize).coerceAtLeast(0)
                        val maxY = (metrics.heightPixels - orbSize).coerceAtLeast(0)
                        hudParams.x = (startX + dx.toInt()).coerceIn(0, maxX)
                        hudParams.y = (startY + dy.toInt()).coerceIn(0, maxY)
                        if (hudAdded) runCatching { wm.updateViewLayout(this@StarOrbHudView, hudParams) }
                        layoutStageLabel()
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragging) {
                        val quick = SystemClock.uptimeMillis() - downAt < 420L
                        if (quick) performClick() else togglePanel()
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
            togglePanel()
            return true
        }

        fun setOrbMode(newMode: OrbMode) {
            if (mode == newMode) return
            mode = newMode
            palette = orbPalette(newMode)
            animating = newMode != OrbMode.IDLE && newMode != OrbMode.PAUSED
            contentDescription = when (newMode) {
                OrbMode.LISTENING -> "星控悬浮星轨球：正在接收语音或准备中（还没开始思考），点击展开暂停与停止"
                OrbMode.SPEAKING -> "星控悬浮星轨球：正在播报，点击展开暂停与停止"
                OrbMode.WORKING -> "星控悬浮星轨球：正在思考，点击展开暂停与停止"
                OrbMode.PAUSED -> "星控悬浮星轨球：已暂停，点击展开继续与停止"
                OrbMode.ERROR -> "星控悬浮星轨球：出错，点击展开暂停与停止"
                OrbMode.CONFIRM -> "星控悬浮星轨球：等待确认，点击展开暂停与停止"
                OrbMode.IDLE -> "星控悬浮星轨球"
            }
            invalidate()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            sizedW = w
            sizedH = h
            coreShaders.clear()
            haloShaders.clear()
            coronaShaders.clear()
            ringArcShaders.clear()
            val cx = w / 2f
            val cy = h / 2f
            val s = min(w, h).toFloat()
            val orbR = s * STAR_ORB_RADIUS_RATIO
            val satCycle = (SAT_LOCAL_ANGLE / (2.0 * PI)).toFloat()
            for (m in OrbMode.values()) {
                val p = orbPalette(m)
                coreShaders[m] = RadialGradient(
                    cx - orbR * 0.32f,
                    cy - orbR * 0.36f,
                    orbR * 1.85f,
                    intArrayOf(
                        0xFFFFFFFF.toInt(),
                        p.light,
                        p.mid,
                        p.deep,
                        darken(p.deep, 0.55f)
                    ),
                    floatArrayOf(0f, 0.22f, 0.48f, 0.78f, 1f),
                    Shader.TileMode.CLAMP
                )
                haloShaders[m] = RadialGradient(
                    cx, cy, s * 0.48f,
                    intArrayOf(
                        withAlpha(p.glow, p.glowAlpha),
                        withAlpha(p.glow, (p.glowAlpha * 0.42f).toInt()),
                        withAlpha(p.accent, (p.accentAlpha * 0.5f).toInt()),
                        withAlpha(p.glow, 0)
                    ),
                    floatArrayOf(0f, 0.28f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
                coronaShaders[m] = RadialGradient(
                    cx, cy, s * 0.215f,
                    intArrayOf(
                        withAlpha(p.light, 235),
                        withAlpha(p.mid, 150),
                        withAlpha(p.glow, 46),
                        withAlpha(p.glow, 0)
                    ),
                    floatArrayOf(0f, 0.24f, 0.58f, 1f),
                    Shader.TileMode.CLAMP
                )
                ringArcShaders[m] = Array(3) { index ->
                    val base = p.ring and 0x00FFFFFF
                    val alpha = p.ringAlpha.coerceIn(0, 255)
                    val sat = p.satellite
                    val colors = intArrayOf(
                        base or (0 shl 24),
                        base or (((alpha * 0.20f).toInt().coerceIn(0, 255)) shl 24),
                        base or (((alpha * 0.68f).toInt().coerceIn(0, 255)) shl 24),
                        sat or (255 shl 24),
                        base or ((alpha.coerceIn(0, 255)) shl 24),
                        base or (((alpha * 0.42f).toInt().coerceIn(0, 255)) shl 24),
                        base or (0 shl 24),
                        base or (0 shl 24)
                    )
                    val peak = satCycle + index * 0.02f
                    val positions = floatArrayOf(
                        (peak - 0.16f + 1f) % 1f,
                        (peak - 0.085f + 1f) % 1f,
                        (peak - 0.035f + 1f) % 1f,
                        peak,
                        (peak + 0.045f) % 1f,
                        (peak + 0.11f) % 1f,
                        (peak + 0.22f) % 1f,
                        (peak + 0.36f) % 1f
                    )
                    // SweepGradient 要求位置递增，这里按从小到大重排颜色，保证分布连续
                    val order = positions.indices.sortedBy { positions[it] }
                    val sortedPos = FloatArray(order.size) { positions[order[it]] }
                    val sortedCol = IntArray(order.size) { colors[order[it]] }
                    SweepGradient(cx, cy, sortedCol, sortedPos)
                }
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
            val breath = ((sin(now.toDouble() / periodMs * PI * 2.0) + 1.0) / 2.0).toFloat()
            val motionScale = LiveOrbMotion.scaleFor(effectiveMode, breath, speaking)
            // 悬浮球很小，把呼吸幅度放大 1.75 倍让“放大/缩小”一眼可见；思考时只保留极轻呼吸，主要靠星轨旋转表达。
            val gain = when (mode) {
                OrbMode.LISTENING -> 1.75f
                OrbMode.SPEAKING -> 1.7f
                OrbMode.WORKING -> 1.2f
                OrbMode.CONFIRM -> 1.35f
                OrbMode.ERROR -> 1.2f
                else -> 1.0f
            }
            val scale = 1f + (motionScale - 1f) * gain
            val glowPulse = when (mode) {
                OrbMode.WORKING -> 0.86f + 0.14f * sin(now / 420.0).toFloat()
                OrbMode.CONFIRM, OrbMode.ERROR -> 0.78f + 0.22f * breath
                OrbMode.LISTENING, OrbMode.SPEAKING -> 0.78f + 0.22f * breath
                else -> 0.78f
            }

            canvas.save()
            canvas.scale(scale, scale, cx, cy)

            // 1) 最外层星云柔光 + 固定星尘（会随呼吸一起轻微明暗）
            glowPaint.shader = haloShaders[mode]
            canvas.drawCircle(cx, cy, s * 0.48f, glowPaint)
            glowPaint.shader = null
            drawBackdropStars(canvas, cx, cy, s, now, breath)

            // 2) 三条星轨参数（数组复用，避免 onDraw 中分配）
            for (index in 0 until 3) {
                ringSpins[index] = LiveOrbMotion.ringRotationDegrees(visualMode, now, index, speaking)
                ringAngles[index] = ringBaseTilt[index] + ringSpins[index]
            }

            // 2a) 后半圈 + 完整细轨（位于中心星体之后）
            for (index in 0 until 3) {
                drawOrbitRing(canvas, cx, cy, s, index, ringAngles[index], ringMajor[index], ringMinor[index], frontPass = false, breath = breath)
            }

            // 3) 中心星体：日冕 + 星芒 + 高光球体 + 细亮边
            drawCentralStar(canvas, cx, cy, s, breath, now, glowPulse)

            // 4) 前半圈亮弧与卫星压到星体前方，形成“星轨环绕星球”的立体层次
            for (index in 0 until 3) {
                drawOrbitRing(canvas, cx, cy, s, index, ringAngles[index], ringMajor[index], ringMinor[index], frontPass = true, breath = breath)
            }

            // 5) 中心符号：暂停 / 出错 / 待确认
            val orbR = s * STAR_ORB_RADIUS_RATIO
            when (mode) {
                OrbMode.PAUSED -> drawPause(canvas, cx, cy, orbR)
                OrbMode.ERROR, OrbMode.CONFIRM -> drawExclamation(canvas, cx, cy, orbR)
                else -> Unit
            }

            canvas.restore()
            if (animating) postInvalidateOnAnimation()
        }

        private fun drawBackdropStars(canvas: Canvas, cx: Float, cy: Float, s: Float, now: Long, breath: Float) {
            // 预置星尘位置（相对圆心，单位 s），带相位闪烁，营造深空质感
            for (i in STAR_FIELD.indices step 4) {
                val dx = STAR_FIELD[i]
                val dy = STAR_FIELD[i + 1]
                val size = STAR_FIELD[i + 2]
                val phase = STAR_FIELD[i + 3]
                val twinkle = 0.45f + 0.55f * ((sin(now / 540.0 + phase) + 1.0) / 2.0).toFloat()
                dotPaint.color = withAlpha(0xFFFFFFFF.toInt(), (150f * twinkle).toInt().coerceIn(0, 255))
                canvas.drawCircle(cx + dx * s, cy + dy * s, max(0.55f * density, s * size), dotPaint)
            }
            // 一条极淡的星云尘埃带，增加星空层次
            dotPaint.color = withAlpha(palette.accent, (palette.accentAlpha * (0.5f + 0.5f * breath)).toInt().coerceIn(0, 255))
            canvas.drawCircle(cx + s * 0.03f, cy - s * 0.02f, s * 0.27f, dotPaint)
        }

        private fun drawOrbitRing(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            s: Float,
            index: Int,
            angle: Float,
            major: Float,
            minor: Float,
            frontPass: Boolean,
            breath: Float
        ) {
            val a = s * major
            val b = s * minor
            val ringAlpha = when (mode) {
                OrbMode.WORKING -> palette.ringAlpha
                OrbMode.LISTENING, OrbMode.SPEAKING -> (palette.ringAlpha * (0.78f + 0.22f * breath)).toInt()
                OrbMode.IDLE -> (palette.ringAlpha * 0.8f).toInt()
                else -> palette.ringAlpha
            }.coerceIn(0, 255)
            canvas.save()
            canvas.rotate(angle, cx, cy)
            oval.set(cx - a, cy - b, cx + a, cy + b)
            if (!frontPass) {
                // 细轨底环（带一点渐变高光，避免 2D 贴图感）
                ringBasePaint.color = withAlpha(palette.ring, (ringAlpha * 0.34f).toInt().coerceIn(0, 255))
                ringBasePaint.strokeWidth = max(0.9f * density, s * (if (index == 0) 0.015f else 0.012f))
                canvas.drawOval(oval, ringBasePaint)
                // 后半圈压暗，前面的亮弧在 frontPass 再画
                ringArcPaint.shader = ringArcShaders[mode]?.getOrNull(index)
                ringArcPaint.strokeWidth = max(1.5f * density, s * (if (index == 0) 0.026f else 0.020f))
                ringArcPaint.alpha = (ringAlpha * 0.92f).toInt().coerceIn(0, 255)
                // 先画整圈但降低透明度，让背面弧只留下淡淡的环绕感
                ringArcPaint.alpha = (ringAlpha * 0.40f).toInt().coerceIn(0, 255)
                canvas.drawOval(oval, ringArcPaint)
                ringArcPaint.alpha = 255
                ringArcPaint.shader = null
                // 轨道星尘：沿椭圆分布的小光点
                drawOrbitDust(canvas, cx, cy, a, b, index, ringAlpha, frontPass = false, breath = breath)
            } else {
                // 前弧：只画椭圆下半部分（在本地坐标里 y>=cy 为靠近观察者的一侧）
                canvas.save()
                canvas.clipRect(cx - a * 1.08f, cy - b * 0.02f, cx + a * 1.08f, cy + b * 1.15f)
                ringArcPaint.shader = ringArcShaders[mode]?.getOrNull(index)
                ringArcPaint.strokeWidth = max(1.6f * density, s * (if (index == 0) 0.027f else 0.021f))
                ringArcPaint.alpha = ringAlpha
                canvas.drawOval(oval, ringArcPaint)
                ringArcPaint.shader = null
                ringArcPaint.alpha = 255
                // 前弧内侧一条细亮线，像星轨上的高光
                ringBasePaint.color = withAlpha(palette.satellite, (ringAlpha * 0.35f).toInt().coerceIn(0, 255))
                ringBasePaint.strokeWidth = max(0.7f * density, s * 0.009f)
                oval.set(cx - a * 0.985f, cy - b * 0.94f, cx + a * 0.985f, cy + b * 0.94f)
                canvas.drawOval(oval, ringBasePaint)
                oval.set(cx - a, cy - b, cx + a, cy + b)
                canvas.restore()
                // 卫星主光点 + 拖尾（位于前弧最亮处）
                drawSatellite(canvas, cx, cy, s, a, b, index, breath)
                drawOrbitDust(canvas, cx, cy, a, b, index, ringAlpha, frontPass = true, breath = breath)
            }
            canvas.restore()
        }

        private fun drawOrbitDust(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            a: Float,
            b: Float,
            ringIndex: Int,
            ringAlpha: Int,
            frontPass: Boolean,
            breath: Float
        ) {
            val count = 9
            for (k in 0 until count) {
                val t = (k * 2.39996f + ringIndex * 1.17f) % (2.0 * PI.toFloat())
                val front = sin(t) >= 0f
                if (front != frontPass) continue
                val px = cx + a * cos(t.toDouble()).toFloat()
                val py = cy + b * sin(t.toDouble()).toFloat()
                val twinkle = 0.4f + 0.6f * ((sin(t * 7.3 + ringIndex) + 1.0) / 2.0).toFloat()
                val alpha = (ringAlpha * 0.35f * twinkle * (if (front) 1f else 0.6f)).toInt().coerceIn(0, 255)
                dotPaint.color = withAlpha(palette.ring, alpha)
                canvas.drawCircle(px, py, max(0.45f * density, a * (if (k % 3 == 0) 0.011f else 0.007f)), dotPaint)
            }
        }

        private fun drawSatellite(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            s: Float,
            a: Float,
            b: Float,
            ringIndex: Int,
            breath: Float
        ) {
            val baseAngle = SAT_LOCAL_ANGLE + ringIndex * 0.34f
            val dotR = s * (if (ringIndex == 0) 0.032f else if (ringIndex == 1) 0.026f else 0.021f)
            // 拖尾：沿轨道逆向放 4 个逐渐变小变淡的光点
            for (k in 3 downTo 1) {
                val t = baseAngle - k * 0.13f
                val px = cx + a * cos(t.toDouble()).toFloat()
                val py = cy + b * sin(t.toDouble()).toFloat()
                dotPaint.color = withAlpha(palette.satellite, (190 - k * 42).coerceIn(0, 255))
                canvas.drawCircle(px, py, dotR * (0.46f - k * 0.075f).coerceAtLeast(0.18f), dotPaint)
            }
            val sx = cx + a * cos(baseAngle.toDouble()).toFloat()
            val sy = cy + b * sin(baseAngle.toDouble()).toFloat()
            val satPulse = when (mode) {
                OrbMode.PAUSED -> 0.55f
                OrbMode.LISTENING, OrbMode.SPEAKING -> 0.78f + 0.22f * breath
                else -> 1f
            }
            // 星点柔光
            dotPaint.color = withAlpha(palette.glow, (105 * satPulse).toInt().coerceIn(0, 255))
            canvas.drawCircle(sx, sy, dotR * 2.5f, dotPaint)
            dotPaint.color = withAlpha(palette.ring, (140 * satPulse).toInt().coerceIn(0, 255))
            canvas.drawCircle(sx, sy, dotR * 1.55f, dotPaint)
            // 星点亮核 + 微十字星芒
            dotPaint.color = withAlpha(palette.satellite, (255 * satPulse).toInt().coerceIn(0, 255))
            canvas.drawCircle(sx, sy, dotR, dotPaint)
            rayPaint.color = withAlpha(palette.satellite, (165 * satPulse).toInt().coerceIn(0, 255))
            rayPaint.strokeWidth = max(0.7f * density, dotR * 0.24f)
            val flare = dotR * 2.2f
            canvas.drawLine(sx - flare, sy, sx + flare, sy, rayPaint)
            canvas.drawLine(sx, sy - flare * 0.8f, sx, sy + flare * 0.8f, rayPaint)
        }

        private fun drawCentralStar(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            s: Float,
            breath: Float,
            now: Long,
            glowPulse: Float
        ) {
            val orbR = s * STAR_ORB_RADIUS_RATIO
            // 1) 暖色/冷色日冕光晕
            glowPaint.shader = coronaShaders[mode]
            glowPaint.alpha = (glowPulse * 255).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, s * 0.215f, glowPaint)
            glowPaint.shader = null
            glowPaint.alpha = 255

            // 2) 星芒：四长 + 四短的十字星辉，缓慢呼吸闪烁
            val twinkle = 0.88f + 0.12f * sin(now / 680.0).toFloat()
            val longRay = s * 0.218f * twinkle * (0.94f + 0.08f * breath)
            val shortRay = s * 0.118f * twinkle
            // 先画一层柔光宽线，再压一层细亮线
            rayPaint.color = withAlpha(palette.glow, 58)
            rayPaint.strokeWidth = 4.2f * density
            drawStarRays(canvas, cx, cy, longRay, shortRay, rayPaint)
            rayPaint.color = withAlpha(palette.light, 232)
            rayPaint.strokeWidth = max(0.85f * density, s * 0.014f)
            drawStarRays(canvas, cx, cy, longRay, shortRay, rayPaint)

            // 3) 星体球（多层径向渐变：白热核心 → 青蓝/紫 → 深海蓝暗部）
            corePaint.shader = coreShaders[mode]
            corePaint.alpha = 255
            canvas.drawCircle(cx, cy, orbR, corePaint)
            corePaint.shader = null

            // 4) 亮边（下半弧略亮）+ 高光点
            coreRect.set(cx - orbR, cy - orbR, cx + orbR, cy + orbR)
            rayPaint.color = withAlpha(palette.rim, 175)
            rayPaint.strokeWidth = max(0.9f * density, orbR * 0.085f)
            canvas.drawCircle(cx, cy, orbR - rayPaint.strokeWidth * 0.25f, rayPaint)
            rayPaint.color = withAlpha(palette.light, 238)
            rayPaint.strokeWidth = max(0.85f * density, orbR * 0.075f)
            canvas.drawArc(coreRect, -155f, 118f, false, rayPaint)
            // 镜面高光
            dotPaint.color = 0xF2FFFFFF.toInt()
            canvas.drawCircle(cx - orbR * 0.32f, cy - orbR * 0.37f, orbR * 0.18f, dotPaint)
            dotPaint.color = withAlpha(0xFFFFFFFF.toInt(), 135)
            canvas.drawCircle(cx - orbR * 0.06f, cy - orbR * 0.57f, orbR * 0.075f, dotPaint)
            // 球体内部的一圈极淡环，像星核纹理
            ringBasePaint.color = withAlpha(palette.satellite, 44)
            ringBasePaint.strokeWidth = max(0.6f * density, orbR * 0.055f)
            canvas.drawCircle(cx + orbR * 0.04f, cy + orbR * 0.06f, orbR * 0.58f, ringBasePaint)
        }

        private fun drawStarRays(canvas: Canvas, cx: Float, cy: Float, longRay: Float, shortRay: Float, paint: Paint) {
            // 横竖四条长芒
            canvas.drawLine(cx - longRay, cy, cx + longRay, cy, paint)
            canvas.drawLine(cx, cy - longRay, cx, cy + longRay, paint)
            // 四条对角短芒
            val d = shortRay * 0.7071f
            canvas.drawLine(cx - d, cy - d, cx + d, cy + d, paint)
            canvas.drawLine(cx - d, cy + d, cx + d, cy - d, paint)
        }

        private fun drawPause(canvas: Canvas, cx: Float, cy: Float, r: Float) {
            glyphPaint.color = palette.glyph
            glyphPaint.alpha = 235
            val barW = r * 0.22f
            val barH = r * 0.68f
            val offset = r * 0.26f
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
            glyphPaint.alpha = 235
            val barW = r * 0.23f
            canvas.drawRoundRect(
                cx - barW / 2f, cy - r * 0.46f, cx + barW / 2f, cy + r * 0.12f,
                barW / 2f, barW / 2f, glyphPaint
            )
            canvas.drawCircle(cx, cy + r * 0.36f, r * 0.14f, glyphPaint)
        }
    }

    /**
     * v1.8.9 贴在星轨球下方的两行阶段文字（226×46dp、不拦截触摸）：
     * 第一行是当前阶段（正在听 / 准备中（还没开始思考）/ 大模型思考中 / 执行动作中 / 正在播报 / 已暂停 / 等你确认 / 出错了），
     * 第二行是这一阶段的细节（听到的半句、当前动作、错误原因、如何打断等），让用户随时知道它到底在做什么。
     */
    private inner class StageLabelView(context: Context) : View(context) {
        private val densityPx = resources.displayMetrics.density
        private val scaledDensity = resources.displayMetrics.scaledDensity
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 0.8f * densityPx
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF4F8FF.toInt()
            textSize = 13f * scaledDensity
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        private val detailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFB9C8DE.toInt()
            textSize = 10.5f * scaledDensity
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        private val titleEllipsizePaint = TextPaint(titlePaint)
        private val detailEllipsizePaint = TextPaint(detailPaint)
        private val rect = RectF()
        private var title = ""
        private var detail = ""
        private var accent = 0xFF8FE9FF.toInt()

        init {
            contentDescription = "星控阶段状态"
        }

        fun update(title: String, detail: String, accent: Int) {
            if (title == this.title && detail == this.detail && accent == this.accent) return
            this.title = title
            this.detail = detail
            this.accent = accent
            contentDescription = if (detail.isBlank()) "星控阶段：$title" else "星控阶段：$title，$detail"
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val pad = 1f * densityPx
            val radius = 12f * densityPx
            rect.set(pad, pad, w - pad, h - pad)
            bgPaint.color = 0xD40B1122.toInt()
            canvas.drawRoundRect(rect, radius, radius, bgPaint)
            borderPaint.color = (accent and 0x00FFFFFF) or 0x55000000
            canvas.drawRoundRect(rect, radius, radius, borderPaint)

            val dotCx = 12f * densityPx
            val dotCy = h * 0.34f
            dotPaint.color = accent
            canvas.drawCircle(dotCx, dotCy, 3.2f * densityPx, dotPaint)

            val textX = 21f * densityPx
            val rightPad = 10f * densityPx
            val maxTextW = (w - textX - rightPad).coerceAtLeast(1f)
            val titleBase = h * 0.42f - (titlePaint.fontMetrics.ascent + titlePaint.fontMetrics.descent) / 2f
            val clippedTitle = TextUtils.ellipsize(title, titleEllipsizePaint, maxTextW, TextUtils.TruncateAt.END)
            canvas.drawText(clippedTitle, 0, clippedTitle.length, textX, titleBase, titlePaint)

            val detailBase = h * 0.76f - (detailPaint.fontMetrics.ascent + detailPaint.fontMetrics.descent) / 2f
            val clippedDetail = TextUtils.ellipsize(detail, detailEllipsizePaint, maxTextW, TextUtils.TruncateAt.END)
            canvas.drawText(clippedDetail, 0, clippedDetail.length, textX, detailBase, detailPaint)
        }
    }

    /**
     * 点击星轨球后展开的小型控制面板（108×88dp 深色玻璃 + 两行按钮）：
     * 第一行「暂停 / 继续」，第二行「停止」；再点星轨球或 8 秒无操作自动收起。
     */
    private inner class OrbControlPanelView(context: Context) : View(context) {
        private val densityPx = resources.displayMetrics.density
        private val scaledDensity = resources.displayMetrics.scaledDensity
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f * densityPx
        }
        private val pressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 0.8f * densityPx
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 13.5f * scaledDensity
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textAlign = Paint.Align.LEFT
        }
        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val panelRect = RectF()
        private val playPath = Path()
        private var paused = false
        private var pressedRow = -1
        private var downRow = -1

        init {
            contentDescription = "星控悬浮控制：暂停、停止"
        }

        fun setPaused(value: Boolean) {
            if (paused == value) return
            paused = value
            contentDescription = if (value) "星控悬浮控制：继续、停止" else "星控悬浮控制：暂停、停止"
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val pad = 1f * densityPx
            val corner = 18f * densityPx
            panelRect.set(pad, pad, w - pad, h - pad)
            bgPaint.color = 0xF00B1122.toInt()
            canvas.drawRoundRect(panelRect, corner, corner, bgPaint)
            borderPaint.color = 0x45A9D8FF
            canvas.drawRoundRect(panelRect, corner, corner, borderPaint)

            val innerPad = 4f * densityPx
            val rowH = (h - innerPad * 2f) / 2f
            if (pressedRow in 0..1) {
                val top = innerPad + rowH * pressedRow
                pressPaint.color = 0x26FFFFFF
                canvas.drawRoundRect(
                    innerPad + 2f * densityPx, top, w - innerPad - 2f * densityPx, top + rowH,
                    corner - 4f * densityPx, corner - 4f * densityPx, pressPaint
                )
            }
            dividerPaint.color = 0x22FFFFFF
            canvas.drawLine(14f * densityPx, h / 2f, w - 14f * densityPx, h / 2f, dividerPaint)

            val iconCx = 22f * densityPx
            val textX = 38f * densityPx
            val fm = textPaint.fontMetrics

            // 第一行：暂停 / 继续
            val cy0 = innerPad + rowH / 2f
            iconPaint.color = 0xFF9FEEFF.toInt()
            if (paused) {
                playPath.reset()
                playPath.moveTo(iconCx - 4f * densityPx, cy0 - 6f * densityPx)
                playPath.lineTo(iconCx + 6f * densityPx, cy0)
                playPath.lineTo(iconCx - 4f * densityPx, cy0 + 6f * densityPx)
                playPath.close()
                canvas.drawPath(playPath, iconPaint)
            } else {
                val barW = 3.6f * densityPx
                val barH = 12f * densityPx
                val gap = 2.6f * densityPx
                canvas.drawRoundRect(iconCx - gap - barW, cy0 - barH / 2f, iconCx - gap, cy0 + barH / 2f, 1.2f * densityPx, 1.2f * densityPx, iconPaint)
                canvas.drawRoundRect(iconCx + gap, cy0 - barH / 2f, iconCx + gap + barW, cy0 + barH / 2f, 1.2f * densityPx, 1.2f * densityPx, iconPaint)
            }
            textPaint.color = 0xFFF4F8FF.toInt()
            val baseline0 = cy0 - (fm.ascent + fm.descent) / 2f
            canvas.drawText(if (paused) "继续" else "暂停", textX, baseline0, textPaint)

            // 第二行：停止
            val cy1 = innerPad + rowH + rowH / 2f
            iconPaint.color = 0xFFFFA8B4.toInt()
            val sq = 5.4f * densityPx
            canvas.drawRoundRect(iconCx - sq, cy1 - sq, iconCx + sq, cy1 + sq, 1.6f * densityPx, 1.6f * densityPx, iconPaint)
            textPaint.color = 0xFFFFDDE2.toInt()
            val baseline1 = cy1 - (fm.ascent + fm.descent) / 2f
            canvas.drawText("停止", textX, baseline1, textPaint)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRow = rowAt(event.y)
                    pressedRow = downRow
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    pressedRow = if (rowAt(event.y) == downRow) downRow else -1
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    val row = rowAt(event.y)
                    val trigger = row == downRow && row in 0..1
                    pressedRow = -1
                    downRow = -1
                    invalidate()
                    if (trigger) {
                        performClick()
                        if (row == 0) callbacks.onTogglePause() else callbacks.onStopLive()
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    pressedRow = -1
                    downRow = -1
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        private fun rowAt(y: Float): Int = if (y < height / 2f) 0 else 1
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

    companion object {
        private const val SAT_LOCAL_ANGLE = 0.58f
        /** 固定星尘布局：dx、dy（单位 s）、半径比例、闪烁相位。 */
        private val STAR_FIELD = floatArrayOf(
            -0.405f, -0.235f, 0.013f, 0.2f,
            0.365f, -0.310f, 0.017f, 1.4f,
            0.430f, 0.115f, 0.011f, 2.6f,
            -0.345f, 0.315f, 0.014f, 3.7f,
            0.105f, -0.425f, 0.012f, 4.9f,
            -0.175f, 0.405f, 0.010f, 0.8f,
            0.270f, 0.330f, 0.011f, 5.5f,
            -0.455f, 0.055f, 0.009f, 2.1f,
            0.205f, 0.185f, 0.008f, 3.1f
        )

        private fun withAlpha(color: Int, alpha: Int): Int =
            (alpha.coerceIn(0, 255) shl 24) or (color and 0x00FFFFFF)

        private fun darken(color: Int, factor: Float): Int {
            val f = factor.coerceIn(0f, 1f)
            return Color.rgb(
                (Color.red(color) * f).toInt().coerceIn(0, 255),
                (Color.green(color) * f).toInt().coerceIn(0, 255),
                (Color.blue(color) * f).toInt().coerceIn(0, 255)
            )
        }
    }
}