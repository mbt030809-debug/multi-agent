package com.mbta.app.orch.v2

import com.mbta.app.model.NotGitRepositoryException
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

    @Test
    fun ignoresLocalSystemAndBuildUntrackedPathsWithoutFalseScopeViolation() = runBlocking {
        assertTrue(MechanicalGate.isIgnoredSystemPath(".mbta/plans/07afafcd_s17.md"))
        assertTrue(MechanicalGate.isIgnoredSystemPath("./.mbta/state.json"))
        assertTrue(MechanicalGate.isIgnoredSystemPath("mbta-wiki-egui/target/debug/.cargo-lock"))
        assertTrue(MechanicalGate.isIgnoredSystemPath("mbta-wiki-egui/Cargo.lock"))
        assertTrue(MechanicalGate.isIgnoredSystemPath("tests/bridge/__pycache__/mod.pyc"))
        assertFalse(MechanicalGate.isIgnoredSystemPath("scripts/mbta-bridge.py"))
        assertFalse(MechanicalGate.isIgnoredSystemPath("app/build.gradle.kts"))
        assertFalse(MechanicalGate.isIgnoredSystemPath("mbta-wiki-rs/Cargo.lock"))

        val gate = MechanicalGate(
            diffPort = { _, _ ->
                Result.success(
                    listOf(
                        "scripts/mbta-bridge.py",
                        ".mbta/plans/07afafcd_s17.md",
                        "mbta-wiki-egui/target/.rustc_info.json",
                        "mbta-wiki-egui/Cargo.lock",
                    )
                )
            },
            testPort = { _, _ -> GateTestResult(true) },
        )
        val verdict = gate.evaluate(
            GateRequest(
                taskId = "t4",
                cwd = "/repo",
                scopeGlobs = listOf("scripts/mbta-bridge.py"),
            ),
            contracts = ContractRegistry(),
        )
        assertTrue(verdict.passed)
        assertTrue(verdict.scopeOk)
        assertEquals(emptyList<String>(), verdict.outOfScopeFiles)
    }

    @Test
    fun stillRejectsRealOutOfScopeFilesWhenIgnoredPathsAreAlsoPresent() = runBlocking {
        val gate = MechanicalGate(
            diffPort = { _, _ ->
                Result.success(
                    listOf(
                        "scripts/mbta-bridge.py",
                        ".mbta/plans/07afafcd_s17.md",
                        "mbta-wiki-egui/Cargo.lock",
                        "app/build.gradle.kts",
                    )
                )
            },
        )
        val verdict = gate.evaluate(
            GateRequest(
                taskId = "t4",
                cwd = "/repo",
                scopeGlobs = listOf("scripts/mbta-bridge.py"),
            ),
            contracts = ContractRegistry(),
        )
        assertFalse(verdict.passed)
        assertFalse(verdict.scopeOk)
        assertEquals(listOf("app/build.gradle.kts"), verdict.outOfScopeFiles)
    }

    private fun request(baseline: Map<String, String>? = null, scope: List<String> = listOf("src/**")) =
        GateRequest(taskId = "t1", cwd = "/work", scopeGlobs = scope, baseline = baseline)

    private fun port(files: List<String>, hashes: Map<String, String>) = object : DiffNamesPort {
        override suspend fun changedFiles(cwd: String, baseRef: String) = Result.success(files)
        override suspend fun fileHashes(cwd: String, files: Collection<String>) = hashes.filterKeys { it in files }
    }

    @Test
    fun passesOutsideGitButRejectsWhenRepositoryDisappeared() = runBlocking {
        val gate = MechanicalGate(diffPort = { _, _ -> Result.failure(NotGitRepositoryException()) })
        assertTrue(gate.evaluate(request(), ContractRegistry()).passed)
        assertFalse(gate.evaluate(request(baseline = emptyMap()), ContractRegistry()).passed)
    }

    @Test
    fun rejectsWhenGitDiffItselfFails() = runBlocking {
        val gate = MechanicalGate(diffPort = { _, _ -> Result.failure(IllegalStateException("fatal")) })
        assertFalse(gate.evaluate(request(), ContractRegistry()).scopeOk)
    }

    @Test
    fun doesNotQueryDiffWithoutScope() = runBlocking {
        var calls = 0
        val gate = MechanicalGate(diffPort = { _, _ -> calls++; Result.failure(IllegalStateException("fatal")) })
        assertTrue(gate.evaluate(request(scope = emptyList()), ContractRegistry()).passed)
        assertEquals(0, calls)
    }

    @Test
    fun ignoresChangesThatExistedBeforeTheTaskStarted() = runBlocking {
        val gate = MechanicalGate(diffPort = port(listOf("docs/a.md", "src/b.kt"), mapOf("docs/a.md" to "h1")))
        assertTrue(gate.evaluate(request(baseline = mapOf("docs/a.md" to "h1")), ContractRegistry()).passed)
    }

    @Test
    fun rejectsPreexistingChangeThatWasEditedOrReverted() = runBlocking {
        val base = mapOf("docs/a.md" to "h1")
        val edited = MechanicalGate(diffPort = port(listOf("docs/a.md"), mapOf("docs/a.md" to "h2")))
        assertEquals(listOf("docs/a.md"), edited.evaluate(request(base), ContractRegistry()).outOfScopeFiles)
        val reverted = MechanicalGate(diffPort = port(emptyList(), mapOf("docs/a.md" to "h0")))
        assertEquals(listOf("docs/a.md"), reverted.evaluate(request(base), ContractRegistry()).outOfScopeFiles)
    }
}
