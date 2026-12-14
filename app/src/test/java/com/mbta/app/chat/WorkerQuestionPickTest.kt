package com.mbta.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test
    fun `실행이 끝나 참여 집합이 비어도 차트에 질문 대기로 남은 웹 서브의 카드는 통과한다`() {
        val got = pickWorkerQuestion(folder, emptySet(), mapOf("w1" to 100L), listOf(c("w1", card = "{c}")))
        assertEquals(WorkerQ("w1", "t-w1", "{c}", true), got)
        // 카드가 사라졌으면(답함) 질문 대기 기록이 남아 있어도 안 뜸
        assertNull(pickWorkerQuestion(folder, emptySet(), mapOf("w1" to 100L), listOf(c("w1", card = null))))
    }

    @Test
    fun `이전 실행의 질문 대기 잔여는 서브가 다른 폴더거나 카드·질문이 없으면 통과하지 않는다`() {
        assertNull(pickWorkerQuestion(folder, emptySet(), mapOf("w1" to 100L), listOf(c("w1", folderKey = "/f/b", card = "{c}"))))
        assertNull(pickWorkerQuestion(folder, emptySet(), mapOf("w1" to 100L), listOf(c("w1", web = false, ask = null))))
    }

    @Test
    fun `메인 질문이 있으면 서브 질문은 뒤로 미루고 없으면 서브 질문을 보인다`() {
        val w = WorkerQ("w1", "서브", "{c}", true)
        assertNull(questionForPanel("{main}", w))
        assertEquals(w, questionForPanel(null, w))
        assertNull(questionForPanel(null, null))
    }

    private val askJson = """{"questions":[{"question":"무엇을 할까요?","options":["가","나"],"multiSelect":false},{"question":"어느 쪽?","options":[{"label":"왼쪽","description":"좌"},"오른쪽"],"multiSelect":true}]}"""
    private fun withAsk(json: String) = "<<ASK>>$json<</ASK>>"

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

    @Test
    fun `코드 블록과 인라인 코드 안의 ASK 예시는 질문으로 오인하지 않고 닫는 태그 오타는 허용한다`() {
        val simpleJson = """{"question":"진행할까요?","options":["예","아니오"]}"""
        // 닫는 태그 오타 <<ASK>>, </ASK> 모두 허용
        assertEquals(simpleJson, askJsonOf("질문입니다\n<<ASK>>$simpleJson<<ASK>>"))
        assertEquals(simpleJson, askJsonOf("질문입니다\n<<ASK>>$simpleJson</ASK>"))
        assertTrue(com.mbta.app.agent.hasActiveAskMarker("질문입니다\n<<ASK>>$simpleJson<<ASK>>"))

        // 인라인 코드·코드 블록 안의 예시는 무시
        val inlineDoc = "파서 분석 결과: `<<ASK>>$simpleJson<</ASK>>` 형식을 씁니다.\n[결과] 완료 — 분석 완료"
        assertNull(askJsonOf(inlineDoc))
        assertTrue(!com.mbta.app.agent.hasActiveAskMarker(inlineDoc))

        val fencedDoc = "예시:\n```text\n<<ASK>>$simpleJson<</ASK>>\n```\n[결과] 완료 — 보고 완료"
        assertNull(askJsonOf(fencedDoc))
        assertTrue(!com.mbta.app.agent.hasActiveAskMarker(fencedDoc))

        // 코드 밖이지만 뒤에 [결과] 완료가 이어지면 설명 인용으로 보고 질문 대기 아님
        val finishedDoc = "참고: <<ASK>>$simpleJson<</ASK>>\n[결과] 완료 — 정리 끝"
        assertTrue(!com.mbta.app.agent.hasActiveAskMarker(finishedDoc))
    }
}
