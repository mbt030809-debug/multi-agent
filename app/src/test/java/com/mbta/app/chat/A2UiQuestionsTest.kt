package com.mbta.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class A2UiQuestionsTest {

    private fun surface(vararg components: String) = A2UiParser.parse(
        """{"version":"v1.0","createSurface":{"surfaceId":"t","components":[${components.joinToString(",")}]}}"""
    )!!

    private fun box(id: String, type: String, vararg children: String) =
        """{"id":"$id","component":"$type","children":[${children.joinToString(",") { "\"$it\"" }}]}"""

    private fun text(id: String, text: String, variant: String = "") = """{"id":"$id","component":"Text","text":"$text","variant":"$variant"}"""

    private fun send(id: String, name: String) =
        """{"id":"$id","component":"Button","label":"$id","action":{"event":{"name":"$name"}}}"""

    private val divider = """{"id":"d","component":"Divider"}"""
    private val link = """{"id":"link","component":"Button","label":"열기","action":{"functionCall":{"call":"openUrl","args":{"url":"https://a.example"}}}}"""

    private fun two() = surface(
        box("root", "Column", "t1", "link", "go", "d", "t2", "r2", "d", "t3", "r3"),
        text("t1", "1. 설치"), link, send("go", "설치했어"), divider,
        text("t2", "2. 대기열"), box("r2", "Row", "keep", "undo"), send("keep", "그대로 둬"), send("undo", "되돌려"),
        text("t3", "3. 기록"), box("r3", "Row", "leave", "wipe"), send("leave", "남겨 둬"), send("wipe", "지워")
    )

    @Test
    fun 질문이_여러_개면_질문별로_버튼을_나눔() {
        val q = A2UiQuestions.of(two())
        assertEquals(listOf(listOf("go"), listOf("keep", "undo"), listOf("leave", "wipe")), q.map { it.options })
        assertEquals(listOf(false, true, true), q.map { it.required })
    }

    @Test
    fun 나눔선이_없어도_버튼_뒤의_글에서_질문을_나눔() {
        val q = A2UiQuestions.of(
            surface(
                box("root", "Column", "t1", "a", "b", "note", "t2", "c", "e"),
                text("t1", "색은?"), send("a", "빨강"), send("b", "파랑"), text("note", "나중에 바꿀 수 있음", "caption"),
                text("t2", "크기는?"), send("c", "크게"), send("e", "작게")
            )
        )
        assertEquals(listOf(listOf("a", "b"), listOf("c", "e")), q.map { it.options })
    }

    @Test
    fun 질문이_하나인_카드는_바로_보내는_카드로_둠() {
        val oneRow = surface(box("root", "Column", "q", "r"), text("q", "할까요?"), box("r", "Row", "a", "b"), send("a", "해"), send("b", "하지 마"))
        // 선택지마다 설명과 버튼을 상자로 묶은 카드
        val cards = surface(
            box("root", "Column", "q", "c1", "c2", "c3"), text("q", "어떻게 할까요?"),
            box("c1", "Card", "x1", "a"), text("x1", "나눠서 합니다."), send("a", "나눠서 해"),
            box("c2", "Card", "x2", "b"), text("x2", "1. 원인부터 봅니다."), send("b", "원인부터 봐"),
            box("c3", "Card", "x3", "c"), text("x3", "하지 않습니다."), send("c", "그만해")
        )
        val divided = surface(box("root", "Column", "q", "a", "b", "d", "c"), text("q", "할까요?"), send("a", "해"), send("b", "나눠서 해"), divider, send("c", "그만해"))
        listOf(oneRow, cards, divided).forEach { assertEquals(emptyList<A2UiQuestions.Question>(), A2UiQuestions.of(it)) }
    }

    @Test
    fun 상자로_묶은_선택지도_질문별로_모음() {
        val q = A2UiQuestions.of(
            surface(
                box("root", "Column", "t1", "c1", "c2", "t2", "c3", "c4"), text("t1", "먼저 할 일은?"), text("t2", "배포할까요?"),
                box("c1", "Card", "x1", "a"), text("x1", "설명 1"), send("a", "가"), box("c2", "Card", "x2", "b"), text("x2", "설명 2"), send("b", "나"),
                box("c3", "Card", "x3", "c"), text("x3", "설명 3"), send("c", "다"), box("c4", "Card", "x4", "e"), text("x4", "설명 4"), send("e", "라")
            )
        )
        assertEquals(listOf(listOf("a", "b"), listOf("c", "e")), q.map { it.options })
    }

    @Test
    fun 탭_안에_보내기_버튼이_있으면_바로_보내는_카드로_둠() {
        val s = surface(
            box("root", "Column", "t1", "a", "b", "t2", "c", "e", "tabs"), text("t1", "가?"), send("a", "1"), send("b", "2"),
            text("t2", "나?"), send("c", "3"), send("e", "4"),
            """{"id":"tabs","component":"Tabs","tabs":[{"title":"탭","child":"h"}]}""", send("h", "숨은 버튼")
        )
        assertTrue(A2UiQuestions.of(s).isEmpty())
    }

    @Test
    fun 모두_골라야_보낼_수_있고_다시_누르면_취소됨() {
        val q = A2UiQuestions.of(two())
        var picked = A2UiQuestions.pick(q, emptyMap(), "keep")
        assertFalse(A2UiQuestions.ready(q, picked))
        picked = A2UiQuestions.pick(q, picked, "undo")
        picked = A2UiQuestions.pick(q, picked, "leave")
        assertEquals(mapOf(1 to "undo", 2 to "leave"), picked)
        assertTrue(A2UiQuestions.ready(q, picked))
        assertFalse(A2UiQuestions.ready(q, A2UiQuestions.pick(q, picked, "leave")))
    }

    @Test
    fun 고른_답을_질문과_함께_한_글로_보냄() {
        val s = two()
        val q = A2UiQuestions.of(s)
        assertEquals(
            "[A2UI 액션: 질문 2개에 답함]\n- 2. 대기열 → 그대로 둬\n- 3. 기록 → 지워",
            A2UiQuestions.message(s, q, mapOf(1 to "keep", 2 to "wipe"), s.initialData)
        )
    }
}
