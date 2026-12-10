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
}
