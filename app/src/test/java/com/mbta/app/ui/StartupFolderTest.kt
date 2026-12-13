package com.mbta.app.ui

import com.mbta.app.model.AgentSession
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
    fun savedSubOfOrchFolderOpensFolderMainNotTheSub() {
        // 서브를 열어 둔 채 나가거나 흐름도에서 서브를 연 뒤 앱을 끈 경우: 시작은 메인창
        assertEquals("/f/a", startupFolderKey("", "s", listOf(main, sub, plain)))
    }

    @Test
    fun unchosenFolderAndPlainSessionsKeepTheSavedSessionScreen() {
        assertNull(startupFolderKey("", "us", listOf(unchosenMain, unchosenSub)))
        assertNull(startupFolderKey("/f/c", "", listOf(unchosenMain, unchosenSub)))
        assertNull(startupFolderKey("", "p", listOf(main, sub, plain)))
        assertNull(startupFolderKey("", "", listOf(main, sub, plain)))
        assertNull(startupFolderKey("", "없는 세션", listOf(main, sub, plain)))
    }
}
