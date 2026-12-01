package com.mbta.app.chat

import com.mbta.app.model.AgentSession
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.MessageRole
import com.mbta.app.model.SubagentRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class InterruptedMessagesTest {
    @Test
    fun rereadableConversationIsCheckedBeforeItIsCalledFailed() {
        val session = com.mbta.app.model.AgentSession(
            id = "s", projectId = "p", title = "t", connectionId = "c", webConversationUrl = "https://claude.ai/code/session_1",
            messages = listOf(
                com.mbta.app.model.ChatMessage(id = "u", role = com.mbta.app.model.MessageRole.USER, content = "q"),
                com.mbta.app.model.ChatMessage(id = "a", role = com.mbta.app.model.MessageRole.ASSISTANT, content = "응답 대기 중...")
            )
        )

        val waiting = InterruptedMessages.interrupt(session, InterruptedMessages.RESTARTED, "note")
        assertEquals(InterruptedMessages.CHECKING, waiting.messages.last().content)
        assertEquals(false, waiting.messages.last().isError)

        val failed = InterruptedMessages.confirm(waiting)
        assertEquals(InterruptedMessages.RESTARTED, failed.messages.last().content)
        assertEquals(true, failed.messages.last().isError)
        assertSame(failed, InterruptedMessages.confirm(failed))
    }

    private fun session(vararg contents: Pair<MessageRole, String>, runs: List<SubagentRun> = emptyList()) = AgentSession(
        id = "s", projectId = "p", title = "t",
        messages = contents.mapIndexed { i, (role, text) -> ChatMessage(id = "m$i", role = role, content = text) },
        subagentRuns = runs
    )

    @Test
    fun keepsDirectionLogAndReplacesProgressTail() {
        val text = "지침 설명\n\n【지침 1/3】\n▶ s1: 작성\n\n⏳ 서브 작업 중 (위쪽 표시에서 확인)"
        assertEquals("지침 설명\n\n【지침 1/3】\n▶ s1: 작성\n\n중단", InterruptedMessages.close(text, "중단"))
    }

    @Test
    fun removesCliProgressLogWithBlankLines() {
        assertEquals("중단", InterruptedMessages.close("⏳ 작업 진행 로그:\n💬 a\n\n💬 b", "중단"))
        assertEquals("중단", InterruptedMessages.close("응답 대기 중...", "중단"))
    }

    @Test
    fun leavesFinishedAnswersAlone() {
        assertNull(InterruptedMessages.close("완료된 답\n\n⏳ 라는 이모지를 설명한 문장", "중단"))
        val done = session(MessageRole.USER to "q", MessageRole.ASSISTANT to "답")
        assertSame(done, InterruptedMessages.interrupt(done, "중단", "note"))
    }

    @Test
    fun interruptsOnlyCurrentTurnAndRunningSubs() {
        val s = session(
            MessageRole.USER to "q1", MessageRole.ASSISTANT to "⏳ 작업 중...",
            MessageRole.USER to "q2", MessageRole.ASSISTANT to "⏳ 메인이 작업을 판단하는 중...",
            runs = listOf(SubagentRun("a", "s1", "p", status = "running"), SubagentRun("b", "s2", "p", status = "done"))
        )
        val out = InterruptedMessages.interrupt(s, "중단", "note")
        assertEquals("⏳ 작업 중...", out.messages[1].content)
        assertEquals("중단", out.messages[3].content)
        assertEquals(listOf("cancelled", "done"), out.subagentRuns.map { it.status })
    }
}
