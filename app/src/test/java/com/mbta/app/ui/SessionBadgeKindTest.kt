package com.mbta.app.ui

import com.mbta.app.model.ChatMessage
import com.mbta.app.model.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionBadgeKindTest {
    private fun k(w: Boolean = false, e: Boolean = false, q: Boolean = false, u: Boolean = false) = sessionBadgeKind(w, e, q, u)

    @Test
    fun `완료했지만 아직 안 열어 본 세션은 달이 아니라 완료(새 결과)다`() {
        assertEquals(SessionBadgeKind.DONE_NEW, k(u = true))
        assertEquals(SessionBadgeKind.IDLE, k())
    }

    @Test
    fun `진행 중 오류 질문이 완료 미확인보다 먼저 보인다`() {
        assertEquals(SessionBadgeKind.WORKING, k(w = true, e = true, q = true, u = true))
        assertEquals(SessionBadgeKind.ERROR, k(e = true, q = true, u = true))
        assertEquals(SessionBadgeKind.QUESTION, k(q = true, u = true))
    }

    @Test
    fun `폴더 묶음은 일하는 세션이 있으면 새 결과 초록을 올리지 않는다`() {
        assertEquals(listOf(SessionBadgeKind.WORKING), folderGroupKinds(listOf(SessionBadgeKind.DONE_NEW, SessionBadgeKind.WORKING)))
        assertEquals(listOf(SessionBadgeKind.ERROR, SessionBadgeKind.DONE_NEW), folderGroupKinds(listOf(SessionBadgeKind.DONE_NEW, SessionBadgeKind.ERROR)))
        assertEquals(listOf(SessionBadgeKind.WORKING, SessionBadgeKind.QUESTION, SessionBadgeKind.ERROR), folderGroupKinds(listOf(SessionBadgeKind.ERROR, SessionBadgeKind.QUESTION, SessionBadgeKind.WORKING)))
        assertEquals(emptyList<SessionBadgeKind>(), folderGroupKinds(listOf(SessionBadgeKind.IDLE)))
    }

    @Test
    fun `오케 작업 재시도는 오류 느낌표가 아니라 진행 중이고 사용자 조치가 필요한 것만 느낌표와 물음표다`() {
        assertEquals(SessionBadgeKind.WORKING, laneBadgeKind("RETRYING"))
        assertEquals(SessionBadgeKind.WORKING, laneBadgeKind("RUNNING"))
        assertEquals(SessionBadgeKind.ERROR, laneBadgeKind("FAILED"))
        assertEquals(SessionBadgeKind.QUESTION, laneBadgeKind("WAITING_USER"))
        assertEquals(SessionBadgeKind.QUESTION, laneBadgeKind("WAITING_APPROVAL"))
        assertEquals(SessionBadgeKind.IDLE, laneBadgeKind("QUEUED"))
    }

    @Test
    fun `완료된 CLI 답의 작업 진행 로그는 백그라운드 진행 중으로 오판하지 않는다`() {
        val completedWithLog = ChatMessage(
            id = "msg_1",
            role = MessageRole.ASSISTANT,
            content = "수정을 마쳤습니다.\n\n⏳ 작업 진행 로그:\nedit_file(MainScreen.kt)",
            inputTokens = 1200L,
            outputTokens = 300L
        )
        val completedNoTokens = completedWithLog.copy(inputTokens = 0L, outputTokens = 0L)
        val pureBgProgress = ChatMessage(
            id = "log_1",
            role = MessageRole.ASSISTANT,
            content = "⏳ 작업 진행 로그:\n🔄 백그라운드 실행 중: run_command(test)"
        )
        val errorProgress = pureBgProgress.copy(isError = true)

        assertFalse(isBackgroundProgressMessage(completedWithLog))
        assertFalse(isBackgroundProgressMessage(completedNoTokens))
        assertTrue(isBackgroundProgressMessage(pureBgProgress))
        assertFalse(isBackgroundProgressMessage(errorProgress))
    }
}
