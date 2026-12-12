package com.mbta.app.chat

import com.mbta.app.agent.askMarkerRegex
import com.mbta.app.model.AgentSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MainReplyTextTest {
    /** 실제로 메인이 돌려준 직접 답(PR #34 합치기 질문). directAnswer 안에 이스케이프된 질문 표식이 들어 있음 */
    private val rawDirectAnswer = """{"summary":"orch-audit-20261212 를 main 에 합치는 PR 을 만들었습니다.","newWorkers":[],"assignments":[],"chart":{"add":[],"rename":[],"link":[]},"directAnswer":"PR #34 를 만들었습니다: https://github.com/mbt030809-debug/multi-agent/pull/34\n\n- **범위:** `main` 보다 5커밋 앞서 있고 뒤처진 것은 없습니다(test229~233). 합치기 충돌 여부는 GitHub 가 아직 계산 중이라 '알 수 없음'으로 나옵니다.\n- **검증:** 브랜치에서 수동으로 돌린 CI 에서 Kotlin 단위 테스트 351건, JS 시험 119건, 릴리즈 APK 빌드가 통과했습니다. 브리지 시험 61건도 통과했습니다. 폰에서는 확인하지 못했습니다.\n- **합치기는 하지 않았습니다.** `main` 에 합치면 CI 가 `v0.8.72-test233` 릴리즈를 만들어 앱 내 업데이트에 바로 뜹니다.\n- **합친 뒤 할 일:** `scripts/mbta-bridge.py` 도 바뀌었으니 Termux 에서 브리지를 다시 시작해야 서브 지침이 반영됩니다. 돌고 있는 오케가 끊길 수 있어 작업이 없을 때 하세요.\n- **APK:** /data/data/com.termux/files/home/storage/downloads/MbtA-0.8.72-test233.apk\n\n<<ASK>>{\"question\":\"PR #34 를 어떻게 할까요?\",\"multiSelect\":false,\"options\":[\"폰에서 확인한 뒤 내가 합치기\",\"지금 main 에 합치기 (릴리즈 v0.8.72-test233 생성됨)\",\"그대로 두기\"]}<</ASK>>"}"""

    @Test
    fun directAnswerWithEscapedAskMarkerShowsOnlyTheAnswerAndKeepsTheQuestionCard() {
        val plan = readablePlanReply(rawDirectAnswer)!!
        assertFalse(plan.hasAssignments)
        assertTrue(plan.text.startsWith("PR #34 를 만들었습니다: https://github.com/mbt030809-debug/multi-agent/pull/34"))
        assertFalse(plan.text.contains("\"summary\"") || plan.text.contains("\"assignments\"") || plan.text.contains("newWorkers"))
        // JSON 이스케이프가 풀려 질문 표식이 정상 형식으로 남고 질문 카드로 읽힘
        assertTrue(askMarkerRegex.containsMatchIn(plan.text))
        val card = parseAskMarker(plan.text)
        assertNotNull(card)
        assertEquals("PR #34 를 어떻게 할까요?", card!!.title)
        assertEquals(3, card.options.size)
        assertEquals("그대로 두기", card.options.last())
    }

    @Test
    fun directAnswerWithoutAskMarkerAndSummaryFallback() {
        assertEquals(PlanReply("그냥 답입니다", false), readablePlanReply("""{"summary":"요약","newWorkers":[],"assignments":[],"directAnswer":"그냥 답입니다"}"""))
        // directAnswer 가 비면 summary
        assertEquals(PlanReply("요약만", false), readablePlanReply("""{"summary":"요약만","assignments":[],"directAnswer":""}"""))
        // 코드 블록으로 감싼 답
        assertEquals("답", readablePlanReply("```json\n{\"assignments\":[],\"directAnswer\":\"답\"}\n```")!!.text)
    }

    @Test
    fun planWithAssignmentsIsMarkedAndNeverReturnsRawJson() {
        val plan = readablePlanReply("""{"summary":"둘에게 배분","assignments":[{"sessionId":"w1","task":"일","stepId":"s1"}],"directAnswer":""}""")!!
        assertTrue(plan.hasAssignments)
        assertEquals("둘에게 배분", plan.text)
    }

    @Test
    fun otherJsonOrPlainTextIsLeftAlone() {
        assertNull(readablePlanReply("""{"name":"x","items":[1,2]}"""))
        assertNull(readablePlanReply("그냥 글 {중괄호} 있음"))
        assertNull(readablePlanReply("""{"assignments":[{"sessionId":"w1" """))
        assertNull(readablePlanReply(""))
        assertEquals("원문 그대로", mainReplyForDisplay("원문 그대로"))
        assertEquals("""{"name":"x"}""", mainReplyForDisplay("""{"name":"x"}"""))
        assertEquals("대신 쓸 글", mainReplyForDisplay("""{"assignments":[],"directAnswer":""}""", fallback = "대신 쓸 글"))
    }

    @Test
    fun reattachedFolderMainReplyIsReadableText() {
        assertTrue(folderMainReattachText(rawDirectAnswer).startsWith("PR #34 를 만들었습니다"))
        assertEquals("일반 글", folderMainReattachText("일반 글"))
        val notSent = folderMainReattachText("""{"summary":"둘에게 배분","assignments":[{"sessionId":"w1","task":"일"}],"directAnswer":""}""")
        assertTrue(notSent.startsWith("⚠️ 앱이 다시 시작되는 사이 도착한 메인의 배분") && notSent.endsWith("둘에게 배분"))
        assertFalse(notSent.contains("assignments"))
    }

    @Test
    fun remoteLogMergeSkipsFolderMainBecauseItsLogHasRawPlanJson() {
        assertFalse(RemoteMerge.appliesTo(AgentSession(id = "m", title = "메인", isFolderMain = true)))
        assertTrue(RemoteMerge.appliesTo(AgentSession(id = "s", title = "일반")))
    }

    @Test
    fun rawJsonShownAsMessageLooksLikeTheReportedSymptom() {
        // 원문 JSON 이 말풍선 글이 되면: 이스케이프된 질문 표식(\")은 표식으로 걸려 글에서 빠지고 카드는 못 만들며, 글은 JSON 그대로 보임
        val shown = com.mbta.app.agent.stripAskMarker(rawDirectAnswer)
        assertTrue(shown.startsWith("{\"summary\""))
        assertTrue(shown.endsWith("\\n\\n\"}"))
        assertFalse(shown.contains("<<ASK>>"))
        assertNull(parseAskMarker(rawDirectAnswer))
    }
}
