package com.mbta.app.chat

import com.mbta.app.model.AgentSession
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerNoticeTest {
    private fun ask(options: String, extra: String = "") =
        """<<ASK>>{"question":"어느 쪽?","options":[$options]$extra}<</ASK>>"""

    private fun a2ui(components: String) =
        "```a2ui\n{\"version\":\"1.0\",\"updateComponents\":{\"surfaceId\":\"s\",\"components\":[$components]}}\n```"

    private val root = """{"id":"root","component":"Column","children":["t","p","b"]},{"id":"t","component":"Text","text":"무엇?"}"""
    private val send = """{"id":"b","component":"Button","child":"bl","action":{"event":{"name":"ask_submit","context":{"v":{"path":"/v"}}}}},{"id":"bl","component":"Text","text":"보내기"}"""
    private fun picker(variant: String, options: String) =
        """{"id":"p","component":"ChoicePicker","variant":"$variant","value":{"path":"/v"},"options":[$options]}"""

    @Test
    fun `일반 답은 완료 알림이고 긴급하지 않다`() {
        val n = answerNotice("Claude", "끝났습니다")
        assertEquals("✅ Claude 응답 완료", n.title)
        assertFalse(n.urgent)
        assertTrue(n.actions.isEmpty())
    }

    @Test
    fun `단일 선택 3개 이하는 질문 문구와 선택 버튼을 붙인다`() {
        val n = answerNotice("Claude", ask(""" "가","나","다" """))
        assertEquals("❓ Claude 확인 대기 중", n.title)
        assertEquals("어느 쪽?", n.body)
        assertTrue(n.urgent)
        assertEquals(listOf("가", "나", "다"), n.actions)
    }

    @Test
    fun `4개 이상이나 다중 선택은 버튼 없는 질문 알림이다`() {
        listOf(ask(""" "1","2","3","4" """), ask(""" "가","나" """, ""","multiSelect":true""")).forEach {
            val n = answerNotice("Claude", it)
            assertTrue(n.title.startsWith("❓"))
            assertTrue(n.actions.isEmpty())
        }
    }

    @Test
    fun `A2UI 단일 선택 질문은 고른 값을 보내는 버튼이 된다`() {
        val n = answerNotice("Claude", a2ui("$root,${picker("mutuallyExclusive", """"가","나"""")},$send"))
        assertEquals("무엇?", n.body)
        assertEquals(listOf("가", "나"), n.actions.map(::actionReply))
    }

    @Test
    fun `A2UI 다중 선택과 입력칸 폼은 앱에서 답한다`() {
        val multi = a2ui("$root,${picker("multipleSelection", """"가","나"""")},$send")
        val input = a2ui("""$root,{"id":"p","component":"TextField","value":{"path":"/v"}},$send""")
        listOf(multi, input).forEach { assertTrue(questionSignalOf(it)!!.actions.isEmpty()) }
    }

    @Test
    fun `다음 작업 버튼만 있는 카드나 글 모양 질문은 질문이 아니다`() {
        val next = a2ui("""$root,{"id":"b","component":"Button","child":"t","action":{"event":{"name":"run_build"}}}""")
        assertNull(questionSignalOf(next))
        assertNull(questionSignalOf("진행할까요?"))
        assertNull(questionSignalOf("고르세요\n1. 가\n2. 나"))
    }

    @Test
    fun `권한 승인 질문은 경고 알림이고 허용 거부 버튼이 붙는다`() {
        val n = answerNotice("Claude", ask(""" "허용","거부" """))
        assertEquals("⚠️ Claude 권한 승인 필요", n.title)
        assertEquals(listOf("허용", "거부"), n.actions)
    }

    @Test
    fun `오류 알림은 사유 한 줄과 재진행 버튼이다`() {
        val n = errorNotice("Claude", "⚠️ 연결 실패\n자세한 내용")
        assertEquals("❌ Claude 작업 오류", n.title)
        assertEquals("⚠️ 연결 실패", n.body)
        assertEquals("재진행", actionLabel(n.actions.single()))
        assertEquals(RETRY_REPLY, actionReply(n.actions.single()))
    }

    @Test
    fun `지난 알림의 버튼은 다시 보내지 않는다`() {
        val user = ChatMessage(id = "u", role = MessageRole.USER, content = "해 줘")
        val error = ChatMessage(id = "e", role = MessageRole.ASSISTANT, content = "실패", isError = true)
        val s = AgentSession(id = "s", title = "t", connectionId = "c", messages = listOf(user, error))
        assertTrue(canRunNoticeAction(s, "e", RETRY_REPLY, working = false))
        assertFalse(canRunNoticeAction(s, "e", RETRY_REPLY, working = true))
        // 재진행으로 같은 글을 다시 보낸 뒤에는 그 오류 글이 없음
        assertFalse(canRunNoticeAction(s.copy(messages = listOf(user)), "e", RETRY_REPLY, working = false))
        assertTrue(canRunNoticeAction(s, "e", "가", working = false))
        assertFalse(canRunNoticeAction(s.copy(messages = s.messages + user.copy(id = "u2")), "e", "가", working = false))
    }
}
