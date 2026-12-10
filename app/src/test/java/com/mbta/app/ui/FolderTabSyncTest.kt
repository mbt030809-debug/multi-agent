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
}
