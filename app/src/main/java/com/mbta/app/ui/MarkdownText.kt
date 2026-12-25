package com.mbta.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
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
import com.mbta.app.model.TextSpacing
import com.mbta.app.model.WebMedia
import com.mbta.app.data.AppPrefs
import androidx.compose.ui.platform.LocalContext

/** 답변 요소별 글자색 (일반 글은 테마의 기본 글씨색) */
private data class MarkdownColors(
    val heading: Color,
    val bold: Color,
    val marker: Color,
    val code: Color,
    val link: Color,
    val quote: Color,
    val tableHeader: Color
)

private val darkMarkdownColors = MarkdownColors(
    heading = Color(0xFF89B4FA),
    bold = Color(0xFFF9E2AF),
    marker = Color(0xFFA6E3A1),
    code = Color(0xFFFAB387),
    link = Color(0xFF89DCEB),
    quote = Color(0xFFCBA6F7),
    tableHeader = Color(0xFF94E2D5)
)

private val lightMarkdownColors = MarkdownColors(
    heading = Color(0xFF1A56D6),
    bold = Color(0xFF8A5300),
    marker = Color(0xFF2B7A1F),
    code = Color(0xFFB34700),
    link = Color(0xFF05718A),
    quote = Color(0xFF7B2FD0),
    tableHeader = Color(0xFF0B6E69)
)

/** 웹 대화에서 주소가 빠진 [⚠️ …] 안내 줄에 폴백으로 붙일 웹 대화 주소 */
internal val LocalWebFallbackUrl = androidx.compose.runtime.compositionLocalOf { "" }

/** 웹 세션의 로그인된 내장 WebView(웹 보기 창)를 바로 여는 콜백 */
internal val LocalOpenSessionWeb = androidx.compose.runtime.compositionLocalOf<(() -> Unit)?>(defaultFactory = { null })

/** 답변 본문을 제목·목록·인용·표의 모양으로 그림. [spacing] 은 대화 글의 간격 설정. null 이면 둘러싼 글 모양을 그대로 씀 (A2UI 카드 안) */
@Composable
internal fun MarkdownText(text: String, fontScale: Float, spacing: TextSpacing?) {
    fun gap(base: Float) = (spacing ?: TextSpacing()).gap(base, fontScale).dp
    val fallbackUrl = LocalWebFallbackUrl.current
    val blocks = remember(text, fallbackUrl) { Markdown.blocks(text, fallbackUrl) }
    val color = MaterialTheme.colorScheme.onSurface
    val colors = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) darkMarkdownColors else lightMarkdownColors
    val codeBackground = MaterialTheme.colorScheme.surface
    val line = MaterialTheme.colorScheme.outline
    val size = 11.5f * fontScale

    // 제목·표 머리글처럼 줄 전체에 색이 있는 곳은 colorBold=false 로 굵은 글씨 색을 덮지 않음
    fun styled(source: String, colorBold: Boolean, formulas: (String) -> InlineTextContent?, inline: MutableMap<String, InlineTextContent>): AnnotatedString = buildAnnotatedString {
        Markdown.spans(source).forEach { span ->
            if (span.math) {
                val content = formulas(span.text)
                if (content == null) append(span.text)
                else {
                    val id = "formula${inline.size}"
                    inline[id] = content
                    appendInlineContent(id, span.text)
                }
                return@forEach
            }
            withStyle(
                SpanStyle(
                    fontWeight = if (span.bold) FontWeight.Bold else null,
                    fontFamily = if (span.code) FontFamily.Monospace else null,
                    background = if (span.code) codeBackground else Color.Unspecified,
                    color = when {
                        span.link != null -> colors.link
                        span.code -> colors.code
                        span.bold && colorBold -> colors.bold
                        else -> Color.Unspecified
                    },
                    textDecoration = if (span.link != null) TextDecoration.Underline else null
                )
            ) { append(span.text) }
        }
    }

    val density = LocalDensity.current
    val screenWidth = LocalConfiguration.current.screenWidthDp

    // 문장 속 수식이 있을 수 있는 글 한 덩어리
    @Composable
    fun Line(
        source: String,
        textSize: Float,
        textColor: Color,
        modifier: Modifier = Modifier,
        fontWeight: FontWeight? = null,
        colorBold: Boolean = true,
        maxFormulaWidth: Dp = (screenWidth - 90).dp
    ) {
        val (content, inline) = remember(source, textSize, textColor, colorBold, maxFormulaWidth, colors, density) {
            val inline = mutableMapOf<String, InlineTextContent>()
            val sizePx = with(density) { (textSize * 1.15f).sp.toPx() }
            val maxPx = with(density) { maxFormulaWidth.toPx() }
            styled(source, colorBold, { tex -> formulaDrawable(tex, sizePx, textColor)?.let { inlineFormula(it, density, maxPx) } }, inline) to inline
        }
        // 줄 높이가 고정돼 있으면 높은 수식이 윗줄·아랫줄과 겹침
        val spaced = spacing?.let { LocalTextStyle.current.spaced(it, textSize, fontScale) } ?: LocalTextStyle.current
        val style = if (inline.isEmpty()) spaced else spaced.copy(lineHeight = TextUnit.Unspecified)
        Text(content, fontSize = textSize.sp, color = textColor, fontWeight = fontWeight, modifier = modifier, inlineContent = inline, style = style)
    }

    Column {
        blocks.forEachIndexed { at, block ->
            // 카드 안의 글(spacing 이 null)은 원래대로 문단마다 빈칸을 둠
            if (at > 0 && (spacing == null || !Markdown.flows(blocks[at - 1], block))) Spacer(Modifier.height(gap(5f)))
            when (block) {
                is MdBlock.Paragraph -> Line(block.text, size, color)
                is MdBlock.Formula -> FormulaBlock(block.tex, (size * 1.3f).sp, color)
                is MdBlock.Heading -> {
                    val scale = when (block.level) {
                        1 -> 1.35f
                        2 -> 1.2f
                        3 -> 1.1f
                        else -> 1f
                    }
                    Line(
                        block.text,
                        size * scale,
                        colors.heading,
                        Modifier.padding(top = gap(4f)),
                        fontWeight = FontWeight.Bold,
                        colorBold = false
                    )
                }
                is MdBlock.ListItem -> Row(modifier = Modifier.padding(start = (4 + block.depth * 14).dp)) {
                    Text(block.marker, fontSize = size.sp, fontWeight = FontWeight.Bold, color = colors.marker, modifier = Modifier.padding(end = 6.dp), style = spacing?.let { LocalTextStyle.current.spaced(it, size, fontScale) } ?: LocalTextStyle.current)
                    Line(block.text, size, color, maxFormulaWidth = (screenWidth - 120 - block.depth * 14).dp)
                }
                is MdBlock.Quote -> Box(
                    modifier = Modifier
                        .background(codeBackground.copy(alpha = 0.5f))
                        .border(1.dp, colors.quote.copy(alpha = 0.6f))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Line(block.text, size, colors.quote, maxFormulaWidth = (screenWidth - 110).dp)
                }
                is MdBlock.Table -> Box(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    val columns = block.rows.maxOf { it.size }
                    // 열마다 가장 긴 칸에 맞춘 폭 (너무 넓으면 칸 안에서 줄바꿈)
                    val widths = List(columns) { c ->
                        val longest = block.rows.maxOf { row -> row.getOrNull(c)?.length ?: 0 }
                        (longest * (size * 0.85f + (spacing?.letterStep ?: 0) / 10f * fontScale) + 16f).coerceIn(48f, 220f).dp
                    }
                    Column(modifier = Modifier.border(1.dp, line)) {
                        block.rows.forEachIndexed { r, row ->
                            if (r > 0) HorizontalDivider(modifier = Modifier.width(widths.fold(0.dp) { a, b -> a + b }), color = line)
                            Row {
                                widths.forEachIndexed { c, width ->
                                    Line(
                                        row.getOrElse(c) { "" },
                                        size * 0.95f,
                                        if (r == 0) colors.tableHeader else color,
                                        Modifier.width(width).padding(horizontal = 6.dp, vertical = 4.dp),
                                        fontWeight = if (r == 0) FontWeight.Bold else null,
                                        colorBold = r != 0,
                                        maxFormulaWidth = width - 12.dp
                                    )
                                }
                            }
                        }
                    }
                }
                MdBlock.Rule -> HorizontalDivider(color = line)
                is MdBlock.Image -> InlineImage(block.ref, block.alt, block.link)
                is MdBlock.Media -> {
                    if (AppPrefs.isA2UiRenderEnabled(LocalContext.current)) {
                        A2UiBlock(WebMedia.a2ui(block.card), fontScale = fontScale, onAction = {})
                    } else {
                        Line("${block.card.title} ${block.card.url}".trim(), size, colors.link)
                    }
                }
            }
        }
    }
}
