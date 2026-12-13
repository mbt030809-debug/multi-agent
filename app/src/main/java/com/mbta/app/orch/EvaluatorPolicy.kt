package com.mbta.app.orch

import org.json.JSONObject

/** 평가 골드피쉬(디버깅 세션)의 독립 판정 결과 */
enum class EvalVerdict { PASS, FAIL, UNKNOWN }

data class EvalResult(
    val verdict: EvalVerdict,
    val summary: String,
    val feedback: String
)

/**
 * 엘리펀트-골드피쉬 평가 정책 (순수 함수).
 * 구현 세션과 분리된 새 디버깅 세션이 플랜의 완료 기준 + diff + 테스트/adb만으로 독립 판정한다.
 */
object EvaluatorPolicy {
    /** 평가 반려 → 재구현 루프 최대 횟수 (초과 시 메인이 사용자에게 보고) */
    const val MAX_REJECT_RETRIES = 2

    fun shouldEvaluate(verify: VerifyLevel): Boolean = verify != VerifyLevel.NONE

    fun canRetryAfterReject(rejectCount: Int): Boolean = rejectCount < MAX_REJECT_RETRIES

    /** 평가 전용 디버깅 세션(골드피쉬) 프롬프트 조립 — 구현 대화 맥락을 배제한다 */
    fun buildEvaluatorPrompt(
        planRelPath: String,
        verify: VerifyLevel,
        diffStat: String = "",
        attempt: Int = 1,
        fallbackGoal: String = "",
        implementationSummary: String = ""
    ): String = buildString {
        append("당신은 구현 세션과 완전히 분리된 독립 평가·디버깅 세션(골드피쉬)입니다.\n")
        append("구현 과정의 가정에 기대지 말고, 저장된 플랜 파일의 완료 기준과 실제 코드·테스트 결과만으로 냉정하게 판정하세요.\n\n")
        if (planRelPath.isNotBlank()) {
            append("[플랜 파일] ").append(planRelPath).append('\n')
        }
        if (fallbackGoal.isNotBlank()) {
            append("[작업 목표]\n").append(fallbackGoal.trim()).append('\n')
        }
        if (implementationSummary.isNotBlank()) {
            append("\n[구현 보고 요약]\n").append(implementationSummary.trim().take(1200)).append('\n')
        }
        append("[검증 레벨] ").append(verify.wire).append(" (시도 #").append(attempt).append(")\n")
        if (verify == VerifyLevel.ADB) {
            append("- UI·실기기 검증 포함: 가능하면 가상 화면(android-vdisplay-debug) 또는 adb logcat 크래시 여부를 확인하세요.\n")
        } else {
            append("- 코드·테스트 검증: git diff와 단위 테스트 통과 여부, 회귀 가능성을 확인하세요.\n")
        }
        if (diffStat.isNotBlank()) {
            append("\n[변경 요약(git diff --stat)]\n").append(diffStat.trim()).append('\n')
        }
        append("\n[출력 형식]\n")
        append("마지막 줄에 반드시 `[판정] PASS` 또는 `[판정] FAIL` 을 적거나, 아래 JSON 으로 답하세요:\n")
        append("""{"verdict":"PASS|FAIL","summary":"한 줄 요약","feedback":"반려 시 수정할 항목(통과면 빈 문자열)"}""")
    }

    /** 평가 세션 응답에서 PASS/FAIL 판정 추출 */
    fun parseVerdict(raw: String): EvalResult {
        val trimmed = raw.trim()
        // 1) JSON 형식 우선 시도
        val s = trimmed.lastIndexOf('{')
        val e = trimmed.lastIndexOf('}')
        if (s >= 0 && e > s) {
            val obj = runCatching { JSONObject(trimmed.substring(s, e + 1)) }.getOrNull()
            val v = obj?.optString("verdict")?.trim()?.uppercase()
            if (v == "PASS" || v == "FAIL") {
                return EvalResult(
                    verdict = if (v == "PASS") EvalVerdict.PASS else EvalVerdict.FAIL,
                    summary = obj.optString("summary").trim(),
                    feedback = obj.optString("feedback").trim()
                )
            }
        }
        // 2) `[판정] PASS` / `[판정] FAIL` 텍스트 줄 파싱
        val lineRegex = Regex("""\[판정\]\s*(PASS|FAIL|통과|반려)""", RegexOption.IGNORE_CASE)
        val match = lineRegex.findAll(trimmed).lastOrNull()
        if (match != null) {
            val token = match.groupValues[1].uppercase()
            val verdict = if (token == "PASS" || token == "통과") EvalVerdict.PASS else EvalVerdict.FAIL
            val feedback = if (verdict == EvalVerdict.FAIL) trimmed.takeLast(600) else ""
            return EvalResult(verdict, match.value, feedback)
        }
        return EvalResult(EvalVerdict.UNKNOWN, "", "")
    }
}
