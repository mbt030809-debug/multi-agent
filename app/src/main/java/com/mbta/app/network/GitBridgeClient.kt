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
data class WikiPageInfo(val name: String, val current: Int, val ended: Int)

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

data class WikiHit(val page: String, val line: String, val ended: Boolean)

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

object GitBridgeClient {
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
    /** 병합·푸시는 브릿지에서 여러 git 명령을 거쳐 60초를 넘을 수 있음 (브릿지는 성공했는데 앱만 실패로 보던 문제).
     *  브릿지 병합 단계들의 시간 한도 합보다 길게 둠 */
    private val slowGitClient = client.newBuilder()
        .readTimeout(180, TimeUnit.SECONDS)
        .build()

    /** 이보다 낮은 브릿지는 구버전으로 알림 (전송은 막지 않음).
     *  v38: no_ship(서브의 커밋·푸시 차단), new_conversation(새 CLI 대화), 작업 결과의 cli_session_id */
    const val MIN_BRIDGE_VERSION = 38

    /** /health 응답의 version 정수. 꺼져 있거나 응답 실패면 null. */
    suspend fun fetchBridgeVersion(): Int? = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder().url("$BASE/health").get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val raw = resp.body?.string().orEmpty()
                json.parseToJsonElement(raw).jsonObject["version"]?.jsonPrimitive?.intOrNull ?: 0
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun listDirs(path: String = "~", showHidden: Boolean = false): DirListResult = withContext(Dispatchers.IO) {
        val local = com.mbta.app.terminal.LocalWorkspaceOps.listDirs(path, showHidden)
        return@withContext DirListResult(path = local.path, parent = local.parent, dirs = local.dirs, error = local.error)
        try {
            val encoded = java.net.URLEncoder.encode(path.ifBlank { "~" }, "UTF-8")
            val hiddenParam = if (showHidden) "&hidden=1" else ""
            val req = Request.Builder().url("$BASE/dirs?path=$encoded$hiddenParam").get().build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val err = runCatching { json.parseToJsonElement(raw).jsonObject["error"]?.jsonPrimitive?.contentOrNull }.getOrNull()
                    return@withContext DirListResult(path = path, error = err ?: "폴더 조회 실패 (HTTP ${resp.code})")
                }
                val obj = json.parseToJsonElement(raw).jsonObject
                val curPath = obj["path"]?.jsonPrimitive?.contentOrNull ?: path
                val parent = obj["parent"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val dirs = obj["dirs"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
                DirListResult(path = curPath, parent = parent, dirs = dirs)
            }
        } catch (e: Exception) {
            DirListResult(path = path, error = "브릿지 연결 실패: ${e.message ?: "응답 없음"}")
        }
    }

    suspend fun createDir(parent: String, name: String): Result<String> = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.createDir(parent, name)
        try {
            val body = buildJsonObject {
                put("parent", JsonPrimitive(parent.ifBlank { "~" }))
                put("name", JsonPrimitive(name.trim()))
            }.toString()
            val req = Request.Builder().url("$BASE/mkdir").post(body.toRequestBody(jsonMedia)).build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                if (!resp.isSuccessful) {
                    val err = obj?.get("error")?.jsonPrimitive?.contentOrNull ?: "폴더 생성 실패 (HTTP ${resp.code})"
                    return@withContext Result.failure(IllegalStateException(err))
                }
                val created = obj?.get("path")?.jsonPrimitive?.contentOrNull
                    ?: return@withContext Result.failure(IllegalStateException("응답에 경로가 없습니다"))
                Result.success(created)
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException("브릿지 연결 실패: ${e.message ?: "응답 없음"}"))
        }
    }

    suspend fun cancelSession(sessionId: String): Boolean = withContext(Dispatchers.IO) {
        if (com.mbta.app.terminal.DirectCliClient.cancelSession(sessionId)) return@withContext true
        if (sessionId.isBlank()) return@withContext false
        try {
            val body = buildJsonObject { put("session_id", JsonPrimitive(sessionId)) }.toString()
            val req = Request.Builder().url("$BASE/cancel").post(body.toRequestBody(jsonMedia)).build()
            client.newCall(req).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    suspend fun uploadFile(filename: String, bytes: ByteArray): String? = withContext(Dispatchers.IO) {
        if (com.mbta.app.terminal.DirectCliClient.isReady()) {
            return@withContext com.mbta.app.terminal.DirectCliClient.saveUpload(filename, bytes)
        }
        try {
            val b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
            val body = buildJsonObject {
                put("filename", JsonPrimitive(filename))
                put("base64", JsonPrimitive(b64))
            }.toString()
            val req = Request.Builder().url("$BASE/upload").post(body.toRequestBody(jsonMedia)).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val raw = resp.body?.string().orEmpty()
                json.parseToJsonElement(raw).jsonObject["path"]?.jsonPrimitive?.contentOrNull
            }
        } catch (_: Exception) {
            null
        }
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
        try {
            val encoded = java.net.URLEncoder.encode(sessionId, "UTF-8")
            val encodedMbta = java.net.URLEncoder.encode(mbtaSessionId, "UTF-8")
            val url = if (mbtaSessionId.isNotBlank()) {
                "$BASE/session_messages?kind=$kind&id=$encoded&mbta_session_id=$encodedMbta"
            } else {
                "$BASE/session_messages?kind=$kind&id=$encoded"
            }
            val req = Request.Builder().url(url).get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext FetchedBridgeSession(emptyList())
                val raw = resp.body?.string().orEmpty()
                val root = json.parseToJsonElement(raw).jsonObject
                val resolvedSid = root["cli_session_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val arr = root["messages"]?.jsonArray ?: return@withContext FetchedBridgeSession(emptyList(), resolvedSid)
                val msgs = arr.mapNotNull { el ->
                    val obj = el.jsonObject
                    val roleStr = obj["role"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val content = obj["content"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (content.isBlank()) return@mapNotNull null
                    val role = if (roleStr == "user") com.mbta.app.model.MessageRole.USER else com.mbta.app.model.MessageRole.ASSISTANT
                    com.mbta.app.model.ChatMessage(
                        id = "msg_${java.util.UUID.randomUUID()}",
                        role = role,
                        content = content,
                        agentName = if (role == com.mbta.app.model.MessageRole.ASSISTANT) agentName else ""
                    )
                }
                FetchedBridgeSession(msgs, resolvedSid)
            }
        } catch (_: Exception) {
            FetchedBridgeSession(emptyList())
        }
    }

    suspend fun fetchProgress(sessionId: String): List<String> = withContext(Dispatchers.IO) {
        val directProg = com.mbta.app.terminal.DirectCliClient.getProgress(sessionId)
        if (directProg.isNotEmpty() || com.mbta.app.terminal.DirectCliClient.isRunning(sessionId)) {
            return@withContext directProg
        }
        if (com.mbta.app.terminal.DirectCliClient.isReady()) return@withContext emptyList()
        if (sessionId.isBlank()) return@withContext emptyList()
        try {
            val encoded = java.net.URLEncoder.encode(sessionId, "UTF-8")
            val req = Request.Builder().url("$BASE/progress?session_id=$encoded").get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext emptyList()
                val raw = resp.body?.string().orEmpty()
                val arr = json.parseToJsonElement(raw).jsonObject["lines"]?.jsonArray ?: return@withContext emptyList()
                arr.mapNotNull { it.jsonPrimitive.contentOrNull }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun fetchBridgeSessions(kind: String): List<com.mbta.app.model.ExternalSessionItem> = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.fetchLocalSessions(kind)
        try {
            val req = Request.Builder().url("$BASE/sessions?kind=$kind").get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext emptyList()
                val raw = resp.body?.string().orEmpty()
                val arr = json.parseToJsonElement(raw).jsonObject["sessions"]?.jsonArray ?: return@withContext emptyList()
                arr.mapNotNull { el ->
                    val obj = el.jsonObject
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val title = obj["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: id
                    val updatedAt = obj["updatedAt"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
                    val updatedLabel = obj["updatedLabel"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    com.mbta.app.model.ExternalSessionItem(
                        id = id,
                        title = title,
                        updatedAt = updatedAt,
                        updatedLabel = updatedLabel
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun fetchStatus(cwd: String): GitStatusResult = withContext(Dispatchers.IO) {
        val st = com.mbta.app.terminal.LocalWorkspaceOps.fetchGitStatus(cwd)
        return@withContext GitStatusResult(isGit = st.isGit, branch = st.branch, files = st.files, diff = st.diff, error = st.error)
        try {
            val body = buildJsonObject { put("cwd", JsonPrimitive(cwd)) }.toString()
            val req = Request.Builder().url("$BASE/git/status").post(body.toRequestBody(jsonMedia)).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext GitStatusResult(isGit = false, error = "로컬 브릿지 오류 (HTTP ${resp.code})")
                }
                val raw = resp.body?.string().orEmpty()
                val obj = json.parseToJsonElement(raw).jsonObject
                GitStatusResult(
                    isGit = obj["isGit"]?.jsonPrimitive?.booleanOrNull == true,
                    branch = obj["branch"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    files = obj["files"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty(),
                    diff = obj["diff"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    ciSummary = obj["ciSummary"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    error = obj["error"]?.jsonPrimitive?.contentOrNull
                )
            }
        } catch (e: Exception) {
            GitStatusResult(isGit = false, error = "로컬 브릿지 연결 실패 (${e.message})")
        }
    }

    data class WorktreeInfo(
        val worktreePath: String,
        val branch: String,
        val baseCwd: String = ""
    )

    suspend fun createWorktreeInfo(cwd: String, name: String): WorktreeInfo? = withContext(Dispatchers.IO) {
        val wt = com.mbta.app.terminal.LocalWorkspaceOps.createWorktreeInfo(cwd, name) ?: return@withContext null
        return@withContext WorktreeInfo(worktreePath = wt.worktreePath, branch = wt.branch, baseCwd = wt.baseCwd)
        runCatching {
            val body = buildJsonObject {
                put("cwd", JsonPrimitive(cwd))
                put("name", JsonPrimitive(name))
            }.toString()
            val req = Request.Builder().url("$BASE/git/worktree/create").post(body.toRequestBody(jsonMedia)).build()
            client.newCall(req).execute().use { resp ->
                val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                if (obj["ok"]?.jsonPrimitive?.booleanOrNull == true) {
                    val path = obj["worktreePath"]?.jsonPrimitive?.contentOrNull ?: return@use null
                    val branch = obj["branch"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val base = obj["baseCwd"]?.jsonPrimitive?.contentOrNull ?: cwd
                    WorktreeInfo(worktreePath = path, branch = branch, baseCwd = base)
                } else null
            }
        }.getOrNull()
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
        try {
            val body = buildJsonObject {
                put("baseCwd", JsonPrimitive(baseCwd))
                put("worktreePath", JsonPrimitive(worktreePath))
                put("branch", JsonPrimitive(branch))
                put("removeAfter", JsonPrimitive(removeAfter))
            }.toString()
            val req = Request.Builder().url("$BASE/git/worktree/merge").post(body.toRequestBody(jsonMedia)).build()
            slowGitClient.newCall(req).execute().use { resp ->
                val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull == true
                val msg = obj["output"]?.jsonPrimitive?.contentOrNull
                    ?: obj["error"]?.jsonPrimitive?.contentOrNull
                    ?: if (ok) "병합 완료" else "병합 실패"
                ok to msg
            }
        } catch (e: Exception) {
            false to (e.message ?: "오류")
        }
    }

    suspend fun removeWorktree(
        baseCwd: String,
        worktreePath: String,
        branch: String
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.removeWorktree(baseCwd, worktreePath, branch)
        try {
            val body = buildJsonObject {
                put("baseCwd", JsonPrimitive(baseCwd))
                put("worktreePath", JsonPrimitive(worktreePath))
                put("branch", JsonPrimitive(branch))
            }.toString()
            val req = Request.Builder().url("$BASE/git/worktree/remove").post(body.toRequestBody(jsonMedia)).build()
            client.newCall(req).execute().use { resp ->
                val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull == true
                val msg = obj["output"]?.jsonPrimitive?.contentOrNull
                    ?: obj["error"]?.jsonPrimitive?.contentOrNull
                    ?: if (ok) "삭제 완료" else "삭제 실패"
                ok to msg
            }
        } catch (e: Exception) {
            false to (e.message ?: "오류")
        }
    }

    suspend fun commit(cwd: String, message: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.commit(cwd, message)
        try {
            val body = buildJsonObject {
                put("cwd", JsonPrimitive(cwd))
                put("message", JsonPrimitive(message))
            }.toString()
            val req = Request.Builder().url("$BASE/git/commit").post(body.toRequestBody(jsonMedia)).build()
            client.newCall(req).execute().use { resp ->
                val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull == true
                val out = obj["output"]?.jsonPrimitive?.contentOrNull.orEmpty()
                ok to out
            }
        } catch (e: Exception) {
            false to (e.message ?: "오류")
        }
    }

    suspend fun push(cwd: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.push(cwd)
        try {
            val body = buildJsonObject { put("cwd", JsonPrimitive(cwd)) }.toString()
            val req = Request.Builder().url("$BASE/git/push").post(body.toRequestBody(jsonMedia)).build()
            slowGitClient.newCall(req).execute().use { resp ->
                val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull == true
                val out = obj["output"]?.jsonPrimitive?.contentOrNull.orEmpty()
                ok to out
            }
        } catch (e: Exception) {
            false to (e.message ?: "오류")
        }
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
        runCatching {
            val url = if (cwd.isNotBlank()) {
                "$BASE/commands?kind=$kind&cwd=${java.net.URLEncoder.encode(cwd, "UTF-8")}"
            } else {
                "$BASE/commands?kind=$kind"
            }
            val req = Request.Builder().url(url).get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject["commands"]?.jsonArray.orEmpty().mapNotNull { el ->
                    val o = el.jsonObject
                    val command = o["command"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("/") } ?: return@mapNotNull null
                    CliCommand(command, o["description"]?.jsonPrimitive?.contentOrNull.orEmpty(), o["type"]?.jsonPrimitive?.contentOrNull == "skill")
                }
            }
        }.getOrDefault(emptyList())
    }

    suspend fun fetchProjectRules(cwd: String): String = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.fetchProjectRules(cwd)
        if (cwd.isBlank()) return@withContext ""
        runCatching {
            val encoded = java.net.URLEncoder.encode(cwd, "UTF-8")
            val req = Request.Builder().url("$BASE/project/rules?cwd=$encoded").get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching ""
                json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject["rules"]?.jsonPrimitive?.contentOrNull.orEmpty()
            }
        }.getOrDefault("")
    }

    /** 로컬 전역 지침(CLAUDE.md·GEMINI.md 중 최신) 읽기. 브리지 연결 실패 시 null */
    suspend fun fetchGlobalRules(): String? = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.fetchGlobalRules()
        runCatching {
            val req = Request.Builder().url("$BASE/global/rules").get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject["rules"]?.jsonPrimitive?.contentOrNull
            }
        }.getOrNull()
    }

    /** 전역 지침을 CLAUDE.md·GEMINI.md 양쪽에 동기화 저장 */
    suspend fun saveGlobalRules(rules: String): Boolean = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.saveGlobalRules(rules)
        runCatching {
            val body = buildJsonObject { put("rules", JsonPrimitive(rules)) }.toString()
            val req = Request.Builder().url("$BASE/global/rules").post(body.toRequestBody(jsonMedia)).build()
            client.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    /** 모든 AI가 공통으로 쓰는 로컬 스킬 (~/.claude/skills 원본 + ~/.gemini/config/skills 링크) */
    data class LocalSkill(val name: String, val description: String, val content: String)

    suspend fun fetchGlobalSkills(): List<LocalSkill>? = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.fetchGlobalSkills().map { LocalSkill(it.name, it.description, it.content) }
        runCatching {
            val req = Request.Builder().url("$BASE/global/skills").get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject["skills"]?.jsonArray.orEmpty().mapNotNull { el ->
                    val o = el.jsonObject
                    val name = o["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    LocalSkill(
                        name = name,
                        description = o["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        content = o["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    )
                }
            }
        }.getOrNull()
    }

    suspend fun fetchGlobalSkill(name: String): LocalSkill? = withContext(Dispatchers.IO) {
        val item = com.mbta.app.terminal.LocalWorkspaceOps.fetchGlobalSkill(name) ?: return@withContext null
        return@withContext LocalSkill(item.name, item.description, item.content)
        runCatching {
            val enc = java.net.URLEncoder.encode(name.removePrefix("/").trim(), "UTF-8")
            val req = Request.Builder().url("$BASE/global/skills?name=$enc").get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val o = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject["skill"]?.jsonObject ?: return@runCatching null
                val n = o["name"]?.jsonPrimitive?.contentOrNull ?: return@runCatching null
                LocalSkill(n, o["description"]?.jsonPrimitive?.contentOrNull.orEmpty(), o["content"]?.jsonPrimitive?.contentOrNull.orEmpty())
            }
        }.getOrNull()
    }

    suspend fun saveGlobalSkill(name: String, description: String, content: String): Boolean = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.saveGlobalSkill(name, description, content)
        runCatching {
            val body = buildJsonObject {
                put("name", JsonPrimitive(name.removePrefix("/").trim()))
                put("description", JsonPrimitive(description))
                put("content", JsonPrimitive(content))
            }.toString()
            val req = Request.Builder().url("$BASE/global/skills").post(body.toRequestBody(jsonMedia)).build()
            client.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    suspend fun deleteGlobalSkill(name: String): Boolean = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.deleteGlobalSkill(name)
        runCatching {
            val body = buildJsonObject { put("name", JsonPrimitive(name.removePrefix("/").trim())) }.toString()
            val req = Request.Builder().url("$BASE/global/skills/delete").post(body.toRequestBody(jsonMedia)).build()
            client.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    suspend fun fetchQuota(kind: String, force: Boolean = false): QuotaInfo = withContext(Dispatchers.IO) {
        val local = runCatching {
            com.mbta.app.terminal.LocalQuotaFetcher.fetchQuota(kind, force)
        }.getOrNull()
        if (local?.pct != null) {
            return@withContext QuotaInfo(local.pct, local.label, local.fiveHourResetMs, local.weekResetMs)
        }
        runCatching {
            val f = if (force) "1" else "0"
            val req = Request.Builder().url("$BASE/quota?kind=$kind&force=$f").get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching QuotaInfo(null, "")
                val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val pct = obj["quotaPercent"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                val lbl = obj["quotaLabel"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val r5 = obj["fiveHourResetsAt"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
                val r7 = obj["weekResetsAt"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
                QuotaInfo(pct, lbl, r5, r7)
            }
        }.getOrDefault(QuotaInfo(null, ""))
    }

    /** 위키 쓰려면 필요한 브리지 버전 */
    const val WIKI_BRIDGE_VERSION = 37

    private fun wikiGet(path: String): Pair<Int, kotlinx.serialization.json.JsonObject?> {
        val req = Request.Builder().url("$BASE$path").get().build()
        client.newCall(req).execute().use { resp ->
            val obj = runCatching { json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject }.getOrNull()
            return resp.code to obj
        }
    }

    private fun enc(text: String) = java.net.URLEncoder.encode(text, "UTF-8")

    /** 페이지 목록. 브리지 연결 실패면 null */
    suspend fun wikiPages(): List<WikiPageInfo>? = withContext(Dispatchers.IO) {
        runCatching {
            val (code, obj) = wikiGet("/wiki/pages")
            if (code != 200 || obj == null) return@runCatching null
            obj["pages"]?.jsonArray.orEmpty().map { el ->
                val o = el.jsonObject
                WikiPageInfo(
                    o["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    o["current"]?.jsonPrimitive?.intOrNull ?: 0,
                    o["ended"]?.jsonPrimitive?.intOrNull ?: 0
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
                    o["ended"]?.jsonPrimitive?.booleanOrNull == true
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
            val req = Request.Builder().url("$BASE/wiki/record").post(body.toRequestBody(jsonMedia)).build()
            client.newCall(req).execute().use { resp ->
                val obj = runCatching { json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject }.getOrNull()
                val ok = obj?.get("ok")?.jsonPrimitive?.booleanOrNull == true
                val msg = obj?.get(if (ok) "message" else "error")?.jsonPrimitive?.contentOrNull
                ok to (msg ?: "브리지 v$WIKI_BRIDGE_VERSION 이상이 필요합니다 (HTTP ${resp.code})")
            }
        } catch (e: Exception) {
            false to "브리지에 연결하지 못했습니다"
        }
    }

    /** 문서(PDF/PPTX/DOCX/MD/TXT)를 브리지로 보내 자동 파싱·Claude 추출·위키/RAG 저장·FTS5 재색인 수행 */
    suspend fun wikiIngest(filename: String, bytes: ByteArray, useClaude: Boolean = true): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        try {
            val b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
            val body = buildJsonObject {
                put("filename", JsonPrimitive(filename))
                put("data_base64", JsonPrimitive(b64))
                put("use_claude", JsonPrimitive(useClaude))
            }.toString()
            val ingestClient = client.newBuilder()
                .readTimeout(180, java.util.concurrent.TimeUnit.SECONDS)
                .writeTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            val req = Request.Builder().url("$BASE/wiki/ingest").post(body.toRequestBody(jsonMedia)).build()
            ingestClient.newCall(req).execute().use { resp ->
                val obj = runCatching { json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject }.getOrNull()
                val ok = obj?.get("ok")?.jsonPrimitive?.booleanOrNull == true
                val msg = obj?.get(if (ok) "message" else "error")?.jsonPrimitive?.contentOrNull
                ok to (msg ?: "브리지 재시작이 필요합니다 (HTTP ${resp.code})")
            }
        } catch (e: Exception) {
            false to "문서 저장 실패: ${e.message ?: "브리지 연결 오류"}"
        }
    }

    /** 오케 v2 MechanicalGate용: 지정 기준(baseRef) 대비 변경·신규 파일 경로 목록 조회 */
    suspend fun fetchGitDiffNames(cwd: String, baseRef: String = "HEAD"): Result<List<String>> = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.fetchGitDiffNames(cwd, baseRef)
        runCatching {
            val body = buildJsonObject {
                put("cwd", JsonPrimitive(cwd))
                put("base", JsonPrimitive(baseRef))
            }.toString()
            val req = Request.Builder().url("$BASE/git/diff-names").post(body.toRequestBody(jsonMedia)).build()
            client.newCall(req).execute().use { resp ->
                val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                if (obj["ok"]?.jsonPrimitive?.booleanOrNull != true) {
                    error(obj["error"]?.jsonPrimitive?.contentOrNull ?: "git diff-names 실패 (HTTP ${resp.code})")
                }
                obj["files"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()
            }
        }
    }

    /** 브리지를 통해 작업 폴더의 `.mbta/plans/<planId>.md` 플랜 파일을 생성/덮어씀 */
    suspend fun writePlanFile(workDir: String, planId: String, content: String): String? = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.writePlanFile(workDir, planId, content)
        runCatching {
            val body = buildJsonObject {
                put("workDir", JsonPrimitive(workDir))
                put("planId", JsonPrimitive(planId))
                put("content", JsonPrimitive(content))
            }.toString()
            val req = Request.Builder().url("$BASE/plan/write").post(body.toRequestBody(jsonMedia)).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val obj = runCatching { json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject }.getOrNull()
                if (obj?.get("ok")?.jsonPrimitive?.booleanOrNull == true) {
                    obj["path"]?.jsonPrimitive?.contentOrNull
                } else null
            }
        }.getOrNull()
    }

    /** 브리지를 통해 기존 플랜 파일 하단에 구현·평가 섹션을 누적 기록 */
    suspend fun appendPlanFile(workDir: String, planId: String, heading: String, bodyText: String): Boolean = withContext(Dispatchers.IO) {
        return@withContext com.mbta.app.terminal.LocalWorkspaceOps.appendPlanFile(workDir, planId, heading, bodyText)
        runCatching {
            val body = buildJsonObject {
                put("workDir", JsonPrimitive(workDir))
                put("planId", JsonPrimitive(planId))
                put("heading", JsonPrimitive(heading))
                put("body", JsonPrimitive(bodyText))
            }.toString()
            val req = Request.Builder().url("$BASE/plan/append").post(body.toRequestBody(jsonMedia)).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching false
                val obj = runCatching { json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject }.getOrNull()
                obj?.get("ok")?.jsonPrimitive?.booleanOrNull == true
            }
        }.getOrDefault(false)
    }
}
