package com.mbta.app.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgyStreamParserTest {

    @Test
    fun buildInteractiveArgs_모델과_대화이어가기_권한옵션을_정확히_구성한다() {
        val args = AgyStreamParser.buildInteractiveArgs(
            binPath = "/bin/agy",
            model = "gemini-4-neon-medium",
            effort = "medium",
            conversationId = "conv-123",
            skipPermissions = true,
            permissionMode = "plan"
        )
        assertEquals(
            listOf(
                "/bin/agy",
                "--model", "gemini-4-neon-medium",
                "--conversation", "conv-123",
                "--mode", "accept-edits",
                "--dangerously-skip-permissions"
            ),
            args
        )
    }

    @Test
    fun buildInteractiveArgs_auto모드는_위험플래그_대신_accept_edits를_쓴다() {
        val args = AgyStreamParser.buildInteractiveArgs(
            binPath = "/bin/agy",
            model = "gemini-4-neon-medium",
            permissionMode = "auto"
        )
        assertEquals(
            listOf(
                "/bin/agy",
                "--model", "gemini-4-neon-medium",
                "--mode", "accept-edits"
            ),
            args
        )
    }

    @Test
    fun buildInteractiveArgs_모델에_effort가_없으면_별도_플래그를_붙인다() {
        val args = AgyStreamParser.buildInteractiveArgs(
            binPath = "/bin/agy",
            model = "gemini-pro",
            effort = "high",
            permissionMode = "plan"
        )
        assertEquals(
            listOf(
                "/bin/agy",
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

        val args = AgyStreamParser.buildInteractiveArgs(
            binPath = "/bin/agy",
            model = "Gemini 4 Neon (Medium)",
            effort = "medium"
        )
        assertEquals(
            listOf("/bin/agy", "--model", "gemini-4-neon-medium"),
            args
        )
    }

    @Test
    fun resolveResumeId_다른_CLI_세션ID는_무시하고_유효한_agy_대화만_이어간다() {
        val brainDirs = setOf("agy-valid-1", "agy-saved-2")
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
    fun matchesUserPrompt_USER_REQUEST_본문으로_해당_agy_대화를_정확히_식별한다() {
        val lines = listOf(
            """{"step_index":0,"source":"USER_EXPLICIT","type":"USER_INPUT","status":"DONE","content":"<USER_REQUEST>\n줄1: 테스트\n줄2: OK2만 답해.\n</USER_REQUEST>\n<ADDITIONAL_METADATA>\nThe current local time is: 2026-12-20T23:54:51Z.\n</ADDITIONAL_METADATA>"}"""
        )
        assertTrue(AgyStreamParser.hasMessage(lines))
        assertTrue(AgyStreamParser.matchesUserPrompt(lines, "줄1: 테스트\n줄2: OK2만 답해."))
        assertFalse(AgyStreamParser.matchesUserPrompt(lines, "다른 세션의 질문"))
        assertFalse(AgyStreamParser.hasMessage(listOf("""{"step_index":0,"type":"SYSTEM_MESSAGE","content":"notice"}""")))
    }

    @Test
    fun parseTranscriptTurn_완료된_마지막턴과_미완료턴과_오류를_정확히_구분한다() {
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
        assertFalse(finished.isError)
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

        val errored = AgyStreamParser.parseTranscriptTurn(
            listOf(
                """{"step_index":0,"type":"USER_INPUT","status":"DONE","content":"질문"}""",
                """{"step_index":1,"type":"PLANNER_RESPONSE","status":"ERROR","error":"quota exceeded"}"""
            )
        )
        assertTrue(errored.done)
        assertTrue(errored.isError)
        assertEquals("quota exceeded", errored.text)
    }
}
