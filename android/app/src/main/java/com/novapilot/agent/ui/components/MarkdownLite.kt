package com.novapilot.agent.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.novapilot.agent.ui.theme.NovaColors

sealed interface MdBlock {
    data class Paragraph(val text: String) : MdBlock
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Bullet(val text: String) : MdBlock
    data class Numbered(val number: Int, val text: String) : MdBlock
    data class Code(val text: String) : MdBlock
}

/** 轻量 Markdown 解析：标题、无序/有序列表、代码块、粗体、行内代码、链接文字。 */
object MarkdownParser {
    private val headingRegex = Regex("^(#{1,4})\\s+(.+)$")
    private val bulletRegex = Regex("^([-*•])\\s+(.+)$")
    private val numberedRegex = Regex("^(\\d{1,2})[.、)]\\s+(.+)$")

    fun parse(source: String): List<MdBlock> {
        val normalized = source.replace("\r\n", "\n").replace('\r', '\n')
        val lines = normalized.split('\n')
        val blocks = ArrayList<MdBlock>()
        val paragraph = ArrayList<String>()
        val codeLines = ArrayList<String>()
        var inCode = false

        fun flushParagraph() {
            if (paragraph.isNotEmpty()) {
                blocks.add(MdBlock.Paragraph(paragraph.joinToString("\n").trim()))
                paragraph.clear()
            }
        }

        for (rawLine in lines) {
            val line = rawLine.trimEnd()
            val trimmed = line.trim()
            if (inCode) {
                if (trimmed.startsWith("```")) {
                    blocks.add(MdBlock.Code(codeLines.joinToString("\n")))
                    codeLines.clear()
                    inCode = false
                } else {
                    codeLines.add(rawLine)
                }
                continue
            }
            if (trimmed.startsWith("```")) {
                flushParagraph()
                inCode = true
                codeLines.clear()
                continue
            }
            if (trimmed.isEmpty()) {
                flushParagraph()
                continue
            }
            val heading = headingRegex.find(trimmed)
            if (heading != null) {
                flushParagraph()
                blocks.add(MdBlock.Heading(heading.groupValues[1].length, heading.groupValues[2].trim()))
                continue
            }
            val bullet = bulletRegex.find(trimmed)
            if (bullet != null) {
                flushParagraph()
                blocks.add(MdBlock.Bullet(bullet.groupValues[2].trim()))
                continue
            }
            val numbered = numberedRegex.find(trimmed)
            if (numbered != null) {
                flushParagraph()
                blocks.add(MdBlock.Numbered(numbered.groupValues[1].toIntOrNull() ?: 1, numbered.groupValues[2].trim()))
                continue
            }
            paragraph.add(trimmed)
        }
        if (inCode && codeLines.isNotEmpty()) {
            blocks.add(MdBlock.Code(codeLines.joinToString("\n")))
        }
        flushParagraph()
        if (blocks.isEmpty() && source.isNotBlank()) {
            blocks.add(MdBlock.Paragraph(source.trim()))
        }
        return blocks
    }

    fun inline(text: String, baseColor: Color = NovaColors.TextPrimary): AnnotatedString {
        val builder = AnnotatedString.Builder()
        var i = 0
        while (i < text.length) {
            if (text.startsWith("**", i)) {
                val end = text.indexOf("**", i + 2)
                if (end > i + 2) {
                    builder.pushStyle(SpanStyle(fontWeight = FontWeight.Bold, color = baseColor))
                    builder.append(text.substring(i + 2, end))
                    builder.pop()
                    i = end + 2
                    continue
                }
            }
            if (text[i] == '`') {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) {
                    builder.pushStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            color = NovaColors.Cyan,
                            background = Color(0x1F5FE8FF)
                        )
                    )
                    builder.append(text.substring(i + 1, end))
                    builder.pop()
                    i = end + 1
                    continue
                }
            }
            if (text[i] == '[') {
                val close = text.indexOf(']', i + 1)
                if (close > i && close + 1 < text.length && text[close + 1] == '(') {
                    val endParen = text.indexOf(')', close + 2)
                    if (endParen > close + 2) {
                        builder.pushStyle(SpanStyle(color = NovaColors.Cyan, fontWeight = FontWeight.Medium))
                        builder.append(text.substring(i + 1, close))
                        builder.pop()
                        i = endParen + 1
                        continue
                    }
                }
            }
            builder.append(text[i])
            i++
        }
        return builder.toAnnotatedString()
    }
}

@Composable
fun MarkdownLite(
    text: String,
    modifier: Modifier = Modifier,
    baseColor: Color = NovaColors.TextPrimary,
    fontSize: TextUnit = 15.sp
) {
    val blocks = remember(text) { MarkdownParser.parse(text) }
    val lineHeight = (fontSize.value * 1.55f).sp
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        for (block in blocks) {
            when (block) {
                is MdBlock.Heading -> {
                    val headingSize = when (block.level) {
                        1 -> 19.sp
                        2 -> 17.sp
                        else -> 15.5.sp
                    }
                    Text(
                        text = MarkdownParser.inline(block.text, baseColor),
                        color = baseColor,
                        fontSize = headingSize,
                        lineHeight = (headingSize.value * 1.45f).sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                is MdBlock.Bullet -> {
                    Row(verticalAlignment = Alignment.Top) {
                        Box(
                            Modifier
                                .padding(top = (fontSize.value * 0.55f).dp, end = 8.dp)
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(NovaColors.Cyan)
                        )
                        Text(
                            text = MarkdownParser.inline(block.text, baseColor),
                            color = baseColor,
                            fontSize = fontSize,
                            lineHeight = lineHeight,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                is MdBlock.Numbered -> {
                    Row(verticalAlignment = Alignment.Top) {
                        Text(
                            text = "${block.number}.",
                            color = NovaColors.Cyan,
                            fontSize = fontSize,
                            lineHeight = lineHeight,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.width(26.dp)
                        )
                        Text(
                            text = MarkdownParser.inline(block.text, baseColor),
                            color = baseColor,
                            fontSize = fontSize,
                            lineHeight = lineHeight,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                is MdBlock.Code -> CodeBlock(block.text)
                is MdBlock.Paragraph -> {
                    Text(
                        text = MarkdownParser.inline(block.text, baseColor),
                        color = baseColor,
                        fontSize = fontSize,
                        lineHeight = lineHeight
                    )
                }
            }
        }
    }
}

@Composable
private fun CodeBlock(code: String) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color(0xCC070C18))
            .border(1.dp, Color(0x2E5FE8FF), shape)
            .horizontalScroll(rememberScrollState())
            .padding(12.dp)
    ) {
        Text(
            text = code,
            color = Color(0xFFD8E7FF),
            fontFamily = FontFamily.Monospace,
            fontSize = 12.5.sp,
            lineHeight = 18.sp,
            style = TextStyle(fontFeatureSettings = "tnum")
        )
    }
}