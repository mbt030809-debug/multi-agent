package com.mbta.app.chat

import com.mbta.app.model.FailureKind
import com.mbta.app.model.InterruptedMessages
import com.mbta.app.model.QUESTION_ANSWER_ID_PREFIX
import com.mbta.app.model.isUserRequest
import com.mbta.app.model.classifyFailure
import com.mbta.app.model.LIMIT_ZERO_NOTICE
import com.mbta.app.model.NO_REPLY_NOTICE
import com.mbta.app.model.emptyReplyNotice
import com.mbta.app.model.limitNoticeOf
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import com.mbta.app.agent.AgentGateway
import com.mbta.app.agent.AgentListener
import com.mbta.app.agent.AgentReply
import com.mbta.app.agent.AgentRequest
import com.mbta.app.data.SessionRepository
import com.mbta.app.model.AgentSession
import com.mbta.app.model.AiConnection
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.MessageRole
import com.mbta.app.model.availableModelsFor
import com.mbta.app.model.labelIn
import com.mbta.app.model.modelWithEffort
import com.mbta.app.model.supportsOrch
import com.mbta.app.model.usesHiddenWebBridge
import com.mbta.app.model.webSessionKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * 일반 대화 실행: 전송·대기열·중지·자동 재시도·알림.
 * 화면 값과 안드로이드 기능은 [ChatEnv] 로만 받는다. 폴더 오케 v2 분기는 [ChatEnv.orchV2] 로 넘긴다.
 */
class ChatRunner(
    private val repo: SessionRepository,
    private val state: ChatRunState,
    private val gateway: AgentGateway,
    private val scope: CoroutineScope,
    private val env: ChatEnv
) {
    /**
     * 대기열을 거치지 않고 지금 보냄.
     * 응답 중인 웹에는 작업을 멈추지 않고 끼워넣고, 받지 않는 웹과 API·CLI 는 멈춘 뒤 보냄.
     */
    fun sendNow(session: AgentSession, conn: AiConnection, textRaw: String, directMain: Boolean = true) {
        val text = stripAttMarker(textRaw)
        if (text.isBlank()) return
        if (state.sendingMap[session.id] != true) {
            sendInternal(session, conn, textRaw, afterQueue = false, directMain = directMain)
            return
        }
        val lock = state.sendNowLocks.getOrPut(session.id) { Mutex() }
        scope.launch { lock.withLock { interrupt(session.id, conn, textRaw, text, directMain = directMain) } }
    }

    private suspend fun interrupt(sessionId: String, conn: AiConnection, textRaw: String, text: String, directMain: Boolean = true) {
        val session = repo.sessions.find { it.id == sessionId } ?: return
        val run = state.liveWebRuns[sessionId]
        val switched = state.runningSends[sessionId]?.let { it.sessionConnId != session.connectionId } == true
        if (state.sendingMap[sessionId] == true && run != null && !switched && !text.startsWith("@")) {
            // 질문 중에는 끼워넣지 않고 보관. 답은 질문 카드에서만
            if (state.webQuestionMap[sessionId] != null) {
                hold(sessionId, textRaw)
                return
            }
            if (env.insertWhileAnswering(run.webKey, run.kind, text)) {
                val current = state.liveWebRuns[sessionId]
                if (current === run) run.split(textRaw)
                else {
                    // 답이 막 끝나 말풍선을 나눌 수 없어도 웹에는 전달됐으므로 대화에는 남김 (그 답은 새로고침으로 읽힘)
                    repo.updateSession(sessionId) { s ->
                        s.copy(messages = s.messages + ChatMessage(id = "msg_${UUID.randomUUID()}", role = MessageRole.USER, content = textRaw))
                    }
                    env.toast("글은 웹에 전달됐지만 답을 이어받지 못했습니다. 웹 화면을 확인해 주세요.", true)
                }
                return
            }
            if (state.sendingMap[sessionId] == true) env.toast("작업 중에는 받지 않아, 멈추고 보냅니다", false)
        }
        replaceAndSend(sessionId, conn, textRaw, directMain = directMain)
    }

    /**
     * 실행 중인 작업을 '대체됨'으로 멈추고, 멈춤이 끝나면 [textRaw] 를 대기열보다 먼저 보냄.
     * 기다리는 작업은 [ChatRunState.pendingSendNow] 에 두어, 그 사이 사용자가 정지를 누르면 취소되고 글은 대기열 맨 앞에 남음.
     * 이 작업은 자기가 멈춘 작업이 아닌 다른 전송의 전송 중 표시를 내리지 않음
     */
    private suspend fun replaceAndSend(sessionId: String, conn: AiConnection, textRaw: String, directMain: Boolean) {
        val session = repo.sessions.find { it.id == sessionId } ?: return
        if (state.sendingMap[sessionId] != true) {
            sendInternal(session, conn, textRaw, afterQueue = false, directMain = directMain)
            return
        }
        val job = state.activeJobs[sessionId]
        val running = runningConn(sessionId, job, conn)
        val bridgeCancel = cancelSessionTask(session, conn, drainQueue = false, replaced = true)
        // 중지가 끝나기 전에는 다른 전송이 끼어들지 않게 함 (늦게 도착한 중지가 새 글까지 끊지 않도록)
        state.sendingMap[sessionId] = true
        val waiter = scope.launch {
            job?.join()
            bridgeCancel?.join()
            if (running.usesHiddenWebBridge()) delay(env.webCancelDelayMs)
        }
        state.pendingSendNow[sessionId] = waiter
        waiter.join()
        if (state.pendingSendNow[sessionId] === waiter) state.pendingSendNow.remove(sessionId)
        if (waiter.isCancelled || repo.sessions.none { it.id == sessionId }) {
            // 기다리는 사이 사용자가 정지: 보내지 않고 대기열 맨 앞에 남김 (전송 중 표시는 정지가 이미 내림)
            if (repo.sessions.any { it.id == sessionId }) prependQueue(sessionId, textRaw, forOrch = !directMain)
            return
        }
        if (state.activeJobs[sessionId] != null) {
            // 멈춘 작업이 스스로 전송 중을 내린 사이 다른 전송이 시작됨: 그 전송은 그대로 두고 이 글은 대기열 맨 앞에서 기다림
            prependQueue(sessionId, textRaw, forOrch = !directMain)
            return
        }
        state.sendingMap[sessionId] = false
        val latest = repo.sessions.find { it.id == sessionId } ?: return
        sendInternal(latest, selectedConn(sessionId, conn), textRaw, afterQueue = false, directMain = directMain)
    }

    /** 세션에 지금 골라 둔 AI. 이어 보내는 글은 앞 전송이 쓰던 AI 가 아니라 이것으로 보냄 */
    private fun selectedConn(sessionId: String, fallback: AiConnection): AiConnection =
        repo.sessions.find { it.id == sessionId }
            ?.let { s -> env.enabledConnections().find { it.id == s.connectionId } } ?: fallback

    /** [job] 이 실제로 쓰고 있는 AI (답변 중에 AI 를 바꿨으면 [fallback] 과 다름) */
    private fun runningConn(sessionId: String, job: Job?, fallback: AiConnection): AiConnection =
        state.runningSends[sessionId]?.takeIf { it.job === job }?.conn ?: fallback

    /** 세션에 메시지 한 개를 보냄. 전송 중이면 대기열에 넣고, 쉬는 중이어도 대기열이 남아 있으면 그 뒤에 서고 맨 앞 글부터 보냄 */
    fun send(session: AgentSession, conn: AiConnection, textRaw: String) = sendInternal(session, conn, textRaw, afterQueue = true)

    /** 빠르게 보내기: 폴더 메인창에서 오케 분배를 타지 않고 메인 세션으로 직접 보냄 */
    fun sendDirect(session: AgentSession, conn: AiConnection, textRaw: String) =
        sendInternal(session, conn, textRaw, afterQueue = true, directMain = true)

    /**
     * [directMain] 이면 오케를 거치지 않음. 대기열의 오케 글은 표시를 함께 저장해 두고 꺼낼 때 false 로 넘김.
     * 직접 보낸 턴의 이어짐은 기본으로 직접 보냄.
     * [afterQueue] 가 false 면 대기열에서 꺼낸 글·바로 보내기·위키 조회 결과처럼 남은 대기열보다 먼저 보낼 글 */
    private fun sendInternal(
        session: AgentSession,
        conn: AiConnection,
        textRaw: String,
        afterQueue: Boolean,
        directMain: Boolean = !afterQueue,
    ) {
        // 첨부 표시용 마커(<<ATT>>…)는 말풍선에만 남기고 AI로 보내는 프롬프트에서는 제외
        val text = stripAttMarker(textRaw)
        if (text.isBlank()) return
        // 오케 v2 분기 (웹·터미널 제외 모든 세션에서 오케 보내기 시).
        // 일반 전송 중이거나 오케 메인이 답을 쓰는 중이거나 앞선 대기열이 있으면 줄 세우고, 나갈 수 있는 글부터 보낸다.
        // 워커만 도는 중에는 기다리지 않는다.
        if (!directMain) {
            env.orchV2()?.let { v2 -> if (conn.supportsOrch() && v2.accepts(session)) {
                if (afterQueue && (state.sendingMap[session.id] == true || state.webQuestionMap[session.id] != null || env.isOrchMainBusy(session.id) || queueOf(session.id).isNotEmpty())) {
                    if (isRepeatedCardAction(session.id, textRaw)) {
                        env.toast("이미 보낸 버튼입니다", false)
                        return
                    }
                    hold(session.id, textRaw, forOrch = true)
                    sendNextInQueue(session.id, conn)
                    return
                }
                v2.submit(session, conn, textRaw)
                return
            } }
        }
        // 응답 중(일반 전송 또는 오케 실행 중)이거나 질문 카드가 떠 있으면 대기열에 보관 (질문은 사용자가 질문 카드에서 답하거나 건너뜀)
        com.mbta.app.util.AppEvents.emit("chat-send") { "session=${session.id.take(8)} len=${text.length} busy=${state.sendingMap[session.id] == true} orchBusy=${env.isOrchBusy(session.id)} folderMain=${session.isFolderMain}" }
        // 카드 버튼 글은 같은 것이 기다리는 중이거나 지금 처리 중이면 한 번 더 넣지 않음 (나중에 저절로 다시 실행되는 것을 막음)
        if (afterQueue && isRepeatedCardAction(session.id, textRaw)) {
            env.toast("이미 보낸 버튼입니다", false)
            return
        }
        if (state.sendingMap[session.id] == true || env.isOrchBusy(session.id) || state.webQuestionMap[session.id] != null) {
            hold(session.id, textRaw, forOrch = false)
            return
        }
        if (afterQueue && queueOf(session.id).isNotEmpty()) {
            // 오류·재시작 등으로 남은 대기열이 있으면 새 글이 앞지르지 않고 뒤에 섬. 맨 앞 글부터 이어서 보냄
            hold(session.id, textRaw, forOrch = false)
            sendNextInQueue(session.id, conn)
            return
        }
        sendGeneral(session, conn, textRaw, text)
    }

    fun queueOf(sessionId: String): List<String> =
        state.queuedPromptsMap[sessionId] ?: repo.sessions.find { it.id == sessionId }?.queuedPrompts.orEmpty()

    private fun queueFlagsOf(sessionId: String, size: Int): List<Boolean> {
        // 앱을 다시 켠 뒤에는 메모리에 없으므로 세션에 저장한 표시를 읽음
        val raw = state.queuedOrchFlags[sessionId]
            ?: repo.sessions.find { it.id == sessionId }?.queuedOrchFlags.orEmpty()
        return when {
            raw.size == size -> raw
            raw.size > size -> raw.take(size)
            else -> raw + List(size - raw.size) { false }
        }
    }

    /** 대기 글과 오케 표시([orchFlags])를 메모리와 세션에 함께 씀. 표시가 모자라면 일반 보내기로 채우고 남으면 버림 */
    fun setQueue(sessionId: String, items: List<String>, orchFlags: List<Boolean> = queueFlagsOf(sessionId, items.size)) {
        val flags = List(items.size) { orchFlags.getOrElse(it) { false } }
        if (items.isEmpty()) {
            state.queuedPromptsMap.remove(sessionId)
            state.queuedOrchFlags.remove(sessionId)
        } else {
            state.queuedPromptsMap[sessionId] = items
            state.queuedOrchFlags[sessionId] = flags
        }
        repo.updateSession(sessionId) {
            if (it.queuedPrompts == items && it.queuedOrchFlags == flags) it else it.copy(queuedPrompts = items, queuedOrchFlags = flags)
        }
    }

    fun removeQueued(sessionId: String, idx: Int) {
        val cur = queueOf(sessionId)
        if (idx !in cur.indices) return
        val flags = queueFlagsOf(sessionId, cur.size)
        setQueue(sessionId, cur.filterIndexed { i, _ -> i != idx }, flags.filterIndexed { i, _ -> i != idx })
    }

    /** 답에 한도가 실려 있으면 그 값, 없으면(웹·브리지·이어받기) 앱이 조회해 둔 연결별 남은 한도가 0% 인지 */
    private fun isQuotaZero(conn: AiConnection, reply: AgentReply): Boolean =
        (reply.quotaPercent ?: env.quotaPercentOf(conn)) == 0

    private fun isRepeatedCardAction(sessionId: String, textRaw: String): Boolean {
        val text = textRaw.trim()
        if (!text.startsWith("[A2UI 액션")) return false
        if (queueOf(sessionId).any { it == text }) return true
        val lastUser = repo.sessions.find { it.id == sessionId }?.messages?.lastOrNull { it.isUserRequest }?.content?.trim()
        return state.sendingMap[sessionId] == true && lastUser == text
    }

    private fun hold(sessionId: String, textRaw: String, forOrch: Boolean = false) {
        val cur = queueOf(sessionId)
        val flags = queueFlagsOf(sessionId, cur.size)
        setQueue(sessionId, cur + textRaw.trim(), flags + forOrch)
    }

    private fun prependQueue(sessionId: String, textRaw: String, forOrch: Boolean = false) {
        val cur = queueOf(sessionId)
        val flags = queueFlagsOf(sessionId, cur.size)
        setQueue(sessionId, listOf(textRaw.trim()) + cur, listOf(forOrch) + flags)
    }

    private fun notify(sessionId: String, n: AnswerNotice) =
        env.notifyEvent(sessionId, n.title, n.body, n.urgent, n.actions)

    /** 새 질문 카드를 반영하고 알림 (같은 카드를 다시 읽으면 알리지 않음) */
    private fun showWebQuestion(sessionId: String, conn: AiConnection, card: String) {
        if (state.webQuestionMap[sessionId] == card) return
        state.webQuestionMap[sessionId] = card
        notify(sessionId, webQuestionNotice(conn.labelIn(env.connectionList()), card))
    }

    /** 보내는 중이 아닐 때 읽은 질문 카드를 반영. 질문이 끝나면 보관한 글을 보냄 */
    fun onWebQuestion(sessionId: String, card: String?) {
        val before = state.webQuestionMap[sessionId]
        if (card == before) return
        if (card != null) {
            val conn = repo.sessions.find { it.id == sessionId }?.let { s -> env.enabledConnections().find { it.id == s.connectionId } }
            if (conn != null) showWebQuestion(sessionId, conn, card) else state.webQuestionMap[sessionId] = card
            return
        }
        state.webQuestionMap.remove(sessionId)
        val session = repo.sessions.find { it.id == sessionId } ?: return
        val conn = env.enabledConnections().find { it.id == session.connectionId } ?: return
        if (queueOf(sessionId).isEmpty() || state.sendingMap[sessionId] == true) return
        sendNextInQueue(sessionId, conn)
    }

    /**
     * 질문 카드에서 보낸 답을 내 말풍선으로 남김. 답은 이미 AI 에게 전했으므로 새로 보내지 않음.
     * 답을 쓰는 중인 말풍선이 있으면 그 앞에 넣어, 이어지는 답이 계속 그 말풍선에 채워지게 함
     */
    fun recordQuestionAnswer(sessionId: String, answer: String) {
        val text = answer.trim()
        if (text.isEmpty()) return
        val sending = state.sendingMap[sessionId] == true
        repo.updateSession(sessionId) { s ->
            val msgs = s.messages
            val open = msgs.lastOrNull()?.let { it.role == MessageRole.ASSISTANT && (sending || InterruptedMessages.isChecking(it)) } == true
            val at = if (open) msgs.lastIndex else msgs.size
            val mine = ChatMessage(id = QUESTION_ANSWER_ID_PREFIX + UUID.randomUUID(), role = MessageRole.USER, content = text)
            s.copy(messages = msgs.take(at) + mine + msgs.drop(at))
        }
    }

    private fun sendGeneral(caller: AgentSession, conn: AiConnection, textRaw: String, text: String) {
        // 부른 쪽이 가진 세션은 예전 값일 수 있음(압축·대화 비우기·대화 주소 갱신 뒤). 요청은 지금 저장된 값으로 만듦
        val session = repo.sessions.find { it.id == caller.id } ?: caller
        // 압축·대화 비우기 뒤 첫 전송: 웹 창·브리지 대화를 이어가지 않고 새로 시작 (첫 답을 받으면 끔)
        val fresh = session.freshConversation
        val project = env.projectFor(session)
        val mentionedConn = if (text.startsWith("@")) {
            env.enabledConnections().firstOrNull { c ->
                text.startsWith("@${c.name} ", ignoreCase = true)
            }
        } else null

        val targetConn = mentionedConn ?: conn
        val baseModel = session.selectedModel.ifBlank { targetConn.model }
        val effectiveConn = if (mentionedConn == null && baseModel.isNotBlank()) {
            // effort가 모델 이름 변형("(High)" 또는 "-high")으로 표현되는 연결은 고른 effort를 모델에 반영
            targetConn.copy(model = modelWithEffort(baseModel, session.selectedEffort, availableModelsFor(targetConn)))
        } else {
            targetConn
        }
        val cleanPrompt = if (mentionedConn != null) {
            text.substring(mentionedConn.name.length + 2).trim()
        } else {
            text
        }
        val isSlashCommand = cleanPrompt.startsWith("/")
        if (mentionedConn == null && !targetConn.usesHiddenWebBridge() &&
            targetConn.kind != ConnectionKind.TERMUX_CLI &&
            targetConn.kind != ConnectionKind.REMOTE_CONTROL &&
            (cleanPrompt.equals("/model", ignoreCase = true) || cleanPrompt.startsWith("/model ", ignoreCase = true))
        ) {
            val reqModel = cleanPrompt.substring(6).trim()
            val curModel = effectiveConn.model.ifBlank { com.mbta.app.model.defaultModelFor(targetConn) }.ifBlank { "(기본)" }
            val candidates = availableModelsFor(targetConn)
            val replyText = if (reqModel.isBlank()) {
                buildString {
                    appendLine("현재 모델: `$curModel`")
                    if (candidates.isNotEmpty()) {
                        appendLine("선택 가능: ${candidates.joinToString(", ")}")
                    }
                    append("변경하려면 `/model 모델명`을 입력하세요 (예: `/model opus`, `/model sonnet`).")
                }
            } else {
                val matched = candidates.firstOrNull { it.equals(reqModel, ignoreCase = true) } ?: reqModel
                repo.update { list ->
                    list.map { s -> if (s.id == session.id) s.copy(selectedModel = matched) else s }
                }
                "✅ 모델이 `$matched`로 변경되었습니다. 다음 메시지부터 이 모델만 사용합니다."
            }
            val uMsg = ChatMessage(id = "msg_${UUID.randomUUID()}", role = MessageRole.USER, content = textRaw)
            val aMsg = ChatMessage(
                id = "msg_${UUID.randomUUID()}",
                role = MessageRole.ASSISTANT,
                content = replyText,
                agentName = targetConn.labelIn(env.connectionList())
            )
            repo.update { list ->
                list.map { s -> if (s.id == session.id) s.copy(messages = s.messages + uMsg + aMsg) else s }
            }
            return
        }
        val effectiveDir = session.worktreePath.ifBlank { project.workDir }
        // 웹에는 내가 쓴 글 그대로 보냄
        val basePrompt = if (!isSlashCommand && !targetConn.usesHiddenWebBridge() && env.projectContextOn() && (effectiveDir.isNotBlank() || project.memoryText.isNotBlank())) {
            if (targetConn.kind == ConnectionKind.TERMUX_CLI && effectiveDir.isNotBlank()) {
                "cd $effectiveDir && $cleanPrompt"
            } else if (targetConn.kind == ConnectionKind.REMOTE_CONTROL) {
                // 인터랙티브 CLI TUI는 이미 작업 폴더(cwd)에서 상주 실행 중이므로 매 턴 경로 헤더 중복 주입을 생략
                cleanPrompt
            } else {
                buildString {
                    append("[프로젝트 컨텍스트]\n")
                    if (effectiveDir.isNotBlank()) append("- 작업 경로: $effectiveDir\n")
                    if (project.memoryText.isNotBlank()) append("- 공용 지침: ${project.memoryText}\n")
                    append("\n").append(cleanPrompt)
                }
            }
        } else {
            cleanPrompt
        }
        val effectivePrompt = if (!isSlashCommand && env.a2uiAutoPromptOn() && !targetConn.usesHiddenWebBridge() && targetConn.kind != ConnectionKind.TERMUX_CLI && targetConn.kind != ConnectionKind.REMOTE_CONTROL) {
            "[A2UI 안내] 폼·카드·비교·차트·설정이 유용할 때는 ```a2ui 코드 블록(v1.0 JSON: Column/Row/Card/Text/Button/TextField/CheckBox/Slider/ChoicePicker/Tabs/Image/Modal/VegaChart/AudioPlayer/Video 지원)으로 네이티브 UI를 제공하라. 다이어그램·흐름도도 Mermaid 대신 A2UI(Card/List/VegaChart 등)로 보여라. 선택지·질문도 <<ASK>> 대신 ```a2ui(Button/ChoicePicker)로 통일하고 <<ASK>>와 중복 쓰지 마라.\n\n$basePrompt"
        } else {
            basePrompt
        }
        val displayAgentName = if (mentionedConn != null) "@${mentionedConn.labelIn(env.connectionList())}" else targetConn.labelIn(env.connectionList())

        val userMsg = ChatMessage(
            id = "msg_${UUID.randomUUID()}",
            role = MessageRole.USER,
            content = textRaw
        )
        // 세션 전달로 화면에만 복사해 둔 이전 대화는 다시 보내지 않음 (전문은 전달 글로 이미 보냄)
        val historyBefore = session.messages.filterNot { it.id.startsWith(com.mbta.app.model.IMPORTED_ID_PREFIX) }
        val isWeb = targetConn.usesHiddenWebBridge()
        val isBridgeKind = !isWeb && (effectiveConn.kind == ConnectionKind.REMOTE_CONTROL || effectiveConn.kind == ConnectionKind.TERMUX_CLI)
        // 웹·CLI 는 기다리는 동안 보여줄 자리를 먼저 만들고, API 는 답이 온 뒤에 추가
        var placeholderId = if (isWeb || isBridgeKind) "msg_${UUID.randomUUID()}" else ""
        // 로컬 브릿지로 가는 전송마다 식별자를 만들어 세션에 남김. 브릿지가 같은 값은 한 번만 실행하고, 앱을 다시 켜도 이 값으로 같은 작업에 다시 붙음
        val requestId = if (!isWeb && effectiveConn.kind == ConnectionKind.REMOTE_CONTROL) "req_${UUID.randomUUID()}" else ""
        val waiting = if (placeholderId.isBlank()) null else ChatMessage(
            id = placeholderId,
            role = MessageRole.ASSISTANT,
            content = if (isWeb) "응답 대기 중..." else "⏳ 작업 중...",
            agentName = displayAgentName
        )
        repo.update { list ->
            list.map {
                if (it.id == session.id) it.copy(
                    // 앞 답을 이어받는 중(⏳)인 자리는 다음 글로 넘어가면 다시 읽히지 않으므로(요청 ID 를 새 글이 덮음) 여기서 끝맺음
                    messages = it.messages.map { m -> if (InterruptedMessages.isChecking(m)) m.copy(content = UNSETTLED_REPLY_NOTE, isError = true) else m } +
                        listOfNotNull(userMsg, waiting),
                    pendingRequestId = requestId
                ) else it
            }
        }
        state.sendingMap[session.id] = true

        fun updatePlaceholder(transform: (String) -> String) {
            repo.updateUnsaved { list ->
                list.map { s ->
                    if (s.id == session.id) {
                        s.copy(messages = s.messages.map { m -> if (m.id == placeholderId) m.copy(content = transform(m.content)) else m })
                    } else s
                }
            }
        }

        // 끼워넣기 전까지 받은 답. 웹이 새 글을 대화에 올리기 전에는 같은 글이 앞에 붙어 오므로 떼어 냄
        var lastPartial = ""
        var splitText = ""
        fun afterSplit(text: String) =
            if (splitText.isNotEmpty() && text.startsWith(splitText)) text.removePrefix(splitText).trimStart() else text

        fun split(textRaw: String) {
            val oldId = placeholderId
            val nextId = "msg_${UUID.randomUUID()}"
            val answered = lastPartial.isNotBlank()
            splitText = lastPartial
            repo.update { list ->
                list.map { s ->
                    if (s.id != session.id) s else s.copy(
                        messages = s.messages.mapNotNull { m ->
                            if (m.id != oldId) m else if (answered) m else null
                        } + ChatMessage(id = "msg_${UUID.randomUUID()}", role = MessageRole.USER, content = textRaw) +
                            ChatMessage(id = nextId, role = MessageRole.ASSISTANT, content = "응답 대기 중...", agentName = displayAgentName)
                    )
                }
            }
            placeholderId = nextId
        }

        val request = AgentRequest(
            connection = if (isWeb) targetConn else effectiveConn,
            prompt = effectivePrompt,
            webKey = webSessionKey(targetConn.id, session.id),
            conversationUrl = session.webConversationUrl,
            webModel = session.selectedModel,
            webEffort = session.selectedEffort,
            history = historyBefore,
            sessionId = session.id,
            cwd = effectiveDir,
            cliSessionId = session.cliSessionId,
            effort = session.selectedEffort,
            skipPermissions = session.skipPermissions,
            requestId = requestId,
            newConversation = fresh
        )

        val listener = object : AgentListener {
            @Volatile var replyArrived = false

            override fun onPartial(text: String) {
                val shown = afterSplit(text)
                lastPartial = text
                if (shown.isNotEmpty()) updatePlaceholder { shown }
            }

            override fun onQuestion(json: String?) {
                if (json == null) state.webQuestionMap.remove(session.id) else showWebQuestion(session.id, targetConn, json)
            }

            override fun onNotice(message: String, long: Boolean) = env.toast(message, long)

            override fun onProgress(lines: List<String>) {
                if (replyArrived) return
                if (lines.isNotEmpty()) updatePlaceholder { com.mbta.app.model.progressContent(lines) }
            }
        }

        fun notifyAnswered(content: String) {
            // 웹 질문 카드가 떠 있으면 카드가 뜰 때 질문 알림을 이미 보냄
            if (state.webQuestionMap[session.id] != null) return
            notify(session.id, answerNotice(targetConn.labelIn(env.connectionList()), content))
        }

        /** 답의 위키 기록 줄을 처리하고, 답 전체가 `[[WIKI: 검색어]]` 면 찾아서 결과를 다음 글로 보냄. 조회를 시작했으면 true */
        fun handleWiki(answer: String): Boolean {
            if (!env.wikiOn() || targetConn.kind == ConnectionKind.TERMUX_CLI) return false
            val records = WikiLookup.records(answer)
            if (records.isNotEmpty()) scope.launch {
                val results = records.map { suspendRunCatching { env.wikiRecord(it) }.getOrDefault("위키 기록 실패") }
                env.toast("위키: " + results.joinToString(" · "), false)
            }
            val query = WikiLookup.query(answer) ?: return false
            // 방금 보낸 글이 조회 결과였다면 이번 턴에는 이미 조회한 것이므로 되풀이하지 않음
            val lastUser = repo.sessions.find { it.id == session.id }?.messages?.lastOrNull { it.isUserRequest }?.content.orEmpty()
            if (WikiLookup.isResult(lastUser)) return false
            scope.launch {
                val found = suspendRunCatching { env.wikiSearch(query) }.getOrDefault("")
                // 조회 결과는 이번 턴의 이어짐이므로 대기열보다 먼저
                repo.sessions.find { it.id == session.id }?.let { sendInternal(it, selectedConn(it.id, conn), WikiLookup.followUp(query, found), afterQueue = false) }
            }
            return true
        }

        fun sendNextQueued() {
            // 질문이 떠 있으면 보관한 순서 그대로 두고 질문이 끝난 뒤에 보냄
            if (state.webQuestionMap[session.id] != null) return
            sendNextInQueue(session.id, conn)
        }

        /** 답을 받는 사이 세션의 AI 를 바꿨는지. 바꿨으면 옛 AI 의 대화 주소·ID 를 저장하지 않고 다시 읽기도 하지 않음 */
        fun aiChanged() = repo.sessions.find { it.id == session.id }?.let { it.connectionId != session.connectionId } == true

        fun finishWeb(reply: AgentReply) {
            val answer = afterSplit(reply.text)
            // 남은 한도 0% 에서 빈 답이 오면 한도 초과 안내(오류)로 표시
            val changed = aiChanged()
            val error = reply.error ?: when {
                answer.isNotBlank() -> null
                isQuotaZero(targetConn, reply) -> LIMIT_ZERO_NOTICE
                changed -> NO_REPLY_NOTICE
                else -> null
            }
            // 답을 못 받은 것(빈 답)은 완료가 아님: 오류 없이 비어 오면 '답 이어받는 중'으로 두고 다시 읽음
            val emptyAnswer = error == null && answer.isBlank()
            val deferError = !changed && (emptyAnswer || (error != null && classifyFailure(error) == FailureKind.AUTO_RETRY &&
                (!env.isAppForeground() || env.currentActiveSessionId() != session.id)))
            val content = reply.withWarnings(error ?: answer.ifBlank { "(응답 없음)" })
            repo.update { list ->
                list.map { s ->
                    if (s.id == session.id) {
                        s.copy(
                            webConversationUrl = if (s.connectionId == session.connectionId) reply.conversationUrl ?: s.webConversationUrl else s.webConversationUrl,
                            messages = if (s.messages.none { it.id == placeholderId }) {
                                // 답 칸이 사라졌어도(복구·병합 등) 받은 답을 버리지 않고 대화 끝에 붙임
                                s.messages + ChatMessage(
                                    id = placeholderId, role = MessageRole.ASSISTANT, agentName = displayAgentName,
                                    content = if (deferError) InterruptedMessages.CHECKING else content,
                                    isError = error != null && !deferError,
                                    inputTokens = reply.inputTokens, outputTokens = reply.outputTokens, elapsedMs = reply.elapsedMs
                                )
                            } else s.messages.map { m ->
                                if (m.id != placeholderId) m
                                else if (deferError) m.copy(content = InterruptedMessages.CHECKING, isError = false)
                                else if (error != null) m.copy(content = content, isError = true, timestamp = System.currentTimeMillis())
                                else m.copy(content = content, inputTokens = reply.inputTokens, outputTokens = reply.outputTokens, elapsedMs = reply.elapsedMs, timestamp = System.currentTimeMillis())
                            }
                        )
                    } else s
                }
            }
            state.sendingMap[session.id] = false
            if (emptyAnswer) return
            if (error != null) {
                // 오류여도 대기열은 이어 보냄(API·CLI 와 같게). 다만 미룬 오류(답 이어받는 중)는 그 답을 다시 읽을 때까지 기다림:
                // 다음 글을 보내면 이어받는 자리가 마지막 글이 아니게 되어 다시 읽히지 않음
                if (!deferError) {
                    notify(session.id, errorNotice(targetConn.labelIn(env.connectionList()), error))
                    sendNextQueued()
                }
                return
            }
            env.recordReplyUsage(targetConn, reply)
            if (!env.isSessionInView(session.id)) state.unreadDoneSessions[session.id] = true
            if (handleWiki(answer)) return
            if (!isSlashCommand) env.wikiAutoSave(text, answer)
            maybeAutoAssignRole(session.id, targetConn, text)
            notifyAnswered(answer)
            // 응답이 끝나면 대기 큐의 다음 메시지를 바로 보냄. 글 모양으로 질문을 추측해 보류하지 않음
            // (웹에 질문 카드가 실제로 떠 있으면 send 가 대기열에 다시 보관함)
            sendNextQueued()
        }

        fun finishDirect(reply: AgentReply) {
            val rereadable = targetConn.kind == ConnectionKind.REMOTE_CONTROL && !aiChanged()
            // 답을 못 받은 것(빈 답)은 완료가 아님: 다시 읽을 수 있으면 '답 이어받는 중', 아니면 오류로 표시
            val emptyReply = reply.error == null && reply.text.isBlank()
            val limitZero = emptyReply && isQuotaZero(targetConn, reply)
            // /compact 같은 슬래시 명령은 글 없이 끝나도 완료로 봄
            val slashDone = emptyReply && !limitZero && isSlashCommand
            val error = reply.error ?: when {
                limitZero -> LIMIT_ZERO_NOTICE
                slashDone -> null
                emptyReply && !rereadable -> NO_REPLY_NOTICE
                else -> null
            }
            val deferError = (emptyReply && rereadable && !limitZero && !slashDone) || (error != null && rereadable && classifyFailure(error) == FailureKind.AUTO_RETRY &&
                (!env.isAppForeground() || env.currentActiveSessionId() != session.id))
            val mismatch = if (modelMismatch(effectiveConn.model, reply.servedModel)) {
                "\n\n⚠️ 모델 불일치: 선택 ${effectiveConn.model} → 실제 ${reply.servedModel}"
            } else ""
            val assistantMsg = ChatMessage(
                id = placeholderId.ifBlank { "msg_${UUID.randomUUID()}" },
                role = MessageRole.ASSISTANT,
                content = if (deferError) InterruptedMessages.CHECKING else (error ?: (reply.text.ifBlank { if (slashDone) "✅ 완료" else "(응답 없음)" } + mismatch)),
                inputTokens = reply.inputTokens,
                outputTokens = reply.outputTokens,
                elapsedMs = reply.elapsedMs,
                agentName = displayAgentName,
                isError = error != null && !deferError
            )
            repo.update { list ->
                list.map {
                    if (it.id == session.id) {
                        val updated = if (placeholderId.isNotBlank() && it.messages.any { m -> m.id == placeholderId }) {
                            it.messages.map { m -> if (m.id == placeholderId) assistantMsg else m }
                        } else {
                            it.messages + assistantMsg
                        }
                        it.copy(
                            messages = updated,
                            pendingRequestId = if (deferError) it.pendingRequestId else "",
                            cliSessionId = if (it.connectionId == session.connectionId) reply.cliSessionId.ifBlank { it.cliSessionId } else it.cliSessionId
                        )
                    } else it
                }
            }
            env.recordReplyUsage(targetConn, reply)
            state.sendingMap[session.id] = false
            if (!env.isSessionInView(session.id) && !deferError) state.unreadDoneSessions[session.id] = true
            if (deferError) {
                // 다시 읽을 답을 기다림: 완료 표시·알림 없음
            } else if (error == null) {
                if (handleWiki(reply.text)) return
                maybeAutoAssignRole(session.id, targetConn, text)
                notifyAnswered(assistantMsg.content)
            } else if (!deferError) {
                notify(session.id, errorNotice(targetConn.labelIn(env.connectionList()), error))
            }
            // 미룬 오류는 요청 ID 로 다시 붙어 답을 받을 수 있으므로 대기열을 보내지 않음 (보내면 새 요청 ID 가 덮어 되받지 못함).
            // 다시 붙어 답을 받으면(reattach) 그때 대기열을 이어 보냄
            if (!deferError) sendNextQueued()
        }

        val liveRun = if (isWeb) LiveWebRun(request.webKey, request.connection.kind, ::split) else null
        if (liveRun != null) state.liveWebRuns[session.id] = liveRun else state.liveWebRuns.remove(session.id)
        state.activeJobs[session.id] = scope.launch {
            // 취소는 그대로 넘기고, 그 밖의 예외는 오류 답으로 바꿔 아래 마무리(전송 중 해제·오류 표시·저장)를 그대로 탐
            val reply = try {
                // API·웹 AI 에서 /<스킬명> 으로 호출하면 통합 스킬(SKILL.md) 본문을 자동 확장해 모든 AI 가 동일하게 사용
                val expandedPrompt = if (!isBridgeKind && isSlashCommand) {
                    val trimmed = effectivePrompt.trim()
                    val firstSpace = trimmed.indexOfFirst { it.isWhitespace() }
                    val skillName = (if (firstSpace < 0) trimmed else trimmed.substring(0, firstSpace)).removePrefix("/")
                    val rest = if (firstSpace < 0) "" else trimmed.substring(firstSpace).trim()
                    val skillBody = if (skillName.isNotBlank()) suspendRunCatching { env.fetchSkillContent(skillName) }.getOrDefault("").trim() else ""
                    if (skillBody.isNotBlank()) {
                        if (rest.isNotBlank()) "[스킬: $skillName]\n$skillBody\n\n$rest" else "[스킬: $skillName]\n$skillBody"
                    } else effectivePrompt
                } else effectivePrompt
                val isUnexpandedSlash = isSlashCommand && expandedPrompt == effectivePrompt
                // CLI(claude·agy)는 ~/.claude/CLAUDE.md · ~/.gemini/GEMINI.md 를 직접 읽으므로 중복 주입하지 않음.
                // API 3종은 systemPrompt 필드로, 웹 AI는 세션 첫 일반 턴에 1회 [전역 지침]으로 주입.
                val globalRules = if (!isBridgeKind && !isUnexpandedSlash) {
                    suspendRunCatching { env.fetchGlobalRules() }.getOrDefault("").trim()
                } else ""
                // 첫 턴 = 아직 제대로 받은 답이 없는 대화. 넣었다는 기록은 실제로 보내 답을 받은 뒤에 남김
                // (질문 카드로 보류됐거나 첫 전송이 오류면 다음 전송에 다시 넣음). 압축·비우기 뒤 새 대화면 다시 넣음
                val webGlobalPrefix = if (isWeb && globalRules.isNotBlank() &&
                    (fresh || (historyBefore.none { it.role == MessageRole.ASSISTANT && !it.isError } && session.id !in state.globalRulesSent))
                ) "[전역 지침]\n$globalRules\n\n" else ""
                val apiSystemPrompt = if (!isWeb && !isBridgeKind && globalRules.isNotBlank()) globalRules else ""
                // 웹·API 세션 첫 턴에는 작업 폴더의 프로젝트 규칙(CLAUDE.md/GEMINI.md 등)을 자동 주입
                val projectRulesPrefix = if (!isUnexpandedSlash && (historyBefore.isEmpty() || (fresh && isWeb)) && !isBridgeKind && effectiveDir.isNotBlank() && env.projectContextOn()) {
                    val rules = suspendRunCatching { env.fetchProjectRules(effectiveDir) }.getOrDefault("")
                    if (rules.isNotBlank()) "[프로젝트 규칙]\n$rules\n\n" else ""
                } else ""
                // 다른 AI 로 바꾼 뒤 첫 전송: 새 AI 가 앞 대화를 모르므로 원문을 붙임 (@멘션·슬래시 명령은 제외)
                val carryPrefix = if (session.carryTranscript && mentionedConn == null && !isSlashCommand) HandoffText.carryBlock(historyBefore)
                    // 압축 뒤 새 대화: 웹·브리지는 history 를 읽지 않으므로 압축 요약과 그 뒤 글을 붙임 (셸 명령인 Termux 는 제외)
                    else if (fresh && (isWeb || effectiveConn.kind == ConnectionKind.REMOTE_CONTROL) && mentionedConn == null && !isSlashCommand) ContextCompaction.carryBlock(historyBefore)
                    else ""
                // 위키 표식 안내: 셸 명령(TERMUX_CLI)·슬래시 명령·MCP 도구가 붙는 Claude Code 는 빼고,
                // 대화가 이어지는 웹·브리지 세션은 한 번, 매번 대화를 다시 보내는 API 는 매번
                val wikiHint = if (!env.wikiOn() || isWeb || isUnexpandedSlash || targetConn.kind == ConnectionKind.TERMUX_CLI ||
                    (!isWeb && WikiLookup.hasNativeTools(effectiveConn))) ""
                else if ((isWeb || isBridgeKind) && !fresh && session.id in state.wikiHinted) ""
                else "${WikiLookup.HINT}\n\n"
                val finalPrompt = wikiHint + webGlobalPrefix + projectRulesPrefix + carryPrefix + expandedPrompt
                val finalRequest = request.copy(
                    prompt = finalPrompt,
                    systemPrompt = apiSystemPrompt.ifBlank { request.systemPrompt }
                )
                val fullSentRaw = if (finalRequest.systemPrompt.isNotBlank()) {
                    "[System]\n${finalRequest.systemPrompt}\n\n[Prompt]\n$finalPrompt"
                } else {
                    finalPrompt
                }
                repo.updateUnsaved { list ->
                    list.map { s ->
                        if (s.id != session.id) s
                        else s.copy(messages = s.messages.map { m -> if (m.id == userMsg.id) m.copy(rawPrompt = fullSentRaw) else m })
                    }
                }
                gateway.ask(finalRequest, listener).also { r ->
                    if (r.error == null && !r.heldForQuestion) {
                        // 실제로 보내 답을 받은 뒤에만 '넣었음'으로 기록
                        if (webGlobalPrefix.isNotEmpty()) state.globalRulesSent.add(session.id)
                        if (wikiHint.isNotEmpty() && (isWeb || isBridgeKind)) state.wikiHinted.add(session.id)
                        if (session.carryTranscript || fresh) {
                            repo.updateSession(session.id) {
                                if (it.connectionId != session.connectionId) it else it.copy(
                                    carryTranscript = if (session.carryTranscript) false else it.carryTranscript,
                                    freshConversation = if (fresh) false else it.freshConversation
                                )
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AgentReply(text = "", error = internalErrorText(e))
            }
            listener.replyArrived = true
            if (liveRun != null) state.liveWebRuns.remove(session.id, liveRun)
            if (reply.heldForQuestion) {
                // 보내지 않았으므로 방금 넣은 말풍선을 빼고 글은 대기열 맨 앞에 둠
                val added = setOf(userMsg.id, placeholderId)
                repo.update { list -> list.map { s -> if (s.id != session.id) s else s.copy(messages = s.messages.filterNot { it.id in added }) } }
                prependQueue(session.id, textRaw, forOrch = false)
                state.sendingMap[session.id] = false
                state.activeJobs.remove(session.id)
                return@launch
            }
            state.activeJobs.remove(session.id)
            try {
                val fixed = if (reply.error == null) limitNoticeOf(reply.text)?.let { reply.copy(error = it) } ?: reply else reply
                if (isWeb) finishWeb(fixed) else finishDirect(fixed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 마무리 중 예외: 전송 중 표시만큼은 풀고 자리 말풍선에 오류를 남김
                state.sendingMap[session.id] = false
                repo.updateSession(session.id) { s ->
                    s.copy(messages = s.messages.map { m -> if (m.id == placeholderId) m.copy(content = "⚠️ " + internalErrorText(e), isError = true) else m })
                }
            }
        }
        state.activeJobs[session.id]?.let { state.runningSends[session.id] = RunningSend(it, targetConn, session.connectionId) }
    }

    /**
     * 앱을 다시 켠 뒤, 브릿지에서 아직 돌고 있거나 이미 끝난 작업(session.pendingRequestId)에 다시 붙어 답을 받음.
     * 새로 보내지 않으므로(브릿지에 같은 request_id 로 조회만 함) 같은 글이 두 번 실행되지 않음
     */
    fun reattach(session: AgentSession, conn: AiConnection) {
        val requestId = session.pendingRequestId
        if (requestId.isBlank() || conn.kind != ConnectionKind.REMOTE_CONTROL) return
        if (state.sendingMap[session.id] == true) return
        val lastUser = session.messages.indexOfLast { it.role == MessageRole.USER }
        if (lastUser < 0) {
            repo.updateSession(session.id) { it.copy(pendingRequestId = "") }
            return
        }
        val displayName = conn.labelIn(env.connectionList())
        val existing = session.messages.drop(lastUser + 1).firstOrNull { it.role == MessageRole.ASSISTANT }
        val placeholderId = existing?.id ?: "msg_${UUID.randomUUID()}"
        val waitingText = "⏳ 작업 중..."
        repo.update { list ->
            list.map { s ->
                if (s.id != session.id) s else s.copy(
                    messages = if (existing == null) {
                        s.messages + ChatMessage(id = placeholderId, role = MessageRole.ASSISTANT, content = waitingText, agentName = displayName)
                    } else {
                        // 다시 받는 중인 글은 끝난 답이 아니므로 토큰 수를 지움
                        s.messages.map { m -> if (m.id == placeholderId) m.copy(content = waitingText, isError = false, inputTokens = 0L, outputTokens = 0L, elapsedMs = 0L) else m }
                    }
                )
            }
        }
        state.sendingMap[session.id] = true
        val listener = object : AgentListener {
            @Volatile var replyArrived = false
            override fun onProgress(lines: List<String>) {
                if (replyArrived || lines.isEmpty()) return
                repo.updateSessionUnsaved(session.id) { s ->
                    s.copy(messages = s.messages.map { m ->
                        if (m.id == placeholderId) m.copy(content = com.mbta.app.model.progressContent(lines)) else m
                    })
                }
            }
        }
        val request = AgentRequest(
            connection = conn,
            prompt = "",
            webKey = "",
            startedAtMs = session.messages[lastUser].timestamp,
            history = session.messages.take(lastUser).filterNot { it.id.startsWith(com.mbta.app.model.IMPORTED_ID_PREFIX) },
            sessionId = session.id,
            cliSessionId = session.cliSessionId,
            requestId = requestId,
            reattach = true
        )
        state.activeJobs[session.id] = scope.launch {
            val reply = gateway.ask(request, listener)
            listener.replyArrived = true
            state.activeJobs.remove(session.id)
            val error = reply.error
            // 브릿지에 닿지 못한 일시 실패만 답이 브릿지에 남아 있을 수 있으므로 요청 ID 를 남겨 다시 붙을 수 있게 함
            // (job not found·시간 초과·브릿지/CLI 실행 오류는 종료 처리해 CHECKING 영구 고착 방지)
            val changed = repo.sessions.find { it.id == session.id }?.let { it.connectionId != session.connectionId } == true
            val retryable = !changed && error != null && isTransientReattachError(error)
            if (retryable) {
                repo.update { list ->
                    list.map { s ->
                        if (s.id != session.id) s else s.copy(
                            messages = s.messages.map { m ->
                                if (m.id == placeholderId) m.copy(content = InterruptedMessages.CHECKING, isError = false) else m
                            }
                        )
                    }
                }
                state.sendingMap[session.id] = false
                // 기다리던 글이 있으면 멈춰 있지 않게 이어서 보냄 (앞 작업이 아직 돌면 브릿지 busy 대기로 순서가 지켜짐)
                sendNextInQueue(session.id, conn)
                return@launch
            }
            val blank = error == null && reply.text.isBlank()
            val zero = blank && isQuotaZero(conn, reply)
            // /compact 같은 슬래시 명령은 글 없이 끝나도 완료로 봄
            val slashDone = blank && !zero && session.messages.lastOrNull { it.isUserRequest }?.content.orEmpty().trimStart().startsWith("/")
            val limitNotice = if (error == null && !blank) limitNoticeOf(reply.text) else null
            val emptyReply = blank && !slashDone
            val shown = when {
                slashDone -> "✅ 완료"
                emptyReply -> emptyReplyNotice(zero)
                limitNotice != null -> limitNotice
                error == null -> reply.text
                // 브릿지가 작업을 잃은 경우(브릿지 재시작·만료 등)에는 다시 보내도록 안내
                error.contains("job not found", ignoreCase = true) -> NO_REPLY_NOTICE
                // 브릿지·CLI 실행 오류나 시간 초과는 실제 오류를 표시하고 이어받기 종료
                else -> if (error.startsWith("⚠️") || error.startsWith("❌")) error else "⚠️ $error"
            }
            // 압축·비우기 뒤 첫 글의 답이면 새 대화가 시작된 것. 압축보다 먼저 보낸 글의 답이면 다음 전송이 여전히 새 대화여야 함
            val startedFresh = error == null && !blank && limitNotice == null && session.messages.none {
                it.id.startsWith(ContextCompaction.COMPACT_ID_PREFIX) && it.timestamp > session.messages[lastUser].timestamp
            }
            repo.update { list ->
                list.map { s ->
                    if (s.id != session.id) s else s.copy(
                        pendingRequestId = "",
                        freshConversation = s.freshConversation && !(startedFresh && s.connectionId == session.connectionId),
                        cliSessionId = if (s.connectionId == session.connectionId) reply.cliSessionId.ifBlank { s.cliSessionId } else s.cliSessionId,
                        messages = s.messages.map { m ->
                            if (m.id != placeholderId) m
                            else m.copy(content = shown, isError = error != null || emptyReply || limitNotice != null, inputTokens = reply.inputTokens, outputTokens = reply.outputTokens, elapsedMs = reply.elapsedMs, timestamp = System.currentTimeMillis())
                        }
                    )
                }
            }
            state.sendingMap[session.id] = false
            if (error == null && !emptyReply && limitNotice == null) {
                env.recordReplyUsage(conn, reply)
                if (!env.isSessionInView(session.id)) state.unreadDoneSessions[session.id] = true
                notify(session.id, answerNotice(displayName, shown))
            } else {
                notify(session.id, errorNotice(displayName, shown))
            }
            sendNextInQueue(session.id, conn)
        }
        state.activeJobs[session.id]?.let { state.runningSends[session.id] = RunningSend(it, conn, session.connectionId) }
    }

    /**
     * 대기열에서 지금 나갈 수 있는 첫 글 하나를 보냄. 나갈 글이 없으면 그대로 두고, 막고 있는 일이 끝날 때 다시 불림.
     * 오케 글은 메인이 쉬면 나가고(워커는 기다리지 않음), 일반 글은 오케 전체가 끝나야 나감
     */
    fun sendNextInQueue(sessionId: String, conn: AiConnection) {
        if (state.sendingMap[sessionId] == true || state.webQuestionMap[sessionId] != null) return
        val q = queueOf(sessionId)
        if (q.isEmpty()) return
        val latest = repo.sessions.find { it.id == sessionId } ?: return
        val flags = queueFlagsOf(sessionId, q.size)
        val canOrch = selectedConn(sessionId, conn).supportsOrch()
        val orchReady = !env.isOrchMainBusy(sessionId)
        val directReady = !env.isOrchBusy(sessionId)
        // 오케를 쓰지 못하는 AI 로 바꿨으면 오케 글도 일반 글로 나가므로 일반 글의 조건을 봄
        val idx = flags.indexOfFirst { forOrch -> if (forOrch && canOrch) orchReady else directReady }
        val next = q.getOrNull(idx) ?: return
        setQueue(sessionId, q.filterIndexed { i, _ -> i != idx }, flags.filterIndexed { i, _ -> i != idx })
        sendInternal(latest, selectedConn(sessionId, conn), next, afterQueue = false, directMain = !flags[idx])
    }

    /**
     * 앱을 다시 켠 뒤 저장해 둔 대기열을 이어 보냄 (화면이 대기열을 되살린 뒤 한 번 부름).
     * 전송 중·질문 카드가 떠 있는 세션, 브리지 작업에 다시 붙을 세션(되받기가 끝나면 이어 보냄), 답을 이어받는 중인 세션은 건너뜀
     */
    fun drainRestoredQueues() {
        repo.sessions.map { it.id }.forEach { sendQueuedIfSettled(it) }
    }

    /**
     * '답 이어받는 중' 이 끝나거나 오케 v2 상태가 바뀐 뒤 부름. 그때까지 기다린 대기열을 이어 보냄.
     * 아직 전송 중이거나 답을 기다리는 세션은 그대로 둠. 오케 때문에 기다릴지는 [sendNextInQueue] 가 글마다 정함
     */
    fun sendQueuedIfSettled(sessionId: String) {
        val s = repo.sessions.find { it.id == sessionId } ?: return
        if (queueOf(s.id).isEmpty() || state.sendingMap[s.id] == true || state.activeJobs.containsKey(s.id) || state.webQuestionMap[s.id] != null) return
        if (s.pendingRequestId.isNotBlank() || s.messages.lastOrNull()?.let { InterruptedMessages.isChecking(it) } == true) return
        val conn = env.enabledConnections().find { it.id == s.connectionId } ?: return
        sendNextInQueue(s.id, conn)
    }

    /** 실행 중인 전송·서브를 멈추고 중단 문구를 남김 (오케스트레이션 취소에도 씀) */
    fun cancelSessionTask(session: AgentSession, conn: AiConnection, drainQueue: Boolean = true, replaced: Boolean = false): Job? {
        val notice = if (replaced) InterruptedMessages.REPLACED else InterruptedMessages.CANCELLED
        // '바로 보내기'가 앞 작업이 멈추길 기다리는 중이면 그 기다림을 멈춤 (그 글은 대기열 맨 앞에 남음)
        val waitingSendNow = if (replaced) null else state.pendingSendNow.remove(session.id)
        waitingSendNow?.cancel()
        state.liveWebRuns.remove(session.id)
        var bridgeCancel: Job? = null
        val cancelledJob = state.activeJobs.remove(session.id)
        val running = runningConn(session.id, cancelledJob, conn)
        // CLI 정지는 작업을 취소하기 전에 보냄: 작업이 먼저 끝나면 CLI 에는 멈출 턴이 없는 것으로 보여 Ctrl+C 가 가지 않고 CLI 가 계속 돎
        if (running.kind == ConnectionKind.REMOTE_CONTROL || running.kind == ConnectionKind.TERMUX_CLI) {
            bridgeCancel = scope.launch(start = CoroutineStart.UNDISPATCHED) { env.cancelBridgeSession(session.id) }
        }
        cancelledJob?.cancel()
        state.sendingMap[session.id] = false
        if (running.usesHiddenWebBridge()) {
            val cancelKey = webSessionKey(running.id, session.id)
            env.cancelWebRequest(cancelKey)
        }
        repo.update { list ->
            list.map { s ->
                if (s.id == session.id) {
                    val closed = InterruptedMessages.interrupt(s, notice, if (replaced) "새 메시지로 대체되어 중단됨" else "메인 작업 취소로 중단됨").copy(pendingRequestId = "")
                    if (closed.messages != s.messages) {
                        closed
                    } else {
                        // 진행 문구가 없으면(답이 일부 표시된 상태) 취소 안내를 따로 남김
                        closed.copy(messages = closed.messages + ChatMessage(id = "msg_${UUID.randomUUID()}", role = MessageRole.SYSTEM, content = notice))
                    }
                } else s
            }
        }
        // 바로 보내기를 기다리던 중의 정지는 그 글도 보내지 않으라는 뜻이므로 대기열도 보내지 않음
        if (drainQueue && waitingSendNow == null) {
            // 취소된 작업이 실제로 끝난 뒤 대기열 다음 항목 전송 (웹은 중지 클릭 직후 입력이 섞이지 않도록 잠시 대기)
            scope.launch {
                cancelledJob?.join()
                // CLI 중지(Ctrl+C·프로세스 종료)가 끝나기 전에 보내면 늦게 온 중지가 새 턴을 끊음
                bridgeCancel?.join()
                if (running.usesHiddenWebBridge()) delay(env.webCancelDelayMs)
                sendNextInQueue(session.id, conn)
            }
        }
        return bridgeCancel
    }

    /**
     * 세션의 AI 를 [next] 로 바꾼 뒤 부름. 진행 중이던 웹 요청은 취소하고(옛 AI 의 답은 버림) 대기열은 새 AI 로 이어 보냄.
     * 웹이 아닌 전송은 그대로 둠
     */
    fun cancelWebRunForAiChange(sessionId: String, next: AiConnection) {
        if (state.sendingMap[sessionId] != true) return
        val session = repo.sessions.find { it.id == sessionId } ?: return
        val job = state.activeJobs[sessionId] ?: return
        val running = state.runningSends[sessionId]?.takeIf { it.job === job }?.conn ?: return
        if (running.id == next.id || !running.usesHiddenWebBridge()) return
        cancelSessionTask(session, running)
    }

    /** 대기열의 idx 번째 항목을 지금 바로 보냄. 실행 중이던 작업은 '취소됨'이 아니라 '대체됨'으로 남김 */
    fun sendQueuedNow(session: AgentSession, conn: AiConnection, idx: Int) {
        val cur = queueOf(session.id)
        val msg = cur.getOrNull(idx) ?: return
        val flags = queueFlagsOf(session.id, cur.size)
        val forOrch = flags.getOrNull(idx) == true
        setQueue(session.id, cur.filterIndexed { i, _ -> i != idx }, flags.filterIndexed { i, _ -> i != idx })
        if (state.sendingMap[session.id] != true) {
            sendInternal(repo.sessions.find { it.id == session.id } ?: session, selectedConn(session.id, conn), msg, afterQueue = false, directMain = !forOrch)
            return
        }
        val lock = state.sendNowLocks.getOrPut(session.id) { Mutex() }
        // 바로 보낼 항목을 이어서 보내므로 대기열 자동 처리는 하지 않음
        scope.launch { lock.withLock { replaceAndSend(session.id, conn, msg, directMain = !forOrch) } }
    }

    /** 아직 기본 이름("세션 10")인 세션에, 이미 있는 대화의 제목을 붙임 (앱을 켰을 때. AI 를 부르지 않음) */
    fun nameUntitledSessions() {
        if (!env.autoInferRoleOnReply()) return
        repo.sessions.filter { SessionNaming.isDefault(it.title) && !it.isFolderMain && it.messages.any { m -> m.role == MessageRole.ASSISTANT } }.forEach { s ->
            val conn = env.connectionList().find { it.id == s.connectionId } ?: return@forEach
            scope.launch { assignOwnTitle(s, conn) }
        }
    }

    /** AI 가 이 대화에 스스로 붙인 제목으로 역할과 이름을 정함. 제목이 없으면 false */
    private suspend fun assignOwnTitle(session: AgentSession, conn: AiConnection): Boolean {
        val pinned = session.role.takeIf { session.rolePinnedByUser }.orEmpty()
        val topic = pinned.ifBlank { SessionNaming.clean(suspendRunCatching { env.conversationTitle(session, conn) }.getOrNull()) }
        if (topic.isBlank()) return false
        repo.updateSession(session.id) { SessionNaming.named(it, topic, final = true) }
        return true
    }

    /** 일반 세션 대화가 끝나면 그 세션이 맡은 일을 정해 역할과 이름으로 씀 (예: "세션 10" → "주식 앱 실행 오류") */
    private fun maybeAutoAssignRole(sessionId: String, conn: AiConnection, userPrompt: String) {
        if (!env.autoInferRoleOnReply()) return
        val cur = repo.sessions.find { it.id == sessionId } ?: return
        if (!SessionNaming.needsName(cur)) return
        val requests = roleRequests(cur.messages).ifEmpty { listOf(userPrompt) }
        val fallback = SessionNaming.fromRequests(requests)
        fun assign(topic: String, final: Boolean) {
            if (topic.isNotBlank()) repo.updateSession(sessionId) { SessionNaming.named(it, topic, final) }
        }
        scope.launch {
            if (assignOwnTitle(cur, conn)) return@launch
            // 제목을 만들지 않는 연결: API 만 따로 요약을 맡기고, 나머지는 처음 요청에서 만든 이름을 쓰다가 제목이 생기면 바꿈
            if (conn.usesHiddenWebBridge() || conn.kind == ConnectionKind.TERMUX_CLI || conn.kind == ConnectionKind.REMOTE_CONTROL) {
                assign(fallback, final = false)
                return@launch
            }
            val summaryPrompt = buildString {
                append("아래는 한 세션에서 사용자가 보낸 요청들입니다(오래된 것부터). 마지막 작업이 아니라 이 세션이 맡은 근본 업무를 아주 짧은 한국어 명사구(2~5단어, 12자 이내, 예: 'MbtA 앱 개발', '브릿지 관리') 한 줄로만 답하세요. 따옴표나 설명 없이 역할명만 출력하세요.\n")
                requests.forEach { append("\n- ").append(it) }
            }
            val reply = withTimeoutOrNull(15_000L) {
                // 취소(화면 종료 등)는 삼키지 않음
                suspendRunCatching {
                    gateway.ask(
                        AgentRequest(
                            connection = conn,
                            prompt = summaryPrompt,
                            webKey = "${conn.id}#role_$sessionId",
                            conversationUrl = "",
                            history = emptyList(),
                            sessionId = "role_${sessionId}_${System.currentTimeMillis()}",
                            cwd = cur.effectiveWorkDir(),
                            skipPermissions = true
                        ),
                        object : AgentListener {}
                    )
                }.getOrNull()
            }
            val inferred = SessionNaming.clean(reply?.takeIf { it.error == null }?.text)
            // 실패하면 있던 역할은 두고 다음 답변 때 다시 시도
            if (inferred.isNotBlank()) assign(inferred, final = true)
            else if (cur.role.isBlank() || SessionNaming.isDefault(cur.title)) assign(cur.role.ifBlank { fallback }, final = false)
        }
    }
}

/** 이어받던 답을 받지 못한 채 다음 글을 보낼 때 그 자리에 남기는 글 (⏳ 이어받는 중으로 영영 남지 않게) */
internal const val UNSETTLED_REPLY_NOTE = "⚠️ 앞 답을 이어받지 못한 채 다음 글로 넘어갔습니다. 대화를 새로고침하면 보일 수 있습니다."

/** 자동 역할을 만드는 방식을 바꾸면 올림 */
const val AUTO_ROLE_VERSION = 2

/** 역할을 정할 때 보는 글: 압축 요약, 처음 요청 3개, 그 뒤에서 고르게 뽑은 5개 */
internal fun roleRequests(messages: List<ChatMessage>): List<String> {
    val summary = messages.filter { it.id.startsWith(ContextCompaction.COMPACT_ID_PREFIX) }.map { it.content.take(600) }
    val asked = messages.filter { it.role == MessageRole.USER }
        .map { it.content.trim() }
        .filter { it.length >= 5 && !it.startsWith("/") && !it.startsWith(HandoffText.CONTEXT_PREFIX) }
    val later = asked.drop(3)
    val step = (later.size / 5).coerceAtLeast(1)
    return summary + (asked.take(3) + later.filterIndexed { i, _ -> i % step == 0 }.take(5)).map { it.take(150) }
}

/** 선택한 모델과 실제 사용된 모델이 다른지 (패밀리 이름 기준) */
internal fun modelMismatch(requested: String, served: String): Boolean {
    val r = requested.trim().lowercase()
    val s = served.trim().lowercase()
    if (r.isEmpty() || s.isEmpty()) return false
    if (s.contains(r) || r.contains(s)) return false
    val family = listOf("opus", "sonnet", "haiku", "fable").firstOrNull { r.contains(it) } ?: return false
    return !s.contains(family)
}

/** reattach 중 브릿지 미도달/조회 단절 같은 일시적 네트워크 오류만 재시도 대상으로 본다 */
internal fun isTransientReattachError(error: String): Boolean =
    error.contains("상태 조회가 연속", ignoreCase = true) ||
        error.contains("연결할 수 없습니다", ignoreCase = true) ||
        error.contains("(connection)", ignoreCase = true)
