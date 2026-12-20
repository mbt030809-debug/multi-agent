package com.mbta.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderGroupTest {
    @Test
    fun sameFolderSessionsStaySingleAndOrchFolderGetsItsOwnCard() {
        val s1 = AgentSession(id = "1", title = "단독", workDir = "~/solo")
        val s2 = AgentSession(id = "2", title = "엠비티1", workDir = "~/MbtA/")
        val s3 = AgentSession(id = "3", title = "폴더없음", workDir = "")
        val s4 = AgentSession(id = "4", title = "엠비티2", workDir = "~/MbtA", worktreePath = "~/MbtA/.wt/a")

        val plainEntries = groupSessionsByFolder(listOf(s1, s2, s3, s4))
        assertEquals(4, plainEntries.size)
        assertTrue(plainEntries.all { it is SessionNavEntry.Single })

        val orchEntries = groupSessionsByFolder(listOf(s1, s2, s3, s4), orchFolders = setOf("~/MbtA"))
        assertEquals(listOf("s:1", "f:~/MbtA", "s:2", "s:3", "s:4"), orchEntries.map { it.key })
        val card = orchEntries[1] as SessionNavEntry.FolderGroup
        assertEquals("MbtA", card.label)
        assertTrue(card.sessions.isEmpty())
    }

    @Test
    fun reorderByNavKeyMovesSingleAndOrchCardBothDirections() {
        val main = AgentSession(id = "m", title = "오케", workDir = "~/MbtA", isFolderMain = true, mainAiChosen = true)
        val s1 = AgentSession(id = "1", title = "단독1", workDir = "~/a")
        val s2 = AgentSession(id = "2", title = "폴더1", workDir = "~/MbtA")
        val s3 = AgentSession(id = "3", title = "폴더2", workDir = "~/MbtA")
        val s4 = AgentSession(id = "4", title = "단독2", workDir = "")

        val list = listOf(main, s1, s2, s3, s4)
        // 오케 폴더 그룹을 맨 끝(s:4 뒤)으로 드래그
        val movedRight = reorderSessionsByNavKey(list, "f:~/MbtA", "s:4")
        assertEquals(listOf("s:1", "s:4", "f:~/MbtA", "s:2", "s:3"), groupSessionsByFolder(movedRight).map { it.key })

        // 단독 세션을 맨 앞으로 드래그
        val movedLeft = reorderSessionsByNavKey(movedRight, "s:4", "s:1")
        assertEquals(listOf("s:4", "s:1", "f:~/MbtA", "s:2", "s:3"), groupSessionsByFolder(movedLeft).map { it.key })

        // 같은 폴더의 세션 하나만 옮기면 그 세션만 움직임 (메인창 카드는 그 폴더의 첫 세션 앞을 따라감)
        val movedOne = reorderSessionsByNavKey(movedLeft, "s:3", "s:4")
        assertEquals(listOf("f:~/MbtA", "s:3", "s:4", "s:1", "s:2"), groupSessionsByFolder(movedOne).map { it.key })
        assertEquals(list.map { it.id }.toSet(), movedOne.map { it.id }.toSet())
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
    fun sameFolderSessionsFollowSortModeIndividually() {
        val old = AgentSession(id = "old", title = "가", workDir = "~/MbtA", createdAt = 100L)
        val new = AgentSession(id = "new", title = "나", workDir = "~/MbtA", createdAt = 200L)
        fun order(mode: SessionSortMode) = groupSessionsByFolder(listOf(old, new), mode).map { it.key }

        assertEquals(listOf("s:new", "s:old"), order(SessionSortMode.RECENT))
        assertEquals(listOf("s:old", "s:new"), order(SessionSortMode.NAME))
    }

    @Test
    fun folderMainRecentActivityUpdatesOrchCardRecentOrder() {
        val solo = AgentSession(id = "solo", title = "단독", workDir = "~/solo", createdAt = 200L)
        val sub1 = AgentSession(id = "s1", title = "서브1", workDir = "~/MbtA", createdAt = 100L)
        val sub2 = AgentSession(id = "s2", title = "서브2", workDir = "~/MbtA", createdAt = 150L)

        // 폴더 메인 시각이 없으면 오케 카드는 맨 뒤
        val withoutMain = groupSessionsByFolder(listOf(solo, sub1, sub2), SessionSortMode.RECENT, orchFolders = setOf("~/MbtA"))
        assertEquals(listOf("s:solo", "s:s2", "s:s1", "f:~/MbtA"), withoutMain.map { it.key })

        // 폴더 메인 최근 활동 시각(500)이 전달되면 오케 카드가 맨 앞
        val withMain = groupSessionsByFolder(
            listOf(solo, sub1, sub2),
            SessionSortMode.RECENT,
            orchFolders = setOf("~/MbtA"),
            folderMainRecent = mapOf("~/MbtA" to 500L)
        )
        assertEquals(listOf("f:~/MbtA", "s:solo", "s:s2", "s:s1"), withMain.map { it.key })
    }
}
