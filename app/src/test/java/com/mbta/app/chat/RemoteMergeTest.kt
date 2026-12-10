package com.mbta.app.chat

import com.mbta.app.model.InterruptedMessages
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RemoteMergeTest {
    private var n = 0
    private fun user(text: String) = ChatMessage(id = "m${n++}", role = MessageRole.USER, content = text)
    private fun ai(text: String, error: Boolean = false) =
        ChatMessage(id = "m${n++}", role = MessageRole.ASSISTANT, content = text, isError = error)
    private fun system(text: String) = ChatMessage(id = "m${n++}", role = MessageRole.SYSTEM, content = text)
    private fun List<ChatMessage>.texts() = map { it.content }

    @Test
    fun replacedReplyKeepsItsTime() {
        val local = listOf(user("하나"), ai("옛 답").copy(timestamp = 100L))
        val merged = RemoteMerge.merge(local, listOf(user("하나"), ai("새 답")).map { logged(it) })

        assertEquals("새 답", merged?.last()?.content)
        assertEquals(100L, merged?.last()?.timestamp)
    }

    @Test
    fun appendsTurnsMadeElsewhere() {
        val local = listOf(user("하나"), ai("답1"))
        val merged = RemoteMerge.merge(local, listOf(user("하나"), ai("답1"), user("둘"), ai("답2")))

        assertEquals(listOf("하나", "답1", "둘", "답2"), merged?.texts())
    }

    @Test
    fun longConversationUpdatesEvenWhenFetchedListIsShorter() {
        val local = (1..30).flatMap { listOf(user("질문 $it"), ai("답 $it")) }
        val fetched = (21..31).flatMap { listOf(user("질문 $it"), ai("답 $it")) }

        val merged = RemoteMerge.merge(local, fetched)

        assertEquals(local.texts() + listOf("질문 31", "답 31"), merged?.texts())
    }

    @Test
    fun interruptedReplyIsReplacedByFinishedReply() {
        val local = listOf(user("하나"), ai("앞부분\n\n${InterruptedMessages.RESTARTED}", error = true))

        val merged = RemoteMerge.merge(local, listOf(user("하나"), ai("완성된 답")))

        assertEquals(listOf("하나", "완성된 답"), merged?.texts())
        assertEquals(false, merged?.last()?.isError)
    }

    @Test
    fun replyBeingCheckedIsReplacedByReadReply() {
        val local = listOf(user("하나"), ai("앞부분\n\n${InterruptedMessages.CHECKING}"))

        assertEquals(listOf("하나", "완성된 답"), RemoteMerge.merge(local, listOf(user("하나"), ai("완성된 답")))?.texts())
    }

    @Test
    fun cutShortReplyIsExtended() {
        val start = "답의 앞부분은 이렇게 시작합니다"
        val full = "$start. 그리고 앱이 꺼진 동안 이어진 긴 뒷부분이 더 있습니다"

        assertEquals(listOf("하나", full), RemoteMerge.merge(listOf(user("하나"), ai(start)), listOf(user("하나"), ai(full)))?.texts())
    }

    @Test
    fun replyBeingWrittenIsFollowed() {
        val local = listOf(user("하나"), ai("가나다라마바사아자차카"))

        assertEquals(listOf("하나", "가나다라마바사아자차카타"), RemoteMerge.merge(local, listOf(user("하나"), ai("가나다라마바사아자차카타")))?.texts())
        assertNull(RemoteMerge.merge(local, listOf(user("하나"), ai("전혀 다른 내용의 더 긴 답변 글입니다"))))
        assertNull(RemoteMerge.merge(local, listOf(user("하나"), ai("가나다라"))))
    }

    @Test
    fun sameConversationChangesNothing() {
        val local = listOf(user("하나"), system("안내"), ai("**답**"))

        assertNull(RemoteMerge.merge(local, listOf(user("하나"), ai("답"))))
    }

    @Test
    fun repeatedMessageKeepsEarlierPosition() {
        val local = listOf(user("시작"), ai("답0"), user("계속"), ai("답1"))
        val fetched = listOf(user("시작"), ai("답0"), user("계속"), ai("답1"), user("계속"), ai("답2"))

        assertEquals(local.texts() + listOf("계속", "답2"), RemoteMerge.merge(local, fetched)?.texts())
        assertNull(RemoteMerge.merge(fetched, fetched))
    }

    @Test
    fun unknownConversationIsNotMixedIn() {
        assertNull(RemoteMerge.merge(listOf(user("하나"), ai("답")), listOf(user("다른 대화"), ai("다른 답"))))
        assertNull(RemoteMerge.merge(listOf(user("하나")), emptyList()))
    }

    @Test
    fun emptySessionTakesFetchedList() {
        assertEquals(listOf("하나", "답"), RemoteMerge.merge(emptyList(), listOf(user("하나"), ai("답")))?.texts())
    }

    private fun logged(m: ChatMessage) = m.copy(id = com.mbta.app.model.FROM_LOG_ID_PREFIX + m.id)

    @Test
    fun replyFromLogReplacesDifferentLocalReply() {
        // 화면에서 읽어 저장한 답(단계 이름 포함)에 알림 뒤의 답이 붙지 않던 경우
        val local = listOf(user("고쳐"), ai("고치겠습니다.\nRun fixed rowText\n고쳤습니다."), user("설치해"), ai("설치됨"))
        val fetched = listOf(user("고쳐"), ai("고치겠습니다.\n\n고쳤습니다.\n\n설치했습니다."), user("설치해"), ai("설치됨")).map(::logged)

        val merged = RemoteMerge.merge(local, fetched)

        assertEquals(listOf("고쳐", "고치겠습니다.\n\n고쳤습니다.\n\n설치했습니다.", "설치해", "설치됨"), merged?.texts())
    }

    @Test
    fun replyFromLogThatMatchesIsLeftAlone() {
        val local = listOf(user("질문"), ai("답 **굵게**"))

        assertNull(RemoteMerge.merge(local, listOf(user("질문"), ai("답 굵게")).map(::logged)))
    }
}
