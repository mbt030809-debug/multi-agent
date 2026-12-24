package com.mbta.app.agent

import com.mbta.app.model.AiConnection
import com.mbta.app.model.ChatMessage

/** AI에게 보낼 요청 하나. 웹·API·CLI 에 필요한 값을 함께 담고 통로가 골라 씀 */
data class AgentRequest(
    /** 모델이 반영된 연결 (API·CLI 는 이 연결의 model 을 사용) */
    val connection: AiConnection,
    val prompt: String,
    /** 웹 창 이름. 같은 값이면 같은 창·대화를 이어 씀 */
    val webKey: String,
    /** 이어갈 웹 대화 주소 (없으면 새 대화) */
    val conversationUrl: String = "",
    /** 웹 화면에서 맞출 모델·effort. 비우면 웹 설정 그대로 */
    val webModel: String = "",
    val webEffort: String = "",
    /** false 면 웹 모델·effort 전환을 건너뜀 (한 명령 안의 두 번째 전송부터) */
    val applyWebSettings: Boolean = true,
    // API·CLI 전용
    val history: List<ChatMessage> = emptyList(),
    /** CLI 브리지의 대화 식별자. 진행 표시와 중지도 이 값으로 함 */
    val sessionId: String = "",
    val cwd: String = "",
    val cliSessionId: String = "",
    val effort: String = "",
    val skipPermissions: Boolean = false,
    val systemPrompt: String = "",
    /** 전송마다 만드는 식별자. 브릿지가 같은 값이면 같은 작업으로 처리해 글이 두 번 실행되지 않음 */
    val requestId: String = "",
    /** true 면 새로 보내지 않고 브릿지에서 이미 돌고 있는 작업(requestId)에 다시 붙음 (앱을 다시 켠 뒤 이어받기) */
    val reattach: Boolean = false,
    /** 이어받을 때, 원래 글을 보낸 시각. 0 이면 이 요청을 시작한 때부터 셈 */
    val startedAtMs: Long = 0L,
    /** true 면 브리지가 커밋·푸시·빌드 명령을 막음 (오케 서브: 빌드·커밋은 메인만) */
    val noShip: Boolean = false,
    /** true 면 브리지가 기억한 CLI 대화를 지우고 새 대화로 시작 (압축·지우기 뒤 예전 큰 대화를 이어 붙이지 않게) */
    val newConversation: Boolean = false,
    /** false 면 noShip=true 여도 텍스트 규칙 주입을 생략 (단 /claude --disallowedTools 는 유지) */
    val noShipTextRule: Boolean = true,
    /** true 면 ASK_SYSTEM_PROMPT·OPENCODE_ASK_RULE·JSON 바깥 <<ASK>> 자동 부착·wiki_mcp_args() 부착을 생략 */
    val disableAskAndWiki: Boolean = false
)

/** 답을 기다리는 동안의 알림. 필요한 것만 구현 */
interface AgentListener {
    /** 생성 중인 웹 답변 (질문 카드 글자는 제거됨) */
    fun onPartial(text: String) {}
    /** 웹 AI 의 질문 카드가 나타나거나(json) 사라짐(null) */
    fun onQuestion(json: String?) {}
    /** CLI 브리지의 진행 줄. 확인할 때마다 호출되며 비어 있을 수 있음 */
    fun onProgress(lines: List<String>) {}
    /** 사용자에게 잠깐 보여줄 안내 */
    fun onNotice(message: String, long: Boolean) {}

    companion object {
        val NONE: AgentListener = object : AgentListener {}
    }
}

data class AgentReply(
    val text: String,
    val error: String? = null,
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    /** 저장해 둘 웹 대화 주소. 저장할 수 없는 주소면 null */
    val conversationUrl: String? = null,
    val servedModel: String = "",
    val quotaPercent: Int? = null,
    val quotaLabel: String = "",
    /** 웹 모델·effort 전환 실패 등 답 앞에 붙일 경고 */
    val warnings: List<String> = emptyList(),
    /** 질문 카드가 떠 있어 보내지 않았음 */
    val heldForQuestion: Boolean = false,
    /** 브리지가 알려준 CLI 대화 ID (새로고침·재개용) */
    val cliSessionId: String = "",
    /** 보낸 때부터 답을 받기까지 걸린 시간. AgentGateway 가 채움. 0 이면 모름 */
    val elapsedMs: Long = 0L,
    /** 이미 끝나 있던 답을 기록에서 가져옴 (언제 끝났는지 모르므로 걸린 시간을 적지 않음) */
    val recovered: Boolean = false
) {
    fun withWarnings(body: String): String =
        if (warnings.isEmpty()) body else warnings.joinToString("\n") + "\n\n" + body
}

/** 숨은 웹 창의 진단(로그·DOM·사이드바 덤프) 창구 */
interface WebDiagnostics {
    fun getLogsText(): String = ""
    fun dumpDom(key: String, onResult: (String) -> Unit) = onResult("")
    fun dumpSidebar(key: String, onResult: (String) -> Unit) = onResult("")
}

/** 숨은 웹 창을 다루는 부분 (앱에서는 HeadlessWebBridge) */
interface WebPort {
    /** 전송을 준비해서 답을 받을 때까지 이 창을 새로고침하지 않게 함 */
    fun beginUse(key: String) {}
    fun endUse(key: String) {}
    suspend fun ensureLoaded(key: String, url: String)
    suspend fun readQuestion(key: String): String?
    /** 모델(isModel) 또는 effort 전환. 결과 JSON 을 돌려줌 */
    suspend fun switchSetting(isModel: Boolean, key: String, value: String): String
    /** 지금 웹 모델 버튼의 표시가 model 인지. 버튼을 못 찾거나 응답이 없으면 null. 메뉴는 열지 않음 */
    suspend fun showsModel(key: String, model: String): Boolean?
    /** 보내고 끝날 때까지 기다림. 코루틴이 취소되면 웹 생성도 중지 */
    suspend fun send(request: AgentRequest, onChunk: (String) -> Unit): AgentReply
    /** 진행 중인 웹 요청을 취소 */
    fun cancelRequest(key: String) {}
    /** 웹이 응답 중일 때 추가 메시지를 바로 끼워 넣기 */
    suspend fun insertWhileAnswering(key: String, kindName: String, text: String): Boolean = false
    /** 웹 질문 카드에 선택/직접 입력으로 답함 */
    fun answerQuestion(key: String, title: String, indices: List<Int>, customText: String, onResult: (Boolean) -> Unit) = onResult(false)
    /** 웹 질문 카드를 '건너뛰기'로 닫음 */
    fun skipQuestion(key: String, onResult: (Boolean) -> Unit) = onResult(false)
    /** 웹 화면의 권한·동작 버튼을 이름으로 클릭 */
    fun clickActionButton(key: String, label: String, onResult: (Boolean) -> Unit) = onResult(false)
    /** 웹 진단(로그·DOM·사이드바 덤프) 창구 */
    fun diagnostics(): WebDiagnostics = object : WebDiagnostics {}
    /** 웹 입력창에 파일을 첨부. 성공 여부 반환 */
    suspend fun attachFile(
        key: String,
        url: String,
        conversationUrl: String,
        filename: String,
        mimeType: String,
        bytes: ByteArray,
        contentUri: String? = null
    ): Boolean = false
    fun currentUrl(key: String): String
    fun checkIntervalMs(key: String): Long
}

/** API·CLI 브리지 (앱에서는 AiApiClient·WorkspaceClient) */
interface DirectPort {
    suspend fun send(request: AgentRequest): AgentReply
    suspend fun progress(sessionId: String): List<String>
    /** 돌고 있는 턴이 지금까지 만든 출력 토큰. 모르면 0. 화면이 1초마다 부르므로 메모리만 읽을 것 */
    fun outputTokens(sessionId: String): Long = 0L
    /** 브리지 서버에 파일을 저장하고 경로 반환. 실패 시 null */
    suspend fun uploadFile(filename: String, bytes: ByteArray): String? = null
}
