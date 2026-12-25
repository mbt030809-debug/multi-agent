package com.mbta.app.model

/**
 * 화면이 숨은 웹 창에서 읽기만 하는 조회 (보내기·중지·창 조작은 포함하지 않음).
 * 앱에서는 HeadlessWebBridge 가 구현. 화면은 이 인터페이스로만 조회해, 웹 브리지 경계 정리 1단계의 대상이 한곳에 모임.
 */
interface WebQueries {
    /** 창이 열려 있지 않으면 null */
    fun currentUrl(key: String): String?
    /** 열려 있는 웹 화면의 제목. 창이 없으면 null */
    fun pageTitle(key: String): String?
    fun checkLoginStatus(key: String, kind: ConnectionKind, url: String, onResult: (Boolean) -> Unit)
    fun fetchWebAccountName(key: String, kind: ConnectionKind, url: String, onResult: (String) -> Unit)
    fun fetchClaudeWebUsagePercent(key: String, onResult: (Int?, String, Long, Long) -> Unit)
    fun fetchChatGptWebUsagePercent(key: String, onResult: (Int?, String) -> Unit)
    fun fetchGeminiWebUsagePercent(key: String, onResult: (Int?, String, Long, Long) -> Unit)
    fun fetchWebSessionMessages(
        key: String,
        kind: ConnectionKind,
        url: String,
        agentName: String,
        forceReload: Boolean = false,
        passive: Boolean = false,
        onResult: (List<ChatMessage>) -> Unit
    )
    suspend fun refreshAndFetchSessions(
        key: String,
        kind: ConnectionKind,
        url: String,
        onEarly: (List<ExternalSessionItem>) -> Unit = {}
    ): List<ExternalSessionItem>
    fun readWebActivity(key: String, onResult: (String?) -> Unit)
    suspend fun listWebCommands(key: String, url: String, query: String): List<String>
    fun modelDisplayName(key: String, name: String): String
    fun stalledSeconds(sessionId: String): Long
    fun fetchCodeSessionOffline(key: String, sessionId: String, onResult: (Boolean?) -> Unit)
}
