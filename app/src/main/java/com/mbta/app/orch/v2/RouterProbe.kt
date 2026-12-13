package com.mbta.app.orch.v2

import com.mbta.app.chat.v2.OpenTask
import com.mbta.app.chat.v2.Route
import com.mbta.app.model.orch2.TaskState

/** 라우터 측정용 예문 한 건과 기대 route */
data class ProbeExample(val text: String, val expected: Route)

/** 측정 한 건의 결과 */
data class ProbeRow(val expected: Route, val got: Route, val conf: Double, val ms: Long, val parsed: Boolean)

/** 측정 요약: 지연 p50·p95, JSON 준수율, route 정확도 */
data class ProbeSummary(val count: Int, val p50Ms: Long, val p95Ms: Long, val parseRate: Double, val accuracy: Double)

/** 측정에서 쓰는 열린 작업 한 개 (follow 예문이 가리키는 대상) */
val PROBE_OPEN_TASKS: List<OpenTask> = listOf(OpenTask("t1", TaskState.WAITING_USER))

/**
 * 라우터 측정 예문 30개 (route 5종 각 6개). 규칙 분류에 안 걸리도록 맺음말·명시 명령만 규칙으로 잡히는 것은 빼고 골랐다.
 * follow 예문은 열린 작업 t1 을 가리킨다고 보고 쓴다.
 */
val ROUTER_PROBE_EXAMPLES: List<ProbeExample> = listOf(
    ProbeExample("이 함수가 뭘 하는지 설명해줘", Route.CHAT),
    ProbeExample("Kotlin 에서 sealed class 가 뭐야?", Route.CHAT),
    ProbeExample("오늘 점심 뭐 먹을까 추천해줘", Route.CHAT),
    ProbeExample("너는 어떤 모델이야?", Route.CHAT),
    ProbeExample("이 에러 메시지 무슨 뜻이야?", Route.CHAT),
    ProbeExample("회의 준비하려면 뭘 먼저 해야 할까?", Route.CHAT),
    ProbeExample("로그인 화면에 소셜 로그인 버튼 추가해줘", Route.NEW),
    ProbeExample("README 에 설치 방법 섹션을 새로 써줘", Route.NEW),
    ProbeExample("테스트 돌려서 실패하는 것 고쳐줘", Route.NEW),
    ProbeExample("이 폴더의 사진들을 날짜별로 정리해줘", Route.NEW),
    ProbeExample("설정 화면에 다크 모드 스위치를 만들어줘", Route.NEW),
    ProbeExample("API 응답을 캐시하는 기능을 구현해줘", Route.NEW),
    ProbeExample("아까 말한 조건도 같이 넣어줘", Route.FOLLOW),
    ProbeExample("그 작업 계속 진행해줘", Route.FOLLOW),
    ProbeExample("거기에 에러 처리도 추가해 줘", Route.FOLLOW),
    ProbeExample("결과 파일 이름은 result.txt 로 바꿔줘", Route.FOLLOW),
    ProbeExample("그 부분은 빼고 나머지만 해줘", Route.FOLLOW),
    ProbeExample("테스트도 같이 추가해 줘", Route.FOLLOW),
    ProbeExample("고마워", Route.ACK),
    ProbeExample("ㅇㅋ", Route.ACK),
    ProbeExample("감사합니다!", Route.ACK),
    ProbeExample("좋아요", Route.ACK),
    ProbeExample("수고했어", Route.ACK),
    ProbeExample("👍", Route.ACK),
    ProbeExample("그거 취소해줘", Route.UNSURE),
    ProbeExample("승인할게", Route.UNSURE),
    ProbeExample("둘 다 그만해", Route.UNSURE),
    ProbeExample("아까 것들 한꺼번에 정리해", Route.UNSURE),
    ProbeExample("그건 나중에 판단할게", Route.UNSURE),
    ProbeExample("중지해", Route.UNSURE),
)

/** 지연 백분위 (nearest-rank). 빈 목록이면 0 */
fun percentileMs(values: List<Long>, p: Double): Long {
    if (values.isEmpty()) return 0L
    val sorted = values.sorted()
    val rank = Math.ceil(p * sorted.size).toInt().coerceIn(1, sorted.size)
    return sorted[rank - 1]
}

/** 측정 결과 요약 (순수 함수) */
fun summarizeProbe(rows: List<ProbeRow>): ProbeSummary {
    if (rows.isEmpty()) return ProbeSummary(0, 0L, 0L, 0.0, 0.0)
    val ms = rows.map { it.ms }
    return ProbeSummary(
        count = rows.size,
        p50Ms = percentileMs(ms, 0.5),
        p95Ms = percentileMs(ms, 0.95),
        parseRate = rows.count { it.parsed }.toDouble() / rows.size,
        accuracy = rows.count { it.got == it.expected }.toDouble() / rows.size,
    )
}

/**
 * 예문을 라우터에 한 건씩 보내 결과를 모은다. [clock] 은 밀리초 시계(시험에서 바꿈).
 * 열린 작업은 [PROBE_OPEN_TASKS] 를 쓴다. 최근 대화는 없음.
 */
suspend fun runRouterProbe(router: Router, examples: List<ProbeExample>, clock: () -> Long): List<ProbeRow> =
    examples.map { ex ->
        val start = clock()
        val d = router.route(RouterInput(ex.text, PROBE_OPEN_TASKS, emptyList()))
        ProbeRow(expected = ex.expected, got = d.route, conf = d.conf, ms = clock() - start, parsed = d.parsed)
    }
