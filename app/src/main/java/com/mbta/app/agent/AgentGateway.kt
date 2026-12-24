package com.mbta.app.agent

import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.WorkStat
import com.mbta.app.model.readsWebEffort
import com.mbta.app.model.usesHiddenWebBridge
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 모든 AI 요청이 지나는 통로. 연결 종류에 따른 준비·진행 확인·결과 정리를 여기서만 함.
 * 대기열·알림·메시지 표시는 호출하는 쪽의 일. 중지는 ask 를 부른 코루틴을 취소.
 */
class AgentGateway(
    private val web: WebPort,
    private val direct: DirectPort,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    /** 답을 기다리는 요청의 시작 시각 (sessionId 별) */
    private val startedAt = ConcurrentHashMap<String, Long>()

    // 웹 화면에 실제로 적용에 성공한 모델/effort (창 이름별) — 실패하면 다음 전송 때 다시 시도
    private val appliedModel = mutableMapOf<String, String>()
    private val appliedEffort = mutableMapOf<String, String>()
    // 모델 버튼의 글자로 적용 여부를 확인할 수 있는 창 (글자에 모델 이름이 안 나오는 사이트는 확인하지 않음)
    private val checkableModel = mutableSetOf<String>()

    /** 창을 닫았거나 대화를 옮겼을 때 호출 → 다음 전송에서 모델·effort 를 다시 맞춤 */
    fun forgetWebSettings(key: String) {
        appliedModel.remove(key)
        appliedEffort.remove(key)
        checkableModel.remove(key)
    }

    /** 모델과 effort 안내가 따로 두 번 뜨지 않도록 하나로 합쳐 알림 */
    private fun showNotices(notices: List<String>, listener: AgentListener) {
        if (notices.isNotEmpty()) listener.onNotice(notices.joinToString("\n"), long = true)
    }

    /** 이 세션이 지금 일한 시간과 만든 토큰. 일하고 있지 않으면 null */
    fun work(sessionId: String): WorkStat? {
        val start = startedAt[sessionId] ?: return null
        return WorkStat((clock() - start).coerceAtLeast(0L), direct.outputTokens(sessionId))
    }

    suspend fun ask(request: AgentRequest, listener: AgentListener = AgentListener.NONE): AgentReply {
        val start = request.startedAtMs.takeIf { it > 0L } ?: clock()
        val key = request.sessionId
        if (key.isNotBlank()) startedAt[key] = start
        try {
            val reply = route(request, listener)
            return if (reply.recovered) reply else reply.copy(elapsedMs = (clock() - start).coerceAtLeast(0L))
        } finally {
            if (key.isNotBlank()) startedAt.remove(key, start)
        }
    }

    private suspend fun route(request: AgentRequest, listener: AgentListener): AgentReply {
        if (!request.connection.usesHiddenWebBridge()) return askDirect(request, listener)
        web.beginUse(request.webKey)
        try {
            return askWeb(request, listener)
        } finally {
            web.endUse(request.webKey)
        }
    }

    private suspend fun askWeb(request: AgentRequest, listener: AgentListener): AgentReply = coroutineScope {
        val key = request.webKey
        val baseUrl = request.connection.endpointUrl
        web.ensureLoaded(key, request.conversationUrl.ifBlank { baseUrl })
        // 질문 카드가 떠 있는 동안에는 웹이 새 글을 받지 않음. 보내지 않고 카드를 알려 호출한 쪽이 글을 보관하게 함
        web.readQuestion(key)?.let { card ->
            listener.onQuestion(card)
            return@coroutineScope AgentReply(text = "", error = QUESTION_WAITING, heldForQuestion = true)
        }
        val warnings = mutableListOf<String>()
        val notices = mutableListOf<String>()
        if (request.applyWebSettings) {
            val model = request.webModel.trim()
            val effort = request.webEffort.trim()
            if (model.isNotBlank() && (appliedModel[key] != model || modelReverted(key, model))) {
                // 모델을 바꾸면 웹의 effort 가 달라질 수 있어 effort 도 다시 맞춤
                appliedEffort.remove(key)
                var failure = applySetting(true, key, model, notices)
                delay(SETTLE_AFTER_SWITCH_MS)
                // 바꾼 직후 웹이 이전 모델로 되돌리는 경우가 있어 보내기 전에 한 번 더 맞춤
                if (failure == null && modelReverted(key, model)) {
                    failure = applySetting(true, key, model, notices)
                    delay(SETTLE_AFTER_SWITCH_MS)
                }
                failure?.let { warnings.add(it) }
            }
            if (effort.isNotBlank() && request.connection.readsWebEffort() && appliedEffort[key] != effort) {
                applySetting(false, key, effort, notices)?.let { warnings.add(it) }
                delay(SETTLE_AFTER_SWITCH_MS)
            }
            showNotices(notices, listener)
        }
        var shownCard: String? = null
        val questionWatch = if (request.connection.usesHiddenWebBridge()) {
            launch {
                delay(QUESTION_FIRST_CHECK_MS)
                while (true) {
                    val card = web.readQuestion(key)
                    if (card != shownCard) {
                        shownCard = card
                        listener.onQuestion(card)
                    }
                    waitNextCheck(key)
                }
            }
        } else null
        val reply = try {
            web.send(request) { partial -> listener.onPartial(partial) }
        } finally {
            questionWatch?.cancel()
        }
        val wanted = request.webModel.trim()
        if (request.applyWebSettings && wanted.isNotBlank() && appliedModel[key] == wanted && modelReverted(key, wanted)) {
            appliedModel.remove(key) // 다음 전송에서 다시 맞춤
            warnings.add("⚠️ 답을 받은 뒤 웹의 모델 표시가 $wanted 이(가) 아닙니다 — 이 답은 다른 모델일 수 있습니다")
        }
        reply.copy(
            conversationUrl = web.currentUrl(key).takeIf { isSavableConversationUrl(it, baseUrl) },
            warnings = warnings
        )
    }

    /** 웹에 지금 떠 있는 질문 카드. 질문 카드는 보낸 요청이 아니라 웹 대화의 상태라 언제든 읽을 수 있음. 없으면 null */
    suspend fun pendingQuestion(key: String): String? = web.readQuestion(key)

    /** 진행 중인 웹 요청을 취소 */
    fun cancelWebRequest(key: String) = web.cancelRequest(key)

    /** 웹이 응답 중일 때 추가 메시지를 바로 끼워 넣기 */
    suspend fun insertWhileAnswering(key: String, kind: ConnectionKind, text: String): Boolean =
        web.insertWhileAnswering(key, kind.name, text)

    /** 웹 질문 카드에 선택/직접 입력으로 답함 */
    fun answerWebQuestion(
        key: String,
        title: String,
        indices: List<Int>,
        customText: String,
        onResult: (Boolean) -> Unit
    ) = web.answerQuestion(key, title, indices, customText, onResult)

    /** 웹 질문 카드를 '건너뛰기'로 닫음 */
    fun skipWebQuestion(key: String, onResult: (Boolean) -> Unit) =
        web.skipQuestion(key, onResult)

    /** 웹 화면의 권한·동작 버튼을 이름으로 클릭 */
    fun clickWebActionButton(key: String, label: String, onResult: (Boolean) -> Unit) =
        web.clickActionButton(key, label, onResult)

    /** 웹 진단(로그·DOM·사이드바 덤프) 창구 */
    fun diagnostics(): WebDiagnostics = web.diagnostics()

    /** 웹 입력창에 파일을 첨부. 성공 여부 반환 */
    suspend fun attachWebFile(
        key: String,
        url: String,
        conversationUrl: String,
        filename: String,
        mimeType: String,
        bytes: ByteArray,
        contentUri: String? = null
    ): Boolean = web.attachFile(key, url, conversationUrl, filename, mimeType, bytes, contentUri)

    /** 로컬 브리지에 파일을 저장하고 경로 반환. 실패 시 null */
    suspend fun uploadBridgeFile(filename: String, bytes: ByteArray): String? =
        direct.uploadFile(filename, bytes)

    /** 다음 확인까지 기다림. 그사이 보기 시작해 간격이 짧아지면 바로 끝냄 */
    private suspend fun waitNextCheck(key: String) {
        val interval = web.checkIntervalMs(key)
        var waited = 0L
        while (waited < interval) {
            val step = minOf(WAKE_STEP_MS, interval - waited)
            delay(step)
            waited += step
            if (web.checkIntervalMs(key) < interval) return
        }
    }

    /** 확인할 수 있는 창에서 버튼 표시가 다른 모델로 바뀐 것이 분명할 때만 true */
    private suspend fun modelReverted(key: String, model: String): Boolean =
        key in checkableModel && web.showsModel(key, model) == false

    /** 성공이면 null, 실패면 답 앞에 붙일 경고 줄 */
    private suspend fun applySetting(isModel: Boolean, key: String, value: String, notices: MutableList<String>): String? {
        val json = withTimeoutOrNull(SWITCH_TIMEOUT_MS) { web.switchSetting(isModel, key, value) } ?: "{\"error\":\"timeout\"}"
        val name = if (isModel) "모델" else "effort"
        val (ok, message) = summarizeWebSwitch(name, json, if (isModel) value else null)
        // 전환은 안 됐을 때만 알림
        if (!ok) notices.add(message)
        if (ok) {
            (if (isModel) appliedModel else appliedEffort)[key] = value
            if (isModel) {
                val labelAtSwitch = runCatching { org.json.JSONObject(json).optBoolean("labelMatches") }.getOrDefault(false)
                if (labelAtSwitch) checkableModel.add(key) else checkableModel.remove(key)
            }
            return null
        }
        return "⚠️ $name 전환 실패: ${message.substringAfter("—", message).trim()} — 현재 웹 모델로 전송됨"
    }

    private suspend fun askDirect(request: AgentRequest, listener: AgentListener): AgentReply = coroutineScope {
        val kind = request.connection.kind
        val isBridge = kind == ConnectionKind.REMOTE_CONTROL || kind == ConnectionKind.TERMUX_CLI
        val progressWatch = if (isBridge) {
            launch {
                while (true) {
                    delay(PROGRESS_CHECK_MS)
                    listener.onProgress(filterProgressLines(direct.progress(request.sessionId)))
                }
            }
        } else null
        try {
            direct.send(request)
        } finally {
            progressWatch?.cancel()
        }
    }

    /** 로컬 브릿지에서 해당 세션 프로세스가 아직 실행 중인지 확인 */
    suspend fun isBridgeRunning(sessionId: String): Boolean = direct.progress(sessionId).isNotEmpty()

    companion object {
        const val SETTLE_AFTER_SWITCH_MS = 400L
        const val SWITCH_TIMEOUT_MS = 10_000L
        const val QUESTION_WAITING = "AI 질문에 먼저 답해 주세요"
        const val QUESTION_FIRST_CHECK_MS = 4000L
        const val WAKE_STEP_MS = 300L
        const val PROGRESS_CHECK_MS = 2500L
    }
}
