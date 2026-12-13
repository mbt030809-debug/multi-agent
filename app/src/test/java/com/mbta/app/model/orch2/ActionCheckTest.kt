package com.mbta.app.model.orch2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionCheckTest {
    private val id: (Int) -> String = { "n$it" }
    private fun t(id: String, s: TaskState, pending: String? = null, approved: Set<String> = emptySet()) =
        Task(id = id, title = id, state = s, pendingStep = pending, approvedSteps = approved)
    private val board = mapOf(
        "a" to t("a", TaskState.RUNNING),
        "w" to t("w", TaskState.WAITING_USER),
        "p" to t("p", TaskState.WAITING_APPROVAL, pending = "s1"),
        "c" to t("c", TaskState.CLOSED),
        "d" to t("d", TaskState.DONE),
    )

    @Test
    fun validStartAndCancelAndCloseAccepted() {
        assertTrue(validateBatch(board, listOf(MainAction.StartTask("새 작업", srcMsgIds = listOf(3))), id).isEmpty())
        assertTrue(validateBatch(board, listOf(MainAction.CancelTask("a")), id).isEmpty())
        assertTrue(validateBatch(board, listOf(MainAction.CloseTask("d")), id).isEmpty())
    }

    @Test
    fun startNeedsTitleSourceAndRoomAndTitleLength() {
        assertEquals(1, validateBatch(board, listOf(MainAction.StartTask("  ", srcMsgIds = listOf(1))), id).size)
        assertEquals(1, validateBatch(board, listOf(MainAction.StartTask("x", srcMsgIds = emptyList())), id).size)
        assertEquals(1, validateBatch(board, listOf(MainAction.StartTask("가".repeat(61), srcMsgIds = listOf(1))), id).size)
        val full = (1..MAX_OPEN_TASKS).associate { "o$it" to t("o$it", TaskState.QUEUED) }
        assertEquals(1, validateBatch(full, listOf(MainAction.StartTask("넘침", srcMsgIds = listOf(1))), id).size)
    }

    @Test
    fun sendToTaskRejectsMissingEndedAndEmpty() {
        assertTrue(validateBatch(board, listOf(MainAction.SendToTask("w", "답")), id).isEmpty())
        assertEquals(1, validateBatch(board, listOf(MainAction.SendToTask("없음", "답")), id).size)
        assertEquals(1, validateBatch(board, listOf(MainAction.SendToTask("c", "답")), id).size)
        assertEquals(1, validateBatch(board, listOf(MainAction.SendToTask("w", " ")), id).size)
    }

    @Test
    fun approveOnlyForPendingStepOnce() {
        assertTrue(validateBatch(board, listOf(MainAction.Approve("p", "s1")), id).isEmpty())
        assertEquals(1, validateBatch(board, listOf(MainAction.Approve("p", "s9")), id).size)
        assertEquals(1, validateBatch(board, listOf(MainAction.Approve("a", "s1")), id).size)
        val used = board + ("p" to t("p", TaskState.WAITING_APPROVAL, pending = "s1", approved = setOf("s1")))
        assertEquals(1, validateBatch(used, listOf(MainAction.Approve("p", "s1")), id).size)
    }

    @Test
    fun cancelAndCloseRules() {
        assertEquals(1, validateBatch(board, listOf(MainAction.CancelTask("c")), id).size)
        assertEquals(1, validateBatch(board, listOf(MainAction.CloseTask("a")), id).size)
        assertTrue(validateBatch(board, listOf(MainAction.CloseTask("w")), id).isEmpty())
    }

    @Test
    fun memoryWriteRules() {
        assertTrue(validateBatch(board, listOf(MainAction.MemoryWrite("append", "규칙")), id).isEmpty())
        assertEquals(1, validateBatch(board, listOf(MainAction.MemoryWrite("delete", "x")), id).size)
        assertEquals(1, validateBatch(board, listOf(MainAction.MemoryWrite("append", " ")), id).size)
    }

    @Test
    fun batchCanReferenceTaskStartedEarlierInTheSameBatch() {
        // 첫 액션이 만든 작업(n0)을 뒤 액션이 보낼 대상으로 쓸 수 있음
        val batch = listOf(MainAction.StartTask("새", srcMsgIds = listOf(1)), MainAction.SendToTask("n0", "시작 글"))
        assertTrue(validateBatch(board, batch, id).isEmpty())
    }

    @Test
    fun oneBadActionIndexesItsRejection() {
        val r = validateBatch(board, listOf(MainAction.CancelTask("a"), MainAction.CancelTask("없음")), id)
        assertEquals(listOf(1), r.map { it.index })
    }

    @Test
    fun parseMainReplyReadsSayAndActions() {
        val raw = """앞말 {"say":"확인했어요","actions":[{"action":"send_to_task","task_id":"w","text":"답"},{"action":"approve","task_id":"p","step_id":"s1"}]}"""
        val m = parseMainReply(raw)
        assertNotNull(m)
        assertEquals("확인했어요", m!!.say)
        assertEquals(2, m.actions.size)
        assertTrue(m.actions[0] is MainAction.SendToTask)
        assertTrue(m.parseErrors.isEmpty())
    }

    @Test
    fun unknownOrIncompleteActionsBecomeParseErrors() {
        val m = parseMainReply("""{"say":"x","actions":[{"action":"delete_all"},{"action":"start_task","title":"제목"},{"action":"cancel_task","task_id":"a"}]}""")
        assertNotNull(m)
        assertEquals(2, m!!.parseErrors.size)
        assertEquals(1, m.actions.size)
    }

    @Test
    fun brokenJsonIsNull() {
        assertNull(parseMainReply("그냥 글"))
        assertNull(parseMainReply("{\"say\":"))
    }
}
