package com.mbta.app.orch.v2

import com.mbta.app.model.NotGitRepositoryException
import com.mbta.app.model.orch2.ContractRegistry
import com.mbta.app.model.orch2.GateEvaluated
import com.mbta.app.model.orch2.LaneScheduler
import com.mbta.app.network.WorkspaceClient

/** 변경 파일 목록 조회 창구 (운영은 브리지 `/git/diff-names`, 테스트는 가짜 주입) */
fun interface DiffNamesPort {
    suspend fun changedFiles(cwd: String, baseRef: String): Result<List<String>>

    /** 파일별 내용 해시. 알 수 없으면 빠지거나 빈 값 */
    suspend fun fileHashes(cwd: String, files: Collection<String>): Map<String, String> = emptyMap()

    /** 작업 시작 기준: 지금의 변경 파일 → 해시. 조회하지 못하거나 git 저장소가 아니거나 지원하지 않으면 null */
    suspend fun snapshot(cwd: String): Map<String, String>? = null
}

/** 기본 브리지 구현 */
object BridgeDiffNamesPort : DiffNamesPort {
    override suspend fun changedFiles(cwd: String, baseRef: String): Result<List<String>> =
        WorkspaceClient.fetchGitDiffNames(cwd, baseRef)

    override suspend fun fileHashes(cwd: String, files: Collection<String>): Map<String, String> =
        WorkspaceClient.fetchGitFileHashes(cwd, files)

    override suspend fun snapshot(cwd: String): Map<String, String>? {
        val files = changedFiles(cwd, "HEAD").getOrNull() ?: return null
        return fileHashes(cwd, files).filterValues { it.isNotEmpty() }
    }
}

/** Acceptance 테스트 실행 결과 */
data class GateTestResult(
    val ok: Boolean,
    val summary: String = "",
)

/** Acceptance 테스트 실행 창구 (운영은 브리지/러너 주입, 테스트는 가짜 주입) */
fun interface GateTestPort {
    suspend fun runTests(cwd: String, command: String): GateTestResult
}

/** 기계 검사 게이트 입력 */
data class GateRequest(
    val taskId: String,
    val cwd: String,
    val baseRef: String = "HEAD",
    val branch: String = "",
    val scopeGlobs: List<String> = emptyList(),
    val siblingScopeGlobs: List<String> = emptyList(),
    val contractId: String? = null,
    val expectedContractHash: String? = null,
    val testCommand: String = "",
    /** 작업 시작 때 이미 있던 변경(파일 → 해시). 내용이 그대로면 이 작업의 변경으로 보지 않음. null 이면 기준 없음 */
    val baseline: Map<String, String>? = null,
)

/** 기계 검사 게이트 판정 결과 */
data class GateVerdict(
    val taskId: String,
    val branch: String,
    val scopeOk: Boolean,
    val contractOk: Boolean,
    val testsOk: Boolean,
    val outOfScopeFiles: List<String>,
    val detail: String,
) {
    val passed: Boolean get() = scopeOk && contractOk && testsOk

    fun toEvent(seq: Long): GateEvaluated = GateEvaluated(
        seq = seq,
        taskId = taskId,
        scopeOk = scopeOk,
        contractOk = contractOk,
        testsOk = testsOk,
        branch = branch,
        detail = detail,
    )
}

/**
 * 머지 큐 진입 전 3중 기계 검사 게이트:
 * 1) `git diff --name-only` 기준, 작업 시작 뒤 달라진 scope 이탈 파일 0건 (git 저장소가 아니면 건너뜀)
 * 2) 계약 ID 지정 시 ContractRegistry 최신 해시 일치
 * 3) acceptance 테스트 명령 통과
 */
class MechanicalGate(
    private val diffPort: DiffNamesPort = BridgeDiffNamesPort,
    private val testPort: GateTestPort = GateTestPort { _, _ -> GateTestResult(true, "테스트 명령 없음") },
) {
    suspend fun evaluate(req: GateRequest, contracts: ContractRegistry): GateVerdict {
        val reasons = mutableListOf<String>()

        // 1) Scope 검사 (scope 가 없으면 검사할 것이 없으므로 diff 를 조회하지 않음)
        var outOfScope: List<String> = emptyList()
        var scopeOk = true
        if (req.scopeGlobs.isNotEmpty()) {
            val diffRes = diffPort.changedFiles(req.cwd, req.baseRef)
            val error = diffRes.exceptionOrNull()
            // git 저장소가 아니면 검사할 방법이 없음. 시작 때 저장소였는데(baseline 있음) 사라진 경우는 반려
            if (error != null && !(error is NotGitRepositoryException && req.baseline == null)) {
                scopeOk = false
                reasons += "diff 조회 실패: ${error.message ?: "알 수 없음"}"
            } else if (error == null) {
                val changed = changedSinceStart(req, diffRes.getOrDefault(emptyList()))
                    .filterNot { isIgnoredSystemPath(it) }
                outOfScope = changed.filterNot { file ->
                    req.scopeGlobs.any { glob -> matchesScope(file, glob) } ||
                        req.siblingScopeGlobs.any { glob -> matchesScope(file, glob) }
                }
                scopeOk = outOfScope.isEmpty()
                if (!scopeOk) {
                    reasons += "scope 이탈(${outOfScope.size}건): ${outOfScope.take(5).joinToString(", ")}"
                }
            }
        }

        // 2) 계약 해시 일치 검사
        val contractOk = if (req.contractId.isNullOrBlank()) {
            true
        } else {
            contracts.isHashMatching(req.contractId, req.expectedContractHash).also { ok ->
                if (!ok) {
                    val latest = contracts.contracts[req.contractId]?.hash ?: "미등록"
                    reasons += "계약 해시 불일치(${req.contractId}: 워커=${req.expectedContractHash ?: "없음"}, 최신=$latest)"
                }
            }
        }

        // 3) Acceptance 테스트 검사 (앞선 검사가 실패했으면 비용 절감을 위해 건너뛸 수 있으나, 명시적 진단을 위해 scope+contract 통과 시 실행)
        val testsOk = if (req.testCommand.isBlank()) {
            true
        } else if (!scopeOk || !contractOk) {
            false
        } else {
            val tr = testPort.runTests(req.cwd, req.testCommand)
            if (!tr.ok) {
                reasons += "테스트 실패: ${tr.summary.ifBlank { req.testCommand }}"
            }
            tr.ok
        }

        return GateVerdict(
            taskId = req.taskId,
            branch = req.branch,
            scopeOk = scopeOk,
            contractOk = contractOk,
            testsOk = testsOk,
            outOfScopeFiles = outOfScope,
            detail = if (reasons.isEmpty()) "통과" else reasons.joinToString(" | "),
        )
    }

    /** 작업 시작 때의 기준([DiffNamesPort.snapshot]) */
    suspend fun snapshot(cwd: String): Map<String, String>? = diffPort.snapshot(cwd)

    /** 시작 뒤 달라진 파일. 시작 때 있던 변경을 되돌린 것(지금 diff 에 없음)도 포함 */
    private suspend fun changedSinceStart(req: GateRequest, current: List<String>): List<String> {
        val base = req.baseline ?: return current
        val all = (current + base.keys).distinct()
        val now = diffPort.fileHashes(req.cwd, all.filter { it in base })
        return all.filter { base[it] == null || now[it] != base[it] }
    }

    companion object {
        private val IGNORED_SYSTEM_EXACT = setOf(
            ".mbta",
            "mbta-wiki-egui/Cargo.lock",
            ".DS_Store",
        )
        private val IGNORED_SYSTEM_PREFIXES = listOf(
            ".mbta/",
            "mbta-wiki-egui/target/",
            "mbta-wiki-rs/target/",
            "target/",
            ".gradle/",
            ".kotlin/",
            ".idea/",
            ".cxx/",
            ".pytest_cache/",
            "__pycache__/",
            "node_modules/",
        )
        private val IGNORED_SYSTEM_SEGMENTS = listOf(
            "/.mbta/",
            "/__pycache__/",
            "/.pytest_cache/",
        )

        /** 로컬 시스템·빌드 산출물 미추적 경로 여부 (scope 이탈 오탐 방지) */
        fun isIgnoredSystemPath(rawFile: String): Boolean {
            val file = LaneScheduler.normalizePattern(rawFile)
            if (file.isEmpty()) return true
            if (file in IGNORED_SYSTEM_EXACT) return true
            if (IGNORED_SYSTEM_PREFIXES.any { file.startsWith(it) }) return true
            if (IGNORED_SYSTEM_SEGMENTS.any { file.contains(it) }) return true
            if (file.endsWith(".pyc") || file.endsWith("/.DS_Store")) return true
            return false
        }

        /** 파일 경로가 허용된 scope 글롭(정확 일치, 디렉터리 접두사, `*`/`**` 와일드카드)에 속하는지 판정 */
        fun matchesScope(rawFile: String, rawGlob: String): Boolean {
            val file = LaneScheduler.normalizePattern(rawFile)
            val glob = LaneScheduler.normalizePattern(rawGlob)
            if (file.isEmpty() || glob.isEmpty()) return false
            if (glob == "*" || glob == "**") return true
            if (glob.endsWith("/")) {
                return file.startsWith(glob)
            }
            if (!glob.contains('*')) {
                return file == glob || file.startsWith("$glob/")
            }
            val regexStr = buildString {
                append("^")
                var i = 0
                while (i < glob.length) {
                    val c = glob[i]
                    if (c == '*' && i + 1 < glob.length && glob[i + 1] == '*') {
                        append(".*")
                        i += 2
                    } else if (c == '*') {
                        append("[^/]*")
                        i++
                    } else {
                        if ("\\.[]{}()+-?^$|".contains(c)) append('\\')
                        append(c)
                        i++
                    }
                }
                append("$")
            }
            return Regex(regexStr).matches(file)
        }
    }
}
