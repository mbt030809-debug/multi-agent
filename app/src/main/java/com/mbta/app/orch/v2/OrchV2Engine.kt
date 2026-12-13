package com.mbta.app.orch.v2

import com.mbta.app.agent.AgentGateway
import com.mbta.app.agent.AgentRequest
import com.mbta.app.chat.v2.OrchV2Entry
import com.mbta.app.chat.v2.OrchV2Host
import com.mbta.app.data.FileOrchStore
import com.mbta.app.data.TaskMeta
import com.mbta.app.model.AgentSession
import com.mbta.app.model.AiConnection
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.webSessionKey
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** 워커 연결: 브리지 Claude Code (`/claude`). 보고 없이 실행하고, 배포 명령은 no_ship 으로 막는다 */
val WORKER_CONNECTION = AiConnection(
    id = "orch-v2-worker",
    name = "오케 v2 워커",
    kind = ConnectionKind.REMOTE_CONTROL,
    model = "",
    endpointUrl = "http://127.0.0.1:8765/claude",
    permissionMode = "acceptEdits",
)

/** 워커 창구: AgentGateway 로 브리지 CLI 를 부른다 (작업 폴더·재개 세션·요청 id 를 그대로 넘김) */
private class GatewayWorkerPort(private val gateway: AgentGateway) : OrchWorkerPort {
    override suspend fun turn(prompt: String, meta: TaskMeta, reattach: Boolean): TurnResult {
        val reply = gateway.ask(
            AgentRequest(
                connection = WORKER_CONNECTION,
                prompt = prompt,
                webKey = "",
                cwd = meta.cwd,
                cliSessionId = meta.cliSessionId,
                requestId = meta.requestId,
                reattach = reattach,
                noShip = true,
                systemPrompt = WORKER_SYSTEM_PROMPT,
            ),
        )
        return TurnResult(reply.text, reply.error, reply.inputTokens, reply.outputTokens, reply.cliSessionId)
    }
}

/** 메인 창구: 폴더 메인이 쓰는 연결·모델 그대로 (새 연결 없음). [conn] 은 배분 때마다 최신 값으로 바뀐다 */
private class GatewayMainPort(
    private val gateway: AgentGateway,
    private val folderId: String,
    private val host: OrchV2Host,
) : OrchMainPort {
    @Volatile var conn: AiConnection? = null

    override suspend fun turn(prompt: String, cliSessionId: String): TurnResult {
        val c = conn ?: return TurnResult("", "메인 연결이 없음", 0L, 0L, cliSessionId)
        val session = host.session(folderId) ?: return TurnResult("", "폴더 메인 세션이 없음", 0L, 0L, cliSessionId)
        val reply = gateway.ask(
            AgentRequest(
                connection = c,
                prompt = prompt,
                webKey = webSessionKey(c.id, folderId),
                conversationUrl = session.webConversationUrl,
                sessionId = folderId,
                cliSessionId = cliSessionId,
                systemPrompt = MAIN_SYSTEM_PROMPT,
                noShip = true,
            ),
        )
        return TurnResult(
            reply.text,
            reply.error,
            reply.inputTokens,
            reply.outputTokens,
            reply.cliSessionId,
            reply.conversationUrl,
        )
    }
}

/**
 * 오케 v2 진입점 (폴더 메인 세션마다 런타임 하나). 채팅 쪽은 [OrchV2Entry] 만 안다.
 * 켜는 조건: 세션의 `orchV2` 가 참 + 전체 허용 스위치 참 (둘 다 기본 꺼짐).
 */
class OrchV2Engine(
    private val baseDir: File,
    private val host: OrchV2Host,
    private val gateway: AgentGateway,
    private val scope: CoroutineScope,
) : OrchV2Entry {
    private val runtimes = HashMap<String, OrchRuntime>()
    private val mainPorts = HashMap<String, GatewayMainPort>()

    init {
        latest = this
    }

    override fun accepts(session: AgentSession): Boolean =
        session.isFolderMain && session.orchV2 && host.v2Allowed()

    override fun submit(session: AgentSession, conn: AiConnection, textRaw: String) {
        val rt = synchronized(this) {
            val port = mainPorts.getOrPut(session.id) { GatewayMainPort(gateway, session.id, host) }
            port.conn = conn
            runtimes.getOrPut(session.id) { newRuntime(session.id) }
        }
        host.appendUser(session.id, textRaw)
        scope.launch {
            rt.start()
            rt.onUserMessage(textRaw)
        }
    }

    private fun newRuntime(folderId: String): OrchRuntime {
        val safe = folderId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
        val dir = File(baseDir, "orch/$safe")
        val port = mainPorts.getValue(folderId)
        return OrchRuntime(
            folderId = folderId,
            store = FileOrchStore(dir),
            worker = GatewayWorkerPort(gateway),
            main = port,
            router = Router(BridgeRouterBackend { gateway.ask(it) }),
            host = host,
            scope = scope,
            workDirOf = { taskId -> File(dir, "tasks/$taskId/work").apply { mkdirs() }.path },
        )
    }

    /** 진단용: 폴더별 작업 줄 (adb 덤프). 잠금 없이 읽는다 */
    fun dumpNow(): List<String> {
        val all = synchronized(this) { runtimes.toMap() }
        return all.flatMap { (id, rt) -> listOf("folder=$id") + rt.dumpNow() }
    }

    companion object {
        /** 가장 최근에 만든 엔진 (adb 진단 명령이 찾는 용도) */
        @Volatile
        var latest: OrchV2Engine? = null
    }
}
