package com.mbta.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrchV2BoardPanelTest {

    private fun doneLane(id: String = "t1", title: String = "작업 1") = OrchV2LaneUi(
        id = id,
        title = title,
        stateName = "DONE",
        trackName = "FAST",
        generation = 1,
        attempts = 1,
        maxAttempts = 3,
        spentTokens = 1000L,
        budgetTokens = 100_000L,
        unreadInbox = 0,
        contractId = null,
        contractHash = null,
        pendingStep = null,
        isMerging = false,
    )

    @Test
    fun resolveS2Mode_모든레인이_완료돼도_메인이_응답작성중이면_SUMMARIZING이다() {
        val summarizing = OrchV2BoardUi(
            lanes = listOf(doneLane()),
            mainBusy = true,
            mainPhase = "최종 답변 작성 중…",
        )
        assertEquals(S2Mode.SUMMARIZING, resolveS2Mode(summarizing))
        assertTrue(shouldShowOrchBoard(summarizing))

        val finished = summarizing.copy(mainBusy = false, mainPhase = "")
        assertEquals(S2Mode.ALL_DONE, resolveS2Mode(finished))

        val idle = OrchV2BoardUi(lanes = emptyList(), mainBusy = false)
        assertEquals(S2Mode.IDLE, resolveS2Mode(idle))
        assertFalse(shouldShowOrchBoard(idle))
    }
}
