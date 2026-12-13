package com.mbta.app.data

import com.mbta.app.model.orch2.InboxAppended
import com.mbta.app.model.orch2.Start
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileOrchStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun eventsRoundTripInOrder() {
        val s = FileOrchStore(File(tmp.root, "f1"))
        s.appendEvent(Start(1L, "t1", "제목"))
        s.appendEvent(InboxAppended(2L, "t1"))
        assertEquals(listOf<Long>(1L, 2L), s.events().map { it.seq })
    }

    @Test
    fun inboxKeepsNewlinesAndOrder() {
        val s = FileOrchStore(File(tmp.root, "f1"))
        s.appendInbox("t1", "첫 줄\n둘째 줄")
        s.appendInbox("t1", "다음")
        assertEquals(listOf("첫 줄\n둘째 줄", "다음"), s.inbox("t1"))
        assertEquals(emptyList<String>(), s.inbox("없음"))
    }

    @Test
    fun metaMemoryAndChatPersist() {
        val dir = File(tmp.root, "f1")
        val s = FileOrchStore(dir)
        s.writeMeta("t1", TaskMeta(cliSessionId = "c", requestId = "r", cwd = "/w"))
        s.writeMemory("규칙 A")
        s.appendChat("사용자: 안녕\n다음 줄")
        val again = FileOrchStore(dir)
        assertEquals("c", again.meta("t1")?.cliSessionId)
        assertNull(again.meta("없음"))
        assertEquals("규칙 A", again.memory())
        assertEquals(listOf("사용자: 안녕\n다음 줄"), again.recentChat(20))
    }
}
