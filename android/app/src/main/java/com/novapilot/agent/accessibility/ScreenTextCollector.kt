package com.novapilot.agent.accessibility

import android.view.accessibility.AccessibilityNodeInfo

/**
 * 读取当前前台窗口里可见的短文本（联系人名、会话标题、按钮名、应用名等），
 * 供 [com.novapilot.agent.core.ScreenContextCorrector] 对语音识别结果做同音纠错，
 * 例如微信联系人页显示「李嘉」时，把「找到一家」纠正为「找到李嘉」。
 *
 * 只在无障碍服务已连接时生效；遍历节点数量有上限，避免在复杂页面里卡顿。
 */
object ScreenTextCollector {

    fun collectActiveScreen(maxTexts: Int = 120): List<String> {
        val service = NovaAccessibilityService.instance ?: return emptyList()
        val root = runCatching { service.rootInActiveWindow }.getOrNull() ?: return emptyList()
        val out = LinkedHashSet<String>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_NODES && out.size < maxTexts) {
            val node = queue.removeFirst()
            visited += 1
            runCatching {
                if (node.isVisibleToUser) {
                    addCandidate(out, node.text?.toString())
                    addCandidate(out, node.contentDescription?.toString())
                    addCandidate(out, node.hintText?.toString())
                }
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: continue
                    queue.add(child)
                }
            }
        }
        return out.toList()
    }

    private fun addCandidate(out: MutableSet<String>, raw: String?) {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return
        // 只保留短标签（姓名/按钮/标题），长段落既没用又浪费匹配时间。
        if (text.length in 1..MAX_TEXT_LENGTH && text.any { it in '\u4e00'..'\u9fff' || it.isLetterOrDigit() }) {
            out.add(text)
        }
        // 一段文本里包含多个候选（例如「李嘉, 你好」）时拆出短词。
        if (text.length <= 16) {
            text.split(Regex("[\\s,，。.!！?？:：;；/\\\\|·•\\-—()（）\\[\\]【】\"“”'‘’]+"))
                .forEach { part ->
                    val clean = part.trim()
                    if (clean.length in 2..8) out.add(clean)
                }
        }
    }

    private const val MAX_NODES = 600
    private const val MAX_TEXT_LENGTH = 12
}