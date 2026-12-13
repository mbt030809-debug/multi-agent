package com.mbta.app.orch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EvaluatorPolicyTest {
    @Test
    fun verifyLevelControlsEvaluationAndRejectLimit() {
        assertFalse(EvaluatorPolicy.shouldEvaluate(VerifyLevel.NONE))
        assertTrue(EvaluatorPolicy.shouldEvaluate(VerifyLevel.TEST))
        assertTrue(EvaluatorPolicy.shouldEvaluate(VerifyLevel.ADB))

        assertTrue(EvaluatorPolicy.canRetryAfterReject(0))
        assertTrue(EvaluatorPolicy.canRetryAfterReject(1))
        assertFalse(EvaluatorPolicy.canRetryAfterReject(2))
    }

    @Test
    fun parsesJsonAndTextVerdicts() {
        val passJson = EvaluatorPolicy.parseVerdict("""{"verdict":"PASS","summary":"모든 테스트 통과","feedback":""}""")
        assertEquals(EvalVerdict.PASS, passJson.verdict)
        assertEquals("모든 테스트 통과", passJson.summary)

        val failJson = EvaluatorPolicy.parseVerdict("""설명...\n{"verdict":"FAIL","summary":"회귀 발생","feedback":"버튼 숨김 누락"}""")
        assertEquals(EvalVerdict.FAIL, failJson.verdict)
        assertEquals("버튼 숨김 누락", failJson.feedback)

        val passText = EvaluatorPolicy.parseVerdict("검증 완료\n[판정] PASS")
        assertEquals(EvalVerdict.PASS, passText.verdict)

        val failText = EvaluatorPolicy.parseVerdict("크래시 발견\n[판정] FAIL")
        assertEquals(EvalVerdict.FAIL, failText.verdict)

        assertEquals(EvalVerdict.UNKNOWN, EvaluatorPolicy.parseVerdict("아무 말").verdict)
    }

    @Test
    fun evaluatorPromptIncludesPlanPathAndAdbGuidance() {
        val prompt = EvaluatorPolicy.buildEvaluatorPrompt(".mbta/plans/p1.md", VerifyLevel.ADB, "1 file changed", attempt = 2)
        assertTrue(prompt.contains(".mbta/plans/p1.md"))
        assertTrue(prompt.contains("시도 #2"))
        assertTrue(prompt.contains("adb"))
        assertTrue(prompt.contains("1 file changed"))
    }
}
