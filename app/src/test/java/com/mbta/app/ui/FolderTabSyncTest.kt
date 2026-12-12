package com.mbta.app.ui

import com.mbta.app.model.AgentSession
import com.mbta.app.model.SessionNavEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FolderTabSyncTest {
    private fun s(id: String, dir: String) = AgentSession(id = id, projectId = "p", title = id, connectionId = "a", workDir = dir)
    private val mbta = listOf(s("linux", "~/MbtA"), s("app", "~/MbtA"))
    private val comic = listOf(s("c1", "~/comic"), s("c2", "~/comic"))
    private val groups = listOf(SessionNavEntry.FolderGroup("~/MbtA", "MbtA", mbta), SessionNavEntry.FolderGroup("~/comic", "comic", comic))

    @Test
    fun openingAnotherFolderMovesBodyToThatFolder() {
        // 다른 폴더(MbtA)의 실행 중 세션을 보던 중 comic 을 펼침 → comic 의 마지막으로 보던 세션, 없으면 첫 세션
        assertEquals("c2", folderBodyTarget("~/comic", comic, null, "linux", "c2"))
        assertEquals("c1", folderBodyTarget("~/comic", comic, null, "linux", null))
        // 지운 세션을 기억하고 있으면 첫 세션
        assertEquals("c1", folderBodyTarget("~/comic", comic, null, "linux", "gone"))
        // 다른 폴더의 메인창을 보던 중이어도 바꿈
        assertEquals("c1", folderBodyTarget("~/comic", comic, "~/MbtA", "linux", null))
    }

    @Test
    fun bodyAlreadyInFolderStaysPut() {
        assertNull(folderBodyTarget("~/comic", comic, null, "c2", "c1"))
        // 그 폴더의 메인창을 보는 중
        assertNull(folderBodyTarget("~/comic", comic, "~/comic", "linux", null))
    }

    @Test
    fun expandedTabFollowsBody() {
        // 펼친 탭이 없으면 그대로 접힌 상태
        assertNull(syncedExpandedFolder(null, null, "linux", groups))
        // comic 이 펼쳐진 채 MbtA 세션을 고르면(검색·알림 등) 탭도 MbtA 로
        assertEquals("~/MbtA", syncedExpandedFolder("~/comic", null, "linux", groups))
        // 폴더 메인창이면 그 폴더
        assertEquals("~/comic", syncedExpandedFolder("~/MbtA", "~/comic", "linux", groups))
        // 단독 세션이면 접음
        assertNull(syncedExpandedFolder("~/comic", null, "solo", groups))
    }

    @Test
    fun folderIsOrchOnlyWithChosenMain() {
        // 메인이 없으면 그냥 폴더
        assertEquals(false, isFolderOrch(null))
        // 만들어졌지만 AI 를 고르지 않은 빈 메인창도 아직 폴더
        assertEquals(false, isFolderOrch(AgentSession(id = "m", projectId = "p", title = "m", workDir = "~/comic", isFolderMain = true)))
        // 메인 AI 를 고르면 오케
        assertEquals(true, isFolderOrch(AgentSession(id = "m", projectId = "p", title = "m", workDir = "~/comic", isFolderMain = true, mainAiChosen = true)))
        // 예전 대화가 있는 메인창(고른 표시가 없던 시절)도 오케
        val old = AgentSession(id = "m", projectId = "p", title = "m", workDir = "~/comic", isFolderMain = true,
            messages = listOf(com.mbta.app.model.ChatMessage(id = "x", role = com.mbta.app.model.MessageRole.USER, content = "해줘")))
        assertEquals(true, isFolderOrch(old))
        // 일반 세션은 메인이 아님
        assertEquals(false, isFolderOrch(s("c1", "~/comic").copy(mainAiChosen = true)))
    }

    @Test
    fun `오케 폴더는 펼치지 않고 일반 폴더만 펼친다`() {
        val orch = setOf("/a")
        assertNull(visibleExpandedFolder("/a") { it in orch })
        assertEquals("/b", visibleExpandedFolder("/b") { it in orch })
        assertNull(visibleExpandedFolder(null) { true })
    }

    @Test
    fun `서브 답 알림 글은 완료·막힘·합쳐 취합 세 가지가 다르고 머리가 같다`() {
        val done = subAnsweredNote("화면", "결과")
        val failed = subAnsweredNote("화면", "결과", failed = true)
        val merged = subAnsweredNote("화면", "결과", merged = true)
        listOf(done, failed, merged).forEach { assertEquals(true, it.startsWith(com.mbta.app.chat.DEFERRED_RESUME_PREFIX)) }
        assertEquals(true, done.contains("[서브 결과]") && done.contains("남은 작업을 이어서"))
        assertEquals(true, failed.contains("막힘·실패") && failed.contains("[서브 결과]"))
        assertEquals(false, merged.contains("[서브 결과]"))
    }
}
