package com.mbta.app.terminal

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 기록은 실제 Claude Code·Antigravity 기록의 구조만 본떠 지어낸 것 */
class BackgroundFollowTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun user(text: String) = """{"type":"user","message":{"role":"user","content":"$text"}}"""
    private fun answer(id: String, text: String) =
        """{"type":"assistant","message":{"id":"$id","role":"assistant","stop_reason":"end_turn","content":[{"type":"text","text":"$text"}]}}"""
    private fun call(name: String, input: String = "{}") =
        """{"type":"assistant","message":{"id":"c","role":"assistant","stop_reason":"tool_use","content":[{"type":"tool_use","id":"t","name":"$name","input":$input}]}}"""
    private fun result(extra: String) =
        """{"type":"user","message":{"role":"user","content":[{"type":"tool_result","tool_use_id":"t","content":"ok"}]},"toolUseResult":$extra}"""
    private fun started(id: String) = result("""{"stdout":"","backgroundTaskId":"$id"}""")
    private fun note(id: String, status: String = "<status>completed</status>") =
        "<task-notification>\\n<task-id>$id</task-id>\\n$status\\n</task-notification>"
    private fun queued(id: String, operation: String = "enqueue") =
        """{"type":"queue-operation","operation":"$operation","content":"${note(id)}"}"""
    private fun attached(id: String) = """{"type":"attachment","attachment":{"type":"queued_command","prompt":"${note(id)}"}}"""

    private fun read(lines: List<String>, kind: String = "claude"): TranscriptTail.Reading {
        val file = folder.newFile()
        file.writeText(lines.joinToString("\n", postfix = "\n"))
        return TranscriptTail(kind).read(file, 0L)
    }

    private fun pending(vararg lines: String) = read(lines.toList()).background.pending

    @Test
    fun claudeWaitsFromTaskStartUntilTheFollowUpAnswer() {
        val lines = listOf(
            user("빌드해") to false, call("Bash") to false, started("b1") to true, answer("m1", "빌드 중입니다") to true,
            queued("b1") to true, """{"type":"queue-operation","operation":"dequeue"}""" to true, user(note("b1")) to true,
            call("Bash") to true, result("{}") to true, answer("m2", "빌드가 끝났습니다") to false
        )
        for (n in 1..lines.size) assertEquals("$n 줄", lines[n - 1].second, pending(*lines.take(n).map { it.first }.toTypedArray()))
        val all = read(lines.map { it.first })
        assertEquals(2, all.answers)
        assertEquals("빌드가 끝났습니다", all.lastAnswer)
    }

    @Test
    fun claudeNoticeQueuedWhileAnsweringIsNotLost() {
        // 답을 쓰는 중에 작업이 끝나면 알림은 그 답이 끝난 뒤에 전달됨
        assertTrue(pending(started("b1"), queued("b1"), answer("m1", "기다립니다")))
        // 도구를 쓰는 중에 끝나면 같은 턴에 전달되고 이어질 답이 따로 없음
        assertFalse(pending(started("b1"), queued("b1"), queued("b1", "remove"), attached("b1"), answer("m1", "끝났습니다")))
    }

    @Test
    fun claudeCountsAgentsAndMonitorsAndStopsCountingKilledOnes() {
        assertTrue(pending(result("""{"isAsync":true,"status":"async_launched","agentId":"a1"}"""), answer("m1", "맡겼습니다")))
        assertFalse(pending(result("""{"status":"completed","agentId":"a1"}"""), answer("m1", "찾았습니다")))
        assertTrue(pending(result("""{"taskId":"w1","timeoutMs":1000,"persistent":false}"""), user(note("w1", "<event>한 줄</event>")), answer("m1", "계속 봅니다")))
        assertFalse(pending(started("b1"), call("TaskStop", """{"task_id":"b1"}"""), result("{}"), answer("m1", "멈췄습니다")))
        // 할 일 목록의 taskId 는 백그라운드 작업이 아님
        assertFalse(pending(result("""{"success":true,"taskId":"1"}"""), answer("m1", "적었습니다")))
    }

    @Test
    fun oneAnswerSplitAcrossLinesIsCountedOnce() {
        val got = read(listOf(user("해"), answer("m1", "앞"), answer("m1", "뒤")))
        assertEquals(1, got.answers)
        assertEquals("앞\n\n뒤", got.lastAnswer)
    }

    @Test
    fun agyCountsFinishedAnswers() {
        fun plan(content: String, status: String = "DONE") = """{"type":"PLANNER_RESPONSE","status":"$status","content":"$content"}"""
        val got = read(listOf(plan("쓰는 중", "RUNNING"), plan("기다립니다"), plan("끝났습니다")), "agy")
        assertEquals(2, got.answers)
        assertEquals("끝났습니다", got.lastAnswer)
    }

    private class Rig(start: List<String>, val dir: TemporaryFolder) {
        val file = dir.newFile().apply { writeText(start.joinToString("\n", postfix = "\n")) }
        val tail = TranscriptTail("claude")
        val changes = Channel<Unit>(Channel.CONFLATED)
        val told = mutableListOf<String>()
        var alive = true
        var now = 0L
        var reads = 0
        val follow = BackgroundFollow(
            read = { reads++; tail.read(file, 0L) }, changes = changes, alive = { alive }, onAnswer = { told += it },
            nowMs = { now }, settleMs = 5L, checkMs = 40L, limitMs = 1_000L
        )
        fun write(vararg lines: String) { file.appendText(lines.joinToString("\n", postfix = "\n")); changes.trySend(Unit) }
    }

    private val waiting = listOf(user("빌드해"), started("b1"), started("b2"), answer("m1", "기다립니다"))

    @Test
    fun everyFollowUpAnswerIsToldOnceAndFollowingEndsWithTheLast(): Unit = runBlocking {
        val rig = Rig(waiting, folder)
        val job = launch { rig.follow.run(answersBefore = 1) }
        rig.write(queued("b1"), user(note("b1")))
        kotlinx.coroutines.delay(30)
        assertEquals(emptyList<String>(), rig.told)
        rig.write(answer("m2", "하나 끝"))
        withTimeout(2_000) { while (rig.told.isEmpty()) kotlinx.coroutines.delay(5) }
        assertTrue(job.isActive)
        rig.write(queued("b2"), user(note("b2")), answer("m3", "둘 다 끝"))
        withTimeout(2_000) { job.join() }
        assertEquals(listOf("하나 끝", "둘 다 끝"), rig.told)
    }

    @Test
    fun answerWrittenBeforeFollowingStartedIsStillTold(): Unit = runBlocking {
        val rig = Rig(waiting + listOf(user(note("b1")), user(note("b2")), answer("m2", "벌써 끝")), folder)
        withTimeout(2_000) { rig.follow.run(answersBefore = 1) }
        assertEquals(listOf("벌써 끝"), rig.told)
    }

    @Test
    fun followingEndsWhenCliDiesOrNothingChangesForTooLong(): Unit = runBlocking {
        val dead = Rig(waiting, folder)
        val job = launch { dead.follow.run(answersBefore = 1) }
        dead.alive = false
        withTimeout(2_000) { job.join() }
        val stuck = Rig(waiting, folder)
        stuck.now = 0L
        val other = launch { stuck.follow.run(answersBefore = 1) }
        kotlinx.coroutines.delay(20)
        assertTrue(other.isActive)
        stuck.now = 1_000L
        withTimeout(2_000) { other.join() }
        assertEquals(emptyList<String>(), stuck.told)
    }
}
