package com.mbta.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderGroupTest {
    @Test
    fun groupsOnlyOrchFoldersAndKeepsNormalSessionsSingle() {
        val s1 = AgentSession(id = "1", title = "단독", workDir = "~/solo")
        val s2 = AgentSession(id = "2", title = "엠비티1", workDir = "~/MbtA/")
        val s3 = AgentSession(id = "3", title = "폴더없음", workDir = "")
        val s4 = AgentSession(id = "4", title = "엠비티2", workDir = "~/MbtA", worktreePath = "~/MbtA/.wt/a")

        val plainEntries = groupSessionsByFolder(listOf(s1, s2, s3, s4))
        assertEquals(4, plainEntries.size)
        assertTrue(plainEntries.all { it is SessionNavEntry.Single })

        val orchEntries = groupSessionsByFolder(listOf(s1, s2, s3, s4), orchFolders = setOf("~/MbtA"))
        assertEquals(3, orchEntries.size)
        assertTrue(orchEntries[0] is SessionNavEntry.Single)
        assertTrue(orchEntries[1] is SessionNavEntry.FolderGroup)
        val grp = orchEntries[1] as SessionNavEntry.FolderGroup
        assertEquals("~/MbtA", grp.folderKey)
        assertEquals("MbtA", grp.label)
        assertEquals(listOf("2", "4"), grp.sessions.map { it.id })
        assertTrue(orchEntries[2] is SessionNavEntry.Single)
    }

    @Test
    fun reorderByNavKeyMovesSingleAndOrchFolderGroupBothDirections() {
        val main = AgentSession(id = "m", title = "오케", workDir = "~/MbtA", isFolderMain = true, mainAiChosen = true)
        val s1 = AgentSession(id = "1", title = "단독1", workDir = "~/a")
        val s2 = AgentSession(id = "2", title = "폴더1", workDir = "~/MbtA")
        val s3 = AgentSession(id = "3", title = "폴더2", workDir = "~/MbtA")
        val s4 = AgentSession(id = "4", title = "단독2", workDir = "")

        val list = listOf(main, s1, s2, s3, s4)
        // 오케 폴더 그룹을 맨 끝(s:4 뒤)으로 드래그
        val movedRight = reorderSessionsByNavKey(list, "f:~/MbtA", "s:4")
        assertEquals(listOf("s:1", "s:4", "f:~/MbtA"), groupSessionsByFolder(movedRight).map { it.key })

        // 단독 세션을 맨 앞으로 드래그
        val movedLeft = reorderSessionsByNavKey(movedRight, "s:4", "s:1")
        assertEquals(listOf("s:4", "s:1", "f:~/MbtA"), groupSessionsByFolder(movedLeft).map { it.key })
    }

    @Test
    fun reorderKeepsFolderMainsThatAreNotShownInTheList() {
        val main = AgentSession(id = "m", title = "메인", workDir = "~/MbtA", isFolderMain = true)
        val s1 = AgentSession(id = "1", title = "단독", workDir = "~/a")
        val s2 = AgentSession(id = "2", title = "폴더1", workDir = "~/MbtA")
        val s3 = AgentSession(id = "3", title = "폴더2", workDir = "~/MbtA")

        val moved = reorderSessionsByNavKey(listOf(main, s1, s2, s3), "s:1", "f:~/MbtA")
        assertEquals(setOf("m", "1", "2", "3"), moved.map { it.id }.toSet())
        assertEquals(4, moved.size)
    }

    @Test
    fun sortModesAndPinnedOrderWorkCorrectly() {
        val a = AgentSession(id = "a", title = "다", createdAt = 100L)
        val b = AgentSession(id = "b", title = "가", createdAt = 200L, pinnedOrder = 20L)
        val c = AgentSession(id = "c", title = "나", createdAt = 300L)
        val d = AgentSession(id = "d", title = "라", createdAt = 50L, pinnedOrder = 10L)

        // 핀 고정된 항목은 항상 유저가 고정한 순서(d -> b)대로 좌측 고정
        assertEquals(
            listOf("s:d", "s:b", "s:c", "s:a"),
            groupSessionsByFolder(listOf(a, b, c, d), SessionSortMode.RECENT).map { it.key }
        )
        assertEquals(
            listOf("s:d", "s:b", "s:c", "s:a"),
            groupSessionsByFolder(listOf(a, b, c, d), SessionSortMode.NAME).map { it.key }
        )
        assertEquals(
            listOf("s:d", "s:b", "s:a", "s:c"),
            groupSessionsByFolder(listOf(a, b, c, d), SessionSortMode.MANUAL).map { it.key }
        )
    }

    @Test
    fun folderChildrenFollowSortMode() {
        val old = AgentSession(id = "old", title = "가", workDir = "~/MbtA", createdAt = 100L)
        val new = AgentSession(id = "new", title = "나", workDir = "~/MbtA", createdAt = 200L)
        fun order(mode: SessionSortMode) =
            (groupSessionsByFolder(listOf(old, new), mode, orchFolders = setOf("~/MbtA")).single() as SessionNavEntry.FolderGroup).sessions.map { it.id }

        assertEquals(listOf("new", "old"), order(SessionSortMode.RECENT))
        assertEquals(listOf("old", "new"), order(SessionSortMode.NAME))
    }

    @Test
    fun folderMainRecentActivityUpdatesFolderGroupRecentOrder() {
        val solo = AgentSession(id = "solo", title = "단독", workDir = "~/solo", createdAt = 200L)
        val sub1 = AgentSession(id = "s1", title = "서브1", workDir = "~/MbtA", createdAt = 100L)
        val sub2 = AgentSession(id = "s2", title = "서브2", workDir = "~/MbtA", createdAt = 150L)

        // 폴더 메인 시각이 없으면 solo(200)가 MbtA(150)보다 앞
        val withoutMain = groupSessionsByFolder(listOf(solo, sub1, sub2), SessionSortMode.RECENT, orchFolders = setOf("~/MbtA"))
        assertEquals(listOf("s:solo", "f:~/MbtA"), withoutMain.map { it.key })

        // 폴더 메인 최근 활동 시각(500)이 전달되면 MbtA가 solo보다 앞
        val withMain = groupSessionsByFolder(
            listOf(solo, sub1, sub2),
            SessionSortMode.RECENT,
            orchFolders = setOf("~/MbtA"),
            folderMainRecent = mapOf("~/MbtA" to 500L)
        )
        assertEquals(listOf("f:~/MbtA", "s:solo"), withMain.map { it.key })
    }
}
