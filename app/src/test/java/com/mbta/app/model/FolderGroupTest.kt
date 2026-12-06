package com.mbta.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderGroupTest {
    @Test
    fun groupsTwoOrMoreSessionsInSameFolderAndKeepsSingleTopLevel() {
        val s1 = AgentSession(id = "1", title = "단독", workDir = "~/solo")
        val s2 = AgentSession(id = "2", title = "엠비티1", workDir = "~/MbtA/")
        val s3 = AgentSession(id = "3", title = "폴더없음", workDir = "")
        val s4 = AgentSession(id = "4", title = "엠비티2", workDir = "~/MbtA", worktreePath = "~/MbtA/.wt/a")

        val entries = groupSessionsByFolder(listOf(s1, s2, s3, s4))
        assertEquals(3, entries.size)

        assertTrue(entries[0] is SessionNavEntry.Single)
        assertEquals("1", (entries[0] as SessionNavEntry.Single).session.id)

        assertTrue(entries[1] is SessionNavEntry.FolderGroup)
        val grp = entries[1] as SessionNavEntry.FolderGroup
        assertEquals("~/MbtA", grp.folderKey)
        assertEquals("MbtA", grp.label)
        assertEquals(listOf("2", "4"), grp.sessions.map { it.id })

        assertTrue(entries[2] is SessionNavEntry.Single)
        assertEquals("3", (entries[2] as SessionNavEntry.Single).session.id)
    }
}
