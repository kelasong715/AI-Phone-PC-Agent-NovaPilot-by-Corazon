package com.novapilot.agent.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.net.URI
import kotlin.math.abs
import kotlin.math.roundToInt

data class ParseOutcome(
    val decision: AgentDecision? = null,
    val error: String? = null
) {
    val isSuccess: Boolean get() = decision != null

    companion object {
        fun ok(decision: AgentDecision) = ParseOutcome(decision = decision)
        fun fail(message: String) = ParseOutcome(error = message)
    }
}

/**
 * 将模型返回的原始文本解析为严格的 AgentDecision。
 * 兼容代码块包裹、前后夹杂说明文字、参数为字符串数字、常见动作别名与顶层参数。
 */
object DecisionParser {
    private const val MAX_RAW_LENGTH = 120_000

    private val actionAliases = mapOf(
        "open_app" to "open_app",
        "launch_app" to "open_app",
        "start_app" to "open_app",
        "launch" to "open_app",
        "tap" to "tap",
        "click" to "tap",
        "tap_text" to "tap_text",
        "click_text" to "tap_text",
        "tap_label" to "tap_text",
        "click_label" to "tap_text",
        "long_press" to "long_press",
        "long_click" to "long_press",
        "longpress" to "long_press",
        "multi_tap" to "multi_tap",
        "multitap" to "multi_tap",
        "multi_click" to "multi_tap",
        "multiclick" to "multi_tap",
        "tap_many" to "multi_tap",
        "repeat_tap" to "multi_tap",
        "rapid_tap" to "multi_tap",
        "连点" to "multi_tap",
        "连续点击" to "multi_tap",
        "combo" to "combo",
        "combo_tap" to "combo",
        "multi_touch" to "combo",
        "hold_and_tap" to "combo",
        "game_combo" to "combo",
        "连招" to "combo",
        "组合手势" to "combo",
        "type" to "type",
        "type_text" to "type",
        "input_text" to "type",
        "input" to "type",
        "enter_text" to "type",
        "set_text" to "type",
        "clear_text" to "clear_text",
        "clear" to "clear_text",
        "erase_text" to "clear_text",
        "swipe" to "swipe",
        "drag" to "swipe",
        "scroll" to "scroll",
        "press_back" to "press_back",
        "back" to "press_back",
        "go_back" to "press_back",
        "press_home" to "press_home",
        "home" to "press_home",
        "go_home" to "press_home",
        "press_recents" to "press_recents",
        "recents" to "press_recents",
        "recent_apps" to "press_recents",
        "notifications" to "notifications",
        "notification" to "notifications",
        "open_notifications" to "notifications",
        "pull_notifications" to "notifications",
        "quick_settings" to "quick_settings",
        "quicksettings" to "quick_settings",
        "open_quick_settings" to "quick_settings",
        "open_url" to "open_url",
        "open_browser" to "open_url",
        "browse" to "open_url",
        "wait" to "wait",
        "sleep" to "wait",
        "wait_until" to "wait",
        "wait_for" to "wait",
        "wait_until_text" to "wait",
        "等待直到" to "wait",
        "等到" to "wait",
        "finish" to "finish",
        "done" to "finish",
        "complete" to "finish",
        "task_complete" to "finish",
        "ask_user" to "ask_user",
        "ask" to "ask_user",
        "ask_question" to "ask_user",
        "need_user" to "ask_user",
        "think" to "think",
        "rethink" to "think",
        "plan" to "think",
        "planning" to "think",
        "思考" to "think",
        "规划" to "think",
        "web_search" to "web_search",
        "websearch" to "web_search",
        "search_web" to "web_search",
        "search" to "web_search",
        "联网搜索" to "web_search",
        "搜索网页" to "web_search",
        "web_fetch" to "web_fetch",
        "webfetch" to "web_fetch",
        "fetch" to "web_fetch",
        "fetch_url" to "web_fetch",
        "read_url" to "web_fetch",
        "read_webpage" to "web_fetch",
        "读取网页" to "web_fetch",
        "use_asset" to "use_asset",
        "get_asset" to "use_asset",
        "read_asset" to "use_asset",
        "asset" to "use_asset",
        "读取资源" to "use_asset",
        "引用资源" to "use_asset",
        "view_image" to "view_image",
        "open_image" to "view_image",
        "see_image" to "view_image",
        "look_image" to "view_image",
        "查看图片" to "view_image",
        "看图" to "view_image",
        "get_clipboard" to "get_clipboard",
        "read_clipboard" to "get_clipboard",
        "clipboard_get" to "get_clipboard",
        "读取剪贴板" to "get_clipboard",
        "set_clipboard" to "set_clipboard",
        "write_clipboard" to "set_clipboard",
        "copy_to_clipboard" to "set_clipboard",
        "clipboard_set" to "set_clipboard",
        "写入剪贴板" to "set_clipboard",
        "复制到剪贴板" to "set_clipboard",
        "annotate" to "annotate",
        "annotation" to "annotate",
        "highlight" to "annotate",
        "mark" to "annotate",
        "circle" to "annotate",
        "draw" to "annotate",
        "标注" to "annotate",
        "圈出" to "annotate",
        "标出" to "annotate",
        "箭头" to "annotate"
    )

    fun parse(raw: String): ParseOutcome {
        val text = raw.trim().removePrefix("\uFEFF")
        if (text.isEmpty()) return ParseOutcome.fail("模型返回了空内容")
        if (text.length > MAX_RAW_LENGTH) return ParseOutcome.fail("模型返回内容过长，已拒绝解析")

        val obj = extractJsonObject(text) ?: return ParseOutcome.fail("没有找到合法的 JSON 对象")
        return try {
            parseObject(obj)
        } catch (e: JSONException) {
            ParseOutcome.fail("JSON 字段解析失败：${e.message ?: "格式错误"}")
        } catch (e: Exception) {
            ParseOutcome.fail("解析动作失败：${e.message ?: "未知错误"}")
        }
    }

    fun extractJsonObject(raw: String): JSONObject? {
        val text = raw.trim().removePrefix("\uFEFF")
        if (text.isEmpty()) return null

        // 1) 整段就是 JSON
        parseObjectOrNull(text)?.let { if (it.has("action") || it.has("type")) return it }

        // 2) Markdown 代码块
        val fenceRegex = Regex("```(?:json|JSON)?\\s*([\\s\\S]*?)```")
        fenceRegex.findAll(text).forEach { match ->
            val content = match.groupValues.getOrNull(1)?.trim().orEmpty()
            if (content.startsWith("{") && content.endsWith("}")) {
                parseObjectOrNull(content)?.let { if (it.has("action") || it.has("type")) return it }
            }
        }

        // 3) 从夹杂文字中寻找第一个括号平衡的 JSON 对象
        var fallback: JSONObject? = parseObjectOrNull(text)
        var start = text.indexOf('{')
        var examined = 0
        while (start >= 0 && examined < 40) {
            examined++
            val candidate = extractBalancedObject(text, start)
            if (candidate != null) {
                val parsed = parseObjectOrNull(candidate)
                if (parsed != null && (parsed.has("action") || parsed.has("type"))) return parsed
            }
            start = text.indexOf('{', start + 1)
        }
        return fallback
    }

    private fun extractBalancedObject(text: String, start: Int): String? {
        if (start !in text.indices || text[start] != '{') return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until text.length) {
            val c = text[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return text.substring(start, i + 1)
                }
            }
        }
        return null
    }

    private fun parseObjectOrNull(text: String): JSONObject? {
        if (!text.startsWith("{") || !text.endsWith("}")) return null
        return try {
            JSONObject(text)
        } catch (_: JSONException) {
            null
        }
    }

    private fun parseObject(obj: JSONObject): ParseOutcome {
        val thought = objValueAsString(obj, "thought")?.trim()?.take(300).orEmpty()
        val rawAction = (objValueAsString(obj, "action") ?: objValueAsString(obj, "type"))
            ?.trim()
            ?.lowercase()
            ?.replace('-', '_')
            ?.replace(' ', '_')
            ?: return ParseOutcome.fail("缺少 action 字段")
        val action = actionAliases[rawAction] ?: return ParseOutcome.fail("不支持的动作「$rawAction」")

        val argsSource = resolveArgs(obj)
        val args = Args(argsSource)

        fun fail(message: String) = ParseOutcome.fail(message)

        return when (action) {
            "finish" -> {
                val message = (args.string("message", "summary", "result", "text")
                    ?: args.string("content"))
                    .orEmpty()
                if (args.error != null) return fail(args.error!!)
                if (message.isBlank()) return fail("finish 缺少 args.message")
                ParseOutcome.ok(AgentDecision.Finish(thought, message.take(2000)))
            }

            "ask_user" -> {
                val question = args.string("question", "message", "prompt", "text").orEmpty()
                if (args.error != null) return fail(args.error!!)
                if (question.isBlank()) return fail("ask_user 缺少 args.question")
                ParseOutcome.ok(AgentDecision.AskUser(thought, question.take(500)))
            }

            "open_app" -> {
                val app = args.string("app", "name", "app_name")
                val pkg = args.string("package", "package_name", "pkg")
                if (args.error != null) return fail(args.error!!)
                if (app.isNullOrBlank() && pkg.isNullOrBlank()) return fail("open_app 需要 args.app 或 args.package")
                if (pkg != null && (pkg.length > 200 || pkg.any { it.isWhitespace() })) {
                    return fail("open_app 的 package 参数不合法")
                }
                ParseOutcome.ok(AgentDecision.Act(thought, AgentAction.OpenApp(app, pkg)))
            }

            "tap" -> {
                val x = args.int("x")
                val y = args.int("y")
                if (args.error != null) return fail(args.error!!)
                if (x == null || y == null) return fail("tap 需要整数坐标 x 和 y")
                if (x < 0 || y < 0) return fail("tap 坐标不能为负数")
                ParseOutcome.ok(AgentDecision.Act(thought, AgentAction.Tap(x, y)))
            }

            "tap_text" -> {
                val label = args.string("text", "label", "content", "target")
                if (args.error != null) return fail(args.error!!)
                if (label.isNullOrBlank()) return fail("tap_text 需要 args.text")
                ParseOutcome.ok(AgentDecision.Act(thought, AgentAction.TapText(label.take(200))))
            }

            "long_press" -> {
                val x = args.int("x")
                val y = args.int("y")
                val duration = args.long("duration_ms", "duration", "ms") ?: 600L
                if (args.error != null) return fail(args.error!!)
                if (x == null || y == null) return fail("long_press 需要整数坐标 x 和 y")
                if (x < 0 || y < 0) return fail("long_press 坐标不能为负数")
                ParseOutcome.ok(
                    AgentDecision.Act(
                        thought,
                        AgentAction.LongPress(x, y, duration.coerceIn(200L, 5000L))
                    )
                )
            }

            "multi_tap" -> parseMultiTapAction(thought, args)
            "combo" -> parseComboAction(thought, args)

            "type" -> {
                val content = args.string("text", "content", "value", "input", trim = false)
                val target = args.string("target", "label", "hint")
                if (args.error != null) return fail(args.error!!)
                if (content.isNullOrEmpty()) return fail("type 需要非空的 args.text；清空输入框请用 clear_text")
                if (content.length > 5000) return fail("type 的 text 过长（最多 5000 字符）")
                ParseOutcome.ok(AgentDecision.Act(thought, AgentAction.TypeText(content, target)))
            }

            "clear_text" -> ParseOutcome.ok(AgentDecision.Act(thought, AgentAction.ClearText))

            "swipe" -> {
                val x1 = args.int("x1", "start_x")
                val y1 = args.int("y1", "start_y")
                val x2 = args.int("x2", "end_x")
                val y2 = args.int("y2", "end_y")
                val duration = args.long("duration_ms", "duration", "ms") ?: 300L
                if (args.error != null) return fail(args.error!!)
                if (x1 == null || y1 == null || x2 == null || y2 == null) {
                    return fail("swipe 需要整数坐标 x1、y1、x2、y2")
                }
                if (x1 < 0 || y1 < 0 || x2 < 0 || y2 < 0) return fail("swipe 坐标不能为负数")
                ParseOutcome.ok(
                    AgentDecision.Act(
                        thought,
                        AgentAction.Swipe(x1, y1, x2, y2, duration.coerceIn(80L, 5000L))
                    )
                )
            }

            "scroll" -> {
                val rawDir = args.string("direction", "dir")?.lowercase()
                if (args.error != null) return fail(args.error!!)
                val direction = when (rawDir) {
                    "up", "上", "上滑" -> ScrollDirection.UP
                    "down", "下", "下滑" -> ScrollDirection.DOWN
                    "left", "左", "左滑" -> ScrollDirection.LEFT
                    "right", "右", "右滑" -> ScrollDirection.RIGHT
                    null -> return fail("scroll 需要 args.direction（up/down/left/right）")
                    else -> return fail("scroll 的 direction 只能是 up/down/left/right")
                }
                val amount = args.float("amount", "ratio") ?: 0.5f
                if (args.error != null) return fail(args.error!!)
                ParseOutcome.ok(
                    AgentDecision.Act(
                        thought,
                        AgentAction.Scroll(direction, amount.coerceIn(0.15f, 0.85f))
                    )
                )
            }

            "press_back" -> ParseOutcome.ok(AgentDecision.Act(thought, AgentAction.PressBack))
            "press_home" -> ParseOutcome.ok(AgentDecision.Act(thought, AgentAction.PressHome))
            "press_recents" -> ParseOutcome.ok(AgentDecision.Act(thought, AgentAction.PressRecents))
            "notifications" -> ParseOutcome.ok(AgentDecision.Act(thought, AgentAction.Notifications))
            "quick_settings" -> ParseOutcome.ok(AgentDecision.Act(thought, AgentAction.QuickSettings))

            "open_url" -> {
                val url = args.string("url", "link", "href") ?: ""
                if (args.error != null) return fail(args.error!!)
                if (url.isBlank()) return fail("open_url 需要 args.url")
                if (url.length > 2048) return fail("open_url 的网址过长")
                val uri = runCatching { URI(url) }.getOrNull()
                    ?: return fail("open_url 的网址格式不正确")
                val scheme = uri.scheme?.lowercase()
                if (scheme != "http" && scheme != "https") return fail("open_url 只允许 http 或 https 网址")
                if (uri.host.isNullOrBlank()) return fail("open_url 的网址缺少主机名")
                ParseOutcome.ok(AgentDecision.Act(thought, AgentAction.OpenUrl(url)))
            }

            "wait" -> {
                val untilText = args.string(
                    "until_text", "until", "expect_text", "expect", "text", "until_text_contains"
                )?.trim()?.takeIf { it.isNotEmpty() }
                val untilApp = args.string(
                    "until_app", "until_window", "until_title", "app", "window", "title"
                )?.trim()?.takeIf { it.isNotEmpty() }
                if (args.error != null) return fail(args.error!!)

                if (untilText != null || untilApp != null) {
                    val timeoutRaw = args.long("timeout_ms", "timeout") ?: 8000L
                    if (args.error != null) return fail(args.error!!)
                    val pollRaw = args.long("poll_ms", "poll") ?: 250L
                    if (args.error != null) return fail(args.error!!)
                    val clippedText = untilText?.take(120)
                    val clippedApp = untilApp?.take(120)
                    val timeout = timeoutRaw.coerceIn(200L, 15000L)
                    val poll = pollRaw.coerceIn(100L, 1500L)
                    ParseOutcome.ok(
                        AgentDecision.Act(
                            thought,
                            AgentAction.Wait(
                                ms = timeout,
                                untilText = clippedText,
                                untilApp = clippedApp,
                                timeoutMs = timeout,
                                pollMs = poll
                            )
                        )
                    )
                } else {
                    val ms = args.long("ms", "milliseconds", "duration_ms", "time") ?: 800L
                    if (args.error != null) return fail(args.error!!)
                    ParseOutcome.ok(
                        AgentDecision.Act(thought, AgentAction.Wait(ms.coerceIn(100L, 15000L)))
                    )
                }
            }

            "think" -> {
                val note = args.string("note", "plan", "content", "text", "message")?.trim().orEmpty()
                if (args.error != null) return fail(args.error!!)
                if (note.isBlank()) return fail("think 需要非空的 args.note")
                if (note.length > 1500) return fail("think 的 note 过长（最多 1500 字）")
                ParseOutcome.ok(AgentDecision.Act(thought, AgentAction.Think(note)))
            }

            "web_search" -> {
                val query = args.string("query", "q", "keyword", "keywords", "text")?.trim().orEmpty()
                if (args.error != null) return fail(args.error!!)
                if (query.isBlank()) return fail("web_search 需要非空的 args.query")
                if (query.length > 200) return fail("web_search 的 query 过长（最多 200 字）")
                ParseOutcome.ok(AgentDecision.Act(thought, AgentAction.WebSearch(query)))
            }

            "web_fetch" -> {
                val url = args.string("url", "link", "href")?.trim().orEmpty()
                if (args.error != null) return fail(args.error!!)
                if (url.isBlank()) return fail("web_fetch 需要 args.url")
                val error = validateHttpUrl(url, "web_fetch")
                if (error != null) return fail(error)
                ParseOutcome.ok(AgentDecision.Act(thought, AgentAction.WebFetch(url)))
            }

            "use_asset" -> {
                val rawName = args.string("name", "asset", "title", "query")?.trim().orEmpty().removePrefix("@").trim()
                if (args.error != null) return fail(args.error!!)
                if (rawName.isBlank()) return fail("use_asset 需要非空的 args.name")
                if (rawName.length > 80) return fail("use_asset 的 name 过长（最多 80 字）")
                ParseOutcome.ok(AgentDecision.Act(thought, AgentAction.UseAsset(rawName)))
            }

            "view_image" -> {
                val path = args.string("path", "file", "filename", "name", "image")?.trim().orEmpty()
                if (args.error != null) return fail(args.error!!)
                if (path.isBlank()) return fail("view_image 需要非空的 args.path")
                if (path.length > 500) return fail("view_image 的 path 过长（最多 500 字）")
                ParseOutcome.ok(AgentDecision.Act(thought, AgentAction.ViewImage(path)))
            }

            "get_clipboard" -> {
                val rawMax = args.long("max_chars", "max_length", "limit", "length") ?: 6000L
                if (args.error != null) return fail(args.error!!)
                val maxChars = rawMax.coerceIn(100L, 20000L).toInt()
                ParseOutcome.ok(AgentDecision.Act(thought, AgentAction.GetClipboard(maxChars)))
            }

            "set_clipboard" -> {
                val text = args.string("text", "content", "value", trim = false).orEmpty()
                if (args.error != null) return fail(args.error!!)
                if (text.isBlank()) return fail("set_clipboard 需要非空的 args.text")
                if (text.length > 20000) return fail("set_clipboard 的 text 过长（最多 20000 字）")
                ParseOutcome.ok(AgentDecision.Act(thought, AgentAction.SetClipboard(text)))
            }

            "annotate" -> {
                val x = args.int("x")
                val y = args.int("y")
                val x2 = args.int("x2", "end_x")
                val y2 = args.int("y2", "end_y")
                val text = args.string("text", "label", "content", "name").orEmpty().trim().take(200)
                val shape = args.string("shape", "kind", "type")?.trim()?.lowercase()
                    ?.let { raw -> if (raw == "type") null else raw }
                    ?: "circle"
                val duration = args.long("duration_ms", "duration", "ms") ?: 2600L
                if (args.error != null) return fail(args.error!!)
                if (x == null || y == null) return fail("annotate 需要整数坐标 x 和 y")
                if (x < 0 || y < 0 || (x2 != null && x2 < 0) || (y2 != null && y2 < 0)) {
                    return fail("annotate 坐标不能为负数")
                }
                val normalizedShape = when (shape) {
                    "circle", "ring", "圈", "圈出" -> "circle"
                    "arrow", "line", "指向", "箭头" -> "arrow"
                    "box", "rect", "rectangle", "框", "框选" -> "box"
                    "point", "dot", "spot", "标点", "点" -> "point"
                    else -> "circle"
                }
                ParseOutcome.ok(
                    AgentDecision.Act(
                        thought,
                        AgentAction.Annotate(
                            x = x,
                            y = y,
                            text = text,
                            shape = normalizedShape,
                            x2 = x2,
                            y2 = y2,
                            durationMs = duration.coerceIn(1200L, 8000L)
                        )
                    )
                )
            }

            else -> fail("不支持的动作「$rawAction」")
        }
    }

    private fun validateHttpUrl(url: String, actionName: String): String? {
        if (url.length > 2048) return "$actionName 的网址过长（最多 2048 字符）"
        val uri = runCatching { URI(url) }.getOrNull()
            ?: return "$actionName 的网址格式不正确"
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return "$actionName 只允许 http 或 https 网址"
        if (uri.host.isNullOrBlank()) return "$actionName 的网址缺少主机名"
        return null
    }

    private fun parseMultiTapAction(thought: String, args: Args): ParseOutcome {
        if (args.error != null) return ParseOutcome.fail(args.error!!)
        val rawDefaultInterval = args.long("interval_ms", "interval", "delay_ms")
        val rawTapDuration = args.long("tap_ms", "tap_duration_ms", "duration_ms")
        if (args.error != null) return ParseOutcome.fail(args.error!!)
        val defaultInterval = (rawDefaultInterval ?: GesturePlanner.DEFAULT_MULTI_TAP_INTERVAL_MS)
            .coerceIn(GesturePlanner.MIN_INTERVAL_MS, GesturePlanner.MAX_INTERVAL_MS)
        val tapDuration = (rawTapDuration ?: GesturePlanner.DEFAULT_MULTI_TAP_DURATION_MS)
            .coerceIn(GesturePlanner.MIN_TAP_MS, GesturePlanner.MAX_TAP_MS)

        val rawPoints = args.array("points", "taps", "targets")
        if (args.error != null) return ParseOutcome.fail(args.error!!)
        val points = ArrayList<TapTarget>()
        if (rawPoints != null) {
            if (rawPoints.length() == 0) return ParseOutcome.fail("multi_tap 的 points 不能为空")
            if (rawPoints.length() > GesturePlanner.MULTI_TAP_MAX_POINTS) {
                return ParseOutcome.fail("multi_tap 最多支持 ${GesturePlanner.MULTI_TAP_MAX_POINTS} 组坐标")
            }
            for (i in 0 until rawPoints.length()) {
                val item = rawPoints.opt(i)
                if (item !is JSONObject) {
                    return ParseOutcome.fail("multi_tap 的 points[$i] 必须是对象，例如 {\"x\":100,\"y\":200,\"count\":5}")
                }
                val p = Args(item)
                val x = p.int("x", "px")
                val y = p.int("y", "py")
                val rawCount = p.int("count", "times", "repeat")
                val rawInterval = p.long("interval_ms", "interval", "delay_ms")
                if (p.error != null) return ParseOutcome.fail("multi_tap 的 points[$i]：${p.error}")
                if (x == null || y == null) return ParseOutcome.fail("multi_tap 的 points[$i] 需要整数坐标 x 和 y")
                if (x < 0 || y < 0) return ParseOutcome.fail("multi_tap 坐标不能为负数")
                val count = rawCount ?: 1
                if (count !in 1..GesturePlanner.MULTI_TAP_MAX_COUNT_PER_POINT) {
                    return ParseOutcome.fail(
                        "multi_tap 的 points[$i] 点击次数需在 1..${GesturePlanner.MULTI_TAP_MAX_COUNT_PER_POINT} 之间"
                    )
                }
                val interval = (rawInterval ?: defaultInterval)
                    .coerceIn(GesturePlanner.MIN_INTERVAL_MS, GesturePlanner.MAX_INTERVAL_MS)
                points.add(TapTarget(x, y, count, interval))
            }
        } else {
            val x = args.int("x")
            val y = args.int("y")
            val rawCount = args.int("count", "times", "repeat")
            if (args.error != null) return ParseOutcome.fail(args.error!!)
            if (x == null || y == null) {
                return ParseOutcome.fail("multi_tap 需要 points 数组，或提供整数坐标 x 和 y")
            }
            if (x < 0 || y < 0) return ParseOutcome.fail("multi_tap 坐标不能为负数")
            val count = rawCount ?: 3
            if (count !in 1..GesturePlanner.MULTI_TAP_MAX_COUNT_PER_POINT) {
                return ParseOutcome.fail(
                    "multi_tap 点击次数需在 1..${GesturePlanner.MULTI_TAP_MAX_COUNT_PER_POINT} 之间"
                )
            }
            points.add(TapTarget(x, y, count, defaultInterval))
        }

        val totalTaps = points.sumOf { it.count }
        if (totalTaps > GesturePlanner.MULTI_TAP_MAX_TOTAL) {
            return ParseOutcome.fail("multi_tap 总点击次数最多 ${GesturePlanner.MULTI_TAP_MAX_TOTAL} 次")
        }
        var lastStart = 0L
        var hasAny = false
        var lastStep = 0L
        for (point in points) {
            val step = maxOf(point.intervalMs, tapDuration + 5L)
            repeat(point.count) {
                if (hasAny) lastStart += step else hasAny = true
                lastStep = step
            }
        }
        if (lastStep > 0L && lastStart + tapDuration > GesturePlanner.MAX_GESTURE_DURATION_MS) {
            return ParseOutcome.fail(
                "multi_tap 总时长超过 ${GesturePlanner.MAX_GESTURE_DURATION_MS}ms，请减少点击次数或缩短间隔"
            )
        }
        return ParseOutcome.ok(AgentDecision.Act(thought, AgentAction.MultiTap(points, tapDuration)))
    }

    private fun parseComboAction(thought: String, args: Args): ParseOutcome {
        if (args.error != null) return ParseOutcome.fail(args.error!!)
        val rawDefaultInterval = args.long("interval_ms", "interval", "delay_ms")
        val rawDefaultStart = args.long("start_ms", "start_delay_ms")
        val rawTapDuration = args.long("tap_ms", "tap_duration_ms", "duration_ms")
        if (args.error != null) return ParseOutcome.fail(args.error!!)
        val defaultInterval = (rawDefaultInterval ?: GesturePlanner.DEFAULT_COMBO_TAP_INTERVAL_MS)
            .coerceIn(GesturePlanner.MIN_INTERVAL_MS, GesturePlanner.MAX_INTERVAL_MS)
        val defaultStart = (rawDefaultStart ?: 0L).coerceIn(0L, GesturePlanner.MAX_GESTURE_DURATION_MS)
        val tapDuration = (rawTapDuration ?: GesturePlanner.DEFAULT_COMBO_TAP_DURATION_MS)
            .coerceIn(GesturePlanner.MIN_TAP_MS, GesturePlanner.MAX_TAP_MS)

        val rawHolds = args.array("holds", "hold_points")
        if (args.error != null) return ParseOutcome.fail(args.error!!)
        if (rawHolds == null || rawHolds.length() == 0) {
            return ParseOutcome.fail("combo 需要非空的 holds 数组，例如 [{\"x\":200,\"y\":1800,\"duration_ms\":3000}]")
        }
        if (rawHolds.length() > GesturePlanner.COMBO_MAX_HOLDS) {
            return ParseOutcome.fail("combo 最多支持 ${GesturePlanner.COMBO_MAX_HOLDS} 个按住点")
        }
        val holds = ArrayList<HoldTarget>()
        for (i in 0 until rawHolds.length()) {
            val item = rawHolds.opt(i)
            if (item !is JSONObject) {
                return ParseOutcome.fail("combo 的 holds[$i] 必须是对象，例如 {\"x\":200,\"y\":1800,\"duration_ms\":3000}")
            }
            val h = Args(item)
            val x = h.int("x", "px")
            val y = h.int("y", "py")
            val rawDuration = h.long("duration_ms", "hold_ms", "ms")
            if (h.error != null) return ParseOutcome.fail("combo 的 holds[$i]：${h.error}")
            if (x == null || y == null) return ParseOutcome.fail("combo 的 holds[$i] 需要整数坐标 x 和 y")
            if (x < 0 || y < 0) return ParseOutcome.fail("combo 按住坐标不能为负数")
            val duration = (rawDuration ?: 3000L).coerceIn(100L, GesturePlanner.MAX_GESTURE_DURATION_MS)
            holds.add(HoldTarget(x, y, duration))
        }

        val rawTaps = args.array("taps", "clicks", "tap_points")
        if (args.error != null) return ParseOutcome.fail(args.error!!)
        if (rawTaps == null || rawTaps.length() == 0) {
            return ParseOutcome.fail("combo 需要非空的 taps 数组，例如 [{\"x\":900,\"y\":1700,\"count\":5,\"interval_ms\":450}]")
        }
        if (rawTaps.length() > GesturePlanner.COMBO_MAX_TAPS) {
            return ParseOutcome.fail("combo 的 taps 最多支持 ${GesturePlanner.COMBO_MAX_TAPS} 组")
        }
        val taps = ArrayList<ComboTapTarget>()
        var totalTaps = 0
        for (i in 0 until rawTaps.length()) {
            val item = rawTaps.opt(i)
            if (item !is JSONObject) {
                return ParseOutcome.fail("combo 的 taps[$i] 必须是对象，例如 {\"x\":900,\"y\":1700,\"count\":5,\"interval_ms\":450}")
            }
            val t = Args(item)
            val x = t.int("x", "px")
            val y = t.int("y", "py")
            val rawCount = t.int("count", "times", "repeat")
            val rawInterval = t.long("interval_ms", "interval", "delay_ms")
            val rawStart = t.long("start_ms", "start_delay_ms")
            if (t.error != null) return ParseOutcome.fail("combo 的 taps[$i]：${t.error}")
            if (x == null || y == null) return ParseOutcome.fail("combo 的 taps[$i] 需要整数坐标 x 和 y")
            if (x < 0 || y < 0) return ParseOutcome.fail("combo 点击坐标不能为负数")
            val count = rawCount ?: 1
            if (count !in 1..GesturePlanner.COMBO_MAX_TAPS) {
                return ParseOutcome.fail("combo 的 taps[$i] 点击次数需在 1..${GesturePlanner.COMBO_MAX_TAPS} 之间")
            }
            totalTaps += count
            if (totalTaps > GesturePlanner.COMBO_MAX_TAPS) {
                return ParseOutcome.fail("combo 总点击次数最多 ${GesturePlanner.COMBO_MAX_TAPS} 次")
            }
            val interval = (rawInterval ?: defaultInterval)
                .coerceIn(GesturePlanner.MIN_INTERVAL_MS, GesturePlanner.MAX_INTERVAL_MS)
            val start = (rawStart ?: defaultStart).coerceIn(0L, GesturePlanner.MAX_GESTURE_DURATION_MS)
            taps.add(ComboTapTarget(x, y, count, interval, start))
        }
        if (holds.size + totalTaps > GesturePlanner.COMBO_MAX_STROKES) {
            return ParseOutcome.fail(
                "combo 按住点数与总点击次数之和最多 ${GesturePlanner.COMBO_MAX_STROKES}（当前 ${holds.size + totalTaps}）"
            )
        }

        var totalEnd = holds.maxOf { it.durationMs }
        for (tap in taps) {
            val step = maxOf(tap.intervalMs, tapDuration + 10L)
            val lastStart = tap.startMs + (tap.count - 1) * step
            totalEnd = maxOf(totalEnd, lastStart + tapDuration)
        }
        if (totalEnd > GesturePlanner.MAX_GESTURE_DURATION_MS) {
            return ParseOutcome.fail(
                "combo 总时长超过 ${GesturePlanner.MAX_GESTURE_DURATION_MS}ms，请缩短按住时间、减少点击次数或提前开始"
            )
        }
        return ParseOutcome.ok(AgentDecision.Act(thought, AgentAction.Combo(holds, taps, tapDuration)))
    }

    private fun resolveArgs(obj: JSONObject): JSONObject {
        val raw = when {
            obj.has("args") && !obj.isNull("args") -> obj.opt("args")
            obj.has("arguments") && !obj.isNull("arguments") -> obj.opt("arguments")
            else -> null
        }
        val parsed: JSONObject? = when (raw) {
            is JSONObject -> raw
            is String -> runCatching { JSONObject(raw) }.getOrNull()
            else -> null
        }
        if (parsed != null && parsed.length() > 0) return parsed
        // 兼容把参数直接放在顶层的模型输出
        val copy = JSONObject()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key !in setOf("action", "type", "thought", "args", "arguments")) {
                copy.put(key, obj.opt(key))
            }
        }
        return if (copy.length() > 0) copy else (parsed ?: JSONObject())
    }

    private fun objValueAsString(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return when (val v = obj.opt(key)) {
            is String -> v
            is Number, is Boolean -> v.toString()
            else -> null
        }
    }

    private class Args(private val obj: JSONObject) {
        var error: String? = null

        private fun firstKey(vararg keys: String): String? {
            for (k in keys) {
                if (obj.has(k) && !obj.isNull(k)) {
                    val v = obj.opt(k)
                    if (v is String && v.isBlank() && keys.size > 1) {
                        // 对多别名参数跳过空白字符串，继续尝试后备键
                        continue
                    }
                    return k
                }
            }
            return null
        }

        fun string(vararg keys: String, trim: Boolean = true): String? {
            if (error != null) return null
            val key = firstKey(*keys) ?: return null
            val value = obj.opt(key)
            val text = when (value) {
                is String -> value
                is Number, is Boolean -> value.toString()
                else -> {
                    error = "参数 $key 必须是字符串"
                    return null
                }
            }
            return if (trim) text.trim() else text
        }

        fun int(vararg keys: String): Int? {
            if (error != null) return null
            val key = firstKey(*keys) ?: return null
            val value = obj.opt(key)
            val d = when (value) {
                is Number -> value.toDouble()
                is String -> value.trim().toDoubleOrNull()
                else -> null
            }
            if (d == null || d.isNaN() || d.isInfinite()) {
                error = "参数 $key 必须是数字"
                return null
            }
            if (abs(d - d.roundToInt().toDouble()) > 0.001 || abs(d) > 100_000.0) {
                error = "参数 $key 必须是合理范围内的整数"
                return null
            }
            return d.roundToInt()
        }

        fun long(vararg keys: String): Long? {
            if (error != null) return null
            val key = firstKey(*keys) ?: return null
            val value = obj.opt(key)
            val d = when (value) {
                is Number -> value.toDouble()
                is String -> value.trim().toDoubleOrNull()
                else -> null
            }
            if (d == null || d.isNaN() || d.isInfinite()) {
                error = "参数 $key 必须是数字"
                return null
            }
            if (abs(d) > 1_000_000_000.0) {
                error = "参数 $key 超出范围"
                return null
            }
            return d.toLong()
        }

        fun array(vararg keys: String): JSONArray? {
            if (error != null) return null
            val key = firstKey(*keys) ?: return null
            val value = obj.opt(key)
            return when (value) {
                is JSONArray -> value
                is String -> runCatching { JSONArray(value) }.getOrNull() ?: run {
                    error = "参数 $key 必须是数组"
                    null
                }
                else -> {
                    error = "参数 $key 必须是数组"
                    null
                }
            }
        }

        fun float(vararg keys: String): Float? {
            if (error != null) return null
            val key = firstKey(*keys) ?: return null
            val value = obj.opt(key)
            val d = when (value) {
                is Number -> value.toDouble()
                is String -> value.trim().toDoubleOrNull()
                else -> null
            }
            if (d == null || d.isNaN() || d.isInfinite()) {
                error = "参数 $key 必须是数字"
                return null
            }
            return d.toFloat()
        }
    }
}