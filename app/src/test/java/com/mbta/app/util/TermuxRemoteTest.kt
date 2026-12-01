package com.mbta.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TermuxRemoteTest {
    private val ok = -1
    private val url = "https://claude.ai/code?environment=env_01Abc"

    @Test
    fun returnsServerUrlFromOutput() {
        assertEquals(url, TermuxRemote.parseResult("$url\n", "", 0, ok, "").getOrThrow())
    }

    @Test
    fun scriptErrorIsShownToUser() {
        val failure = TermuxRemote.parseResult("", "작업 폴더가 없습니다: /x", 10, ok, "").exceptionOrNull()
        assertEquals("작업 폴더가 없습니다: /x", failure?.message)
    }

    @Test
    fun termuxRefusalIncludesSetupHint() {
        val failure = TermuxRemote.parseResult("", "", null, 2, "allow-external-apps is not set").exceptionOrNull()
        assertTrue(failure?.message.orEmpty().contains(TermuxRemote.SETUP_HINT))
        assertTrue(TermuxRemote.needsSetup(failure?.message.orEmpty()))
    }

    @Test
    fun resumedSessionAddressIsAccepted() {
        val session = "https://claude.ai/code/session_01Abc"
        assertEquals(session, TermuxRemote.parseResult("$session\n", "", 0, ok, "").getOrThrow())
    }

    @Test
    fun sessionIdComesOnlyFromConversationAddress() {
        assertEquals("session_01Abc", TermuxRemote.sessionIdOf("https://claude.ai/code/session_01Abc?from=cli"))
        assertNull(TermuxRemote.sessionIdOf(url))
        assertNull(TermuxRemote.sessionIdOf("https://claude.ai/chat/abc"))
    }

    @Test
    fun otherAddressIsNotAccepted() {
        assertTrue(TermuxRemote.parseResult("https://example.com/?environment=env_1", "", 0, ok, "").isFailure)
    }
}
