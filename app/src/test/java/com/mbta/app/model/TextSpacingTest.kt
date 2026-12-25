package com.mbta.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextSpacingTest {
    private val percents = TextSpacing.LINE_MIN..TextSpacing.LINE_MAX step TextSpacing.LINE_STEP

    @Test
    fun defaultKeepsTheOriginalLookAtNormalSize() {
        for (size in listOf(9.5f, 11.5f, 15.5f)) assertEquals(24f, TextSpacing().lineHeight(24f, size, 1f), 0f)
        assertEquals(0.5f, TextSpacing().letterSpacing(0.5f, 1f), 0f)
        assertEquals(5f, TextSpacing().gap(5f, 1f), 0f)
    }

    @Test
    fun everythingGrowsAndShrinksWithTheText() {
        for (percent in percents) for (step in listOf(-8, 0, 8)) for (scale in listOf(0.7f, 1.3f, 1.8f)) for (size in listOf(11.5f, 15.5f)) {
            val s = TextSpacing(percent, step)
            assertEquals(s.lineHeight(24f, size, 1f) * scale, s.lineHeight(24f, size * scale, scale), 0.01f)
            assertEquals(s.letterSpacing(0.5f, 1f) * scale, s.letterSpacing(0.5f, scale), 0.001f)
            assertEquals(s.gap(5f, 1f) * scale, s.gap(5f, scale), 0.001f)
        }
    }

    @Test
    fun linePercentAlsoChangesTheGapBetweenParagraphs() {
        assertEquals(16.8f, TextSpacing(70).lineHeight(24f, 11.5f, 1f), 0.01f)
        assertEquals(3.5f, TextSpacing(70).gap(5f, 1f), 0.01f)
    }

    @Test
    fun narrowLinesDoNotOverlap() {
        for (size in listOf(9.5f, 11.5f, 15.5f, 20f)) {
            val heights = percents.map { TextSpacing(it).lineHeight(24f, size, 1f) }
            assertTrue(heights.toString(), heights == heights.sorted() && heights.first() >= size * 1.14f)
        }
    }

    @Test
    fun letterLabelAndSavedValuesAreLimited() {
        assertEquals(0.2f, TextSpacing(letterStep = -3).letterSpacing(0.5f, 1f), 0.001f)
        assertEquals(listOf("+2", "0", "-2"), listOf(2, 0, -2).map { TextSpacing(letterStep = it).letterLabel })
        assertEquals(TextSpacing(60, 8), TextSpacing(0, 99).limited())
        assertEquals(TextSpacing(160, -8), TextSpacing(999, -99).limited())
    }
}
