package com.mbta.app.data

import com.mbta.app.model.AgentSession
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionOrderTest {
    private fun session(id: String, at: Long, project: String = "p") =
        AgentSession(id = id, projectId = project, title = "", createdAt = at)

    private val list = listOf(session("a", 1), session("b", 2), session("c", 3))

    private fun List<AgentSession>.ids() = map { it.id }

    @Test
    fun movesForwardAndBackward() {
        assertEquals(listOf("c", "a", "b"), list.moved("c", "a").ids())
        assertEquals(listOf("b", "c", "a"), list.moved("a", "c").ids())
    }

    @Test
    fun unknownIdKeepsOrder() {
        assertEquals(listOf("a", "b", "c"), list.moved("a", "x").ids())
    }

    @Test
    fun otherProjectSessionKeepsItsRelativeOrder() {
        val mixed = listOf(session("a", 1), session("x", 2, "q"), session("b", 3), session("y", 4, "q"))

        assertEquals(listOf("b", "a", "x", "y"), mixed.moved("b", "a").ids())
    }

    @Test
    fun numberFollowsSessionAfterMove() {
        val numbers = creationNumbers(list.moved("c", "a"))

        assertEquals(listOf(3, 1, 2), list.moved("c", "a").map { numbers[it.id] })
    }
}
