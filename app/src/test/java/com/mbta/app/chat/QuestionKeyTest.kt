package com.mbta.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class QuestionKeyTest {
    private fun card(title: String, web: Boolean) = DetectedQuestion(title = title, options = listOf("예", "아니요"), webCard = web)

    @Test
    fun nextWebQuestionInSameMessageIsNotHidden() {
        assertNotEquals(card("첫 질문", true).dismissKey("m1"), card("둘째 질문", true).dismissKey("m1"))
    }

    @Test
    fun sameWebQuestionStaysHidden() {
        assertEquals(card("첫 질문", true).dismissKey("m1"), card("첫 질문", true).dismissKey("m1"))
    }

    @Test
    fun singleSelectKeepsOnlyOneChoice() {
        assertEquals(setOf(1), toggleChoice(setOf(0), 1, multiSelect = false))
        assertEquals(emptySet<Int>(), toggleChoice(setOf(1), 1, multiSelect = false))
        assertEquals(setOf(0, 1), toggleChoice(setOf(0), 1, multiSelect = true))
    }

    @Test
    fun selectionTypeComesFromQuestionCard() {
        fun parsed(extra: String) = parseAskMarker("<<ASK>>{\"question\":\"q\",\"options\":[\"a\",\"b\"]$extra}<</ASK>>")!!.multiSelect
        assertEquals(false, parsed(",\"multiSelect\":false"))
        assertEquals(true, parsed(",\"multiSelect\":true"))
        assertEquals(true, parsed(""))
    }

    @Test
    fun otherQuestionsAreKeyedByMessageOnly() {
        assertEquals("m1", card("진행할까요?", false).dismissKey("m1"))
    }

    @Test
    fun backtickedAndLinkedOptionLabelsArePreserved() {
        val text = """
            어느 작업을 진행할까요?
            1. `README.md` 현행화 (`0.8.71-test46`)
            2. [AI_DISPLAY.md](file:///sdcard/AI_DISPLAY.md) 점검
        """.trimIndent()
        val detected = detectQuestionPrompt(text)!!
        assertEquals(
            listOf("README.md 현행화 (0.8.71-test46)", "AI_DISPLAY.md 점검"),
            detected.options
        )
    }
}
