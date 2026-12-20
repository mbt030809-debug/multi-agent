package com.mbta.app.ui

import com.mbta.app.model.AgentSession
import com.mbta.app.model.SessionNavEntry
import com.mbta.app.model.groupSessionsByFolder
import com.mbta.app.model.orchFolderKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StartupFolderTest {
    private val main = AgentSession(id = "m", title = "메인", workDir = "/f/a", isFolderMain = true, mainAiChosen = true)
    private val sub = AgentSession(id = "s", title = "서브", workDir = "/f/a")
    private val plain = AgentSession(id = "p", title = "일반", workDir = "/f/b")
    private val unchosenMain = AgentSession(id = "u", title = "AI 미정", workDir = "/f/c", isFolderMain = true)
    private val unchosenSub = AgentSession(id = "us", title = "서브2", workDir = "/f/c")

    @Test
    fun savedFolderKeyOfOrchFolderReopensItsMainWindow() {
        assertEquals("/f/a", startupFolderKey("/f/a", "", listOf(main, sub, plain)))
        assertEquals("/f/a", startupFolderKey("/f/a/", "s", listOf(main, sub, plain)))
    }

    @Test
    fun savedSessionInOrchFolderOpensThatSession() {
        assertNull(startupFolderKey("", "s", listOf(main, sub, plain)))
        assertNull(startupFolderKey("/f/c", "s", listOf(main, sub, unchosenMain, unchosenSub)))
    }

    @Test
    fun unchosenFolderAndPlainSessionsKeepTheSavedSessionScreen() {
        assertNull(startupFolderKey("", "us", listOf(unchosenMain, unchosenSub)))
        assertNull(startupFolderKey("/f/c", "", listOf(unchosenMain, unchosenSub)))
        assertNull(startupFolderKey("", "p", listOf(main, sub, plain)))
        assertNull(startupFolderKey("", "", listOf(plain, main, sub)))
        assertNull(startupFolderKey("", "없는 세션", listOf(plain, main, sub)))
    }

    @Test
    fun savedMainSessionOpensItsMainWindow() {
        assertEquals("/f/a", startupFolderKey("", "m", listOf(main, sub, plain)))
    }

    @Test
    fun onlyNotificationOfTheMainOpensTheMainWindow() {
        val all = listOf(main, sub, plain, unchosenMain, unchosenSub)
        assertEquals("/f/a", notificationFolderKey("m", all))
        assertEquals("/f/c", notificationFolderKey("u", all))
        assertNull(notificationFolderKey("s", all))
        assertNull(notificationFolderKey("us", all))
        assertNull(notificationFolderKey("p", all))
        assertNull(notificationFolderKey("없는 세션", all))
    }

    @Test
    fun orchFolderKeyOpensItsMainWindow() {
        assertEquals("m", orchFolderMain("/f/a", listOf(main, sub, plain))?.id)
        assertEquals("m", orchFolderMain("/f/a/", listOf(main, plain))?.id)
        assertNull(orchFolderMain("/f/c", listOf(unchosenMain, unchosenSub)))
        assertNull(orchFolderMain(null, listOf(main, sub)))
        assertNull(orchFolderMain("", listOf(main, sub)))
    }

    @Test
    fun orchFolderHasItsOwnCardAndSessionsStaySingle() {
        val visible = listOf(sub, plain, unchosenSub)
        val orch = orchFolderKeys(listOf(main, sub, plain, unchosenMain, unchosenSub))
        assertEquals(setOf("/f/a"), orch)
        assertEquals(listOf("f:/f/a", "s:s", "s:p", "s:us"), groupSessionsByFolder(visible, orchFolders = orch).map { it.key })
        // 그 폴더의 세션이 하나도 없어도 메인창 카드는 남음
        val empty = groupSessionsByFolder(listOf(plain), orchFolders = orch)
        assertEquals(listOf("s:p", "f:/f/a"), empty.map { it.key })
        assertEquals(emptyList<AgentSession>(), (empty.last() as SessionNavEntry.FolderGroup).sessions)
        assertEquals(listOf("f:/f/a", "s:s", "s:p"), groupSessionsByFolder(listOf(main, sub, plain)).map { it.key })
    }
}
