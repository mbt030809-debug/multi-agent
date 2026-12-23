package com.mbta.app.network

import com.mbta.app.model.ExternalSessionItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

data class GitStatusResult(
    val isGit: Boolean = false,
    val branch: String = "",
    val files: List<String> = emptyList(),
    val diff: String = "",
    val ciSummary: String = "",
    val error: String? = null
)

data class DirListResult(
    val path: String = "~",
    val parent: String = "",
    val dirs: List<String> = emptyList(),
    val error: String? = null
)

/** 위키 페이지 목록 한 줄 */
data class WikiPageInfo(val name: String, val current: Int, val ended: Int, val broken: Boolean = false)

/** 위키 한 줄. id 가 비면 사실이 아닌 메모 줄 */
data class WikiLine(
    val text: String,
    val id: String = "",
    val source: String = "",
    val start: String = "",
    val end: String = "",
    val by: String = "",
    val relation: String = ""
)

data class WikiPage(val name: String, val lines: List<WikiLine>, val links: List<String>, val backlinks: List<String>)

/** [raw] 면 위키 페이지가 아니라 원문 파일. [page] 가 원문 경로 */
data class WikiHit(val page: String, val line: String, val ended: Boolean, val raw: Boolean = false)

/** 위키 관계도(그래프 뷰) 노드 */
data class WikiGraphNode(
    val id: String,
    val name: String,
    val title: String,
    val group: String,
    val degree: Int,
    val missing: Boolean = false
)

/** 위키 관계도 간선 */
data class WikiGraphEdge(val source: String, val target: String)

/** 위키 관계도 전체 데이터 */
data class WikiGraph(
    val nodes: List<WikiGraphNode>,
    val edges: List<WikiGraphEdge>
)

object WorkspaceClient {
    const val BASE_URL = com.mbta.app.model.LOCAL_BRIDGE_BASE
    private const val BASE = BASE_URL
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    /** 로컬 브리지 HTTP/1.1 Keep-Alive 연결 풀 (브리지 소켓 timeout 25s보다 짧은 12s로 stale 연결 재사용 방지) */
    internal val sharedConnectionPool = ConnectionPool(8, 12, TimeUnit.SECONDS)
    internal val client = OkHttpClient.Builder()
        .connectionPool(sharedConnectionPool)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
    suspend fun listDirs(path: String = "~", showHidden: Boolean = false): DirListResult = withContext(Dispatchers.IO) {
        val local = com.mbta.app.terminal.LocalWorkspaceOps.listDirs(path, showHidden)
        return@withContext DirListResult(path = local.path, parent = local.parent, dirs = local.dirs, error = local.error)
    }

    suspend fun createDir(parent: String, name: String): Result<String> = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.createDir(parent, name)
    }

    suspend fun cancelSession(sessionId: String): Boolean = withContext(Dispatchers.IO) {
        if (com.mbta.app.terminal.DirectCliClient.cancelSession(sessionId)) return@withContext true
        false
    }

    suspend fun uploadFile(filename: String, bytes: ByteArray): String? = withContext(Dispatchers.IO) {
        if (com.mbta.app.terminal.DirectCliClient.isReady()) {
            return@withContext com.mbta.app.terminal.DirectCliClient.saveUpload(filename, bytes)
        }
        null
    }

    data class FetchedBridgeSession(
        val messages: List<com.mbta.app.model.ChatMessage>,
        val cliSessionId: String = ""
    )

    suspend fun fetchSessionMessages(
        kind: String,
        sessionId: String,
        agentName: String
    ): List<com.mbta.app.model.ChatMessage> =
        fetchSessionMessagesWithId(kind, sessionId, agentName).messages

    suspend fun fetchSessionMessagesWithId(
        kind: String,
        sessionId: String,
        agentName: String,
        mbtaSessionId: String = ""
    ): FetchedBridgeSession = withContext(Dispatchers.IO) {
        if (sessionId.isBlank() && mbtaSessionId.isBlank()) return@withContext FetchedBridgeSession(emptyList())
        val localHist = com.mbta.app.terminal.LocalWorkspaceOps.fetchLocalSessionMessages(kind, sessionId, agentName)
        if (localHist.messages.isNotEmpty()) {
            return@withContext FetchedBridgeSession(localHist.messages, localHist.cliSessionId)
        }
        return@withContext FetchedBridgeSession(emptyList())
    }

    suspend fun fetchProgress(sessionId: String): List<String> = withContext(Dispatchers.IO) {
        val directProg = com.mbta.app.terminal.DirectCliClient.getProgress(sessionId)
        if (directProg.isNotEmpty() || com.mbta.app.terminal.DirectCliClient.isRunning(sessionId)) {
            return@withContext directProg
        }
        emptyList()
    }

    suspend fun fetchBridgeSessions(kind: String): List<com.mbta.app.model.ExternalSessionItem> = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.fetchLocalSessions(kind)
    }

    suspend fun fetchStatus(cwd: String): GitStatusResult = withContext(Dispatchers.IO) {
        val st = com.mbta.app.terminal.LocalWorkspaceOps.fetchGitStatus(cwd)
        return@withContext GitStatusResult(isGit = st.isGit, branch = st.branch, files = st.files, diff = st.diff, error = st.error)
    }

    data class WorktreeInfo(
        val worktreePath: String,
        val branch: String,
        val baseCwd: String = ""
    )

    suspend fun createWorktreeInfo(cwd: String, name: String): WorktreeInfo? = withContext(Dispatchers.IO) {
        val wt = com.mbta.app.terminal.LocalWorkspaceOps.createWorktreeInfo(cwd, name) ?: return@withContext null
        return@withContext WorktreeInfo(worktreePath = wt.worktreePath, branch = wt.branch, baseCwd = wt.baseCwd)
    }

    suspend fun createWorktree(cwd: String, name: String): String? =
        createWorktreeInfo(cwd, name)?.worktreePath

    suspend fun mergeWorktree(
        baseCwd: String,
        worktreePath: String,
        branch: String,
        removeAfter: Boolean = true
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.mergeWorktree(baseCwd, worktreePath, branch, removeAfter)
    }

    data class QuotaInfo(
        val pct: Int?,
        val label: String,
        val fiveHourResetMs: Long = 0L,
        val weekResetMs: Long = 0L
    )

    /** CLI 의 슬래시 명령·스킬 (브릿지가 agy 의 /help·/skills, Claude Code 의 스킬·명령 파일에서 읽음) */
    data class CliCommand(val command: String, val description: String, val isSkill: Boolean)

    suspend fun fetchCommands(kind: String, cwd: String = ""): List<CliCommand> = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.fetchCommands(cwd).map { CliCommand(it.command, it.description, it.isSkill) }
    }

    suspend fun fetchProjectRules(cwd: String): String = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.fetchProjectRules(cwd)
    }

    /** 로컬 전역 지침(CLAUDE.md·GEMINI.md 중 최신) 읽기. 브리지 연결 실패 시 null */
    suspend fun fetchGlobalRules(): String? = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.fetchGlobalRules()
    }

    /** 전역 지침을 CLAUDE.md·GEMINI.md 양쪽에 동기화 저장 */
    suspend fun saveGlobalRules(rules: String): Boolean = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.saveGlobalRules(rules)
    }

    /** 모든 AI가 공통으로 쓰는 로컬 스킬 (~/.claude/skills 원본 + ~/.gemini/config/skills 링크) */
    data class LocalSkill(val name: String, val description: String, val content: String)

    suspend fun fetchGlobalSkills(): List<LocalSkill>? = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.fetchGlobalSkills().map { LocalSkill(it.name, it.description, it.content) }
    }

    suspend fun fetchGlobalSkill(name: String): LocalSkill? = withContext(Dispatchers.IO) {
        val item = com.mbta.app.terminal.LocalWorkspaceOps.fetchGlobalSkill(name) ?: return@withContext null
        return@withContext LocalSkill(item.name, item.description, item.content)
    }

    suspend fun saveGlobalSkill(name: String, description: String, content: String): Boolean = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.saveGlobalSkill(name, description, content)
    }

    suspend fun deleteGlobalSkill(name: String): Boolean = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.deleteGlobalSkill(name)
    }

    suspend fun fetchLocalHooks(): List<com.mbta.app.model.LocalHookEntry> = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalHooksOps.listHooks()
    }

    suspend fun saveLocalHook(entry: com.mbta.app.model.LocalHookEntry): Boolean = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalHooksOps.upsertHook(entry)
    }

    suspend fun toggleLocalHook(id: String, enabled: Boolean): Boolean = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalHooksOps.toggleHook(id, enabled)
    }

    suspend fun deleteLocalHook(id: String): Boolean = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalHooksOps.deleteHook(id)
    }

    suspend fun fetchQuota(kind: String, force: Boolean = false): QuotaInfo = withContext(Dispatchers.IO) {
        val local = runCatching {
            com.mbta.app.terminal.LocalQuotaFetcher.fetchQuota(kind, force)
        }.getOrNull()
        QuotaInfo(local?.pct, local?.label.orEmpty(), local?.fiveHourResetMs ?: 0L, local?.weekResetMs ?: 0L)
    }

    private fun wikiGet(path: String): Pair<Int, kotlinx.serialization.json.JsonObject?> {
        val ctx = com.mbta.app.terminal.DirectCliClient.contextOrNull() ?: return 0 to null
        return com.mbta.app.terminal.WikiLocal.run(ctx, listOf("get", path))
    }

    private fun enc(text: String) = java.net.URLEncoder.encode(text, "UTF-8")

    /** 마지막 git 백업이 실패했으면 그 이유. [wikiPages] 가 갱신함 */
    @Volatile
    var wikiSyncFailure = ""
        private set

    /** 페이지 목록. 브리지 연결 실패면 null */
    suspend fun wikiPages(): List<WikiPageInfo>? = withContext(Dispatchers.IO) {
        runCatching {
            val (code, obj) = wikiGet("/wiki/pages")
            if (code != 200 || obj == null) return@runCatching null
            wikiSyncFailure = obj["sync"]?.jsonPrimitive?.contentOrNull.orEmpty()
            obj["pages"]?.jsonArray.orEmpty().map { el ->
                val o = el.jsonObject
                WikiPageInfo(
                    o["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    o["current"]?.jsonPrimitive?.intOrNull ?: 0,
                    o["ended"]?.jsonPrimitive?.intOrNull ?: 0,
                    o["broken"]?.jsonPrimitive?.booleanOrNull == true
                )
            }
        }.getOrNull()
    }

    /** 위키 연결 관계도 그래프. 실패면 null */
    suspend fun wikiGraph(): WikiGraph? = withContext(Dispatchers.IO) {
        runCatching {
            val (code, obj) = wikiGet("/wiki/graph")
            if (code != 200 || obj == null) return@runCatching null
            val nodes = obj["nodes"]?.jsonArray.orEmpty().map { el ->
                val o = el.jsonObject
                val id = o["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val name = o["name"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { id }
                WikiGraphNode(
                    id = id,
                    name = name,
                    title = o["title"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { name },
                    group = o["group"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "root" },
                    degree = o["degree"]?.jsonPrimitive?.intOrNull ?: 0,
                    missing = o["missing"]?.jsonPrimitive?.booleanOrNull == true
                )
            }
            val edges = obj["edges"]?.jsonArray.orEmpty().mapNotNull { el ->
                val o = el.jsonObject
                val s = o["source"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val t = o["target"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (s.isNotBlank() && t.isNotBlank()) WikiGraphEdge(s, t) else null
            }
            WikiGraph(nodes, edges)
        }.getOrNull()
    }

    /** 페이지 한 장. 없거나 실패면 null */
    suspend fun wikiPage(name: String): WikiPage? = withContext(Dispatchers.IO) {
        runCatching {
            val (code, obj) = wikiGet("/wiki/page?name=${enc(name)}")
            if (code != 200 || obj == null) return@runCatching null
            fun str(o: kotlinx.serialization.json.JsonObject, k: String) = o[k]?.jsonPrimitive?.contentOrNull.orEmpty()
            WikiPage(
                name = str(obj, "name"),
                lines = obj["lines"]?.jsonArray.orEmpty().map { el ->
                    val o = el.jsonObject
                    WikiLine(str(o, "text"), str(o, "id"), str(o, "source"), str(o, "start"), str(o, "end"), str(o, "by"), str(o, "relation"))
                },
                links = obj["links"]?.jsonArray.orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull },
                backlinks = obj["backlinks"]?.jsonArray.orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }
            )
        }.getOrNull()
    }

    /** 검색. 실패면 null */
    suspend fun wikiSearch(query: String): List<WikiHit>? = withContext(Dispatchers.IO) {
        runCatching {
            val (code, obj) = wikiGet("/wiki/search?q=${enc(query)}")
            if (code != 200 || obj == null) return@runCatching null
            obj["results"]?.jsonArray.orEmpty().map { el ->
                val o = el.jsonObject
                WikiHit(
                    o["page"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    o["line"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    o["ended"]?.jsonPrimitive?.booleanOrNull == true,
                    o["kind"]?.jsonPrimitive?.contentOrNull == "raw"
                )
            }
        }.getOrNull()
    }

    /** 사실 한 줄 기록. (성공 여부, 브리지가 준 안내 또는 이유) */
    suspend fun wikiRecord(page: String, fact: String, source: String, replaces: String = ""): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        try {
            val body = buildJsonObject {
                put("page", JsonPrimitive(page))
                put("fact", JsonPrimitive(fact))
                put("source", JsonPrimitive(source))
                put("replaces", JsonPrimitive(replaces))
            }.toString()
            val ctx = com.mbta.app.terminal.DirectCliClient.contextOrNull()
                ?: return@withContext false to "앱 컨텍스트가 초기화되지 않았습니다"
            val (code, obj) = com.mbta.app.terminal.WikiLocal.run(ctx, listOf("record"), body)
            val ok = obj?.get("ok")?.jsonPrimitive?.booleanOrNull == true
            val msg = obj?.get(if (ok) "message" else "error")?.jsonPrimitive?.contentOrNull
            ok to (msg ?: "위키에 기록하지 못했습니다 ($code)")
        } catch (e: Exception) {
            false to "위키에 기록하지 못했습니다: ${e.message}"
        }
    }

    /** 오케 v2 MechanicalGate용: 지정 기준(baseRef) 대비 변경·신규 파일 경로 목록 조회 */
    suspend fun fetchGitDiffNames(cwd: String, baseRef: String = "HEAD"): Result<List<String>> = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.fetchGitDiffNames(cwd, baseRef)
    }

    suspend fun fetchGitFileHashes(cwd: String, files: Collection<String>): Map<String, String> = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.fetchGitFileHashes(cwd, files)
    }

}
