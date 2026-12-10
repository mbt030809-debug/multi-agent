package com.mbta.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenCodeBridgeTest {
    private val openCode = AiConnection(
        id = "oc",
        name = "OpenCode",
        kind = ConnectionKind.REMOTE_CONTROL,
        endpointUrl = "http://127.0.0.1:8765/opencode"
    )
    private val claude = AiConnection(
        id = "cl",
        name = "Claude Code",
        kind = ConnectionKind.REMOTE_CONTROL,
        endpointUrl = "http://127.0.0.1:8765/claude"
    )
    private val agy = AiConnection(
        id = "ag",
        name = "Antigravity",
        kind = ConnectionKind.REMOTE_CONTROL,
        endpointUrl = "http://127.0.0.1:8765/agy"
    )

    @Test
    fun bridgeKindRecognizesOpenCode() {
        assertEquals("opencode", openCode.bridgeKind())
        assertEquals("claude", claude.bridgeKind())
        assertEquals("agy", agy.bridgeKind())
    }

    @Test
    fun autoDetectRecognizesOpenCodeUrl() {
        val detected = autoDetectConnection("http://127.0.0.1:8765/opencode")
        assertEquals(ConnectionKind.REMOTE_CONTROL, detected.kind)
        assertEquals("OpenCode 로컬", detected.suggestedName)
        assertEquals("http://127.0.0.1:8765/opencode", detected.endpointUrl)
    }

    @Test
    fun openCodeUsesCliDefaultModel() {
        assertEquals("", defaultModelFor(openCode))
        assertEquals("", initialModelFor(openCode))
        assertTrue(availableModelsFor(openCode).isEmpty())
        assertTrue(availableEffortsFor(openCode, "opencode/deepseek-v4.1-flash-free").isEmpty())
    }

    @Test
    fun claudeBridgeKeepsItsDefaultModel() {
        assertEquals("sonnet", defaultModelFor(claude))
    }
}
