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
}
