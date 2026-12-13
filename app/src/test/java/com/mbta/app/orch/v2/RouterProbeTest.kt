package com.mbta.app.orch.v2

import com.mbta.app.chat.v2.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RouterProbeTest {
    private fun row(exp: Route, got: Route, ms: Long, parsed: Boolean = true) = ProbeRow(exp, got, 0.9, ms, parsed)

    @Test
    fun percentileIsNearestRank() {
        val v = (1L..10L).toList()
        assertEquals(5L, percentileMs(v, 0.5))
        assertEquals(10L, percentileMs(v, 0.95))
        assertEquals(1L, percentileMs(v, 0.0))
        assertEquals(0L, percentileMs(emptyList(), 0.5))
    }

    @Test
    fun summaryComputesRatesAndTimes() {
        val rows = listOf(
            row(Route.NEW, Route.NEW, 100),
            row(Route.CHAT, Route.NEW, 200),
            row(Route.ACK, Route.ACK, 300, parsed = false),
            row(Route.FOLLOW, Route.FOLLOW, 400),
        )
        val s = summarizeProbe(rows)
        assertEquals(4, s.count)
        assertEquals(200L, s.p50Ms)
        assertEquals(400L, s.p95Ms)
        assertEquals(0.75, s.parseRate, 1e-9)
        assertEquals(0.75, s.accuracy, 1e-9)
    }

    @Test
    fun emptySummaryIsZero() {
        assertEquals(0, summarizeProbe(emptyList()).count)
    }

    @Test
    fun probeExamplesHaveAtLeastSixPerRouteExceptChatAndAllRoutesPresent() {
        val counts = ROUTER_PROBE_EXAMPLES.groupingBy { it.expected }.eachCount()
        Route.values().forEach { assertTrue("$it 예문", (counts[it] ?: 0) >= 6) }
        assertEquals(30, ROUTER_PROBE_EXAMPLES.size)
    }
}
