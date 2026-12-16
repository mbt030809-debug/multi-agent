package com.mbta.app.orch.v2

import com.mbta.app.model.orch2.MergeConflictKind
import com.mbta.app.model.orch2.MergeQueueEntry
import com.mbta.app.model.orch2.MergeQueueState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SerialMergeRunnerTest {
    private suspend fun drainViaProcessNext(
        runner: SerialMergeRunner,
        cwd: String,
        initial: MergeQueueState,
        nextSeq: () -> Long,
        cmd: String,
    ): Pair<MergeQueueState, List<com.mbta.app.model.orch2.MergeCompleted>> {
        var cur = initial
        val events = mutableListOf<com.mbta.app.model.orch2.MergeCompleted>()
        while (true) {
            val (nextQ, ev) = runner.processNext(cwd, cur, nextSeq, cmd)
            cur = nextQ
            if (ev == null) break
            events += ev
        }
        return cur to events
    }

    @Test
    fun drainsQueueInFifoOrderAndHandlesMechanicalRegeneration() = runBlocking {
        var t1Attempts = 0
        val order = mutableListOf<String>()
        val runner = SerialMergeRunner(
            mergePort = object : MergePort {
                override suspend fun rebaseAndMerge(cwd: String, branch: String): MergePortResult {
                    order += branch
                    if (branch == "wt/t1" && t1Attempts == 0) {
                        t1Attempts++
                        return MergePortResult(conflictKind = MergeConflictKind.MECHANICAL, detail = "Cargo.lock")
                    }
                    return MergePortResult(commitSha = "sha-$branch", conflictKind = MergeConflictKind.NONE)
                }

                override suspend fun regenerateMechanical(cwd: String, branch: String): Boolean = true
            },
            testPort = { _, _ -> GateTestResult(true, "all green") },
        )

        val q = MergeQueueState()
            .enqueue(MergeQueueEntry("t1", "wt/t1", 1))
            .enqueue(MergeQueueEntry("t2", "wt/t2", 2))
        var seq = 10L
        val (after, events) = drainViaProcessNext(runner, "/repo", q, { ++seq }, "gradle test")

        assertEquals(0, after.size)
        assertNull(after.activeTaskId)
        assertEquals(2, events.size)
        assertEquals(MergeConflictKind.NONE, events[0].conflictKind)
        assertEquals("sha-wt/t1", events[0].commitSha)
        assertEquals(MergeConflictKind.NONE, events[1].conflictKind)
        assertEquals(listOf("wt/t1", "wt/t1", "wt/t2"), order)
    }

    @Test
    fun semanticConflictOrIntegrationTestFailureReturnsSemanticReworkEvent() = runBlocking {
        val runner = SerialMergeRunner(
            mergePort = object : MergePort {
                override suspend fun rebaseAndMerge(cwd: String, branch: String): MergePortResult =
                    if (branch == "wt/conflict") {
                        MergePortResult(conflictKind = MergeConflictKind.SEMANTIC, detail = "MainScreen.kt conflict")
                    } else {
                        MergePortResult(commitSha = "sha-ok", conflictKind = MergeConflictKind.NONE)
                    }
            },
            testPort = { _, _ -> GateTestResult(false, "1 test failed") },
        )

        val q = MergeQueueState()
            .enqueue(MergeQueueEntry("t1", "wt/conflict", 1))
            .enqueue(MergeQueueEntry("t2", "wt/testfail", 2))
        var seq = 20L
        val (_, events) = drainViaProcessNext(runner, "/repo", q, { ++seq }, "gradle test")

        assertEquals(2, events.size)
        assertEquals(MergeConflictKind.SEMANTIC, events[0].conflictKind)
        assertTrue(events[0].detail.contains("MainScreen.kt"))
        assertEquals(MergeConflictKind.SEMANTIC, events[1].conflictKind)
        assertTrue(events[1].detail.contains("통합 테스트 실패"))
    }
}
