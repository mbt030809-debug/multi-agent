package com.mbta.app.webview

import com.mbta.app.webview.WebRefreshPolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class WebRefreshPolicyTest {
    private fun decide(
        exists: Boolean = true,
        loaded: Boolean = true,
        failed: Boolean = false,
        loadedAgoMs: Long = 60_000L,
        busy: Boolean = false,
        hasQuestion: Boolean = false
    ) = WebRefreshPolicy.decide(exists, loaded, failed, loadedAgoMs, busy, hasQuestion)

    @Test
    fun reloadsAnIdlePage() = assertEquals(Action.RELOAD, decide())

    @Test
    fun createsMissingWindow() = assertEquals(Action.CREATE, decide(exists = false))

    @Test
    fun neverReloadsWhileBusyOrAsking() {
        assertEquals(Action.KEEP, decide(busy = true))
        assertEquals(Action.KEEP, decide(hasQuestion = true))
        assertEquals(Action.KEEP, decide(busy = true, failed = true))
    }

    @Test
    fun waitsForPageThatIsStillLoading() = assertEquals(Action.WAIT, decide(loaded = false))

    @Test
    fun retriesFailedPage() = assertEquals(Action.RELOAD, decide(loaded = false, failed = true))

    @Test
    fun keepsPageThatJustLoaded() = assertEquals(Action.KEEP, decide(loadedAgoMs = 1_000L))
}
