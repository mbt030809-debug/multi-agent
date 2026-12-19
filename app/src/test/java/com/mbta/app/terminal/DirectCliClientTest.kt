package com.mbta.app.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DirectCliClientTest {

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

}
