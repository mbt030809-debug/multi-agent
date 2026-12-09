package com.mbta.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkerQuestionAnswererTest {
    private class Sent(val key: String, val title: String, val indices: List<Int>, val text: String, val result: (Boolean) -> Unit)

    private fun fixture(): Triple<ChatRunState, WorkerQuestionAnswerer, MutableList<Sent>> {
        val state = ChatRunState()
        val sent = mutableListOf<Sent>()
        return Triple(state, WorkerQuestionAnswerer(state) { k, t, i, x, cb -> sent.add(Sent(k, t, i, x, cb)) }, sent)
    }

    @Test
    fun `답은 그 서브의 웹 키로만 가고 메인의 전송 상태와 대기열은 건드리지 않는다`() {
        val (state, answerer, sent) = fixture()
        state.webQuestionMap["w1"] = "카드"
        state.sendingMap["main"] = true
        state.queuedPromptsMap["main"] = listOf("기존")
        assertTrue(answerer.answer("w1", "conn#w1", "질문", listOf(1), "") {})
        assertEquals(1, sent.size)
        assertEquals("conn#w1", sent[0].key)
        assertEquals("질문", sent[0].title)
        assertEquals(listOf(1), sent[0].indices)
        // 보내는 즉시 질문 표시는 지워짐 (서브가 진행 중으로 보임)
        assertNull(state.webQuestionMap["w1"])
        assertEquals(true, state.sendingMap["main"])
        assertEquals(listOf("기존"), state.queuedPromptsMap["main"])
        assertEquals(setOf("main"), state.sendingMap.keys.toSet())
    }

    @Test
    fun `성공하면 질문 표시는 돌아오지 않는다`() {
        val (state, answerer, sent) = fixture()
        state.webQuestionMap["w1"] = "카드"
        var result: Boolean? = null
        answerer.answer("w1", "k", "질문", emptyList(), "직접") { result = it }
        sent[0].result(true)
        assertEquals(true, result)
        assertNull(state.webQuestionMap["w1"])
        assertFalse(answerer.isAnswering("w1"))
    }

    @Test
    fun `전송에 실패하면 같은 카드가 되살아나 다시 답할 수 있다`() {
        val (state, answerer, sent) = fixture()
        state.webQuestionMap["w1"] = "카드"
        var result: Boolean? = null
        answerer.answer("w1", "k", "질문", listOf(0), "") { result = it }
        sent[0].result(false)
        assertEquals(false, result)
        assertEquals("카드", state.webQuestionMap["w1"])
        assertTrue(answerer.answer("w1", "k", "질문", listOf(0), "") {})
        assertEquals(2, sent.size)
    }

    @Test
    fun `이미 다른 질문으로 넘어갔으면 실패해도 새 질문을 덮어쓰지 않는다`() {
        val (state, answerer, sent) = fixture()
        state.webQuestionMap["w1"] = "옛 카드"
        answerer.answer("w1", "k", "옛 질문", listOf(0), "") {}
        state.webQuestionMap["w1"] = "새 카드"
        sent[0].result(false)
        assertEquals("새 카드", state.webQuestionMap["w1"])
    }

    @Test
    fun `같은 서브에 처리 중인 답이 있으면 두 번째 답은 보내지 않는다`() {
        val (state, answerer, sent) = fixture()
        state.webQuestionMap["w1"] = "카드"
        assertTrue(answerer.answer("w1", "k", "질문", listOf(0), "") {})
        assertFalse(answerer.answer("w1", "k", "질문", listOf(1), "") {})
        assertEquals(1, sent.size)
        // 다른 서브는 따로 답할 수 있음
        state.webQuestionMap["w2"] = "카드2"
        assertTrue(answerer.answer("w2", "k2", "질문2", listOf(0), "") {})
        assertEquals(2, sent.size)
    }

    // ---- CLI·API 서브 질문 ----
    private val askJson = """{"questions":[{"question":"무엇을 할까요?","options":["가","나"],"multiSelect":false},{"question":"어느 쪽?","options":[{"label":"왼쪽","description":"좌"},"오른쪽"],"multiSelect":true}]}"""

    @Test
    fun `답에 든 질문 표식에서 질문과 선택지를 읽는다`() {
        val content = "❓ 서브 세션이 사용자 질문으로 멈췄습니다\n<<ASK>>$askJson<</ASK>>"
        assertEquals(askJson, askJsonOf(content))
        assertNull(askJsonOf("그냥 답"))
        val q0 = parseAskMarker(withAsk(askJson), 0)!!
        assertEquals("(1/2) 무엇을 할까요?", q0.title)
        assertEquals(listOf("가", "나"), q0.options)
        assertEquals(2, q0.total)
        val q1 = parseAskMarker(withAsk(askJson), 1)!!
        assertEquals(listOf("왼쪽 — 좌", "오른쪽"), q1.options)
        assertTrue(q1.multiSelect)
    }

    private fun withAsk(json: String) = "<<ASK>>$json<</ASK>>"

    @Test
    fun `선택지와 직접 입력으로 보낼 글을 만든다`() {
        val opts = listOf("가", "나", "다")
        assertEquals("나", composeAskAnswer(opts, setOf(1), ""))
        assertEquals("선택:\n1. 가\n2. 다", composeAskAnswer(opts, setOf(2, 0), ""))
        assertEquals("가\n\n기타 의견", composeAskAnswer(opts, setOf(0), " 기타 의견 "))
        assertEquals("직접만", composeAskAnswer(opts, emptySet(), "직접만"))
        assertEquals("▪ 질문1\n→ 가\n\n▪ 질문2\n→ 나", combineAskAnswers(listOf("질문1" to "가", "질문2" to "나")))
        assertEquals("가", combineAskAnswers(listOf("질문1" to "가")))
    }

    private class AskFixture {
        val state = ChatRunState()
        val sentTo = mutableListOf<Pair<String, String>>()
        var accept = true
        var currentJson: String? = "Q1"
        val answerer = WorkerAskAnswerer(state, current = { currentJson }, send = { id, text -> sentTo.add(id to text); accept })
    }

    @Test
    fun `CLI 서브의 답은 그 서브 세션으로만 가고 메인 상태는 그대로다`() {
        val f = AskFixture()
        f.state.sendingMap["main"] = true
        f.state.queuedPromptsMap["main"] = listOf("기존")
        assertTrue(f.answerer.answer("w1", "Q1", "가"))
        assertEquals(listOf("w1" to "가"), f.sentTo)
        assertEquals(true, f.state.sendingMap["main"])
        assertEquals(listOf("기존"), f.state.queuedPromptsMap["main"])
        assertEquals(setOf("main"), f.state.sendingMap.keys.toSet())
        assertTrue(f.answerer.isAnswering("w1"))
    }

    @Test
    fun `CLI 서브 응답이 실패로 끝나면 같은 질문이 되살아난다`() {
        val f = AskFixture()
        f.answerer.answer("w1", "Q1", "가")
        f.answerer.settled("w1", "Q1", failed = true)
        assertEquals("Q1", f.answerer.restored["w1"])
        assertFalse(f.answerer.isAnswering("w1"))
        // 되살린 질문에 다시 답할 수 있고, 보내는 즉시 되살린 표시는 지워짐
        f.currentJson = "다른 글"
        assertTrue(f.answerer.answer("w1", "Q1", "나"))
        assertNull(f.answerer.restored["w1"])
        f.answerer.settled("w1", "Q1", failed = false)
        assertNull(f.answerer.restored["w1"])
    }

    @Test
    fun `CLI 서브 전달에 실패하면 보냈다고 하지 않고 질문을 되살린다`() {
        val f = AskFixture()
        f.accept = false
        assertFalse(f.answerer.answer("w1", "Q1", "가"))
        assertEquals("Q1", f.answerer.restored["w1"])
        assertFalse(f.answerer.isAnswering("w1"))
    }

    @Test
    fun `CLI 서브가 다음 질문으로 넘어갔거나 바쁘거나 처리 중이거나 빈 답이면 보내지 않는다`() {
        val f = AskFixture()
        f.currentJson = "Q2"
        assertFalse(f.answerer.answer("w1", "Q1", "가"))
        f.currentJson = "Q1"
        f.state.sendingMap["w1"] = true
        assertFalse(f.answerer.answer("w1", "Q1", "가"))
        f.state.sendingMap["w1"] = false
        assertFalse(f.answerer.answer("w1", "Q1", "  "))
        assertTrue(f.answerer.answer("w1", "Q1", "가"))
        assertFalse(f.answerer.answer("w1", "Q1", "나"))
        assertEquals(1, f.sentTo.size)
    }
}
