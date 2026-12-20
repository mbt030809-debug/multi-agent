package com.mbta.app.ui

import com.mbta.app.model.AgentSession
import com.mbta.app.model.SessionNavEntry
import com.mbta.app.model.groupSessionsByFolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TabScrollTest {
    private fun s(id: String, dir: String = "") = AgentSession(id = id, title = id, workDir = dir)

    // 목록: a, 오케 폴더(f1)의 메인창 카드, b, d, c  (같은 폴더의 세션은 합치지 않음)
    private val entries: List<SessionNavEntry> = groupSessionsByFolder(listOf(s("a"), s("b", "/f1"), s("d"), s("c", "/f1")), orchFolders = setOf("/f1"))

    @Test
    fun `선택된 카드의 key 는 정렬을 거친 목록 기준이고 세션은 자기 카드다`() {
        assertEquals(listOf("s:a", "f:/f1", "s:b", "s:d", "s:c"), entries.map { it.key })
        assertEquals("s:a", selectedNavKey(entries, null, "a"))
        assertEquals("s:c", selectedNavKey(entries, null, "c"))
        assertEquals("s:d", selectedNavKey(entries, null, "d"))
        assertNull(selectedNavKey(entries, null, "없는 세션"))
        assertNull(selectedNavKey(entries, null, null))
    }

    @Test
    fun `폴더를 보고 있으면 그 폴더 카드가 선택된 카드다`() {
        assertEquals("f:/f1", selectedNavKey(entries, "/f1/", "a"))
        // 묶음이 없는 폴더(서브가 하나)는 그 폴더의 단독 카드
        val single = groupSessionsByFolder(listOf(s("a"), s("x", "/solo")))
        assertEquals("s:x", selectedNavKey(single, "/solo", "a"))
        // 없는 폴더는 선택된 세션으로
        assertEquals("s:a", selectedNavKey(single, "/없음", "a"))
    }

    @Test
    fun `이미 통째로 보이는 카드는 움직이지 않고 안 보이거나 일부만 보이면 그 순번으로 간다`() {
        assertTrue(tabCardFullyVisible(10, 100, 0, 360))
        assertTrue(tabCardFullyVisible(0, 100, 0, 360))
        assertFalse(tabCardFullyVisible(-20, 100, 0, 360))
        assertFalse(tabCardFullyVisible(300, 100, 0, 360))
        assertNull(scrollTargetForSelected(2, 5, selectedFullyVisible = true))
        assertEquals(4, scrollTargetForSelected(4, 5, selectedFullyVisible = false))
        // 첫 카드가 선택됐는데 오른쪽으로 밀려 있으면 맨 왼쪽(0)으로
        assertEquals(0, scrollTargetForSelected(0, 5, selectedFullyVisible = false))
        assertNull(scrollTargetForSelected(-1, 5, selectedFullyVisible = false))
        assertNull(scrollTargetForSelected(5, 5, selectedFullyVisible = false))
    }

    @Test
    fun `순서가 바뀌어 맨 앞에 보이던 카드가 옮겨 가면 보던 자리로 되돌린다`() {
        val old = listOf("a", "b", "c", "d", "e")
        // 맨 앞에 보이던 c(2번째 순번 2, 어긋남 -7)가 맨 앞으로 올라감 → 같은 순번·어긋남으로 고정
        assertEquals(2 to -7, pinnedScrollAfterReorder(old, listOf("c", "a", "b", "d", "e"), 2, -7))
        // 보이던 카드가 그대로 제자리면 건드리지 않음
        assertNull(pinnedScrollAfterReorder(old, listOf("b", "a", "c", "d", "e"), 2, -7))
        // 순서가 같거나 맨 앞 카드가 사라졌으면 그대로 둠
        assertNull(pinnedScrollAfterReorder(old, old, 2, 0))
        assertNull(pinnedScrollAfterReorder(old, listOf("a", "b", "d", "e"), 2, 0))
        // 처음(예전 목록 없음)과 목록이 짧아진 경우
        assertNull(pinnedScrollAfterReorder(emptyList(), old, 0, 0))
        assertEquals(1 to 0, pinnedScrollAfterReorder(listOf("a", "b", "c"), listOf("b", "c"), 2, 0)?.let { it.first.coerceAtMost(1) to it.second })
    }
}
