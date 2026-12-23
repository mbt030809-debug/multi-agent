package com.mbta.app.model

/**
 * 웹 답변의 이미지·미디어 표현 (web-media-v1). 모델을 부르지 않고 글자 규칙만 씀.
 * 이미지는 `![alt](ref)`, 영상·음성은 `[▶ 제목](url)`, 아티팩트·위젯은 `[🧩 …](url)`, 못 옮긴 것은 `[⚠️ …](url)`
 */
object WebMedia {
    enum class CardKind { VIDEO, AUDIO, WIDGET, UNSUPPORTED }

    data class Card(val kind: CardKind, val title: String, val url: String)

    /** `[![alt](ref)](href)` 면 link 가 있음 */
    data class Image(val alt: String, val ref: String, val link: String? = null, val range: IntRange)

    private const val REF = "(?:https?://|file://|data:image/|/)[^)\\s]+"
    private val image = Regex("\\[!\\[([^\\]\\n]*)]\\(($REF)\\)]\\((https?://[^)\\s]+)\\)|!\\[([^\\]\\n]*)]\\(($REF)\\)")
    private val card = Regex("^\\s*\\[(▶|🧩|⚠️)\\s*([^\\]\\n]*)]\\((https?://[^)\\s]+)\\)\\s*$")
    private val bareCard = Regex("^\\s*\\[(🧩|⚠️)\\s*([^\\]\\n]*)]\\s*$")
    private val geminiAppPreview = Regex("^\\s*#{1,6}\\s*(?:이 앱을 미리 보시겠어요\\?|Preview this app\\?)\\s*$", RegexOption.IGNORE_CASE)
    private val audioUrl = Regex("\\.(mp3|m4a|wav|ogg|oga|flac|aac|opus)(\\?|#|$)", RegexOption.IGNORE_CASE)
    private val dataRef = Regex("\\((data:[^)\\s]+)\\)")
    private val pendingImage = Regex("!\\[[^\\]\\n]*]\\(mbta-media:[^)\\s]*\\)")
    private val pendingLink = Regex("\\[[^\\]\\n]*]\\(mbta-media:[^)\\s]*\\)")
    private val localImage = Regex("!\\[([^\\]\\n]*)]\\((?:file://|data:)[^)\\s]*\\)")
    private val localMediaLink = Regex("\\[(?:📎\\s*)?([^\\]\\n]*)]\\((?:data:[^)\\s]*|file://[^)\\s]*/web_media/[^)\\s]*)\\)")

    fun images(line: String): List<Image> {
        if (!line.contains("![")) return emptyList()
        // `코드` 안의 ![]() 는 이미지가 아니라 글
        val code = Regex("`[^`\\n]+`").findAll(line).map { it.range }.toList()
        return image.findAll(line).filter { m -> code.none { m.range.first in it } }.map { m ->
            if (m.groups[2] != null) Image(m.groupValues[1], m.groupValues[2], m.groupValues[3], m.range)
            else Image(m.groupValues[4], m.groupValues[5], null, m.range)
        }.toList()
    }

    /** 한 줄이 통째로 미디어 카드 표식이면 카드. 주소가 빠진 안내 줄도 fallbackUrl 이 있으면 열기 버튼 카드로 복구 */
    fun card(line: String, fallbackUrl: String = ""): Card? {
        val m = card.matchEntire(line)
        if (m != null) {
            val (mark, title, url) = m.destructured
            val kind = when (mark) {
                "▶" -> if (audioUrl.containsMatchIn(url)) CardKind.AUDIO else CardKind.VIDEO
                "🧩" -> CardKind.WIDGET
                else -> CardKind.UNSUPPORTED
            }
            return Card(kind, title.trim(), url)
        }
        val fb = fallbackUrl.trim()
        if (fb.startsWith("http://", ignoreCase = true) || fb.startsWith("https://", ignoreCase = true)) {
            val bm = bareCard.matchEntire(line)
            if (bm != null) {
                val (mark, title) = bm.destructured
                val kind = if (mark == "🧩") CardKind.WIDGET else CardKind.UNSUPPORTED
                return Card(kind, title.trim(), fb)
            }
            if (geminiAppPreview.matches(line)) {
                return Card(CardKind.WIDGET, "HTML 앱 미리보기 — 웹에서 보기", fb)
            }
        }
        return null
    }

    /** 카드를 A2UI 메시지로. 화면에서 그릴 때만 만들고 저장하는 본문은 마크다운 그대로 둠 */
    fun a2ui(card: Card): String {
        val title = card.title.ifBlank {
            when (card.kind) {
                CardKind.VIDEO -> "동영상"
                CardKind.AUDIO -> "오디오"
                CardKind.WIDGET -> "위젯"
                CardKind.UNSUPPORTED -> "표시하지 못한 요소"
            }
        }
        val components = when (card.kind) {
            CardKind.VIDEO, CardKind.AUDIO -> {
                val type = if (card.kind == CardKind.VIDEO) "Video" else "AudioPlayer"
                """{"id":"root","component":"$type","url":${quote(card.url)},"description":${quote(title)}}"""
            }
            else -> {
                val mark = if (card.kind == CardKind.WIDGET) "🧩 " else "⚠️ "
                """{"id":"root","component":"Card","child":"col"},""" +
                    """{"id":"col","component":"Column","children":["t","b"]},""" +
                    """{"id":"t","component":"Text","text":${quote(mark + title)}},""" +
                    """{"id":"b","component":"Button","label":"웹에서 보기","variant":"secondary",""" +
                    """"action":{"functionCall":{"call":"openUrl","args":{"url":${quote(card.url)}}}}}"""
            }
        }
        return """{"version":"v1.0","createSurface":{"surfaceId":"web-media","components":[$components]}}"""
    }

    private fun quote(s: String): String = buildString {
        append('"')
        for (c in s) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c < ' ' -> append(' ')
            else -> append(c)
        }
        append('"')
    }

    /** 생성 중인 글: 아직 옮기지 않은 미디어는 자리표시 */
    fun pending(text: String): String {
        if (!text.contains("mbta-media:")) return text
        return pendingLink.replace(pendingImage.replace(text, "[이미지 받는 중]"), "[파일 받는 중]")
    }

    /**
     * 완성된 글의 data: 주소를 save 가 돌려준 기기 파일 주소로 바꿈 (본문·저장소에 큰 data 를 두지 않음).
     * 저장하지 못했거나 끝내 받지 못한 미디어는 조용히 빼지 않고 안내 글로 남김
     */
    fun persist(text: String, pageUrl: String = "", save: (String) -> String?): String {
        var out = text
        if (out.contains("(data:")) {
            out = dataRef.replace(out) { m -> "(" + (save(m.groupValues[1]) ?: "mbta-media:failed") + ")" }
        }
        if (!out.contains("mbta-media:")) return out
        val urlSuffix = pageUrl.trim().takeIf {
            it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
        }?.let { "($it)" }.orEmpty()
        val failedImg = "[⚠️ 표시하지 못한 이미지 — 웹에서 보기]$urlSuffix"
        val failedFile = "[⚠️ 표시하지 못한 파일 — 웹에서 보기]$urlSuffix"
        return pendingLink.replace(pendingImage.replace(out, failedImg), failedFile)
    }

    /** 같은 답인지 비교할 때: 이미지 주소(서명 URL·저장 경로)는 빼고 alt 만 남김 */
    fun compareKey(text: String): String =
        if (!text.contains("![")) text else image.replace(text) { m -> "![" + (m.groups[1] ?: m.groups[4])?.value.orEmpty() + "]" }

    /** 다른 AI 에게 넘길 때: 이 기기에서만 뜻이 있는 주소는 이름만 남김 */
    fun forPrompt(text: String): String {
        if (!text.contains("](")) return text
        val noImages = localImage.replace(text) { m -> "[이미지: ${m.groupValues[1].ifBlank { "첨부 이미지" }}]" }
        return localMediaLink.replace(noImages) { m -> "[파일: ${m.groupValues[1]}]" }
    }

    /** 본문에 이미 그림으로 보이는 주소를 뺀 글 (파일 카드를 두 번 만들지 않게) */
    fun withoutImages(text: String): String = if (!text.contains("![")) text else image.replace(text, " ")

    /** 코드 블록을 앱 내 HTML 미리보기 팝업으로 열 수 있는지 */
    fun isPreviewableHtml(lang: String, body: String): Boolean {
        val trimmed = body.trimStart()
        if (trimmed.isEmpty()) return false
        val norm = lang.trim().lowercase()
        if (norm == "html" || norm == "htm") return true
        if (norm == "svg" && trimmed.contains("<svg", ignoreCase = true)) return true
        return (norm.isBlank() || norm == "code" || norm == "xml") &&
            (trimmed.startsWith("<!doctype html", ignoreCase = true) || trimmed.startsWith("<html", ignoreCase = true))
    }

    /** HTML/SVG 코드 블록을 미리보기 WebView 에 바로 띄울 수 있는 HTML 문서로 정리 */
    fun wrapHtmlForPreview(lang: String, body: String): String {
        val trimmed = body.trimStart()
        val norm = lang.trim().lowercase()
        if (norm == "svg" && !trimmed.startsWith("<!doctype", ignoreCase = true) && !trimmed.startsWith("<html", ignoreCase = true)) {
            return """<!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><style>body{margin:0;padding:12px;display:flex;justify-content:center;align-items:center;min-height:100vh;background:#111;color:#fff;}svg{max-width:100%;height:auto;}</style></head><body>$body</body></html>"""
        }
        return body
    }

    private val aiDomains = listOf(
        "chatgpt.com", "openai.com", "oaiusercontent.com", "claude.ai", "anthropic.com",
        "claudeusercontent.com", "google.com", "googleusercontent.com"
    )

    private fun host(url: String): String =
        runCatching { java.net.URI(url).host.orEmpty().lowercase().removePrefix("[").removeSuffix("]") }.getOrDefault("")

    /** 로그인 쿠키를 보낼 AI 사이트 주소인지 (https 만) */
    fun sendsCookie(url: String): Boolean {
        if (!url.startsWith("https://", ignoreCase = true)) return false
        val h = host(url)
        return aiDomains.any { h == it || h.endsWith(".$it") }
    }

    /** 답에 적힌 주소를 자동으로 받으면 안 되는 내부망 주소인지 (주소를 읽지 못하면 막음) */
    fun isPrivateHost(url: String): Boolean {
        val h = host(url)
        if (h.isEmpty() || h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local")) return true
        if (h.contains(':')) return h == "::1" || h == "::" || h.startsWith("fe80") || h.startsWith("fc") || h.startsWith("fd") || h.startsWith("::ffff:")
        // 2130706433, 0x7f000001, 127.1 같은 다른 적기
        val parts = h.split('.')
        if (parts.all { it.startsWith("0x") || (it.isNotEmpty() && it.all(Char::isDigit)) }) {
            if (parts.size != 4 || parts.any { it.startsWith("0x") || (it.length > 1 && it.startsWith("0")) }) return true
            val a = parts[0].toInt()
            val b = parts[1].toInt()
            return a == 0 || a == 10 || a == 127 || (a == 169 && b == 254) || (a == 172 && b in 16..31) || (a == 192 && b == 168)
        }
        return false
    }
}
