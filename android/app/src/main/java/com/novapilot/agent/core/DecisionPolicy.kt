package com.novapilot.agent.core

import java.security.MessageDigest
import java.util.Base64
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class ClickOptimization(
    val action: AgentAction,
    val adjusted: Boolean,
    val note: String?
)

data class LoopGuardResult(
    val blocked: Boolean,
    val warning: String?,
    val feedback: String?
)

/**
 * v1.7.0 决策辅助：把「怎么点、停多久、什么时候判定为打转」从提示词约定变成确定性的程序规则。
 * 规则与 Windows 端 DecisionPolicy 对齐，并适配 Android 无障碍控件与手势动作。
 */
object DecisionPolicy {
    /** 落点不在任何控件内但与控件边缘相距不超过该值（画布像素）时，自动校准到该控件中心。 */
    const val AUTO_SNAP_MAX_DISTANCE = 18

    private data class LabeledTarget(
        val label: String,
        val bounds: IntBounds,
        val enabled: Boolean
    ) {
        val centerX: Int get() = bounds.centerX
        val centerY: Int get() = bounds.centerY
        val area: Long get() = bounds.width.toLong().coerceAtLeast(0) * bounds.height.toLong().coerceAtLeast(0)
        fun contains(x: Int, y: Int): Boolean =
            bounds.width > 0 && bounds.height > 0 &&
                x >= bounds.left && y >= bounds.top && x < bounds.right && y < bounds.bottom
    }

    private fun labelOf(element: ScreenElement): String =
        element.text?.trim().orEmpty().ifBlank { element.description?.trim().orEmpty() }
            .ifBlank { element.hint?.trim().orEmpty() }

    private fun targets(observation: ScreenObservation?): List<LabeledTarget> {
        val elements = observation?.elements.orEmpty()
        val result = ArrayList<LabeledTarget>(elements.size)
        for (el in elements) {
            val label = labelOf(el)
            if (label.isBlank()) continue
            val b = el.bounds
            if (b.width <= 0 || b.height <= 0) continue
            result.add(LabeledTarget(label, b, el.enabled))
        }
        return result
    }

    private fun distanceTo(target: LabeledTarget, x: Int, y: Int): Double {
        if (target.contains(x, y)) return 0.0
        val b = target.bounds
        val dx = when {
            x < b.left -> (b.left - x).toDouble()
            x >= b.right -> (x - (b.right - 1)).toDouble()
            else -> 0.0
        }
        val dy = when {
            y < b.top -> (b.top - y).toDouble()
            y >= b.bottom -> (y - (b.bottom - 1)).toDouble()
            else -> 0.0
        }
        return sqrt(dx * dx + dy * dy)
    }

    private fun nearestEnabledTarget(targets: List<LabeledTarget>, x: Int, y: Int): Pair<LabeledTarget, Double>? {
        var best: LabeledTarget? = null
        var bestDist = Double.MAX_VALUE
        var bestArea = Long.MAX_VALUE
        for (target in targets) {
            if (!target.enabled) continue
            val dist = distanceTo(target, x, y)
            if (dist > AUTO_SNAP_MAX_DISTANCE) continue
            if (dist < bestDist - 0.001 || (abs(dist - bestDist) <= 0.001 && target.area < bestArea)) {
                best = target
                bestDist = dist
                bestArea = target.area
            }
        }
        val winner = best ?: return null
        return winner to bestDist
    }

    /**
     * 点击自动校准：如果落点没有落在任何可见控件内，但与某个已命名、未禁用的控件边缘相距很近，
     * 就把坐标校准到该控件中心，减少「差几像素没点到」的情况。
     * 已经在控件内部的点击（例如拖动条、画布具体位置）保持原样，不擅自移动。
     */
    fun optimizeClick(action: AgentAction, observation: ScreenObservation?): ClickOptimization {
        if (observation == null) return ClickOptimization(action, false, null)
        val coordW = max(1, observation.width)
        val coordH = max(1, observation.height)
        val list = targets(observation)
        if (list.isEmpty()) return ClickOptimization(action, false, null)

        fun optimizePoint(x: Int, y: Int): Triple<Int, Int, String?> {
            if (x < 0 || y < 0 || x >= coordW || y >= coordH) return Triple(x, y, null)
            // 已经落在任意已命名控件上（包括禁用控件）：尊重原始落点
            if (list.any { it.contains(x, y) }) return Triple(x, y, null)
            val nearest = nearestEnabledTarget(list, x, y) ?: return Triple(x, y, null)
            val (target, dist) = nearest
            val cx = target.centerX.coerceIn(0, coordW - 1)
            val cy = target.centerY.coerceIn(0, coordH - 1)
            if (cx == x && cy == y) return Triple(x, y, null)
            val rounded = max(1, dist.roundToInt())
            val note = "落点 ($x, $y) 距控件「${target.label.take(24)}」边缘仅 $rounded 像素，已自动校准到控件中心 ($cx, $cy)"
            return Triple(cx, cy, note)
        }

        return when (action) {
            is AgentAction.Tap -> {
                val (nx, ny, note) = optimizePoint(action.x, action.y)
                if (note == null) ClickOptimization(action, false, null)
                else ClickOptimization(action.copy(x = nx, y = ny), true, note)
            }

            is AgentAction.MultiTap -> {
                val notes = ArrayList<String>()
                val updated = action.points.map { point ->
                    val (nx, ny, note) = optimizePoint(point.x, point.y)
                    if (note != null) notes.add(note)
                    if (nx != point.x || ny != point.y) point.copy(x = nx, y = ny) else point
                }
                if (notes.isEmpty()) ClickOptimization(action, false, null)
                else {
                    val first = notes.first()
                    val suffix = if (notes.size > 1) "（共校准 ${notes.size} 处）" else ""
                    ClickOptimization(action.copy(points = updated), true, first + suffix)
                }
            }

            else -> ClickOptimization(action, false, null)
        }
    }

    /** 点击落点反馈：优先给出命中的最小控件；未命中时给出 80 像素内最近控件及中心坐标。 */
    fun describeClickTarget(elements: List<ScreenElement>, x: Int, y: Int): String {
        val list = ArrayList<LabeledTarget>()
        for (el in elements) {
            val label = labelOf(el)
            if (label.isBlank()) continue
            val b = el.bounds
            if (b.width <= 0 || b.height <= 0) continue
            list.add(LabeledTarget(label, b, el.enabled))
        }
        if (list.isEmpty()) {
            return "落点未命中已列出的控件（当前观察没有控件信息，请结合下一张截图确认）"
        }

        val hit = list.filter { it.contains(x, y) }.minByOrNull { it.area }
        if (hit != null) {
            return if (hit.enabled) {
                "落点命中控件「${hit.label.take(24)}」"
            } else {
                "落点命中控件「${hit.label.take(24)}」（该控件当前为禁用状态，点击可能无效）"
            }
        }

        var nearest: LabeledTarget? = null
        var nearestDist = Double.MAX_VALUE
        for (target in list) {
            if (!target.enabled) continue
            val dist = distanceTo(target, x, y)
            if (dist < nearestDist) {
                nearestDist = dist
                nearest = target
            }
        }
        if (nearest != null && nearestDist <= 80.0) {
            return "落点未命中控件（最近控件「${nearest.label.take(24)}」中心(${nearest.centerX},${nearest.centerY})，" +
                "相距 ${nearestDist.roundToInt()} 像素；可优先用 tap_text 或改点其中心）"
        }
        return "落点未命中已列出的控件（可能点在空白处、图标或自绘区域，请核对下一张截图）"
    }

    /** 动作执行后的推荐最低停顿；用户设置的步进间隔作为下限。 */
    fun settleDelayMs(action: AgentAction, configuredMinMs: Long): Long {
        val min = when (action) {
            is AgentAction.OpenApp -> 800L
            is AgentAction.OpenUrl -> 900L
            is AgentAction.Tap -> 160L
            is AgentAction.LongPress -> 180L
            is AgentAction.MultiTap -> 180L
            is AgentAction.Combo -> 180L
            is AgentAction.TapText -> 180L
            is AgentAction.Annotate -> 40L
            is AgentAction.TypeText -> 100L
            AgentAction.ClearText -> 100L
            is AgentAction.Swipe -> 80L
            is AgentAction.Scroll -> 180L
            AgentAction.PressBack, AgentAction.PressHome, AgentAction.PressRecents -> 140L
            AgentAction.Notifications, AgentAction.QuickSettings -> 180L
            else -> 0L
        }
        return maxOf(maxOf(0L, configuredMinMs), min)
    }

    /** 动作签名：用于识别完全相同的重复动作。 */
    fun actionSignature(action: AgentAction): String = action.toString()

    /**
     * 界面指纹：同时纳入当前应用/包名、控件树与截图哈希（有截图时）。
     * 网页滚动、游戏画面变化时即使控件树不变，截图哈希变化也能正确识别为「界面已变化」。
     */
    fun uiFingerprint(observation: ScreenObservation?): String? {
        if (observation == null) return null
        val elements = observation.elements
        val shotBase64 = observation.screenshotBase64?.takeIf { it.isNotBlank() }
        val shotHash = shotBase64?.let { b64 ->
            val bytes = runCatching { Base64.getDecoder().decode(b64) }.getOrElse { b64.toByteArray(Charsets.UTF_8) }
            sha256Hex(bytes)
        }
        if (elements.isEmpty() && shotHash == null) return null

        val sb = StringBuilder()
        sb.append("app:").append(observation.packageName).append('|').append(observation.appLabel).append('\n')
        if (elements.isNotEmpty()) {
            sb.append("ui:\n")
            elements.forEach { el ->
                sb.append(el.text.orEmpty()).append('~')
                    .append(el.description.orEmpty()).append('~')
                    .append(el.hint.orEmpty()).append('~')
                    .append(el.bounds.left).append(',').append(el.bounds.top).append(',')
                    .append(el.bounds.right).append(',').append(el.bounds.bottom).append('~')
                    .append(if (el.clickable) '1' else '0')
                    .append(if (el.editable) '1' else '0')
                    .append(if (el.scrollable) '1' else '0')
                    .append(if (el.focused) '1' else '0')
                    .append(if (el.password) '1' else '0')
                    .append(if (el.enabled) '1' else '0')
                    .append('~').append(el.className.orEmpty())
                    .append('\n')
            }
        }
        if (shotHash != null) sb.append("shot:").append(shotHash)
        return sha256Hex(sb.toString().toByteArray(Charsets.UTF_8))
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }
}

/**
 * 循环/重复动作保护：相同动作在失败或界面无变化后连续第 3 次出现时直接阻止执行；
 * 第 2 次给出警告；A→B→A→B 循环给出提醒。
 */
class DecisionLoopGuard {
    private var lastSignature: String = ""
    private var sameCount: Int = 0
    private val history = ArrayList<String>()

    fun inspect(action: AgentAction, lastAttemptBad: Boolean): LoopGuardResult {
        if (!action.isDeviceAction()) return LoopGuardResult(false, null, null)
        val sig = DecisionPolicy.actionSignature(action)
        if (sig == lastSignature) {
            sameCount++
        } else {
            lastSignature = sig
            sameCount = 1
        }

        if (sameCount >= REPEAT_BLOCK_THRESHOLD && lastAttemptBad) {
            return LoopGuardResult(
                blocked = true,
                warning = null,
                feedback = "决策保护：同一个动作「${action.summary()}」已经连续 ${sameCount - 1} 次没有产生预期效果，" +
                    "本次已阻止重复执行。请立刻换一种做法：改用 tap_text 按文字点击、改点控件的中心坐标、" +
                    "滚动查找、按返回键，或调用 ask_user；不要原样再试。"
            )
        }

        var warning: String? = null
        if (sameCount >= 2 && lastAttemptBad) {
            warning = "【重复动作提醒】你上一次执行了相同动作「${action.summary()}」，但失败或界面没有变化" +
                "（同一操作已连续失败 $sameCount 次）。再次原样执行大概率仍然无效；" +
                "如果这次还无效，程序会直接阻止第 ${sameCount + 1} 次重复，不要继续重复，请准备改换方式。"
        }

        if (history.size >= 2) {
            val seq = ArrayList<String>(history.takeLast(5))
            seq.add(sig)
            if (seq.size >= 4) {
                val tail = seq.takeLast(4)
                if (tail[0] == tail[2] && tail[1] == tail[3]) {
                    val cycle = "检测到你正在重复一组两步循环操作（A→B→A→B…）。如果界面没有按预期推进，" +
                        "请停止循环、重新分析目标并换一条路径；不要继续重复同样的两步。"
                    warning = if (warning == null) cycle else warning + "\n" + cycle
                }
            }
        }
        return LoopGuardResult(blocked = false, warning = warning, feedback = null)
    }

    fun record(action: AgentAction) {
        if (!action.isDeviceAction()) return
        history.add(DecisionPolicy.actionSignature(action))
        while (history.size > MAX_HISTORY) history.removeAt(0)
    }

    fun reset() {
        lastSignature = ""
        sameCount = 0
        history.clear()
    }

    companion object {
        const val REPEAT_BLOCK_THRESHOLD = 3
        private const val MAX_HISTORY = 8
    }
}