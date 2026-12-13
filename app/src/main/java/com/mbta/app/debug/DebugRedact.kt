package com.mbta.app.debug

/**
 * 진단 출력에서 비밀과 개인 내용을 가리는 순수 함수. 토큰·키·쿠키·이메일은 가리고, 대화 글은 앞 몇 글자와 길이만 남긴다.
 */
object DebugRedact {
    private const val MASK = "‹가림›"
    private val patterns = listOf(
        Regex("""github_pat_[A-Za-z0-9_]+"""),
        Regex("""\bgh[pousr]_[A-Za-z0-9]{16,}"""),
        Regex("""\bsk-[A-Za-z0-9_\-]{8,}"""),
        Regex("""\bAIza[0-9A-Za-z_\-]{16,}"""),
        Regex("""(?i)\b(bearer|basic)\s+[A-Za-z0-9._~+/=\-]{8,}"""),
        Regex("""(?i)\b(token|api[_-]?key|secret|passwd|password|cookie|authorization|set-cookie)\b\s*[:=]\s*\S+"""),
        Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}"""),
        Regex("""[A-Za-z0-9+/_\-]{32,}={0,2}""")
    )

    /** 비밀로 보이는 부분을 가린 글 (길이는 줄이지 않음) */
    fun scrub(text: String): String = patterns.fold(text) { acc, re -> re.replace(acc, MASK) }

    /** 한 줄로 만들고 비밀을 가린 뒤 [max] 글자까지 */
    fun line(text: String, max: Int = 160): String =
        scrub(text.replace(Regex("""\s+"""), " ").trim()).take(max)

    /** 대화 글: 앞 [head] 글자와 전체 길이만. 앞 글자에도 비밀 가림을 적용 */
    fun preview(text: String, head: Int = 6): String =
        "${scrub(text.take(head)).replace(Regex("""\s+"""), " ")}…(${text.length}자)"

    /** 제목: 비밀을 가리고 짧게 */
    fun title(text: String, max: Int = 24): String = line(text, max)
}
