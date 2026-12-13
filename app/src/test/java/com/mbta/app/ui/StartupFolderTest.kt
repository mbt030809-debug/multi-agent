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
    fun savedSubOfOrchFolderOpensFolderMainNotTheSub() {
        // 서브를 열어 둔 채 나가거나 흐름도에서 서브를 연 뒤 앱을 끈 경우: 시작은 메인창
        assertEquals("/f/a", startupFolderKey("", "s", listOf(main, sub, plain)))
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
    fun missingSavedSessionFallsBackToFirstShownAndOpensItsOrchMain() {
        // 저장된 선택이 없거나 지워졌으면 세션 화면은 첫 세션을 보임: 그게 오케 서브면 서브 창 대신 메인창
        assertEquals("/f/a", startupFolderKey("", "", listOf(main, sub, plain)))
        assertEquals("/f/a", startupFolderKey("", "없는 세션", listOf(main, sub, plain)))
        // 저장된 선택이 연결이 꺼져 보이지 않는 세션이면 보이는 첫 세션 기준
        assertEquals("/f/a", startupFolderKey("", "p", listOf(main, sub, plain), shownSessions = listOf(sub)))
        assertNull(startupFolderKey("", "s", listOf(main, sub, plain), shownSessions = listOf(plain)))
    }

    @Test
    fun savedMainSessionOrNonOrchFolderKeyStillChecksTheShownSession() {
        assertEquals("/f/a", startupFolderKey("", "m", listOf(main, sub, plain), shownSessions = listOf(plain, sub)))
        // 저장된 폴더 키가 오케가 아니어도 보일 세션이 오케 서브면 그 메인창
        assertEquals("/f/a", startupFolderKey("/f/c", "s", listOf(main, sub, unchosenMain, unchosenSub)))
    }

    @Test
    fun notificationOfOrchMainOrSubOpensTheMainWindow() {
        val all = listOf(main, sub, plain, unchosenMain, unchosenSub)
        assertEquals("/f/a", notificationFolderKey("m", all))
        assertEquals("/f/a", notificationFolderKey("s", all))
        // 메인이 아직 없는(AI 미정) 폴더의 메인 알림은 그 메인창, 서브 알림은 그 세션
        assertEquals("/f/c", notificationFolderKey("u", all))
        assertNull(notificationFolderKey("us", all))
        assertNull(notificationFolderKey("p", all))
        assertNull(notificationFolderKey("없는 세션", all))
    }

    @Test
    fun orchFolderWithOneOrNoVisibleSubStillOpensItsMainWindow() {
        // 보이는 서브가 1개 이하라 폴더 묶음이 없어도 폴더 키만으로 메인창을 찾음 ('← 메인'·알림·앱 시작이 메인창을 엶)
        assertEquals("m", orchFolderMain("/f/a", listOf(main, sub, plain))?.id)
        assertEquals("m", orchFolderMain("/f/a/", listOf(main, plain))?.id)
        assertNull(orchFolderMain("/f/c", listOf(unchosenMain, unchosenSub)))
        assertNull(orchFolderMain(null, listOf(main, sub)))
        assertNull(orchFolderMain("", listOf(main, sub)))
        // 앱 시작·알림이 고르는 폴더도 같은 폴더
        assertEquals("/f/a", startupFolderKey("", "s", listOf(main, sub, plain)))
        assertEquals("/f/a", notificationFolderKey("s", listOf(main, sub, plain)))
    }

    @Test
    fun orchFolderStaysAFolderGroupInTheListEvenWithOneOrNoSub() {
        val visible = listOf(sub, plain, unchosenSub)
        val orch = orchFolderKeys(listOf(main, sub, plain, unchosenMain, unchosenSub))
        assertEquals(setOf("/f/a"), orch)
        // 서브 1개: 단독 세션이 아니라 폴더 묶음 (눌러서 메인창으로 감). AI 미정 폴더의 서브 1개는 그대로 단독 세션
        assertEquals(listOf("f:/f/a", "s:p", "s:us"), groupSessionsByFolder(visible, orchFolders = orch).map { it.key })
        // 서브가 하나도 안 보여도 폴더 묶음은 남음 (메인창에 갈 길)
        val empty = groupSessionsByFolder(listOf(plain), orchFolders = orch)
        assertEquals(listOf("s:p", "f:/f/a"), empty.map { it.key })
        assertEquals(emptyList<AgentSession>(), (empty.last() as SessionNavEntry.FolderGroup).sessions)
        // 메인이 목록에 들어 있으면 따로 넘기지 않아도 같음 (드래그 순서 바꾸기가 쓰는 경로)
        assertEquals(listOf("f:/f/a", "s:p"), groupSessionsByFolder(listOf(main, sub, plain)).map { it.key })
    }
}
