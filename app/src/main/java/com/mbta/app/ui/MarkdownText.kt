package com.mbta.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mbta.app.chat.Markdown
import com.mbta.app.chat.MdBlock

/** 답변 본문을 제목·목록·인용·표의 모양으로 그림 */
@Composable
internal fun MarkdownText(text: String, fontScale: Float) {
    val blocks = remember(text) { Markdown.blocks(text) }
    val color = MaterialTheme.colorScheme.onSurface
    val linkColor = MaterialTheme.colorScheme.primary
    val codeBackground = MaterialTheme.colorScheme.surface
    val line = MaterialTheme.colorScheme.outline
    val size = 11.5f * fontScale

    fun styled(source: String): AnnotatedString = buildAnnotatedString {
        Markdown.spans(source).forEach { span ->
            withStyle(
                SpanStyle(
                    fontWeight = if (span.bold) FontWeight.Bold else null,
                    fontFamily = if (span.code) FontFamily.Monospace else null,
                    background = if (span.code) codeBackground else Color.Unspecified,
                    color = if (span.link != null) linkColor else Color.Unspecified,
                    textDecoration = if (span.link != null) TextDecoration.Underline else null
                )
            ) { append(span.text) }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Paragraph -> Text(styled(block.text), fontSize = size.sp, color = color)
                is MdBlock.Heading -> {
                    val scale = when (block.level) {
                        1 -> 1.35f
                        2 -> 1.2f
                        3 -> 1.1f
                        else -> 1f
                    }
                    Text(
                        styled(block.text),
                        fontSize = (size * scale).sp,
                        fontWeight = FontWeight.Bold,
                        color = color,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                is MdBlock.ListItem -> Row(modifier = Modifier.padding(start = (4 + block.depth * 14).dp)) {
                    Text(block.marker, fontSize = size.sp, color = color, modifier = Modifier.padding(end = 6.dp))
                    Text(styled(block.text), fontSize = size.sp, color = color)
                }
                is MdBlock.Quote -> Box(
                    modifier = Modifier
                        .background(codeBackground.copy(alpha = 0.5f))
                        .border(1.dp, line)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(styled(block.text), fontSize = size.sp, color = color)
                }
                is MdBlock.Table -> Box(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    val columns = block.rows.maxOf { it.size }
                    // 열마다 가장 긴 칸에 맞춘 폭 (너무 넓으면 칸 안에서 줄바꿈)
                    val widths = List(columns) { c ->
                        val longest = block.rows.maxOf { row -> row.getOrNull(c)?.length ?: 0 }
                        (longest * size * 0.85f + 16f).coerceIn(48f, 220f).dp
                    }
                    Column(modifier = Modifier.border(1.dp, line)) {
                        block.rows.forEachIndexed { r, row ->
                            if (r > 0) HorizontalDivider(modifier = Modifier.width(widths.fold(0.dp) { a, b -> a + b }), color = line)
                            Row {
                                widths.forEachIndexed { c, width ->
                                    Text(
                                        styled(row.getOrElse(c) { "" }),
                                        fontSize = (size * 0.95f).sp,
                                        fontWeight = if (r == 0) FontWeight.Bold else null,
                                        color = color,
                                        modifier = Modifier.width(width).padding(horizontal = 6.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }
                    }
                }
                MdBlock.Rule -> HorizontalDivider(color = line)
            }
        }
    }
}
