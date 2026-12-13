package com.mbta.app.ui

import com.mbta.app.chat.ChatRunState
import com.mbta.app.data.SessionRepository

/**
 * 화면(MainScreen)이 지금 상태를 읽고 몇 가지 동작을 부를 수 있게 내놓는 창구. adb 진단(debug 패키지)이 읽는다.
 * 값은 화면이 살아 있는 동안 [bind] 로 꽂고, 화면이 사라지면 [unbind] 로 뗀다. 진단이 꺼져 있어도 이 참조만 있을 뿐 아무 일도 하지 않는다.
 */
object AppProbe {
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
        val enabledConnections: () -> List<com.mbta.app.model.AiConnection> = { emptyList() }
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
