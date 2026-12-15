package com.mbta.app.orch.v2

import com.mbta.app.model.orch2.ContractRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MechanicalGateTest {
    @Test
    fun matchesScopeHandlesExactDirectorySingleAndDoubleStar() {
        assertTrue(MechanicalGate.matchesScope("scripts/mbta-bridge.py", "scripts/mbta-bridge.py"))
        assertTrue(MechanicalGate.matchesScope("app/src/ui/Main.kt", "app/src/ui/"))
        assertTrue(MechanicalGate.matchesScope("app/src/ui/Main.kt", "app/src/ui/*.kt"))
        assertFalse(MechanicalGate.matchesScope("app/src/ui/sub/Main.kt", "app/src/ui/*.kt"))
        assertTrue(MechanicalGate.matchesScope("app/src/ui/sub/Main.kt", "app/src/ui/**"))
        assertFalse(MechanicalGate.matchesScope("app/build.gradle.kts", "app/src/ui/**"))
    }

    @Test
    fun rejectsWhenAnyChangedFileIsOutsideAllowedScope() = runBlocking {
        var testRan = false
        val gate = MechanicalGate(
            diffPort = { _, _ -> Result.success(listOf("scripts/mbta-bridge.py", "app/build.gradle.kts")) },
            testPort = { _, _ -> testRan = true; GateTestResult(true) },
        )
        val verdict = gate.evaluate(
            GateRequest(
                taskId = "t1",
                cwd = "/repo",
                scopeGlobs = listOf("scripts/mbta-bridge.py"),
                testCommand = "pytest",
            ),
            contracts = ContractRegistry(),
        )
        assertFalse(verdict.passed)
        assertFalse(verdict.scopeOk)
        assertEquals(listOf("app/build.gradle.kts"), verdict.outOfScopeFiles)
        assertFalse("scope 이탈 시 비용 절감을 위해 테스트 생략", testRan)
    }

    @Test
    fun rejectsWhenContractHashDoesNotMatchRegistry() = runBlocking {
        val contracts = ContractRegistry().freeze("api-v1", "sha-latest", setOf("t1"))
        val gate = MechanicalGate(
            diffPort = { _, _ -> Result.success(listOf("scripts/mbta-bridge.py")) },
            testPort = { _, _ -> GateTestResult(true) },
        )
        val verdict = gate.evaluate(
            GateRequest(
                taskId = "t1",
                cwd = "/repo",
                scopeGlobs = listOf("scripts/**"),
                contractId = "api-v1",
                expectedContractHash = "sha-old",
            ),
            contracts = contracts,
        )
        assertFalse(verdict.passed)
        assertTrue(verdict.scopeOk)
        assertFalse(verdict.contractOk)
        assertTrue(verdict.detail.contains("계약 해시 불일치"))
    }

    @Test
    fun passesWhenScopeContractAndTestsAllSucceedAndBuildsEvent() = runBlocking {
        val contracts = ContractRegistry().freeze("api-v1", "sha-latest", setOf("t1"))
        val gate = MechanicalGate(
            diffPort = { _, _ -> Result.success(listOf("scripts/mbta-bridge.py")) },
            testPort = { _, _ -> GateTestResult(true, "18/18 ok") },
        )
        val verdict = gate.evaluate(
            GateRequest(
                taskId = "t1",
                cwd = "/repo",
                branch = "wt/t1",
                scopeGlobs = listOf("scripts/**"),
                contractId = "api-v1",
                expectedContractHash = "sha-latest",
                testCommand = "node --test",
            ),
            contracts = contracts,
        )
        assertTrue(verdict.passed)
        val ev = verdict.toEvent(seq = 10L)
        assertTrue(ev.passed)
        assertEquals("wt/t1", ev.branch)
        assertEquals(10L, ev.seq)
    }
}
