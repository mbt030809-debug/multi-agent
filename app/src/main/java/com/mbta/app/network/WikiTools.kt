package com.mbta.app.network

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * API 연결(Claude·OpenAI·Gemini)용 wiki-connect 도구. 모델이 필요할 때만 wiki_search / wiki_read 를 부르고,
 * 앱이 브릿지에서 읽어 결과를 돌려준다. (Claude Code 는 브릿지의 MCP 서버를 쓰므로 여기 해당 없음)
 */
object WikiTools {
    const val MAX_ROUNDS = 3
    const val SEARCH = "wiki_search"
    const val READ = "wiki_read"
    const val WRITE = "wiki_write"
    private const val MIN_BRIDGE_VERSION = 14
    private const val CACHE_MS = 30_000L
    private const val SEARCH_DESC = "작업 위키(이 사용자의 과거 작업 기록·결정·파일 이력)에서 검색한다. 과거 작업 맥락이 필요할 때만 쓴다. 결과는 [id] 제목과 요약."
    private const val WRITE_DESC = "작업 위키에 노트를 쓴다. 배운 것·결정을 남길 때만 쓰고, 다른 노트와 이어질 때는 본문에 [[노트 제목]] 으로 링크한다. 같은 프로젝트에 같은 제목이 있으면 덮어쓰고 이전 내용은 이력에 남는다."
    private const val READ_DESC = "wiki_search 결과의 id 로 노트 전문(요약·링크·백링크·관련 노트)을 읽는다."

    data class Call(val id: String, val name: String, val args: JsonObject)

    /** 시험에서 바꿔 끼움 */
    var executor: suspend (Call) -> String = { call -> execute(call) }
    private var cachedAt = 0L
    private var cachedOk = false

    /** 브릿지가 위키 API(v14~)를 가졌는지. 30초 캐시 */
    var available: suspend () -> Boolean = { bridgeHasWiki() }

    private suspend fun bridgeHasWiki(): Boolean {
        val now = System.currentTimeMillis()
        if (now - cachedAt < CACHE_MS) return cachedOk
        cachedOk = (GitBridgeClient.fetchBridgeVersion() ?: 0) >= MIN_BRIDGE_VERSION
        cachedAt = System.currentTimeMillis()
        return cachedOk
    }

    private fun schema(upper: Boolean): List<Triple<String, String, JsonObject>> {
        fun t(s: String) = JsonPrimitive(if (upper) s.uppercase() else s)
        fun str(desc: String) = buildJsonObject { put("type", t("string")); put("description", JsonPrimitive(desc)) }
        return listOf(
            Triple(SEARCH, SEARCH_DESC, buildJsonObject {
                put("type", t("object"))
                put("properties", buildJsonObject { put("query", str("검색어")); put("project", str("프로젝트 폴더로 좁힐 때만")) })
                put("required", buildJsonArray { add(JsonPrimitive("query")) })
            }),
            Triple(READ, READ_DESC, buildJsonObject {
                put("type", t("object"))
                put("properties", buildJsonObject { put("id", str("노트 id")) })
                put("required", buildJsonArray { add(JsonPrimitive("id")) })
            }),
            Triple(WRITE, WRITE_DESC, buildJsonObject {
                put("type", t("object"))
                put("properties", buildJsonObject {
                    put("title", str("노트 제목")); put("body", str("본문(마크다운, [[링크]] 가능)"))
                    put("project", str("프로젝트(폴더) 이름, 모르면 비움")); put("tags", str("태그, 쉼표로 구분(선택)"))
                })
                put("required", buildJsonArray { add(JsonPrimitive("title")); add(JsonPrimitive("body")) })
            })
        )
    }

    fun claudeTools(): JsonArray = buildJsonArray {
        schema(false).forEach { (n, d, s) -> add(buildJsonObject { put("name", JsonPrimitive(n)); put("description", JsonPrimitive(d)); put("input_schema", s) }) }
    }

    fun openAiTools(): JsonArray = buildJsonArray {
        schema(false).forEach { (n, d, s) ->
            add(buildJsonObject {
                put("type", JsonPrimitive("function"))
                put("function", buildJsonObject { put("name", JsonPrimitive(n)); put("description", JsonPrimitive(d)); put("parameters", s) })
            })
        }
    }

    fun geminiTools(): JsonArray = buildJsonArray {
        add(buildJsonObject {
            put("functionDeclarations", buildJsonArray {
                schema(true).forEach { (n, d, s) -> add(buildJsonObject { put("name", JsonPrimitive(n)); put("description", JsonPrimitive(d)); put("parameters", s) }) }
            })
        })
    }

    // ---- Claude: content 의 tool_use 블록 → 다음 user 메시지의 tool_result ----
    fun claudeCalls(content: JsonArray?): List<Call> = content.orEmpty().mapNotNull { el ->
        val o = el.jsonObject
        if (o["type"]?.jsonPrimitive?.contentOrNull != "tool_use") return@mapNotNull null
        Call(o["id"]?.jsonPrimitive?.contentOrNull.orEmpty(), o["name"]?.jsonPrimitive?.contentOrNull.orEmpty(), (o["input"] as? JsonObject) ?: JsonObject(emptyMap()))
    }

    suspend fun claudeResults(calls: List<Call>): JsonObject {
        val blocks = calls.map { c ->
            buildJsonObject {
                put("type", JsonPrimitive("tool_result"))
                put("tool_use_id", JsonPrimitive(c.id))
                put("content", JsonPrimitive(executor(c)))
            }
        }
        return buildJsonObject { put("role", JsonPrimitive("user")); put("content", JsonArray(blocks)) }
    }

    // ---- OpenAI: message.tool_calls(arguments 는 JSON 문자열) → role=tool 메시지들 ----
    fun openAiCalls(message: JsonObject?): List<Call> = (message?.get("tool_calls") as? JsonArray).orEmpty().mapNotNull { el ->
        val o = el.jsonObject
        val fn = o["function"]?.jsonObject ?: return@mapNotNull null
        val args = runCatching { Json.parseToJsonElement(fn["arguments"]?.jsonPrimitive?.contentOrNull.orEmpty()).jsonObject }.getOrDefault(JsonObject(emptyMap()))
        Call(o["id"]?.jsonPrimitive?.contentOrNull.orEmpty(), fn["name"]?.jsonPrimitive?.contentOrNull.orEmpty(), args)
    }

    suspend fun openAiResults(calls: List<Call>): List<JsonObject> = calls.map { c ->
        buildJsonObject {
            put("role", JsonPrimitive("tool"))
            put("tool_call_id", JsonPrimitive(c.id))
            put("content", JsonPrimitive(executor(c)))
        }
    }

    // ---- Gemini: parts 의 functionCall → 다음 user 메시지의 functionResponse ----
    fun geminiCalls(parts: JsonArray?): List<Call> = parts.orEmpty().mapNotNull { el ->
        val fc = el.jsonObject["functionCall"]?.jsonObject ?: return@mapNotNull null
        val name = fc["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        Call(name, name, (fc["args"] as? JsonObject) ?: JsonObject(emptyMap()))
    }

    suspend fun geminiResults(calls: List<Call>): JsonObject {
        val parts = calls.map { c ->
            buildJsonObject {
                put("functionResponse", buildJsonObject {
                    put("name", JsonPrimitive(c.name))
                    put("response", buildJsonObject { put("result", JsonPrimitive(executor(c))) })
                })
            }
        }
        return buildJsonObject { put("role", JsonPrimitive("user")); put("parts", JsonArray(parts)) }
    }

    // ---- 실행 ----
    private suspend fun execute(call: Call): String = try {
        when (call.name) {
            SEARCH -> {
                val q = call.args["query"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                if (q.isEmpty()) "검색어가 비어 있습니다."
                else formatItems(GitBridgeClient.searchKnowledge(q, 5, call.args["project"]?.jsonPrimitive?.contentOrNull.orEmpty()))
            }
            READ -> formatNote(GitBridgeClient.fetchWikiNote(call.args["id"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()))
            WRITE -> {
                fun arg(k: String) = call.args[k]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                if (arg("title").isEmpty() || arg("body").isEmpty()) "제목과 본문이 필요합니다."
                else "저장했습니다. id: " + GitBridgeClient.writeWikiNote(arg("title"), arg("body"), arg("project"), arg("tags"))
            }
            else -> "알 수 없는 도구: ${call.name}"
        }
    } catch (e: Exception) {
        "위키 조회 실패: ${e.message}"
    }

    fun formatItems(items: List<GitBridgeClient.KnowledgeItem>): String =
        if (items.isEmpty()) "일치하는 기록이 없습니다."
        else items.joinToString("\n\n") { "[${it.sessionId}] ${it.title}\n${it.summary.take(400)}" }

    fun formatNote(n: GitBridgeClient.WikiNote?): String {
        if (n == null) return "노트를 찾을 수 없습니다."
        return buildString {
            append("# ").append(n.title).append('\n').append(n.summary)
            if (n.tags.isNotBlank()) append("\n태그: ").append(n.tags)
            if (n.files.isNotBlank()) append("\n파일: ").append(n.files)
            if (n.links.isNotEmpty()) append("\n링크: ").append(n.links.joinToString(", ") { "[${it.id}] ${it.title}" })
            if (n.backlinks.isNotEmpty()) append("\n백링크: ").append(n.backlinks.joinToString(", ") { "[${it.id}] ${it.title}" })
            if (n.related.isNotEmpty()) append("\n관련 노트: ").append(n.related.take(5).joinToString(", ") { "[${it.id}] ${it.title}" })
        }
    }
}
