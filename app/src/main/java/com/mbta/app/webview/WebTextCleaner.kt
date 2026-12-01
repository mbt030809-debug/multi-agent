package com.mbta.app.webview

/**
 * 웹에서 읽은 글에서 글이 아닌 것(아이콘 글꼴 글자, 아이콘이 낱자 한자로 읽힌 줄)만 뺌.
 * 진행 표시·시간 표시·겹친 복사본은 읽을 때 화면 구조로 빼야 함 (HeadlessWebBridge 의 ROW_TEXT_JS).
 * 글의 모양을 보고 줄이나 문단을 지우면 같은 모양의 실제 답이 사라지므로 하지 않음
 */
internal object WebTextCleaner {
    private val puaRegex = Regex("[\\uE000-\\uF8FF]")
    private val loneIdeographLine = Regex("^\\s*[\\u4E00-\\u9FFF]\\s*$")

    fun clean(raw: String): String =
        raw.replace(puaRegex, "").lines()
            .filterNot { loneIdeographLine.matches(it) }
            .joinToString("\n")
            .trim()
}
