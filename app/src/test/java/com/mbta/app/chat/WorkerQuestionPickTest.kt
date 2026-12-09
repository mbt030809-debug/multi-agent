package com.mbta.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WorkerQuestionPickTest {
    private val folder = "/f/a"
    private fun c(
        id: String, folderKey: String = folder, main: Boolean = false, sending: Boolean = false, web: Boolean = true,
        card: String? = null, ask: String? = null, askTime: Long = 100L
    ) = WorkerQCandidate(id, "t-$id", folderKey, main, sending, web, card, ask, askTime)

    @Test
    fun `이번 오케에 참여한 웹 서브의 카드만 통과한다`() {
        val got = pickWorkerQuestion(folder, setOf("w1"), emptyMap(), listOf(
            c("w2", sending = true, card = "{c2}"), c("w1", sending = true, card = "{c1}")
        ))
        assertEquals(WorkerQ("w1", "t-w1", "{c1}", true), got)
    }

    @Test
    fun `같은 폴더의 일반 세션 질문은 오케에 뜨지 않는다`() {
        assertNull(pickWorkerQuestion(folder, setOf("w1"), emptyMap(), listOf(c("chat", sending = true, card = "{c}"))))
        // 오케가 돌지 않을 때(참여 집합이 비어 있음)도 마찬가지
        assertNull(pickWorkerQuestion(folder, emptySet(), emptyMap(), listOf(c("w1", sending = true, card = "{c}"))))
    }

    @Test
    fun `다른 폴더 세션과 폴더 메인 세션은 거른다`() {
        val list = listOf(c("x", folderKey = "/f/b", sending = true, card = "{c}"), c("m", main = true, sending = true, card = "{c}"))
        assertNull(pickWorkerQuestion(folder, setOf("x", "m"), mapOf("x" to 200L, "m" to 200L), list))
    }

    @Test
    fun `전송 중이 아닌 웹 서브의 카드는 통과하지 않는다`() {
        assertNull(pickWorkerQuestion(folder, setOf("w1"), emptyMap(), listOf(c("w1", sending = false, card = "{c}"))))
    }

    @Test
    fun `CLI 질문은 차트에 질문 대기로 남은 서브의 오케 결과일 때만 통과한다`() {
        val ask = "{a}"
        assertEquals(WorkerQ("w1", "t-w1", ask, false), pickWorkerQuestion(folder, emptySet(), mapOf("w1" to 100L), listOf(c("w1", web = false, ask = ask, askTime = 100L))))
        // 차트에 없음
        assertNull(pickWorkerQuestion(folder, emptySet(), emptyMap(), listOf(c("w1", web = false, ask = ask))))
        // 오케 뒤에 사용자가 직접 나눈 대화의 질문 (단계 수정 시각보다 늦음)
        assertNull(pickWorkerQuestion(folder, emptySet(), mapOf("w1" to 100L), listOf(c("w1", web = false, ask = ask, askTime = 101L))))
        // 전송 중이거나 웹 연결이면 제외
        assertNull(pickWorkerQuestion(folder, emptySet(), mapOf("w1" to 100L), listOf(c("w1", web = false, sending = true, ask = ask))))
        assertNull(pickWorkerQuestion(folder, emptySet(), mapOf("w1" to 100L), listOf(c("w1", web = true, ask = ask))))
    }

    @Test
    fun `되살린 질문은 시각이 0이라 그대로 통과한다`() {
        val got = pickWorkerQuestion(folder, emptySet(), mapOf("w1" to 100L), listOf(c("w1", web = false, ask = "{r}", askTime = 0L)))
        assertEquals("{r}", got?.json)
    }
}
