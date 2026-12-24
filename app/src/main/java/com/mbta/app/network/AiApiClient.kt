package com.mbta.app.network

import com.mbta.app.model.usesHiddenWebBridge
import com.mbta.app.model.claudeSupportsThinking
import com.mbta.app.model.AiConnection
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.MessageRole
import com.mbta.app.model.bridgeKind
import com.mbta.app.model.defaultEndpointFor
import com.mbta.app.model.defaultModelFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

data class AiReply(
    val text: String,
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val quotaPercent: Int? = null,
    val quotaLabel: String = "",
    val error: String? = null,
    /** 브리지가 알려준 실제 사용 모델 (선택 모델과 다른지 비교용) */
    val servedModel: String = "",
    /** 브리지가 알려준 CLI 대화 ID (새로고침·재개용) */
    val cliSessionId: String = "",
    /** 앱이 다시 시작되기 전에 끝난 답을 기록에서 가져옴 */
    val recovered: Boolean = false
)

object AiApiClient {
    /** WorkspaceClient와 공통 OkHttp ConnectionPool/Dispatcher를 공유해 로컬 브리지 HTTP/1.1 Keep-Alive 연결을 재사용 */
    private val client = WorkspaceClient.client.newBuilder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(300, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private fun stripAtt(text: String): String = com.mbta.app.model.stripAttMarker(text)

    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    /** 로컬 브릿지 작업 최대 대기 시간 (초과 시 작업을 취소하고 오류로 종료) */
    private const val TRUNCATED_NOTE = "\n\n(⚠️ 최대 길이에 도달해 응답이 잘렸습니다)"
    private val GEMINI_BLOCKED_FINISH = setOf("SAFETY", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII", "RECITATION", "IMAGE_SAFETY")

    /** OkHttp 호출을 코루틴 취소와 연동한다. 코루틴이 취소되면 call.cancel() 로 HTTP 요청을 끊는다. */
    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWith(Result.failure(e))
            }

            override fun onResponse(call: Call, response: Response) {
                cont.resume(response) { response.close() }
            }
        })
    }

    /** Claude thinking budget (effort → budget_tokens). 알 수 없는 값이면 null (기존 동작). */
    private fun claudeThinkingBudget(model: String, effort: String): Int? = if (!claudeSupportsThinking(model)) null else when (effort.trim().lowercase()) {
        "low" -> 2048
        "medium" -> 8192
        "high" -> 16384
        "extra", "xhigh" -> 24576
        "max" -> 32000
        else -> null
    }

    /** Gemini thinkingBudget. thinking 미지원 모델(2.0 등)이면 null. */
    private fun geminiThinkingBudget(model: String, effort: String): Int? {
        val lower = model.lowercase()
        val supported = lower.contains("2.5") || lower.contains("gemini-3") || lower.contains("gemini-4")
        if (!supported) return null
        return when (effort.trim().lowercase()) {
            "low" -> 1024
            "medium" -> 8192
            "high" -> 16384
            "extra", "xhigh" -> 24576
            "max" -> 32768
            else -> null
        }
    }

    /** OpenAI reasoning_effort. o 시리즈(o1, o3 …) 또는 gpt-5 계열만 지원. */
    private fun openAiReasoningEffort(model: String, effort: String): String? {
        if (!Regex("^(o\\d|gpt-5)").containsMatchIn(model.lowercase())) return null
        return when (effort.trim().lowercase()) {
            "low" -> "low"
            "medium" -> "medium"
            "high", "extra", "xhigh", "max" -> "high"
            else -> null
        }
    }

    /** 웹 연결의 모델 목록을 웹 화면에서 읽는 곳 (MainActivity 가 웹 창과 연결) */
    var webModelSource: (suspend (AiConnection, String, (List<String>) -> Unit) -> List<String>)? = null

    /** Claude 웹의 effort 항목을 웹 화면에서 읽는 곳 (MainActivity 가 웹 창과 연결) */
    var webEffortSource: (suspend (AiConnection, String, (List<String>) -> Unit) -> List<String>)? = null

    /** 그 웹 창이 답변 중이라 목록을 새로 읽을 수 없는지 (MainActivity 가 웹 창과 연결) */
    var webAnswering: ((String) -> Boolean)? = null

    /** 먼저 보여준 목록 아래에 붙이는 갱신 상태. 알릴 것이 없으면 null */
    fun webListStatus(loading: Boolean, stale: Boolean): String? = when {
        loading -> "웹에서 갱신 중…"
        stale -> "갱신 못 함 — 전에 읽은 목록"
        else -> null
    }

    /** 선택창에 목록 대신 보여줄 안내 */
    fun webListNotice(webKey: String, loading: Boolean, failed: String): String = when {
        loading -> "웹 새로고침 중… (느리면 30초쯤)"
        webAnswering?.invoke(webKey) == true -> "답변 중에는 새로고침할 수 없음"
        else -> "$failed (다시 열면 재시도)"
    }

    /** onEarly: 새로고침이 끝나기 전에 먼저 보여줄 목록 (메인 스레드에서 호출) */
    suspend fun fetchWebEfforts(
        connection: AiConnection,
        webKey: String,
        onEarly: (List<String>) -> Unit = {}
    ): List<String> = withContext(Dispatchers.IO) {
        webEffortSource?.invoke(connection, webKey, onEarly).orEmpty()
    }

    /** webKey: 읽을 웹 창. 세션이 없으면(설정 창) 연결의 창을 씀 */
    suspend fun fetchAvailableModels(
        connection: AiConnection,
        webKey: String = connection.id,
        forceRefresh: Boolean = false,
        onEarly: (List<String>) -> Unit = {}
    ): List<String> = withContext(Dispatchers.IO) {
        if (connection.usesHiddenWebBridge()) {
            return@withContext webModelSource?.invoke(connection, webKey, onEarly).orEmpty()
        }
        val fallback = com.mbta.app.model.availableModelsFor(connection)
        try {
            when (connection.kind) {
                ConnectionKind.REMOTE_CONTROL -> {
                    val kind = connection.bridgeKind()
                    if (!com.mbta.app.terminal.DirectCliClient.isReady()) return@withContext fallback
                    com.mbta.app.terminal.DirectCliClient.fetchModels(kind).ifEmpty { fallback }
                }
                ConnectionKind.OPENAI_API -> {
                    if (connection.apiKey.isBlank()) return@withContext fallback
                    val req = Request.Builder()
                        .url("https://api.openai.com/v1/models")
                        .addHeader("Authorization", "Bearer ${connection.apiKey.trim()}")
                        .get()
                        .build()
                    client.newCall(req).await().use { resp ->
                        if (!resp.isSuccessful) return@withContext fallback
                        val arr = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject["data"]?.jsonArray
                        val list = arr?.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.contentOrNull }
                            ?.filter { it.matches(Regex("^(gpt-|o1|o3|o4|chatgpt-).*")) }
                            ?.sortedDescending()
                            ?.take(20)
                            .orEmpty()
                        list.ifEmpty { fallback }
                    }
                }
                ConnectionKind.CLAUDE_API -> {
                    if (connection.apiKey.isBlank()) return@withContext fallback
                    val req = Request.Builder()
                        .url("https://api.anthropic.com/v1/models")
                        .addHeader("x-api-key", connection.apiKey.trim())
                        .addHeader("anthropic-version", "2023-06-01")
                        .get()
                        .build()
                    client.newCall(req).await().use { resp ->
                        if (!resp.isSuccessful) return@withContext fallback
                        val arr = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject["data"]?.jsonArray
                        val list = arr?.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.contentOrNull }
                            ?.take(20)
                            .orEmpty()
                        list.ifEmpty { fallback }
                    }
                }
                ConnectionKind.GEMINI_API -> {
                    if (connection.apiKey.isBlank()) return@withContext fallback
                    val req = Request.Builder()
                        .url("https://generativelanguage.googleapis.com/v1beta/models?key=${connection.apiKey.trim()}")
                        .get()
                        .build()
                    client.newCall(req).await().use { resp ->
                        if (!resp.isSuccessful) return@withContext fallback
                        val arr = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject["models"]?.jsonArray
                        val list = arr?.mapNotNull { el ->
                            val obj = el.jsonObject
                            val methods = obj["supportedGenerationMethods"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
                            if ("generateContent" in methods) {
                                obj["name"]?.jsonPrimitive?.contentOrNull?.removePrefix("models/")
                            } else null
                        }?.take(20).orEmpty()
                        list.ifEmpty { fallback }
                    }
                }
                else -> fallback
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            fallback
        }
    }

    suspend fun send(
        connection: AiConnection,
        history: List<ChatMessage>,
        userMessage: String,
        sessionId: String = "",
        cwd: String = "",
        cliSessionId: String = "",
        effort: String = "",
        skipPermissions: Boolean = false,
        systemPrompt: String = "",
        requestId: String = "",
        reattach: Boolean = false,
        noShip: Boolean = false,
        newConversation: Boolean = false,
        noShipTextRule: Boolean = true,
        disableAskAndWiki: Boolean = false
    ): AiReply = withContext(Dispatchers.IO) {
        if (connection.kind != ConnectionKind.TERMUX_CLI &&
            connection.kind != ConnectionKind.REMOTE_CONTROL &&
            connection.apiKey.isBlank()
        ) {
            return@withContext AiReply(
                text = "",
                error = "${connection.name}의 API 키가 설정되지 않았습니다. 설정에서 API 키를 입력해주세요."
            )
        }

        try {
            when (connection.kind) {
                ConnectionKind.CLAUDE_API -> sendClaude(connection, history, userMessage, effort, systemPrompt)
                ConnectionKind.OPENAI_API -> sendOpenAi(connection, history, userMessage, effort, systemPrompt)
                ConnectionKind.GEMINI_API -> sendGemini(connection, history, userMessage, effort, systemPrompt)
                ConnectionKind.TERMUX_CLI -> sendTermuxCli(connection, userMessage)
                ConnectionKind.REMOTE_CONTROL -> sendRemoteControl(connection, history, userMessage, sessionId, cwd, cliSessionId, effort, skipPermissions, systemPrompt, requestId, reattach, noShip, newConversation, noShipTextRule, disableAskAndWiki)
                else -> AiReply(text = "", error = "지원하지 않는 연결 형식입니다.")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AiReply(text = "", error = "요청 오류: ${e.message ?: "알 수 없는 오류"}")
        }
    }

    private suspend fun sendClaude(
        connection: AiConnection,
        history: List<ChatMessage>,
        userMessage: String,
        effort: String = "",
        systemPrompt: String = ""
    ): AiReply {
        val url = connection.endpointUrl.ifBlank { defaultEndpointFor(ConnectionKind.CLAUDE_API) }
        val model = connection.model.ifBlank { defaultModelFor(ConnectionKind.CLAUDE_API) }
        val systemText = listOfNotNull(
            systemPrompt.trim().takeIf { it.isNotBlank() },
            history.filter { it.role == MessageRole.SYSTEM }
                .joinToString("\n\n") { stripAtt(it.content) }
                .takeIf { it.isNotBlank() }
        ).joinToString("\n\n")

        val msgs = mutableListOf<JsonElement>()
        history.filter { it.role != MessageRole.SYSTEM }.forEach { msg ->
            msgs.add(buildJsonObject {
                put("role", JsonPrimitive(if (msg.role == MessageRole.USER) "user" else "assistant"))
                put("content", JsonPrimitive(stripAtt(msg.content)))
            })
        }
        msgs.add(buildJsonObject {
            put("role", JsonPrimitive("user"))
            put("content", JsonPrimitive(userMessage))
        })

        val budget = claudeThinkingBudget(model, effort)
        var inSum = 0L
        var outSum = 0L
        val payload = buildJsonObject {
            put("model", JsonPrimitive(model))
            if (budget != null) {
                put("max_tokens", JsonPrimitive(budget + 8192))
                put("thinking", buildJsonObject {
                    put("type", JsonPrimitive("enabled"))
                    put("budget_tokens", JsonPrimitive(budget))
                })
            } else {
                put("max_tokens", JsonPrimitive(4096))
            }
            if (systemText.isNotBlank()) {
                put("system", JsonPrimitive(systemText))
            }
            put("messages", JsonArray(msgs))
        }.toString()

        val request = Request.Builder()
            .url(url)
            .addHeader("x-api-key", connection.apiKey.trim())
            .addHeader("anthropic-version", "2023-06-01")
            .addHeader("content-type", "application/json")
            .post(payload.toRequestBody(jsonMediaType))
            .build()

        return client.newCall(request).await().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                return@use AiReply(text = "", error = "Claude API 오류 (${response.code}): ${extractError(bodyStr)}")
            }
            val root = json.parseToJsonElement(bodyStr).jsonObject
            val usage = root["usage"]?.jsonObject
            inSum += usage?.get("input_tokens")?.jsonPrimitive?.longOrNull ?: 0L
            outSum += usage?.get("output_tokens")?.jsonPrimitive?.longOrNull ?: 0L
            val content = root["content"]?.jsonArray
            val text = content
                ?.filter { it.jsonObject["type"]?.jsonPrimitive?.contentOrNull == "text" }
                ?.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }
                ?.joinToString("")
                .orEmpty()
                .let { if (root["stop_reason"]?.jsonPrimitive?.contentOrNull == "max_tokens") it + TRUNCATED_NOTE else it }
            val rlLimit = response.header("anthropic-ratelimit-tokens-limit")?.toLongOrNull()
            val rlRem = response.header("anthropic-ratelimit-tokens-remaining")?.toLongOrNull()
            val quotaPct = if (rlLimit != null && rlRem != null && rlLimit > 0L) {
                ((rlRem * 100L) / rlLimit).toInt().coerceIn(0, 100)
            } else null
            AiReply(
                text = text,
                inputTokens = inSum,
                outputTokens = outSum,
                quotaPercent = quotaPct,
                quotaLabel = if (quotaPct != null) "Claude API" else ""
            )
        }
    }

    private suspend fun sendOpenAi(
        connection: AiConnection,
        history: List<ChatMessage>,
        userMessage: String,
        effort: String = "",
        systemPrompt: String = ""
    ): AiReply {
        val url = connection.endpointUrl.ifBlank { defaultEndpointFor(ConnectionKind.OPENAI_API) }
        val model = connection.model.ifBlank { defaultModelFor(ConnectionKind.OPENAI_API) }

        val msgs = mutableListOf<JsonElement>()
        if (systemPrompt.isNotBlank()) {
            msgs.add(buildJsonObject {
                put("role", JsonPrimitive("system"))
                put("content", JsonPrimitive(systemPrompt.trim()))
            })
        }
        history.forEach { msg ->
            val roleStr = when (msg.role) {
                MessageRole.SYSTEM -> "system"
                MessageRole.USER -> "user"
                MessageRole.ASSISTANT -> "assistant"
            }
            msgs.add(buildJsonObject {
                put("role", JsonPrimitive(roleStr))
                put("content", JsonPrimitive(stripAtt(msg.content)))
            })
        }
        msgs.add(buildJsonObject {
            put("role", JsonPrimitive("user"))
            put("content", JsonPrimitive(userMessage))
        })

        var inSum = 0L
        var outSum = 0L
        val payload = buildJsonObject {
            put("model", JsonPrimitive(model))
            openAiReasoningEffort(model, effort)?.let { put("reasoning_effort", JsonPrimitive(it)) }
            put("messages", JsonArray(msgs))
        }.toString()

        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer ${connection.apiKey.trim()}")
            .addHeader("content-type", "application/json")
            .post(payload.toRequestBody(jsonMediaType))
            .build()

        return client.newCall(request).await().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                return@use AiReply(text = "", error = "OpenAI API 오류 (${response.code}): ${extractError(bodyStr)}")
            }
            val root = json.parseToJsonElement(bodyStr).jsonObject
            val choice = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
            val usage = root["usage"]?.jsonObject
            inSum += usage?.get("prompt_tokens")?.jsonPrimitive?.longOrNull ?: 0L
            outSum += usage?.get("completion_tokens")?.jsonPrimitive?.longOrNull ?: 0L
            val message = choice?.get("message")?.jsonObject
            val text = message?.get("content")
                ?.jsonPrimitive?.contentOrNull.orEmpty()
                .let { if (choice?.get("finish_reason")?.jsonPrimitive?.contentOrNull == "length") it + TRUNCATED_NOTE else it }
            val rlLimit = response.header("x-ratelimit-limit-tokens")?.toLongOrNull()
                ?: response.header("x-ratelimit-limit-requests")?.toLongOrNull()
            val rlRem = response.header("x-ratelimit-remaining-tokens")?.toLongOrNull()
                ?: response.header("x-ratelimit-remaining-requests")?.toLongOrNull()
            val quotaPct = if (rlLimit != null && rlRem != null && rlLimit > 0L) {
                ((rlRem * 100L) / rlLimit).toInt().coerceIn(0, 100)
            } else null
            AiReply(
                text = text,
                inputTokens = inSum,
                outputTokens = outSum,
                quotaPercent = quotaPct,
                quotaLabel = if (quotaPct != null) "OpenAI API" else ""
            )
        }
    }

    private suspend fun sendGemini(
        connection: AiConnection,
        history: List<ChatMessage>,
        userMessage: String,
        effort: String = "",
        systemPrompt: String = ""
    ): AiReply {
        val baseUrl = connection.endpointUrl.ifBlank { defaultEndpointFor(ConnectionKind.GEMINI_API) }.trimEnd('/')
        val model = connection.model.ifBlank { defaultModelFor(ConnectionKind.GEMINI_API) }
        val url = "$baseUrl/models/$model:generateContent?key=${connection.apiKey.trim()}"

        val systemText = listOfNotNull(
            systemPrompt.trim().takeIf { it.isNotBlank() },
            history.filter { it.role == MessageRole.SYSTEM }
                .joinToString("\n\n") { stripAtt(it.content) }
                .takeIf { it.isNotBlank() }
        ).joinToString("\n\n")

        val contents = mutableListOf<JsonElement>()
        history.filter { it.role != MessageRole.SYSTEM }.forEach { msg ->
            contents.add(buildJsonObject {
                put("role", JsonPrimitive(if (msg.role == MessageRole.USER) "user" else "model"))
                put("parts", buildJsonArray {
                    add(buildJsonObject { put("text", JsonPrimitive(stripAtt(msg.content))) })
                })
            })
        }
        contents.add(buildJsonObject {
            put("role", JsonPrimitive("user"))
            put("parts", buildJsonArray {
                add(buildJsonObject { put("text", JsonPrimitive(userMessage)) })
            })
        })

        var inSum = 0L
        var outSum = 0L
        val payload = buildJsonObject {
            if (systemText.isNotBlank()) {
                put("systemInstruction", buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", JsonPrimitive(systemText)) })
                    })
                })
            }
            put("contents", JsonArray(contents))
            geminiThinkingBudget(model, effort)?.let { budget ->
                put("generationConfig", buildJsonObject {
                    put("thinkingConfig", buildJsonObject {
                        put("thinkingBudget", JsonPrimitive(budget))
                    })
                })
            }
        }.toString()

        val request = Request.Builder()
            .url(url)
            .addHeader("content-type", "application/json")
            .post(payload.toRequestBody(jsonMediaType))
            .build()

        return client.newCall(request).await().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                return@use AiReply(text = "", error = "Gemini API 오류 (${response.code}): ${extractError(bodyStr)}")
            }
            val root = json.parseToJsonElement(bodyStr).jsonObject
            val cand = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
            val finish = cand?.get("finishReason")?.jsonPrimitive?.contentOrNull.orEmpty()
            if (cand == null) {
                val block = root["promptFeedback"]?.jsonObject?.get("blockReason")?.jsonPrimitive?.contentOrNull
                val why = listOfNotNull(block, finish.ifBlank { null }).joinToString(", ").ifBlank { "응답 후보 없음" }
                return@use AiReply(text = "", error = "Gemini가 응답을 차단했습니다: $why")
            }
            val usage = root["usageMetadata"]?.jsonObject
            inSum += usage?.get("promptTokenCount")?.jsonPrimitive?.longOrNull ?: 0L
            outSum += usage?.get("candidatesTokenCount")?.jsonPrimitive?.longOrNull ?: 0L
            val candContent = cand["content"]?.jsonObject
            val parts = candContent?.get("parts")?.jsonArray
            val text = parts
                ?.filter { it.jsonObject["thought"]?.jsonPrimitive?.contentOrNull != "true" }
                ?.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }
                ?.joinToString("").orEmpty()
            if (text.isBlank() && finish in GEMINI_BLOCKED_FINISH) {
                return@use AiReply(text = "", error = "Gemini가 응답을 차단했습니다: $finish")
            }
            AiReply(text = text, inputTokens = inSum, outputTokens = outSum)
        }
    }

    private suspend fun sendTermuxCli(
        connection: AiConnection,
        command: String
    ): AiReply {
        if (com.mbta.app.terminal.DirectCliClient.isReady()) {
            val r = com.mbta.app.terminal.DirectCliClient.runShell(command)
            return AiReply(text = r.text, error = r.error)
        }
        val url = connection.endpointUrl.ifBlank { defaultEndpointFor(ConnectionKind.TERMUX_CLI) }
        val payload = buildJsonObject {
            put("command", JsonPrimitive(command))
        }.toString()

        val reqBuilder = Request.Builder()
            .url(url)
            .addHeader("content-type", "application/json")
            .post(payload.toRequestBody(jsonMediaType))
        if (connection.apiKey.isNotBlank()) {
            reqBuilder.addHeader("Authorization", "Bearer ${connection.apiKey.trim()}")
        }

        return try {
            client.newCall(reqBuilder.build()).await().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return AiReply(text = "", error = "Termux CLI 오류 (${response.code}): ${extractError(bodyStr)}")
                }
                val output = runCatching {
                    val obj = json.parseToJsonElement(bodyStr).jsonObject
                    obj["output"]?.jsonPrimitive?.contentOrNull
                        ?: obj["text"]?.jsonPrimitive?.contentOrNull
                        ?: bodyStr
                }.getOrElse { bodyStr }
                AiReply(text = output.ifBlank { "(출력 없음)" })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AiReply(
                text = "",
                error = "Termux 브릿지에 연결할 수 없습니다 ($url).\n설정 > Termux 브릿지 안내에서 서버 실행 명령을 복사해 Termux에서 먼저 실행해주세요.\n(${e.message})"
            )
        }
    }

    private suspend fun sendRemoteControl(
        connection: AiConnection,
        history: List<ChatMessage>,
        prompt: String,
        sessionId: String,
        cwd: String = "",
        cliSessionId: String = "",
        effort: String = "",
        skipPermissions: Boolean = false,
        systemPrompt: String = "",
        requestId: String = "",
        reattach: Boolean = false,
        noShip: Boolean = false,
        newConversation: Boolean = false,
        noShipTextRule: Boolean = true,
        disableAskAndWiki: Boolean = false
    ): AiReply {
        // 새 대화면 예전 CLI 대화로 이어 가거나(cli_session_id) 그 기록으로 복구하지 않음.
        // 예전 버그로 mbta 세션 ID 가 cliSessionId 에 저장된 세션은 그 값을 보내지 않음 (브릿지가 앱 값을 우선하므로 --resume 이 실패함)
        val resumeCliId = if (newConversation || cliSessionId == sessionId) "" else cliSessionId
        val url = connection.endpointUrl.ifBlank { defaultEndpointFor(ConnectionKind.REMOTE_CONTROL) }
        val lowerUrl = url.lowercase()
        val isLocalBridge = (lowerUrl.contains("127.0.0.1:8765/agy") || lowerUrl.contains("127.0.0.1:8765/claude") ||
            lowerUrl.contains("127.0.0.1:8765/opencode") ||
            lowerUrl.contains("localhost:8765/agy") || lowerUrl.contains("localhost:8765/claude") ||
            lowerUrl.contains("localhost:8765/opencode") ||
            lowerUrl.startsWith("local://"))
        val bridgeEndpoint = when {
            lowerUrl.contains("opencode") -> "/opencode"
            lowerUrl.contains("claude") -> "/claude"
            else -> "/agy"
        }
        // 브릿지 서버 없이 앱 내장 리눅스 환경에서 claude · opencode · agy CLI 를 직접 원클릭 실행
        if (isLocalBridge) {
            val directKind = bridgeEndpoint.removePrefix("/")
            val directRes = if (reattach) com.mbta.app.terminal.DirectCliClient.reattach(sessionId) else com.mbta.app.terminal.DirectCliClient.runAgent(
                kind = directKind,
                prompt = prompt,
                model = connection.model,
                effort = effort,
                cwd = cwd,
                sessionId = sessionId,
                cliSessionId = resumeCliId,
                systemPrompt = systemPrompt,
                skipPermissions = skipPermissions,
                permissionMode = connection.permissionMode,
                noShip = noShip,
                newConversation = newConversation
            )
            return AiReply(
                text = directRes.text,
                error = directRes.error,
                inputTokens = directRes.inputTokens.toLong(),
                outputTokens = directRes.outputTokens.toLong(),
                servedModel = directRes.servedModel,
                cliSessionId = directRes.cliSessionId,
                recovered = directRes.recovered
            )
        }
        val payload = buildJsonObject {
            put("prompt", JsonPrimitive(prompt))
            if (connection.model.isNotBlank()) {
                put("model", JsonPrimitive(connection.model))
            }
            if (effort.isNotBlank()) {
                put("effort", JsonPrimitive(effort.lowercase()))
            }
            if (sessionId.isNotBlank()) {
                put("mbta_session_id", JsonPrimitive(sessionId))
            }
            if (resumeCliId.isNotBlank()) {
                put("cli_session_id", JsonPrimitive(resumeCliId))
            }
            // 브릿지(v38~)가 기억한 대화 연결을 지우고 --resume 없이 새로 시작
            if (newConversation) put("new_conversation", JsonPrimitive(true))
            if (cwd.isNotBlank()) {
                put("cwd", JsonPrimitive(cwd))
            }
            if (systemPrompt.isNotBlank()) {
                put("system_prompt", JsonPrimitive(systemPrompt))
            }
            if (noShip) put("no_ship", JsonPrimitive(true))
            if (skipPermissions) {
                put("skip_permissions", JsonPrimitive(true))
                put("permission_mode", JsonPrimitive("auto"))
            } else if (connection.permissionMode.isNotBlank()) {
                put("permission_mode", JsonPrimitive(connection.permissionMode))
            }
            put("history", buildJsonArray {
                history.forEach { msg ->
                    add(buildJsonObject {
                        put("role", JsonPrimitive(msg.role.name.lowercase()))
                        put("content", JsonPrimitive(stripAtt(msg.content)))
                    })
                }
            })
        }.toString()


        val reqBuilder = Request.Builder()
            .url(url)
            .addHeader("content-type", "application/json")
            .post(payload.toRequestBody(jsonMediaType))
        if (connection.apiKey.isNotBlank()) {
            reqBuilder.addHeader("Authorization", "Bearer ${connection.apiKey.trim()}")
        }

        return try {
            client.newCall(reqBuilder.build()).await().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    if (response.code == 405) {
                        return AiReply(
                            text = "",
                            error = "Remote Control 오류 (405): 입력하신 URL($url)은 웹페이지 주소로 보입니다.\n설정 > 해당 연결 편집에서 모드를 '웹 원격'으로 변경하거나, 로컬 CLI 주소(http://127.0.0.1:8765/claude, /agy, /opencode)을 사용하세요."
                        )
                    }
                    return AiReply(text = "", error = "Remote Control 오류 (${response.code}): ${extractError(bodyStr)}")
                }
                val parsed = runCatching {
                    val obj = json.parseToJsonElement(bodyStr).jsonObject
                    val text = obj["response"]?.jsonPrimitive?.contentOrNull
                        ?: obj["output"]?.jsonPrimitive?.contentOrNull
                        ?: obj["text"]?.jsonPrimitive?.contentOrNull
                        ?: bodyStr
                    val inTok = obj["input_tokens"]?.jsonPrimitive?.longOrNull ?: 0L
                    val outTok = obj["output_tokens"]?.jsonPrimitive?.longOrNull ?: 0L
                    AiReply(text = text, inputTokens = inTok, outputTokens = outTok, servedModel = obj["model"]?.jsonPrimitive?.contentOrNull.orEmpty())
                }.getOrElse { AiReply(text = bodyStr) }
                parsed
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AiReply(
                text = "",
                error = "Remote Control 서버에 연결할 수 없습니다 ($url).\n(${e.message})"
            )
        }
    }

    private fun extractError(bodyStr: String): String {
        return runCatching {
            val obj = json.parseToJsonElement(bodyStr)
            if (obj is JsonObject) {
                val errEl = obj["error"]
                val errMsg = when (errEl) {
                    is JsonObject -> errEl["message"]?.jsonPrimitive?.contentOrNull
                    is JsonPrimitive -> errEl.contentOrNull
                    else -> null
                }
                errMsg
                    ?: obj["message"]?.jsonPrimitive?.contentOrNull
                    ?: bodyStr.take(200)
            } else {
                bodyStr.take(200)
            }
        }.getOrElse { bodyStr.take(200) }
    }
}
