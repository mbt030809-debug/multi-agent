package com.mbta.app.model

/**
 * 실패를 사용자가 직접 풀어야 하는지, 앱이 한 번 자동으로 다시 보내도 되는지, 사용 한도 때문에 시간이 지나야 하는지.
 * [LIMIT_WAIT] 는 실패·막힘이 아니라 '한도 초과': 리셋 뒤에 다시 보내면 되며 앱이 자동으로 다시 보내지는 않음
 */
enum class FailureKind { USER_ACTION, AUTO_RETRY, LIMIT_WAIT }

private val limitRegex = Regex(
    """(5-hour|weekly|daily|hourly|monthly|usage|rate)[ _-]?limit|limit reached|hit your .{0,24}limit|한도|쿼터|quota|사용량""",
    RegexOption.IGNORE_CASE
)
private val resetRegex = Regex("""resets?\s+(?:at\s+|in\s+)?([^\n·]{2,40})""", RegexOption.IGNORE_CASE)

/** 한도 초과 문구에서 리셋 시각 부분(예: `8:10am (UTC)`). 없으면 null */
fun limitResetOf(text: String): String? = resetRegex.find(text)?.groupValues?.get(1)?.trim()?.trimEnd('.', ' ')?.takeIf { it.isNotEmpty() }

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
private val loginOrPermission = listOf("로그인", "need_login", "인증", "unauthorized", "forbidden", "api 키", "api key", "permission", "권한", "denied", "거부")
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
 * - 한도 초과: 5시간·주간·사용량 한도, 쿼터, 429 (리셋 뒤 다시 보내면 됨)
 * - 사용자 조치: 질문 대기, 로그인·인증, 사용량·쿼터, 권한 거부, 사용자가 정지, 서브가 막힘으로 판단 요청, 4xx 오류
 * - 자동 재시도: 연결 끊김, 시간 초과, 응답 없음, 앱 종료·화면 재생성·컴팩트 중 끊김, 5xx·과부하
 */
fun classifyFailure(text: String): FailureKind {
    val t = text.lowercase()
    if (t.isBlank()) return FailureKind.USER_ACTION
    // 사용 한도 초과는 사용자 조치도 자동 재시도도 아님(리셋을 기다림). 로그인·권한 문구와 같이 오면 사용자 조치가 우선
    if (limitRegex.containsMatchIn(t) && !loginOrPermission.any { t.contains(it) }) return FailureKind.LIMIT_WAIT
    if (userPatterns.any { t.contains(it) } || userRegex.any { it.containsMatchIn(t) }) return FailureKind.USER_ACTION
    if (autoPatterns.any { t.contains(it) } || autoRegex.any { it.containsMatchIn(t) }) return FailureKind.AUTO_RETRY
    return FailureKind.USER_ACTION
}

/** 남은 한도가 0% 인데 답이 비어 온 경우의 안내 */
const val LIMIT_ZERO_NOTICE = "⏳ 사용 한도 초과: 남은 한도가 0% 입니다. 리셋 뒤에 다시 보내 주세요."

/** 답이 비어 왔는데 한도 때문도 아닌 경우의 안내 (이 문구의 "응답을 받지 못" 은 [classifyFailure] 의 자동 재시도 패턴과 짝이다) */
const val NO_REPLY_NOTICE = "⚠️ 응답을 받지 못했습니다. 다시 시도해 주세요."

/** 빈 답 안내 한 곳: 남은 한도가 0% 면 한도 안내, 아니면 응답 없음 안내 */
fun emptyReplyNotice(quotaZero: Boolean): String = if (quotaZero) LIMIT_ZERO_NOTICE else NO_REPLY_NOTICE

/** 한도 문구의 리셋 시각을 기기 시간대의 "M/d (E) a h:mm" 로. 원문이 다른 시간대(UTC 등)여도 같은 순간을 보여 줌. 해석 못 하면 null */
private fun localResetOf(text: String, now: Long): String? {
    val at = limitResumeAt(text, now)?.minus(LIMIT_RESUME_MARGIN_MS) ?: return null
    return java.text.SimpleDateFormat("M/d (E) a h:mm", java.util.Locale.KOREA).format(java.util.Date(at))
}

/** 오류 표시 없이 "limit reached ∙ resets 8am" 같은 한도 안내만 답으로 온 경우(짧은 글)면 한도 오류 글, 아니면 null */
fun limitNoticeOf(text: String, now: Long = System.currentTimeMillis()): String? {
    val t = text.trim()
    if (t.isEmpty() || t.length > 300 || classifyFailure(t) != FailureKind.LIMIT_WAIT) return null
    val reset = localResetOf(t, now)?.let { "$it(내 기기 시간)" } ?: limitResetOf(t)
    return "⏳ 사용 한도 초과: " + t + (reset?.let { "\n리셋: $it 이후 다시 보내 주세요." } ?: "\n리셋 뒤에 다시 보내 주세요.")
}
