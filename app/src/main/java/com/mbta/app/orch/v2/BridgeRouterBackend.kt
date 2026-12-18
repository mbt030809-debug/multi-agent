package com.mbta.app.orch.v2

import com.mbta.app.agent.AgentReply
import com.mbta.app.agent.AgentRequest
import com.mbta.app.model.AiConnection
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.usesHiddenWebBridge
import com.mbta.app.model.webSessionKey

/**
 * 라우터 연결 백엔드. 기본은 로컬 브리지 `/claude`(haiku, plan 모드, 호출마다 새 세션)이며,
 * [resolveConn] 으로 사용자가 지정한 경량 API·웹·브리지 연결을 주입받아 사용할 수 있다.
 */
class BridgeRouterBackend(
    private val resolveConn: () -> AiConnection = { ROUTER_CONNECTION },
    private val send: suspend (AgentRequest) -> AgentReply,
) : RouterBackend {
    override suspend fun complete(system: String, user: String): String {
        val rawConn = resolveConn()
        val isCli = rawConn.kind == ConnectionKind.REMOTE_CONTROL || rawConn.kind == ConnectionKind.TERMUX_CLI
        val conn = if (rawConn.kind == ConnectionKind.REMOTE_CONTROL) {
            rawConn.copy(permissionMode = "plan")
        } else {
            rawConn
        }
        val sessionId = "orch2-router-${java.util.UUID.randomUUID()}"
        val reply = send(
            AgentRequest(
                connection = conn,
                prompt = user,
                webKey = if (conn.usesHiddenWebBridge()) webSessionKey(conn.id, sessionId) else "",
                // 호출마다 새 세션 이름: 브리지에서 진행 표시·중지를 이 호출에 할 수 있게 (다른 호출과 겹치지 않게)
                sessionId = sessionId,
                systemPrompt = system,
                effort = if (isCli) "low" else "",
                noShipTextRule = false,
                disableAskAndWiki = true,
            )
        )
        reply.error?.let { throw IllegalStateException(it) }
        return reply.text
    }

    companion object {
        /** 저장하지 않는 라우터 전용 연결 (사용자 연결 목록에 나타나지 않음) */
        val ROUTER_CONNECTION = AiConnection(
            id = "orch-v2-router",
            name = "오케 라우터",
            kind = ConnectionKind.REMOTE_CONTROL,
            model = "haiku",
            endpointUrl = "http://127.0.0.1:8765/claude",
            permissionMode = "plan",
        )
    }
}
