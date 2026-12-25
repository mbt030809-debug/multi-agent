package com.mbta.app.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class CliContextSizeTest {
    private fun answer(read: Int, sidechain: Boolean = false) =
        """{"type":"assistant","isSidechain":$sidechain,"message":{"model":"m","usage":{"input_tokens":2,"cache_creation_input_tokens":1000,"cache_read_input_tokens":$read,"output_tokens":8}}}"""

    @Test
    fun claudeSizeIsTheLastMainAnswerIncludingTheCache() {
        val failed = """{"type":"assistant","isApiErrorMessage":true,"message":{"model":"<synthetic>","usage":{"input_tokens":0,"output_tokens":0}}}"""
        val quoted = """{"type":"user","message":{"role":"user","content":"\"input_tokens\" 는 뭐야"}}"""
        assertEquals(957_010L, CliContextSize.lastSize(listOf(answer(1), answer(956_000), answer(5, sidechain = true), failed, quoted, "깨진 줄 \"input_tokens\"", "")))
        assertNull(CliContextSize.lastSize(listOf(quoted, "")))
    }

    @Test
    fun sizeBeforeTheCliCompactedItselfIsNotUsed() {
        val boundary = """{"type":"system","subtype":"compact_boundary","compactMetadata":{"trigger":"manual","preTokens":958013,"postTokens":37006}}"""
        assertEquals(37_006L, CliContextSize.lastSize(listOf(answer(956_000), boundary)))
        assertEquals(101_010L, CliContextSize.lastSize(listOf(answer(956_000), boundary, answer(100_000))))
    }

    @Test
    fun antigravitySizeIsRead() {
        assertEquals(136_790L, CliContextSize.lastSize(listOf("""{"type":"PLANNER_RESPONSE","input_tokens":2847,"cache_read_tokens":132942,"output_tokens":1001}""", """{"type":"GENERIC"}""")))
    }

    @Test
    fun readsFurtherBackWhenTheEndHasNoUsage() {
        val file = File.createTempFile("size", ".jsonl")
        try {
            file.writeText(listOf(answer(1), answer(200_000), """{"type":"user","message":{"content":"${"가".repeat(5_000)}"}}""").joinToString("\n", postfix = "\n"))
            assertEquals(201_010L, CliContextSize.ofFile(file, 100L))
            file.writeText("")
            assertNull(CliContextSize.ofFile(file, 100L))
        } finally {
            file.delete()
        }
    }
}
