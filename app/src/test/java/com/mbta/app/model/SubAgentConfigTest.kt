package com.mbta.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SubAgentConfigTest {
    @Test
    fun resetConversationKeepsWorktree() {
        // 대화 초기화·AI 변경 뒤에도 같은 워크트리를 이어 써야 옛 워크트리가 쌓이지 않음
        val cfg = SubAgentConfig(
            id = "s1", uid = "old", connectionId = "a", started = true, conversationUrl = "u",
            worktreePath = "/wt/s1", worktreeBranch = "mbta/s1", worktreeBaseDir = "/d"
        )
        val reset = cfg.resetConversation("new")
        assertEquals("new", reset.uid)
        assertFalse(reset.started)
        assertEquals("", reset.conversationUrl)
        assertEquals(Triple("/wt/s1", "mbta/s1", "/d"), Triple(reset.worktreePath, reset.worktreeBranch, reset.worktreeBaseDir))
    }
}
