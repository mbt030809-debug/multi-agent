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
    fun cliRecordBeforeCompactionIsNotReadAgain() {
        val compacted = com.mbta.app.model.AgentSession(id = "s", projectId = "p", title = "t", freshConversation = true)
        assertEquals("", RemoteMerge.cliIdToRead(compacted, "claude", "압축 전"))
        assertEquals("", RemoteMerge.cliIdToRead(compacted, "agy", "압축 전"))
        // 새 대화로 답을 받은 뒤에는 그 대화를 읽음. Claude 는 세션에 옛 ID 가 남아 있어도 저장된 ID 로 이어감
        val stale = compacted.copy(freshConversation = false, cliSessionId = "압축 전")
        assertEquals("새 대화", RemoteMerge.cliIdToRead(stale, "claude", "새 대화"))
        assertEquals("압축 전", RemoteMerge.cliIdToRead(stale, "claude", ""))
        assertEquals("불러온 대화", RemoteMerge.cliIdToRead(stale.copy(cliSessionId = "불러온 대화"), "agy", "저장된 대화"))
        assertEquals("저장된 대화", RemoteMerge.cliIdToRead(stale.copy(cliSessionId = ""), "agy", "저장된 대화"))
    }

    @Test
    fun questionAnswerMissingFromWebKeepsItsPlaceAndDoesNotBlockMerge() {
        val answer = user("▪ 어느 쪽?\n→ 가").let { it.copy(id = com.mbta.app.model.QUESTION_ANSWER_ID_PREFIX + "1") }
        val local = listOf(user("하나"), answer, ai("답의 앞부분"))
        val merged = RemoteMerge.merge(local, listOf(user("하나"), ai("답의 앞부분과 나머지"), user("둘"), ai("답2")))
        assertEquals(listOf("하나", "▪ 어느 쪽?\n→ 가", "답의 앞부분과 나머지", "둘", "답2"), merged?.texts())

        // CLI 기록에는 답이 사용자 글로 남으므로 겹쳐 붙지 않음
        val cli = RemoteMerge.merge(local, listOf(user("하나"), user("▪ 어느 쪽?\n→ 가"), ai("답의 앞부분과 나머지")))
        assertEquals(listOf("하나", "▪ 어느 쪽?\n→ 가", "답의 앞부분과 나머지"), cli?.texts())
    }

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

    @Test
    fun completedReplyWithToolLogAndTokensIsNotOverwrittenByLogFetch() {
        val localReply = ChatMessage(
            id = "msg_keep_1",
            role = MessageRole.ASSISTANT,
            content = "버그를 수정했습니다.\n\n⏳ 작업 진행 로그:\nread_file(a.kt)\nedit_file(a.kt)",
            timestamp = 1234L,
            inputTokens = 1200L,
            outputTokens = 300L,
            agentName = "Antigravity"
        )
        val local = listOf(user("고쳐줘"), localReply)
        val fetched = listOf(user("고쳐줘"), ai("버그를 수정했습니다.")).map(::logged)

        assertNull(RemoteMerge.merge(local, fetched))
    }

    @Test
    fun backgroundProgressAndCompletionPreserveEarlierReplyMeta() {
        val initialReply = ChatMessage(
            id = "msg_keep_2",
            role = MessageRole.ASSISTANT,
            content = "CI 시작했습니다.\n\n⏳ 작업 진행 로그:\nrun_command(gh workflow run)",
            timestamp = 5000L,
            inputTokens = 500L,
            outputTokens = 100L,
            agentName = "Antigravity"
        )
        val withBgProgress = RemoteMerge.merge(
            local = listOf(user("CI 돌려줘"), initialReply),
            fetched = listOf(
                user("CI 돌려줘"),
                ai("CI 시작했습니다."),
                ai("⏳ 작업 진행 로그:\n🔄 백그라운드 실행 중: run_command(watch)")
            ).map(::logged)
        )
        assertEquals(3, withBgProgress?.size)
        assertEquals("msg_keep_2", withBgProgress?.get(1)?.id)
        assertEquals(500L, withBgProgress?.get(1)?.inputTokens)
        assertEquals(initialReply.content, withBgProgress?.get(1)?.content)
        assertEquals("⏳ 작업 진행 로그:\n🔄 백그라운드 실행 중: run_command(watch)", withBgProgress?.get(2)?.content)

        val completed = RemoteMerge.merge(
            local = withBgProgress!!,
            fetched = listOf(
                user("CI 돌려줘"),
                ai("CI 시작했습니다."),
                ai("CI 통과했습니다!")
            ).map(::logged)
        )
        assertEquals(3, completed?.size)
        assertEquals("msg_keep_2", completed?.get(1)?.id)
        assertEquals(initialReply.content, completed?.get(1)?.content)
        assertEquals("CI 통과했습니다!", completed?.get(2)?.content)
    }

    @Test
    fun imageAddressChangeIsStillTheSameReply() {
        val local = listOf(user("하나"), ai("그림 ![a](file:///w/1.png)"))
        val merged = RemoteMerge.merge(local, listOf(user("하나"), ai("그림 ![a](https://x.test/1.png?sig=2)")).map { logged(it) })

        assertNull(merged)
    }

    @Test
    fun replacedReplyKeepsTokensAndElapsedTime() {
        val old = ai("고쳤습니다").copy(inputTokens = 100L, outputTokens = 20L, elapsedMs = 65_000L)
        // 마지막 답
        val full = "먼저 원인을 보겠습니다\n\n고쳤습니다"
        val last = RemoteMerge.merge(listOf(user("고쳐 줘"), old), listOf(user("고쳐 줘"), ai(full)).map(::logged))!!.last()
        assertEquals(full, last.content)
        assertEquals(listOf(100L, 20L, 65_000L), listOf(last.inputTokens, last.outputTokens, last.elapsedMs))
        // 앞 턴의 답
        val local = listOf(user("고쳐 줘"), old, user("고마워"), ai("네"))
        val merged = RemoteMerge.merge(local, listOf(user("고쳐 줘"), ai(full), user("고마워"), ai("네")).map(::logged))!!
        assertEquals(full, merged[1].content)
        assertEquals(65_000L, merged[1].elapsedMs)
        assertEquals(0L, merged[3].elapsedMs)
    }
}
