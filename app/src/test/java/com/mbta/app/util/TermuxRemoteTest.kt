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
    fun antigravityAndBridgeAddressesAreAccepted() {
        val agy = "https://antigravity.google.com/r/7f1090b7-917d-4f71-a675-a0f0eba07f11-v2"
        assertEquals(agy, TermuxRemote.parseResult("$agy\n", "", 0, ok, "").getOrThrow())
        assertEquals("http://127.0.0.1:8765", TermuxRemote.parseResult("http://127.0.0.1:8765\n", "", 0, ok, "").getOrThrow())
    }

    @Test
    fun toolAndRemoteKeyFollowTheAddress() {
        assertEquals(TermuxRemote.RemoteTool.AGY, TermuxRemote.toolOf("https://antigravity.google.com/"))
        assertEquals(TermuxRemote.RemoteTool.CLAUDE, TermuxRemote.toolOf("https://claude.ai/code"))
        val agy = "https://antigravity.google.com/r/7f1090b7-917d-4f71-a675-a0f0eba07f11-v2"
        assertEquals(agy, TermuxRemote.remoteKeyOf(agy))
        assertEquals("session_01Abc", TermuxRemote.remoteKeyOf("https://claude.ai/code/session_01Abc"))
        assertNull(TermuxRemote.remoteKeyOf("https://antigravity.google.com/"))
    }

    @Test
    fun otherAddressIsNotAccepted() {
        assertTrue(TermuxRemote.parseResult("https://example.com/?environment=env_1", "", 0, ok, "").isFailure)
    }

    @Test
    fun bridgeVersionsAreParsedFromStatusOutput() {
        val v = TermuxRemote.parseBridgeVersions("running=11 disk=12\n")
        assertEquals(TermuxRemote.BridgeVersions(11, 12), v)
        assertTrue(v!!.updatable)
        assertTrue(!TermuxRemote.BridgeVersions(12, 12).updatable)
        assertTrue(!TermuxRemote.BridgeVersions(0, 0).updatable)
        assertNull(TermuxRemote.parseBridgeVersions("브릿지 스크립트를 찾지 못했습니다"))
    }

    @Test
    fun statusOutputIsAcceptedByParseResultWhenPickerGiven() {
        val r = TermuxRemote.parseResult("running=0 disk=12\n", "", 0, ok, "") { out ->
            Regex("running=\\d+\\s+disk=\\d+").find(out)?.value
        }
        assertEquals("running=0 disk=12", r.getOrThrow())
    }
}
