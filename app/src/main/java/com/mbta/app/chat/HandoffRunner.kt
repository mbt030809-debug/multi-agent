package com.mbta.app.chat

import com.mbta.app.agent.AgentGateway
import com.mbta.app.agent.AgentReply
import com.mbta.app.agent.AgentRequest
import com.mbta.app.data.SessionRepository
import com.mbta.app.model.AgentSession
import com.mbta.app.model.AiConnection
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.IMPORTED_ID_PREFIX
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.MessageRole
import com.mbta.app.model.availableModelsFor
import com.mbta.app.model.labelIn
import com.mbta.app.model.modelWithEffort
import com.mbta.app.model.usesHiddenWebBridge
import com.mbta.app.model.webSessionKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

data class HandoffRequest(
    /** 인수인계를 만드는 원래 세션 */
    val sessionId: String,
    /** 인수인계를 받는 세션. 새로 만든 것, 불러온 것, 이미 열려 있던 것 */
    val targetSessionId: String,
    /** true 면 AI 요약 + 최근 원문, false 면 전체 원문 */
    val smartSummary: Boolean,
    val includeGit: Boolean,
    val autoSend: Boolean,
    /** 요약을 맡길 AI. null 이거나 세션의 AI면 기존 대화에서 요약 */
    val summarizer: AiConnection? = null
)

/** 세션 전달이 화면·안드로이드 기능을 쓰는 통로 */
interface HandoffEnv {
    /** Git 상태 글. 저장소가 아니면 빈 글 */
    suspend fun gitSnapshot(dir: String): String
    /** 요약용으로 만든 임시 웹 창을 닫음 */
    fun releaseWeb(key: String)
    /** 받는 세션에 인수인계를 넣기 직전 (화면을 그 세션으로 옮김) */
    fun onDelivering(sourceId: String, targetId: String)
    /** 요약 실패. 아무것도 전달하지 않았음 */
    fun onSummaryFailed(request: HandoffRequest, failed: AiConnection?, reason: String)
    /** 웹 파일 첨부 후 전송 전 대기 시간(ms) */
    val webAttachDelayMs: Long get() = 500L
}

/**
 * 원래 세션의 맥락을 다른 세션에 전달. 원래 대화는 바꾸지 않고, 요약에 성공한 뒤에만 전달한다.
 * 진행 중에는 일반 전송과 같은 실행 상태를 써서 중지 버튼과 대기열이 그대로 동작한다.
 */
class HandoffRunner(
    private val repo: SessionRepository,
    private val state: ChatRunState,
    private val gateway: AgentGateway,
    private val scope: CoroutineScope,
    private val chat: ChatRunner,
    private val chatEnv: ChatEnv,
    private val env: HandoffEnv
) {
    private sealed class Summary {
        data class Ok(val text: String, val author: String) : Summary()
        data class Failed(val connection: AiConnection?, val reason: String) : Summary()
    }

    fun start(request: HandoffRequest) {
        if (request.sessionId == request.targetSessionId) return
        val session = find(request.sessionId) ?: return
        val previous = chatEnv.enabledConnections().find { it.id == session.connectionId }
        var stopped: Job? = null
        if (state.sendingMap[session.id] == true && previous != null) {
            stopped = state.activeJobs[session.id]
            chat.cancelSessionTask(session, previous, drainQueue = false)
        }
        state.sendingMap[session.id] = true
        val job = scope.launch(start = CoroutineStart.LAZY) {
            if (stopped != null) {
                stopped.join()
                // 웹은 중지를 누른 직후의 입력이 섞이지 않도록 잠시 대기
                if (previous?.usesHiddenWebBridge() == true) delay(chatEnv.webCancelDelayMs)
            }
            run(request, previous)
        }
        state.activeJobs[session.id] = job
        job.start()
    }

    private suspend fun run(request: HandoffRequest, previous: AiConnection?) {
        val source = find(request.sessionId) ?: return finish(request.sessionId)
        val messages = HandoffText.withoutRedundantHandoffs(
            source.messages.filter { it.role != MessageRole.SYSTEM }
        )

        var summary: Summary.Ok? = null
        if (request.smartSummary && messages.isNotEmpty()) {
            when (val result = summarize(request, source, messages, previous)) {
                is Summary.Ok -> summary = result
                is Summary.Failed -> {
                    finish(source.id)
                    env.onSummaryFailed(request, result.connection, result.reason)
                    // 요약하는 동안 원래 세션에 쌓인 대기열은 실패해도 이어 보냄 (다른 실패 경로와 같게)
                    if (previous != null) chat.sendNextInQueue(source.id, previous)
                    return
                }
            }
        }

        val project = chatEnv.projectFor(source)
        val dir = source.worktreePath.ifBlank { project.workDir }
        val git = if (request.includeGit && dir.isNotBlank()) env.gitSnapshot(dir) else ""

        // 요약하는 동안 받는 세션이 닫혔거나 AI가 꺼졌을 수 있어 지금 저장된 값을 씀
        val current = find(request.sessionId) ?: return finish(request.sessionId)
        val receiving = find(request.targetSessionId)
        val target = chatEnv.enabledConnections().find { it.id == receiving?.connectionId }
        if (receiving == null || target == null) {
            finish(current.id)
            chatEnv.toast("받을 세션이 닫혔거나 AI 연결이 없어 인수인계를 보내지 않았습니다", true)
            if (previous != null) chat.sendNextInQueue(current.id, previous)
            return
        }
        val connections = chatEnv.connectionList()
        val body = HandoffText.context(
            sessionTitle = current.title,
            fromName = previous?.name ?: "이전 AI",
            toName = target.name,
            projectName = project.name,
            workDir = dir,
            messages = messages,
            summary = summary?.text,
            summaryAuthor = summary?.author.orEmpty(),
            gitSnapshot = git
        )
        val isWebTarget = target.usesHiddenWebBridge()
        val isBridgeTarget = !isWebTarget && (target.kind == ConnectionKind.REMOTE_CONTROL || target.kind == ConnectionKind.TERMUX_CLI)
        var promptToSend = body
        var deliveredAsTxt = false
        if (request.autoSend && body.length > HandoffText.TXT_THRESHOLD && (isWebTarget || isBridgeTarget)) {
            val filename = HandoffText.txtFilename(current.title)
            val bytes = body.toByteArray(Charsets.UTF_8)
            if (isWebTarget) {
                if (state.sendingMap[receiving.id] == true) {
                    finish(current.id)
                    chatEnv.toast("받는 웹 세션이 응답 중이라 txt 파일 첨부 전달을 할 수 없습니다. 응답이 끝난 뒤 다시 시도해 주세요", true)
                    if (previous != null) chat.sendNextInQueue(current.id, previous)
                    return
                }
                val targetWebKey = webSessionKey(target.id, receiving.id)
                val attached = gateway.attachWebFile(
                    key = targetWebKey,
                    url = target.endpointUrl,
                    conversationUrl = receiving.webConversationUrl,
                    filename = filename,
                    mimeType = "text/plain",
                    bytes = bytes
                )
                if (!attached) {
                    finish(current.id)
                    chatEnv.toast("인수인계 txt 파일 웹 첨부에 실패해 전달을 중단했습니다", true)
                    if (previous != null) chat.sendNextInQueue(current.id, previous)
                    return
                }
                if (env.webAttachDelayMs > 0L) delay(env.webAttachDelayMs)
                promptToSend = HandoffText.fileContext(
                    sessionTitle = current.title,
                    fromName = previous?.name ?: "이전 AI",
                    toName = target.name,
                    projectName = project.name,
                    workDir = dir,
                    filename = filename,
                    charCount = body.length
                )
                deliveredAsTxt = true
            } else {
                val savedPath = gateway.uploadBridgeFile(filename, bytes)
                if (savedPath.isNullOrBlank()) {
                    finish(current.id)
                    chatEnv.toast("인수인계 txt 파일 브리지 업로드에 실패해 전달을 중단했습니다", true)
                    if (previous != null) chat.sendNextInQueue(current.id, previous)
                    return
                }
                promptToSend = HandoffText.fileContext(
                    sessionTitle = current.title,
                    fromName = previous?.name ?: "이전 AI",
                    toName = target.name,
                    projectName = project.name,
                    workDir = dir,
                    filename = filename,
                    charCount = body.length,
                    filePath = savedPath
                )
                deliveredAsTxt = true
            }
        }
        finish(current.id)
        val modeLabel = buildString {
            append(if (request.smartSummary) "스마트 압축" else "전체 원문")
            if (deliveredAsTxt) append(" · txt 첨부")
        }
        val title = "🔄 '${current.title}' (${previous?.labelIn(connections) ?: "이전 AI"}) → " +
            "${target.labelIn(connections)} 세션 전달 ($modeLabel)"
        val banner = ChatMessage(
            id = "msg_${UUID.randomUUID()}",
            role = MessageRole.SYSTEM,
            content = if (request.autoSend) title else "$title\n\n$body"
        )
        // AI 에게는 전문을 한 글로 보내지만, 받는 세션 화면에는 이전 대화가 말풍선 그대로 보이게 복사해 둠
        val copies = messages.map {
            it.copy(id = IMPORTED_ID_PREFIX + UUID.randomUUID(), inputTokens = 0L, outputTokens = 0L)
        }
        env.onDelivering(current.id, receiving.id)
        // 받는 세션 이름은 원래 세션 이름과 똑같이 맞춤
        repo.update { list -> list.map { if (it.id == receiving.id) it.copy(title = current.title, messages = it.messages + banner + copies) else it } }
        // 받는 세션이 응답 중이면 대기열에 들어감
        if (request.autoSend) find(receiving.id)?.let { chat.send(it, target, promptToSend) }
        // 요약하는 동안 원래 세션에 쌓인 대기열은 이어서 보냄
        if (previous != null) chat.sendNextInQueue(current.id, previous)
    }

    private suspend fun summarize(
        request: HandoffRequest,
        session: AgentSession,
        messages: List<ChatMessage>,
        previous: AiConnection?
    ): Summary {
        val chosen = request.summarizer?.takeIf { it.id != session.connectionId }
        val conn = chosen ?: previous
            ?: return Summary.Failed(null, "기존 AI 연결이 없거나 꺼져 있습니다.")
        // Termux 연결은 보낸 글을 셸 명령으로 실행하므로 요약을 맡기지 않음
        if (conn.kind == ConnectionKind.TERMUX_CLI) {
            return Summary.Failed(conn, "Termux CLI 연결은 요약할 수 없습니다.")
        }
        val isWeb = conn.usesHiddenWebBridge()
        val useOldConversation = chosen == null
        // 다른 AI에게는 앱에 저장된 대화를 보냄. 기존 웹 대화는 이어갈 주소가 없으면 내용을 모를 수 있어 함께 보냄.
        // API·원격 CLI 는 history 로 전달됨.
        val needsTranscript = !useOldConversation || (isWeb && session.webConversationUrl.isBlank())
        val project = chatEnv.projectFor(session)
        val tempId = "summary-${session.id}"
        val webKey = webSessionKey(conn.id, if (useOldConversation) session.id else tempId)
        val baseModel = session.selectedModel.ifBlank { conn.model }
        val effective = if (useOldConversation && !isWeb && baseModel.isNotBlank()) {
            conn.copy(model = modelWithEffort(baseModel, session.selectedEffort, availableModelsFor(conn)))
        } else conn
        val rawTranscript = if (needsTranscript) HandoffText.transcript(messages) else ""
        val isBridgeSummarizer = !isWeb && conn.kind == ConnectionKind.REMOTE_CONTROL
        val summaryPromptText = if (rawTranscript.length > HandoffText.TXT_THRESHOLD && (isWeb || isBridgeSummarizer)) {
            val filename = HandoffText.txtFilename("${session.title}_summary")
            val bytes = rawTranscript.toByteArray(Charsets.UTF_8)
            if (isWeb) {
                val attached = gateway.attachWebFile(
                    key = webKey,
                    url = conn.endpointUrl,
                    conversationUrl = if (useOldConversation) session.webConversationUrl else "",
                    filename = filename,
                    mimeType = "text/plain",
                    bytes = bytes
                )
                if (!attached) {
                    if (!useOldConversation) env.releaseWeb(webKey)
                    return Summary.Failed(conn, "요약용 대화 원문 txt 파일 웹 첨부에 실패했습니다.")
                }
                if (env.webAttachDelayMs > 0L) delay(env.webAttachDelayMs)
                HandoffText.summaryFilePrompt(filename = filename, charCount = rawTranscript.length)
            } else {
                val savedPath = gateway.uploadBridgeFile(filename, bytes)
                if (savedPath.isNullOrBlank()) {
                    return Summary.Failed(conn, "요약용 대화 원문 txt 파일 브리지 업로드에 실패했습니다.")
                }
                HandoffText.summaryFilePrompt(filename = filename, charCount = rawTranscript.length, filePath = savedPath)
            }
        } else {
            HandoffText.summaryPrompt(rawTranscript)
        }
        val agentRequest = AgentRequest(
            connection = effective,
            prompt = summaryPromptText,
            webKey = webKey,
            conversationUrl = if (useOldConversation) session.webConversationUrl else "",
            webModel = if (useOldConversation) session.selectedModel else "",
            webEffort = if (useOldConversation) session.selectedEffort else "",
            history = if (useOldConversation) session.messages else emptyList(),
            sessionId = if (useOldConversation) session.id else tempId,
            cwd = session.worktreePath.ifBlank { project.workDir },
            cliSessionId = if (useOldConversation) session.cliSessionId else "",
            effort = if (useOldConversation) session.selectedEffort else "",
            skipPermissions = false
        )
        val author = conn.labelIn(chatEnv.connectionList())
        val progress = ChatMessage(
            id = "msg_${UUID.randomUUID()}",
            role = MessageRole.SYSTEM,
            content = "${HandoffText.PROGRESS_PREFIX} — ${author}에게 요청했습니다. 중지하면 기존 대화가 그대로 남습니다."
        )
        repo.update { list ->
            list.map { if (it.id == session.id) it.copy(messages = it.messages + progress) else it }
        }
        return try {
            val reply: AgentReply = gateway.ask(agentRequest)
            chatEnv.recordReplyUsage(conn, reply)
            val error = reply.error
            when {
                error != null -> Summary.Failed(conn, error)
                !HandoffText.isUsableSummary(reply.text) -> Summary.Failed(
                    conn,
                    "받은 답이 요약 형식이 아닙니다: " + reply.text.trim().take(200).ifBlank { "(빈 답)" }
                )
                else -> Summary.Ok(reply.text, author)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Summary.Failed(conn, e.message ?: "알 수 없는 오류")
        } finally {
            repo.update { list ->
                list.map { s ->
                    if (s.id == session.id) s.copy(messages = s.messages.filterNot { it.id == progress.id }) else s
                }
            }
            if (!useOldConversation && isWeb) env.releaseWeb(webKey)
        }
    }

    private fun find(id: String) = repo.sessions.find { it.id == id }

    private fun finish(sessionId: String) {
        state.activeJobs.remove(sessionId)
        state.sendingMap[sessionId] = false
    }
}
