package com.mbta.app.ui

import com.mbta.app.model.A2UiDensity
import org.junit.Assert.assertTrue
import org.junit.Test

class A2UiDensityTest {

    @Test
    fun compactIsTighterThanNormalAndNormalIsTighterThanRelaxed() {
        val compact = a2uiSpacingFor(A2UiDensity.COMPACT)
        val normal = a2uiSpacingFor(A2UiDensity.NORMAL)
        val relaxed = a2uiSpacingFor(A2UiDensity.RELAXED)

        assertTrue(compact.outerH < normal.outerH && normal.outerH < relaxed.outerH)
        assertTrue(compact.outerV < normal.outerV && normal.outerV < relaxed.outerV)
        assertTrue(compact.columnGap < normal.columnGap && normal.columnGap < relaxed.columnGap)
        assertTrue(compact.rowGap < normal.rowGap && normal.rowGap < relaxed.rowGap)
        assertTrue(compact.cardPad < normal.cardPad && normal.cardPad < relaxed.cardPad)
        assertTrue(compact.buttonPadV < normal.buttonPadV && normal.buttonPadV < relaxed.buttonPadV)
        assertTrue(compact.buttonMinHeight < normal.buttonMinHeight && normal.buttonMinHeight < relaxed.buttonMinHeight)
        assertTrue(compact.minTouchSize < normal.minTouchSize && normal.minTouchSize < relaxed.minTouchSize)
    }
}
