package com.mbta.app.agent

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

    /** 창을 닫았거나 대화를 옮겼을 때 호출 → 다음 전송에서 모델·effort 를 다시 맞춤 */
    fun forgetWebSettings(key: String) {
        appliedModel.remove(key)
        appliedEffort.remove(key)
    }

    /** 화면에서 모델·effort 를 고른 직후의 전환. 성공이면 null, 실패면 경고 문구 */
    suspend fun switchNow(isModel: Boolean, key: String, value: String, listener: AgentListener): String? =
        applySetting(isModel, key, value, listener)

    suspend fun ask(request: AgentRequest, listener: AgentListener = AgentListener.NONE): AgentReply =
        if (request.connection.usesHiddenWebBridge()) askWeb(request, listener) else askDirect(request, listener)

    private suspend fun askWeb(request: AgentRequest, listener: AgentListener): AgentReply = coroutineScope {
        val key = request.webKey
        val baseUrl = request.connection.endpointUrl
        web.ensureLoaded(key, request.conversationUrl.ifBlank { baseUrl })
        skipLeftoverCard(key, listener)
        val warnings = mutableListOf<String>()
        if (request.applyWebSettings) {
            val model = request.webModel.trim()
            val effort = request.webEffort.trim()
            if (model.isNotBlank() && appliedModel[key] != model) {
                applySetting(true, key, model, listener)?.let { warnings.add(it) }
                delay(SETTLE_AFTER_SWITCH_MS)
            }
            if (effort.isNotBlank() && request.connection.kind == ConnectionKind.REMOTE_WEB && appliedEffort[key] != effort) {
                applySetting(false, key, effort, listener)?.let { warnings.add(it) }
                delay(SETTLE_AFTER_SWITCH_MS)
            }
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
                    delay(web.checkIntervalMs(key))
                }
            }
        } else null
        val reply = try {
            web.send(request) { partial -> listener.onPartial(removeCardLines(partial, seenCard)) }
        } finally {
            questionWatch?.cancel()
            if (shownCard != null) listener.onQuestion(null)
        }
        reply.copy(
            text = removeCardLines(reply.text, seenCard),
            conversationUrl = web.currentUrl(key).takeIf { isSavableConversationUrl(it, baseUrl) },
            warnings = warnings
        )
    }

    private suspend fun skipLeftoverCard(key: String, listener: AgentListener) {
        // 답하지 않고 남은 질문 카드가 떠 있으면 새 입력이 막히므로 건너뛰기로 닫음
        if (web.readQuestion(key) == null) return
        if (web.skipQuestion(key)) {
            listener.onNotice("⏭ 답하지 않은 AI 질문을 건너뛰고 전송합니다", long = false)
            delay(AFTER_SKIP_MS)
        }
    }

    /** 성공이면 null, 실패면 답 앞에 붙일 경고 줄 */
    private suspend fun applySetting(isModel: Boolean, key: String, value: String, listener: AgentListener): String? {
        val json = withTimeoutOrNull(SWITCH_TIMEOUT_MS) { web.switchSetting(isModel, key, value) } ?: "{\"error\":\"timeout\"}"
        val name = if (isModel) "모델" else "effort"
        val (ok, message) = summarizeWebSwitch(name, json, if (isModel) value else null)
        listener.onNotice(message, long = true)
        if (ok) {
            (if (isModel) appliedModel else appliedEffort)[key] = value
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
        const val SWITCH_TIMEOUT_MS = 4500L
        const val QUESTION_FIRST_CHECK_MS = 4000L
        const val AFTER_SKIP_MS = 1200L
        const val PROGRESS_CHECK_MS = 1200L
    }
}
