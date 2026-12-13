package com.mbta.app.network

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream

class BridgeReplyTest {
    @Test
    fun 작업_결과의_cli_session_id_만_CLI_대화_ID_로_쓴다() {
        val result = buildJsonObject {
            put("session_id", JsonPrimitive("sess_mbta"))
            put("cli_session_id", JsonPrimitive("real-cli"))
        }
        assertEquals("real-cli", AiApiClient.bridgeCliSessionId(result, "sess_mbta"))
    }

    @Test
    fun 예전_브릿지의_session_id_는_mbta_ID_라_저장하지_않는다() {
        val old = buildJsonObject { put("session_id", JsonPrimitive("sess_mbta")) }
        assertEquals("", AiApiClient.bridgeCliSessionId(old, "sess_mbta"))
        val same = buildJsonObject { put("cli_session_id", JsonPrimitive("sess_mbta")) }
        assertEquals("", AiApiClient.bridgeCliSessionId(same, "sess_mbta"))
    }

    @Test
    fun 길이를_모르는_응답도_한도를_넘으면_버린다() {
        val data = ByteArray(1000) { it.toByte() }
        assertArrayEquals(data, readAtMost(ByteArrayInputStream(data), 1000))
        assertNull(readAtMost(ByteArrayInputStream(data), 999))
    }
}
