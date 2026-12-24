package com.mbta.app.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    fun buildInteractiveArgs_모델에_이미_effort접미사가_있으면_충돌하는_effort플래그를_붙이지_않는다() {
        val args = AgyStreamParser.buildInteractiveArgs(
            binPath = "/bin/agy",
            model = "gemini-4-carbon-high",
            effort = "xhigh"
        )
        assertEquals(
            listOf("/bin/agy", "--model", "gemini-4-carbon-high"),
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

    @Test
    fun parseTranscriptMessages_백그라운드_진행로그와_후속완료답을_채팅목록에_반영한다() {
        val inProgress = AgyStreamParser.parseTranscriptMessages(
            lines = listOf(
                """{"step_index":0,"type":"USER_INPUT","status":"DONE","content":"<USER_REQUEST>\n[위키 안내] 생략. 다른 페이지와 관계는 사실 안에 [[페이지]] 로 적는다.\n\nCI 돌려줘\n</USER_REQUEST>"}""",
                """{"step_index":1,"type":"PLANNER_RESPONSE","status":"DONE","content":"CI 시작했습니다. 끝나면 알려드릴게요."}""",
                """{"step_index":2,"type":"SYSTEM_MESSAGE","status":"DONE","content":"Task finished"}""",
                """{"step_index":3,"type":"PLANNER_RESPONSE","status":"DONE","tool_calls":[{"name":"run_command","args":{"toolSummary":"Inspect failed CI logs"}}]}"""
            ),
            agentName = "Antigravity"
        )
        assertEquals(3, inProgress.size)
        assertEquals("CI 돌려줘", inProgress[0].content)
        assertEquals("CI 시작했습니다. 끝나면 알려드릴게요.", inProgress[1].content)
        assertTrue(inProgress[2].content.contains("⏳ 작업 진행 로그:"))
        assertTrue(inProgress[2].content.contains("run_command(Inspect failed CI logs)"))
        assertTrue(inProgress.all { it.id.startsWith(com.mbta.app.model.FROM_LOG_ID_PREFIX) })

        val completed = AgyStreamParser.parseTranscriptMessages(
            lines = listOf(
                """{"step_index":0,"type":"USER_INPUT","status":"DONE","content":"<USER_REQUEST>\nCI 돌려줘\n</USER_REQUEST>"}""",
                """{"step_index":1,"type":"PLANNER_RESPONSE","status":"DONE","content":"CI 시작했습니다. 끝나면 알려드릴게요."}""",
                """{"step_index":2,"type":"SYSTEM_MESSAGE","status":"DONE","content":"Task finished"}""",
                """{"step_index":3,"type":"PLANNER_RESPONSE","status":"DONE","tool_calls":[{"name":"run_command","args":{"toolSummary":"Inspect failed CI logs"}}]}""",
                """{"step_index":4,"type":"PLANNER_RESPONSE","status":"DONE","content":"CI 통과했습니다!"}"""
            ),
            agentName = "Antigravity"
        )
        assertEquals(3, completed.size)
        assertEquals("CI 통과했습니다!", completed[2].content)

        val waitingBg = AgyStreamParser.parseTranscriptMessages(
            lines = listOf(
                """{"step_index":0,"type":"USER_INPUT","status":"DONE","content":"<USER_REQUEST>\n빌드해줘\n</USER_REQUEST>"}""",
                """{"step_index":1,"type":"PLANNER_RESPONSE","status":"DONE","tool_calls":[{"name":"run_command","args":{"toolSummary":"Watch CI build"}}]}""",
                """{"step_index":2,"type":"GENERIC","status":"DONE","content":"Tool is running as a background task with task id: conv/task-303\n"}""",
                """{"step_index":3,"type":"PLANNER_RESPONSE","status":"DONE","content":"CI 빌드 진행 중입니다."}"""
            ),
            agentName = "Antigravity"
        )
        assertEquals(3, waitingBg.size)
        assertTrue(waitingBg[2].content.contains("🔄 백그라운드 실행 중: run_command(Watch CI build)"))
    }

    @Test
    fun matchesUserPrompt_같은_앞뒤_시스템문구를_공유하는_병렬_워커를_혼동하지_않는다() {
        val prefix = "너는 오케 v2 워커다. 맡은 작업 폴더와 지정된 scope(허용 파일 범위) 안에서 맡은 일만 한다. 지정된 scope 밖의 파일을 수정하면 기계 검사 게이트에서 반려된다. 반드시 읽기 전용으로 점검하라."
        val suffix = "보고는 반드시 JSON 객체 하나만 출력하라. 다른 텍스트나 코드 펜스를 붙이지 말고 status, summary, files 필드를 정확히 채워라."
        val promptT1 = "$prefix\n[작업 t1] UI·세션·오케 v2 흐름 점검 (ui/, orch/, chat/)\n$suffix"
        val promptT3 = "$prefix\n[작업 t3] 테스트·아키텍처·저장소 상태 점검 (tests/, app/src/test/)\n$suffix"
        val t3Transcript = listOf(
            """{"step_index":0,"type":"USER_INPUT","status":"DONE","content":"<USER_REQUEST>\n${promptT3.replace("\n", "\\n")}\n</USER_REQUEST>"}"""
        )

        assertTrue(AgyStreamParser.matchesUserPrompt(t3Transcript, promptT3))
        assertFalse(AgyStreamParser.matchesUserPrompt(t3Transcript, promptT1))
    }

    private fun userInput(content: String) =
        listOf("""{"step_index":0,"type":"USER_INPUT","status":"DONE","content":${org.json.JSONObject.quote("<USER_REQUEST>\n$content\n</USER_REQUEST>\n<ADDITIONAL_METADATA>\n시각\n</ADDITIONAL_METADATA>")}}""")

    /** agy 가 compact 기록에 남기는 모양: 앞·뒤 [keep] 자와 잘린 바이트 수 */
    private fun truncated(prompt: String, keep: Int = 1000): List<String> {
        val cut = prompt.substring(keep, prompt.length - keep).toByteArray(Charsets.UTF_8).size
        return userInput("${prompt.take(keep)}\n<truncated $cut bytes>\n${prompt.takeLast(keep)}")
    }

    /** 공통 지시·메모리·보고 형식이 길고 작업 내용만 다른 오케 워커 지시문 */
    private fun workerPrompt(task: String) =
        "너는 오케 v2 워커다. 맡은 작업 폴더와 scope 안에서 맡은 일만 한다. ".repeat(30) +
            "\n\n[작업] $task\n\n[메모리]\n" + "이전 결정과 진행 순서를 적은 공통 메모리 줄이다. ".repeat(400) +
            "\n\n[보고 형식]\n" + "보고 JSON 객체 하나만 출력한다. ".repeat(60)

    private val workerTasks = listOf("tests 폴더 테스트 종류 정리", "docs 폴더 파일·역할 정리", "app 폴더의 오류 문구를 모아 표로 정리")

    @Test
    fun matchesUserPrompt_작업_내용만_다른_긴_글_3개는_서로_일치하지_않는다() {
        val prompts = workerTasks.map(::workerPrompt)
        for (recorded in prompts) for (sent in prompts) {
            assertEquals(recorded == sent, AgyStreamParser.matchesUserPrompt(userInput(recorded), sent))
            assertEquals(recorded == sent, AgyStreamParser.matchesUserPrompt(truncated(recorded), sent))
        }
        assertEquals(AgyStreamParser.PromptMatch.EXACT, AgyStreamParser.matchPrompt(userInput(prompts[0]), prompts[0]))
        assertEquals(AgyStreamParser.PromptMatch.TRUNCATED, AgyStreamParser.matchPrompt(truncated(prompts[0]), prompts[0]))
    }

    @Test
    fun pickConversation_병렬_워커는_자기_글이_기록된_대화만_고른다() {
        val (a, b, c) = workerTasks.map(::workerPrompt)
        val all = listOf("conv-b" to userInput(b), "conv-c" to userInput(c), "conv-a" to userInput(a))
        assertEquals("conv-a", AgyStreamParser.pickConversation(all, a, listOf(b, c)))
        assertEquals("conv-b", AgyStreamParser.pickConversation(all, b, listOf(a, c)))
        assertEquals("conv-c", AgyStreamParser.pickConversation(all, c, listOf(a, b)))
        // 자기 기록이 아직 없으면 후보가 하나여도 가져오지 않음
        assertNull(AgyStreamParser.pickConversation(listOf("conv-b" to userInput(b)), a, listOf(b)))
        assertNull(AgyStreamParser.pickConversation(listOf("conv-b" to truncated(b)), a, listOf(b)))
        // 똑같은 글이 두 대화에 있으면 정할 수 없음
        assertNull(AgyStreamParser.pickConversation(listOf("1" to userInput(a), "2" to userInput(a)), a, emptyList()))
    }

    @Test
    fun pickConversation_잘린_기록은_다른_작업과_구별될_때만_쓴다() {
        // 바이트 길이까지 같아 잘린 기록만으로는 구별할 수 없는 두 글
        val a = workerPrompt("가 폴더 정리")
        val b = workerPrompt("나 폴더 정리")
        val cutB = listOf("conv-b" to truncated(b))
        assertNull(AgyStreamParser.pickConversation(cutB, a, listOf(b)))
        assertNull(AgyStreamParser.pickConversation(cutB + ("conv-a" to truncated(a)), a, emptyList()))
        // 전체 기록이 있으면 그것을 고름
        assertEquals("conv-a", AgyStreamParser.pickConversation(cutB + ("conv-a" to userInput(a)), a, listOf(b)))
        // 헷갈릴 다른 세션이 없으면 잘린 기록도 씀
        assertEquals("conv-b", AgyStreamParser.pickConversation(cutB, b, listOf(workerPrompt("다른 길이의 작업 내용"))))
    }

    @Test
    fun matchesUserPrompt_agy_compact_truncated_프롬프트도_정확히_식별한다() {
        val head = "너는 폴더 메인(오케 v2 플래너)이다. 사용자에게 말하는 주체는 너 하나다. 도구를 쓰지 말고 파일을 읽거나 명령을 실행하지 마라. " +
            "답은 JSON 객체 하나만 출력하라. 액션 종류는 start_task, send_to_task, approve, cancel_task, close_task, memory_write 이다."
        val middle = "가나다라마바사아자차카타파하 ".repeat(180)
        val tailA = "\n\n[새 이벤트]\n[사용자] #3: [A2UI 액션: security_build_debug_report.md의 버그 6건 상세 내용을 알려줘]\n\nJSON 객체 하나로 답하라."
        val tailB = "\n\n[새 이벤트]\n[사용자] #4: 다른 폴더의 빌드 상태를 확인해 줘\n\nJSON 객체 하나로 답하라."
        val fullPromptA = "$head\n$middle$tailA"
        val fullPromptB = "$head\n$middle$tailB"
        val middleBytes = middle.toByteArray(Charsets.UTF_8).size
        val compactContent = "<USER_REQUEST>\n$head\n<truncated $middleBytes bytes>$tailA\n</USER_REQUEST>"
        val compactLines = listOf(
            """{"step_index":0,"type":"USER_INPUT","status":"DONE","content":${org.json.JSONObject.quote(compactContent)}}"""
        )

        assertTrue(AgyStreamParser.matchesUserPrompt(compactLines, fullPromptA))
        assertFalse(AgyStreamParser.matchesUserPrompt(compactLines, fullPromptB))
    }

    @Test
    fun agyTranscriptFileInDir_transcript_full을_우선_선택한다() {
        val dir = java.nio.file.Files.createTempDirectory("mbta-agy-full-test").toFile()
        try {
            val logs = java.io.File(dir, ".system_generated/logs").apply { mkdirs() }
            val compact = java.io.File(logs, "transcript.jsonl").apply { writeText("{}\n") }
            assertEquals(compact, CliPtyBridge.agyTranscriptFileInDir(dir))
            val full = java.io.File(logs, "transcript_full.jsonl").apply { writeText("{}\n") }
            assertEquals(full, CliPtyBridge.agyTranscriptFileInDir(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun shouldSleepPty_작업중과_활성탭은_보호하고_유휴또는_메모리압박_비활성탭만_슬립한다() {
        val fiveMin = CliPtyBridge.CLI_IDLE_SLEEP_MS
        assertFalse(CliPtyBridge.shouldSleepPty(isActiveSession = false, busy = true, hasOverlay = false, hasQuestion = false, idleMs = fiveMin * 2, force = true))
        assertFalse(CliPtyBridge.shouldSleepPty(isActiveSession = false, busy = false, hasOverlay = true, hasQuestion = false, idleMs = fiveMin * 2, force = true))
        assertFalse(CliPtyBridge.shouldSleepPty(isActiveSession = false, busy = false, hasOverlay = false, hasQuestion = true, idleMs = fiveMin * 2, force = true))
        assertFalse(CliPtyBridge.shouldSleepPty(isActiveSession = true, busy = false, hasOverlay = false, hasQuestion = false, idleMs = fiveMin * 2, force = true))
        assertFalse(CliPtyBridge.shouldSleepPty(isActiveSession = false, busy = false, hasOverlay = false, hasQuestion = false, idleMs = fiveMin - 1, force = false))
        assertTrue(CliPtyBridge.shouldSleepPty(isActiveSession = false, busy = false, hasOverlay = false, hasQuestion = false, idleMs = fiveMin, force = false))
        assertTrue(CliPtyBridge.shouldSleepPty(isActiveSession = false, busy = false, hasOverlay = false, hasQuestion = false, idleMs = 1_000L, force = true))
        assertFalse(CliPtyBridge.shouldSleepPty(isActiveSession = false, busy = false, hasOverlay = false, hasQuestion = false, idleMs = fiveMin * 2, force = true, hasBackgroundWork = true))
    }

    @Test
    fun parseTranscriptMessages_데몬과_수동종료된_백그라운드태스크는_진행중으로_남기지않는다() {
        val daemonAndKilled = AgyStreamParser.parseTranscriptMessages(
            lines = listOf(
                """{"step_index":0,"type":"USER_INPUT","status":"DONE","content":"<USER_REQUEST>\n서버 켜고 작업 정리해줘\n</USER_REQUEST>"}""",
                """{"step_index":1,"type":"PLANNER_RESPONSE","status":"DONE","tool_calls":[{"name":"run_command","args":{"CommandLine":"npm run dev","IsDaemon":true}}]}""",
                """{"step_index":2,"type":"GENERIC","status":"DONE","content":"Tool is running as a background task with task id: conv/daemon-1."}""",
                """{"step_index":3,"type":"PLANNER_RESPONSE","status":"DONE","tool_calls":[{"name":"run_command","args":{"toolSummary":"Run tests"}}]}""",
                """{"step_index":4,"type":"GENERIC","status":"DONE","content":"Tool is running as a background task with task id: conv/task-2."}""",
                """{"step_index":5,"type":"PLANNER_RESPONSE","status":"DONE","tool_calls":[{"name":"manage_task","args":{"Action":"kill","TaskId":"conv/task-2"}}]}""",
                """{"step_index":6,"type":"GENERIC","status":"DONE","content":"Task id \"conv/task-2\" killed"}""",
                """{"step_index":7,"type":"PLANNER_RESPONSE","status":"DONE","tool_calls":[{"name":"invoke_subagent","args":{"Role":"Checker"}}]}""",
                """{"step_index":8,"type":"GENERIC","status":"DONE","content":"Created the following subagent: {\"conversationId\":\"sub-99\"}"}""",
                """{"step_index":9,"type":"PLANNER_RESPONSE","status":"DONE","tool_calls":[{"name":"manage_subagents","args":{"Action":"kill","ConversationIds":["sub-99"]}}]}""",
                """{"step_index":10,"type":"GENERIC","status":"DONE","content":"Killed sub-99"}""",
                """{"step_index":11,"type":"PLANNER_RESPONSE","status":"DONE","content":"정리 완료했습니다."}"""
            ),
            agentName = "Antigravity"
        )
        assertEquals(2, daemonAndKilled.size)
        assertEquals("정리 완료했습니다.", daemonAndKilled[1].content)
        assertFalse(AgyStreamParser.hasRunningBackgroundTasks(sequenceOf(
            """{"step_index":0,"type":"USER_INPUT","status":"DONE","content":"<USER_REQUEST>\n끝\n</USER_REQUEST>"}""",
            """{"step_index":1,"type":"PLANNER_RESPONSE","status":"DONE","content":"완료"}"""
        )))
        assertTrue(AgyStreamParser.hasRunningBackgroundTasks(sequenceOf(
            """{"step_index":0,"type":"USER_INPUT","status":"DONE","content":"<USER_REQUEST>\n실행\n</USER_REQUEST>"}""",
            """{"step_index":1,"type":"PLANNER_RESPONSE","status":"DONE","tool_calls":[{"name":"run_command","args":{"toolSummary":"Sleep"}}]}""",
            """{"step_index":2,"type":"GENERIC","status":"RUNNING","content":"Tool is running as a background task with task id: conv/task-6\n"}""",
            """{"step_index":3,"type":"PLANNER_RESPONSE","status":"DONE","content":"백그라운드 시작됨"}"""
        )))
        val betweenFinishAndReply = listOf(
            """{"step_index":0,"type":"USER_INPUT","status":"DONE","content":"<USER_REQUEST>\n실행\n</USER_REQUEST>"}""",
            """{"step_index":1,"type":"PLANNER_RESPONSE","status":"DONE","tool_calls":[{"name":"run_command","args":{"toolSummary":"Sleep"}}]}""",
            """{"step_index":2,"type":"GENERIC","status":"RUNNING","content":"Tool is running as a background task with task id: conv/task-6\n"}""",
            """{"step_index":3,"type":"PLANNER_RESPONSE","status":"DONE","content":"백그라운드 시작됨"}""",
            """{"step_index":4,"type":"SYSTEM_MESSAGE","status":"DONE","content":"sender=conv/task-6 content=Task id \"conv/task-6\" finished"}"""
        )
        assertTrue(AgyStreamParser.hasRunningBackgroundTasks(betweenFinishAndReply.asSequence()))
        val midMsgs = AgyStreamParser.parseTranscriptMessages(betweenFinishAndReply, "Antigravity")
        assertTrue(midMsgs.last().content.contains("🔄 백그라운드 결과 확인 중..."))
        val afterReply = betweenFinishAndReply + """{"step_index":5,"type":"PLANNER_RESPONSE","status":"DONE","content":"BG-DONE-99 완료"}"""
        assertFalse(AgyStreamParser.hasRunningBackgroundTasks(afterReply.asSequence()))
        assertEquals("BG-DONE-99 완료", AgyStreamParser.parseTranscriptMessages(afterReply, "Antigravity").last().content)
    }

    @Test
    fun parseTranscriptMessages_병렬_데몬크론과_일반명령이_함께있어도_진행중으로_남지않는다() {
        val parallelDaemon = listOf(
            """{"step_index":0,"type":"USER_INPUT","status":"DONE","content":"<USER_REQUEST>\n매주 일정 등록해\n</USER_REQUEST>"}""",
            """{"step_index":1,"type":"PLANNER_RESPONSE","status":"DONE","tool_calls":[{"name":"schedule","args":{"CronExpression":"0 9 * * 2","IsDaemon":true,"Prompt":"주간 점검"}},{"name":"run_command","args":{"toolSummary":"Quick grep"}}]}""",
            """{"step_index":2,"type":"GENERIC","status":"DONE","content":"Tool is running as a background task with task id: conv/task-23"}""",
            """{"step_index":3,"type":"GENERIC","status":"DONE","content":"Command exited with code 0."}""",
            """{"step_index":4,"type":"PLANNER_RESPONSE","status":"DONE","content":"주간 일정을 등록했습니다."}"""
        )
        assertFalse(AgyStreamParser.hasRunningBackgroundTasks(parallelDaemon.asSequence()))
        val msgs = AgyStreamParser.parseTranscriptMessages(parallelDaemon, "Antigravity")
        assertEquals(2, msgs.size)
        assertEquals("주간 일정을 등록했습니다.", msgs[1].content)
    }

    @Test
    fun parseTranscriptMessages_read_file_출력안의_테스트문자열은_백그라운드작업으로_오인하지않는다() {
        val readFileWithBgPattern = listOf(
            """{"step_index":0,"type":"USER_INPUT","status":"DONE","content":"<USER_REQUEST>\n테스트 파일 읽어줘\n</USER_REQUEST>"}""",
            """{"step_index":1,"type":"PLANNER_RESPONSE","status":"DONE","tool_calls":[{"name":"read_file","args":{"Path":"/home/mbta/AgyStreamParserTest.kt"}}]}""",
            """{"step_index":2,"type":"GENERIC","status":"DONE","content":"Showing lines 1-5 of 5\n1: Tool is running as a background task with task id: conv/fake-task\n2: Created the following subagent: {\"conversationId\":\"fake-sub\"}"}""",
            """{"step_index":3,"type":"PLANNER_RESPONSE","status":"DONE","content":"파일을 읽었습니다."}"""
        )
        assertFalse(AgyStreamParser.hasRunningBackgroundTasks(readFileWithBgPattern.asSequence()))
        val msgs = AgyStreamParser.parseTranscriptMessages(readFileWithBgPattern, "Antigravity")
        assertEquals(2, msgs.size)
        assertEquals("파일을 읽었습니다.", msgs[1].content)
    }

    // 턴이 끝난 뒤에도 백그라운드 작업이 남은 워커 기록 (실제 기록의 이름·경로를 지움)
    private val userLine = """{"type":"USER_INPUT","content":"sleep 45; echo OK 를 실행해"}"""
    private val callLine = """{"step_index":1,"type":"PLANNER_RESPONSE","status":"DONE","content":"","tool_calls":[{"name":"run_command","args":{"CommandLine":"sleep 45; echo OK","WaitMsBeforeAsync":"10000"}}]}"""
    private val startedLine = """{"type":"GENERIC","content":"Tool is running as a background task with task id: conv/task-2"}"""
    private val waitingLine = """{"step_index":3,"type":"PLANNER_RESPONSE","status":"DONE","content":"대기 중입니다."}"""
    private val finishedLine = """{"type":"SYSTEM_MESSAGE","content":"Task id \"conv/task-2\" finished with result: OK"}"""
    private val report = """{"status":"done","summary":"OK 확인"}"""
    private val reportLine = """{"step_index":5,"type":"PLANNER_RESPONSE","status":"DONE","content":"{\"status\":\"done\",\"summary\":\"OK 확인\"}"}"""
    private val stoppedLine = """{"type":"SYSTEM_MESSAGE","content":"All your subagents and background tasks have been stopped due to server restart"}"""
    private val running = listOf(userLine, callLine, startedLine, waitingLine)

    @Test
    fun 대기_중이라고_답해도_작업이_남으면_끝난_것이_아니다() {
        assertTrue(AgyStreamParser.parseTranscriptTurn(running).done)
        val bg = AgyStreamParser.backgroundState(running)
        assertEquals(listOf("conv/task-2"), bg.taskIds)
        assertEquals(AgyStreamParser.TurnOutcome.WAIT, AgyStreamParser.turnOutcome(true, bg.pending, true, 0))
    }

    @Test
    fun 완료_알림만_오고_후속_답이_없으면_아직_기다린다() {
        val bg = AgyStreamParser.backgroundState(running + finishedLine)
        assertTrue(bg.taskIds.isEmpty())
        assertTrue(bg.pending)
    }

    @Test
    fun 후속_답까지_오면_완료이고_마지막_보고를_읽는다() {
        val lines = running + finishedLine + reportLine
        assertFalse(AgyStreamParser.backgroundState(lines).pending)
        val turn = AgyStreamParser.parseTranscriptTurn(lines)
        assertFalse(turn.isError)
        assertEquals("OK 확인", com.mbta.app.orch.v2.parseWorkerReport(turn.text)?.summary)
        assertEquals("OK 확인", com.mbta.app.orch.v2.parseWorkerReport("{대기} 중입니다.\n\n$report")?.summary)
        assertEquals(AgyStreamParser.TurnOutcome.OK, AgyStreamParser.turnOutcome(turn.done, false, true, 0))
    }

    @Test
    fun 작업이_남은_채_전부_중지되면_실패다() {
        val turn = AgyStreamParser.parseTranscriptTurn(running + stoppedLine)
        assertTrue(turn.isError)
        assertTrue(AgyStreamParser.BACKGROUND_CUT_MESSAGE in turn.text)
        // 앞 턴의 작업에 대한 중지 알림은 이번 턴의 실패가 아님
        assertFalse(AgyStreamParser.parseTranscriptTurn(listOf(userLine, stoppedLine, reportLine)).isError)
    }

    @Test
    fun 데몬_작업은_기다리지_않는다() {
        val daemon = callLine.replace("\"WaitMsBeforeAsync\":\"10000\"", "\"IsDaemon\":\"true\"")
        assertFalse(AgyStreamParser.backgroundState(listOf(userLine, daemon, startedLine, waitingLine)).pending)
    }

    @Test
    fun 프로세스가_죽거나_30분이_지나면_실패이고_자동_재시도하지_않는다() {
        val limit = AgyStreamParser.BACKGROUND_WAIT_MS
        assertEquals(AgyStreamParser.TurnOutcome.FAIL, AgyStreamParser.turnOutcome(true, true, false, 0))
        assertEquals(AgyStreamParser.TurnOutcome.WAIT, AgyStreamParser.turnOutcome(true, true, true, limit - 1))
        assertEquals(AgyStreamParser.TurnOutcome.FAIL, AgyStreamParser.turnOutcome(true, true, true, limit))
        assertEquals(
            com.mbta.app.model.FailureKind.USER_ACTION,
            com.mbta.app.model.classifyFailure(AgyStreamParser.BACKGROUND_CUT_MESSAGE)
        )
    }

    private val limitMs = AgyStreamParser.BACKGROUND_WAIT_MS
    private fun tasks(vararg ids: String) = AgyStreamParser.Background(ids.toList(), false)

    /** 1분마다 확인하며 [minutes] 동안 기다림. 마지막 확인의 기다린 시간을 돌려줌 */
    private fun AgyStreamParser.BackgroundWait.waitFor(bg: AgyStreamParser.Background, from: Long, minutes: Int): Long {
        var waited = 0L
        for (m in 0..minutes) {
            nextCheck(bg)
            waited = waiting(bg, from + m * 60_000L)
        }
        return waited
    }

    @Test
    fun 백그라운드_대기는_턴_전체가_아니라_작업마다_센다() {
        val wait = AgyStreamParser.BackgroundWait()
        assertEquals(20 * 60_000L, wait.waitFor(tasks("a"), 1_000L, 20))
        // a 가 끝나고 b 를 새로 기다림
        assertEquals(20 * 60_000L, wait.waitFor(tasks("b"), 1_000L + 21 * 60_000L, 20))
    }

    @Test
    fun 겹쳐_도는_작업이_바뀌어도_멈춘_작업의_시간은_이어진다() {
        val wait = AgyStreamParser.BackgroundWait()
        wait.waitFor(tasks("stuck", "a"), 1_000L, 20)
        assertEquals(limitMs, wait.waitFor(tasks("stuck", "b"), 1_000L + 20 * 60_000L, 10))
    }

    @Test
    fun 답을_쓰거나_질문에_답하는_동안은_대기_시간으로_세지_않는다() {
        val wait = AgyStreamParser.BackgroundWait()
        wait.waitFor(tasks("a"), 1_000L, 20)
        // 기다리지 않은 확인이 이어짐
        repeat(3) { wait.nextCheck(tasks("a")) }
        assertEquals(20 * 60_000L, wait.waitFor(tasks("a"), 1_000L + 90 * 60_000L, 0))
    }

    @Test
    fun 후속_답을_기다리는_시간은_끝난_작업과_따로_센다() {
        val wait = AgyStreamParser.BackgroundWait()
        wait.waitFor(tasks("a"), 1_000L, 29)
        val reply = AgyStreamParser.Background(emptyList(), true)
        assertEquals(5 * 60_000L, wait.waitFor(reply, 1_000L + 30 * 60_000L, 5))
        // 후속 답이 온 뒤 다시 기다리면 처음부터 셈
        wait.nextCheck(tasks())
        assertEquals(60_000L, wait.waitFor(reply, 1_000L + 60 * 60_000L, 1))
    }

    @Test
    fun 기다리기를_끝낸_이유는_시간_초과와_종료를_구분하고_자동_재시도하지_않는다() {
        val timeout = AgyStreamParser.backgroundFailure(true, true, tasks("a"))
        assertTrue("30분" in timeout)
        assertFalse("종료" in timeout)
        val noReply = AgyStreamParser.backgroundFailure(true, true, AgyStreamParser.Background(emptyList(), true))
        assertTrue("작업은 끝났지만" in noReply)
        val stuck = AgyStreamParser.backgroundFailure(false, true, tasks("a"))
        assertFalse("종료" in stuck)
        assertEquals(AgyStreamParser.BACKGROUND_CUT_MESSAGE, AgyStreamParser.backgroundFailure(false, false, tasks("a")))
        listOf(timeout, noReply, stuck).forEach {
            assertEquals(it, com.mbta.app.model.FailureKind.USER_ACTION, com.mbta.app.model.classifyFailure(it))
        }
    }
}
