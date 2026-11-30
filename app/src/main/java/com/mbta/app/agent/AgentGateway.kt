package com.mbta.app.agent

import com.mbta.app.model.readsWebEffort
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.usesHiddenWebBridge
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 모든 AI 요청이 지나는 통로. 연결 종류에 따른 준비·진행 확인·결과 정리를 여기서만 함.
 * 대기열·알림·메시지 표시는 호출하는 쪽의 일. 중지는 ask 를 부른 코루틴을 취소.
 */
class AgentGateway(private val web: WebPort, private val direct: DirectPort) {
    // 웹 화면에 실제로 적용에 성공한 모델/effort (창 이름별) — 실패하면 다음 전송 때 다시 시도
    private val appliedModel = mutableMapOf<String, String>()
    private val appliedEffort = mutableMapOf<String, String>()
    // 모델 버튼의 글자로 적용 여부를 확인할 수 있는 창 (글자에 모델 이름이 안 나오는 사이트는 확인하지 않음)
    private val checkableModel = mutableSetOf<String>()
    // 성공 안내를 이미 보여준 값. 창을 다시 만들거나 다시 맞춰도 같은 값이면 또 알리지 않음
    private val announced = mutableMapOf<Pair<String, Boolean>, String>()

    /** 창을 닫았거나 대화를 옮겼을 때 호출 → 다음 전송에서 모델·effort 를 다시 맞춤 */
    fun forgetWebSettings(key: String) {
        appliedModel.remove(key)
        appliedEffort.remove(key)
        checkableModel.remove(key)
    }

    /** 화면에서 모델·effort 를 고른 직후의 전환. 성공이면 null, 실패면 경고 문구 */
    suspend fun switchNow(isModel: Boolean, key: String, value: String, listener: AgentListener): String? {
        val notices = mutableListOf<String>()
        val failure = applySetting(isModel, key, value, notices)
        showNotices(notices, listener)
        return failure
    }

    /** 모델과 effort 안내가 따로 두 번 뜨지 않도록 하나로 합쳐 알림 */
    private fun showNotices(notices: List<String>, listener: AgentListener) {
        if (notices.isNotEmpty()) listener.onNotice(notices.joinToString("\n"), long = true)
    }

    suspend fun ask(request: AgentRequest, listener: AgentListener = AgentListener.NONE): AgentReply {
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
        skipLeftoverCard(key, listener)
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
        // 질문 카드의 글자는 답변 본문에서 걸러야 해서 마지막으로 본 카드를 기억
        var seenCard: String? = null
        var shownCard: String? = null
        val questionWatch = if (request.connection.kind == ConnectionKind.REMOTE_WEB) {
            launch {
                delay(QUESTION_FIRST_CHECK_MS)
                while (true) {
                    val card = web.readQuestion(key)
                    if (card != null) seenCard = card
                    if (card != shownCard) {
                        shownCard = card
                        listener.onQuestion(card)
                    }
                    waitNextCheck(key)
                }
            }
        } else null
        val reply = try {
            web.send(request) { partial -> listener.onPartial(removeCardLines(partial, seenCard)) }
        } finally {
            questionWatch?.cancel()
            if (shownCard != null) listener.onQuestion(null)
        }
        val wanted = request.webModel.trim()
        if (request.applyWebSettings && wanted.isNotBlank() && appliedModel[key] == wanted && modelReverted(key, wanted)) {
            appliedModel.remove(key) // 다음 전송에서 다시 맞춤
            warnings.add("⚠️ 답을 받은 뒤 웹의 모델 표시가 $wanted 이(가) 아닙니다 — 이 답은 다른 모델일 수 있습니다")
        }
        reply.copy(
            text = removeCardLines(reply.text, seenCard),
            conversationUrl = web.currentUrl(key).takeIf { isSavableConversationUrl(it, baseUrl) },
            warnings = warnings
        )
    }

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

    private suspend fun skipLeftoverCard(key: String, listener: AgentListener) {
        // 답하지 않고 남은 질문 카드가 떠 있으면 새 입력이 막히므로 건너뛰기로 닫음
        if (web.readQuestion(key) == null) return
        if (web.skipQuestion(key)) {
            listener.onNotice("⏭ 답하지 않은 AI 질문을 건너뛰고 전송합니다", long = false)
            delay(AFTER_SKIP_MS)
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
        if (!ok || announced[key to isModel] != value) notices.add(message)
        if (ok) announced[key to isModel] = value else announced.remove(key to isModel)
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

    companion object {
        const val SETTLE_AFTER_SWITCH_MS = 400L
        const val SWITCH_TIMEOUT_MS = 10_000L
        const val QUESTION_FIRST_CHECK_MS = 4000L
        const val WAKE_STEP_MS = 300L
        const val AFTER_SKIP_MS = 1200L
        const val PROGRESS_CHECK_MS = 1200L
    }
}
