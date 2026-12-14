package com.mbta.app.debug

import com.mbta.app.data.SessionRepository
import com.mbta.app.model.AgentSession
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.FLOW_DONE
import com.mbta.app.model.FLOW_FAILED
import com.mbta.app.model.FLOW_RUNNING
import com.mbta.app.model.FlowChart
import com.mbta.app.model.FlowStep
import com.mbta.app.model.FlowTask
import com.mbta.app.model.MessageRole
import com.mbta.app.model.findConnectionByName
import com.mbta.app.model.initialModelFor
import com.mbta.app.model.labelIn
import com.mbta.app.model.limitResumeAt
import com.mbta.app.model.setResumeAt
import com.mbta.app.model.tidiedSupersededFailures
import com.mbta.app.ui.AppProbe
import com.mbta.app.util.AppClock
import com.mbta.app.util.AppEvents
import kotlinx.serialization.json.JsonElement
import com.mbta.app.orch.resolveSubDefaults
import com.mbta.app.orch.v2.OrchV2Engine
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID

/** 명령 하나의 결과 */
class DebugResult(val ok: Boolean, val message: String, val payload: JsonElement = JsonNull)

/**
 * adb 명령: 화면을 만지지 않고 앱 내부 기능을 부른다. 사용자의 기존 세션은 고치거나 지우지 않는다(시험용 임시 세션 `adbtest-*` 만 만들고 지움).
 * 모든 명령은 화면 스레드에서 실행된다.
 */
class DebugCommands(
    private val log: DebugLog,
    /** `route_probe` 을 연결하는 자리 (없으면 미연결 안내) */
    private val routeProbe: (() -> DebugResult)? = null,
    private val dumper: () -> DebugResult,
) {
    fun run(cmd: String, a1: String, text: String): DebugResult {
        val h = AppProbe.handle
        return when (cmd) {
            "dump" -> dumper()
            "log" -> DebugResult(true, "ok", buildJsonArray { log.snapshot().forEach { add(JsonPrimitive(it)) } })
            "log-clear" -> { log.clear(); DebugResult(true, "cleared") }
            "ping" -> DebugResult(true, "pong")
            "route_probe" -> routeProbe?.invoke() ?: DebugResult(false, "route_probe 미연결")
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

    private fun resolve(repo: SessionRepository, idOrPrefix: String): AgentSession? {
        if (idOrPrefix.length < 4) return null
        val hits = repo.sessions.filter { it.id.startsWith(idOrPrefix) }
        return hits.singleOrNull()
    }

    private fun runWithScreen(h: AppProbe.Handle, cmd: String, a1: String, text: String): DebugResult = when (cmd) {
        // 오케 v2: 폴더 메인 세션 하나만 켜고 끈다 (기본 꺼짐). 상태는 읽기 전용 요약
        "v2-on", "v2-off" -> resolve(h.repo, a1)?.takeIf { it.isFolderMain }?.let { s ->
            h.repo.updateSession(s.id) { it.copy(orchV2 = cmd == "v2-on") }
            log.add(cmd, s.id.take(8))
            DebugResult(true, "$cmd ${s.id.take(8)}")
        } ?: DebugResult(false, "폴더 메인 세션 id 앞 4자 이상(하나만 맞아야 함) 필요")
        "v2-status" -> DebugResult(true, (OrchV2Engine.latest?.dumpNow() ?: listOf("엔진 없음")).joinToString(" | "))
        "open-session" -> resolve(h.repo, a1)?.let { h.openSession(it.id); log.add("open-session", it.id.take(8)); DebugResult(true, "opened ${it.id.take(8)}") }
            ?: DebugResult(false, "세션 id 앞 4자 이상(하나만 맞아야 함) 필요")
        "open-folder" -> {
            val key = h.repo.sessions.firstOrNull { it.isFolderMain && (it.id.startsWith(a1) && a1.length >= 4 || it.groupFolderKey() == a1) }?.groupFolderKey()
            if (key.isNullOrBlank()) DebugResult(false, "폴더 메인 id 앞 4자 또는 폴더 경로 필요")
            else { h.openFolder(key); log.add("open-folder", key.substringAfterLast('/')); DebugResult(true, "opened folder") }
        }
        "open-sub" -> openSub(h, a1, text)
        "send" -> {
            val s = resolve(h.repo, a1)
            when {
                s == null -> DebugResult(false, "세션 id 앞 4자 이상 필요")
                text.isBlank() -> DebugResult(false, "보낼 글 없음")
                else -> {
                    log.add("send", "session=${s.id.take(8)} len=${text.length}")
                    if (h.sendText(s.id, text)) DebugResult(true, "sent len=${text.length}") else DebugResult(false, "보낼 수 없음(연결 없음)")
                }
            }
        }
        "limit-inject" -> limitInject(h, a1, text)
        "tidy-run" -> {
            var total = 0
            h.repo.update { list -> list.map { s ->
                val chart = s.flowChart ?: return@map s
                val (next, n) = chart.tidiedSupersededFailures()
                total += n
                if (n == 0) s else s.copy(flowChart = next)
            } }
            AppEvents.emit("tidy-run") { "removed=$total" }
            DebugResult(true, "removed=$total")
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

    /** 폴더 메인의 폴더에 지정한 AI 로 임시 서브(`adbtest-*`)를 만들어 바로 엶. [ai] 가 비면 폴더 서브 기본 AI */
    private fun openSub(h: AppProbe.Handle, mainArg: String, ai: String): DebugResult {
        val main = resolve(h.repo, mainArg)?.takeIf { it.isFolderMain }
            ?: return DebugResult(false, "폴더 메인 세션 id 앞 4자 이상(하나만 맞아야 함) 필요")
        val enabled = h.enabledConnections()
        val def = resolveSubDefaults(main, enabled)
        val conn = (if (ai.isBlank()) def.connection else findConnectionByName(enabled, ai, prefer = def.connection))
            ?: return DebugResult(false, "AI 연결을 찾지 못함. 가능: ${enabled.joinToString { it.labelIn(enabled) }}")
        val same = conn.id == def.connection?.id
        val sub = AgentSession(
            id = FIXTURE_PREFIX + UUID.randomUUID(), projectId = main.projectId, title = "[ADB-TEST] ${conn.labelIn(enabled)}".take(40),
            connectionId = conn.id, selectedModel = if (same) def.model else initialModelFor(conn), selectedEffort = if (same) def.effort else "",
            workDir = main.groupFolderKey(), createdAt = AppClock.now()
        )
        h.repo.update { it + sub }
        h.openSession(sub.id)
        log.add("open-sub", "session=${sub.id} conn=${conn.id}")
        return DebugResult(true, "opened ${sub.id}", buildJsonObject { put("sessionId", sub.id); put("connectionId", conn.id) })
    }

    /** 서브의 흐름도 단계 기록을 '한도 초과로 실패'로 바꾸고 문구의 리셋 시각으로 재개를 예약 (실제 실행 경로와 같은 순수 함수를 씀) */
    private fun limitInject(h: AppProbe.Handle, subArg: String, text: String): DebugResult {
        val sub = resolve(h.repo, subArg) ?: return DebugResult(false, "서브 id 앞 4자 이상 필요")
        val limitText = text.ifBlank { "5-hour limit reached ∙ resets 8:10am (UTC)" }
        val at = limitResumeAt(limitText, AppClock.now())
        val main = h.repo.sessions.firstOrNull { m -> m.flowChart?.steps?.any { st -> st.tasks.lastOrNull()?.sessionId == sub.id } == true }
            ?: return DebugResult(false, "그 서브가 흐름도의 단계 담당이 아님")
        val chart = main.flowChart ?: return DebugResult(false, "흐름도 없음")
        val step = chart.steps.first { it.tasks.lastOrNull()?.sessionId == sub.id }
        val t = step.tasks.last()
        var next = chart.finish(step.id, sub.id, t.runId, FLOW_FAILED, AppClock.now())
        next = next.setResumeAt(step.id, sub.id, t.runId, at ?: 0L, AppClock.now())
        h.repo.updateSession(main.id) { it.copy(flowChart = next) }
        h.repo.updateSession(sub.id) { s ->
            s.copy(messages = s.messages + ChatMessage(id = "adbtest-lim-${AppClock.now()}", role = MessageRole.ASSISTANT, content = limitText, isError = true))
        }
        AppEvents.emit("limit-inject") { "main=${main.id.take(8)} step=${step.id} sub=${sub.id.take(8)} resumeAt=${at ?: 0L}" }
        return DebugResult(at != null, if (at != null) "resumeAt=$at" else "리셋 시각을 해석하지 못함", buildJsonObject { put("resumeAt", at ?: 0L); put("step", step.id) })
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
        val chart = FlowChart(
            steps = listOf(
                // 앞선 실행(r1)이 실패했지만 최신 실행(r2)이 완료: 낡은 실패 기록 정리 대상
                FlowStep("s1", "낡은 실패 정리", tasks = listOf(
                    FlowTask(FIXTURE_SUB1, "a", FLOW_FAILED, "r1"), FlowTask(FIXTURE_SUB1, "a", FLOW_DONE, "r2"))),
                // 서브1 이 응답 중이면 진행으로 보여야 함
                FlowStep("s2", "응답 중 표시", after = listOf("s1"), tasks = listOf(FlowTask(FIXTURE_SUB1, "b", FLOW_RUNNING, "r3"))),
                // 한도 주입 시험용
                FlowStep("s3", "한도 재개 시험", tasks = listOf(FlowTask(FIXTURE_SUB2, "c", FLOW_RUNNING, "r4")))
            ),
            updatedAt = now
        )
        val main = AgentSession(
            id = FIXTURE_MAIN, title = "[ADB-TEST] 메인", workDir = dir, isFolderMain = true, mainAiChosen = true,
            connectionId = connId, createdAt = now, flowChart = chart,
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
    }
}
