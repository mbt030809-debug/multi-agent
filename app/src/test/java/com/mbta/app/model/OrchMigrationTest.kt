package com.mbta.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrchMigrationTest {
    private val hist = listOf(ChatMessage(id = "h1", role = MessageRole.ASSISTANT, content = "서브 기록"))
    private fun cfg(id: String, role: String) = SubAgentConfig(id = id, uid = "u$id", connectionId = "c2", model = "m2", effort = "high", role = role, history = hist, worktreePath = "/wt")

    @Test
    fun `서브 설정을 폴더 서브 세션으로 변환한다`() {
        val sub = subSessionFrom(cfg("s1", "화면"), "p", "/f/a", "오케") { "new1" }
        assertEquals("new1", sub.id)
        assertEquals("/f/a", sub.workDir)
        assertEquals("c2", sub.connectionId)
        assertEquals("m2", sub.selectedModel)
        assertEquals("화면", sub.role)
        assertEquals(hist, sub.messages)
        assertFalse(sub.isFolderMain)
    }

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
