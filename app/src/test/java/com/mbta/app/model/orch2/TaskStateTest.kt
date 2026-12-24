package com.mbta.app.model.orch2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskStateTest {
    private fun task(state: TaskState, gen: Int = 1, attempts: Int = 0, spent: Long = 0L, budget: Long = 1000L, inbox: Int = 0, cursor: Int = 0, pending: String? = null, approved: Set<String> = emptySet()) =
        Task(id = "t1", title = "작업", state = state, generation = gen, attempts = attempts, spentTokens = spent, budgetTokens = budget, inboxLines = inbox, cursor = cursor, pendingStep = pending, approvedSteps = approved)

    private fun applied(m: Move): Task = (m as? Move.Applied)?.task ?: throw AssertionError("적용돼야 함: $m")

    private fun rejected(m: Move) { assertTrue("거부돼야 함: $m", m is Move.Rejected) }

    @Test
    fun startCreatesQueuedTaskAndOnlyOnce() {
        val t = applied(transition(null, Start(1, "t1", "제목")))
        assertEquals(TaskState.QUEUED, t.state)
        assertEquals(0, t.generation)
        rejected(transition(t, Start(2, "t1", "또")))
        rejected(transition(null, SlotGranted(2, "t9")))
    }

    @Test
    fun queuedToRunningIncrementsGeneration() {
        val t = applied(transition(task(TaskState.QUEUED, gen = 0), SlotGranted(2, "t1")))
        assertEquals(TaskState.RUNNING, t.state)
        assertEquals(1, t.generation)
        rejected(transition(task(TaskState.RUNNING), SlotGranted(2, "t1")))
    }

    @Test
    fun reportDoneWithoutUnreadIsDone() {
        assertEquals(TaskState.DONE, applied(transition(task(TaskState.RUNNING), Report(2, "t1", 1, ReportKind.DONE, unread = 0))).state)
    }

    @Test
    fun reportDoneWithUnreadGoesQueuedInsteadOfDone() {
        // 설계: 끝내려는 순간 도착한 메시지가 있으면 done 대신 바로 queued (경쟁 방지)
        assertEquals(TaskState.QUEUED, applied(transition(task(TaskState.RUNNING), Report(2, "t1", 1, ReportKind.DONE, unread = 1))).state)
    }

    @Test
    fun reportNeedUserWithAndWithoutUnread() {
        assertEquals(TaskState.WAITING_USER, applied(transition(task(TaskState.RUNNING), Report(2, "t1", 1, ReportKind.NEED_USER))).state)
        assertEquals(TaskState.QUEUED, applied(transition(task(TaskState.RUNNING), Report(2, "t1", 1, ReportKind.NEED_USER, unread = 2))).state)
    }

    @Test
    fun reportNeedApprovalRequiresStep() {
        val t = applied(transition(task(TaskState.RUNNING), Report(2, "t1", 1, ReportKind.NEED_APPROVAL, step = "s1")))
        assertEquals(TaskState.WAITING_APPROVAL, t.state)
        assertEquals("s1", t.pendingStep)
        rejected(transition(task(TaskState.RUNNING), Report(2, "t1", 1, ReportKind.NEED_APPROVAL, step = null)))
    }

    @Test
    fun reportOutsideRunningIsRejected() {
        rejected(transition(task(TaskState.QUEUED), Report(2, "t1", 1, ReportKind.DONE)))
        rejected(transition(task(TaskState.DONE), Report(2, "t1", 1, ReportKind.DONE)))
    }

    @Test
    fun processFailedIncrementsAttemptsAndRetryDueDecidesByAttempts() {
        val r = applied(transition(task(TaskState.RUNNING), ProcessFailed(2, "t1", 1)))
        assertEquals(TaskState.RETRYING, r.state)
        assertEquals(1, r.attempts)
        assertEquals(TaskState.QUEUED, applied(transition(task(TaskState.RETRYING, attempts = 2), RetryDue(3, "t1"))).state)
        assertEquals(TaskState.FAILED, applied(transition(task(TaskState.RETRYING, attempts = 3), RetryDue(3, "t1"))).state)
        rejected(transition(task(TaskState.QUEUED), ProcessFailed(2, "t1", 1)))
    }

    @Test
    fun spendAccumulatesAndFailsAtBudget() {
        val under = applied(transition(task(TaskState.RUNNING, spent = 100, budget = 1000), Spend(2, "t1", 1, 400)))
        assertEquals(TaskState.RUNNING, under.state)
        assertEquals(500L, under.spentTokens)
        assertEquals(TaskState.FAILED, applied(transition(task(TaskState.RUNNING, spent = 900, budget = 1000), Spend(2, "t1", 1, 100))).state)
        rejected(transition(task(TaskState.QUEUED), Spend(2, "t1", 1, 1)))
    }

    @Test
    fun inboxAppendedMovesWaitingAndEndedStatesToQueued() {
        assertEquals(TaskState.QUEUED, applied(transition(task(TaskState.WAITING_USER, inbox = 0), InboxAppended(2, "t1"))).state)
        assertEquals(TaskState.QUEUED, applied(transition(task(TaskState.WAITING_APPROVAL, pending = "s1"), InboxAppended(2, "t1"))).let { it.state })
        val done = applied(transition(task(TaskState.DONE, attempts = 2), InboxAppended(2, "t1")))
        assertEquals(TaskState.QUEUED, done.state)
        assertEquals(0, done.attempts)
        val failed = applied(transition(task(TaskState.FAILED, attempts = 3), InboxAppended(2, "t1")))
        assertEquals(0, failed.attempts)
        assertEquals(1000L, failed.budgetTokens)
        // 예산 소진으로 실패한 작업에 후속 요청이 오면 새 예산 한 몫을 추가해 바로 재실패하지 않음
        val budgetFailed = applied(transition(task(TaskState.FAILED, spent = 1200L, budget = 1000L), InboxAppended(3, "t1")))
        assertEquals(TaskState.QUEUED, budgetFailed.state)
        assertEquals(1200L + DEFAULT_TASK_BUDGET_TOKENS, budgetFailed.budgetTokens)
    }

    @Test
    fun inboxAppendedWhileQueuedRunningOrRetryingOnlyCounts() {
        for (s in listOf(TaskState.QUEUED, TaskState.RUNNING, TaskState.RETRYING)) {
            val t = applied(transition(task(s, inbox = 1), InboxAppended(2, "t1")))
            assertEquals(s, t.state)
            assertEquals(2, t.inboxLines)
        }
    }

    @Test
    fun inboxAppendedToEndedTaskIsRejected() {
        rejected(transition(task(TaskState.CLOSED), InboxAppended(2, "t1")))
        rejected(transition(task(TaskState.CANCELLED), InboxAppended(2, "t1")))
    }

    @Test
    fun inboxReadMovesCursorWithinRangeOnly() {
        assertEquals(2, applied(transition(task(TaskState.RUNNING, inbox = 3, cursor = 0), InboxRead(2, "t1", 2))).cursor)
        rejected(transition(task(TaskState.RUNNING, inbox = 3, cursor = 2), InboxRead(2, "t1", 1)))
        rejected(transition(task(TaskState.RUNNING, inbox = 3, cursor = 0), InboxRead(2, "t1", 4)))
    }

    @Test
    fun approveOnlyForTheWaitingStepOnceAndAddsResultLine() {
        val t = applied(transition(task(TaskState.WAITING_APPROVAL, pending = "s1"), Approve(2, "t1", "s1")))
        assertEquals(TaskState.QUEUED, t.state)
        assertEquals(setOf("s1"), t.approvedSteps)
        assertEquals(1, t.inboxLines)
        rejected(transition(task(TaskState.WAITING_APPROVAL, pending = "s1"), Approve(2, "t1", "s2")))
        rejected(transition(task(TaskState.QUEUED, pending = null), Approve(2, "t1", "s1")))
        rejected(transition(task(TaskState.WAITING_APPROVAL, pending = "s1", approved = setOf("s1")), Approve(2, "t1", "s1")))
    }

    @Test
    fun approvalLostUnlocksReapprovalWhileKeepingAttempts() {
        val approved = applied(transition(task(TaskState.WAITING_APPROVAL, pending = "s1"), Approve(2, "t1", "s1")))
        assertEquals(1, approved.approvalAttempts)
        val unlocked = applied(transition(approved, ApprovalLost(3, "t1", "s1")))
        assertEquals(emptySet<String>(), unlocked.approvedSteps)
        assertEquals(1, unlocked.approvalAttempts)
        val running = applied(transition(unlocked, SlotGranted(4, "t1")))
        val reasking = applied(transition(running, Report(5, "t1", running.generation, ReportKind.NEED_APPROVAL, step = "s1")))
        val reapproved = applied(transition(reasking, Approve(6, "t1", "s1")))
        assertEquals(TaskState.QUEUED, reapproved.state)
        assertEquals(setOf("s1"), reapproved.approvedSteps)
        assertEquals(2, reapproved.approvalAttempts)
        rejected(transition(unlocked, ApprovalLost(7, "t1", "s1")))
    }

    @Test
    fun closeOnlyFromWaitingUserDoneFailed() {
        for (s in listOf(TaskState.WAITING_USER, TaskState.DONE, TaskState.FAILED)) {
            assertEquals(TaskState.CLOSED, applied(transition(task(s), Close(2, "t1"))).state)
        }
        for (s in listOf(TaskState.QUEUED, TaskState.RUNNING, TaskState.RETRYING, TaskState.WAITING_APPROVAL, TaskState.CLOSED, TaskState.CANCELLED)) {
            rejected(transition(task(s), Close(2, "t1")))
        }
    }

    @Test
    fun cancelFromEveryOpenStateButNotFromEnded() {
        for (s in listOf(TaskState.QUEUED, TaskState.RUNNING, TaskState.RETRYING, TaskState.WAITING_USER, TaskState.WAITING_APPROVAL, TaskState.DONE, TaskState.FAILED)) {
            assertEquals(TaskState.CANCELLED, applied(transition(task(s), Cancel(2, "t1"))).state)
        }
        rejected(transition(task(TaskState.CLOSED), Cancel(2, "t1")))
        rejected(transition(task(TaskState.CANCELLED), Cancel(2, "t1")))
    }

    @Test
    fun lateEventsOfOlderGenerationAreStaleNotApplied() {
        // 실행 2 가 시작된 뒤 실행 1 의 보고가 늦게 도착: 무시
        assertTrue(transition(task(TaskState.RUNNING, gen = 2), Report(5, "t1", 1, ReportKind.DONE)) is Move.Stale)
        assertTrue(transition(task(TaskState.RUNNING, gen = 2), ProcessFailed(5, "t1", 1)) is Move.Stale)
        assertTrue(transition(task(TaskState.RUNNING, gen = 2), Spend(5, "t1", 1, 10)) is Move.Stale)
    }

    @Test
    fun everyStateTimesEveryEventEitherAppliesRejectsOrIsStaleNeverThrows() {
        val states = TaskState.values()
        for (s in states) {
            val t = task(s, gen = 1, pending = "s1")
            val events: List<OrchEvent> = listOf(
                SlotGranted(9, "t1"), Report(9, "t1", 1, ReportKind.DONE), Report(9, "t1", 1, ReportKind.NEED_USER),
                Report(9, "t1", 1, ReportKind.NEED_APPROVAL, step = "s2"), ProcessFailed(9, "t1", 1), RetryDue(9, "t1"),
                Spend(9, "t1", 1, 5), InboxAppended(9, "t1"), InboxRead(9, "t1", 0), Approve(9, "t1", "s1"),
                ApprovalLost(9, "t1", "s1"), Close(9, "t1"), Cancel(9, "t1"),
            )
            events.forEach { e ->
                val m = transition(t, e)
                assertTrue("$s + $e", m is Move.Applied || m is Move.Rejected || m is Move.Stale)
            }
        }
    }

    @Test
    fun `다시 해도 같은 멈춤은 재시도 없이 실패`() {
        val r = applied(transition(task(TaskState.RUNNING), ProcessFailed(2, "t1", 1, giveUp = true)))
        assertEquals(TaskState.FAILED, r.state)
    }
}
