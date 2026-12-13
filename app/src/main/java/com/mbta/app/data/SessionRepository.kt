package com.mbta.app.data

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import com.mbta.app.model.InterruptedMessages
import com.mbta.app.model.tidiedSupersededFailures
import com.mbta.app.model.AgentSession

/** 세션 목록의 영구 저장소 (WorkspaceStore 가 구현) */
interface SessionStorage {
    fun loadSessions(): List<AgentSession>
    fun saveSessions(sessions: List<AgentSession>)
}

/**
 * 세션 상태 변경과 저장을 한 곳에서 한다. 화면이 소유하는 상태이며, 화면과 함께 만들어진다.
 *
 * 아직 화면 수명(remember)으로 만든다. 작업이 화면 수명인 동안 앱 수명으로 올리면
 * 중단 표시 복구(restore)가 빠진다. 올리기 전에 이 점을 먼저 해결한다.
 *
 * - update / updateSession: 상태를 바꾸고 바로 저장
 * - updateUnsaved / updateSessionUnsaved: 상태만 바꾸고 저장하지 않음 (기존 코드가 저장하지 않던 곳)
 * - save: 변경과 저장이 떨어져 있어 위 함수로 묶을 수 없을 때만 쓴다
 */
class SessionRepository(private val storage: SessionStorage) {
    private val restored = restore()
    private val _sessions = mutableStateOf(restored.first)
    /** 앱을 켤 때 정리한 낡은 흐름도 실패·정지 기록 수 (화면이 한 번 알림) */
    val tidiedOnRestore: Int = restored.second

    val state: State<List<AgentSession>> get() = _sessions
    val sessions: List<AgentSession> get() = _sessions.value

    fun update(transform: (List<AgentSession>) -> List<AgentSession>) {
        updateUnsaved(transform)
        save()
    }

    fun updateUnsaved(transform: (List<AgentSession>) -> List<AgentSession>) {
        _sessions.value = transform(_sessions.value)
    }

    fun updateSession(id: String, transform: (AgentSession) -> AgentSession) {
        update { list -> list.map { if (it.id == id) transform(it) else it } }
    }

    fun updateSessionUnsaved(id: String, transform: (AgentSession) -> AgentSession) {
        updateUnsaved { list -> list.map { if (it.id == id) transform(it) else it } }
    }

    fun save() {
        storage.saveSessions(_sessions.value)
    }

    /** 화면을 새로 만든 시점에는 실행 중인 작업이 없으므로, 남아 있는 진행 표시는 중단된 것 */
    private fun restore(): Pair<List<AgentSession>, Int> {
        val loaded = storage.loadSessions()
        val interrupted = loaded.map { InterruptedMessages.interrupt(it, InterruptedMessages.RESTARTED, "앱 재시작으로 중단됨") }
        // 이어받는 서브의 흐름도 '진행' 기록은 중단으로 바꾸지 않음 (브리지에서 아직 도는 일을 실패로 보고 다시 보내지 않게)
        val kept = InterruptedMessages.keepRereadableRunning(loaded, interrupted)
        // 최신 실행이 끝난 단계의 낡은 실패·정지 기록을 정리 (완료·질문 대기·최신 실행은 그대로)
        var tidied = 0
        val restored = kept.map { s ->
            val chart = s.flowChart ?: return@map s
            val (next, n) = chart.tidiedSupersededFailures()
            tidied += n
            if (n == 0) s else s.copy(flowChart = next)
        }
        if (restored != loaded) storage.saveSessions(restored)
        return restored to tidied
    }
}
