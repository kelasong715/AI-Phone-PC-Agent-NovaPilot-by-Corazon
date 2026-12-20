package com.novapilot.agent.core

/**
 * 一次触摸手势中单个触摸点的计划：从 (x, y) 开始，在 startMs 时按下并保持 durationMs。
 * 多个计划点可以拥有重叠的时间段，对应系统多指手势。
 */
data class GestureStrokePlan(
    val x: Int,
    val y: Int,
    val startMs: Long,
    val durationMs: Long
)

/**
 * 纯 Kotlin 的多点/多指手势排程器，不依赖 Android API，便于 JVM 单元测试。
 * AccessibilityDeviceController 只负责把 [GestureStrokePlan] 转成 GestureDescription。
 */
object GesturePlanner {
    const val MAX_GESTURE_DURATION_MS = 15_000L

    const val MIN_TAP_MS = 20L
    const val MAX_TAP_MS = 200L
    const val DEFAULT_MULTI_TAP_DURATION_MS = 45L
    const val DEFAULT_MULTI_TAP_INTERVAL_MS = 80L
    const val MIN_INTERVAL_MS = 20L
    const val MAX_INTERVAL_MS = 2_000L

    const val MULTI_TAP_MAX_POINTS = 10
    const val MULTI_TAP_MAX_TOTAL = 30
    const val MULTI_TAP_MAX_COUNT_PER_POINT = MULTI_TAP_MAX_TOTAL

    const val COMBO_MAX_HOLDS = 2
    const val COMBO_MAX_TAPS = 8
    const val COMBO_MAX_STROKES = 10
    const val DEFAULT_COMBO_TAP_INTERVAL_MS = 400L
    const val DEFAULT_COMBO_TAP_DURATION_MS = 50L

    data class MultiTapPlan(
        /** 按系统单次手势最大触摸点数拆分后的各个连续手势块，保留原始绝对时间。 */
        val chunks: List<List<GestureStrokePlan>>,
        val totalTaps: Int,
        val totalDurationMs: Long
    )

    data class ComboPlan(
        val strokes: List<GestureStrokePlan>,
        val totalTaps: Int,
        val maxHoldDurationMs: Long,
        val totalDurationMs: Long
    )

    fun planMultiTap(
        action: AgentAction.MultiTap,
        maxStrokesPerGesture: Int
    ): MultiTapPlan {
        val maxStrokes = maxStrokesPerGesture.coerceAtLeast(1)
        require(action.points.isNotEmpty()) { "multi_tap 需要至少一个点击坐标" }
        require(action.points.size <= MULTI_TAP_MAX_POINTS) {
            "multi_tap 最多支持 $MULTI_TAP_MAX_POINTS 组坐标"
        }
        val tapDuration = action.tapDurationMs.coerceIn(MIN_TAP_MS, MAX_TAP_MS)
        val flat = ArrayList<GestureStrokePlan>()
        var cursor = 0L
        for (point in action.points) {
            require(point.x >= 0 && point.y >= 0) { "multi_tap 坐标不能为负数" }
            require(point.count in 1..MULTI_TAP_MAX_COUNT_PER_POINT) {
                "multi_tap 每组点击次数需在 1..$MULTI_TAP_MAX_COUNT_PER_POINT 之间"
            }
            val count = point.count
            val interval = point.intervalMs.coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS)
            // 两次点击的开始时间至少留出 5ms 抬起间隔，保证是连续点击而不是同一瞬间重叠
            val step = maxOf(interval, tapDuration + 5L)
            repeat(count) {
                flat.add(GestureStrokePlan(point.x, point.y, cursor, tapDuration))
                cursor += step
            }
        }
        require(flat.size <= MULTI_TAP_MAX_TOTAL) {
            "multi_tap 总点击次数最多 $MULTI_TAP_MAX_TOTAL 次"
        }
        val totalDuration = flat.last().startMs + tapDuration
        require(totalDuration <= MAX_GESTURE_DURATION_MS) {
            "multi_tap 总时长超过 ${MAX_GESTURE_DURATION_MS}ms，请减少点击次数或缩短间隔"
        }
        val chunks = ArrayList<List<GestureStrokePlan>>()
        var index = 0
        while (index < flat.size) {
            val end = minOf(flat.size, index + maxStrokes)
            chunks.add(flat.subList(index, end).toList())
            index = end
        }
        return MultiTapPlan(chunks = chunks, totalTaps = flat.size, totalDurationMs = totalDuration)
    }

    fun planCombo(
        action: AgentAction.Combo,
        maxStrokesPerGesture: Int
    ): ComboPlan {
        require(action.holds.isNotEmpty()) { "combo 需要至少一个按住点（holds）" }
        require(action.taps.isNotEmpty()) { "combo 需要至少一个点击目标（taps）" }
        require(action.holds.size <= COMBO_MAX_HOLDS) {
            "combo 最多支持 $COMBO_MAX_HOLDS 个按住点"
        }
        val maxStrokes = maxStrokesPerGesture.coerceAtLeast(1)
        val totalTaps = action.taps.sumOf { it.count }
        require(totalTaps in 1..COMBO_MAX_TAPS) {
            "combo 总点击次数需在 1..$COMBO_MAX_TAPS 之间"
        }
        require(action.holds.size + totalTaps <= maxStrokes) {
            "当前设备单次组合手势最多 $maxStrokes 个触摸点，请减少按住点或点击次数"
        }

        val strokes = ArrayList<GestureStrokePlan>(action.holds.size + totalTaps)
        var totalDuration = 0L
        var maxHoldDuration = 0L

        for (hold in action.holds) {
            require(hold.x >= 0 && hold.y >= 0) { "combo 按住坐标不能为负数" }
            val duration = hold.durationMs.coerceIn(100L, MAX_GESTURE_DURATION_MS)
            strokes.add(GestureStrokePlan(hold.x, hold.y, 0L, duration))
            maxHoldDuration = maxOf(maxHoldDuration, duration)
            totalDuration = maxOf(totalDuration, duration)
        }

        val tapDuration = action.tapDurationMs.coerceIn(MIN_TAP_MS, MAX_TAP_MS)
        for (tap in action.taps) {
            require(tap.x >= 0 && tap.y >= 0) { "combo 点击坐标不能为负数" }
            require(tap.count in 1..COMBO_MAX_TAPS) {
                "combo 单个点击目标的次数需在 1..$COMBO_MAX_TAPS 之间"
            }
            val interval = tap.intervalMs.coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS)
            val start = tap.startMs.coerceIn(0L, MAX_GESTURE_DURATION_MS)
            val step = maxOf(interval, tapDuration + 10L)
            var tapStart = start
            repeat(tap.count) {
                val end = tapStart + tapDuration
                require(end <= MAX_GESTURE_DURATION_MS) {
                    "combo 总时长超过 ${MAX_GESTURE_DURATION_MS}ms，请缩短按住时间、减少点击次数或提前开始"
                }
                strokes.add(GestureStrokePlan(tap.x, tap.y, tapStart, tapDuration))
                totalDuration = maxOf(totalDuration, end)
                tapStart += step
            }
        }
        require(totalDuration <= MAX_GESTURE_DURATION_MS) {
            "combo 总时长超过 ${MAX_GESTURE_DURATION_MS}ms，请缩短按住时间、减少点击次数或提前开始"
        }
        return ComboPlan(
            strokes = strokes,
            totalTaps = totalTaps,
            maxHoldDurationMs = maxHoldDuration,
            totalDurationMs = totalDuration
        )
    }
}