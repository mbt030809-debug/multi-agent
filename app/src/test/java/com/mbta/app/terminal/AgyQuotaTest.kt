package com.mbta.app.terminal

import com.mbta.app.model.FailureKind
import com.mbta.app.model.classifyFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgyQuotaTest {
    private val rule = "─".repeat(120)

    /** agy 1.6.4 에서 한도에 걸렸을 때의 실제 화면 */
    private val message = listOf(
        "> hi",
        "⚠ You've reached your Google AI Pro quota limit. Resets Dec 27 at 10:43 AM.",
        "You can upgrade to a Google AI Ultra plan to receive higher rate limits.",
        "Upgrade to AI Ultra:",
        "https://antigravity.google/g1-upgrade?utm_campaign=argon_cli_limit",
    )
    private val menu = message + listOf(
        rule, ">", rule,
        "Antigravity CLI  quota limit reached",
        "Quota limit reached  (Google AI Pro)",
        "",
        "> Upgrade to AI Ultra",
        "  You can upgrade to a Google AI Ultra plan to receive higher rate limits.",
        "  Use AI credits",
        "  Use existing AI credits when plan quota runs out",
        "  Switch model",
        "  Continue with another available model (/model)",
        "  Not now",
        "  Wait until quota resets Dec 27 at 10:43 AM",
        "",
        "Keyboard: ↑/↓ Navigate  enter Select  esc Close",
    )

    @Test
    fun 한도_창이_뜨면_이유와_풀리는_시각을_돌려준다() {
        val notice = AgyQuota.menuNotice(menu)
        assertNotNull(notice)
        assertTrue(notice!!, notice.contains("사용 한도 초과") && notice.contains("Dec 27 at 10:43 AM (UTC)"))
        assertEquals(FailureKind.LIMIT_WAIT, classifyFailure(notice))
        // 앱은 이 화면을 선택 창으로 보고 사용자를 기다렸음
        assertNotNull(CliTuiParser.detectInteractiveOverlay(menu))
    }

    @Test
    fun 창이_없으면_마지막_글에_대한_문구만_센다() {
        val idle = message + listOf(rule, ">", rule, "? for shortcuts")
        assertNull(AgyQuota.menuNotice(idle))
        assertNotNull(AgyQuota.messageNotice(idle))
        assertNull(AgyQuota.messageNotice(message + listOf("> 다시 해 줘", "완료했습니다", rule, ">", rule)))
    }

    @Test
    fun 한도를_말하는_보통_답은_한도로_보지_않는다() {
        val answer = listOf("> 설명해 줘", "quota limit reached 오류는 한도가 찼을 때 나옵니다.", rule, ">", rule, "? for shortcuts")
        assertNull(AgyQuota.menuNotice(answer))
        assertNull(AgyQuota.messageNotice(answer))
    }
}
