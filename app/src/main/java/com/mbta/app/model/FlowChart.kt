package com.mbta.app.model

import kotlinx.serialization.Serializable

/** 폴더(프로젝트)당 하나인 큰 흐름 차트. 폴더 메인창 세션에 저장 */

const val FLOW_MAX_STEPS = 12
const val FLOW_TITLE_MAX = 24

const val FLOW_RUNNING = "running"
const val FLOW_DONE = "done"
const val FLOW_FAILED = "failed"
const val FLOW_STOPPED = "stopped"

enum class FlowStatus { WAITING, RUNNING, DONE, ATTENTION }

/** 단계에 맡긴 지시 하나. 세션마다 최신 것만 남김 */
@Serializable
data class FlowTask(
    val sessionId: String,
    val summary: String,
    val status: String = FLOW_RUNNING,
    val runId: String = ""
)

@Serializable
data class FlowStep(
    val id: String,
    val title: String,
    val after: List<String> = emptyList(),
    val tasks: List<FlowTask> = emptyList(),
    /** 차트를 처음 만들 때 이미 끝나 있던 단계 */
    val doneAtStart: Boolean = false
) {
    fun status(): FlowStatus = when {
        tasks.any { it.status == FLOW_RUNNING } -> FlowStatus.RUNNING
        tasks.any { it.status != FLOW_DONE } -> FlowStatus.ATTENTION
        tasks.isNotEmpty() || doneAtStart -> FlowStatus.DONE
        else -> FlowStatus.WAITING
    }
}

data class FlowNewStep(val id: String, val title: String, val after: List<String> = emptyList(), val done: Boolean = false)

/** 메인 AI 가 보내는 바꿀 것. 삭제는 없음 */
data class FlowPatch(
    val add: List<FlowNewStep> = emptyList(),
    val rename: Map<String, String> = emptyMap(),
    val link: Map<String, List<String>> = emptyMap()
) {
    val isEmpty: Boolean get() = add.isEmpty() && rename.isEmpty() && link.isEmpty()
}

@Serializable
data class FlowChart(val steps: List<FlowStep> = emptyList()) {

    fun step(id: String): FlowStep? = steps.find { it.id == id }

    /** 잘못된 항목(중복·없는 id, 순환, 개수 초과)은 그 항목만 무시 */
    fun apply(patch: FlowPatch): FlowChart {
        val first = steps.isEmpty()
        val next = steps.toMutableList()
        val added = mutableListOf<FlowNewStep>()
        patch.add.forEach { n ->
            val id = n.id.trim()
            val title = n.title.trim().take(FLOW_TITLE_MAX)
            if (id.isEmpty() || title.isEmpty() || next.size >= FLOW_MAX_STEPS || next.any { it.id == id }) return@forEach
            next.add(FlowStep(id = id, title = title, doneAtStart = first && n.done))
            added.add(n.copy(id = id))
        }
        var chart = FlowChart(next)
        added.forEach { n -> chart = chart.connect(n.id, n.after) }
        patch.link.forEach { (id, after) -> chart = chart.connect(id, after) }
        patch.rename.forEach { (id, title) -> chart = chart.rename(id, title) }
        return chart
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
        FlowChart(steps.map { if (it.id == id) transform(it) else it })

    fun rename(id: String, title: String): FlowChart {
        val clean = title.trim().take(FLOW_TITLE_MAX)
        return if (clean.isEmpty()) this else change(id) { it.copy(title = clean) }
    }

    /** 지운 단계의 앞 단계를 뒤 단계가 이어받아 흐름이 끊기지 않게 함 */
    fun delete(id: String): FlowChart {
        val gone = step(id) ?: return this
        return FlowChart(steps.filterNot { it.id == id }.map { s ->
            if (id !in s.after) s else s.copy(after = (s.after - id + gone.after).distinct())
        })
    }

    /** 단계에 지시를 붙임. 이전 지시에서 실패·중단한 기록은 정리 */
    fun assign(stepId: String, sessionId: String, summary: String, runId: String): FlowChart = change(stepId) { s ->
        val kept = s.tasks.filterNot {
            it.sessionId == sessionId || (it.runId != runId && (it.status == FLOW_FAILED || it.status == FLOW_STOPPED))
        }
        s.copy(tasks = kept + FlowTask(sessionId, summary.trim().take(60), FLOW_RUNNING, runId), doneAtStart = false)
    }

    fun finish(stepId: String, sessionId: String, runId: String, status: String): FlowChart = change(stepId) { s ->
        s.copy(tasks = s.tasks.map {
            if (it.sessionId == sessionId && it.runId == runId) it.copy(status = status) else it
        })
    }

    /** 실행 중으로 남은 지시를 중단으로. [runId] 가 비면 전부. 바꿀 것이 없으면 같은 객체 */
    fun stopRunning(runId: String = ""): FlowChart {
        fun hit(t: FlowTask) = t.status == FLOW_RUNNING && (runId.isEmpty() || t.runId == runId)
        if (steps.none { s -> s.tasks.any(::hit) }) return this
        return FlowChart(steps.map { s -> s.copy(tasks = s.tasks.map { if (hit(it)) it.copy(status = FLOW_STOPPED) else it }) })
    }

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
