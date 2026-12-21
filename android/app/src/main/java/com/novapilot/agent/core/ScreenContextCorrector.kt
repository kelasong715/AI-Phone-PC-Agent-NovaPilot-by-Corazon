package com.novapilot.agent.core

import android.os.Build

/**
 * 按当前屏幕内容纠正语音识别的同音错字（v1.8.5）：
 * 语音识别只靠声音，遇到人名/联系人名很容易把「李嘉」听成「一家」。这里把当前屏幕上
 * 可见的短文本（联系人名、标题、按钮等）当候选词，只在「动作/联系人语境」附近做
 * 同音或拼音编辑距离 ≤ 1 的替换，既能把「找到一家」改成「找到李嘉」，又不会大范围
 * 乱改普通句子。
 *
 * 纯 Kotlin 逻辑，拼音转换函数可注入，方便单元测试。
 */
object ScreenContextCorrector {

    data class Correction(val original: String, val corrected: String, val from: String, val to: String)

    data class Result(val text: String, val corrections: List<Correction> = emptyList()) {
        val changed: Boolean get() = corrections.isNotEmpty()
    }

    private val ACTION_BEFORE = listOf(
        "找到", "找一下", "查找", "查一下", "搜索", "搜一下", "打开", "点开", "点击", "点一下", "点",
        "进入", "给", "发给", "跟", "和", "联系", "呼叫", "打给", "拨给", "切到", "切换到", "选择", "选",
        "问", "告诉", "回复", "关注", "查看"
    )
    private val ACTION_AFTER = listOf(
        "发消息", "发信息", "发条消息", "发一条消息", "聊天", "对话框", "对话", "主页", "朋友圈", "电话",
        "语音", "视频", "转账", "红包", "备注", "名片", "详情", "聊天记录", "公众号", "小程序", "打", "说", "问"
    )
    /** 常见界面词，不作为纠错目标，避免把普通短语改成「发送」「返回」等按钮。 */
    private val STOP_CANDIDATES = setOf(
        "返回", "取消", "确定", "确认", "发送", "完成", "编辑", "保存", "删除", "更多", "搜索", "添加", "设置",
        "关闭", "打开", "消息", "联系人", "通讯录", "发现", "我的", "首页", "全部", "最近", "新建", "选择",
        "按住", "说话", "输入", "按住说话", "表情", "加号", "菜单", "列表"
    )
    /** 「一家店」「一家餐厅」这类量词短语不按联系人名纠错。 */
    private const val MEASURE_FIRST_CHARS = "店餐饭公医学校超咖酒银馆家个位只条张件次种些点下"

    /**
     * @param text 语音识别出的原始文本（partial 或 final）
     * @param screenTexts 当前屏幕可见短文本
     * @param pinyin 可选拼音转换函数（返回纯小写字母，无空格/声调）；默认使用系统 ICU Han-Latin
     */
    fun correct(
        text: String,
        screenTexts: List<String>,
        pinyin: ((String) -> String)? = null
    ): Result {
        if (text.isBlank() || screenTexts.isEmpty()) return Result(text)
        val toPinyin = pinyin ?: { raw -> platformPinyin(raw) }
        val candidates = extractCandidates(screenTexts)
        if (candidates.isEmpty()) return Result(text)

        val translated = candidates.map { term ->
            val py = runCatching { toPinyin(term) }.getOrDefault("")
            Candidate(term, py)
        }.filter { it.pinyin.isNotEmpty() }
        if (translated.isEmpty()) return Result(text)

        val candidateSet = translated.map { it.term }.toSet()
        val byLength = translated.groupBy { it.term.length }
        val maxCandidateLength = byLength.keys.maxOrNull() ?: return Result(text)

        val out = StringBuilder()
        val corrections = ArrayList<Correction>()
        val pinyinCache = HashMap<String, String>()
        var pos = 0
        while (pos < text.length) {
            val ch = text[pos]
            if (!isCjk(ch)) {
                out.append(ch)
                pos += 1
                continue
            }
            var replaced: Candidate? = null
            var replacedSpan: String? = null
            var replacedLength = 0
            val maxLen = minOf(maxCandidateLength, 8, text.length - pos)
            var len = maxLen
            while (len >= 2 && replaced == null) {
                if (pos + len > text.length) {
                    len -= 1
                    continue
                }
                val span = text.substring(pos, pos + len)
                if (span.any { !isCjk(it) } || span in candidateSet || span in STOP_CANDIDATES) {
                    len -= 1
                    continue
                }
                val list = byLength[len] ?: emptyList()
                if (list.isEmpty()) {
                    len -= 1
                    continue
                }
                val before = text.substring(maxOf(0, pos - 4), pos)
                val after = text.substring(minOf(text.length, pos + len), minOf(text.length, pos + len + 4))
                if (!isActionContext(before, after, span)) {
                    len -= 1
                    continue
                }
                val spanPinyin = pinyinCache.getOrPut(span) {
                    runCatching { toPinyin(span) }.getOrDefault("")
                }
                if (spanPinyin.isNotEmpty()) {
                    var best: Candidate? = null
                    var bestDistance = Int.MAX_VALUE
                    for (candidate in list) {
                        if (candidate.pinyin == spanPinyin) {
                            best = candidate
                            bestDistance = 0
                            break
                        }
                        val maxDistance = maxDistanceFor(spanPinyin.length)
                        val d = levenshtein(spanPinyin, candidate.pinyin, maxDistance)
                        if (d <= maxDistance && d < bestDistance) {
                            best = candidate
                            bestDistance = d
                        }
                    }
                    if (best != null) {
                        replaced = best
                        replacedSpan = span
                        replacedLength = len
                    }
                }
                len -= 1
            }
            if (replaced != null && replacedSpan != null) {
                out.append(replaced.term)
                corrections.add(Correction(text, text.replaceRange(pos, pos + replacedLength, replaced.term), replacedSpan, replaced.term))
                pos += replacedLength
            } else {
                out.append(ch)
                pos += 1
            }
        }
        return if (corrections.isEmpty()) Result(text) else Result(out.toString(), corrections)
    }

    /** 从屏幕原文中提取适合做纠错候选的短词。 */
    fun extractCandidates(screenTexts: List<String>): List<String> {
        val out = LinkedHashSet<String>()
        val cjkChunk = Regex("[\\u4e00-\\u9fff]{2,8}")
        for (raw in screenTexts) {
            val text = raw.trim()
            if (text.length > 24) continue
            // 整段短标签（如「李嘉」「李嘉 微信」）先保留其中的中文块
            if (text.length in 2..8 && text.all { it in '\u4e00'..'\u9fff' }) {
                out.add(text)
            }
            cjkChunk.findAll(text).forEach { m ->
                val chunk = m.value
                if (chunk.length in 2..8) out.add(chunk)
                // 4 字以上的中文标题再切出 2～4 字子串，方便匹配联系人名
                if (chunk.length > 4) {
                    for (start in chunk.indices) {
                        for (len in 2..4) {
                            val end = start + len
                            if (end <= chunk.length) out.add(chunk.substring(start, end))
                        }
                    }
                }
            }
        }
        return out.filter { it.length in 2..8 && it !in STOP_CANDIDATES }
    }

    private fun isActionContext(before: String, after: String, span: String): Boolean {
        val nearBefore = before.takeLast(4)
        val nearAfter = after.take(4)
        val hasContext = ACTION_BEFORE.any { nearBefore.contains(it) } || ACTION_AFTER.any { nearAfter.startsWith(it) || nearAfter.contains(it) }
        if (!hasContext) return false
        // 过滤「找到一家店」「打开一家餐厅」这类量词短语
        if (span.startsWith("一") && nearAfter.isNotEmpty() && nearAfter[0] in MEASURE_FIRST_CHARS) return false
        return true
    }

    private fun maxDistanceFor(pinyinLength: Int): Int = when {
        pinyinLength <= 4 -> 1
        pinyinLength <= 7 -> 2
        else -> 2
    }

    private fun isCjk(ch: Char): Boolean = ch in '\u3400'..'\u9fff'

    /** 带上限的编辑距离；超过上限立即返回上限 + 1。 */
    internal fun levenshtein(a: String, b: String, limit: Int): Int {
        if (a == b) return 0
        if (kotlin.math.abs(a.length - b.length) > limit) return limit + 1
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            var rowMin = cur[0]
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                if (cur[j] < rowMin) rowMin = cur[j]
            }
            if (rowMin > limit) return limit + 1
            val tmp = prev
            prev = cur
            cur = tmp
        }
        return prev[b.length]
    }

    private data class Candidate(val term: String, val pinyin: String)

    /** API 29+ 使用系统 ICU 的 Han-Latin 转写；不可用时返回空字符串（自动跳过纠错，不影响识别）。 */
    private fun platformPinyin(raw: String): String {
        if (Build.VERSION.SDK_INT < 29) return ""
        return runCatching {
            val transliterator = android.icu.text.Transliterator.getInstance("Han-Latin; Latin-ASCII; Lower()")
            val converted = transliterator.transliterate(raw)
            converted.lowercase().filter { it in 'a'..'z' }
        }.getOrDefault("")
    }
}