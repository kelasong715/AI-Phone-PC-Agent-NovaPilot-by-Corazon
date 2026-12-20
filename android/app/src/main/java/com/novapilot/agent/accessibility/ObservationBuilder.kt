package com.novapilot.agent.accessibility

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.novapilot.agent.core.ScreenElement
import java.util.ArrayDeque
import kotlin.math.max

/** 把 AccessibilityNodeInfo 树压缩成给模型看的精简控件列表。 */
object ObservationBuilder {
    const val MAX_ELEMENTS = 90
    private const val MAX_VISITED = 900
    private const val MAX_DEPTH = 40
    private const val MAX_LABEL_CHARS = 90

    fun collectElements(
        root: AccessibilityNodeInfo?,
        ownPackage: String,
        screenWidth: Int,
        screenHeight: Int,
        maxElements: Int = MAX_ELEMENTS
    ): List<ScreenElement> {
        if (root == null) return emptyList()
        val primary = ArrayList<ScreenElement>()
        val fallbackClickable = ArrayList<ScreenElement>()
        val seenLabels = ArrayList<Pair<String, Rect>>()
        var visited = 0

        val stack = ArrayDeque<NodeDepth>()
        stack.addLast(NodeDepth(root, 0))
        while (stack.isNotEmpty() && primary.size < maxElements && visited < MAX_VISITED) {
            val (node, depth) = stack.removeLast()
            visited++
            if (depth > MAX_DEPTH) continue
            val pkg = node.packageName?.toString()
            if (pkg == ownPackage) continue
            if (!node.isVisibleToUser) continue
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            if (!isUsableBounds(bounds, screenWidth, screenHeight)) continue

            val desc = clean(node.contentDescription)
            val hint = clean(node.hintText)
            val className = node.className?.toString().orEmpty()
            val editable = node.isEditable || className.contains("EditText", ignoreCase = true) ||
                className.contains("AutoCompleteTextView", ignoreCase = true)
            val password = node.isPassword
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
                    index = primary.size,
                    text = truncate(label).ifBlank { null },
                    description = if (desc.isNotBlank() && desc != label) truncate(desc) else null,
                    hint = if (hint.isNotBlank() && hint != label) truncate(hint) else null,
                    clickable = node.isClickable,
                    editable = editable,
                    scrollable = node.isScrollable,
                    focused = node.isFocused,
                    password = password,
                    className = className.substringAfterLast('.'),
                    bounds = bounds.toIntBounds()
                )
                if (!isDuplicate(seenLabels, label, bounds)) {
                    if (label.isNotBlank()) seenLabels.add(normalizeLabel(label) to Rect(bounds))
                    primary.add(element)
                }
            } else if (node.isClickable || node.isLongClickable) {
                if (fallbackClickable.size < MAX_ELEMENTS) {
                    fallbackClickable.add(
                        ScreenElement(
                            index = 0,
                            text = null,
                            description = null,
                            hint = null,
                            clickable = node.isClickable,
                            editable = false,
                            scrollable = node.isScrollable,
                            focused = false,
                            password = false,
                            className = className.substringAfterLast('.'),
                            bounds = bounds.toIntBounds()
                        )
                    )
                }
            }

            if (depth < MAX_DEPTH) {
                for (i in node.childCount - 1 downTo 0) {
                    val child = try {
                        node.getChild(i)
                    } catch (_: Throwable) {
                        null
                    }
                    if (child != null) stack.addLast(NodeDepth(child, depth + 1))
                }
            }
        }

        val result = ArrayList<ScreenElement>(primary.size + minOf(fallbackClickable.size, 20))
        result.addAll(primary.take(maxElements))
        if (result.isEmpty()) {
            // 纯图标/自绘界面：退而给出可点击控件的坐标，至少让模型有可操作目标。
            fallbackClickable.take(24).forEachIndexed { idx, element ->
                result.add(element.copy(index = idx, text = "可点击控件"))
            }
        }
        return result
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