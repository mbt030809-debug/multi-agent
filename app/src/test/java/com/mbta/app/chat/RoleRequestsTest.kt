package com.mbta.app.chat

import com.mbta.app.model.ChatMessage
import com.mbta.app.model.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RoleRequestsTest {
    private fun user(text: String) = ChatMessage(id = text, role = MessageRole.USER, content = text)

    @Test
    fun `역할은 처음 요청부터 보고 개수를 제한한다`() {
        val result = roleRequests((1..40).map { user("요청 번호 $it") })
        assertEquals("요청 번호 1", result.first())
        assertEquals(8, result.size)
    }

    @Test
    fun `명령어는 빼고 본다`() {
        assertTrue(roleRequests(listOf(user("/compact"))).isEmpty())
    }
}
