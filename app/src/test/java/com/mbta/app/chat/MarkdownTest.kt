package com.mbta.app.chat

import com.mbta.app.model.WebMedia
import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownTest {
    @Test
    fun onlySentencesAndListItemsFollowEachOtherWithoutAGap() {
        val blocks = Markdown.blocks("첫 문장\n\n둘째 문장\n- 하나\n- 둘\n\n## 제목\n본문\n\n> 인용\n\n끝")
        val joined = blocks.zipWithNext { a, b -> Markdown.flows(a, b) }
        // 문장→문장→목록→목록 은 붙고, 제목·인용의 앞뒤에는 빈칸을 둠
        assertEquals(listOf(true, true, true, false, false, false, false), joined)
    }

    @Test
    fun headingsListsAndParagraphsKeepStructure() {
        assertEquals(
            listOf(
                MdBlock.Heading(2, "제목"),
                MdBlock.Paragraph("첫 줄\n둘째 줄"),
                MdBlock.ListItem(0, "•", "가\n이어지는 줄"),
                MdBlock.ListItem(1, "◦", "나"),
                MdBlock.ListItem(0, "3.", "다"),
                MdBlock.Rule,
                MdBlock.Quote("인용\n둘")
            ),
            Markdown.blocks("## 제목\n첫 줄\n둘째 줄\n\n- 가\n  이어지는 줄\n  - 나\n3. 다\n---\n> 인용\n> 둘")
        )
    }

    @Test
    fun formulasBecomeBlocksAndSpans() {
        assertEquals(
            listOf(
                MdBlock.Paragraph("식"),
                MdBlock.Formula("a = \\frac{1}{2}"),
                MdBlock.Formula("b\n+ c"),
                MdBlock.Paragraph("\\[1] 참고")
            ),
            Markdown.blocks("식\n\\[a = \\frac{1}{2}\\]\n\\[\nb\n+ c\n\\]\n\\[1] 참고")
        )
        assertEquals(listOf(MdBlock.Paragraph("\\[a\\] 와 \\[b\\]")), Markdown.blocks("\\[a\\] 와 \\[b\\]"))
        assertEquals(
            listOf(MdSpan("값 "), MdSpan("R_{보정}", bold = true, math = true), MdSpan(" 임", bold = true)),
            Markdown.spans("값 **\\(R_{보정}\\) 임**")
        )
    }

    @Test
    fun tableNeedsDividerLine() {
        assertEquals(
            listOf(MdBlock.Table(listOf(listOf("A", "B"), listOf("1", "2")))),
            Markdown.blocks("| A | B |\n| --- | --- |\n| 1 | 2 |")
        )
        assertEquals(listOf(MdBlock.Paragraph("| 그냥 | 글 |")), Markdown.blocks("| 그냥 | 글 |"))
    }

    @Test
    fun inlineStyles() {
        assertEquals(
            listOf(
                MdSpan("앞 "),
                MdSpan("굵게 ", bold = true),
                MdSpan("a_b", bold = true, code = true),
                MdSpan(" "),
                MdSpan("링크", link = "https://a.com/x"),
                MdSpan(" "),
                MdSpan("파일", link = "file:///sdcard/a.txt")
            ),
            Markdown.spans("앞 **굵게 `a_b`** [링크](https://a.com/x) [파일](file:///sdcard/a.txt)")
        )
        assertEquals(listOf(MdSpan("2 ** 3 ** 4")), Markdown.spans("2 ** 3 ** 4"))
    }

    @Test
    fun imagesAndMediaBecomeBlocks() {
        assertEquals(
            listOf(
                MdBlock.Paragraph("앞"),
                MdBlock.Image("a", "https://x.test/a.png", null),
                MdBlock.Paragraph("뒤"),
                MdBlock.Media(WebMedia.Card(WebMedia.CardKind.WIDGET, "지도", "https://x.test/c"))
            ),
            Markdown.blocks("앞 ![a](https://x.test/a.png) 뒤\n\n[🧩 지도](https://x.test/c)")
        )
    }
}
