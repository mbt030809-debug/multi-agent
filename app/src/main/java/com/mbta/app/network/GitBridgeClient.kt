package com.mbta.app.network

import com.mbta.app.model.ExternalSessionItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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

object GitBridgeClient {
    const val BASE_URL = com.mbta.app.model.LOCAL_BRIDGE_BASE
    private const val BASE = BASE_URL
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    const val MIN_BRIDGE_VERSION = 11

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
        try {
            val body = buildJsonObject {
                put("baseCwd", JsonPrimitive(baseCwd))
                put("worktreePath", JsonPrimitive(worktreePath))
                put("branch", JsonPrimitive(branch))
                put("removeAfter", JsonPrimitive(removeAfter))
            }.toString()
            val req = Request.Builder().url("$BASE/git/worktree/merge").post(body.toRequestBody(jsonMedia)).build()
            client.newCall(req).execute().use { resp ->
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
        try {
            val body = buildJsonObject { put("cwd", JsonPrimitive(cwd)) }.toString()
            val req = Request.Builder().url("$BASE/git/push").post(body.toRequestBody(jsonMedia)).build()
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

    data class QuotaInfo(
        val pct: Int?,
        val label: String,
        val fiveHourResetMs: Long = 0L,
        val weekResetMs: Long = 0L
    )

    /** CLI 의 슬래시 명령·스킬 (브릿지가 agy 의 /help·/skills, Claude Code 의 스킬·명령 파일에서 읽음) */
    data class CliCommand(val command: String, val description: String, val isSkill: Boolean)

    suspend fun fetchCommands(kind: String, cwd: String = ""): List<CliCommand> = withContext(Dispatchers.IO) {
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

    data class KnowledgeItem(
        val sessionId: String,
        val project: String,
        val title: String,
        val summary: String,
        val tags: String,
        val files: String
    )

    suspend fun searchKnowledge(query: String, limit: Int = 6, project: String = ""): List<KnowledgeItem> = withContext(Dispatchers.IO) {
        runCatching {
            val encoded = java.net.URLEncoder.encode(query, "UTF-8")
            val req = Request.Builder().url("$BASE/knowledge/search?q=$encoded&limit=$limit&project=${java.net.URLEncoder.encode(project, "UTF-8")}").get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject["results"]?.jsonArray.orEmpty().map { el ->
                    val o = el.jsonObject
                    KnowledgeItem(
                        sessionId = o["session_id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        project = o["project"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        title = o["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        summary = o["summary"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        tags = o["tags"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        files = o["files"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    data class WikiRef(val id: String, val title: String, val rel: String, val exists: Boolean)
    data class WikiRelated(val id: String, val title: String, val score: Double, val reasons: List<String>)
    data class WikiNote(
        val id: String,
        val project: String,
        val title: String,
        val summary: String,
        val tags: String,
        val files: String,
        val commit: String,
        val updatedAt: Long,
        val revisions: List<Pair<Long, String>>,
        val links: List<WikiRef>,
        val backlinks: List<WikiRef>,
        val related: List<WikiRelated>
    )
    data class WikiTags(val tags: List<Pair<String, Int>>, val projects: List<Pair<String, Int>>, val noteCount: Int = 0, val index: List<Pair<String, Int>> = emptyList())

    suspend fun fetchWikiNote(id: String): WikiNote? = withContext(Dispatchers.IO) {
        runCatching {
            val encoded = java.net.URLEncoder.encode(id, "UTF-8")
            val req = Request.Builder().url("$BASE/knowledge/note?id=$encoded").get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val o = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                fun str(k: String) = o[k]?.jsonPrimitive?.contentOrNull.orEmpty()
                fun refs(k: String) = o[k]?.jsonArray.orEmpty().map { r ->
                    val x = r.jsonObject
                    WikiRef(
                        id = x["id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        title = x["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        rel = x["rel"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        exists = x["exists"]?.jsonPrimitive?.booleanOrNull ?: false
                    )
                }
                WikiNote(
                    id = str("id"), project = str("project"), title = str("title"), summary = str("summary"),
                    tags = str("tags"), files = str("files"), commit = str("commit"),
                    updatedAt = o["updated_at"]?.jsonPrimitive?.longOrNull ?: 0L,
                    revisions = o["revisions"]?.jsonArray.orEmpty().map {
                        val x = it.jsonObject
                        (x["ts"]?.jsonPrimitive?.longOrNull ?: 0L) to x["summary"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    },
                    links = refs("links"),
                    backlinks = refs("backlinks"),
                    related = o["related"]?.jsonArray.orEmpty().map {
                        val x = it.jsonObject
                        WikiRelated(
                            id = x["id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                            title = x["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                            score = x["score"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                            reasons = x["reasons"]?.jsonArray.orEmpty().map { r -> r.jsonPrimitive.contentOrNull.orEmpty() }
                        )
                    }
                )
            }
        }.getOrNull()
    }

    /** 질문과 맞는 위키 노트를 AI 요청 앞에 붙일 글로 받음. 브릿지가 없거나 느리면(2.5초) 빈 글이라 전송을 막지 않음 */
    suspend fun fetchWikiContext(query: String, project: String, excludeSessionId: String, explicit: Boolean = false): String =
        kotlinx.coroutines.withTimeoutOrNull(2500) {
            withContext(Dispatchers.IO) {
                runCatching {
                    fun enc(v: String) = java.net.URLEncoder.encode(v, "UTF-8")
                    val req = Request.Builder().url("$BASE/knowledge/context?q=${enc(query.take(300))}&project=${enc(project)}&exclude=${enc(excludeSessionId)}${if (explicit) "&explicit=1" else ""}").get().build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@runCatching ""
                        json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject["context"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    }
                }.getOrDefault("")
            }
        }.orEmpty()

    suspend fun fetchWikiTags(): WikiTags = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url("$BASE/knowledge/tags").get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching WikiTags(emptyList(), emptyList())
                val o = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                fun pairs(k: String, name: String) = o[k]?.jsonArray.orEmpty().map {
                    val x = it.jsonObject
                    x[name]?.jsonPrimitive?.contentOrNull.orEmpty() to (x["count"]?.jsonPrimitive?.intOrNull ?: 0)
                }
                val stats = o["stats"]?.jsonObject
                WikiTags(
                    pairs("tags", "tag"), pairs("projects", "project"),
                    noteCount = stats?.get("notes")?.jsonPrimitive?.intOrNull ?: 0,
                    index = stats?.get("index")?.jsonObject.orEmpty().map { (k, v) -> k to (v.jsonPrimitive.intOrNull ?: 0) }
                )
            }
        }.getOrDefault(WikiTags(emptyList(), emptyList()))
    }

    /** 저장된 노트 전부를 마크다운 파일로 다시 씀. 성공하면 "N개 → 경로", 실패하면 null */
    suspend fun exportWiki(): String? = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url("$BASE/knowledge/export").post("{}".toRequestBody(jsonMedia)).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val o = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                "${o["count"]?.jsonPrimitive?.intOrNull ?: 0}개 → ${o["path"]?.jsonPrimitive?.contentOrNull.orEmpty()}"
            }
        }.getOrNull()
    }

    /** 그래프 뷰용 노드·링크 JSON 글. center 가 있으면 그 노트의 이웃 그래프. 실패하면 빈 글 */
    suspend fun fetchWikiGraph(limit: Int = 40, center: String = ""): String = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url("$BASE/knowledge/graph?limit=$limit&center=${java.net.URLEncoder.encode(center, "UTF-8")}").get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching ""
                resp.body?.string().orEmpty().takeIf { runCatching { json.parseToJsonElement(it).jsonObject["nodes"] }.getOrNull() != null }.orEmpty()
            }
        }.getOrDefault("")
    }
    /** AI 가 위키에 노트를 씀 (브릿지 v24~). 저장한 노트의 id 를 돌려주고, 실패하면 예외 */
    suspend fun writeWikiNote(title: String, body: String, project: String, tags: String): String = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("title", JsonPrimitive(title)); put("body", JsonPrimitive(body))
            put("project", JsonPrimitive(project)); put("tags", JsonPrimitive(tags))
        }.toString()
        val req = Request.Builder().url("$BASE/knowledge/write").post(payload.toRequestBody(jsonMedia)).build()
        client.newCall(req).execute().use { resp ->
            val o = runCatching { json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject }.getOrNull()
            if (!resp.isSuccessful) error(o?.get("error")?.jsonPrimitive?.contentOrNull ?: "브릿지를 v24 이상으로 다시 시작해야 합니다")
            o?.get("id")?.jsonPrimitive?.contentOrNull.orEmpty()
        }
    }

    suspend fun refineKnowledge(
        model: String,
        apiKey: String = "",
        endpointUrl: String = "",
        kind: String = "",
        limit: Int = 5
    ): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val body = buildJsonObject {
                put("limit", JsonPrimitive(limit))
                if (model.isNotBlank()) put("model", JsonPrimitive(model))
                if (apiKey.isNotBlank()) put("api_key", JsonPrimitive(apiKey))
                if (endpointUrl.isNotBlank()) put("endpoint_url", JsonPrimitive(endpointUrl))
                if (kind.isNotBlank()) put("kind", JsonPrimitive(kind))
            }.toString()
            val req = Request.Builder().url("$BASE/knowledge/refine").post(body.toRequestBody(jsonMedia)).build()
            client.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    suspend fun fetchProjectRules(cwd: String): String = withContext(Dispatchers.IO) {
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
        runCatching {
            val body = buildJsonObject { put("rules", JsonPrimitive(rules)) }.toString()
            val req = Request.Builder().url("$BASE/global/rules").post(body.toRequestBody(jsonMedia)).build()
            client.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    /** 카파시 LLM Wiki 상태(문서 수·마지막 정리 시각·실행 여부·정리 모델·목차·로그) */
    data class LlmWikiStatus(
        val docCount: Int,
        val lastRun: String,
        val running: Boolean,
        val model: String = "claude-haiku",
        val indexMd: String,
        val logMd: String,
        val dailyLog: String
    )

    suspend fun fetchLlmWikiStatus(): LlmWikiStatus? = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url("$BASE/llm-wiki/status").get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val o = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                LlmWikiStatus(
                    docCount = o["doc_count"]?.jsonPrimitive?.intOrNull ?: 0,
                    lastRun = o["last_run"]?.jsonPrimitive?.contentOrNull ?: "기록 없음",
                    running = o["running"]?.jsonPrimitive?.booleanOrNull ?: false,
                    model = o["model"]?.jsonPrimitive?.contentOrNull ?: "claude-haiku",
                    indexMd = o["index_md"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    logMd = o["log_md"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    dailyLog = o["daily_log"]?.jsonPrimitive?.contentOrNull.orEmpty()
                )
            }
        }.getOrNull()
    }

    /** 카파시 LLM Wiki 정리 모델 저장 (claude-haiku | gemini-hydrogen | chatgpt-default) */
    suspend fun saveLlmWikiConfig(
        model: String,
        openaiApiKey: String = "",
        openaiEndpoint: String = "",
        openaiModel: String = ""
    ): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val body = buildJsonObject {
                put("model", JsonPrimitive(model))
                if (openaiApiKey.isNotBlank()) put("openai_api_key", JsonPrimitive(openaiApiKey))
                if (openaiEndpoint.isNotBlank()) put("openai_endpoint", JsonPrimitive(openaiEndpoint))
                if (openaiModel.isNotBlank()) put("openai_model", JsonPrimitive(openaiModel))
            }.toString()
            val req = Request.Builder().url("$BASE/llm-wiki/config").post(body.toRequestBody(jsonMedia)).build()
            client.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    /** 카파시 LLM Wiki 수동 정리(llm-wiki-daily.sh --force) 즉시 1회 트리거 */
    suspend fun runLlmWikiNow(force: Boolean = true): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val body = buildJsonObject { put("force", JsonPrimitive(force)) }.toString()
            val req = Request.Builder().url("$BASE/llm-wiki/run").post(body.toRequestBody(jsonMedia)).build()
            client.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    /** 카파시 LLM Wiki 문서 관계도 JSON ({nodes, links}) */
    suspend fun fetchLlmWikiGraph(): String = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url("$BASE/llm-wiki/graph").get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching ""
                resp.body?.string().orEmpty()
            }
        }.getOrDefault("")
    }

    /** 카파시 LLM Wiki 단일 문서 열람 (title to content) */
    suspend fun fetchLlmWikiDoc(relPath: String): Pair<String, String>? = withContext(Dispatchers.IO) {
        runCatching {
            val enc = java.net.URLEncoder.encode(relPath, "UTF-8")
            val req = Request.Builder().url("$BASE/llm-wiki/doc?path=$enc").get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val o = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val title = o["title"]?.jsonPrimitive?.contentOrNull ?: relPath
                val content = o["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
                title to content
            }
        }.getOrNull()
    }

    /** 모든 AI가 공통으로 쓰는 로컬 스킬 (~/.claude/skills 원본 + ~/.gemini/config/skills 링크) */
    data class LocalSkill(val name: String, val description: String, val content: String)

    suspend fun fetchGlobalSkills(): List<LocalSkill>? = withContext(Dispatchers.IO) {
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
        runCatching {
            val body = buildJsonObject { put("name", JsonPrimitive(name.removePrefix("/").trim())) }.toString()
            val req = Request.Builder().url("$BASE/global/skills/delete").post(body.toRequestBody(jsonMedia)).build()
            client.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    suspend fun fetchQuota(kind: String, force: Boolean = false): QuotaInfo = withContext(Dispatchers.IO) {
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
}
