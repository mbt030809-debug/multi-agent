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
    /** 따로 한 줄을 차지하는 수식 (LaTeX 원문) */
    data class Formula(val tex: String) : MdBlock()
}

/** 글 한 줄 안의 꾸밈 */
data class MdSpan(
    val text: String,
    val bold: Boolean = false,
    val code: Boolean = false,
    val link: String? = null,
    /** text 가 LaTeX 원문인 문장 속 수식 */
    val math: Boolean = false
)

object Markdown {
    private val heading = Regex("^\\s{0,3}(#{1,6})\\s+(.+)$")
    private val rule = Regex("^\\s*(-{3,}|\\*{3,}|_{3,})\\s*$")
    private val tableDivider = Regex("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$")
    private val listLine = Regex("^( *)([-*•◦]|\\d{1,3}[.)])\\s+(.*)$")
    private val quoteLine = Regex("^\\s*>\\s?(.*)$")
    private val inline = Regex("`([^`\\n]+)`|\\*\\*(?=\\S)(.+?)(?<=\\S)\\*\\*|\\[([^\\]\\n]+)]\\(((?:https?|file)://[^)\\s]+)\\)|\\\\\\((.+?)\\\\\\)")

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
            val formula = formulaAt(lines, i)
            when {
                formula != null -> {
                    flush()
                    out.add(MdBlock.Formula(formula.first))
                    afterItem = false
                    i = formula.second
                    continue
                }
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

    /** start 줄에서 시작하는 \[ \] 수식과 그 다음 줄 번호. 한 줄이거나, \[ 만 있는 줄부터 \] 로 끝나는 줄까지 */
    private fun formulaAt(lines: List<String>, start: Int): Pair<String, Int>? {
        val first = lines[start].trim()
        if (!first.startsWith("\\[")) return null
        var end = start
        if (!first.endsWith("\\]")) {
            if (first != "\\[") return null
            do {
                end++
                if (end >= lines.size || lines[end].isBlank()) return null
            } while (!lines[end].trim().endsWith("\\]"))
        }
        val tex = lines.subList(start, end + 1).joinToString("\n") { it.trim() }
            .removePrefix("\\[").removeSuffix("\\]").trim()
        // 한 줄에 수식이 여러 개면 문장으로 봄
        return if (tex.isEmpty() || tex.contains("\\]")) null else tex to end + 1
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
                m.groups[5] != null -> out.add(MdSpan(m.groupValues[5], bold, math = true))
                else -> out.add(MdSpan(m.groupValues[3], bold, link = m.groupValues[4]))
            }
            last = m.range.last + 1
        }
        if (last < text.length) out.add(MdSpan(text.substring(last), bold))
        return out
    }
}
