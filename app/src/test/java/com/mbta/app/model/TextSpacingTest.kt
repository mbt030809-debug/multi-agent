package com.mbta.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextSpacingTest {

    @Test
    fun defaultKeepsTheOriginalLookAtEveryZoom() {
        for (size in listOf(8f, 11.5f, 20.7f, 28f)) assertEquals(24f, TextSpacing().lineHeight(24f, size), 0f)
        assertEquals(0f, TextSpacing().extraLetter, 0f)
    }

    @Test
    fun lineHeightFollowsThePercentWithoutOverlapping() {
        assertEquals(14.4f, TextSpacing(60).lineHeight(24f, 11.5f), 0.01f)
        assertEquals(38.4f, TextSpacing(160).lineHeight(24f, 11.5f), 0.01f)
        // 1.8배로 확대한 글: 60% 라도 글자보다 낮아지지 않음
        assertEquals(23.8f, TextSpacing(60).lineHeight(24f, 20.7f), 0.01f)
        // 좁힐수록 넓어지는 일이 없음
        for (size in listOf(8f, 11.5f, 20.7f, 28f)) {
            val heights = (TextSpacing.LINE_MIN..TextSpacing.LINE_MAX step TextSpacing.LINE_STEP).map { TextSpacing(it).lineHeight(24f, size) }
            assertTrue(heights.toString(), heights == heights.sorted())
        }
    }

    @Test
    fun letterStepIsATenthAndSavedValuesAreLimited() {
        assertEquals(-0.3f, TextSpacing(letterStep = -3).extraLetter, 0.001f)
        assertEquals(listOf("+2", "0", "-2"), listOf(2, 0, -2).map { TextSpacing(letterStep = it).letterLabel })
        assertEquals(TextSpacing(60, 8), TextSpacing(0, 99).limited())
        assertEquals(TextSpacing(160, -8), TextSpacing(999, -99).limited())
    }
}
