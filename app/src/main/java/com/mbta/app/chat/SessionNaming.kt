package com.mbta.app.chat

import com.mbta.app.model.AgentSession

/**
 * 세션이 맡은 일(역할)을 세션 이름으로 씀. "세션 10" 같은 기본 이름만 바꾸고, 사용자가 지은 이름은 바꾸지 않음.
 * 이름은 AI 가 대화에 스스로 붙인 제목(Claude·Antigravity CLI, 웹 화면)에서 가져오고, 없으면 처음 요청에서 만듦
 */
internal object SessionNaming {
    private const val MAX = 30
    private val defaultTitle = Regex("세션 \\d+")
    private val siteName = "(?:ChatGPT|Claude|Google Gemini|Gemini|Google AI Studio|Grok|Perplexity|DeepSeek|Copilot)"
    private val siteSuffix = Regex("\\s*[-–—|·]\\s*$siteName\\s*$", RegexOption.IGNORE_CASE)
    private val sitePrefix = Regex("^$siteName\\s*[-–—|·:]\\s*", RegexOption.IGNORE_CASE)
    /** 대화 제목이 아니라 화면이나 새 대화의 이름 */
    private val generic = Regex("(?:$siteName|new (?:chat|conversation)|untitled|새 (?:채팅|대화)|제목 없음)", RegexOption.IGNORE_CASE)
    private val url = Regex("https?://(?:www\\.)?([^\\s/?#]+)\\S*")
    private val marker = Regex("\\[A2UI 액션:?|</?pasted_content[^>]*>")

    fun isDefault(title: String): Boolean = title.isBlank() || defaultTitle.matches(title.trim())

    /** AI 가 붙인 제목을 이름으로 다듬음. 이름으로 쓸 수 없으면 "" */
    fun clean(raw: String?): String {
        val line = raw.orEmpty().lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return ""
        val name = line.replace(siteSuffix, "").replace(sitePrefix, "")
            .replace(Regex("[\"'`*_#“”]"), "").replace(Regex("\\s+"), " ").trim().trimEnd('.')
        return if (name.length < 2 || generic.matches(name) || "[[" in name || url.matches(name)) "" else shorten(name)
    }

    /** 처음 요청들에서 만든 이름. 인사처럼 짧은 글은 건너뛰고, 주소만 있으면 그 사이트의 이름을 씀 */
    fun fromRequests(requests: List<String>): String {
        val asked = requests.map { it.replace(marker, " ").replace(Regex("\\s+"), " ").trim() }
        for (text in asked) {
            val words = text.replace(url, " ").replace(Regex("\\s+"), " ").trim()
            if (words.length >= 5 && !words.startsWith("/") && !words.startsWith("[Process")) return shorten(words)
        }
        return asked.firstNotNullOfOrNull { url.find(it)?.groupValues?.get(1) }.orEmpty().take(MAX)
    }

    /** 낱말 가운데를 자르지 않게 줄임 */
    private fun shorten(text: String): String {
        if (text.length <= MAX) return text
        val cut = text.take(MAX)
        return (if (text[MAX] == ' ') cut else cut.substringBeforeLast(' ').takeIf { it.length >= MAX / 2 } ?: cut).trim()
    }

    /**
     * 세션이 맡은 일을 [topic] 으로 정함. [final] 이면 더 알아보지 않음 (아니면 다음 답 뒤에 더 나은 제목을 찾아봄).
     * 앱이 붙인 이름([AgentSession.autoTitle])은 더 나은 것으로 바꿀 수 있지만, 사용자가 고친 이름은 그대로 둠
     */
    fun named(session: AgentSession, topic: String, final: Boolean): AgentSession {
        val role = if (session.rolePinnedByUser && session.role.isNotBlank()) session.role else topic
        if (role.isBlank()) return session
        val replace = isDefault(session.title) || session.title == session.autoTitle
        return session.copy(
            role = role,
            title = if (replace) role else session.title,
            autoTitle = if (replace) role else session.autoTitle,
            autoRoleVersion = if (final) AUTO_ROLE_VERSION else session.autoRoleVersion
        )
    }

    /** 이름이나 역할을 아직 정하지 않았는지 */
    fun needsName(session: AgentSession): Boolean =
        !session.isFolderMain && (isDefault(session.title) || (!session.rolePinnedByUser && (session.role.isBlank() || session.autoRoleVersion < AUTO_ROLE_VERSION)))
}
