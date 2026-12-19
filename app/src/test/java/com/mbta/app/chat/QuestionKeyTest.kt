package com.mbta.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
    fun cliQuestionsInOneMessageHaveDifferentKeys() {
        fun cli(title: String) = card(title, false).copy(cliCard = true)
        assertNotEquals(cli("첫 질문").dismissKey("m1"), cli("둘째 질문").dismissKey("m1"))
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

    @Test
    fun bulletedChoicesDoNotTriggerYesNoConfirmation() {
        val text = """
            원하시면 아래를 고쳐 드릴 수 있습니다:
            - mbta-bridge.py에서 즉시 읽도록 변경
            - SessionPane.kt에서 미리 받아 두기
            - 스킬 폴더 연결

            어디까지 적용해 드릴까요?
        """.trimIndent()
        assertEquals(null, detectQuestionPrompt(text))
    }

    private val three = "<<ASK>>{\"questions\":[" +
        "{\"question\":\"첫째?\",\"options\":[\"a\",\"b\"],\"multiSelect\":false}," +
        "{\"question\":\"둘째?\",\"options\":[\"c\",\"d\"]}," +
        "{\"question\":\"셋째?\",\"options\":[\"e\",\"f\"]}]}<</ASK>>"

    @Test
    fun severalQuestionsAreAskedOneByOneInOrder() {
        val q0 = parseAskMarker(three)!!
        val q1 = parseAskMarker(three, 1)!!
        val q2 = parseAskMarker(three, 2)!!
        assertEquals(listOf("(1/3) 첫째?", "(2/3) 둘째?", "(3/3) 셋째?"), listOf(q0.title, q1.title, q2.title))
        assertEquals(listOf(0, 1, 2), listOf(q0.step, q1.step, q2.step))
        assertEquals(3, q0.total)
        assertEquals(listOf("c", "d"), q1.options)
        assertEquals(false, q0.multiSelect)
        // 범위를 넘어서도 마지막 질문에서 멈춤
        assertEquals(2, parseAskMarker(three, 9)!!.step)
    }

    @Test
    fun eachStepOfSeveralQuestionsHasItsOwnKeySoTheAnswerBoxResets() {
        val keys = (0..2).map { parseAskMarker(three, it)!!.dismissKey("m1") }
        assertEquals(3, keys.toSet().size)
        assertTrue(keys.all { it.startsWith("m1") })
    }

    @Test
    fun singleQuestionKeepsOldBehaviourAndWebCardsStayOneQuestion() {
        val one = parseAskMarker("<<ASK>>{\"question\":\"q\",\"options\":[\"a\",\"b\"]}<</ASK>>")!!
        assertEquals(1, one.total)
        assertEquals("q", one.title)
        assertEquals("m1", one.dismissKey("m1"))
        val web = parseAskMarker(three.replace("{\"questions\"", "{\"web\":true,\"questions\""))!!
        assertEquals(1, web.total)
        assertTrue(web.title.contains("추가 질문 2개"))
    }

    @Test
    fun proseMentioningAskTagDoesNotSwallowReplyOrBreakQuestionCard() {
        val msg = "설명입니다. (현재 앱의 `<<ASK>>` 선택지 카드를 확장합니다.)\n\n어떤 형태로 할까요?\n\n" +
            "<<ASK>>{\"question\":\"선택\",\"multiSelect\":false,\"options\":[\"옵션1\",\"옵션2\"]}<</ASK>>"
        val stripped = com.mbta.app.agent.stripAskMarker(msg)
        assertTrue(stripped.contains("`<<ASK>>` 선택지 카드를 확장합니다."))
        assertTrue(stripped.contains("어떤 형태로 할까요?"))
        assertFalse(stripped.contains("<</ASK>>"))
        val parsed = parseAskMarker(msg)!!
        assertEquals("선택", parsed.title)
        assertEquals(listOf("옵션1", "옵션2"), parsed.options)
    }
}
