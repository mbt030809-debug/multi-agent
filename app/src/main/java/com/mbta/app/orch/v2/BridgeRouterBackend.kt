package com.mbta.app.orch.v2

import com.mbta.app.agent.AgentReply
import com.mbta.app.agent.AgentRequest
import com.mbta.app.model.AiConnection
import com.mbta.app.model.ConnectionKind

/**
 * 라우터 연결: 로컬 브리지 `/claude`(Claude Code), 모델 haiku, 권한 plan(편집 없음), 호출마다 새 세션.
 * 실제 전송은 [send] 로 받는다(화면이 AgentGateway.ask 를 넘기거나, 시험이 가짜를 넘김). 웹이 아니므로 게이트웨이를 거쳐도 같은 DirectPort 로 간다.
 */
class BridgeRouterBackend(private val send: suspend (AgentRequest) -> AgentReply) : RouterBackend {
    override suspend fun complete(system: String, user: String): String {
        val reply = send(
            AgentRequest(
                connection = ROUTER_CONNECTION,
                prompt = user,
                webKey = "",
                // 호출마다 새 세션 이름: 브리지에서 진행 표시·중지를 이 호출에 할 수 있게 (다른 호출과 겹치지 않게)
                sessionId = "orch2-router-${java.util.UUID.randomUUID()}",
                systemPrompt = system,
                effort = "low",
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
