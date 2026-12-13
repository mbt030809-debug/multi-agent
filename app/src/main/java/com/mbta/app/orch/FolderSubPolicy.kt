package com.mbta.app.orch

import com.mbta.app.model.AgentSession
import com.mbta.app.model.AiConnection
import com.mbta.app.model.FlowStatus
import com.mbta.app.model.forgetsAppHistory
import com.mbta.app.model.normalizedFolderKey
import com.mbta.app.model.retryTask

/** 폴더 단위 서브 기본 AI·모델·effort 해석 (미지정 시 메인 값 사용) */
data class SubModelDefaults(
    val connection: AiConnection?,
    val model: String,
    val effort: String
)

fun resolveSubDefaults(main: AgentSession, connections: List<AiConnection>): SubModelDefaults {
    val subConn = main.subConnectionId?.let { id -> connections.find { it.id == id } }
    if (subConn != null) {
        return SubModelDefaults(subConn, main.subModel, main.subEffort)
    }
    val mainConn = main.connectionId?.let { id -> connections.find { it.id == id } }
    return SubModelDefaults(mainConn, main.selectedModel, main.selectedEffort)
}

/** 폴더 서브 일괄 반영 결과 */
data class FolderSubSyncResult(
    val sessions: List<AgentSession>,
    val updatedSubCount: Int,
    val skippedBusyCount: Int
)

/**
 * 폴더 메인에 서브 기본 AI·모델을 저장하고, 폴더 내 유휴 서브 세션들에 일괄 반영한다.
 * 실행 중인 서브([isBusy] == true)는 건드리지 않고 건너뛴 개수를 함께 돌려준다.
 */
fun applySubModelToFolder(
    sessions: List<AgentSession>,
    folderKey: String,
    conn: AiConnection,
    model: String,
    effort: String? = null,
    isBusy: (String) -> Boolean
): FolderSubSyncResult {
    val norm = normalizedFolderKey(folderKey)
    if (norm.isBlank()) return FolderSubSyncResult(sessions, 0, 0)
    var updated = 0
    var skipped = 0
    val next = sessions.map { s ->
        if (s.groupFolderKey() != norm) return@map s
        if (s.isFolderMain) {
            val nextEffort = effort ?: if (s.subConnectionId != conn.id) "" else s.subEffort
            return@map s.copy(subConnectionId = conn.id, subModel = model, subEffort = nextEffort)
        }
        if (isBusy(s.id)) {
            skipped++
            return@map s
        }
        updated++
        val changedAi = s.connectionId != conn.id
        s.copy(
            connectionId = conn.id,
            selectedModel = model,
            selectedEffort = effort ?: if (changedAi) "" else s.selectedEffort,
            webConversationUrl = if (changedAi) "" else s.webConversationUrl,
            cliSessionId = if (changedAi) "" else s.cliSessionId,
            carryTranscript = if (changedAi) s.messages.isNotEmpty() && conn.forgetsAppHistory() else s.carryTranscript
        )
    }
    return FolderSubSyncResult(next, updated, skipped)
}

/** 폴더 내 '!' 오류 서브 정리 결과 */
data class FolderErrorDismissResult(
    val sessions: List<AgentSession>,
    val clearedCount: Int
)

/**
 * 폴더 내 '!' 오류(`last?.isError == true`)가 있는 비작업 서브의 마지막 오류 표시를 해제하고,
 * 폴더 메인 흐름도에 남은 모든 확인 필요(`FlowStatus.ATTENTION`) 단계도 함께 정리한다.
 */
fun dismissFolderSubErrors(
    sessions: List<AgentSession>,
    folderKey: String,
    isWorking: (AgentSession) -> Boolean
): FolderErrorDismissResult {
    val norm = normalizedFolderKey(folderKey)
    if (norm.isBlank()) return FolderErrorDismissResult(sessions, 0)
    val clearedIds = sessions.filter { s ->
        !s.isFolderMain && s.groupFolderKey() == norm && !isWorking(s) && s.messages.lastOrNull()?.isError == true
    }.map { it.id }.toSet()
    val main = sessions.find { it.isFolderMain && it.groupFolderKey() == norm }
    val attentionStepIds = main?.flowChart?.steps
        ?.filter { it.status() == FlowStatus.ATTENTION }
        ?.map { it.id }
        .orEmpty()
    if (clearedIds.isEmpty() && attentionStepIds.isEmpty()) return FolderErrorDismissResult(sessions, 0)

    val next = sessions.map { s ->
        when {
            s.id in clearedIds -> {
                val last = s.messages.last()
                s.copy(messages = s.messages.dropLast(1) + last.copy(isError = false))
            }
            s.isFolderMain && s.groupFolderKey() == norm && s.flowChart != null && attentionStepIds.isNotEmpty() -> {
                val updatedChart = attentionStepIds.fold(s.flowChart) { acc, stepId -> acc.clearAttention(stepId) }
                s.copy(flowChart = updatedChart)
            }
            else -> s
        }
    }
    return FolderErrorDismissResult(next, maxOf(clearedIds.size, attentionStepIds.size))
}

/** 폴더 내 '!' 오류 서브 일괄 재시도 대상 */
data class FolderErrorRetryTargets(
    val mainSession: AgentSession?,
    val stepIds: List<String>,
    val fallbackSubs: List<AgentSession>
)

fun collectFolderErrorRetryTargets(
    sessions: List<AgentSession>,
    folderKey: String,
    isWorking: (AgentSession) -> Boolean
): FolderErrorRetryTargets {
    val norm = normalizedFolderKey(folderKey)
    if (norm.isBlank()) return FolderErrorRetryTargets(null, emptyList(), emptyList())
    val main = sessions.find { it.isFolderMain && it.groupFolderKey() == norm }
    val errorSubs = sessions.filter { s ->
        !s.isFolderMain && s.groupFolderKey() == norm && !isWorking(s) && s.messages.lastOrNull()?.isError == true
    }
    if (errorSubs.isEmpty()) return FolderErrorRetryTargets(main, emptyList(), emptyList())
    val errorIds = errorSubs.map { it.id }.toSet()
    val chartSteps = main?.flowChart?.steps.orEmpty()
    val stepIds = chartSteps.filter { st -> st.retryTask()?.sessionId in errorIds }.map { it.id }
    val coveredSubIds = chartSteps.mapNotNull { st -> st.retryTask()?.sessionId?.takeIf { it in errorIds } }.toSet()
    val fallbackSubs = errorSubs.filter { it.id !in coveredSubIds }
    return FolderErrorRetryTargets(main, stepIds, fallbackSubs)
}

/** 완료 서브 자동 아카이브 결과 */
data class FolderSubArchiveResult(
    val sessions: List<AgentSession>,
    val archivedIds: Set<String>
)

/**
 * 취합·평가가 완료된 오케 서브 세션을 자동 아카이브한다(핀 고정·진행 중·오류·폴더 메인 제외).
 * 매 작업마다 새 서브 세션을 열어도 폴더 탭 목록이 무한정 쌓이지 않게 유지한다.
 */
fun archiveCompletedFolderSubs(
    sessions: List<AgentSession>,
    folderKey: String,
    candidateIds: Set<String>,
    isBusy: (String) -> Boolean
): FolderSubArchiveResult {
    val norm = normalizedFolderKey(folderKey)
    if (norm.isBlank() || candidateIds.isEmpty()) return FolderSubArchiveResult(sessions, emptySet())
    val toArchive = sessions.filter { s ->
        s.id in candidateIds &&
            !s.isFolderMain &&
            !s.isPinned &&
            !s.archived &&
            s.groupFolderKey() == norm &&
            !isBusy(s.id) &&
            s.messages.lastOrNull()?.isError != true
    }.map { it.id }.toSet()
    if (toArchive.isEmpty()) return FolderSubArchiveResult(sessions, emptySet())
    return FolderSubArchiveResult(
        sessions = sessions.map { if (it.id in toArchive) it.copy(archived = true) else it },
        archivedIds = toArchive
    )
}

/** 폴더 내 아카이브된 서브 세션 목록 (최근 활동 내림차순) */
fun archivedFolderSubs(sessions: List<AgentSession>, folderKey: String): List<AgentSession> {
    val norm = normalizedFolderKey(folderKey)
    if (norm.isBlank()) return emptyList()
    return sessions.filter { !it.isFolderMain && it.archived && it.groupFolderKey() == norm }
        .sortedByDescending { it.lastActivityTimestamp() }
}

/** 아카이브된 서브 세션을 활성 목록으로 복원 */
fun restoreArchivedSub(sessions: List<AgentSession>, sessionId: String): List<AgentSession> =
    sessions.map { if (it.id == sessionId && it.archived) it.copy(archived = false) else it }
