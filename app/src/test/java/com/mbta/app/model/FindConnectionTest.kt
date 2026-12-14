package com.mbta.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FindConnectionTest {
    private val web = AiConnection(id = "w", name = "Claude (계정)", kind = ConnectionKind.CLAUDE_WEB)
    private val code = AiConnection(id = "cc", name = "Claude Code", kind = ConnectionKind.REMOTE_CONTROL)
    private val agy = AiConnection(id = "ag", name = "Antigravity", kind = ConnectionKind.REMOTE_CONTROL)
    private val all = listOf(web, code, agy)

    private fun find(name: String, prefer: AiConnection? = null) = findConnectionByName(all, name, prefer)?.id

    @Test
    fun matchesIdNamePartAndKindInOrder() {
        assertEquals("ag", find("ag"))
        assertEquals("cc", find("claude-code"))
        assertEquals("w", find("claude"))
        assertEquals("ag", find("gravity"))
        assertEquals("w", find("CLAUDE_WEB"))
        assertEquals("cc", find("로컬 브릿지"))
    }

    @Test
    fun prefersGivenConnectionOnlyAmongMatches() {
        assertEquals("ag", find("remote_control", prefer = agy))
        assertEquals("cc", find("Claude Code", prefer = agy))
    }

    @Test
    fun blankOrUnknownIsNull() {
        assertNull(find(" "))
        assertNull(find("--"))
        assertNull(find("Codex"))
    }
}
