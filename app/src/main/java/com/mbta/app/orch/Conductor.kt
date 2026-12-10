package com.mbta.app.orch

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** 앱이 실제 연결(웹·CLI·API)을 담당하는 부분 */
interface ConductorPort {
    /** 메인 대화에 보내고 답변을 받음. shownSoFar 는 생성 중 화면에 함께 보여줄 지금까지의 지휘 기록 */
    suspend fun askMain(prompt: String, shownSoFar: String): Pair<String, String?>
    /** 서브 대화(같은 서브는 계속 같은 대화)에 작업을 보내고 결과를 받음. 실패도 SubResult 로 반환 */
    suspend fun runSub(task: SubTask, dependencies: List<SubResult>, round: Int): SubResult
    /** 이 서브를 다른 서브와 동시에 실행해도 되는지 (웹은 안정성 확인 전까지 하나씩) */
    fun canRunConcurrently(subId: String): Boolean
    fun showProgress(text: String)
}

data class ConductorOutcome(
    /** 채팅창에 남길 지휘 기록과 최종 답 */
    val transcript: String,
    val error: String?,
    /** 앱이 실제로 서브에게 보낸 작업 수 (0이면 메인 직접 처리) */
    val subRunCount: Int,
    val hitLimit: Boolean = false
)

/** 메인 지휘 → 서브 실행 → 메인 검토를 완료 또는 한도까지 반복 */
class Conductor(
    private val subIds: Set<String>,
    private val maxRounds: Int,
    private val port: ConductorPort,
    private val maxRewrites: Int = 2,
    /** 서브 한 건이 이 시간(ms)을 넘기면 실패로 처리. 0 이면 제한 없음 */
    private val subTimeoutMs: Long = 0L,
    /** 서브가 통신·실행 오류로 실패(판정 없이)했을 때 다시 보내는 횟수. 시간 초과·막힘은 다시 보내지 않음 */
    private val subRetries: Int = 0,
    /** 지휘 전체에 쓸 수 있는 시간(ms). 넘으면 새 위임은 하지 않음. 0 이면 제한 없음 */
    private val totalBudgetMs: Long = 0L,
    private val clock: () -> Long = System::currentTimeMillis
) {
    suspend fun run(firstPrompt: String): ConductorOutcome {
        val log = mutableListOf<String>()
        fun shown(extra: String = "") = (log + extra).filter { it.isNotBlank() }.joinToString("\n\n")
        var prompt = firstPrompt
        var round = 0
        var rewrites = 0
        var subRuns = 0
        val startedAt = clock()
        while (true) {
            val (text, error) = port.askMain(prompt, shown())
            currentCoroutineContext().ensureActive()
            if (error != null) return ConductorOutcome(shown(), error, subRuns)
            when (val reply = ConductorProtocol.parse(text, subIds)) {
                is MainReply.Direct -> {
                    log.add(reply.text.ifBlank { "(응답 없음)" })
                    return ConductorOutcome(shown(), null, subRuns)
                }
                is MainReply.Invalid -> {
                    if (rewrites >= maxRewrites) {
                        log.add(reply.preface)
                        return ConductorOutcome(shown(), "메인의 작업 지침을 읽지 못했습니다: ${reply.reason}", subRuns)
                    }
                    rewrites++
                    prompt = ConductorProtocol.rewritePrompt(reply.reason)
                    port.showProgress(shown("⏳ 지침 형식 오류 — 메인에 다시 작성 요청 ($rewrites/$maxRewrites)"))
                }
                is MainReply.Delegate -> {
                    if (reply.preface.isNotBlank()) log.add(reply.preface)
                    if (totalBudgetMs > 0 && clock() - startedAt > totalBudgetMs) {
                        log.add(ConductorProtocol.checklist(reply.tasks, emptyMap()))
                        log.add("⚠️ 시간 예산(${totalBudgetMs / 60_000}분)을 넘겨 위 지침은 실행하지 않았습니다. 이어서 하려면 '계속'이라고 보내세요.")
                        return ConductorOutcome(shown(), null, subRuns, hitLimit = true)
                    }
                    if (round >= maxRounds) {
                        log.add(ConductorProtocol.checklist(reply.tasks, emptyMap()))
                        log.add("⚠️ 위임 한도(${maxRounds}회)에 도달해 위 지침은 실행하지 않았습니다. 이어서 하려면 '계속'이라고 보내세요.")
                        return ConductorOutcome(shown(), null, subRuns, hitLimit = true)
                    }
                    round++
                    rewrites = 0
                    val status = LinkedHashMap<String, SubStatus>()
                    val header = "【지침 $round/$maxRounds】\n"
                    val planIdx = log.size
                    log.add(header + ConductorProtocol.checklist(reply.tasks, status))
                    // 상태가 바뀔 때마다 체크리스트 줄을 갱신해 화면에 보임 (서브가 동시에 돌 수 있어 잠금)
                    fun mark(id: String, s: SubStatus) = synchronized(log) {
                        status[id] = s
                        log[planIdx] = header + ConductorProtocol.checklist(reply.tasks, status)
                        port.showProgress(shown("⏳ 서브 작업 중 (위쪽 표시에서 확인)"))
                    }
                    port.showProgress(shown("⏳ 서브 작업 중 (위쪽 표시에서 확인)"))
                    val results = LinkedHashMap<String, SubResult>()
                    for (wave in ConductorProtocol.waves(reply.tasks).orEmpty()) {
                        val (runnable, blocked) = wave.partition { t -> t.after.all { results[it]?.ok == true } }
                        // 앞 작업이 실패하면 그 결과가 필요한 작업은 보내지 않음
                        blocked.forEach {
                            results[it.id] = SubResult(it.id, false, "먼저 필요한 작업이 실패해 실행하지 않았습니다.")
                            mark(it.id, SubStatus.SKIPPED)
                        }
                        val (together, oneByOne) = runnable.partition { port.canRunConcurrently(it.id) }
                        suspend fun runOne(t: SubTask): SubResult {
                            subRuns++
                            mark(t.id, SubStatus.RUNNING)
                            val deps = t.after.mapNotNull { results[it] }
                            suspend fun attempt(): SubResult =
                                if (subTimeoutMs <= 0) port.runSub(t, deps, round)
                                else withTimeoutOrNull(subTimeoutMs) { port.runSub(t, deps, round) }
                                    ?: SubResult(t.id, false, "시간 초과(${subTimeoutMs / 60_000}분)로 중단했습니다.", verdict = "실패", summary = "시간 초과")
                            var r = ConductorProtocol.interpret(attempt())
                            var tries = 0
                            // 판정 없이 실패한 것(통신·실행 오류)만 다시 보냄
                            while (!r.ok && r.verdict.isBlank() && tries < subRetries) {
                                currentCoroutineContext().ensureActive()
                                tries++
                                port.showProgress(shown("⏳ ${t.id} 실패 — 다시 시도 ($tries/$subRetries)"))
                                r = ConductorProtocol.interpret(attempt())
                            }
                            mark(t.id, if (r.ok) SubStatus.DONE else SubStatus.FAILED)
                            return r
                        }
                        coroutineScope { together.map { async { runOne(it) } }.awaitAll() }.forEach { results[it.id] = it }
                        oneByOne.forEach {
                            currentCoroutineContext().ensureActive()
                            results[it.id] = runOne(it)
                        }
                        currentCoroutineContext().ensureActive()
                    }
                    val ordered = reply.tasks.mapNotNull { results[it.id] }
                    prompt = ConductorProtocol.reportPrompt(reply.tasks, ordered, round, maxRounds)
                    port.showProgress(shown("⏳ 메인이 서브 결과를 검토 중..."))
                }
            }
        }
    }
}
