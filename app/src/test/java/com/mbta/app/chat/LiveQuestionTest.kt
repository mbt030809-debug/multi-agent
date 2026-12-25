package com.mbta.app.chat

import com.mbta.app.model.ChatMessage
import com.mbta.app.model.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 웹·CLI 의 질문과 권한 확인을 대화 안의 A2UI 카드로 보이고, 카드에서 답을 꺼냄 */
class LiveQuestionTest {

    private val two = """{"questions":[
        {"question":"어느 색?","options":[{"label":"빨강","description":"밝음"},{"label":"파랑"}],"multiSelect":false},
        {"question":"무엇을 넣을까?","options":["치즈","버섯","올리브"],"multiSelect":true}]}"""

    private fun ai(text: String, id: String = "m1") = ChatMessage(id = id, role = MessageRole.ASSISTANT, content = text)
    private fun cli(json: String = two) = LiveQuestion.of(null, json, null)!!
    private fun web(json: String) = LiveQuestion.of(json, null, null)!!

    /** 카드를 앱의 파서로 읽어, 사용자가 고른 것처럼 값을 넣은 모델 */
    private fun filled(q: LiveQuestion, vararg values: Pair<String, Any?>): Map<String, Any?> {
        val model = LinkedHashMap(A2UiParser.parse(q.card())!!.initialData)
        values.forEach { (k, v) -> A2UiParser.setPath(model, "/$k", v) }
        return model
    }

    private fun blocked(q: LiveQuestion, model: Map<String, Any?>) =
        A2UiFunctions.failure(A2UiParser.parse(q.card())!!.components["send"]!!.checks, model)

    @Test
    fun allCliQuestionsAreOnOneCardAndSentTogether() {
        val q = cli()
        val card = A2UiParser.parse(q.card())!!
        assertEquals(listOf("title0", "pick0", "custom0", "title1", "pick1", "custom1", "buttons"), card.components["root"]!!.children)
        assertEquals(listOf("빨강 — 밝음", "파랑"), card.components["pick0"]!!.options.map { A2UiParser.resolveString(it.label, emptyMap()) })
        assertEquals(listOf("mutuallyExclusive", "multipleSelection"), listOf("pick0", "pick1").map { card.components[it]!!.variant })
        // 버튼이 고르기로 바뀌지 않음 (질문마다 버튼이 있는 카드가 아님)
        assertTrue(A2UiQuestions.of(card).isEmpty())
        assertEquals(
            "▪ 어느 색?\n→ 파랑\n\n▪ 무엇을 넣을까?\n→ 선택:\n1. 치즈\n2. 올리브\n\n얇게",
            q.answer(filled(q, "pick0" to listOf("1"), "pick1" to listOf("2", "0"), "custom1" to " 얇게 "))!!.text
        )
    }

    @Test
    fun cardCannotBeSentUntilEveryQuestionIsAnswered() {
        val q = cli()
        val half = filled(q, "pick0" to listOf("0"))
        assertEquals("질문에 모두 답하면 보낼 수 있습니다", blocked(q, half))
        assertNull(q.answer(half))
        assertEquals("질문에 모두 답하면 보낼 수 있습니다", blocked(q, filled(q, "pick0" to listOf("0"), "custom1" to "  ")))
        val done = filled(q, "custom0" to "/초록", "pick1" to listOf("1"))
        assertNull(blocked(q, done))
        // 명령처럼 시작하는 답도 질문과 함께 가므로 CLI 의 명령이 되지 않음
        assertTrue(q.answer(done)!!.text.startsWith("▪ 어느 색?\n→ /초록"))
    }

    @Test
    fun webAnswerCarriesIndicesAndTypedTextReplacesASingleChoice() {
        val single = web("""{"web":true,"questions":[{"question":"색?","options":["빨강","파랑"],"multiSelect":false}]}""")
        assertEquals(LiveQuestion.Answer(listOf(1), "", "▪ 색?\n→ 파랑"), single.answer(filled(single, "pick0" to listOf("1"))))
        assertEquals(LiveQuestion.Answer(emptyList(), "초록", "▪ 색?\n→ 초록"), single.answer(filled(single, "pick0" to listOf("1"), "custom0" to "초록")))
        val multi = web("""{"web":true,"questions":[{"question":"색?","options":["빨강","파랑"],"multiSelect":true}]}""")
        assertEquals(listOf(0, 1) to "초록", multi.answer(filled(multi, "pick0" to listOf("1", "0"), "custom0" to "초록"))!!.let { it.indices to it.custom })
    }

    @Test
    fun webShowsOneQuestionAtATimeAndNextOneGetsItsOwnCard() {
        val q = web(two.replaceFirst("{", "{\"web\":true,"))
        assertEquals(1, q.questions.size)
        // 안내는 제목과 따로 둠: 웹은 질문이 화면과 글자까지 같아야 답을 받음
        assertEquals("어느 색?", q.questions[0].title)
        assertTrue(A2UiParser.resolveString(A2UiParser.parse(q.card())!!.components["note0"]!!.text, emptyMap()).contains("추가 질문 1개"))
        assertFalse(q.key == web("""{"web":true,"question":"다음?","options":["a","b"]}""").key)
        assertEquals(q.key, web(two.replaceFirst("{", "{\"web\":true,")).key)
    }

    @Test
    fun permissionCardHasOneButtonPerChoice() {
        val q = web("""{"web":true,"permission":true,"question":"파일을 지울까요?","options":["허용","허용 안 함"]}""")
        assertTrue(q.isPermission)
        val card = A2UiParser.parse(q.card())!!
        val buttons = card.components["buttons"]!!.children.map { card.components[it]!! }
        assertEquals(listOf("primary", "secondary"), buttons.map { it.variant })
        assertEquals(listOf(LiveQuestion.PICK to "0", LiveQuestion.PICK to "1"), buttons.map { it.action!!.name to A2UiParser.resolveString(it.action!!.context["index"], emptyMap()) })
        assertTrue(LiveQuestion.isDeny("허용 안 함") && !LiveQuestion.isApprove("허용 안 함") && LiveQuestion.isApprove("항상 허용"))
    }

    @Test
    fun permissionIsReadFromTheEndOfTheAnswerOnly() {
        val q = LiveQuestion.of(null, null, ai("rm -rf build 를 실행합니다.\n이 작업을 허용할까요?"))!!
        assertEquals(listOf("허용", "항상 허용", "거부"), q.questions[0].options)
        assertEquals("text m1", q.key)
        assertNull(LiveQuestion.of(null, null, ai("이 권한은 허용 목록에 있습니다. 더 도와드릴까요?")))
        assertNull(LiveQuestion.of(null, null, ai("- 이 작업을 허용할까요?")))
        assertNull(LiveQuestion.of(null, null, ai("이 작업을 허용할까요?").copy(isError = true)))
        assertNull(LiveQuestion.of(null, null, ai("이 작업을 허용할까요?").copy(role = MessageRole.USER)))
    }

    @Test
    fun answersThatCarryTheirOwnCardDoNotGetASecondOne() {
        val ask = "<<ASK>>{\"question\":\"q\",\"options\":[\"a\",\"b\"]}<</ASK>>"
        assertNull(LiveQuestion.of(null, null, ai("이 작업을 허용할까요?\n$ask")))
        val a2ui = "```a2ui\n{\"version\":\"v1.0\",\"createSurface\":{\"surfaceId\":\"s\",\"components\":[{\"id\":\"root\",\"component\":\"Text\",\"text\":\"t\"}]}}\n```"
        assertNull(LiveQuestion.of(null, null, ai("$a2ui\n이 작업을 허용할까요?")))
        assertNull(LiveQuestion.of(null, null, null))
    }

    @Test
    fun cliQuestionWithoutOptionsCanStillBeAnswered() {
        val q = cli("""{"questions":[{"question":"이름은?","options":[]}]}""")
        assertNull(A2UiParser.parse(q.card())!!.components["pick0"])
        assertEquals("고르거나 직접 입력하면 보낼 수 있습니다", blocked(q, emptyMap()))
        assertEquals("▪ 이름은?\n→ 봉봉", q.answer(filled(q, "custom0" to "봉봉"))!!.text)
    }

    @Test
    fun selectionTypeComesFromQuestionCard() {
        fun parsed(extra: String) = parseAskMarker("<<ASK>>{\"question\":\"q\",\"options\":[\"a\",\"b\"]$extra}<</ASK>>")!!.multiSelect
        assertEquals(listOf(false, true, true), listOf(",\"multiSelect\":false", ",\"multiSelect\":true", "").map(::parsed))
        assertTrue(parseAskQuestions("<<ASK>>{\"question\":\"q\",\"options\":[\"a\"]}<</ASK>>").isEmpty())
    }

    @Test
    fun proseMentioningAskTagDoesNotSwallowReplyOrBreakQuestionCard() {
        val msg = "설명입니다. (현재 앱의 `<<ASK>>` 선택지 카드를 확장합니다.)\n\n어떤 형태로 할까요?\n\n" +
            "<<ASK>>{\"question\":\"선택\",\"multiSelect\":false,\"options\":[\"옵션1\",\"옵션2\"]}<</ASK>>"
        val stripped = com.mbta.app.agent.stripAskMarker(msg)
        assertTrue(stripped.contains("`<<ASK>>` 선택지 카드를 확장합니다.") && stripped.contains("어떤 형태로 할까요?"))
        assertFalse(stripped.contains("<</ASK>>"))
        val parsed = parseAskMarker(msg)!!
        assertEquals("선택" to listOf("옵션1", "옵션2"), parsed.title to parsed.options)
    }
}
