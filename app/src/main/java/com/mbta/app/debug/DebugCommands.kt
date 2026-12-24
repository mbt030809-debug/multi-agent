package com.mbta.app.debug

import com.mbta.app.model.normalizedFolderKey
import com.mbta.app.data.SessionRepository
import com.mbta.app.model.AgentSession
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.MessageRole
import com.mbta.app.model.findConnectionByName
import com.mbta.app.model.initialModelFor
import com.mbta.app.model.labelIn
import com.mbta.app.orch.v2.OrchV2Engine
import com.mbta.app.ui.AppProbe
import com.mbta.app.util.AppClock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.UUID

/** 명령 하나의 결과 */
class DebugResult(val ok: Boolean, val message: String, val payload: JsonElement = JsonNull)

/**
 * 앱 내부 로컬 IPC(무-adb 세션 간 보고·디버깅) 및 adb 명령 처리기.
 * 사용자의 기존 세션은 삭제하지 않고 조회·보고·전송·진단 기능을 제공한다.
 * 모든 명령은 화면 스레드에서 실행된다.
 */
class DebugCommands(
    private val log: DebugLog,
    private val dumper: () -> DebugResult,
) {
    fun run(cmd: String, a1: String, text: String): DebugResult {
        val h = AppProbe.handle
        return when (cmd) {
            "dump" -> dumper()
            "log" -> {
                val limit = a1.toIntOrNull()?.coerceIn(1, DebugLog.CAPACITY) ?: DebugLog.CAPACITY
                val lines = log.snapshot().takeLast(limit)
                DebugResult(true, "ok (${lines.size})", buildJsonArray { lines.forEach { add(JsonPrimitive(it)) } })
            }
            "log-clear" -> { log.clear(); DebugResult(true, "cleared") }
            "ping" -> DebugResult(true, "pong")
            "crash-log" -> readCrashLog()
            "clock-advance" -> {
                val ms = a1.toLongOrNull() ?: return DebugResult(false, "clock-advance <ms> 필요")
                AppClock.offsetMs += ms
                log.add("clock", "offset=${AppClock.offsetMs}")
                DebugResult(true, "offset=${AppClock.offsetMs}")
            }
            "clock-reset" -> { AppClock.offsetMs = 0L; log.add("clock", "offset=0"); DebugResult(true, "offset=0") }
            else -> if (h == null) DebugResult(false, "앱 화면이 아직 없음(MainScreen 이 꽂기 전)") else runWithScreen(h, cmd, a1, text)
        }
    }

    /** ID 정확/접두사(4자+) 또는 세션 제목(정확/부분 일치)으로 세션을 찾는다 */
    internal fun resolve(repo: SessionRepository, idOrTitle: String): AgentSession? {
        val q = idOrTitle.trim()
        if (q.isEmpty()) return null
        repo.sessions.firstOrNull { it.id == q }?.let { return it }
        if (q.length >= 4) {
            val byPrefix = repo.sessions.filter { it.id.startsWith(q) }
            if (byPrefix.size == 1) return byPrefix.single()
        }
        val exactTitle = repo.sessions.filter { it.title.trim().equals(q, ignoreCase = true) }
        if (exactTitle.size == 1) return exactTitle.single()
        val partialTitle = repo.sessions.filter { it.title.contains(q, ignoreCase = true) }
        return partialTitle.singleOrNull()
    }

    /** [ref] 는 폴더 경로 또는 그 폴더 세션 id 앞 4자 이상. 보관하지 않은 세션 하나를 열고, 열린 것을 확인한 뒤에만 성공 */
    private fun openFolder(h: AppProbe.Handle, ref: String): DebugResult {
        val q = ref.trim()
        if (q.isEmpty()) return DebugResult(false, "폴더 경로 또는 폴더 세션 id 앞 4자 이상 필요")
        val sessions = h.repo.sessions
        val path = normalizedFolderKey(q)
        val folder = sessions.firstOrNull { path.isNotEmpty() && it.groupFolderKey() == path }?.groupFolderKey()
            ?: sessions.firstOrNull { it.id == q }?.groupFolderKey()
            ?: sessions.filter { q.length >= 4 && it.id.startsWith(q) }.map { it.groupFolderKey() }.distinct().singleOrNull()
        val candidates = if (folder.isNullOrBlank()) emptyList() else sessions.filter { !it.archived && it.groupFolderKey() == folder }
        val target = candidates.firstOrNull { it.id == FIXTURE_MAIN }
            ?: candidates.firstOrNull { it.isFolderMain }
            ?: candidates.firstOrNull()
            ?: return DebugResult(false, "그 폴더의 세션이 없습니다")
        h.openSession(target.id)
        if (h.activeSessionId() != target.id) return DebugResult(false, "세션이 열리지 않음 ${target.id.take(8)}")
        log.add("open-folder", "session=${target.id.take(8)}")
        return DebugResult(true, "opened ${target.id.take(8)} (${target.title})")
    }

    /** 오케 전체 상태. 결과의 message 는 200자에서 잘리므로 줄은 payload 배열로 보냄. [lines] 가 null 이면 엔진이 아직 없음 */
    internal fun v2StatusResult(lines: List<String>?): DebugResult {
        if (lines == null) return DebugResult(true, "엔진 없음")
        val payload = buildJsonArray { lines.forEach { add(JsonPrimitive(DebugRedact.line(it, V2_STATUS_LINE_MAX))) } }
        return DebugResult(true, "folders=${lines.count { it.startsWith("folder=") }} lines=${lines.size}", payload)
    }

    private fun runWithScreen(h: AppProbe.Handle, cmd: String, a1: String, text: String): DebugResult = when (cmd) {
        "sessions" -> listSessions(h)
        "read" -> readSessionMessages(h, a1, text)
        "report" -> reportToSession(h, a1, text)
        "pty-status" -> listPtyStatus(h)
        "web-logs" -> readWebLogs(h, a1)
        "v2-status" -> v2StatusResult(OrchV2Engine.latest?.dumpNow())
        "v2-board" -> readV2Board(h, a1)
        "open-session" -> resolve(h.repo, a1)?.let { h.openSession(it.id); log.add("open-session", it.id.take(8)); DebugResult(true, "opened ${it.id.take(8)} (${it.title})") }
            ?: DebugResult(false, "세션 id 앞 4자 이상 또는 고유한 세션 이름 필요")
        "open-folder" -> openFolder(h, a1)
        "open-sub" -> openSub(h, a1, text)
        "send" -> {
            val s = resolve(h.repo, a1)
            when {
                s == null -> DebugResult(false, "세션 id 앞 4자 이상 또는 고유한 세션 이름 필요")
                text.isBlank() -> DebugResult(false, "보낼 글 없음")
                else -> {
                    log.add("send", "session=${s.id.take(8)} len=${text.length}")
                    if (h.sendText(s.id, text)) DebugResult(true, "sent to ${s.title.ifBlank { s.id.take(8) }} len=${text.length}")
                    else DebugResult(false, "보낼 수 없음(연결 없음)")
                }
            }
        }
        "fixture-create" -> fixtureCreate(h, a1, text)
        "fixture-remove" -> {
            val ids = h.repo.sessions.filter { it.id.startsWith(FIXTURE_PREFIX) }.map { it.id }.toSet()
            ids.forEach { h.chatState.forgetSession(it) }
            h.repo.update { list -> list.filterNot { it.id in ids } }
            if (h.activeFolderKey() == FIXTURE_DIR || h.activeSessionId().startsWith(FIXTURE_PREFIX)) h.repo.sessions.firstOrNull()?.let { h.openSession(it.id) }
            log.add("fixture", "removed=${ids.size}")
            DebugResult(true, "removed=${ids.size}")
        }
        "fixture-working" -> {
            val on = a1 == "on"
            h.chatState.sendingMap[FIXTURE_SUB1] = on
            log.add("fixture", "sub1 sending=$on")
            DebugResult(true, "sub1 sending=$on")
        }
        else -> DebugResult(false, "알 수 없는 명령: $cmd")
    }

    private fun listSessions(h: AppProbe.Handle): DebugResult {
        val activeId = h.activeSessionId()
        val sending = h.chatState.sendingMap.filterValues { it }.keys
        val arr = buildJsonArray {
            h.repo.sessions.forEach { s ->
                val last = s.messages.lastOrNull()
                val v2 = OrchV2Engine.latest?.uiBoardSnapshot(s.id)
                add(buildJsonObject {
                    put("id", s.id)
                    put("title", s.title)
                    put("active", s.id == activeId)
                    put("workDir", s.workDir)
                    put("connectionId", s.connectionId.orEmpty())
                    put("model", s.selectedModel)
                    put("cliSessionId", s.cliSessionId)
                    put("sending", s.id in sending || v2?.mainBusy == true)
                    put("messages", s.messages.size)
                    put("lastRole", last?.role?.name ?: "")
                    put("lastIsError", last?.isError == true)
                    put("lastTimestamp", last?.timestamp ?: 0L)
                    put("lastPreview", last?.content?.take(160).orEmpty())
                    put("orchLanes", v2?.lanes?.size ?: 0)
                    put("orchMainBusy", v2?.mainBusy == true)
                })
            }
        }
        return DebugResult(true, "sessions=${h.repo.sessions.size}", arr)
    }

    private fun readSessionMessages(h: AppProbe.Handle, target: String, limitRaw: String): DebugResult {
        val s = resolve(h.repo, target)
            ?: return DebugResult(false, "세션을 찾지 못했습니다: $target")
        val limit = limitRaw.trim().toIntOrNull()?.coerceIn(1, 50) ?: 10
        val slice = s.messages.takeLast(limit)
        val payload = buildJsonObject {
            put("id", s.id)
            put("title", s.title)
            put("workDir", s.workDir)
            put("totalMessages", s.messages.size)
            put("messages", buildJsonArray {
                slice.forEach { m ->
                    add(buildJsonObject {
                        put("id", m.id)
                        put("role", m.role.name)
                        put("agentName", m.agentName)
                        put("isError", m.isError)
                        put("timestamp", m.timestamp)
                        put("content", m.content.take(8000))
                    })
                }
            })
        }
        return DebugResult(true, "${s.title} (${slice.size}/${s.messages.size})", payload)
    }

    private fun reportToSession(h: AppProbe.Handle, target: String, body: String): DebugResult {
        val s = resolve(h.repo, target)
            ?: return DebugResult(false, "보고 대상 세션을 찾지 못했습니다: $target")
        val clean = body.trim()
        if (clean.isEmpty()) return DebugResult(false, "보고 내용이 비어 있습니다")
        val ok = h.reportToSession(s.id, "세션 보고", clean)
        return if (ok) {
            log.add("report", "to=${s.id.take(8)} len=${clean.length}")
            DebugResult(true, "reported to ${s.title.ifBlank { s.id.take(8) }} (${clean.length}자)")
        } else {
            DebugResult(false, "보고 기록에 실패했습니다")
        }
    }

    private fun listPtyStatus(h: AppProbe.Handle): DebugResult {
        val snaps = h.ptySnapshots()
        val arr = buildJsonArray {
            snaps.forEach { p ->
                add(buildJsonObject {
                    put("sessionId", p.sessionId)
                    put("status", p.status)
                    put("hasOverlay", p.hasOverlay)
                    put("hasQuestion", p.hasQuestion)
                    put("hasBgTasks", p.hasBgTasks)
                    put("progressTail", buildJsonArray { p.progressTail.forEach { add(JsonPrimitive(it)) } })
                })
            }
        }
        return DebugResult(true, "ptys=${snaps.size}", arr)
    }

    private fun readWebLogs(h: AppProbe.Handle, tailArg: String): DebugResult {
        val tail = tailArg.trim().toIntOrNull()?.coerceIn(10, 500) ?: 100
        val lines = h.webLogsText().lines().takeLast(tail)
        return DebugResult(true, "lines=${lines.size}", buildJsonArray { lines.forEach { add(JsonPrimitive(it)) } })
    }

    private fun readV2Board(h: AppProbe.Handle, target: String): DebugResult {
        val engine = OrchV2Engine.latest ?: return DebugResult(false, "오케 v2 엔진 없음")
        val targets = if (target.isBlank()) {
            h.repo.sessions
        } else {
            listOfNotNull(resolve(h.repo, target))
        }
        if (target.isNotBlank() && targets.isEmpty()) {
            return DebugResult(false, "세션을 찾지 못했습니다: $target")
        }
        val arr = buildJsonArray {
            targets.forEach { s ->
                val snap = engine.uiBoardSnapshot(s.id) ?: return@forEach
                if (target.isBlank() && snap.lanes.isEmpty() && !snap.mainBusy && snap.mainCalls == 0) return@forEach
                add(buildJsonObject {
                    put("sessionId", s.id)
                    put("title", s.title)
                    put("isFullTrack", snap.isFullTrack)
                    put("mainBusy", snap.mainBusy)
                    put("mainPhase", snap.mainPhase)
                    put("mainCalls", snap.mainCalls)
                    put("mainErrors", snap.mainErrors)
                    put("activeMergeTaskId", snap.activeMergeTaskId ?: "")
                    put("lanes", buildJsonArray {
                        snap.lanes.forEach { l ->
                            add(buildJsonObject {
                                put("id", l.id)
                                put("title", l.title)
                                put("state", l.stateName)
                                put("track", l.trackName)
                                put("generation", l.generation)
                                put("attempts", l.attempts)
                                put("spentTokens", l.spentTokens)
                                put("isMerging", l.isMerging)
                            })
                        }
                    })
                })
            }
        }
        return DebugResult(true, "boards=${arr.size}", arr)
    }

    private fun readCrashLog(): DebugResult {
        val candidates = listOf(
            File("/sdcard/Download/mbta-crash.txt"),
            File("/data/data/com.termux/files/last_crash.txt")
        )
        val found = candidates.firstOrNull { it.isFile && it.length() > 0L }
            ?: return DebugResult(true, "크래시 로그 없음", buildJsonObject { put("exists", false) })
        val content = runCatching { found.readText(Charsets.UTF_8).takeLast(8000) }.getOrDefault("")
        return DebugResult(
            true,
            "crash log (${found.name})",
            buildJsonObject {
                put("exists", true)
                put("path", found.absolutePath)
                put("modifiedMs", found.lastModified())
                put("content", content)
            }
        )
    }

    /** 폴더 메인의 폴더에 지정한 AI 로 임시 서브(`adbtest-*`)를 만들어 바로 엶. [ai] 가 비면 메인 연결 */
    private fun openSub(h: AppProbe.Handle, mainArg: String, ai: String): DebugResult {
        val main = resolve(h.repo, mainArg)?.takeIf { it.isFolderMain }
            ?: return DebugResult(false, "폴더 메인 세션 id 앞 4자 이상(하나만 맞아야 함) 필요")
        val enabled = h.enabledConnections()
        val mainConn = enabled.find { it.id == main.connectionId } ?: enabled.firstOrNull()
        val conn = (if (ai.isBlank()) mainConn else findConnectionByName(enabled, ai, prefer = mainConn))
            ?: return DebugResult(false, "AI 연결을 찾지 못함. 가능: ${enabled.joinToString { it.labelIn(enabled) }}")
        val same = conn.id == mainConn?.id
        val sub = AgentSession(
            id = FIXTURE_PREFIX + UUID.randomUUID(), projectId = main.projectId, title = "[ADB-TEST] ${conn.labelIn(enabled)}".take(40),
            connectionId = conn.id, selectedModel = if (same && main.selectedModel.isNotBlank()) main.selectedModel else initialModelFor(conn),
            selectedEffort = if (same) main.selectedEffort else "",
            workDir = main.groupFolderKey(), createdAt = AppClock.now()
        )
        h.repo.update { it + sub }
        h.openSession(sub.id)
        log.add("open-sub", "session=${sub.id} conn=${conn.id}")
        return DebugResult(true, "opened ${sub.id}", buildJsonObject { put("sessionId", sub.id); put("connectionId", conn.id) })
    }

    private fun resolveFixtureConnection(h: AppProbe.Handle, arg: String): String {
        val raw = arg.trim()
        if (raw.isBlank()) return "adbtest-none"
        val enabled = h.enabledConnections()
        if (raw.equals("auto", ignoreCase = true)) {
            return enabled.firstOrNull { it.kind == ConnectionKind.REMOTE_CONTROL }?.id
                ?: enabled.firstOrNull { it.kind in setOf(ConnectionKind.CLAUDE_API, ConnectionKind.GEMINI_API, ConnectionKind.OPENAI_API) }?.id
                ?: enabled.firstOrNull()?.id
                ?: "adbtest-none"
        }
        return enabled.firstOrNull { c ->
            c.id == raw || c.id.startsWith(raw) || c.name.equals(raw, ignoreCase = true) || c.kind.name.equals(raw, ignoreCase = true)
        }?.id ?: raw
    }

    private fun fixtureCreate(h: AppProbe.Handle, connArg: String = "", workDirArg: String = ""): DebugResult {
        val connId = resolveFixtureConnection(h, connArg)
        val dir = workDirArg.trim().ifBlank { FIXTURE_DIR }
        if (h.repo.sessions.any { it.id == FIXTURE_MAIN }) {
            if (connArg.isNotBlank() || workDirArg.isNotBlank()) {
                h.repo.update { list ->
                    list.map { s ->
                        if (!s.id.startsWith(FIXTURE_PREFIX)) s
                        else s.copy(
                            connectionId = if (connArg.isNotBlank()) connId else s.connectionId,
                            workDir = if (workDirArg.isNotBlank()) dir else s.workDir
                        )
                    }
                }
                log.add("fixture", "updated conn=$connId dir=$dir")
            }
            return DebugResult(true, "fixture ready conn=$connId", buildJsonObject { put("connectionId", connId); put("workDir", dir) })
        }
        val now = AppClock.now()
        fun sub(id: String, n: Int) = AgentSession(
            id = id, title = "[ADB-TEST] 서브$n", workDir = dir, connectionId = connId, createdAt = now + n,
            messages = listOf(ChatMessage(id = "$id-m1", role = MessageRole.ASSISTANT, content = "시험용 응답"))
        )
        val main = AgentSession(
            id = FIXTURE_MAIN, title = "[ADB-TEST] 메인", workDir = dir, isFolderMain = true, mainAiChosen = true,
            connectionId = connId, createdAt = now,
            messages = listOf(ChatMessage(id = "$FIXTURE_MAIN-m1", role = MessageRole.ASSISTANT, content = "시험용 메인"))
        )
        h.repo.update { it + main + sub(FIXTURE_SUB1, 1) + sub(FIXTURE_SUB2, 2) }
        log.add("fixture", "created conn=$connId dir=$dir")
        return DebugResult(true, "fixture created conn=$connId", buildJsonObject { put("connectionId", connId); put("workDir", dir) })
    }

    companion object {
        const val FIXTURE_PREFIX = "adbtest-"
        const val FIXTURE_MAIN = "adbtest-main"
        const val FIXTURE_SUB1 = "adbtest-sub1"
        const val FIXTURE_SUB2 = "adbtest-sub2"
        const val FIXTURE_DIR = "/adbtest/adbdiag-fixture"
        private const val V2_STATUS_LINE_MAX = 400
    }
}
