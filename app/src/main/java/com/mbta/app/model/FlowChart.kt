package com.mbta.app.model

import kotlinx.serialization.Serializable

/** 폴더(프로젝트)당 하나인 큰 흐름 차트. 폴더 메인창 세션에 저장 */

const val FLOW_MAX_STEPS = 12
const val FLOW_TITLE_MAX = 24

const val FLOW_RUNNING = "running"
const val FLOW_DONE = "done"
const val FLOW_FAILED = "failed"
const val FLOW_STOPPED = "stopped"
/** 서브 세션이 사용자 질문으로 멈춰 답을 기다림 (완료 아님, 확인 필요로 표시) */
const val FLOW_ASKING = "asking"

enum class FlowStatus { WAITING, RUNNING, DONE, ATTENTION }

/** 단계에 맡긴 지시 하나. 세션마다 최신 것만 남김 */
@Serializable
data class FlowTask(
    val sessionId: String,
    val summary: String,
    val status: String = FLOW_RUNNING,
    val runId: String = "",
    /** 한도 초과로 멈춘 일을 다시 보낼 시각(epoch ms). 0 이면 예약 없음 */
    val resumeAt: Long = 0L,
    /** 서브가 바쁘거나 연결이 없어 배분 글을 넣지 못하고 끝난 지시 (다시 보내기가 이 글을 보냄). 보냈으면 빈 문자열 */
    val undelivered: String = ""
)

@Serializable
data class FlowStep(
    val id: String,
    val title: String,
    val after: List<String> = emptyList(),
    val tasks: List<FlowTask> = emptyList(),
    /** 차트를 처음 만들 때 이미 끝나 있던 단계 */
    val doneAtStart: Boolean = false,
    /** 이 단계가 마지막으로 바뀐 시각(ms). 0 이면 모름(예전 저장분) */
    val updatedAt: Long = 0L,
    /** 실패해서 앱이 자동으로 한 번 다시 보냈음 (다시 실패하면 사용자가 터치로 재시도). 단계가 완료되거나 사용자가 다시 보내면 풀림 */
    val autoRetried: Boolean = false,
    /** 완료 후 정리(아카이브)된 단계 여부. 기본 흐름도에서 접어 두고 활성 단계만 표시한다 */
    val archived: Boolean = false
) {
    /**
     * 단계 상태. 최신 실행(마지막 기록의 runId)이 모두 끝났으면 그보다 앞선 실행의 기록은 셈하지 않음(최신 실행이 성공하면 앞선 실패·정지는 정리됨).
     * 최신 실행이 아직 끝나지 않았으면 앞선 기록까지 함께 셈
     */
    fun status(): FlowStatus {
        val latest = tasks.lastOrNull()?.runId
        val current = tasks.filter { it.runId == latest }
        val pool = if (current.isNotEmpty() && current.all { it.status == FLOW_DONE }) current else tasks
        return when {
            pool.any { it.status == FLOW_RUNNING } -> FlowStatus.RUNNING
            pool.any { it.status != FLOW_DONE } -> FlowStatus.ATTENTION
            tasks.isNotEmpty() || doneAtStart -> FlowStatus.DONE
            else -> FlowStatus.WAITING
        }
    }

    /** 최신 실행이 모두 끝났으면 앞선 실행의 실패·정지 기록을 뺀 단계. 질문 대기·완료 기록과 최신 실행의 기록은 그대로 */
    fun withoutSupersededFailures(): FlowStep {
        val latest = tasks.lastOrNull()?.runId ?: return this
        val current = tasks.filter { it.runId == latest }
        if (current.isEmpty() || !current.all { it.status == FLOW_DONE }) return this
        return copy(tasks = tasks.filterNot { it.runId != latest && (it.status == FLOW_FAILED || it.status == FLOW_STOPPED) })
    }
}

data class FlowNewStep(val id: String, val title: String, val after: List<String> = emptyList(), val done: Boolean = false)

/** 메인 AI 가 보내는 유기적 흐름 변경. 완료 단계는 archive 로 접어 새 단계 공간을 확보한다 */
data class FlowPatch(
    val add: List<FlowNewStep> = emptyList(),
    val rename: Map<String, String> = emptyMap(),
    val link: Map<String, List<String>> = emptyMap(),
    val archive: List<String> = emptyList()
) {
    val isEmpty: Boolean get() = add.isEmpty() && rename.isEmpty() && link.isEmpty() && archive.isEmpty()
}

@Serializable
data class FlowChart(val steps: List<FlowStep> = emptyList(), val updatedAt: Long = 0L) {
    /** 단계 내용이 실제로 바뀐 때만 수정 시각을 찍음 (바뀐 게 없으면 같은 객체) */
    internal fun stamped(next: FlowChart, now: Long): FlowChart {
        if (next.steps == steps) return this
        // 바뀐 단계(새로 생겼거나 내용·연결·담당·상태가 달라진 것)만 단계별 수정 시각을 찍음
        val old = steps.associateBy { it.id }
        return next.copy(steps = next.steps.map { if (old[it.id] == it) it else it.copy(updatedAt = now) }, updatedAt = now)
    }


    fun step(id: String): FlowStep? = steps.find { it.id == id }

    fun activeSteps(): List<FlowStep> = steps.filterNot { it.archived }

    fun archivedSteps(): List<FlowStep> = steps.filter { it.archived }

    fun activeChart(): FlowChart = copy(steps = activeSteps())

    fun archiveStep(id: String, now: Long = System.currentTimeMillis()): FlowChart =
        stamped(change(id) { it.copy(archived = true) }, now)

    fun unarchiveStep(id: String, now: Long = System.currentTimeMillis()): FlowChart =
        stamped(change(id) { it.copy(archived = false) }, now)

    /** 잘못된 항목(중복·없는 id, 순환, 활성 개수 초과)은 그 항목만 무시 */
    fun apply(patch: FlowPatch, now: Long = System.currentTimeMillis()): FlowChart {
        val first = steps.isEmpty()
        val archiveSet = patch.archive.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val next = steps.map { if (it.id in archiveSet) it.copy(archived = true) else it }.toMutableList()
        val added = mutableListOf<FlowNewStep>()
        patch.add.forEach { n ->
            val id = n.id.trim()
            val title = n.title.trim().take(FLOW_TITLE_MAX)
            if (id.isEmpty() || title.isEmpty() || next.count { !it.archived } >= FLOW_MAX_STEPS || next.any { it.id == id }) return@forEach
            next.add(FlowStep(id = id, title = title, doneAtStart = first && n.done))
            added.add(n.copy(id = id))
        }
        var chart = copy(steps = next)
        added.forEach { n -> chart = chart.connect(n.id, n.after) }
        patch.link.forEach { (id, after) -> chart = chart.connect(id, after) }
        patch.rename.forEach { (id, title) -> chart = chart.renameRaw(id, title) }
        return stamped(chart, now)
    }

    /** 앞 단계를 더함 (있던 연결은 지우지 않음) */
    private fun connect(id: String, after: List<String>): FlowChart {
        var chart = this
        after.forEach { from ->
            val target = chart.step(id) ?: return@forEach
            if (from == id || chart.step(from) == null || from in target.after || chart.reaches(id, from)) return@forEach
            chart = chart.change(id) { it.copy(after = it.after + from) }
        }
        return chart
    }

    /** [from] 을 지나 [to] 로 이어지는지 (순환 검사) */
    private fun reaches(from: String, to: String, seen: MutableSet<String> = mutableSetOf()): Boolean =
        steps.filter { from in it.after }.any { it.id == to || (seen.add(it.id) && reaches(it.id, to, seen)) }

    private fun change(id: String, transform: (FlowStep) -> FlowStep) =
        copy(steps = steps.map { if (it.id == id) transform(it) else it })

    private fun renameRaw(id: String, title: String): FlowChart {
        val clean = title.trim().take(FLOW_TITLE_MAX)
        return if (clean.isEmpty()) this else change(id) { it.copy(title = clean) }
    }
    fun rename(id: String, title: String, now: Long = System.currentTimeMillis()): FlowChart = stamped(renameRaw(id, title), now)

    /** 지운 단계의 앞 단계를 뒤 단계가 이어받아 흐름이 끊기지 않게 함 */
    fun delete(id: String, now: Long = System.currentTimeMillis()): FlowChart {
        val gone = step(id) ?: return this
        return stamped(copy(steps = steps.filterNot { it.id == id }.map { s ->
            if (id !in s.after) s else s.copy(after = (s.after - id + gone.after).distinct())
        }), now)
    }

    private fun FlowTask.unfinished() = status == FLOW_FAILED || status == FLOW_STOPPED || status == FLOW_ASKING
    private fun FlowTask.stale(runId: String) = runId != this.runId && unfinished()

    /**
     * 단계에 지시를 붙임. 같은 세션의 이전 지시와, 이전 실행에서 실패·중단한 기록은 정리.
     * 같은 세션의 낡은 실패·중단 기록은 다른 단계에 있어도 지움 (새 지시가 다른 단계로 가거나 단계 없이 가도 '확인 필요'가 남지 않게)
     */
    fun assign(stepId: String, sessionId: String, summary: String, runId: String, now: Long = System.currentTimeMillis()): FlowChart {
        val next = copy(steps = steps.map { s ->
            if (s.id == stepId) {
                // 한 단계는 한 세션만 맡음: 다른 세션의 기록은 지우고 이 지시 하나만 남김
                s.copy(tasks = listOf(FlowTask(sessionId, summary.trim().take(60), FLOW_RUNNING, runId)), doneAtStart = false)
            } else s.copy(tasks = s.tasks.filterNot { it.sessionId == sessionId && it.stale(runId) })
        })
        return stamped(next, now)
    }

    /** 지시 하나의 결과를 적음. 성공하면 그 단계의 이전 실행에서 남은 실패·중단 기록도 정리 */
    fun finish(stepId: String, sessionId: String, runId: String, status: String, now: Long = System.currentTimeMillis()): FlowChart = stamped(change(stepId) { s ->
        val marked = s.tasks.map {
            if (it.sessionId == sessionId && it.runId == runId) it.copy(status = status) else it
        }
        s.copy(tasks = if (status == FLOW_DONE) marked.filterNot { it.stale(runId) } else marked, autoRetried = if (status == FLOW_DONE) false else s.autoRetried)
    }, now)

    /** 자동으로 다시 보낸 단계 표시([on] 이 false 면 풂). 이미 같은 값이면 같은 객체 */
    fun markAutoRetried(ids: Set<String>, on: Boolean = true, now: Long = System.currentTimeMillis()): FlowChart = stamped(
        copy(steps = steps.map { if (it.id in ids) it.copy(autoRetried = on) else it }), now
    )

    /** 질문으로 멈춘 세션 → 그 단계를 마지막으로 고친 시각. 이보다 늦게 생긴 질문은 오케 결과가 아님 */
    fun askingSince(): Map<String, Long> =
        steps.flatMap { st -> st.tasks.filter { it.status == FLOW_ASKING }.map { it.sessionId to st.updatedAt } }.toMap()
    /** 질문으로 멈춘([FLOW_ASKING]) 세션들 */
    fun askingSessions(): Set<String> =
        steps.flatMap { it.tasks }.filter { it.status == FLOW_ASKING }.map { it.sessionId }.toSet()

    /** 진행 중인 세션이 질문을 띄움(웹 질문 카드): 그 세션의 진행 기록을 질문 대기로 */
    fun askSession(sessionId: String, now: Long = System.currentTimeMillis()): FlowChart = stamped(
        copy(steps = steps.map { s ->
            s.copy(tasks = s.tasks.map { if (it.sessionId == sessionId && it.status == FLOW_RUNNING) it.copy(status = FLOW_ASKING) else it })
        }), now
    )

    /** 질문에 답을 보냄: 그 세션의 질문 대기 기록을 진행 중으로 */
    fun resumeAsking(sessionId: String, now: Long = System.currentTimeMillis()): FlowChart = stamped(
        copy(steps = steps.map { s ->
            s.copy(tasks = s.tasks.map { if (it.sessionId == sessionId && it.status == FLOW_ASKING) it.copy(status = FLOW_RUNNING) else it })
        }), now
    )

    /** 답을 보낸 뒤 끝난 세션의 진행 중 기록을 결과로. 성공하면 그 단계의 다른 실행에서 남은 실패·중단·질문 기록도 정리 */
    fun settleSession(sessionId: String, status: String, now: Long = System.currentTimeMillis()): FlowChart = stamped(
        copy(steps = steps.map { s ->
            val mine = s.tasks.filter { it.sessionId == sessionId && it.status == FLOW_RUNNING }
            if (mine.isEmpty()) s else {
                val runs = mine.map { it.runId }.toSet()
                val marked = s.tasks.map { if (it in mine) it.copy(status = status) else it }
                s.copy(tasks = if (status == FLOW_DONE) marked.filterNot { it.unfinished() && it.runId !in runs } else marked)
            }
        }), now
    )

    /** 새 지시가 오면 낡은 질문 대기를 정리 */
    fun clearAsking(now: Long = System.currentTimeMillis()): FlowChart = stamped(
        copy(steps = steps.map { s -> s.copy(tasks = s.tasks.filterNot { it.status == FLOW_ASKING }) }), now
    )

    /** 사용자가 '확인 완료'를 누름: 실패·중단으로 남은 기록만 지움 (진행 중·완료 기록은 그대로) */
    fun clearAttention(stepId: String, now: Long = System.currentTimeMillis()): FlowChart = stamped(change(stepId) { s ->
        s.copy(tasks = s.tasks.filterNot { it.unfinished() })
    }, now)

    /** 실행 중으로 남은 지시를 중단으로. [runId] 가 비면 전부. 바꿀 것이 없으면 같은 객체 */
    fun stopRunning(runId: String = "", now: Long = System.currentTimeMillis()): FlowChart {
        fun hit(t: FlowTask) = t.status == FLOW_RUNNING && (runId.isEmpty() || t.runId == runId)
        if (steps.none { s -> s.tasks.any(::hit) }) return this
        return stamped(copy(steps = steps.map { s -> s.copy(tasks = s.tasks.map { if (hit(it)) it.copy(status = FLOW_STOPPED) else it }) }), now)
    }

    /** 진행 중·질문 대기인 세션들 (폴더 정지 대상) */
    fun activeSessions(): Set<String> =
        steps.flatMap { it.tasks }.filter { it.status == FLOW_RUNNING || it.status == FLOW_ASKING }.map { it.sessionId }.toSet()

    /** 폴더 정지: [ids] 세션의 진행 중·질문 대기 기록을 중단으로 */
    fun stopSessions(ids: Set<String>, now: Long = System.currentTimeMillis()): FlowChart = stamped(
        copy(steps = steps.map { s ->
            s.copy(tasks = s.tasks.map {
                if (it.sessionId in ids && (it.status == FLOW_RUNNING || it.status == FLOW_ASKING)) it.copy(status = FLOW_STOPPED) else it
            })
        }), now
    )

    /** 화면에 놓을 세로 칸 묶음: 앞 단계보다 오른쪽 */
    fun columns(): List<List<FlowStep>> {
        val depth = mutableMapOf<String, Int>()
        fun depthOf(s: FlowStep, path: Set<String>): Int = depth[s.id] ?: run {
            val d = s.after.filterNot { it in path }.mapNotNull { step(it) }
                .maxOfOrNull { depthOf(it, path + s.id) + 1 } ?: 0
            depth[s.id] = d
            d
        }
        return steps.groupBy { depthOf(it, setOf(it.id)) }.toSortedMap().values.toList()
    }
}

/** 단계에서 다시 보낼 수 있는 기록: 마지막 담당의 실패·정지. 진행 중·완료·질문 대기는 null */
fun FlowStep.retryTask(): FlowTask? = tasks.lastOrNull()?.takeIf { it.status == FLOW_FAILED || it.status == FLOW_STOPPED }

/**
 * 화면에 그릴 때만 쓴다(저장된 기록은 그대로). 오케 밖에서 서브에 직접 보낸 일처럼 차트에 진행 중 단계가 없는
 * 세션([working])에 한해, 그 세션이 마지막으로 맡은 가장 최근 단계 1개만 '진행'으로 보인다.
 * 이미 차트에 진행 중 단계가 있는 세션은 배분된 단계만 진행으로 두고 과거 완료 단계를 덮어쓰지 않는다.
 */
fun FlowChart.withWorkingOwners(working: Set<String>): FlowChart {
    if (working.isEmpty()) return this
    val alreadyRunning = steps.mapNotNull { st ->
        st.tasks.lastOrNull()?.takeIf { it.status == FLOW_RUNNING }?.sessionId
    }.toSet()
    val targetStepBySession = mutableMapOf<String, Int>()
    steps.forEachIndexed { idx, st ->
        val last = st.tasks.lastOrNull() ?: return@forEachIndexed
        val sid = last.sessionId
        if (sid !in working || sid in alreadyRunning || last.status == FLOW_ASKING) return@forEachIndexed
        val prevIdx = targetStepBySession[sid]
        if (prevIdx == null || st.updatedAt >= steps[prevIdx].updatedAt) {
            targetStepBySession[sid] = idx
        }
    }
    if (targetStepBySession.isEmpty()) return this
    val targetIndices = targetStepBySession.values.toSet()
    val next = steps.mapIndexed { idx, st ->
        if (idx !in targetIndices) st
        else {
            val last = st.tasks.last()
            st.copy(tasks = st.tasks.dropLast(1) + last.copy(status = FLOW_RUNNING))
        }
    }
    return copy(steps = next)
}

/** 저장돼 있던 낡은 실패·정지 기록을 정리한 차트와 정리한 기록 수 (앱을 켤 때 한 번) */
fun FlowChart.tidiedSupersededFailures(): Pair<FlowChart, Int> {
    var removed = 0
    val next = copy(steps = steps.map { st ->
        val after = st.withoutSupersededFailures()
        removed += st.tasks.size - after.tasks.size
        after
    })
    return (if (removed == 0) this else next) to removed
}

/** 한도 초과로 멈춘 단계 기록에 재개 시각을 적음 (0 이면 예약 해제). 바꿀 것이 없으면 같은 객체 */
fun FlowChart.setResumeAt(stepId: String, sessionId: String, runId: String, at: Long, now: Long = System.currentTimeMillis()): FlowChart {
    val target = step(stepId) ?: return this
    if (target.tasks.none { it.sessionId == sessionId && it.runId == runId && it.resumeAt != at }) return this
    return stamped(copy(steps = steps.map { s ->
        if (s.id != stepId) s else s.copy(tasks = s.tasks.map { t ->
            if (t.sessionId == sessionId && t.runId == runId) t.copy(resumeAt = at) else t
        })
    }), now)
}


/** 예약된 한도 재개를 모두 취소 (폴더 정지·사용자 새 지시). 바꿀 것이 없으면 같은 객체 */
fun FlowChart.withoutResumes(now: Long = System.currentTimeMillis()): FlowChart {
    if (steps.none { s -> s.tasks.any { it.resumeAt > 0L } }) return this
    return stamped(copy(steps = steps.map { s ->
        s.copy(tasks = s.tasks.map { if (it.resumeAt > 0L) it.copy(resumeAt = 0L) else it })
    }), now)
}

/** 배분 글을 넣지 못하고 끝난 기록에 그 지시를 남김 (다시 보내기가 보낼 글). 바꿀 것이 없으면 같은 객체 */
fun FlowChart.setUndelivered(stepId: String, sessionId: String, runId: String, task: String, now: Long = System.currentTimeMillis()): FlowChart {
    val text = task.take(UNDELIVERED_MAX)
    val target = step(stepId) ?: return this
    if (target.tasks.none { it.sessionId == sessionId && it.runId == runId && it.undelivered != text }) return this
    return stamped(copy(steps = steps.map { s ->
        if (s.id != stepId) s else s.copy(tasks = s.tasks.map { t ->
            if (t.sessionId == sessionId && t.runId == runId) t.copy(undelivered = text) else t
        })
    }), now)
}

/** 보내지 못한 지시를 저장할 때의 최대 길이 */
const val UNDELIVERED_MAX = 4000
