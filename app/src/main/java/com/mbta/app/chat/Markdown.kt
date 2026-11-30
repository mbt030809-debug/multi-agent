package com.mbta.app.chat

/** 답변 본문(마크다운)의 블록. 코드 블록(```)은 화면에서 먼저 떼어낸 뒤 나머지를 해석 */
sealed class MdBlock {
    data class Paragraph(val text: String) : MdBlock()
    data class Heading(val level: Int, val text: String) : MdBlock()
    /** depth 0 이 바깥 목록. marker 는 화면에 그릴 글머리(•, ◦, 3.) */
    data class ListItem(val depth: Int, val marker: String, val text: String) : MdBlock()
    data class Quote(val text: String) : MdBlock()
    data class Table(val rows: List<List<String>>) : MdBlock()
    object Rule : MdBlock()
}

/** 글 한 줄 안의 꾸밈 */
data class MdSpan(
    val text: String,
    val bold: Boolean = false,
    val code: Boolean = false,
    val link: String? = null
)

object Markdown {
    private val heading = Regex("^\\s{0,3}(#{1,6})\\s+(.+)$")
    private val rule = Regex("^\\s*(-{3,}|\\*{3,}|_{3,})\\s*$")
    private val tableDivider = Regex("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$")
    private val listLine = Regex("^( *)([-*•◦]|\\d{1,3}[.)])\\s+(.*)$")
    private val quoteLine = Regex("^\\s*>\\s?(.*)$")
    private val inline = Regex("`([^`\\n]+)`|\\*\\*(?=\\S)(.+?)(?<=\\S)\\*\\*|\\[([^\\]\\n]+)]\\((https?://[^)\\s]+)\\)")

    fun blocks(text: String): List<MdBlock> {
        val lines = text.replace("\r", "").split('\n')
        val out = mutableListOf<MdBlock>()
        val paragraph = mutableListOf<String>()
        fun flush() {
            if (paragraph.isNotEmpty()) out.add(MdBlock.Paragraph(paragraph.joinToString("\n")))
            paragraph.clear()
        }
        var i = 0
        // 바로 앞 줄이 목록 항목이면 들여쓴 다음 줄은 그 항목에 이어 붙임
        var afterItem = false
        while (i < lines.size) {
            val line = lines[i]
            val head = heading.matchEntire(line)
            val item = listLine.matchEntire(line)
            val quote = quoteLine.matchEntire(line)
            when {
                line.isBlank() -> {
                    flush()
                    afterItem = false
                }
                head != null -> {
                    flush()
                    out.add(MdBlock.Heading(head.groupValues[1].length, head.groupValues[2].trim()))
                    afterItem = false
                }
                rule.matches(line) -> {
                    flush()
                    out.add(MdBlock.Rule)
                    afterItem = false
                }
                line.trimStart().startsWith("|") && i + 1 < lines.size &&
                    lines[i + 1].contains('|') && tableDivider.matches(lines[i + 1]) -> {
                    flush()
                    val rows = mutableListOf(cells(line))
                    i += 2
                    while (i < lines.size && lines[i].trimStart().startsWith("|")) {
                        rows.add(cells(lines[i]))
                        i++
                    }
                    out.add(MdBlock.Table(rows))
                    afterItem = false
                    continue
                }
                item != null -> {
                    flush()
                    val depth = (item.groupValues[1].length / 2).coerceAtMost(3)
                    val raw = item.groupValues[2]
                    val marker = if (raw[0].isDigit()) raw else if (depth == 0) "•" else "◦"
                    out.add(MdBlock.ListItem(depth, marker, item.groupValues[3]))
                    afterItem = true
                }
                quote != null -> {
                    flush()
                    val last = out.lastOrNull()
                    if (last is MdBlock.Quote && i > 0 && quoteLine.matches(lines[i - 1])) {
                        out[out.lastIndex] = MdBlock.Quote(last.text + "\n" + quote.groupValues[1])
                    } else {
                        out.add(MdBlock.Quote(quote.groupValues[1]))
                    }
                    afterItem = false
                }
                afterItem && line.startsWith("  ") -> {
                    val last = out.last() as MdBlock.ListItem
                    out[out.lastIndex] = last.copy(text = last.text + "\n" + line.trim())
                }
                else -> {
                    paragraph.add(line)
                    afterItem = false
                }
            }
            i++
        }
        flush()
        return out
    }

    private fun cells(line: String): List<String> =
        line.trim().removePrefix("|").removeSuffix("|").split('|').map { it.trim() }

    fun spans(text: String, bold: Boolean = false): List<MdSpan> {
        val out = mutableListOf<MdSpan>()
        var last = 0
        for (m in inline.findAll(text)) {
            if (m.range.first > last) out.add(MdSpan(text.substring(last, m.range.first), bold))
            val code = m.groups[1]?.value
            val strong = m.groups[2]?.value
            when {
                code != null -> out.add(MdSpan(code, bold, code = true))
                strong != null -> out.addAll(spans(strong, bold = true))
                else -> out.add(MdSpan(m.groupValues[3], bold, link = m.groupValues[4]))
            }
            last = m.range.last + 1
        }
        if (last < text.length) out.add(MdSpan(text.substring(last), bold))
        return out
    }
}
