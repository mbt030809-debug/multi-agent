package com.mbta.app.model

import com.mbta.app.model.AgentSession
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test

class InterruptedMessagesTest {
    @Test
    fun conversationThatContinuesElsewhereIsNotCalledInterrupted() {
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
        // 다시 켜기를 반복해도 중단으로 바뀌지 않음
        assertSame(waiting, InterruptedMessages.interrupt(waiting, InterruptedMessages.RESTARTED, "note"))
    }

    private fun session(vararg contents: Pair<MessageRole, String>) = AgentSession(
        id = "s", projectId = "p", title = "t",
        messages = contents.mapIndexed { i, (role, text) -> ChatMessage(id = "m$i", role = role, content = text) }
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
    fun finishedAnswerWithToolLogIsNotCalledInterrupted() {
        val body = "답\n\n⏳ 작업 진행 로그:\n🔧 git status"
        val done = session(MessageRole.USER to "q", MessageRole.ASSISTANT to body)
            .let { s -> s.copy(messages = s.messages.map { if (it.role == MessageRole.ASSISTANT) it.copy(outputTokens = 7) else it }) }
        assertSame(done, InterruptedMessages.interrupt(done, InterruptedMessages.RESTARTED, "note"))
        // 토큰 수가 없으면 아직 받는 중이던 글
        val running = session(MessageRole.USER to "q", MessageRole.ASSISTANT to body)
        assertEquals("답\n\n${InterruptedMessages.RESTARTED}", InterruptedMessages.interrupt(running, InterruptedMessages.RESTARTED, "note").messages.last().content)
    }

    @Test
    fun removesWrongRestartNoticeOnlyFromFinishedAnswers() {
        val text = "답\n\n${InterruptedMessages.RESTARTED}"
        val wrong = AgentSession(
            id = "s", projectId = "p", title = "t",
            messages = listOf(
                ChatMessage(id = "a", role = MessageRole.ASSISTANT, content = text, outputTokens = 7, isError = true),
                ChatMessage(id = "b", role = MessageRole.ASSISTANT, content = text, isError = true)
            )
        )
        val out = InterruptedMessages.unflag(wrong)
        assertEquals("답", out.messages[0].content)
        assertFalse(out.messages[0].isError)
        assertEquals(wrong.messages[1], out.messages[1])
        assertSame(out, InterruptedMessages.unflag(out))
    }

    @Test
    fun interruptsOnlyCurrentTurn() {
        val s = session(
            MessageRole.USER to "q1", MessageRole.ASSISTANT to "⏳ 작업 중...",
            MessageRole.USER to "q2", MessageRole.ASSISTANT to "⏳ 메인이 작업을 판단하는 중..."
        )
        val out = InterruptedMessages.interrupt(s, "중단", "note")
        assertEquals("⏳ 작업 중...", out.messages[1].content)
        assertEquals("중단", out.messages[3].content)
    }

    @Test
    fun closesOrchestratorWorkerAndMainWaitingLinesToo() {
        // 서브의 '배분된 작업을 실행 중' 줄과 메인의 대기 줄이 재시작 뒤에도 진행 중으로 남지 않음 (남으면 끝난 일로 오해해 단계를 완료로 고침)
        listOf("⏳ 배분된 작업을 실행 중...", "⏳ 새 서브 2개의 AI·모델 선택을 기다리는 중...", "⏳ 팀원 컨텍스트 압축이 끝나길 기다리는 중...", "⏳ 배분 형식 오류로 메인에 다시 요청하는 중... (1/2)").forEach {
            assertEquals("중단", InterruptedMessages.close(it, "중단"))
        }
    }

}

