package com.mbta.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class OrchMigrationTest {
    private var n = 0
    private val ids: () -> String = { "new${++n}" }
    private val hist = listOf(ChatMessage(id = "h1", role = MessageRole.ASSISTANT, content = "서브 기록"))
    private fun cfg(id: String, role: String) = SubAgentConfig(id = id, uid = "u$id", connectionId = "c2", model = "m2", effort = "high", role = role, history = hist, worktreePath = "/wt")
    private fun orch(id: String, dir: String) = AgentSession(
        id = id, projectId = "p", title = "오케", connectionId = "c1", workDir = dir, isOrchestration = true, subAgents = listOf(cfg("s1", "화면"), cfg("s2", "API"))
    )

    @Test
    fun `세션 오케는 폴더 메인창이 되고 서브 설정은 기록을 가진 폴더 서브 세션이 된다`() {
        val out = migrateSessionOrch(listOf(orch("o", "/f/a")), ids)
        val main = out.single { it.id == "o" }
        assertFalse(main.isOrchestration)
        assertTrue(main.isFolderMain && main.mainAiChosen)
        assertTrue(main.subAgents.isEmpty())
        val subs = out.filter { it.id != "o" }
        assertEquals(listOf("new1", "new2"), subs.map { it.id })
        assertEquals(listOf("화면", "API"), subs.map { it.role })
        subs.forEach {
            assertEquals("/f/a", it.workDir); assertEquals("c2", it.connectionId); assertEquals("m2", it.selectedModel)
            assertEquals(hist, it.messages); assertFalse(it.isFolderMain)
        }
    }

    @Test
    fun `폴더에 이미 메인창이 있거나 폴더가 없으면 일반 세션이 되고 서브는 그대로 옮긴다`() {
        val existingMain = AgentSession(id = "m", title = "메인", workDir = "/f/a", isFolderMain = true)
        val out = migrateSessionOrch(listOf(existingMain, orch("o", "/f/a"), orch("x", "")), ids)
        assertFalse(out.single { it.id == "o" }.isFolderMain)
        assertFalse(out.single { it.id == "x" }.isFolderMain)
        assertEquals(1, out.count { it.isFolderMain })
        assertEquals(3 + 4, out.size)
        assertTrue(out.none { it.isOrchestration })
    }

    @Test
    fun `옮길 세션 오케가 없으면 같은 목록이다`() {
        val list = listOf(AgentSession(id = "a", title = "a"))
        assertSame(list, migrateSessionOrch(list, ids))
    }

    @Test
    fun `같은 폴더에 메인이 있는 다른 세션만 서브다`() {
        val main = AgentSession(id = "m", title = "메인", workDir = "/f/a", isFolderMain = true, mainAiChosen = true)
        val sub = AgentSession(id = "s", title = "서브", workDir = "/f/a")
        val other = AgentSession(id = "o", title = "남", workDir = "/f/b")
        val all = listOf(main, sub, other)
        assertTrue(isOrchSub(sub, all))
        assertFalse(isOrchSub(main, all))
        assertFalse(isOrchSub(other, all))
        assertFalse(isOrchSub(AgentSession(id = "n", title = "폴더 없음"), all))
    }

    @Test
    fun `메인 AI 를 아직 고르지 않은 폴더는 일반 폴더라 서브가 아니다`() {
        val unchosen = AgentSession(id = "m", title = "메인", workDir = "/f/a", isFolderMain = true)
        val sub = AgentSession(id = "s", title = "서브", workDir = "/f/a")
        assertFalse(isOrchMain(unchosen))
        assertFalse(isOrchSub(sub, listOf(unchosen, sub)))
        // 예전 대화가 있으면 고른 표시가 없어도 오케
        val old = unchosen.copy(messages = listOf(ChatMessage(id = "x", role = MessageRole.USER, content = "해줘")))
        assertTrue(isOrchMain(old))
        assertTrue(isOrchSub(sub, listOf(old, sub)))
        assertFalse(isOrchMain(null))
        assertFalse(isOrchMain(sub))
    }
}
