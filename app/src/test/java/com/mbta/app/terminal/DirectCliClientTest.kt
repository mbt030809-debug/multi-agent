package com.mbta.app.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test
    fun sessionRecord_keepsAdoptedIdAndWorkDirOnSeparateLines() {
        assertEquals("abc\n/home/p", CliPtyBridge.sessionRecord("abc", "/home/p"))
    }

    @Test
    fun reattach_waitsOnlyWhileTheTurnIsUnfinished() {
        assertTrue(CliPtyBridge.isUnfinished(CliPtyBridge.Watch.Running))
        assertTrue(CliPtyBridge.isUnfinished(CliPtyBridge.Watch.Waiting("q")))
        assertFalse(CliPtyBridge.isUnfinished(CliPtyBridge.Watch.Done("a", false)))
        assertFalse(CliPtyBridge.isUnfinished(CliPtyBridge.Watch.Gone))
    }

    @Test
    fun turnMark_keepsToolLogFlagAndReadsOldValue() {
        val worker = CliPtyBridge.TurnMark("abc", 12L, toolLog = false)
        assertEquals(worker, CliPtyBridge.TurnMark.decode(worker.encode()))
        assertEquals(CliPtyBridge.TurnMark("abc", 12L, toolLog = true), CliPtyBridge.TurnMark.decode("abc\n12"))
        assertNull(CliPtyBridge.TurnMark.decode("abc"))
        assertNull(CliPtyBridge.TurnMark.decode(null))
    }

    @Test
    fun reportedCliId_isFilledOnlyForKeptOrchSessions() {
        assertEquals("c1", CliPtyBridge.reportedCliId("orch2-f1-t1", false, "c1"))
        assertEquals("", CliPtyBridge.reportedCliId("f1", true, "c1"))
        assertEquals("", CliPtyBridge.reportedCliId("orch2-router-x", false, "c1"))
        assertEquals("", CliPtyBridge.reportedCliId("orch2-approve-f1-t1", false, "c1"))
    }

    @Test
    fun noShipBlocksWorkerGitShipOpsAndRecognizesOrchMainAndApprove() {
        assertTrue(DirectCliClient.NO_SHIP_TOOLS.any { it.contains("git commit") })
        assertTrue(DirectCliClient.NO_SHIP_TOOLS.any { it.contains("git push") })
        assertTrue(DirectCliClient.NO_SHIP_TOOLS.any { it.contains("git merge") })
        assertTrue(DirectCliClient.NO_SHIP_TOOLS.any { it.contains("git rebase") })
        assertTrue(DirectCliClient.NO_SHIP_TOOLS.any { it.contains("git tag") })
        assertTrue(DirectCliClient.NO_SHIP_TOOLS.any { it.contains("gh release") })
        assertTrue(CliPtyBridge.isOneOff("orch2-approve-f1-t1"))
        assertFalse(CliPtyBridge.isOneOff("orch2-f1-t1"))
        assertFalse(CliPtyBridge.isOneOff("orch2-main-f1"))
        assertTrue(CliPtyBridge.isOrchMain("orch2-main-f1"))
        assertFalse(CliPtyBridge.isOrchMain("f1"))
    }

    @Test
    fun cliThatDiedBeforeFinishingIsAFailureNotAnAnswer() {
        val notice = CliPtyBridge.diedNotice(-9, "", listOf("a", "b", "c", "d", "e", "f"))
        assertEquals("⚠️ CLI 가 답을 끝내기 전에 종료되었습니다 (signal 9).\n\n마지막 작업:\nb\nc\nd\ne\nf", notice)
        assertEquals(
            com.mbta.app.model.FailureKind.USER_ACTION,
            com.mbta.app.model.classifyFailure(CliPtyBridge.diedNotice(-9, "", emptyList()))
        )
    }
}
