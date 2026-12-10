package com.mbta.app.webview

import com.mbta.app.model.ExternalSessionItem
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionListMergeTest {
    private fun item(id: String, title: String = id) = ExternalSessionItem(id = id, title = title)

    @Test
    fun newItemsGoOnTopAndOthersStay() {
        val merged = SessionListMerge.merge(listOf(item("a"), item("b")), listOf(item("n")))
        assertEquals(listOf("n", "a", "b"), merged.map { it.id })
    }

    @Test
    fun readItemMovesUpWithNewTitleWithoutDuplicate() {
        val merged = SessionListMerge.merge(listOf(item("a"), item("b", "old")), listOf(item("b", "new")))
        assertEquals(listOf("b", "a"), merged.map { it.id })
        assertEquals("new", merged.first().title)
    }

    @Test
    fun listIsCapped() {
        val remembered = List(SessionListMerge.MAX_ITEMS) { item("r$it") }
        assertEquals(SessionListMerge.MAX_ITEMS, SessionListMerge.merge(remembered, listOf(item("n"))).size)
    }
}
