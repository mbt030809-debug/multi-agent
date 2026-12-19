package com.mbta.app.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DirectCliClientTest {

    @Test
    fun parseClaudeStream_extractsResultTokensSessionAndModel() {
        val stream = """
            {"type":"system","session_id":"sess-claude-1"}
            {"type":"assistant","message":{"content":[{"type":"tool_use","name":"Read","input":{"file_path":"/sdcard/a.kt"}}]}}
            {"type":"result","result":"완료했습니다.","session_id":"sess-claude-1","usage":{"input_tokens":120,"cache_read_input_tokens":30,"output_tokens":45},"modelUsage":{"claude-sonnet-4-6":{}}}
        """.trimIndent()

        val res = DirectCliClient.parseClaudeStream(stream)
        assertNull(res.error)
        assertEquals("완료했습니다.", res.text)
        assertEquals("sess-claude-1", res.cliSessionId)
        assertEquals(150, res.inputTokens)
        assertEquals(45, res.outputTokens)
        assertEquals("claude-sonnet-4-6", res.servedModel)
    }

    @Test
    fun parseOpenCodeStream_extractsTextTokensAndSession() {
        val stream = """
            {"type":"text","sessionID":"oc-99","part":{"type":"text","text":"첫 줄"}}
            {"type":"text","sessionID":"oc-99","part":{"type":"text","text":"둘째 줄"}}
            {"type":"step_finish","sessionID":"oc-99","part":{"tokens":{"input":200,"output":60}}}
        """.trimIndent()

        val res = DirectCliClient.parseOpenCodeStream(stream)
        assertNull(res.error)
        assertEquals("첫 줄\n둘째 줄", res.text)
        assertEquals("oc-99", res.cliSessionId)
        assertEquals(200, res.inputTokens)
        assertEquals(60, res.outputTokens)
    }

    @Test
    fun parseAgyStream_extractsResponseAndConversationId() {
        val stream = """
            ERROR: logging before google.Init
            {"conversation_id":"agy-42","result":"안티그래비티 답변","usage":{"input_tokens":80,"output_tokens":20}}
        """.trimIndent()

        val res = DirectCliClient.parseAgyStream(stream)
        assertNull(res.error)
        assertEquals("안티그래비티 답변", res.text)
        assertEquals("agy-42", res.cliSessionId)
        assertEquals(80, res.inputTokens)
        assertEquals(20, res.outputTokens)
    }

    @Test
    fun resolveShebangCommand_rewritesUsrBinEnvNodeToPrefixBin() {
        val tmpRoot = java.nio.file.Files.createTempDirectory("mbta-shebang-test").toFile()
        try {
            val prefixBin = java.io.File(tmpRoot, "bin").apply { mkdirs() }
            val fakeNode = java.io.File(prefixBin, "node").apply { writeText("#!/bin/sh\n") }
            val fakeClaude = java.io.File(prefixBin, "claude").apply {
                writeText("#!/usr/bin/env node\nconsole.log(\'ok\')\n")
            }
            val resolved = DirectCliClient.resolveShebangCommand(
                listOf(fakeClaude.absolutePath, "-p", "hi"),
                tmpRoot
            )
            assertEquals(listOf(fakeNode.absolutePath, fakeClaude.absolutePath, "-p", "hi"), resolved)
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun buildClaudePinnedModelEnv_pinsMainHelperAndSubagentSlots() {
        val env = DirectCliClient.buildClaudePinnedModelEnv(mapOf("HOME" to "/tmp"), "sonnet")
        assertEquals("sonnet", env["ANTHROPIC_MODEL"])
        assertEquals("claude-sonnet-5-5", env["ANTHROPIC_DEFAULT_HAIKU_MODEL"])
        assertEquals("claude-sonnet-5-5", env["ANTHROPIC_SMALL_FAST_MODEL"])
        assertEquals("sonnet", env["CLAUDE_CODE_SUBAGENT_MODEL"])
    }

    @Test
    fun parseClaudeStream_prefersAssistantModelOverHelperHaikuInModelUsage() {
        val stream = """
            {"type":"system","model":"claude-sonnet-4-6","session_id":"sess-2"}
            {"type":"assistant","message":{"model":"claude-sonnet-4-6","content":[{"type":"text","text":"Sonnet 답변"}]}}
            {"type":"result","result":"Sonnet 답변","session_id":"sess-2","usage":{"input_tokens":100,"output_tokens":20},"modelUsage":{"claude-haiku-4-5-20251001":{"outputTokens":3},"claude-sonnet-4-6":{"outputTokens":20}}}
        """.trimIndent()

        val res = DirectCliClient.parseClaudeStream(stream)
        assertNull(res.error)
        assertEquals("claude-sonnet-4-6", res.servedModel)
    }
}
