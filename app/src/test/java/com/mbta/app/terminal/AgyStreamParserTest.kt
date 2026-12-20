package com.mbta.app.terminal

import com.mbta.app.model.InterruptedMessages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgyStreamParserTest {

    @Test
    fun buildArgs_모델과_대화이어가기_권한옵션을_정확히_구성한다() {
        val args = AgyStreamParser.buildArgs(
            binPath = "/bin/agy",
            model = "gemini-4-neon-medium",
            effort = "medium",
            conversationId = "conv-123",
            skipPermissions = true,
            permissionMode = "plan"
        )
        assertEquals(
            listOf(
                "/bin/agy", "--output-format", "stream-json",
                "--model", "gemini-4-neon-medium",
                "--conversation", "conv-123",
                "--dangerously-skip-permissions"
            ),
            args
        )
    }

    @Test
    fun buildArgs_auto모드는_위험플래그_대신_accept_edits를_쓴다() {
        val args = AgyStreamParser.buildArgs(
            binPath = "/bin/agy",
            model = "gemini-4-neon-medium",
            permissionMode = "auto"
        )
        assertEquals(
            listOf(
                "/bin/agy", "--output-format", "stream-json",
                "--model", "gemini-4-neon-medium",
                "--mode", "accept-edits"
            ),
            args
        )
    }

    @Test
    fun buildArgs_모델에_effort가_없으면_별도_플래그를_붙인다() {
        val args = AgyStreamParser.buildArgs(
            binPath = "/bin/agy",
            model = "gemini-pro",
            effort = "high",
            permissionMode = "plan"
        )
        assertEquals(
            listOf(
                "/bin/agy", "--output-format", "stream-json",
                "--model", "gemini-pro",
                "--effort", "high",
                "--mode", "plan"
            ),
            args
        )
    }

    @Test
    fun normalizeModel_예전표시명과_오타모델명을_실제_agy_ID로_정규화한다() {
        assertEquals("gemini-4-neon-medium", AgyStreamParser.normalizeModel("Gemini 4 Neon (Medium)"))
        assertEquals("gemini-4-neon-high", AgyStreamParser.normalizeModel("Gemini Neon (High)"))
        assertEquals("gemini-helium-high", AgyStreamParser.normalizeModel("Gemini Helium (High)"))
        assertEquals("gemini-4-hydrogen-low", AgyStreamParser.normalizeModel("Gemini Hydrogen (Low)"))
        assertEquals("gemini-pro-orchestrator-neon", AgyStreamParser.normalizeModel("Orchestrator (Neon)"))
        assertEquals("gemini-pro-orchestrator", AgyStreamParser.normalizeModel("Orchestrator (Carbon)"))
        assertEquals("claude-opus-5-5-low", AgyStreamParser.normalizeModel("Claude Opus 5.5 (Low)"))
        assertEquals("claude-sonnet-5-5-high", AgyStreamParser.normalizeModel("Claude Sonnet 5.5 (High)"))
        assertEquals("my-custom-model", AgyStreamParser.normalizeModel("my-custom-model"))

        val args = AgyStreamParser.buildArgs(
            binPath = "/bin/agy",
            model = "Gemini 4 Neon (Medium)",
            effort = "medium"
        )
        assertEquals(
            listOf("/bin/agy", "--output-format", "stream-json", "--model", "gemini-4-neon-medium"),
            args
        )
    }

    @Test
    fun resolveResumeId_다른_CLI_세션ID는_무시하고_유효한_agy_대화만_이어간다() {
        val brainDirs = setOf("agy-valid-1", "agy-saved-2")
        // Claude 세션 ID처럼 agy brain 디렉터리가 없는 ID는 무시하고 저장된 agy 대화로 폴백
        assertEquals(
            "agy-saved-2",
            AgyStreamParser.resolveResumeId(
                newConversation = false,
                explicitCliSessionId = "claude-only-id",
                savedAgy = "agy-saved-2" to "/home/mbta",
                workDirPath = "/home/mbta",
                hasBrainDir = { it in brainDirs }
            )
        )
        // 저장된 agy 대화도 없으면 새 대화("")로 시작해 conversation not found 오류를 막음
        assertEquals(
            "",
            AgyStreamParser.resolveResumeId(
                newConversation = false,
                explicitCliSessionId = "claude-only-id",
                savedAgy = null,
                workDirPath = "/home/mbta",
                hasBrainDir = { it in brainDirs }
            )
        )
        // 유효한 agy 대화 ID가 명시되면 그대로 이어감
        assertEquals(
            "agy-valid-1",
            AgyStreamParser.resolveResumeId(
                newConversation = false,
                explicitCliSessionId = "agy-valid-1",
                savedAgy = "agy-saved-2" to "/home/mbta",
                workDirPath = "/home/mbta",
                hasBrainDir = { it in brainDirs }
            )
        )
        // newConversation 이면 항상 새 대화
        assertEquals(
            "",
            AgyStreamParser.resolveResumeId(
                newConversation = true,
                explicitCliSessionId = "agy-valid-1",
                savedAgy = "agy-saved-2" to "/home/mbta",
                workDirPath = "/home/mbta",
                hasBrainDir = { it in brainDirs }
            )
        )
    }

    @Test
    fun streamSession_도구로그와_최종답변과_턴별토큰을_분리해_파싱한다() {
        val session = AgyStreamParser.Session()
        val lines = listOf(
            "warning: non-json line ignored",
            """{"event":"init","conversation_id":"c-1","init":{"model":"gemini-4-neon-low"}}""",
            """{"event":"step_update","step_update":{"conversation_id":"c-1","step_index":5,"state":"DONE","step_type":"user_input"}}""",
            """{"event":"step_update","step_update":{"conversation_id":"c-1","step_index":7,"state":"ACTIVE","step_type":"agent_response","text_delta":"먼저 확인합니다"}}""",
            """{"event":"step_update","step_update":{"conversation_id":"c-1","step_index":7,"state":"DONE","step_type":"agent_response","usage":{"input_tokens":100,"cache_read_tokens":50,"output_tokens":20}}}""",
            """{"event":"step_update","step_update":{"conversation_id":"c-1","step_index":8,"state":"ACTIVE","step_type":"tool","tool_name":"run_command","tool_info":{"name":"run_command","parameters":{"CommandLine":"pwd"}}}}""",
            """{"event":"step_update","step_update":{"conversation_id":"c-1","step_index":8,"state":"DONE","step_type":"tool","tool_name":"run_command","tool_info":{"name":"run_command","parameters":{"CommandLine":"pwd"},"output":"/home/mbta"}}}""",
            """{"event":"step_update","step_update":{"conversation_id":"c-1","step_index":9,"state":"ACTIVE","step_type":"agent_response","text_delta":"/home/"}}""",
            """{"event":"step_update","step_update":{"conversation_id":"c-1","step_index":9,"state":"DONE","step_type":"agent_response","text_delta":"mbta\n","usage":{"input_tokens":30,"cache_read_tokens":120,"output_tokens":10}}}""",
            """{"event":"result","result":{"conversation_id":"c-1","status":"SUCCESS","response":"/home/mbta\n","usage":{"input_tokens":9999,"cache_read_tokens":0,"output_tokens":888}}}"""
        )
        lines.forEach { session.feed(it) }

        assertTrue(session.done)
        assertFalse(session.isError())
        assertEquals("c-1", session.conversationId)
        assertEquals("gemini-4-neon-low", session.servedModel)
        // 누적 result.usage 대신 이번 턴 step_update 합계를 쓴다
        assertEquals(300, session.inputTokens())
        assertEquals(30, session.outputTokens())

        val withLog = session.buildResult(toolLog = true, reportedCliId = "", exitCode = 0, stderr = "", cancelled = false)
        assertNull(withLog.error)
        assertTrue(withLog.text.startsWith("/home/mbta\n\n⏳ 작업 진행 로그:\n"))
        assertTrue(withLog.text.contains("💬 먼저 확인합니다"))
        assertTrue(withLog.text.contains("run_command(pwd)"))

        val noLog = session.buildResult(toolLog = false, reportedCliId = "c-1", exitCode = 0, stderr = "", cancelled = false)
        assertEquals("/home/mbta", noLog.text)
        assertEquals("c-1", noLog.cliSessionId)
    }

    @Test
    fun streamSession_오류결과와_시그널9_중단과_사용자취소를_구분한다() {
        val errSession = AgyStreamParser.Session()
        errSession.feed("""{"event":"result","result":{"conversation_id":"c-2","status":"ERROR","response":"","error":"quota exceeded"}}""")
        val errRes = errSession.buildResult(toolLog = true, reportedCliId = "", exitCode = 1, stderr = "", cancelled = false)
        assertEquals("quota exceeded", errRes.error)
        assertEquals("", errRes.text)

        val diedSession = AgyStreamParser.Session()
        diedSession.feed("""{"event":"init","conversation_id":"c-3","init":{"model":"gemini-4-neon-medium"}}""")
        diedSession.feed("""{"event":"step_update","step_update":{"step_index":1,"state":"ACTIVE","step_type":"tool","tool_name":"view_file","tool_info":{"parameters":{"Path":"/a/b.kt"}}}}""")
        val diedRes = diedSession.buildResult(toolLog = true, reportedCliId = "", exitCode = 137, stderr = "", cancelled = false)
        assertTrue(diedRes.error!!.contains("signal 9"))
        assertTrue(diedRes.error!!.contains("view_file(/a/b.kt)"))

        val cancelRes = diedSession.buildResult(toolLog = true, reportedCliId = "", exitCode = 137, stderr = "", cancelled = true)
        assertEquals(InterruptedMessages.CANCELLED, cancelRes.error)
    }

    @Test
    fun parseTranscriptTurn_완료된_마지막턴과_미완료턴을_정확히_구분한다() {
        val finished = AgyStreamParser.parseTranscriptTurn(
            listOf(
                """{"step_index":0,"type":"USER_INPUT","status":"DONE","content":"이전 질문"}""",
                """{"step_index":1,"type":"PLANNER_RESPONSE","status":"DONE","model":"gemini-4-neon-medium","content":"이전 답"}""",
                """{"step_index":2,"type":"USER_INPUT","status":"DONE","content":"새 질문"}""",
                """{"step_index":3,"type":"PLANNER_RESPONSE","status":"DONE","model":"gemini-4-neon-medium","input_tokens":50,"cache_read_tokens":100,"output_tokens":20,"tool_calls":[{"name":"run_command","args":{"CommandLine":"\"git status\""}}]}""",
                """{"step_index":4,"type":"GENERIC","status":"DONE","content":"clean"}""",
                """{"step_index":5,"type":"PLANNER_RESPONSE","status":"DONE","model":"gemini-4-neon-medium","input_tokens":10,"cache_read_tokens":140,"output_tokens":15,"content":"최종 답변입니다."}"""
            )
        )
        assertTrue(finished.done)
        assertEquals("최종 답변입니다.", finished.text)
        assertEquals(listOf("run_command(git status)"), finished.log)
        assertEquals(300, finished.inputTokens)
        assertEquals(35, finished.outputTokens)

        val unfinished = AgyStreamParser.parseTranscriptTurn(
            listOf(
                """{"step_index":0,"type":"USER_INPUT","status":"DONE","content":"진행 중"}""",
                """{"step_index":1,"type":"PLANNER_RESPONSE","status":"DONE","tool_calls":[{"name":"run_command","args":{"CommandLine":"pwd"}}]}"""
            )
        )
        assertFalse(unfinished.done)
        assertEquals("", unfinished.text)
    }
}
