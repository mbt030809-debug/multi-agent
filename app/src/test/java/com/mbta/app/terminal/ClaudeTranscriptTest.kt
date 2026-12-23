package com.mbta.app.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClaudeTranscriptTest {

    private fun user(text: String) = """{"type":"user","message":{"role":"user","content":"$text"}}"""

    private fun answer(id: String, block: String, stop: String) =
        """{"type":"assistant","message":{"id":"$id","model":"claude-test","stop_reason":"$stop","content":[$block],"usage":{"input_tokens":2,"cache_read_input_tokens":3,"output_tokens":5}}}"""

    private fun text(value: String) = """{"type":"text","text":"$value"}"""

    @Test
    fun parseTurn_keepsMarkdownAndSeparatesToolLog() {
        val turn = ClaudeTranscript.parseTurn(
            listOf(
                user("고쳐 줘"),
                answer("m1", text("먼저 볼게요"), "tool_use"),
                answer("m1", """{"type":"tool_use","name":"Bash","input":{"command":"ls\n-al"}}""", "tool_use"),
                """{"type":"user","message":{"content":[{"type":"tool_result","content":"ok"}]}}""",
                answer("m2", text("## 결과\n\n- 끝"), "end_turn")
            )
        )
        assertTrue(turn.done)
        assertEquals("## 결과\n\n- 끝", turn.text)
        assertEquals("💬 먼저 볼게요", turn.log.first())
        assertEquals(2, turn.log.size)
        assertTrue(turn.log[1].startsWith("Bash(ls"))
        assertEquals("claude-test", turn.model)
        // 같은 메시지 ID 의 사용량은 한 번만 셈
        assertEquals(10, turn.inputTokens)
        assertEquals(10, turn.outputTokens)
    }

    @Test
    fun parseTurn_thinkingOnlyRecordAndSidechainDoNotEndTurn() {
        val turn = ClaudeTranscript.parseTurn(
            listOf(
                user("질문"),
                answer("m1", """{"type":"thinking","thinking":"..."}""", "end_turn"),
                """{"type":"assistant","isSidechain":true,"message":{"id":"s","stop_reason":"end_turn","content":[{"type":"text","text":"서브"}]}}""",
                "잘린 줄 {"
            )
        )
        assertFalse(turn.done)
        assertEquals("", turn.text)
    }

    @Test
    fun parseTurn_interruptAndApiError() {
        assertTrue(ClaudeTranscript.parseTurn(listOf(user("a"), user("[Request interrupted by user]"))).done)
        val failed = ClaudeTranscript.parseTurn(
            listOf("""{"type":"assistant","isApiErrorMessage":true,"message":{"id":"e","model":"<synthetic>","content":[{"type":"text","text":"한도 초과"}]}}""")
        )
        assertTrue(failed.done)
        assertTrue(failed.isError)
        assertEquals("", failed.model)
    }

    @Test
    fun parseTurn_localCommandOutputIsTheAnswer() {
        val turn = ClaudeTranscript.parseTurn(
            listOf("""{"type":"system","subtype":"local_command","content":"<local-command-stdout>비용 0</local-command-stdout>"}""")
        )
        assertTrue(turn.done)
        assertEquals("비용 0", turn.text)
    }

    @Test
    fun parseTurn_keepsTextBeforeQuestionInTheBody() {
        val turn = ClaudeTranscript.parseTurn(
            listOf(
                user("물어봐"),
                answer("m1", text("먼저 설명"), "tool_use"),
                answer("m1", """{"type":"tool_use","id":"q1","name":"AskUserQuestion","input":{"questions":[]}}""", "tool_use")
            )
        )
        assertEquals("먼저 설명", turn.text)
        assertTrue(turn.log.isEmpty())
    }

    @Test
    fun parseTurn_reportsQuestionUntilItIsAnswered() {
        val asked = listOf(
            user("물어봐"),
            answer("m1", """{"type":"tool_use","id":"q1","name":"AskUserQuestion","input":{"questions":[{"question":"색?","options":[{"label":"빨강"},{"label":"파랑"}]}]}}""", "tool_use")
        )
        assertTrue(ClaudeTranscript.parseTurn(asked).question!!.contains("빨강"))
        val closed = asked + """{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"q1","content":"rejected"}]}}"""
        assertEquals(null, ClaudeTranscript.parseTurn(closed).question)
    }

    private val ask = """{"type":"tool_use","id":"q1","name":"AskUserQuestion","input":{"questions":[]}}"""
    private val bash = """{"type":"tool_use","name":"Bash","input":{"command":"ls"}}"""
    private val rejected = """{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"q1","content":"rejected"}]}}"""

    @Test
    fun parseTurn_raisesAnswerBuriedByToolsBeforeQuestion() {
        val turn = ClaudeTranscript.parseTurn(
            listOf(
                user("비교해"),
                answer("m1", text("파일을 봅니다"), "tool_use"),
                answer("m1", bash, "tool_use"),
                answer("m2", text("## 비교\\n\\n- 가\\n- 나"), "tool_use"),
                answer("m2", bash, "tool_use"),
                answer("m3", text("골라 주세요"), "tool_use"),
                answer("m3", ask, "tool_use")
            )
        )
        assertEquals("## 비교\n\n- 가\n- 나\n\n골라 주세요", turn.text)
        assertEquals(listOf("💬 파일을 봅니다", "Bash(ls)", "Bash(ls)"), turn.log)
    }

    @Test
    fun parseTurn_raisesNearestShortTextWhenOnlyToolsPrecedeQuestion() {
        val turn = ClaudeTranscript.parseTurn(
            listOf(user("해"), answer("m1", text("먼저"), "tool_use"), answer("m1", bash, "tool_use"),
                answer("m2", text("원인은 이것입니다"), "tool_use"), answer("m2", bash, "tool_use"), answer("m3", ask, "tool_use"))
        )
        assertEquals("원인은 이것입니다", turn.text)
        assertEquals("💬 먼저", turn.log.first())
    }

    @Test
    fun parseTurn_showsThinkingOnlyWhenNoTextIsNextToQuestion() {
        val think = """{"type":"thinking","thinking":"확인 결과입니다"}"""
        assertEquals("확인 결과입니다", ClaudeTranscript.parseTurn(listOf(user("해"), answer("m1", think, "tool_use"), answer("m1", ask, "tool_use"))).text)
        assertEquals("설명", ClaudeTranscript.parseTurn(listOf(user("해"), answer("m1", think, "tool_use"), answer("m1", text("설명"), "tool_use"), answer("m1", ask, "tool_use"))).text)
        assertEquals("", ClaudeTranscript.parseTurn(listOf(user("해"), answer("m1", think, "tool_use"), answer("m1", bash, "tool_use"))).text)
    }

    @Test
    fun parseTurn_keepsExplanationAfterQuestionIsAnswered() {
        val asked = listOf(user("해"), answer("m1", text("설명"), "tool_use"), answer("m1", ask, "tool_use"), rejected)
        val rest = listOf(answer("m2", text("진행합니다"), "tool_use"), answer("m2", bash, "tool_use"), answer("m3", text("끝"), "end_turn"))
        assertEquals("설명\n\n끝", ClaudeTranscript.parseTurn(asked + rest).text)
        // 앱이 질문창을 닫고 답을 글로 보낸 턴을 처음부터 다시 읽을 때
        val turn = ClaudeTranscript.parseTurn(asked + user("[Request interrupted by user for tool use]") + user("가") + rest)
        assertEquals("설명\n\n끝", turn.text)
        assertTrue(turn.done)
        // 그 뒤의 새 질문은 앞 턴을 버림
        assertEquals("새 답", ClaudeTranscript.parseTurn(asked + rest + user("다음") + answer("m4", text("새 답"), "end_turn")).text)
    }
}
