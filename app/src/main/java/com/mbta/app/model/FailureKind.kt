package com.mbta.app.model

/** 실패를 사용자가 직접 풀어야 하는지, 앱이 한 번 자동으로 다시 보내도 되는지 */
enum class FailureKind { USER_ACTION, AUTO_RETRY }

private val userPatterns = listOf(
    // 질문 대기·서브가 판단을 요청
    "❓", "<<ask>>", "[결과] 막힘", "막힘",
    // 로그인·인증·권한
    "로그인", "need_login", "입력창을 찾을 수 없", "인증", "unauthorized", "forbidden", "api 키", "api key", "invalid x-api-key",
    "permission", "권한", "denied", "거부",
    // 사용량 한도·쿼터·결제 (리셋 전에는 다시 보내도 같음)
    "한도", "쿼터", "quota", "rate limit", "rate_limit", "usage limit", "limit reached", "사용량", "credit", "billing", "insufficient", "결제",
    // 사용자가 멈춤·대체
    "취소되었습니다", "정지", "중지", "새 메시지로 대체", "대체되었습니다",
    // 응답 차단·앞 작업이 안 끝남
    "차단", "(busy)", "질문에 먼저 답"
)
private val userRegex = listOf(Regex("""\((?!408\))4\d\d\)"""), Regex("""\b(401|403|429)\b"""))

private val autoPatterns = listOf(
    // 네트워크·연결
    "연결할 수 없습니다", "연결 실패", "연결이 끊", "연결 끊", "connection", "refused", "reset by peer", "network", "unreachable",
    "unknownhost", "unable to resolve", "socket", "eof",
    // 시간 초과·응답 없음
    "시간 초과", "초과해 중단", "timeout", "timed out", "최대 대기 시간", "응답이 없", "응답 없음", "응답을 받지 못", "상태 조회가", "읽을 수 없",
    // 앱 종료·화면 재생성·새 요청으로 끊김·컴팩트
    "앱이 다시 시작", "이전 요청을 중단", "압축",
    // 일시적 서버 오류
    "internal server error", "bad gateway", "service unavailable", "gateway timeout", "overloaded", "과부하", "서버 오류", "일시적"
)
private val autoRegex = listOf(Regex("""\(408\)"""), Regex("""\(5\d\d\)"""), Regex("""http 5\d\d""", RegexOption.IGNORE_CASE))

/**
 * 실패한 서브의 마지막 글(오류 문구·중단 안내)로 실패 종류를 가름. 사용자 조치 필요를 먼저 보고, 어느 쪽도 아니면(애매하면) 사용자 조치 필요
 * - 사용자 조치: 질문 대기, 로그인·인증, 사용량·쿼터, 권한 거부, 사용자가 정지, 서브가 막힘으로 판단 요청, 4xx 오류
 * - 자동 재시도: 연결 끊김, 시간 초과, 응답 없음, 앱 종료·화면 재생성·컴팩트 중 끊김, 5xx·과부하
 */
fun classifyFailure(text: String): FailureKind {
    val t = text.lowercase()
    if (t.isBlank()) return FailureKind.USER_ACTION
    if (userPatterns.any { t.contains(it) } || userRegex.any { it.containsMatchIn(t) }) return FailureKind.USER_ACTION
    if (autoPatterns.any { t.contains(it) } || autoRegex.any { it.containsMatchIn(t) }) return FailureKind.AUTO_RETRY
    return FailureKind.USER_ACTION
}
