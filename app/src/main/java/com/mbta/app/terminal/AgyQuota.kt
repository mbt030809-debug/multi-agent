package com.mbta.app.terminal

import com.mbta.app.model.limitNoticeOf

/**
 * Antigravity 가 사용 한도에 걸렸을 때의 화면 (1.6.4 에서 확인).
 * 한도 문구 뒤에 "Quota limit reached" 선택 창(업그레이드·크레딧·모델 바꾸기·나중에)이 떠서 사용자를 기다림.
 */
internal object AgyQuota {
    private val menuTitle = Regex("""^quota limit reached\b""", RegexOption.IGNORE_CASE)
    private val menuOption = Regex("""wait until quota resets|use ai credits""", RegexOption.IGNORE_CASE)
    private val message = Regex("""you've reached your .{0,60}quota limit""", RegexOption.IGNORE_CASE)
    private val sentPrompt = Regex("""^>\s+\S""")
    private val resetTime = Regex("""resets\s+(?:at\s+)?((?:[A-Za-z]{3,9}\s+\d{1,2},?\s+(?:at\s+)?)?\d{1,2}:\d{2}\s*[AP]M)""", RegexOption.IGNORE_CASE)

    /** 한도 선택 창이 떠 있으면 안내 글, 아니면 null */
    fun menuNotice(lines: List<String>): String? {
        val screen = lines.map { it.trim() }
        val title = screen.indexOfLast { menuTitle.containsMatchIn(it) }
        if (title < 0 || screen.drop(title + 1).none { menuOption.containsMatchIn(it) }) return null
        return noticeOf(screen)
    }

    /** 창 없이 한도 문구만 남았으면 안내 글. 앞선 글에 대한 문구(그 뒤에 보낸 글이 있음)는 세지 않음 */
    fun messageNotice(lines: List<String>): String? {
        val screen = lines.map { it.trim() }
        val at = screen.indexOfLast { message.containsMatchIn(it) }
        if (at < 0 || screen.drop(at + 1).any { sentPrompt.containsMatchIn(it) }) return null
        return noticeOf(screen.drop(at))
    }

    // 앱이 CLI 에 시간대를 넘기지 않아 agy 는 UTC 로 적음
    private fun noticeOf(screen: List<String>): String? {
        val reset = screen.asReversed().firstNotNullOfOrNull { resetTime.find(it)?.groupValues?.get(1) }
        return limitNoticeOf("Antigravity quota limit reached." + if (reset == null) "" else " Resets $reset (UTC)")
    }
}
