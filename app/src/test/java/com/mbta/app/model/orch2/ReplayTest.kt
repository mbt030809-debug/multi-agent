package com.mbta.app.model.orch2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplayTest {
    private val log: List<OrchEvent> = listOf(
        Start(1, "t1", "화면"),
        SlotGranted(2, "t1"),
        Report(3, "t1", 1, ReportKind.NEED_USER),
        InboxAppended(4, "t1"),
        SlotGranted(5, "t1"),
        Report(6, "t1", 2, ReportKind.DONE),
        Start(7, "t2", "API"),
        SlotGranted(8, "t2"),
        ProcessFailed(9, "t2", 1),
        RetryDue(10, "t2"),
        Report(11, "t1", 1, ReportKind.DONE), // 지난 실행의 늦은 보고 → stale
        Close(12, "t1"),
    )

    @Test
    fun replayGivesExpectedStates() {
        val r = replay(log)
        assertEquals(TaskState.CLOSED, r.board.tasks["t1"]!!.state)
        assertEquals(TaskState.QUEUED, r.board.tasks["t2"]!!.state)
        assertEquals(2, r.board.tasks["t1"]!!.generation)
        assertEquals(listOf(11L), r.stale)
        assertEquals(12L, r.board.lastSeq)
    }

    @Test
    fun replayFromAnySnapshotGivesSameBoard() {
        val full = replay(log).board
        for (k in 0..log.size) {
            val prefix = replay(log.take(k)).board
            val rest = replay(log, from = prefix).board
            assertEquals("스냅샷 $k 뒤 재생", full, rest)
        }
    }

    @Test
    fun replayIgnoresAlreadyAppliedAndUnsortedInput() {
        val shuffled = log.shuffled(java.util.Random(7))
        assertEquals(replay(log).board, replay(shuffled).board)
        assertEquals(replay(log).board, replay(log + log.take(3)).board)
    }

    @Test
    fun rejectedEventsAreRecordedAndDoNotChangeState() {
        val r = replay(listOf(Start(1, "t1", "a"), Close(2, "t1")))
        assertEquals(listOf(2L to r.rejected.single().second), r.rejected)
        assertEquals(TaskState.QUEUED, r.board.tasks["t1"]!!.state)
    }

    @Test
    fun codecRoundTripsEveryEventKind() {
        val all: List<OrchEvent> = listOf(
            Start(1, "t1", "제목", 5), SlotGranted(2, "t1"), Report(3, "t1", 1, ReportKind.NEED_APPROVAL, 2, "s1"),
            ProcessFailed(4, "t1", 1), RetryDue(5, "t1"), Spend(6, "t1", 1, 7), InboxAppended(7, "t1", 2),
            InboxRead(8, "t1", 1), Approve(9, "t1", "s1"), Close(10, "t1"), Cancel(11, "t1"),
        )
        all.forEach { e ->
            val line = OrchEventCodec.encode(e)
            assertTrue(line.contains("\"type\""))
            assertEquals(e, OrchEventCodec.decode(line))
        }
    }

    @Test
    fun brokenOrUnknownLinesDecodeToNull() {
        assertNull(OrchEventCodec.decode("{깨진"))
        assertNull(OrchEventCodec.decode("{\"type\":\"없는종류\",\"seq\":1,\"taskId\":\"t1\"}"))
    }

    @Test
    fun snapshotSerializesAndComesBackEqual() {
        val board = replay(log).board
        val json = kotlinx.serialization.json.Json.encodeToString(TaskBoard.serializer(), board)
        assertEquals(board, kotlinx.serialization.json.Json.decodeFromString(TaskBoard.serializer(), json))
    }
}
