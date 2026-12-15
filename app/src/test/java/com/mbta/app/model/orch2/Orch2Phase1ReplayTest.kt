package com.mbta.app.model.orch2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Orch2Phase1ReplayTest {
    @Test
    fun codecRoundtripsAllSixPhase1Events() {
        val events = listOf<OrchEvent>(
            TrackSelected(1, "t1", OrchTrack.FAST, "single file"),
            TrackEscalated(2, "t1", OrchTrack.FAST, OrchTrack.FULL, "touched contract"),
            ContractFrozen(3, "t1", "c-wiki", "sha256-aaa", setOf("t1", "t2")),
            ContractChangeRequested(4, "t1", "c-wiki", count = 1, reason = "add field"),
            GateEvaluated(5, "t1", scopeOk = true, contractOk = true, testsOk = true, branch = "wt/t1"),
            MergeCompleted(6, "t1", commitSha = "abc1234", conflictKind = MergeConflictKind.NONE),
        )
        events.forEach { ev ->
            val encoded = OrchEventCodec.encode(ev)
            val decoded = OrchEventCodec.decode(encoded)
            assertNotNull("디코드 성공해야 함: $encoded", decoded)
            assertEquals(ev, decoded)
        }
    }

    @Test
    fun replayBuildsContractsAndSerialMergeQueueDeterministically() {
        val events = listOf<OrchEvent>(
            Start(1, "t1", "브리지 API"),
            TrackSelected(2, "t1", OrchTrack.FAST),
            TrackEscalated(3, "t1", reason = "계약 수정 발견"),
            ContractFrozen(4, "t1", "c-api", "hash-v1", setOf("t1", "t2")),
            SlotGranted(5, "t1"),
            GateEvaluated(6, "t1", scopeOk = true, contractOk = true, testsOk = true, branch = "wt/t1"),
        )
        val res = replay(events)
        assertTrue(res.rejected.isEmpty())
        val t1 = res.board.tasks["t1"]!!
        assertEquals(OrchTrack.FULL, t1.track)
        assertEquals("c-api", t1.contractId)
        assertEquals("hash-v1", t1.contractHash)
        assertTrue(res.board.contracts.isHashMatching("c-api", "hash-v1"))
        assertEquals(1, res.board.mergeQueue.size)

        // 직렬 머지 시작 → 완료 재생
        val (startedQ, active) = res.board.mergeQueue.startNext()
        assertEquals("t1", active?.taskId)
        assertEquals("t1", startedQ.activeTaskId)

        val doneRes = replay(
            listOf(MergeCompleted(7, "t1", commitSha = "deadbeef", conflictKind = MergeConflictKind.NONE)),
            from = res.board,
        )
        assertEquals(TaskState.DONE, doneRes.board.tasks["t1"]?.state)
        assertEquals(0, doneRes.board.mergeQueue.size)
        assertNull(doneRes.board.mergeQueue.activeTaskId)
    }

    @Test
    fun gateFailureAndSemanticConflictTriggerRetryingAndSecondContractChangeWaitsUser() {
        val events = listOf<OrchEvent>(
            Start(1, "t1", "작업"),
            ContractFrozen(2, "t1", "c1", "h1"),
            SlotGranted(3, "t1"),
            // Gate scope 이탈 → RETRYING (attempts=1)
            GateEvaluated(4, "t1", scopeOk = false, contractOk = true, testsOk = true, detail = "scope 이탈"),
            RetryDue(5, "t1"),
            SlotGranted(6, "t1"),
            // 의미 충돌 → RETRYING (attempts=2)
            MergeCompleted(7, "t1", conflictKind = MergeConflictKind.SEMANTIC, detail = "merge conflict"),
            RetryDue(8, "t1"),
            SlotGranted(9, "t1"),
            // 계약 변경 1회차(유지) → 2회차(WAITING_USER)
            ContractChangeRequested(10, "t1", "c1", count = 1),
            ContractChangeRequested(11, "t1", "c1", count = 2),
        )
        val res = replay(events)
        assertTrue(res.rejected.isEmpty())
        val t1 = res.board.tasks["t1"]!!
        assertEquals(2, t1.attempts)
        assertEquals(TaskState.WAITING_USER, t1.state)
        assertEquals(2, res.board.contracts.contracts["c1"]?.changeRequestCount)
    }
}
