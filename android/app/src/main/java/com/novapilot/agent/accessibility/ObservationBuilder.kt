package com.novapilot.agent.accessibility

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.novapilot.agent.core.ScreenElement
import java.util.ArrayDeque
import kotlin.math.max

/**
 * 把 AccessibilityNodeInfo 树压缩成给模型看的精简控件列表。
 * v1.7.0 对齐 Windows：BFS 广度优先遍历 + 交互控件优先排序，避免深度优先时左侧深层分支占满名额，
 * 导致右侧的「确定 / 发送 / 保存」等关键按钮没有出现在观察里；同时保留禁用标记。
 */
object ObservationBuilder {
    const val MAX_ELEMENTS = 90
    private const val MAX_VISITED = 900
    private const val MAX_DEPTH = 40
    private const val MAX_LABEL_CHARS = 90

    private data class Candidate(
        val priority: Int,
        val order: Int,
        val element: ScreenElement
    )

    fun collectElements(
        root: AccessibilityNodeInfo?,
        ownPackage: String,
        screenWidth: Int,
        screenHeight: Int,
        maxElements: Int = MAX_ELEMENTS
    ): List<ScreenElement> {
        if (root == null) return emptyList()
        val primary = ArrayList<Candidate>()
        val fallbackClickable = ArrayList<Candidate>()
        val seenLabels = ArrayList<Pair<String, Rect>>()
        var visited = 0
        var order = 0

        // 广度优先：同层从左到右先看到，深层的列表项不会挤掉顶部的关键按钮
        val queue = ArrayDeque<NodeDepth>()
        queue.addLast(NodeDepth(root, 0))
        while (queue.isNotEmpty() && visited < MAX_VISITED && primary.size < maxElements * 4) {
            val (node, depth) = queue.removeFirst()
            visited++
            if (depth > MAX_DEPTH) continue
            val pkg = node.packageName?.toString()
            if (pkg == ownPackage) {
                // 自身应用界面不进入观察（与旧逻辑一致：整棵子树跳过）
                continue
            }
            if (depth < MAX_DEPTH) {
                for (i in 0 until node.childCount) {
                    val child = try {
                        node.getChild(i)
                    } catch (_: Throwable) {
                        null
                    }
                    if (child != null) queue.addLast(NodeDepth(child, depth + 1))
                }
            }
            if (!node.isVisibleToUser) continue
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            if (!isUsableBounds(bounds, screenWidth, screenHeight)) continue

            val desc = clean(node.contentDescription)
            val hint = clean(node.hintText)
            val className = node.className?.toString().orEmpty()
            val editable = node.isEditable || className.contains("EditText", ignoreCase = true) ||
                className.contains("AutoCompleteTextView", ignoreCase = true)
            val enabled = node.isEnabled
            val password = node.isPassword
            val clickable = node.isClickable
            val longClickable = node.isLongClickable
            val scrollable = node.isScrollable
            // 密码框绝不读取也不把真实内容交给模型，只用描述/提示或占位文案标识
            val text = if (password) "" else clean(node.text)
            val label = if (password) {
                desc.ifBlank { hint }.ifBlank { "密码输入框" }
            } else {
                text.ifBlank { desc }.ifBlank { if (editable) hint else "" }
            }

            val strong = label.isNotBlank() || editable || password
            if (strong) {
                val element = ScreenElement(
                    index = 0,
                    text = truncate(label).ifBlank { null },
                    description = if (desc.isNotBlank() && desc != label) truncate(desc) else null,
                    hint = if (hint.isNotBlank() && hint != label) truncate(hint) else null,
                    clickable = clickable,
                    editable = editable,
                    scrollable = scrollable,
                    focused = node.isFocused,
                    password = password,
                    enabled = enabled,
                    className = className.substringAfterLast('.'),
                    bounds = bounds.toIntBounds()
                )
                if (!isDuplicate(seenLabels, label, bounds)) {
                    if (label.isNotBlank()) seenLabels.add(normalizeLabel(label) to Rect(bounds))
                    // 交互控件（可点击/可输入/可滚动）优先，其次是有简短文字的关键信息行
                    val interactive = clickable || longClickable || editable || password || scrollable
                    val priority = if (interactive) {
                        1000 - depth * 8 +
                            (if (label.isNotBlank()) 120 else 0) +
                            (if (enabled) 20 else -60) +
                            (if (editable || password) 50 else 0) +
                            (if (clickable) 40 else 0) -
                            (if (enabled) 0 else 120)
                    } else {
                        200 - depth * 6 +
                            (if (label.isNotBlank() && label.length <= 16) 30 else 0) -
                            (if (enabled) 0 else 50)
                    }
                    primary.add(Candidate(priority, order++, element))
                }
            } else if (clickable || longClickable) {
                if (fallbackClickable.size < MAX_ELEMENTS) {
                    val priority = 80 - depth * 4 + (if (enabled) 0 else -50)
                    fallbackClickable.add(
                        Candidate(
                            priority,
                            order++,
                            ScreenElement(
                                index = 0,
                                text = null,
                                description = null,
                                hint = null,
                                clickable = clickable,
                                editable = false,
                                scrollable = scrollable,
                                focused = false,
                                password = false,
                                enabled = enabled,
                                className = className.substringAfterLast('.'),
                                bounds = bounds.toIntBounds()
                            )
                        )
                    )
                }
            }
        }

        val ranked = primary.sortedWith(
            compareByDescending<Candidate> { it.priority }.thenBy { it.order }
        ).take(maxElements)
        if (ranked.isNotEmpty()) {
            return ranked.mapIndexed { idx, candidate -> candidate.element.copy(index = idx) }
        }

        // 纯图标/自绘界面：退而给出可点击控件的坐标，至少让模型有可操作目标。
        val fallbackRanked = fallbackClickable.sortedWith(
            compareByDescending<Candidate> { it.priority }.thenBy { it.order }
        ).take(24)
        return fallbackRanked.mapIndexed { idx, candidate ->
            candidate.element.copy(index = idx, text = "可点击控件")
        }
    }

    private fun isDuplicate(seen: List<Pair<String, Rect>>, label: String, bounds: Rect): Boolean {
        val key = normalizeLabel(label)
        if (key.isEmpty()) return false
        for ((seenKey, seenBounds) in seen) {
            if (seenKey != key) continue
            if (Rect.intersects(seenBounds, bounds) &&
                (seenBounds.contains(bounds) || bounds.contains(seenBounds))
            ) {
                return true
            }
        }
        return false
    }

    private fun normalizeLabel(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            if (!ch.isWhitespace()) sb.append(ch.lowercaseChar())
        }
        return sb.toString()
    }

    private fun clean(value: CharSequence?): String {
        if (value == null) return ""
        return value.toString().replace(Regex("\\s+"), " ").trim()
    }

    private fun truncate(value: String): String {
        if (value.length <= MAX_LABEL_CHARS) return value
        return value.take(MAX_LABEL_CHARS - 1) + "…"
    }

    private fun isUsableBounds(bounds: Rect, screenWidth: Int, screenHeight: Int): Boolean {
        if (bounds.width() <= 0 || bounds.height() <= 0) return false
        if (bounds.right <= 0 || bounds.bottom <= 0) return false
        if (bounds.left >= screenWidth || bounds.top >= screenHeight) return false
        val visibleWidth = minOf(bounds.right, screenWidth) - max(bounds.left, 0)
        val visibleHeight = minOf(bounds.bottom, screenHeight) - max(bounds.top, 0)
        return visibleWidth > 0 && visibleHeight > 0
    }

    private fun Rect.toIntBounds(): com.novapilot.agent.core.IntBounds =
        com.novapilot.agent.core.IntBounds(left, top, right, bottom)

    private data class NodeDepth(val node: AccessibilityNodeInfo, val depth: Int)
}