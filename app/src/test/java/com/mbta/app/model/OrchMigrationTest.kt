package com.mbta.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrchMigrationTest {
    @Test
    fun `메인 AI 를 고르거나 대화가 있는 폴더 메인만 오케 메인이다`() {
        val chosen = AgentSession(id = "m1", title = "메인", workDir = "/f/a", isFolderMain = true, mainAiChosen = true)
        val unchosen = AgentSession(id = "m2", title = "메인", workDir = "/f/a", isFolderMain = true)
        val sub = AgentSession(id = "s", title = "서브", workDir = "/f/a")
        assertTrue(isOrchMain(chosen))
        assertFalse(isOrchMain(unchosen))
        val old = unchosen.copy(messages = listOf(ChatMessage(id = "x", role = MessageRole.USER, content = "해줘")))
        assertTrue(isOrchMain(old))
        assertFalse(isOrchMain(null))
        assertFalse(isOrchMain(sub))
    }
}
