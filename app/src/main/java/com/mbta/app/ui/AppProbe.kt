package com.mbta.app.ui

import com.mbta.app.chat.ChatRunState
import com.mbta.app.data.SessionRepository

/**
 * 화면(MainScreen)이 지금 상태를 읽고 몇 가지 동작을 부를 수 있게 내놓는 창구.
 * 앱 내 로컬 IPC(무-adb 세션 간 보고·디버깅)와 adb 진단(debug 패키지)이 함께 읽는다.
 * 값은 화면이 살아 있는 동안 [bind] 로 꽂고, 화면이 사라지면 [unbind] 로 뗀다.
 */
object AppProbe {
    data class PtySnapshot(
        val sessionId: String,
        val status: String,
        val hasOverlay: Boolean,
        val hasQuestion: Boolean,
        val hasBgTasks: Boolean,
        val progressTail: List<String> = emptyList()
    )

    class Handle(
        val repo: SessionRepository,
        val chatState: ChatRunState,
        val activeSessionId: () -> String,
        val activeFolderKey: () -> String?,
        val foreground: () -> Boolean,
        val openSession: (String) -> Unit,
        val openFolder: (String) -> Unit,
        /** 세션의 연결로 글을 보냄(화면에서 보내는 것과 같은 경로). 보낼 수 없으면 false */
        val sendText: (sessionId: String, text: String) -> Boolean,
        /** 활성 연결 목록 (fixture-create 연결 지정·auto 선택용) */
        val enabledConnections: () -> List<com.mbta.app.model.AiConnection> = { emptyList() },
        /** 다른 세션 채팅창에 보고 메시지를 기록 (AI 재호출 없음). 대상 세션이 없으면 false */
        val reportToSession: (sessionId: String, sender: String, body: String) -> Boolean = { _, _, _ -> false },
        /** 현재 살아 있는 CLI PTY 상태 스냅샷 */
        val ptySnapshots: () -> List<PtySnapshot> = { emptyList() },
        /** 웹/앱 진단 로그 텍스트 */
        val webLogsText: () -> String = { "" }
    )

    @Volatile
    var handle: Handle? = null
        private set

    fun bind(h: Handle) {
        handle = h
    }

    fun unbind() {
        handle = null
    }
}
