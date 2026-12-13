package com.mbta.app.debug

import com.mbta.app.chat.DeferredRound
import com.mbta.app.model.AgentSession
import com.mbta.app.model.FlowStatus
import com.mbta.app.model.MessageRole
import com.mbta.app.model.folderDisplayName
import com.mbta.app.model.isOrchMain
import com.mbta.app.model.withWorkingOwners
import com.mbta.app.ui.SessionBadgeKind
import com.mbta.app.ui.folderGroupKinds
import com.mbta.app.ui.hasPendingQuestion
import com.mbta.app.ui.isSessionWorking
import com.mbta.app.ui.sessionBadgeKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 상태 덤프의 입력. 안드로이드 객체 없이 읽기용 값만 담아 JVM 에서 시험할 수 있다 */
data class DumpInput(
    val appVersion: String,
    val nowMs: Long,
    val clockOffsetMs: Long,
    val foreground: Boolean,
    val activeSessionId: String,
    val activeFolderKey: String?,
    val sessions: List<AgentSession>,
    val sending: Set<String>,
    val activeJobs: Set<String>,
    val queued: Map<String, Int>,
    val unreadDone: Set<String>,
    val compacting: Map<String, Long>,
    val webQuestion: Set<String>,
    val deferred: List<DeferredRound>
)

/** 같은 순수 함수(sessionBadgeKind·folderGroupKinds)로 만든 화면 표시값 + 흐름도·한도 예약 상태를 JSON 으로 만든다. 대화 내용은 앞 글자·길이만 */
fun buildDump(i: DumpInput): JsonObject = buildJsonObject {
    put("schema", 1)
    put("appVersion", i.appVersion)
    put("nowMs", i.nowMs)
    put("clockOffsetMs", i.clockOffsetMs)
    put("foreground", i.foreground)
    put("window", buildJsonObject {
        put("kind", if (i.activeFolderKey != null) "folderMain" else "session")
        put("activeSessionId", i.activeSessionId.take(8))
        put("activeFolderKey", strOrNull(i.activeFolderKey?.let { DebugRedact.line(it, 80) }))
    })
    put("counts", buildJsonObject {
        put("sending", i.sending.size)
        put("activeJobs", i.activeJobs.size)
        put("queuedPrompts", i.queued.values.sum())
        put("unreadDone", i.unreadDone.size)
        put("compacting", i.compacting.size)
        put("deferredRounds", i.deferred.size)
        put("sessions", i.sessions.size)
    })
    put("sendingIds", buildJsonArray { i.sending.sorted().forEach { add(JsonPrimitive(it.take(8))) } })
    put("activeJobIds", buildJsonArray { i.activeJobs.sorted().forEach { add(JsonPrimitive(it.take(8))) } })
    put("unreadDoneIds", buildJsonArray { i.unreadDone.sorted().forEach { add(JsonPrimitive(it.take(8))) } })
    put("compactingSessions", buildJsonArray {
        i.compacting.entries.sortedBy { it.key }.forEach { (id, since) ->
            add(buildJsonObject { put("id", id.take(8)); put("sinceMs", since) })
        }
    })
    val kindOf = { s: AgentSession -> badgeOf(i, s) }
    put("sessions", buildJsonArray {
        val subNo = subNumbers(i.sessions)
        i.sessions.forEach { s ->
            val last = s.messages.lastOrNull()
            add(buildJsonObject {
                put("id", s.id.take(8))
                put("title", DebugRedact.title(s.title))
                put("isFolderMain", s.isFolderMain)
                put("isOrchMain", isOrchMain(s))
                put("subNo", subNo[s.id]?.let { n -> JsonPrimitive(n) } ?: JsonNull)
                put("folder", DebugRedact.line(folderDisplayName(s.groupFolderKey()), 24))
                put("messages", s.messages.size)
                put("lastKind", when {
                    last == null -> "none"
                    last.isError -> "error"
                    last.role == MessageRole.USER -> "user"
                    last.role == MessageRole.ASSISTANT -> "assistant"
                    else -> "system"
                })
                put("lastLen", last?.content?.length ?: 0)
                put("lastHead", strOrNull(last?.let { DebugRedact.preview(it.content) }))
                put("sending", s.id in i.sending)
                put("badge", kindOf(s).name)
            })
        }
    })
    put("folders", buildJsonArray {
        i.sessions.filter { it.isFolderMain }.forEach { main ->
            val key = main.groupFolderKey()
            val members = i.sessions.filter { !it.isFolderMain && key.isNotBlank() && it.groupFolderKey() == key }
            // 폴더 탭 마크: 하위 세션 + 메인이 계획·취합 중이면 메인도 (화면의 FolderStatusBadge 입력과 같음)
            val badgeInput = members + listOfNotNull(main.takeIf { it.id in i.sending })
            val tabMark = folderGroupKinds(badgeInput.map(kindOf)).map { it.name }
            add(buildJsonObject {
                put("key", DebugRedact.line(folderDisplayName(key), 24))
                put("mainId", main.id.take(8))
                put("orch", isOrchMain(main))
                put("tabMark", buildJsonArray { tabMark.forEach { add(JsonPrimitive(it)) } })
                put("limitResumeAt", main.limitResumeAt)
                put("limitResumeTries", main.limitResumeTries)
                put("queuedPrompts", i.queued[main.id] ?: 0)
                put("flow", flowJson(main, i.sending))
                put("deferredRounds", buildJsonArray {
                    i.deferred.filter { it.mainId == main.id }.forEach { d ->
                        add(buildJsonObject {
                            put("id", d.id.take(8)); put("round", d.round)
                            put("pending", d.pending.size); put("results", d.results.size); put("failed", d.failed.size)
                        })
                    }
                })
            })
        }
    })
}

private fun badgeOf(i: DumpInput, s: AgentSession): SessionBadgeKind {
    val last = s.messages.lastOrNull()
    val working = isSessionWorking(s, s.id in i.sending)
    val q = hasPendingQuestion(s, working, s.id in i.webQuestion)
    return sessionBadgeKind(working, last?.isError == true, q, s.id in i.unreadDone)
}

/** 폴더별 서브 번호(만든 순서 1부터). 메인은 없음 */
private fun subNumbers(sessions: List<AgentSession>): Map<String, Int> {
    val out = mutableMapOf<String, Int>()
    sessions.filter { !it.isFolderMain && it.groupFolderKey().isNotBlank() }
        .groupBy { it.groupFolderKey() }
        .values.forEach { group -> group.sortedBy { it.createdAt }.forEachIndexed { n, s -> out[s.id] = n + 1 } }
    return out
}

private fun flowJson(main: AgentSession, working: Set<String>): JsonElement {
    val raw = main.flowChart ?: return JsonNull
    // 화면이 그리는 단계 상태: 응답 중인 서브의 단계는 진행으로 보임
    val chart = raw.withWorkingOwners(working)
    return buildJsonObject {
        put("updatedAt", chart.updatedAt)
        put("steps", JsonArray(chart.steps.map { st ->
            buildJsonObject {
                put("id", st.id)
                put("title", DebugRedact.title(st.title))
                put("status", when (st.status()) {
                    FlowStatus.WAITING -> "WAITING"; FlowStatus.RUNNING -> "RUNNING"
                    FlowStatus.DONE -> "DONE"; FlowStatus.ATTENTION -> "ATTENTION"
                })
                put("autoRetried", st.autoRetried)
                put("after", buildJsonArray { st.after.forEach { add(JsonPrimitive(it)) } })
                put("tasks", buildJsonArray {
                    st.tasks.forEach { t ->
                        add(buildJsonObject {
                            put("session", t.sessionId.take(8))
                            put("status", t.status)
                            put("runId", t.runId.takeLast(8))
                            put("resumeAt", t.resumeAt)
                            put("summaryLen", t.summary.length)
                        })
                    }
                })
            }
        }))
    }
}

private fun strOrNull(s: String?): JsonElement = if (s == null) JsonNull else JsonPrimitive(s)
