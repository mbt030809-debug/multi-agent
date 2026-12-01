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
    fun otherQuestionsAreKeyedByMessageOnly() {
        assertEquals("m1", card("진행할까요?", false).dismissKey("m1"))
    }
}
