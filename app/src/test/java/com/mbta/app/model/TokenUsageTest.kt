package com.mbta.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TokenUsageTest {
    @Test
    fun 직접_정한_한도에서_남은_비율을_0에서_100으로_계산한다() {
        assertEquals(75.0, customRemainingPercent(1000L, 250L)!!, 0.001)
        assertEquals(0.0, customRemainingPercent(1000L, 5000L)!!, 0.001)
    }

    @Test
    fun 한도가_없거나_0_이하면_null() {
        assertNull(customRemainingPercent(null, 10L))
        assertNull(customRemainingPercent(0L, 10L))
    }
}
