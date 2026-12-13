package com.mbta.app.orch

import com.mbta.app.model.AgentSession
import com.mbta.app.model.AiConnection
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.FLOW_DONE
import com.mbta.app.model.FLOW_FAILED
import com.mbta.app.model.FlowChart
import com.mbta.app.model.FlowStatus
import com.mbta.app.model.FlowStep
import com.mbta.app.model.FlowTask
import com.mbta.app.model.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderSubPolicyTest {
    private val claude = AiConnection(id = "c1", name = "Claude", kind = ConnectionKind.CLAUDE_API)
    private val web = AiConnection(id = "w1", name = "Gemini Web", kind = ConnectionKind.GEMINI_WEB)

    @Test
    fun `resolveSubDefaults falls back to main when subConnectionId is null`() {
        val main = AgentSession(
            id = "m",
            title = "메인",
            connectionId = "c1",
            selectedModel = "claude-sonnet",
            selectedEffort = "high",
            workDir = "/work/a",
            isFolderMain = true
        )
        val def = resolveSubDefaults(main, listOf(claude, web))
        assertEquals("c1", def.connection?.id)
        assertEquals("claude-sonnet", def.model)
        assertEquals("high", def.effort)
    }

    @Test
    fun `resolveSubDefaults uses sub fields when subConnectionId is set`() {
        val main = AgentSession(
            id = "m",
            title = "메인",
            connectionId = "c1",
            selectedModel = "claude-sonnet",
            subConnectionId = "w1",
            subModel = "gemini-pro",
            subEffort = "medium",
            workDir = "/work/a",
            isFolderMain = true
        )
        val def = resolveSubDefaults(main, listOf(claude, web))
        assertEquals("w1", def.connection?.id)
        assertEquals("gemini-pro", def.model)
        assertEquals("medium", def.effort)
    }

    @Test
    fun `applySubModelToFolder updates idle subs and skips busy subs and other folders`() {
        val main = AgentSession(id = "m", title = "메인", connectionId = "c1", selectedModel = "m0", workDir = "/work/a", isFolderMain = true)
        val idleSub = AgentSession(
            id = "s1",
            title = "서브1",
            connectionId = "c1",
            selectedModel = "m0",
            workDir = "/work/a",
            messages = listOf(ChatMessage(id = "m1", role = MessageRole.USER, content = "hi"))
        )
        val busySub = AgentSession(id = "s2", title = "서브2", connectionId = "c1", selectedModel = "m0", workDir = "/work/a")
        val otherFolderSub = AgentSession(id = "s3", title = "다른폴더", connectionId = "c1", selectedModel = "m0", workDir = "/work/b")

        val res = applySubModelToFolder(
            sessions = listOf(main, idleSub, busySub, otherFolderSub),
            folderKey = "/work/a",
            conn = web,
            model = "gemini-pro",
            isBusy = { it == "s2" }
        )

        assertEquals(1, res.updatedSubCount)
        assertEquals(1, res.skippedBusyCount)

        val nextMain = res.sessions.first { it.id == "m" }
        assertEquals("w1", nextMain.subConnectionId)
        assertEquals("gemini-pro", nextMain.subModel)
        assertEquals("c1", nextMain.connectionId) // main AI is unchanged

        val nextIdle = res.sessions.first { it.id == "s1" }
        assertEquals("w1", nextIdle.connectionId)
        assertEquals("gemini-pro", nextIdle.selectedModel)
        assertTrue(nextIdle.carryTranscript)

        val nextBusy = res.sessions.first { it.id == "s2" }
        assertEquals("c1", nextBusy.connectionId)
        assertEquals("m0", nextBusy.selectedModel)

        val nextOther = res.sessions.first { it.id == "s3" }
        assertEquals("c1", nextOther.connectionId)
    }

    @Test
    fun `dismissFolderSubErrors clears error flag and flow attention for non-working subs`() {
        val chart = FlowChart(
            steps = listOf(
                FlowStep(id = "st1", title = "구현", tasks = listOf(FlowTask("s1", "일1", FLOW_FAILED, "r1"))),
                FlowStep(id = "st2", title = "검증", tasks = listOf(FlowTask("s2", "일2", FLOW_DONE, "r2")))
            )
        )
        val main = AgentSession(id = "m", title = "메인", workDir = "/work/a", isFolderMain = true, flowChart = chart)
        val errSub = AgentSession(
            id = "s1",
            title = "서브1",
            workDir = "/work/a",
            messages = listOf(ChatMessage(id = "m2", role = MessageRole.ASSISTANT, content = "실패", isError = true))
        )
        val workingErrSub = AgentSession(
            id = "s2",
            title = "서브2",
            workDir = "/work/a",
            messages = listOf(ChatMessage(id = "m3", role = MessageRole.ASSISTANT, content = "이전 실패", isError = true))
        )

        val res = dismissFolderSubErrors(listOf(main, errSub, workingErrSub), "/work/a") { it.id == "s2" }
        assertEquals(1, res.clearedCount)
        assertFalse(res.sessions.first { it.id == "s1" }.messages.last().isError)
        assertTrue(res.sessions.first { it.id == "s2" }.messages.last().isError)
        assertEquals(FlowStatus.WAITING, res.sessions.first { it.id == "m" }.flowChart!!.step("st1")!!.status())
    }

    @Test
    fun `collectFolderErrorRetryTargets splits flow-linked steps and fallback subs`() {
        val chart = FlowChart(
            steps = listOf(FlowStep(id = "st1", title = "구현", tasks = listOf(FlowTask("s1", "일1", FLOW_FAILED, "r1"))))
        )
        val main = AgentSession(id = "m", title = "메인", workDir = "/work/a", isFolderMain = true, flowChart = chart)
        val linkedSub = AgentSession(
            id = "s1",
            title = "서브1",
            workDir = "/work/a",
            messages = listOf(ChatMessage(id = "m4", role = MessageRole.ASSISTANT, content = "err", isError = true))
        )
        val unlinkedSub = AgentSession(
            id = "s2",
            title = "서브2",
            workDir = "/work/a",
            messages = listOf(
                ChatMessage(id = "m5", role = MessageRole.USER, content = "do"),
                ChatMessage(id = "m6", role = MessageRole.ASSISTANT, content = "err", isError = true)
            )
        )

        val targets = collectFolderErrorRetryTargets(listOf(main, linkedSub, unlinkedSub), "/work/a") { false }
        assertEquals(listOf("st1"), targets.stepIds)
        assertEquals(listOf("s2"), targets.fallbackSubs.map { it.id })
    }

    @Test
    fun `dismissFolderSubErrors clears orphan flow attention steps even when sub isError is false`() {
        val chart = FlowChart(
            steps = listOf(
                FlowStep(id = "st1", title = "닫힌세션실패", tasks = listOf(FlowTask("gone", "일1", FLOW_FAILED, "r1"))),
                FlowStep(id = "st2", title = "정상세션이전실패", tasks = listOf(FlowTask("s1", "일2", FLOW_FAILED, "r2")))
            )
        )
        val main = AgentSession(id = "m", title = "메인", workDir = "/work/a", isFolderMain = true, flowChart = chart)
        val okSub = AgentSession(
            id = "s1",
            title = "서브1",
            workDir = "/work/a",
            messages = listOf(ChatMessage(id = "m7", role = MessageRole.ASSISTANT, content = "완료", isError = false))
        )

        val res = dismissFolderSubErrors(listOf(main, okSub), "/work/a") { false }
        assertEquals(2, res.clearedCount)
        val nextChart = res.sessions.first { it.id == "m" }.flowChart!!
        assertEquals(FlowStatus.WAITING, nextChart.step("st1")!!.status())
        assertEquals(FlowStatus.WAITING, nextChart.step("st2")!!.status())
    }

    @Test
    fun `archiveCompletedFolderSubs archives only idle error-free unpinned candidates`() {
        val main = AgentSession(id = "m", title = "메인", workDir = "/work/a", isFolderMain = true)
        val okSub = AgentSession(id = "s1", title = "완료서브", workDir = "/work/a", messages = listOf(ChatMessage("1", MessageRole.ASSISTANT, "끝", isError = false)))
        val pinnedSub = AgentSession(id = "s2", title = "고정서브", workDir = "/work/a", pinnedOrder = 10L)
        val errSub = AgentSession(id = "s3", title = "오류서브", workDir = "/work/a", messages = listOf(ChatMessage("2", MessageRole.ASSISTANT, "실패", isError = true)))
        val busySub = AgentSession(id = "s4", title = "작업중", workDir = "/work/a")

        val res = archiveCompletedFolderSubs(
            sessions = listOf(main, okSub, pinnedSub, errSub, busySub),
            folderKey = "/work/a",
            candidateIds = setOf("m", "s1", "s2", "s3", "s4"),
            isBusy = { it == "s4" }
        )
        assertEquals(setOf("s1"), res.archivedIds)
        assertEquals(true, res.sessions.first { it.id == "s1" }.archived)
        assertEquals(false, res.sessions.first { it.id == "s2" }.archived)
        assertEquals(false, res.sessions.first { it.id == "s3" }.archived)
        assertEquals(false, res.sessions.first { it.id == "s4" }.archived)

        val archived = archivedFolderSubs(res.sessions, "/work/a")
        assertEquals(listOf("s1"), archived.map { it.id })

        val restored = restoreArchivedSub(res.sessions, "s1")
        assertEquals(emptyList<String>(), archivedFolderSubs(restored, "/work/a").map { it.id })
        assertEquals(false, restored.first { it.id == "s1" }.archived)
    }
}
