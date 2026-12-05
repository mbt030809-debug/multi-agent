package com.mbta.app.data

import com.mbta.app.model.InterruptedMessages
import com.mbta.app.model.AgentSession
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionRepositoryTest {
    private class FakeStorage(var stored: List<AgentSession>) : SessionStorage {
        val saves = mutableListOf<List<AgentSession>>()
        override fun loadSessions(): List<AgentSession> = stored
        override fun saveSessions(sessions: List<AgentSession>) {
            stored = sessions
            saves += sessions
        }
    }

    private fun session(id: String, vararg contents: Pair<MessageRole, String>) = AgentSession(
        id = id, projectId = "p", title = "t",
        messages = contents.mapIndexed { i, (role, text) -> ChatMessage(id = "$id-m$i", role = role, content = text) }
    )

    @Test
    fun updateChangesStateAndSaves() {
        val storage = FakeStorage(listOf(session("a", MessageRole.USER to "q", MessageRole.ASSISTANT to "답")))
        val repo = SessionRepository(storage)
        val before = storage.saves.size

        repo.update { list -> list + session("b") }

        assertEquals(listOf("a", "b"), repo.sessions.map { it.id })
        assertEquals(before + 1, storage.saves.size)
        assertEquals(listOf("a", "b"), storage.saves.last().map { it.id })
    }

    @Test
    fun updateUnsavedChangesStateButDoesNotSave() {
        val storage = FakeStorage(listOf(session("a")))
        val repo = SessionRepository(storage)
        val before = storage.saves.size

        repo.updateUnsaved { list -> list.map { it.copy(title = "바뀜") } }

        assertEquals("바뀜", repo.sessions.single().title)
        assertEquals(before, storage.saves.size)
        assertEquals("t", storage.stored.single().title)
    }

    @Test
    fun updateSessionChangesOnlyTargetAndSaves() {
        val storage = FakeStorage(listOf(session("a"), session("b")))
        val repo = SessionRepository(storage)

        repo.updateSession("b") { it.copy(title = "새 제목") }

        assertEquals(listOf("t", "새 제목"), repo.sessions.map { it.title })
        assertEquals(listOf("t", "새 제목"), storage.stored.map { it.title })
    }

    @Test
    fun updateSessionUnsavedChangesOnlyTargetAndDoesNotSave() {
        val storage = FakeStorage(listOf(session("a"), session("b")))
        val repo = SessionRepository(storage)
        val before = storage.saves.size

        repo.updateSessionUnsaved("a") { it.copy(title = "새 제목") }

        assertEquals(listOf("새 제목", "t"), repo.sessions.map { it.title })
        assertEquals(before, storage.saves.size)
    }

    @Test
    fun restoreSavesWhenInterruptedProgressWasFound() {
        val storage = FakeStorage(listOf(session("a", MessageRole.USER to "q", MessageRole.ASSISTANT to "⏳ 작업 중...")))

        val repo = SessionRepository(storage)

        assertEquals(InterruptedMessages.RESTARTED, repo.sessions.single().messages.last().content)
        assertEquals(1, storage.saves.size)
        assertEquals(repo.sessions, storage.stored)
    }

    @Test
    fun restoreDoesNotSaveWhenNothingWasInterrupted() {
        val done = session("a", MessageRole.USER to "q", MessageRole.ASSISTANT to "답")
        val storage = FakeStorage(listOf(done))

        val repo = SessionRepository(storage)

        assertEquals(listOf(done), repo.sessions)
        assertTrue(storage.saves.isEmpty())
    }
}
