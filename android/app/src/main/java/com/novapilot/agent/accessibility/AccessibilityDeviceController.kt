package com.novapilot.agent.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.RequiresApi
import com.novapilot.agent.core.ActionResult
import com.novapilot.agent.core.AgentAction
import com.novapilot.agent.core.DecisionPolicy
import com.novapilot.agent.core.DeviceController
import com.novapilot.agent.core.DeviceUnavailableException
import com.novapilot.agent.core.GesturePlanner
import com.novapilot.agent.core.IntBounds
import com.novapilot.agent.core.ScreenCoordinateSpace
import com.novapilot.agent.core.ScreenElement
import com.novapilot.agent.core.ScreenObservation
import com.novapilot.agent.core.ScrollDirection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.IdentityHashMap
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.max

/**
 * 通过无障碍服务读取屏幕并执行动作。所有方法都在引擎协程（Dispatchers.IO）里调用，
 * 需要主线程的接口（手势分发、截图回调）会自行切回主线程。
 */
@SuppressLint("ViewConstructor")
class AccessibilityDeviceController(
    private val service: NovaAccessibilityService
) : DeviceController {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val mainExecutor = Executor { command -> mainHandler.post(command) }

    /** 最近一次观察到的控件（坐标已是观察画布坐标），用于点击落点反馈。 */
    @Volatile
    private var lastCanvasElements: List<ScreenElement> = emptyList()

    // region ---------- DeviceController ----------

    override suspend fun pressHomeForPreparation() {
        requireConnected()
        val ok = runCatching {
            withContext(Dispatchers.Main.immediate) {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            }
        }.getOrDefault(false)
        if (!ok) {
            throw DeviceUnavailableException("无法回到桌面：无障碍服务可能已被系统关闭，请到操控中心重新开启。")
        }
    }

    override suspend fun observe(includeScreenshot: Boolean): ScreenObservation {
        requireConnected()
        val (screenWidth, screenHeight) = screenSize()
        val canvas = ScreenCoordinateSpace.canvasSize(screenWidth, screenHeight)
        val rootInfo = findRootInfo()
        val rawElements = if (rootInfo != null) {
            ObservationBuilder.collectElements(rootInfo.root, service.packageName, screenWidth, screenHeight)
        } else {
            emptyList()
        }
        // 控件中心/边界与截图统一到同一「观察画布」坐标空间，避免文本尺寸与附图尺寸不一致。
        val elements = rawElements.map { ScreenCoordinateSpace.scaleElement(it, screenWidth, screenHeight) }
        lastCanvasElements = elements
        var screenshot: String? = null
        var note: String? = null
        if (includeScreenshot) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val captured = captureScreenshotBase64(canvas.width, canvas.height)
                if (captured != null) {
                    screenshot = captured
                } else {
                    note = "截屏失败（可能当前页面禁止截屏、屏幕已熄灭或系统正忙），已自动仅使用控件树。"
                }
            } else {
                note = "此设备低于 Android 11，无法通过无障碍截屏，仅使用控件树。"
            }
        }
        if (rootInfo == null) {
            note = listOfNotNull(note, "未读取到当前活动窗口，请确认屏幕已点亮且无障碍服务正常。")
                .joinToString("；")
        }
        return ScreenObservation(
            width = canvas.width,
            height = canvas.height,
            packageName = rootInfo?.packageName.orEmpty(),
            appLabel = appLabel(rootInfo?.packageName.orEmpty()),
            elements = elements,
            screenshotBase64 = screenshot,
            note = note
        )
    }

    override suspend fun execute(action: AgentAction): ActionResult {
        requireConnected()
        return try {
            when (action) {
                is AgentAction.OpenApp -> openApp(action)
                is AgentAction.Tap -> tap(action)
                is AgentAction.TapText -> tapText(action)
                is AgentAction.LongPress -> longPress(action)
                is AgentAction.MultiTap -> multiTap(action)
                is AgentAction.Combo -> combo(action)
                is AgentAction.TypeText -> typeText(action)
                AgentAction.ClearText -> clearText()
                is AgentAction.Swipe -> swipe(action)
                is AgentAction.Scroll -> scroll(action)
                AgentAction.PressBack -> globalAction(AccessibilityService.GLOBAL_ACTION_BACK, "已返回上一页")
                AgentAction.PressHome -> globalAction(AccessibilityService.GLOBAL_ACTION_HOME, "已回到桌面")
                AgentAction.PressRecents -> globalAction(AccessibilityService.GLOBAL_ACTION_RECENTS, "已打开最近任务")
                AgentAction.Notifications -> openNotifications()
                AgentAction.QuickSettings -> openQuickSettings()
                is AgentAction.OpenUrl -> openUrl(action.url)
                is AgentAction.Annotate -> ActionResult(false, "屏幕标注只在实时互动模式中显示，普通任务请直接执行动作。")
                is AgentAction.Wait -> {
                    val ms = action.ms.coerceIn(100L, 15000L)
                    delay(ms)
                    ActionResult(true, "已等待 $ms 毫秒")
                }
                else -> ActionResult(false, "动作「${action.typeName}」由引擎本地处理，不应交给无障碍设备")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: DeviceUnavailableException) {
            throw e
        } catch (t: Throwable) {
            ActionResult(false, "执行失败：${t.message ?: t.javaClass.simpleName}")
        }
    }

    // endregion

    // region ---------- 基础工具 ----------

    private fun requireConnected() {
        if (NovaAccessibilityService.instance !== service) {
            throw DeviceUnavailableException("无障碍服务已断开，请到操控中心重新开启后再试。")
        }
    }

    private fun screenSize(): Pair<Int, Int> {
        val wm = service.getSystemService(WindowManager::class.java)
        if (wm != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = wm.maximumWindowMetrics.bounds
                if (bounds.width() > 0 && bounds.height() > 0) return bounds.width() to bounds.height()
            } else {
                @Suppress("DEPRECATION")
                val display = wm.defaultDisplay
                if (display != null) {
                    val dm = android.util.DisplayMetrics()
                    @Suppress("DEPRECATION")
                    display.getRealMetrics(dm)
                    if (dm.widthPixels > 0 && dm.heightPixels > 0) return dm.widthPixels to dm.heightPixels
                }
            }
        }
        val dm = service.resources.displayMetrics
        return max(1, dm.widthPixels) to max(1, dm.heightPixels)
    }

    /** 当前观察画布尺寸（与发给模型的截图尺寸、控件坐标范围一致）。 */
    private fun canvasSize(): ScreenCoordinateSpace.Canvas {
        val (w, h) = screenSize()
        return ScreenCoordinateSpace.canvasSize(w, h)
    }

    /** 把模型输出的观察画布坐标换算为真实屏幕像素。 */
    private fun toScreenPoint(x: Int, y: Int): Pair<Float, Float> {
        val (w, h) = screenSize()
        val canvas = ScreenCoordinateSpace.canvasSize(w, h)
        return ScreenCoordinateSpace.toScreenX(x.toFloat(), canvas.width, w) to
            ScreenCoordinateSpace.toScreenY(y.toFloat(), canvas.height, h)
    }

    private fun appLabel(packageName: String): String {
        if (packageName.isBlank()) return ""
        return try {
            val pm = service.packageManager
            val info = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(info).toString()
        } catch (_: Throwable) {
            packageName
        }
    }

    private fun findRootInfo(): RootInfo? {
        val candidates = ArrayList<AccessibilityNodeInfo>(4)
        fun add(node: AccessibilityNodeInfo?) {
            if (node == null) return
            val pkg = node.packageName?.toString().orEmpty()
            if (pkg.isBlank() || pkg == service.packageName) return
            if (candidates.none { it.windowId == node.windowId }) candidates.add(node)
        }

        add(runCatching { service.rootInActiveWindow }.getOrNull())
        val windows = runCatching { service.windows }.getOrNull().orEmpty()
        // 1) 当前聚焦/活跃的窗口；2) 普通应用窗口；3) 其它系统窗口（通知栏、音量条等）
        windows.filter { it.isFocused || it.isActive }
            .filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            .forEach { add(runCatching { it.root }.getOrNull()) }
        windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .forEach { add(runCatching { it.root }.getOrNull()) }
        windows.filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            .forEach { add(runCatching { it.root }.getOrNull()) }
        val chosen = candidates.firstOrNull() ?: return null
        return RootInfo(chosen, chosen.packageName?.toString().orEmpty())
    }

    private data class RootInfo(val root: AccessibilityNodeInfo, val packageName: String)

    private data class VisitedNode(
        val node: AccessibilityNodeInfo,
        val parent: AccessibilityNodeInfo?,
        val depth: Int
    )

    private fun collectVisibleNodes(root: AccessibilityNodeInfo, limit: Int = 2600): List<VisitedNode> {
        val result = ArrayList<VisitedNode>(64)
        val stack = ArrayDeque<VisitedNode>()
        stack.addLast(VisitedNode(root, null, 0))
        while (stack.isNotEmpty() && result.size < limit) {
            val current = stack.removeLast()
            val node = current.node
            if (current.depth > 45) continue
            val pkg = node.packageName?.toString()
            if (pkg == service.packageName) continue
            if (runCatching { node.isVisibleToUser }.getOrDefault(true)) {
                result.add(current)
            }
            if (current.depth < 45) {
                val count = runCatching { node.childCount }.getOrDefault(0)
                for (i in count - 1 downTo 0) {
                    val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                    stack.addLast(VisitedNode(child, node, current.depth + 1))
                }
            }
        }
        return result
    }

    private fun boundsOf(node: AccessibilityNodeInfo): Rect? {
        val rect = Rect()
        return try {
            node.getBoundsInScreen(rect)
            if (rect.width() > 0 && rect.height() > 0) rect else null
        } catch (_: Throwable) {
            null
        }
    }

    private fun cleanLabel(value: CharSequence?): String =
        value?.toString()?.replace(Regex("\\s+"), " ")?.trim().orEmpty()

    private fun normalize(value: String): String {
        val sb = StringBuilder(value.length)
        for (ch in value) {
            if (!ch.isWhitespace()) sb.append(ch.lowercaseChar())
        }
        return sb.toString()
    }

    private fun truncate(value: String, max: Int = 24): String =
        if (value.length <= max) value else value.take(max - 1) + "…"

    // endregion

    // region ---------- 手势 ----------

    private fun makeTapPath(x: Float, y: Float, width: Int, height: Int): Path {
        val dx = if (x < width - 1f) 1f else -1f
        val dy = if (y < height - 1f) 1f else -1f
        return Path().apply {
            moveTo(x, y)
            lineTo(x + dx, y + dy)
        }
    }

    private suspend fun dispatchTapReal(x: Float, y: Float, durationMs: Long): Boolean {
        val (width, height) = screenSize()
        val path = makeTapPath(x, y, width, height)
        return dispatchPath(path, durationMs.coerceIn(20L, 10000L))
    }

    private suspend fun dispatchPath(path: Path, durationMs: Long): Boolean {
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureDescription(gesture)
    }

    /**
     * 在主线程分发一条完整手势并等待回调。
     * 如果协程在长手势中途被取消（例如用户点了停止），系统手势不会自己停下，
     * 因此在主线程补发一个 1ms 的屏幕中心微动手势，用新手势打断旧的按住/多指手势。
     */
    private suspend fun dispatchGestureDescription(gesture: GestureDescription): Boolean {
        return withContext(Dispatchers.Main.immediate) {
            try {
                suspendCancellableCoroutine { cont ->
                    val done = AtomicBoolean(false)
                    val callback = object : AccessibilityService.GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            if (done.compareAndSet(false, true) && cont.isActive) cont.resume(true)
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            if (done.compareAndSet(false, true) && cont.isActive) cont.resume(false)
                        }
                    }
                    val dispatched = try {
                        service.dispatchGesture(gesture, callback, null)
                    } catch (_: Throwable) {
                        false
                    }
                    if (!dispatched && done.compareAndSet(false, true) && cont.isActive) {
                        cont.resume(false)
                    }
                    cont.invokeOnCancellation {
                        if (done.compareAndSet(false, true)) {
                            val cancelGesture = {
                                runCatching {
                                    val (width, height) = screenSize()
                                    val x = width / 2f
                                    val y = height / 2f
                                    val path = Path().apply {
                                        moveTo(x, y)
                                        lineTo(
                                            if (x < width - 1f) x + 1f else x - 1f,
                                            y
                                        )
                                    }
                                    val cancelStroke = GestureDescription.StrokeDescription(path, 0L, 1L)
                                    val cancel = GestureDescription.Builder().addStroke(cancelStroke).build()
                                    service.dispatchGesture(cancel, null, null)
                                }
                            }
                            if (Looper.myLooper() == Looper.getMainLooper()) cancelGesture()
                            else mainHandler.post { cancelGesture() }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                false
            }
        }
    }

    private suspend fun swipeGesture(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long
    ): Boolean {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        return dispatchPath(path, durationMs.coerceIn(80L, 5000L))
    }

    // endregion

    // region ---------- 点击 / 滑动 ----------

    private suspend fun tap(action: AgentAction.Tap): ActionResult {
        val canvas = canvasSize()
        if (!canvas.contains(action.x, action.y)) {
            return ActionResult(
                false,
                "坐标 (${action.x}, ${action.y}) 超出当前坐标范围 ${canvas.width}×${canvas.height}（与截图尺寸一致），请优先用 tap_text 或使用控件列表中的中心坐标。"
            )
        }
        val (sx, sy) = toScreenPoint(action.x, action.y)
        val ok = dispatchTapReal(sx, sy, 60L)
        if (!ok) {
            return ActionResult(false, "点击 (${action.x}, ${action.y}) 未被系统执行，可能无障碍服务已断开或界面正在切换。")
        }
        val suffix = if (lastCanvasElements.isNotEmpty()) {
            "，${DecisionPolicy.describeClickTarget(lastCanvasElements, action.x, action.y)}"
        } else {
            ""
        }
        return ActionResult(true, "已点击坐标 (${action.x}, ${action.y})$suffix")
    }

    private suspend fun longPress(action: AgentAction.LongPress): ActionResult {
        val canvas = canvasSize()
        if (!canvas.contains(action.x, action.y)) {
            return ActionResult(
                false,
                "坐标 (${action.x}, ${action.y}) 超出当前坐标范围 ${canvas.width}×${canvas.height}（与截图尺寸一致），请使用有效坐标。"
            )
        }
        val (sx, sy) = toScreenPoint(action.x, action.y)
        val ok = dispatchTapReal(sx, sy, action.durationMs.coerceIn(200L, 5000L))
        return if (ok) ActionResult(true, "已长按 (${action.x}, ${action.y}) ${action.durationMs}ms")
        else ActionResult(false, "长按未被系统执行，可能无障碍服务已断开。")
    }

    private suspend fun multiTap(action: AgentAction.MultiTap): ActionResult {
        val canvas = canvasSize()
        val (screenWidth, screenHeight) = screenSize()
        action.points.forEachIndexed { index, point ->
            if (!canvas.contains(point.x, point.y)) {
                return ActionResult(
                    false,
                    "连点第 ${index + 1} 组坐标 (${point.x}, ${point.y}) 超出当前坐标范围 ${canvas.width}×${canvas.height}（与截图尺寸一致），请使用有效坐标。"
                )
            }
        }
        val maxStrokes = GestureDescription.getMaxStrokeCount().coerceAtLeast(1)
        val plan = try {
            GesturePlanner.planMultiTap(action, maxStrokes)
        } catch (e: IllegalArgumentException) {
            return ActionResult(false, e.message ?: "连点参数无效")
        }
        val startedAt = SystemClock.uptimeMillis()
        var executed = 0
        for (chunk in plan.chunks) {
            val baseTime = chunk.first().startMs
            val wait = baseTime - (SystemClock.uptimeMillis() - startedAt)
            if (wait > 0) delay(wait)
            val gesture = try {
                val builder = GestureDescription.Builder()
                for (stroke in chunk) {
                    val relStart = (stroke.startMs - baseTime).coerceAtLeast(0L)
                    val (sx, sy) = toScreenPoint(stroke.x, stroke.y)
                    val path = makeTapPath(sx, sy, screenWidth, screenHeight)
                    builder.addStroke(
                        GestureDescription.StrokeDescription(path, relStart, stroke.durationMs.coerceAtLeast(1L))
                    )
                }
                builder.build()
            } catch (e: Throwable) {
                return ActionResult(
                    false,
                    "连点手势构建失败（已完成 $executed/${plan.totalTaps} 次点击）：${e.message ?: e.javaClass.simpleName}"
                )
            }
            val ok = dispatchGestureDescription(gesture)
            if (!ok) {
                return ActionResult(
                    false,
                    "连点手势被系统取消或未执行：已完成 $executed/${plan.totalTaps} 次，下一批约 ${chunk.size} 次未完成。可能无障碍服务已断开、界面拦截手势或中途被停止。"
                )
            }
            executed += chunk.size
        }
        if (action.points.size == 1) {
            val point = action.points.first()
            val suffix = if (lastCanvasElements.isNotEmpty()) {
                "，${DecisionPolicy.describeClickTarget(lastCanvasElements, point.x, point.y)}"
            } else {
                ""
            }
            return ActionResult(
                true,
                "已连点 (${point.x}, ${point.y}) ${plan.totalTaps} 次，间隔 ${point.intervalMs}ms，共 ${plan.totalDurationMs}ms$suffix"
            )
        }
        return ActionResult(
            true,
            "已连续点击 ${plan.totalTaps} 次，覆盖 ${action.points.size} 组坐标，共 ${plan.totalDurationMs}ms"
        )
    }

    private suspend fun combo(action: AgentAction.Combo): ActionResult {
        val canvas = canvasSize()
        val (screenWidth, screenHeight) = screenSize()
        action.holds.forEachIndexed { index, hold ->
            if (!canvas.contains(hold.x, hold.y)) {
                return ActionResult(
                    false,
                    "组合手势第 ${index + 1} 个按住坐标 (${hold.x}, ${hold.y}) 超出当前坐标范围 ${canvas.width}×${canvas.height}（与截图尺寸一致）。"
                )
            }
        }
        action.taps.forEachIndexed { index, tap ->
            if (!canvas.contains(tap.x, tap.y)) {
                return ActionResult(
                    false,
                    "组合手势第 ${index + 1} 个点击坐标 (${tap.x}, ${tap.y}) 超出当前坐标范围 ${canvas.width}×${canvas.height}（与截图尺寸一致）。"
                )
            }
        }
        val maxStrokes = GestureDescription.getMaxStrokeCount().coerceAtLeast(1)
        val maxDuration = GestureDescription.getMaxGestureDuration().coerceAtLeast(1L)
        val plan = try {
            GesturePlanner.planCombo(action, maxStrokes)
        } catch (e: IllegalArgumentException) {
            return ActionResult(false, e.message ?: "组合手势参数无效")
        }
        if (plan.totalDurationMs > maxDuration) {
            return ActionResult(
                false,
                "组合手势总时长 ${plan.totalDurationMs}ms 超过系统限制 ${maxDuration}ms，请拆成多段 combo 执行。"
            )
        }
        val builder = GestureDescription.Builder()
        for (stroke in plan.strokes) {
            val (sx, sy) = toScreenPoint(stroke.x, stroke.y)
            val path = makeTapPath(sx, sy, screenWidth, screenHeight)
            try {
                builder.addStroke(
                    GestureDescription.StrokeDescription(
                        path,
                        stroke.startMs.coerceAtLeast(0L),
                        stroke.durationMs.coerceAtLeast(1L)
                    )
                )
            } catch (e: Throwable) {
                return ActionResult(false, "组合手势添加触摸点失败：${e.message ?: e.javaClass.simpleName}")
            }
        }
        val gesture = try {
            builder.build()
        } catch (e: Throwable) {
            return ActionResult(false, "组合手势构建失败：${e.message ?: e.javaClass.simpleName}")
        }
        val ok = dispatchGestureDescription(gesture)
        if (!ok) {
            return ActionResult(false, "组合手势被系统取消或未执行，可能无障碍服务已断开、设备不支持多指手势、界面拦截或中途被停止。")
        }
        val holdText = if (action.holds.size == 1) {
            val hold = action.holds.first()
            "按住 (${hold.x}, ${hold.y}) ${plan.maxHoldDurationMs}ms"
        } else {
            "${action.holds.size} 处同时按住（最长 ${plan.maxHoldDurationMs}ms）"
        }
        return ActionResult(
            true,
            "已执行组合手势：$holdText，同时点击 ${plan.totalTaps} 次（共 ${plan.totalDurationMs}ms）"
        )
    }

    private suspend fun swipe(action: AgentAction.Swipe): ActionResult {
        val canvas = canvasSize()
        if (!canvas.contains(action.x1, action.y1) || !canvas.contains(action.x2, action.y2)) {
            return ActionResult(
                false,
                "滑动坐标超出当前坐标范围 ${canvas.width}×${canvas.height}（与截图尺寸一致），请使用有效坐标。"
            )
        }
        if (action.x1 == action.x2 && action.y1 == action.y2) {
            return ActionResult(false, "滑动起点与终点相同，请给出不同的起止坐标。")
        }
        val (sx1, sy1) = toScreenPoint(action.x1, action.y1)
        val (sx2, sy2) = toScreenPoint(action.x2, action.y2)
        val ok = swipeGesture(sx1, sy1, sx2, sy2, action.durationMs)
        return if (ok) ActionResult(true, "已滑动 (${action.x1},${action.y1}) → (${action.x2},${action.y2})")
        else ActionResult(false, "滑动未被系统执行，可能无障碍服务已断开。")
    }

    private suspend fun scroll(action: AgentAction.Scroll): ActionResult {
        val (width, height) = screenSize()
        val amount = action.amount.coerceIn(0.15f, 0.85f)
        val w = width.toFloat()
        val h = height.toFloat()
        val ok: Boolean
        val text: String
        when (action.direction) {
            ScrollDirection.UP -> {
                ok = swipeGesture(w * 0.5f, h * (0.5f + amount / 2f), w * 0.5f, h * (0.5f - amount / 2f), 320L)
                text = "已上滑屏幕（查看下方内容）"
            }
            ScrollDirection.DOWN -> {
                ok = swipeGesture(w * 0.5f, h * (0.5f - amount / 2f), w * 0.5f, h * (0.5f + amount / 2f), 320L)
                text = "已下滑屏幕（查看上方内容）"
            }
            ScrollDirection.LEFT -> {
                ok = swipeGesture(w * (0.5f + amount / 2f), h * 0.5f, w * (0.5f - amount / 2f), h * 0.5f, 320L)
                text = "已左滑屏幕（查看右侧内容）"
            }
            ScrollDirection.RIGHT -> {
                ok = swipeGesture(w * (0.5f - amount / 2f), h * 0.5f, w * (0.5f + amount / 2f), h * 0.5f, 320L)
                text = "已右滑屏幕（查看左侧内容）"
            }
        }
        return if (ok) ActionResult(true, text) else ActionResult(false, "滚动手势未被系统执行，可能无障碍服务已断开。")
    }

    // endregion

    // region ---------- tap_text ----------

    private data class TextMatch(
        val node: AccessibilityNodeInfo,
        val ancestors: List<AccessibilityNodeInfo>,
        val score: Int,
        val area: Long,
        val label: String
    )

    private fun isOnScreen(rect: Rect, screenWidth: Int, screenHeight: Int): Boolean {
        if (rect.width() <= 0 || rect.height() <= 0) return false
        if (rect.right <= 0 || rect.bottom <= 0) return false
        if (rect.left >= screenWidth || rect.top >= screenHeight) return false
        return true
    }

    private suspend fun tapText(action: AgentAction.TapText): ActionResult {
        val query = cleanQuery(action.text)
        if (query.isEmpty()) return ActionResult(false, "tap_text 缺少要点击的文字。")
        val rootInfo = findRootInfo()
            ?: return ActionResult(false, "未读取到当前活动窗口，无法查找文字「$query」。")
        val match = findTextMatch(rootInfo.root, query)
            ?: return ActionResult(false, "当前屏幕没有找到文字「$query」对应的控件。请查看最新控件列表，先滚动查找，或改用 tap 坐标。")
        val clicked = clickMatchedNode(match)
        return if (clicked) {
            ActionResult(true, "已点击「${truncate(match.label.ifBlank { query })}」")
        } else {
            ActionResult(false, "找到了「${truncate(match.label.ifBlank { query })}」，但点击未被系统执行，请改用 tap 坐标或重新观察屏幕。")
        }
    }

    private fun cleanQuery(raw: String): String =
        raw.trim().trim('「', '」', '"', '\'', '“', '”', '【', '】')

    private fun findTextMatch(root: AccessibilityNodeInfo, rawQuery: String): TextMatch? {
        val query = normalize(cleanQuery(rawQuery))
        if (query.isEmpty()) return null
        val (width, height) = screenSize()
        val visited = collectVisibleNodes(root)
        val parentMap = IdentityHashMap<AccessibilityNodeInfo, AccessibilityNodeInfo>()
        for (item in visited) {
            if (item.parent != null) parentMap[item.node] = item.parent
        }
        var best: TextMatch? = null
        for (item in visited) {
            val node = item.node
            if (!runCatching { node.isEnabled }.getOrDefault(true)) continue
            val bounds = boundsOf(node) ?: continue
            if (!isOnScreen(bounds, width, height)) continue
            val labels = listOf(
                cleanLabel(node.text),
                cleanLabel(node.contentDescription),
                cleanLabel(node.hintText)
            ).filter { it.isNotBlank() }
            if (labels.isEmpty()) continue
            var nodeBest = 0
            var matchedLabel = ""
            for (label in labels) {
                val nLabel = normalize(label)
                if (nLabel.isEmpty()) continue
                val score = when {
                    nLabel == query -> 100
                    nLabel.startsWith(query) -> 74
                    nLabel.contains(query) -> 58
                    query.contains(nLabel) && nLabel.length >= 2 -> 40
                    else -> 0
                }
                if (score > nodeBest) {
                    nodeBest = score
                    matchedLabel = label
                }
            }
            if (nodeBest == 0) continue
            val clickable = runCatching { node.isClickable }.getOrDefault(false)
            if (clickable) nodeBest += 12
            if (runCatching { node.isEditable }.getOrDefault(false)) nodeBest += 4
            val area = bounds.width().toLong() * bounds.height().toLong()
            val candidate = TextMatch(node, emptyList(), nodeBest, area, matchedLabel)
            best = pickBetter(best, candidate)
        }
        val winner = best ?: return null
        val ancestors = ArrayList<AccessibilityNodeInfo>(4)
        var current: AccessibilityNodeInfo? = winner.node
        while (current != null && ancestors.size < 6) {
            ancestors.add(current)
            current = parentMap[current] ?: runCatching { current?.parent }.getOrNull()
        }
        return winner.copy(ancestors = ancestors)
    }

    private fun pickBetter(current: TextMatch?, candidate: TextMatch): TextMatch {
        if (current == null) return candidate
        return if (candidate.score > current.score ||
            (candidate.score == current.score && candidate.area < current.area)
        ) candidate else current
    }

    private suspend fun clickMatchedNode(match: TextMatch): Boolean {
        // 沿祖先链向上最多 5 层找可点击节点，优先 ACTION_CLICK（比坐标点击更可靠）
        for (target in match.ancestors) {
            val clickable = runCatching { target.isClickable && target.isEnabled }.getOrDefault(false)
            if (!clickable) continue
            val ok = runCatching { target.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
            if (ok) return true
        }
        val bounds = boundsOf(match.node) ?: return false
        val (width, height) = screenSize()
        val x = bounds.centerX().coerceIn(0, width - 1)
        val y = bounds.centerY().coerceIn(0, height - 1)
        return dispatchTapReal(x.toFloat(), y.toFloat(), 60L)
    }

    // endregion

    // region ---------- 文本输入 ----------

    private data class InputNode(val node: AccessibilityNodeInfo, val label: String)

    private fun isEditableNode(node: AccessibilityNodeInfo): Boolean {
        val cls = node.className?.toString().orEmpty()
        return runCatching { node.isEditable }.getOrDefault(false) ||
            cls.contains("EditText", ignoreCase = true) ||
            cls.contains("AutoCompleteTextView", ignoreCase = true)
    }

    private fun collectEditableNodes(root: AccessibilityNodeInfo): List<InputNode> {
        val result = ArrayList<InputNode>()
        val (width, height) = screenSize()
        for (item in collectVisibleNodes(root)) {
            val node = item.node
            if (!isEditableNode(node)) continue
            if (!runCatching { node.isVisibleToUser && node.isEnabled }.getOrDefault(true)) continue
            val bounds = boundsOf(node) ?: continue
            if (!isOnScreen(bounds, width, height)) continue
            val label = listOf(
                cleanLabel(node.text),
                cleanLabel(node.hintText),
                cleanLabel(node.contentDescription)
            ).firstOrNull { it.isNotBlank() }.orEmpty()
            result.add(InputNode(node, label))
        }
        return result
    }

    private suspend fun resolveInputNode(target: String?): InputNode? {
        var root = findRootInfo()?.root ?: return null
        var editables = collectEditableNodes(root)
        val wanted = target?.let { normalize(cleanQuery(it)) }.orEmpty()

        if (wanted.isNotBlank()) {
            // 1) 输入框自身带有匹配的提示/文字
            var best: Pair<InputNode, Int>? = null
            for (candidate in editables) {
                val nLabel = normalize(candidate.label)
                if (nLabel.isEmpty()) continue
                val score = when {
                    nLabel == wanted -> 100
                    nLabel.contains(wanted) -> 76
                    wanted.contains(nLabel) && nLabel.length >= 2 -> 60
                    else -> 0
                }
                if (score > 0 && (best == null || score > best.second)) best = candidate to score
            }
            if (best != null) return best.first

            // 2) 点击名称匹配的标签（例如搜索框/用户名标签），然后再找焦点输入框
            val match = findTextMatch(root, target.orEmpty())
            if (match != null) {
                clickMatchedNode(match)
                delay(380)
                root = findRootInfo()?.root ?: return null
                editables = collectEditableNodes(root)
            }
        }

        val focused = editables.firstOrNull { runCatching { it.node.isFocused }.getOrDefault(false) }
        return focused ?: editables.firstOrNull()
    }

    private fun setTextWithAction(node: AccessibilityNodeInfo, text: String): Boolean {
        return try {
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } catch (_: Throwable) {
            false
        }
    }

    private suspend fun applyText(node: AccessibilityNodeInfo, text: String): Boolean {
        if (setTextWithAction(node, text)) return true
        // 某些应用要求输入框先获得真实触摸焦点，再执行 ACTION_SET_TEXT
        val bounds = boundsOf(node) ?: return false
        val (width, height) = screenSize()
        val x = bounds.centerX().coerceIn(0, width - 1).toFloat()
        val y = bounds.centerY().coerceIn(0, height - 1).toFloat()
        if (!dispatchTapReal(x, y, 60L)) return false
        delay(360)
        val root = findRootInfo()?.root ?: return false
        val editables = collectEditableNodes(root)
        val focused = editables.firstOrNull { runCatching { it.node.isFocused }.getOrDefault(false) }
            ?: editables.firstOrNull()
        val target = focused?.node
        if (target != null && setTextWithAction(target, text)) return true
        // 第三层兜底：部分 WebView / 游戏 / 自绘输入框会拒绝 ACTION_SET_TEXT，改为临时写入剪贴板后执行粘贴
        if (text.isNotEmpty()) {
            val pasteTarget = target ?: findFocusedEditable(root)
            if (pasteTarget != null && pasteWithClipboard(pasteTarget, text)) return true
        }
        return false
    }

    private fun findFocusedEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val editables = collectEditableNodes(root)
        return editables.firstOrNull { runCatching { it.node.isFocused }.getOrDefault(false) }?.node
    }

    private suspend fun pasteWithClipboard(node: AccessibilityNodeInfo, text: String): Boolean {
        val manager = service.getSystemService(ClipboardManager::class.java) ?: return false
        val previous = runCatching {
            manager.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(service)?.toString()
        }.getOrNull()
        val wrote = withContext(Dispatchers.Main.immediate) {
            runCatching {
                manager.setPrimaryClip(ClipData.newPlainText("NovaPilot", text))
                true
            }.getOrDefault(false)
        }
        if (!wrote) return false
        runCatching { node.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
        val pasted = runCatching { node.performAction(AccessibilityNodeInfo.ACTION_PASTE) }.getOrDefault(false)
        delay(120)
        // 尽量恢复用户原剪贴板内容，不长期占用；原内容为空时清空
        withContext(Dispatchers.Main.immediate) {
            runCatching {
                if (!previous.isNullOrEmpty()) {
                    manager.setPrimaryClip(ClipData.newPlainText("NovaPilot", previous))
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    manager.clearPrimaryClip()
                } else {
                    manager.setPrimaryClip(ClipData.newPlainText("", ""))
                }
            }
        }
        return pasted
    }

    private suspend fun typeText(action: AgentAction.TypeText): ActionResult {
        val value = action.text.take(4000)
        val target = action.target?.takeIf { it.isNotBlank() }
        val input = resolveInputNode(target)
            ?: return ActionResult(
                false,
                if (target.isNullOrBlank()) {
                    "当前界面没有找到可编辑的输入框。请先使用 tap_text 点击输入框（或搜索框）再输入。"
                } else {
                    "没有找到「${truncate(target)}」对应的输入框。请先点击该输入框，再通过 target 或直接输入。"
                }
            )
        val ok = applyText(input.node, value)
        return if (ok) {
            val preview = value.replace(Regex("\\s+"), " ").let { if (it.length <= 24) it else it.take(23) + "…" }
            ActionResult(true, "已在输入框输入「$preview」")
        } else {
            ActionResult(false, "已找到输入框，但写入文字被应用拒绝。可尝试先手动点击输入框，或改用其它方式输入。")
        }
    }

    private suspend fun clearText(): ActionResult {
        val root = findRootInfo()?.root ?: return ActionResult(false, "未读取到当前活动窗口，无法清空输入框。")
        val editables = collectEditableNodes(root)
        if (editables.isEmpty()) return ActionResult(false, "当前界面没有找到可清空的输入框。")
        val focused = editables.firstOrNull { runCatching { it.node.isFocused }.getOrDefault(false) }
        val target = focused ?: editables.first()
        val ok = applyText(target.node, "")
        return if (ok) ActionResult(true, "已清空输入框")
        else ActionResult(false, "清空输入框失败，应用可能限制了无障碍输入。")
    }

    // endregion

    // region ---------- 应用 / 链接 / 系统面板 ----------

    private data class Launchable(val packageName: String, val activityName: String, val label: String)

    private val appAliases: Map<String, List<String>> = mapOf(
        "微信" to listOf("wechat", "weixin"),
        "wechat" to listOf("微信", "weixin"),
        "设置" to listOf("settings"),
        "settings" to listOf("设置"),
        "相机" to listOf("camera"),
        "相册" to listOf("gallery", "photos", "图库"),
        "图库" to listOf("gallery", "photos", "相册"),
        "photos" to listOf("相册", "图库", "gallery"),
        "浏览器" to listOf("browser", "chrome"),
        "chrome" to listOf("浏览器", "browser"),
        "计算器" to listOf("calculator"),
        "时钟" to listOf("clock"),
        "闹钟" to listOf("clock"),
        "日历" to listOf("calendar"),
        "通讯录" to listOf("contacts", "联系人"),
        "联系人" to listOf("通讯录", "contacts"),
        "电话" to listOf("phone", "拨号"),
        "拨号" to listOf("电话", "phone"),
        "短信" to listOf("messages", "信息"),
        "信息" to listOf("短信", "messages"),
        "应用商店" to listOf("app store", "应用市场", "软件商店"),
        "应用市场" to listOf("应用商店", "app store"),
        "文件管理" to listOf("files", "我的文件", "文件"),
        "文件" to listOf("files", "文件管理")
    )

    private fun installedLaunchables(): List<Launchable> {
        val pm = service.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val resolved = runCatching { pm.queryIntentActivities(intent, 0) }.getOrNull().orEmpty()
        val map = LinkedHashMap<String, Launchable>()
        for (ri in resolved) {
            val pkg = ri.activityInfo?.packageName ?: continue
            val act = ri.activityInfo?.name ?: continue
            if (pkg == service.packageName) continue
            val label = runCatching { ri.loadLabel(pm).toString().trim() }.getOrNull().orEmpty()
            val existing = map[pkg]
            // 同一应用存在多个入口时，优先保留与系统启动 Intent 一致的那个
            val preferred = runCatching { pm.getLaunchIntentForPackage(pkg)?.component?.className }.getOrNull()
            if (existing == null ||
                (preferred != null && act == preferred) ||
                (existing.activityName != preferred && label.isNotBlank() && existing.label.isBlank())
            ) {
                map[pkg] = Launchable(pkg, act, label.ifBlank { pkg })
            }
        }
        return map.values.toList()
    }

    private suspend fun openApp(action: AgentAction.OpenApp): ActionResult {
        val requestedPkg = action.packageName?.trim().orEmpty()
        val requestedName = action.app?.trim().orEmpty()
        val entries = installedLaunchables()

        val resolved: Launchable?
        if (requestedPkg.isNotBlank()) {
            resolved = entries.firstOrNull { it.packageName.equals(requestedPkg, ignoreCase = true) }
                ?: entries.firstOrNull { it.label.equals(requestedPkg, ignoreCase = true) }
                ?: run {
                    val launch = runCatching { service.packageManager.getLaunchIntentForPackage(requestedPkg) }.getOrNull()
                    val component = launch?.component
                    if (component != null) {
                        Launchable(component.packageName, component.className, appLabel(component.packageName).ifBlank { requestedPkg })
                    } else null
                }
            if (resolved == null) {
                return ActionResult(false, "未找到应用（包名：$requestedPkg）。请确认应用已安装且未停用，或改用应用名称。")
            }
        } else {
            val query = requestedName.ifBlank { return ActionResult(false, "open_app 需要提供 app 或 package 参数。") }
            resolved = matchApp(query, entries)
                ?: return ActionResult(false, "未找到名为「$query」的应用。请检查应用名称，或让用户确认已安装该应用。")
        }

        val launchIntent = runCatching { service.packageManager.getLaunchIntentForPackage(resolved.packageName) }.getOrNull()
            ?: runCatching {
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .setClassName(resolved.packageName, resolved.activityName)
            }.getOrNull()
            ?: return ActionResult(false, "应用「${resolved.label}」没有可启动的界面（可能已被停用或卸载）。")
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)

        val started = runCatching {
            withContext(Dispatchers.Main.immediate) { service.startActivity(launchIntent) }
            true
        }.getOrElse { false }
        if (!started) {
            return ActionResult(false, "启动应用「${resolved.label}」失败，系统拒绝了启动请求。")
        }

        // 轮询等待前台窗口切换为宿主应用，最长约 2.8 秒
        val deadline = System.currentTimeMillis() + 2800L
        while (System.currentTimeMillis() < deadline) {
            delay(160)
            val current = findRootInfo()?.packageName
            if (current == resolved.packageName) {
                return ActionResult(true, "已打开应用「${resolved.label}」")
            }
        }
        val foreground = findRootInfo()?.packageName.orEmpty()
        val fgLabel = if (foreground.isNotBlank()) appLabel(foreground) else "未知界面"
        return ActionResult(
            true,
            "已发送启动请求「${resolved.label}」（${resolved.packageName}），当前前台是「$fgLabel」，可能仍在加载。下一步请观察屏幕确认。"
        )
    }

    private fun matchApp(rawQuery: String, entries: List<Launchable>): Launchable? {
        val query = cleanQuery(rawQuery)
        val nQuery = normalize(query)
        if (nQuery.isEmpty()) return null
        val aliasTargets = (appAliases[query.lowercase(Locale.ROOT)] ?: appAliases[nQuery]).orEmpty()
            .map { normalize(it) }
        var best: Launchable? = null
        var bestScore = 0
        var bestLength = Int.MAX_VALUE
        for (entry in entries) {
            val nLabel = normalize(entry.label)
            val nPkg = normalize(entry.packageName)
            val nPkgShort = nPkg.substringAfterLast('.')
            var score = 0
            if (nPkg == nQuery) {
                score = 130
            } else if (nLabel == nQuery) {
                score = 100
            } else if (aliasTargets.any { it.isNotBlank() && (nLabel == it || nLabel.contains(it) || nPkgShort == it) }) {
                score = 92
            } else if (nLabel.startsWith(nQuery)) {
                score = 80
            } else if (nLabel.contains(nQuery)) {
                score = 68
            } else if (nQuery.contains(nLabel) && nLabel.length >= 2) {
                score = 56
            } else if (nPkgShort.contains(nQuery) && nQuery.length >= 3) {
                score = 45
            }
            if (score > bestScore || (score == bestScore && score > 0 && entry.label.length < bestLength)) {
                bestScore = score
                bestLength = entry.label.length
                best = entry
            }
        }
        return best
    }

    private suspend fun openUrl(url: String): ActionResult {
        val trimmed = url.trim()
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull()
            ?: return ActionResult(false, "链接格式无效：$trimmed")
        val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
        if ((scheme != "http" && scheme != "https") || uri.host.isNullOrBlank()) {
            return ActionResult(false, "只允许打开 http/https 网页链接：$trimmed")
        }
        val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val ok = runCatching {
            withContext(Dispatchers.Main.immediate) { service.startActivity(intent) }
            true
        }.getOrElse { false }
        return if (ok) ActionResult(true, "已请求浏览器打开 $trimmed") else ActionResult(false, "无法打开链接：可能没有可用的浏览器。")
    }

    private suspend fun globalAction(action: Int, okMessage: String): ActionResult {
        val ok = runCatching {
            withContext(Dispatchers.Main.immediate) { service.performGlobalAction(action) }
        }.getOrDefault(false)
        return if (ok) ActionResult(true, okMessage)
        else ActionResult(false, "系统未执行「$okMessage」：无障碍服务可能已断开，或当前界面拦截了该操作。")
    }

    private suspend fun openNotifications(): ActionResult {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return globalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS, "已打开通知栏")
        }
        val (width, height) = screenSize()
        val ok = swipeGesture(width * 0.5f, 4f, width * 0.5f, height * 0.72f, 280L)
        return if (ok) ActionResult(true, "已下拉通知栏")
        else ActionResult(false, "下拉通知栏失败，请重试。")
    }

    private suspend fun openQuickSettings(): ActionResult {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return globalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS, "已打开快捷设置面板")
        }
        val (width, height) = screenSize()
        val ok = swipeGesture(width * 0.88f, 4f, width * 0.88f, height * 0.62f, 280L)
        return if (ok) ActionResult(true, "已下拉快捷设置面板")
        else ActionResult(false, "打开快捷设置失败，请重试。")
    }

    // endregion

    // region ---------- 截图 ----------

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun captureScreenshotBase64(targetWidth: Int, targetHeight: Int): String? {
        val bitmap = withTimeoutOrNull(3800L) { captureScreenshotBitmap() } ?: return null
        return withContext(Dispatchers.Default) { encodeScreenshot(bitmap, targetWidth, targetHeight) }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun captureScreenshotBitmap(): Bitmap? = suspendCancellableCoroutine { cont ->
        val finished = AtomicBoolean(false)
        fun finish(bitmap: Bitmap?) {
            if (bitmap == null) {
                if (finished.compareAndSet(false, true) && cont.isActive) cont.resume(null)
                return
            }
            if (finished.compareAndSet(false, true) && cont.isActive) {
                cont.resume(bitmap)
            } else {
                runCatching { bitmap.recycle() }
            }
        }
        cont.invokeOnCancellation { finished.set(true) }
        try {
            service.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                        finish(convertScreenshot(screenshot))
                    }

                    override fun onFailure(errorCode: Int) {
                        finish(null)
                    }
                }
            )
        } catch (_: Throwable) {
            finish(null)
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    @Suppress("DEPRECATION")
    private fun convertScreenshot(result: AccessibilityService.ScreenshotResult): Bitmap? {
        return try {
            val buffer = result.hardwareBuffer
            val wrapped: Bitmap = try {
                Bitmap.wrapHardwareBuffer(buffer, result.colorSpace) ?: return null
            } finally {
                runCatching { buffer.close() }
            }
            try {
                wrapped.copy(Bitmap.Config.ARGB_8888, false)
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { wrapped.recycle() }
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * 把截图缩放到与观察画布完全一致的像素尺寸（[targetWidth] × [targetHeight]）。
     * 若有限体积内放不下，依次降低 JPEG 质量，避免过去「超过 700KB 就整张丢弃」导致视觉模式失效。
     */
    private fun encodeScreenshot(source: Bitmap, targetWidth: Int, targetHeight: Int): String? {
        var scaled: Bitmap? = null
        return try {
            if (source.width <= 0 || source.height <= 0 || targetWidth <= 0 || targetHeight <= 0) return null
            val target = if (source.width != targetWidth || source.height != targetHeight) {
                Bitmap.createScaledBitmap(source, targetWidth, targetHeight, true).also { scaled = it }
            } else {
                source
            }
            val out = ByteArrayOutputStream(192 * 1024)
            for (quality in SCREENSHOT_JPEG_QUALITIES) {
                out.reset()
                if (!target.compress(Bitmap.CompressFormat.JPEG, quality, out)) continue
                if (out.size() in 1..MAX_SCREENSHOT_BYTES) {
                    return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                }
            }
            null
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { scaled?.recycle() }
            runCatching { source.recycle() }
        }
    }

    // endregion

    companion object {
        /** 截图最长边；同时也是观察画布的最长边，必须与 ScreenCoordinateSpace.MAX_DIMENSION 保持一致。 */
        const val TARGET_SCREENSHOT_MAX_DIM = ScreenCoordinateSpace.MAX_DIMENSION
        /** 首选 JPEG 质量；超过体积上限时按 [SCREENSHOT_JPEG_QUALITIES] 逐级降低。 */
        const val SCREENSHOT_JPEG_QUALITY = 68
        val SCREENSHOT_JPEG_QUALITIES = intArrayOf(68, 60, 52, 44, 36)
        const val MAX_SCREENSHOT_BYTES = 900 * 1024
    }
}