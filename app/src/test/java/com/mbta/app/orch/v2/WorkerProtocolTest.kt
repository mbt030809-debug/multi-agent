package com.mbta.app.orch.v2

import com.mbta.app.model.orch2.ReportKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkerProtocolTest {
    @Test
    fun parsesAllThreeStatuses() {
        assertEquals(ReportKind.DONE, parseWorkerReport("""{"status":"done","summary":"끝"}""")?.kind)
        val q = parseWorkerReport("""{"status":"need_user","summary":"확인","question":"어느 것?"}""")
        assertEquals(ReportKind.NEED_USER, q?.kind)
        assertEquals("어느 것?", q?.question)
        val a = parseWorkerReport("""{"status":"need_approval","summary":"배포","step":"deploy"}""")
        assertEquals(ReportKind.NEED_APPROVAL, a?.kind)
        assertEquals("deploy", a?.step)
    }

    @Test
    fun readsOutputsAndMemorySuggestions() {
        val r = parseWorkerReport("""앞말 {"status":"done","summary":"s","outputs":["a.md","b.md"],"memory_suggestions":["m1"]} 뒷말""")
        assertEquals(listOf("a.md", "b.md"), r?.outputs)
        assertEquals(listOf("m1"), r?.memorySuggestions)
    }

    @Test
    fun brokenOrUnknownStatusIsNull() {
        assertNull(parseWorkerReport("보고 없음"))
        assertNull(parseWorkerReport("""{"status":"maybe","summary":"x"}"""))
        assertNull(parseWorkerReport("""{"status":"done",""")) // 깨진 JSON
    }

    @Test
    fun needApprovalWithoutStepIsNull() {
        assertNull(parseWorkerReport("""{"status":"need_approval","summary":"배포"}"""))
        assertNull(parseWorkerReport("""{"status":"need_approval","summary":"배포","step":"  "}"""))
    }

    @Test
    fun needUserWithoutQuestionIsNull() {
        assertNull(parseWorkerReport("""{"status":"need_user","summary":"확인 필요"}"""))
        assertNull(parseWorkerReport("""{"status":"need_user","summary":"확인 필요","question":"  "}"""))
    }

    @Test
    fun firstBriefHasOriginalMessagesMemoryAndFormat() {
        val p = buildWorkerPrompt("정리", listOf("원문 하나", "원문 둘"), "메모 내용")
        assertTrue(p.contains("(1) 원문 하나"))
        assertTrue(p.contains("(2) 원문 둘"))
        assertTrue(p.contains("메모 내용"))
        assertTrue(p.contains(WORKER_REPORT_FORMAT))
    }

    @Test
    fun resumePromptCarriesOnlyUnreadLines() {
        val p = buildWorkerResumePrompt(listOf("추가 요청"))
        assertTrue(p.contains("추가 요청"))
        assertTrue(!p.contains("[사용자 요청 원문]"))
    }

    @Test
    fun workerSystemPromptForbidsPublishing() {
        assertTrue(WORKER_SYSTEM_PROMPT.contains("need_approval"))
        assertTrue(WORKER_SYSTEM_PROMPT.contains("실행하지 말고"))
    }

    @Test
    fun workerPromptsIncludeV2ScopeContractAndChangeRequest() {
        assertTrue(WORKER_SYSTEM_PROMPT.contains("scope"))
        assertTrue(WORKER_SYSTEM_PROMPT.contains("contract_id"))
        assertTrue(WORKER_SYSTEM_PROMPT.contains("change_request"))
        assertTrue(WORKER_REPORT_FORMAT.contains("change_request"))

        val p = buildWorkerPrompt(
            title = "브리지 수정",
            lines = listOf("API 추가"),
            memory = "메모",
            scopeGlobs = listOf("scripts/mbta-bridge.py"),
            contractId = "wiki-api",
            contractHash = "sha-abc",
            track = "FULL",
        )
        assertTrue(p.contains("트랙: FULL"))
        assertTrue(p.contains("scripts/mbta-bridge.py"))
        assertTrue(p.contains("contract_id=wiki-api"))
        assertTrue(p.contains("contract_hash=sha-abc"))
        assertTrue(!p.contains("[작업 규칙]"))
        assertTrue(!WORKER_SYSTEM_PROMPT.contains("{\"contract_id\""))

        val nullCr = parseWorkerReport("""{"status":"done","summary":"ok","change_request":{"contract_id":"null","reason":""}}""")
        assertNull(nullCr?.changeRequest)
    }

    @Test
    fun formatRetryPromptNamesWhyTheReportWasRejected() {
        assertEquals("JSON 객체가 없다", diagnoseWorkerReport("끝났어요"))
        assertEquals("JSON 문법이 틀렸다", diagnoseWorkerReport("{status: done}"))
        assertTrue(diagnoseWorkerReport("""{"status":"finished"}""").contains("done·need_user·need_approval"))
        assertTrue(diagnoseWorkerReport("""{"status":"need_user","question":""}""").contains("question"))
        assertTrue(diagnoseWorkerReport("""{"status":"need_approval"}""").contains("step"))
        val retry = buildWorkerFormatRetryPrompt("JSON 객체가 없다")
        assertTrue(retry.contains("(JSON 객체가 없다)"))
        assertTrue(retry.contains("[보고 형식]"))
    }

    @Test
    fun workerPromptForbidsSubAgentsAndAsksLongResultsInFiles() {
        assertTrue(WORKER_SYSTEM_PROMPT.contains("하위 워커를 만들지 마라"))
        assertTrue(WORKER_SYSTEM_PROMPT.contains("outputs 에 경로만"))
    }
}
