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
}
