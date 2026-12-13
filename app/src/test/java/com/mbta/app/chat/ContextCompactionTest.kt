package com.mbta.app.chat

import com.mbta.app.model.ChatMessage
import com.mbta.app.model.MessageRole
import org.junit.Assert.assertEquals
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
}
