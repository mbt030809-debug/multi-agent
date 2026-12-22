package com.mbta.app.model

import kotlinx.serialization.Serializable

@Serializable
enum class AppThemeMode {
    DARK,
    LIGHT,
    SYSTEM
}

@Serializable
enum class ConnectionKind {
    CLAUDE_WEB,
    CHATGPT_WEB,
    GEMINI_WEB,
    REMOTE_WEB,
    CLAUDE_API,
    OPENAI_API,
    GEMINI_API,
    TERMUX_CLI,
    REMOTE_CONTROL
}

@Serializable
enum class RemoteMode {
    AUTO,
    BRIDGE_API,
    WEB_EMBED
}

@Serializable
data class AiConnection(
    val id: String,
    val name: String,
    val kind: ConnectionKind,
    val apiKey: String = "",
    val model: String = "",
    val endpointUrl: String = "",
    val remoteMode: RemoteMode = RemoteMode.BRIDGE_API,
    val permissionMode: String = "acceptEdits",
    val enabled: Boolean = true,
    val accountName: String = ""
)

fun ConnectionKind.isHiddenWebBridge(): Boolean =
    this == ConnectionKind.CLAUDE_WEB ||
        this == ConnectionKind.CHATGPT_WEB ||
        this == ConnectionKind.GEMINI_WEB ||
        this == ConnectionKind.REMOTE_WEB

/** 웹 연결의 세션별 WebView 풀 키 — 세션마다 독립된 WebView/대화를 쓰도록 분리 */
fun webSessionKey(connId: String, sessionId: String): String = "$connId#$sessionId"

fun AiConnection.usesHiddenWebBridge(): Boolean =
    kind.isHiddenWebBridge() ||
        (kind == ConnectionKind.REMOTE_CONTROL && remoteMode == RemoteMode.WEB_EMBED)

/** 오케스트레이션(오케 보내기·현황 보드) 지원 여부: 웹 연결과 내장 터미널을 제외한 모든 연결 */
fun AiConnection.supportsOrch(): Boolean =
    !usesHiddenWebBridge() && kind != ConnectionKind.TERMUX_CLI

/** 앱의 대화 기록을 보내지 않는 연결(웹·CLI 브리지). 다른 AI 에서 바꿔 오면 새 대화가 앞 대화를 모름 */
fun AiConnection.forgetsAppHistory(): Boolean =
    usesHiddenWebBridge() || kind == ConnectionKind.REMOTE_CONTROL

/** effort 항목을 웹 모델 메뉴에서 읽어 쓰는 연결 (Claude 채팅·Claude Code 웹). 모델 이름으로 숨기지 않음 */
fun AiConnection.readsWebEffort(): Boolean =
    usesHiddenWebBridge() && (kind == ConnectionKind.CLAUDE_WEB || kind == ConnectionKind.GEMINI_WEB ||
        endpointUrl.lowercase().contains("claude.ai"))

fun ConnectionKind.displayLabel(): String = when (this) {
    ConnectionKind.CLAUDE_WEB -> "Claude (계정)"
    ConnectionKind.CHATGPT_WEB -> "ChatGPT (계정)"
    ConnectionKind.GEMINI_WEB -> "Gemini (계정)"
    ConnectionKind.REMOTE_WEB -> "Remote (계정)"
    ConnectionKind.CLAUDE_API -> "Claude API"
    ConnectionKind.OPENAI_API -> "ChatGPT API"
    ConnectionKind.GEMINI_API -> "Gemini API"
    ConnectionKind.TERMUX_CLI -> "내장 터미널"
    ConnectionKind.REMOTE_CONTROL -> "로컬 CLI"
}

/** 연결 방식 태그: WEB / CLI / API */
fun AiConnection.modeTag(): String = when (kind) {
    ConnectionKind.CLAUDE_WEB,
    ConnectionKind.CHATGPT_WEB,
    ConnectionKind.GEMINI_WEB,
    ConnectionKind.REMOTE_WEB -> "WEB"
    ConnectionKind.REMOTE_CONTROL,
    ConnectionKind.TERMUX_CLI -> "CLI"
    ConnectionKind.CLAUDE_API,
    ConnectionKind.OPENAI_API,
    ConnectionKind.GEMINI_API -> "API"
}

/** 연결 종류 배지: WEB / CLI / API 로 통일 */
fun AiConnection.kindBadge(): String = modeTag()

/** 연결 표시 이름 통일 양식: "AI이름 (WEB, 계정이름)" 또는 "AI이름 (CLI)" / "AI이름 (WEB)" / "AI이름 (API)" */
fun AiConnection.labelIn(all: List<AiConnection>): String {
    val mode = modeTag()
    var base = name
        .replace(Regex("\\s*\\((?:계정|웹|WEB|CLI|API)\\)", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\s*로컬$"), "")
        .trim()
        .ifEmpty { name.trim() }
    if (mode == "API" && base.endsWith(" API", ignoreCase = true)) {
        base = base.dropLast(4).trim().ifEmpty { base }
    }
    if (mode == "CLI" && base.endsWith(" CLI", ignoreCase = true)) {
        base = base.dropLast(4).trim().ifEmpty { base }
    }
    val acct = accountName.trim().substringBefore("@").ifBlank { accountName.trim() }
    if (acct.isNotBlank()) {
        return "$base ($mode, $acct)"
    }
    val same = all.filter { it.name == name && it.kind == kind }
    if (same.size > 1) {
        val idx = same.indexOfFirst { it.id == id } + 1
        return "$base ($mode #$idx)"
    }
    return "$base ($mode)"
}

/**
 * 글로 적은 AI 이름([wanted])에 맞는 연결. 연결 ID·이름 일치 → 이름 일부 → 종류(예: CLAUDE_API, "로컬 브릿지") 순으로 찾고,
 * 대소문자·공백·기호는 무시한다. 여럿이 맞으면 [prefer] 가 그중에 있을 때 그것, 아니면 첫 번째. 없으면 null
 */
fun findConnectionByName(all: List<AiConnection>, wanted: String, prefer: AiConnection? = null): AiConnection? {
    val raw = wanted.trim()
    fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    val w = norm(raw)
    if (w.isEmpty()) return null
    all.find { it.id == raw }?.let { return it }
    val tiers = listOf<(AiConnection) -> Boolean>(
        { it.labelIn(all).equals(raw, ignoreCase = true) },
        { norm(it.name) == w || norm(it.labelIn(all)) == w },
        { norm(it.name).contains(w) || norm(it.labelIn(all)).contains(w) },
        { norm(it.kind.name).contains(w) || norm(it.kind.displayLabel()).contains(w) || (it.kind == ConnectionKind.REMOTE_CONTROL && "로컬브릿지".contains(w)) }
    )
    for (match in tiers) {
        val hits = all.filter(match)
        if (hits.isNotEmpty()) return hits.find { it.id == prefer?.id } ?: hits.first()
    }
    return null
}

/** 그룹(웹/브릿지/API/Remote)으로 설명되는 "(계정)", "(웹)" 접미사를 뗀 짧은 이름 */
fun ConnectionKind.shortLabel(): String =
    displayLabel().replace(Regex("\\s*\\((?:계정|웹)\\)"), "").trim()

fun defaultModelFor(kind: ConnectionKind): String = when (kind) {
    ConnectionKind.CLAUDE_API -> "claude-sonnet-5-6"
    ConnectionKind.OPENAI_API -> "gpt-4o"
    ConnectionKind.GEMINI_API -> "gemini-2.5-flash"
    ConnectionKind.REMOTE_CONTROL -> "gemini-4-neon-medium"
    else -> ""
}

fun availableModelsFor(kind: ConnectionKind): List<String> = when (kind) {
    ConnectionKind.CLAUDE_API -> listOf(
        "claude-opus-5-6",
        "claude-sonnet-5-6",
        "claude-opus-5-5",
        "claude-sonnet-5-5",
        "claude-haiku-5-5",
        "claude-fable-5-2",
        "claude-sonnet-4-20250514",
        "claude-opus-4-20250514",
        "claude-3-7-sonnet-latest",
        "claude-3-5-haiku-latest"
    )
    ConnectionKind.OPENAI_API -> listOf("gpt-4o", "gpt-4.1", "o3-mini", "o4-mini")
    ConnectionKind.GEMINI_API -> listOf("gemini-2.5-pro", "gemini-2.5-flash", "gemini-2.0-flash")
    // 웹 연결의 모델은 저장하지 않고 웹 메뉴에서 읽음 (새 모델이 생겨도 바로 보이도록)
    ConnectionKind.CLAUDE_WEB, ConnectionKind.CHATGPT_WEB, ConnectionKind.GEMINI_WEB, ConnectionKind.REMOTE_WEB -> emptyList()
    ConnectionKind.REMOTE_CONTROL -> listOf(
        "gemini-4-neon-low",
        "gemini-4-neon-medium",
        "gemini-4-neon-high",
        "gemini-4-neon-xhigh",
        "gemini-4-carbon-low",
        "gemini-4-carbon-medium",
        "gemini-4-carbon-high",
        "gemini-helium-low",
        "gemini-helium-medium",
        "gemini-helium-high",
        "gemini-helium-xhigh",
        "gemini-4-hydrogen-low",
        "gemini-4-hydrogen-medium",
        "gemini-4-hydrogen-high",
        "gemini-4-hydrogen-xhigh",
        "gemini-pro-orchestrator-neon",
        "gemini-pro-orchestrator",
        "claude-sonnet-5-5-low",
        "claude-sonnet-5-5-medium",
        "claude-sonnet-5-5-high",
        "claude-opus-5-5-low",
        "claude-opus-5-5-medium",
        "claude-opus-5-5-high"
    )
    ConnectionKind.TERMUX_CLI -> emptyList()
}

fun defaultModelFor(connection: AiConnection): String {
    val lower = connection.endpointUrl.lowercase()
    if (connection.kind == ConnectionKind.REMOTE_CONTROL && lower.contains("/opencode")) {
        // OpenCode 는 provider/model 이름이 자주 바뀌므로 모델을 비워 두고 CLI 설정 기본값을 쓴다
        return ""
    }
    if (connection.kind == ConnectionKind.REMOTE_CONTROL &&
        (lower.contains("/claude") || lower.contains("claude.ai"))
    ) {
        return "sonnet"
    }
    return defaultModelFor(connection.kind)
}

fun availableModelsFor(connection: AiConnection): List<String> {
    val lower = connection.endpointUrl.lowercase()
    if (connection.kind == ConnectionKind.REMOTE_CONTROL && lower.contains("/opencode")) {
        // 실제 목록은 브릿지 /models?kind=opencode 에서 읽는다
        return emptyList()
    }
    if (connection.kind == ConnectionKind.REMOTE_CONTROL &&
        (lower.contains("/claude") || lower.contains("claude.ai"))
    ) {
        return listOf(
            "claude-opus-5-6", "claude-sonnet-5-6",
            "claude-opus-5-5", "claude-sonnet-5-5",
            "claude-haiku-5-5", "claude-fable-5-2"
        )
    }
    return availableModelsFor(connection.kind)
}

private val parenEffortRegex = Regex("\\s*\\((Low|Medium|High|XHigh|Max)\\)\\s*$", RegexOption.IGNORE_CASE)
private val hyphenEffortRegex = Regex("-(low|medium|high|xhigh|max)$", RegexOption.IGNORE_CASE)
private val EFFORT_ORDER = listOf("low", "medium", "high", "xhigh", "max")

fun stripParenEffort(model: String): String = model.replace(parenEffortRegex, "").trim()

fun extractParenEffort(model: String): String =
    parenEffortRegex.find(model)?.groupValues?.getOrNull(1)?.trim().orEmpty()

fun extractHyphenEffort(model: String): String =
    hyphenEffortRegex.find(model.trim())?.groupValues?.getOrNull(1)?.trim().orEmpty()

fun stripEffortSuffix(model: String): String {
    val trimmed = model.trim()
    if (parenEffortRegex.containsMatchIn(trimmed)) return trimmed.replace(parenEffortRegex, "").trim()
    if (hyphenEffortRegex.containsMatchIn(trimmed)) return trimmed.replace(hyphenEffortRegex, "").trim()
    return trimmed
}

fun extractEffortSuffix(model: String): String =
    extractParenEffort(model).ifBlank { extractHyphenEffort(model) }

/**
 * 같은 베이스 모델에 effort 접미사(`(Low/Medium/High/XHigh/Max)` 또는 `-low/-medium/-high/-xhigh/-max`)가
 * 2개 이상 붙어 있는 변형군만 베이스 이름으로 합쳐 중복 없는 모델 목록을 만든다.
 * 단일 모델(예: `gemini-pro-orchestrator`, `o3-mini`)은 그대로 유지한다.
 */
fun collapseEffortVariantModels(models: List<String>): List<String> {
    if (models.isEmpty()) return emptyList()
    val effortCounts = LinkedHashMap<String, MutableSet<String>>()
    for (m in models) {
        val eff = extractEffortSuffix(m)
        if (eff.isNotBlank()) {
            val key = stripEffortSuffix(m).lowercase()
            effortCounts.getOrPut(key) { mutableSetOf() }.add(eff.lowercase())
        }
    }
    val seen = LinkedHashSet<String>()
    val out = ArrayList<String>(models.size)
    for (m in models) {
        val eff = extractEffortSuffix(m)
        val base = stripEffortSuffix(m)
        val candidate = if (eff.isNotBlank() && (effortCounts[base.lowercase()]?.size ?: 0) >= 2) {
            base
        } else {
            m
        }
        if (seen.add(candidate.lowercase())) {
            out.add(candidate)
        }
    }
    return out
}

/** 새 설정의 기본 모델. 웹 연결은 비워서 웹 화면에 설정된 모델을 그대로 사용 (앱의 모델 이름은 웹과 다를 수 있음) */
fun initialModelFor(connection: AiConnection): String =
    if (connection.usesHiddenWebBridge()) "" else connection.model.ifBlank { defaultModelFor(connection) }

/**
 * effort가 모델 이름의 `(Low/Medium/High)` 또는 `-low/-medium/-high/-xhigh/-max` 변형으로
 * 표현되는 연결(Antigravity 등)에서 별도로 고른 effort를 실제 모델 ID에 반영한다.
 * 변형군이 없으면 모델을 그대로 돌려준다.
 */
fun modelWithEffort(model: String, effort: String, available: List<String>): String {
    val trimmedModel = model.trim()
    if (trimmedModel.isBlank()) return model
    val trimmedEffort = effort.trim()

    // 1. "(Low/Medium/High/XHigh/Max)" 괄호 변형 처리 (기존 동작 유지)
    if (extractParenEffort(trimmedModel).isNotBlank()) return trimmedModel
    val parenBase = stripParenEffort(trimmedModel)
    if (trimmedEffort.isNotBlank()) {
        val parenHit = available.firstOrNull {
            stripParenEffort(it).equals(parenBase, ignoreCase = true) &&
                extractParenEffort(it).equals(trimmedEffort, ignoreCase = true)
        }
        if (parenHit != null) return parenHit
    }

    // 2. "-low/-medium/-high/-xhigh/-max" 하이픈 변형군 처리 (Antigravity CLI 등)
    val base = stripEffortSuffix(trimmedModel)
    val hyphenVariants = available.filter {
        extractHyphenEffort(it).isNotBlank() && stripEffortSuffix(it).equals(base, ignoreCase = true)
    }
    if (hyphenVariants.size >= 2) {
        if (trimmedEffort.isNotBlank()) {
            val exact = hyphenVariants.firstOrNull {
                extractHyphenEffort(it).equals(trimmedEffort, ignoreCase = true)
            }
            if (exact != null) return exact
            val lowerEff = trimmedEffort.lowercase()
            if (lowerEff == "xhigh" || lowerEff == "max") {
                hyphenVariants.firstOrNull { extractHyphenEffort(it).equals("high", ignoreCase = true) }?.let { return it }
            }
            if (extractHyphenEffort(trimmedModel).isNotBlank() &&
                hyphenVariants.any { it.equals(trimmedModel, ignoreCase = true) }
            ) {
                return trimmedModel
            }
            return hyphenVariants.firstOrNull { extractHyphenEffort(it).equals("medium", ignoreCase = true) }
                ?: hyphenVariants.first()
        }
        if (extractHyphenEffort(trimmedModel).isNotBlank() &&
            hyphenVariants.any { it.equals(trimmedModel, ignoreCase = true) }
        ) {
            return trimmedModel
        }
        if (available.none { it.equals(trimmedModel, ignoreCase = true) }) {
            return hyphenVariants.firstOrNull { extractHyphenEffort(it).equals("medium", ignoreCase = true) }
                ?: hyphenVariants.first()
        }
    }
    return trimmedModel
}

fun availableEffortsFor(
    connection: AiConnection,
    activeModel: String,
    availableModels: List<String> = emptyList()
): List<String> {
    val mLower = activeModel.lowercase()
    // 1. Models with explicit "(Low/Medium/High/XHigh/Max)" or "-low/-medium/-high/-xhigh/-max" variants (e.g. Antigravity)
    val candidates = availableModels.ifEmpty { availableModelsFor(connection) }
    val base = stripEffortSuffix(activeModel)
    val variantEfforts = candidates
        .filter { stripEffortSuffix(it).equals(base, ignoreCase = true) }
        .mapNotNull { extractEffortSuffix(it).ifBlank { null } }
        .distinctBy { it.lowercase() }
    if (variantEfforts.size >= 2) {
        return variantEfforts.sortedBy { e ->
            EFFORT_ORDER.indexOfFirst { it.equals(e, ignoreCase = true) }.let { if (it < 0) 99 else it }
        }
    }
    val urlLower = connection.endpointUrl.lowercase()
    if (connection.kind == ConnectionKind.REMOTE_CONTROL && urlLower.contains("/opencode")) {
        // effort 는 모델 이름(provider/model)에 붙는 변형이 아니라 OpenCode 설정을 따른다
        return emptyList()
    }
    if (connection.usesHiddenWebBridge() && urlLower.contains("claude.ai/code")) {
        return if (mLower.contains("haiku")) emptyList() else listOf("low", "medium", "high", "extra", "max")
    }
    return when (connection.kind) {
        ConnectionKind.REMOTE_CONTROL -> {
            if (urlLower.contains("/claude") || urlLower.contains("claude.ai")) {
                if (mLower.contains("haiku")) emptyList() else listOf("low", "medium", "high", "xhigh", "max")
            } else {
                emptyList()
            }
        }
        ConnectionKind.OPENAI_API -> {
            if (Regex("^(o\\d|gpt-5)").containsMatchIn(mLower)) {
                listOf("low", "medium", "high")
            } else emptyList()
        }
        ConnectionKind.CLAUDE_API -> {
            // thinking budget 지원 모델만 칩을 표시 (AiApiClient.claudeThinkingBudget 와 일치)
            if (claudeSupportsThinking(mLower)) {
                listOf("low", "medium", "high")
            } else emptyList()
        }
        ConnectionKind.GEMINI_API -> {
            // thinkingBudget 미지원 모델(2.0 등)은 칩을 숨긴다 (AiApiClient.geminiThinkingBudget 와 일치)
            if (mLower.contains("2.5") || mLower.contains("gemini-3") || mLower.contains("gemini-4")) {
                listOf("low", "medium", "high")
            } else emptyList()
        }
        else -> emptyList()
    }
}

fun defaultEndpointFor(kind: ConnectionKind): String = when (kind) {
    ConnectionKind.CLAUDE_WEB -> "https://claude.ai"
    ConnectionKind.CHATGPT_WEB -> "https://chatgpt.com"
    ConnectionKind.GEMINI_WEB -> "https://gemini.google.com"
    ConnectionKind.REMOTE_WEB -> "https://claude.ai/code"
    ConnectionKind.CLAUDE_API -> "https://api.anthropic.com/v1/messages"
    ConnectionKind.OPENAI_API -> "https://api.openai.com/v1/chat/completions"
    ConnectionKind.GEMINI_API -> "https://generativelanguage.googleapis.com/v1beta"
    ConnectionKind.TERMUX_CLI -> "$LOCAL_BRIDGE_BASE/exec"
    ConnectionKind.REMOTE_CONTROL -> "$LOCAL_BRIDGE_BASE/claude"
}

fun defaultContextLimitForKind(kind: ConnectionKind): Long? = when (kind) {
    ConnectionKind.CLAUDE_WEB, ConnectionKind.CLAUDE_API -> 200_000L
    ConnectionKind.CHATGPT_WEB, ConnectionKind.OPENAI_API -> 128_000L
    ConnectionKind.GEMINI_WEB, ConnectionKind.GEMINI_API -> 1_000_000L
    ConnectionKind.REMOTE_CONTROL, ConnectionKind.REMOTE_WEB -> 1_000_000L
    else -> null
}

data class DetectedConnection(
    val kind: ConnectionKind,
    val suggestedName: String,
    val endpointUrl: String,
    val apiKey: String = ""
)

fun autoDetectConnection(rawInput: String): DetectedConnection {
    val raw = rawInput.trim()
    val lower = raw.lowercase()
    return when {
        raw.startsWith("sk-ant-") -> DetectedConnection(
            kind = ConnectionKind.CLAUDE_API,
            suggestedName = "Claude API",
            endpointUrl = defaultEndpointFor(ConnectionKind.CLAUDE_API),
            apiKey = raw
        )
        raw.startsWith("sk-") -> DetectedConnection(
            kind = ConnectionKind.OPENAI_API,
            suggestedName = "ChatGPT API",
            endpointUrl = defaultEndpointFor(ConnectionKind.OPENAI_API),
            apiKey = raw
        )
        raw.startsWith("AIza") -> DetectedConnection(
            kind = ConnectionKind.GEMINI_API,
            suggestedName = "Gemini API",
            endpointUrl = defaultEndpointFor(ConnectionKind.GEMINI_API),
            apiKey = raw
        )
        lower.contains("claude.ai/code") -> DetectedConnection(
            kind = ConnectionKind.REMOTE_WEB,
            suggestedName = "Claude Code Remote",
            endpointUrl = normalizeUrl(raw)
        )
        lower.contains("claude.ai") -> DetectedConnection(
            kind = ConnectionKind.CLAUDE_WEB,
            suggestedName = "Claude",
            endpointUrl = normalizeUrl(raw)
        )
        lower.contains("chatgpt.com") || lower.contains("chat.openai.com") -> DetectedConnection(
            kind = ConnectionKind.CHATGPT_WEB,
            suggestedName = "ChatGPT",
            endpointUrl = normalizeUrl(raw)
        )
        lower.contains("gemini.google.com") -> DetectedConnection(
            kind = ConnectionKind.GEMINI_WEB,
            suggestedName = "Gemini",
            endpointUrl = normalizeUrl(raw)
        )
        lower.contains("antigravity") -> DetectedConnection(
            kind = ConnectionKind.REMOTE_WEB,
            suggestedName = "Antigravity Remote",
            endpointUrl = normalizeUrl(raw)
        )
        lower.contains("127.0.0.1") || lower.contains("localhost") -> when {
            lower.endsWith("/exec") -> DetectedConnection(
                kind = ConnectionKind.TERMUX_CLI,
                suggestedName = "Termux CLI",
                endpointUrl = normalizeUrl(raw, defaultScheme = "http://")
            )
            lower.trimEnd('/').endsWith("/opencode") -> DetectedConnection(
                kind = ConnectionKind.REMOTE_CONTROL,
                suggestedName = "OpenCode 로컬",
                endpointUrl = normalizeUrl(raw.trimEnd('/'), defaultScheme = "http://")
            )
            lower.endsWith("/agy") -> DetectedConnection(
                kind = ConnectionKind.REMOTE_CONTROL,
                suggestedName = "Antigravity 로컬",
                endpointUrl = normalizeUrl(raw, defaultScheme = "http://")
            )
            lower.endsWith("/claude") -> DetectedConnection(
                kind = ConnectionKind.REMOTE_CONTROL,
                suggestedName = "Claude Code 로컬",
                endpointUrl = normalizeUrl(raw, defaultScheme = "http://")
            )
            else -> DetectedConnection(
                kind = ConnectionKind.REMOTE_CONTROL,
                suggestedName = "로컬 CLI",
                endpointUrl = normalizeUrl(raw, defaultScheme = "http://")
            )
        }
        else -> DetectedConnection(
            kind = ConnectionKind.REMOTE_WEB,
            suggestedName = "Remote Control",
            endpointUrl = normalizeUrl(raw)
        )
    }
}

/** 로컬 브릿지 연결의 CLI 종류 ("opencode", "agy", "claude") */
fun AiConnection.bridgeKind(): String {
    val lower = endpointUrl.lowercase()
    return when {
        lower.contains("/opencode") -> "opencode"
        lower.contains("/agy") -> "agy"
        else -> "claude"
    }
}

/** AI 브랜드별 그룹 이름 (Claude / Gemini · Antigravity / ChatGPT / 기타 · CLI) */
fun AiConnection.brandGroup(): String {
    val lowerUrl = endpointUrl.lowercase()
    val lowerName = name.lowercase()
    return when {
        kind == ConnectionKind.CLAUDE_WEB || kind == ConnectionKind.CLAUDE_API ||
            lowerUrl.contains("claude") || lowerUrl.contains("/claude") || lowerName.contains("claude") -> "Claude"
        kind == ConnectionKind.GEMINI_WEB || kind == ConnectionKind.GEMINI_API ||
            lowerUrl.contains("gemini") || lowerUrl.contains("antigravity") || lowerUrl.contains("/agy") ||
            lowerName.contains("gemini") || lowerName.contains("antigravity") || lowerName.contains("agy") -> "Gemini · Antigravity"
        kind == ConnectionKind.CHATGPT_WEB || kind == ConnectionKind.OPENAI_API ||
            lowerUrl.contains("chatgpt") || lowerUrl.contains("openai") ||
            lowerName.contains("chatgpt") || lowerName.contains("openai") || lowerName.contains("gpt") -> "ChatGPT"
        else -> "기타 · CLI"
    }
}

private val BRAND_GROUP_ORDER = listOf("Claude", "Gemini · Antigravity", "ChatGPT", "기타 · CLI")

fun List<AiConnection>.groupedByBrand(): List<Pair<String, List<AiConnection>>> {
    val map = groupBy { it.brandGroup() }
    return BRAND_GROUP_ORDER.mapNotNull { g -> map[g]?.takeIf { it.isNotEmpty() }?.let { g to it } }
}

private fun normalizeUrl(raw: String, defaultScheme: String = "https://"): String {
    if (raw.isBlank()) return defaultScheme
    return if (raw.startsWith("http://") || raw.startsWith("https://")) raw else "$defaultScheme$raw"
}

/** thinking 미지원 구형 Claude(3.5 이하) 제외 */
fun claudeSupportsThinking(model: String): Boolean {
    val m = model.lowercase()
    return m.contains("claude") && !Regex("claude-3-(5|haiku|opus|sonnet)|claude-3\\.5|claude-2|claude-instant").containsMatchIn(m)
}

/** 로컬 CLI 연결을 나타내는 주소. 저장된 설정의 구분값이며 이 포트를 듣는 서버는 없음 (CLI 는 앱이 직접 실행) */
const val LOCAL_BRIDGE_BASE = "http://127.0.0.1:8765"
