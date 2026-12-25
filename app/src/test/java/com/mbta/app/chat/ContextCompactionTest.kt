package com.mbta.app.chat

import com.mbta.app.model.AgentSession
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.IMPORTED_ID_PREFIX
import com.mbta.app.model.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextCompactionTest {
    private val messages = (1..5).map { ChatMessage(id = "m$it", role = MessageRole.USER, content = "글 $it") }

    @Test
    fun `압축 요약 말풍선에만 원문 경로를 남긴다`() {
        val result = ContextCompaction.withBackupPath(ContextCompaction.applySummary(messages, "요약"), "/tmp/a.txt")
        assertTrue(result.first().content.endsWith("/tmp/a.txt"))
        assertEquals(messages.takeLast(2), result.drop(1))
    }

    @Test
    fun `압축되지 않은 대화는 그대로 둔다`() {
        val short = messages.take(2)
        assertEquals(short, ContextCompaction.withBackupPath(short, "/tmp/a.txt"))
    }

    @Test
    fun `요약하는 사이 더해진 글은 모두 남기고 요약한 글만 뺀다`() {
        val added = listOf(
            ChatMessage(id = "n1", role = MessageRole.USER, content = "새 글"),
            ChatMessage(id = "n2", role = MessageRole.ASSISTANT, content = "새 답")
        )
        val result = ContextCompaction.applySummaryTo(messages, messages + added, "요약")
        assertTrue(result.first().id.startsWith(ContextCompaction.COMPACT_ID_PREFIX))
        assertEquals(listOf("m4", "m5", "n1", "n2"), result.drop(1).map { it.id })
    }

    @Test
    fun `압축할 것이 없으면 지금 대화를 그대로 돌려준다`() {
        val latest = messages.take(3)
        assertTrue(ContextCompaction.applySummaryTo(messages.take(2), latest, "요약") === latest)
    }

    @Test
    fun `새 대화에 붙이는 앞 대화는 마지막 압축 요약부터`() {
        val compacted = ContextCompaction.applySummary(messages, "요약 본문")
        val block = ContextCompaction.carryBlock(listOf(ChatMessage(id = "old", role = MessageRole.USER, content = "옛 글")) + compacted)
        assertTrue(block.startsWith("[이전 대화 요약"))
        assertTrue(block.contains("요약 본문") && block.contains("글 4") && block.contains("글 5"))
        assertTrue(!block.contains("옛 글"))
        assertTrue(block.endsWith("[이번 요청]\n"))
        assertEquals("", ContextCompaction.carryBlock(messages))
    }

    private fun sizedSession(
        id: String,
        charsPerMsg: Int,
        lastTs: Long,
        pendingRequestId: String = ""
    ): AgentSession {
        val msgs = (1..4).map { i ->
            ChatMessage(
                id = "${id}_m$i",
                role = if (i % 2 == 1) MessageRole.USER else MessageRole.ASSISTANT,
                content = "a".repeat(charsPerMsg),
                timestamp = lastTs - (4 - i) * 1_000L
            )
        }
        return AgentSession(
            id = id,
            projectId = "p",
            title = id,
            messages = msgs,
            pendingRequestId = pendingRequestId
        )
    }

    @Test
    fun `minTokensFromK 는 0 이하를 0으로 고정하고 K 단위를 토큰 수로 변환한다`() {
        assertEquals(0L, ContextCompaction.minTokensFromK(-5))
        assertEquals(0L, ContextCompaction.minTokensFromK(0))
        assertEquals(30_000L, ContextCompaction.minTokensFromK(30))
        assertEquals(100_000L, ContextCompaction.minTokensFromK(100))
    }

    @Test
    fun `최소 컨텍스트 K 미만 세션은 유휴 압축 대상과 스케줄링에서 제외된다`() {
        val now = 10_000_000L
        val idleMs = 55 * 60_000L
        val minTokens = ContextCompaction.minTokensFromK(30) // 30_000 tokens = ~90_000 chars

        // 각 메시지 6,000자 * 4 = 24,000자 -> 8,000 토큰 (< 30K)
        val smallOld = sizedSession("small", charsPerMsg = 6_000, lastTs = now - idleMs - 60_000L)
        // 각 메시지 24,000자 * 4 = 96,000자 -> 32,000 토큰 (>= 30K)
        val largeUpcoming = sizedSession("large", charsPerMsg = 24_000, lastTs = now - 10 * 60_000L)
        // 브리지 요청 진행 중 세션은 제외
        val pendingLarge = sizedSession("pending", charsPerMsg = 24_000, lastTs = now - idleMs - 60_000L, pendingRequestId = "req-1")

        assertFalse(ContextCompaction.isIdleCompactCandidate(smallOld, emptySet(), minTokens))
        assertTrue(ContextCompaction.isIdleCompactCandidate(smallOld, emptySet(), 0L))
        assertTrue(ContextCompaction.isIdleCompactCandidate(largeUpcoming, emptySet(), minTokens))
        assertFalse(ContextCompaction.isIdleCompactCandidate(pendingLarge, emptySet(), minTokens))

        // 30K 기준이면 smallOld·pendingLarge 모두 제외되어 즉시 압축 대상 없음
        assertTrue(
            ContextCompaction.findIdleCompactTargets(
                listOf(smallOld, largeUpcoming, pendingLarge),
                now,
                idleMs,
                emptySet(),
                minTokens
            ).isEmpty()
        )
        // 다음 알람 시각은 smallOld가 아니라 largeUpcoming 기준이어야 함
        assertEquals(
            largeUpcoming.lastActivityTimestamp() + idleMs,
            ContextCompaction.nextIdleCompactAtMs(
                listOf(smallOld, largeUpcoming, pendingLarge),
                now,
                idleMs,
                emptySet(),
                minTokens
            )
        )
        // 모든 세션이 K 미만이면 다음 알람은 null
        assertNull(
            ContextCompaction.nextIdleCompactAtMs(listOf(smallOld), now, idleMs, emptySet(), minTokens)
        )
    }

    @Test
    fun `CLI 가 실제로 쓴 크기가 있으면 화면 글자 수보다 먼저 쓴다`() {
        val now = 10_000_000L
        val idleMs = 55 * 60_000L
        val minTokens = ContextCompaction.minTokensFromK(50)
        val shortTalk = sizedSession("s", charsPerMsg = 3_000, lastTs = now - idleMs - 1L)
        val longTalk = sizedSession("l", charsPerMsg = 90_000, lastTs = now - idleMs - 1L)
        val measured = mapOf("s" to 957_000L, "l" to 20_000L)
        assertEquals(listOf("l"), ContextCompaction.findIdleCompactTargets(listOf(shortTalk, longTalk), now, idleMs, emptySet(), minTokens).map { it.id })
        assertEquals(listOf("s"), ContextCompaction.findIdleCompactTargets(listOf(shortTalk, longTalk), now, idleMs, emptySet(), minTokens, measured).map { it.id })
        assertEquals(now, ContextCompaction.nextIdleCompactAtMs(listOf(shortTalk), now, idleMs, emptySet(), minTokens, measured))
    }

    @Test
    fun `estimateTokens 는 imp_ 복사 메시지를 제외하고 추정한다`() {
        val msgs = listOf(
            ChatMessage(id = "${IMPORTED_ID_PREFIX}1", role = MessageRole.USER, content = "x".repeat(90_000)),
            ChatMessage(id = "m1", role = MessageRole.USER, content = "a".repeat(3_000))
        )
        assertEquals(1_000L, ContextCompaction.estimateTokens(msgs))
    }
}
