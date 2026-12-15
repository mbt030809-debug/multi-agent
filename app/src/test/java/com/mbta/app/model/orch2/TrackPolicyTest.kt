package com.mbta.app.model.orch2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackPolicyTest {
    @Test
    fun smallSingleWorkerWithoutContractUsesFastTrack() {
        val track = decideTrack(TrackInput(estimatedFiles = 2, workerCount = 1))
        assertEquals(OrchTrack.FAST, track)
    }

    @Test
    fun moreThanTwoFilesOrMultipleWorkersOrSharedResourceUsesFullTrack() {
        assertEquals(OrchTrack.FULL, decideTrack(TrackInput(estimatedFiles = 3)))
        assertEquals(OrchTrack.FULL, decideTrack(TrackInput(estimatedFiles = 1, workerCount = 2)))
        assertEquals(OrchTrack.FULL, decideTrack(TrackInput(estimatedFiles = 1, touchesSharedContract = true)))
        assertEquals(OrchTrack.FULL, decideTrack(TrackInput(estimatedFiles = 1, hasOverlappingScope = true)))
        assertEquals(OrchTrack.FULL, decideTrack(TrackInput(estimatedFiles = 1, usesSharedResource = true)))
    }

    @Test
    fun escalateToFullOnlyWhenCurrentlyFast() {
        assertTrue(shouldEscalateToFull(OrchTrack.FAST, touchedContract = true, changeRequested = false))
        assertTrue(shouldEscalateToFull(OrchTrack.FAST, touchedContract = false, changeRequested = true))
        assertFalse(shouldEscalateToFull(OrchTrack.FAST, touchedContract = false, changeRequested = false))
        assertFalse(shouldEscalateToFull(OrchTrack.FULL, touchedContract = true, changeRequested = true))
    }
}
