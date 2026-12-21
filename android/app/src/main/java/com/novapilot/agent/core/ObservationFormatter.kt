package com.novapilot.agent.core

object ObservationFormatter {
    private const val MAX_ELEMENT_BLOCK_CHARS = 6200
    private const val MAX_LABEL_CHARS = 90
    private const val MAX_EXTRA_CHARS = 50

    fun format(observation: ScreenObservation): String {
        val sb = StringBuilder()
        val w = observation.width.coerceAtLeast(0)
        val h = observation.height.coerceAtLeast(0)
        val withShot = !observation.screenshotBase64.isNullOrBlank()
        sb.append("当前屏幕坐标：").append(w).append("×").append(h).append(" 像素")
        if (withShot) sb.append("（与附图尺寸一致）")
        val label = observation.appLabel.trim()
        val pkg = observation.packageName.trim()
        if (label.isNotEmpty() || pkg.isNotEmpty()) {
            sb.append("｜应用：")
            sb.append(label.ifEmpty { "未知" })
            if (pkg.isNotEmpty()) sb.append("（").append(pkg).append("）")
        }
        sb.append('\n')

        if (observation.elements.isEmpty()) {
            sb.append("界面控件：未读取到可交互控件（可能是 WebView、游戏画面、锁屏或系统界面）。")
            sb.append("可尝试 press_back、notifications，或开启视觉模式后重试。\n")
        } else {
            sb.append("界面控件列表（中心点 (x,y) 均使用上面 ").append(w).append("×").append(h).append(" 的坐标范围）：\n")
            var chars = 0
            var shown = 0
            for (el in observation.elements) {
                val line = formatElement(el)
                if (chars + line.length > MAX_ELEMENT_BLOCK_CHARS) break
                sb.append(line).append('\n')
                chars += line.length
                shown++
            }
            val omitted = observation.elements.size - shown
            if (omitted > 0) {
                sb.append("…（控件较多，已省略 ").append(omitted).append(" 个，可滚动屏幕后再观察）\n")
            }
        }

        if (!observation.note.isNullOrBlank()) {
            sb.append("备注：").append(observation.note.trim().take(200)).append('\n')
        }
        if (withShot) {
            sb.append("已附带当前屏幕截图，像素尺寸为 ").append(w).append("×").append(h)
                .append("，与上面坐标范围一致；可直接按截图中的像素位置输出 tap 坐标。\n")
        }
        return sb.toString().trimEnd()
    }

    private fun formatElement(el: ScreenElement): String {
        val text = el.text?.trim().orEmpty()
        val desc = el.description?.trim().orEmpty()
        val hint = el.hint?.trim().orEmpty()

        val main = when {
            text.isNotEmpty() -> text
            desc.isNotEmpty() -> desc
            hint.isNotEmpty() -> hint
            else -> ""
        }
        val flags = ArrayList<String>(5)
        if (el.clickable) flags.add("可点击")
        if (el.editable) flags.add("可编辑")
        if (el.scrollable) flags.add("可滚动")
        if (el.focused) flags.add("已聚焦")
        if (el.password) flags.add("密码框")

        val sb = StringBuilder()
        sb.append('[').append(el.index).append("] ")
        if (main.isNotEmpty()) {
            sb.append('「').append(clip(main, MAX_LABEL_CHARS)).append('」')
            val mainWasText = text.isNotEmpty()
            if (mainWasText && desc.isNotEmpty() && desc != text && !text.contains(desc)) {
                sb.append(" 描述=「").append(clip(desc, MAX_EXTRA_CHARS)).append('」')
            }
        } else {
            sb.append("无文字控件")
        }
        if (el.editable && hint.isNotEmpty() && hint != main) {
            sb.append(" 提示=「").append(clip(hint, MAX_EXTRA_CHARS)).append('」')
        }
        if (flags.isNotEmpty()) {
            sb.append(' ').append(flags.joinToString(" "))
        }
        sb.append(" 中心(").append(el.bounds.centerX).append(',').append(el.bounds.centerY).append(')')
        if (!el.enabled) sb.append(" [禁用]")
        return sb.toString()
    }

    private fun clip(value: String, max: Int): String {
        val flat = value.replace(Regex("\\s+"), " ").trim()
        return if (flat.length <= max) flat else flat.take(max) + "…"
    }
}