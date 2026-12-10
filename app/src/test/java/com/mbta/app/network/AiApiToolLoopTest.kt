package com.mbta.app.network

import com.mbta.app.model.AiConnection
import com.mbta.app.model.ConnectionKind
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/** 가짜 서버로 API 3종의 위키 도구 호출 루프를 확인: 도구 요청 → 앱이 실행 → 결과를 되돌려 보냄 → 최종 답, 토큰 합산, 마지막 회차는 도구 없이 */
class AiApiToolLoopTest {
    private lateinit var server: ServerSocket
    private val bodies = java.util.Collections.synchronizedList(mutableListOf<String>())
    private var responder: (Int) -> String = { "{}" }
    private val origExec = WikiTools.executor
    private val origAvail = WikiTools.available

    /** 요청 하나당 연결 하나로 처리하는 아주 작은 HTTP 서버 */
    private fun serve() {
        while (!server.isClosed) {
            val sock = try { server.accept() } catch (_: Exception) { return }
            sock.use { s ->
                val input = s.getInputStream().buffered()
                fun line(): String { val sb = StringBuilder(); while (true) { val c = input.read(); if (c < 0 || c == '\n'.code) break; if (c != '\r'.code) sb.append(c.toChar()) }; return sb.toString() }
                line()
                var len = 0
                while (true) { val h = line(); if (h.isEmpty()) break; if (h.startsWith("content-length:", ignoreCase = true)) len = h.substringAfter(':').trim().toInt() }
                val buf = ByteArrayOutputStream(); var left = len
                while (left > 0) { val c = input.read(); if (c < 0) break; buf.write(c); left-- }
                bodies.add(buf.toString("UTF-8"))
                val out = responder(bodies.size).toByteArray(Charsets.UTF_8)
                s.getOutputStream().apply {
                    write("HTTP/1.1 200 OK\r\ncontent-type: application/json\r\ncontent-length: ${out.size}\r\nconnection: close\r\n\r\n".toByteArray()); write(out); flush()
                }
            }
        }
    }

    @Before
    fun up() {
        server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) { serve() }
        WikiTools.executor = { c -> "위키결과(${c.name}:${c.args["query"]?.jsonPrimitive?.content ?: c.args["id"]?.jsonPrimitive?.content})" }
        WikiTools.available = { true }
    }

    @After
    fun down() {
        server.close()
        WikiTools.executor = origExec
        WikiTools.available = origAvail
    }

    private fun url() = "http://127.0.0.1:${server.localPort}"
    private fun conn(kind: ConnectionKind) = AiConnection(id = "x", name = "x", kind = kind, apiKey = "k", endpointUrl = if (kind == ConnectionKind.GEMINI_API) url() else "${url()}/v1")
    private fun body(i: Int) = Json.parseToJsonElement(bodies[i]).jsonObject
    private fun send(kind: ConnectionKind, wiki: Boolean = true) = runBlocking { AiApiClient.send(conn(kind), emptyList(), "배터리 왜 닳아?", wikiTools = wiki) }

    @Test
    fun claudeCallsTheToolThenAnswers() {
        responder = { n ->
            if (n == 1) """{"content":[{"type":"thinking","thinking":"t","signature":"s"},{"type":"tool_use","id":"tu1","name":"wiki_search","input":{"query":"배터리"}}],"stop_reason":"tool_use","usage":{"input_tokens":10,"output_tokens":5}}"""
            else """{"content":[{"type":"text","text":"절전 모드 때문입니다"}],"stop_reason":"end_turn","usage":{"input_tokens":30,"output_tokens":7}}"""
        }
        val r = send(ConnectionKind.CLAUDE_API)
        assertEquals("절전 모드 때문입니다", r.text)
        assertEquals(40L, r.inputTokens); assertEquals(12L, r.outputTokens)
        assertEquals(2, bodies.size)
        assertTrue(body(0).containsKey("tools"))
        val msgs = body(1)["messages"]!!.jsonArray
        assertEquals("assistant", msgs[1].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("thinking", msgs[1].jsonObject["content"]!!.jsonArray[0].jsonObject["type"]!!.jsonPrimitive.content)  // 생각 블록 그대로
        val res = msgs[2].jsonObject["content"]!!.jsonArray[0].jsonObject
        assertEquals("tu1", res["tool_use_id"]!!.jsonPrimitive.content)
        assertEquals("위키결과(wiki_search:배터리)", res["content"]!!.jsonPrimitive.content)
    }

    @Test
    fun openAiCallsTheToolThenAnswers() {
        responder = { n ->
            if (n == 1) """{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":null,"tool_calls":[{"id":"c1","type":"function","function":{"name":"wiki_read","arguments":"{\"id\":\"n1\"}"}}]}}],"usage":{"prompt_tokens":10,"completion_tokens":5}}"""
            else """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"읽었습니다"}}],"usage":{"prompt_tokens":30,"completion_tokens":7}}"""
        }
        val r = send(ConnectionKind.OPENAI_API)
        assertEquals("읽었습니다", r.text)
        assertEquals(40L, r.inputTokens); assertEquals(12L, r.outputTokens)
        val msgs = body(1)["messages"]!!.jsonArray
        assertEquals("tool", msgs.last().jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("c1", msgs.last().jsonObject["tool_call_id"]!!.jsonPrimitive.content)
        assertEquals("위키결과(wiki_read:n1)", msgs.last().jsonObject["content"]!!.jsonPrimitive.content)
    }

    @Test
    fun geminiCallsTheToolThenAnswers() {
        responder = { n ->
            if (n == 1) """{"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"name":"wiki_search","args":{"query":"절전"}},"thoughtSignature":"sig"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":10,"candidatesTokenCount":5}}"""
            else """{"candidates":[{"content":{"role":"model","parts":[{"text":"찾았습니다"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":30,"candidatesTokenCount":7}}"""
        }
        val r = send(ConnectionKind.GEMINI_API)
        assertEquals("찾았습니다", r.text)
        assertEquals(40L, r.inputTokens); assertEquals(12L, r.outputTokens)
        val contents = body(1)["contents"]!!.jsonArray
        assertEquals("sig", contents[1].jsonObject["parts"]!!.jsonArray[0].jsonObject["thoughtSignature"]!!.jsonPrimitive.content)  // 서명 보존
        val fr = contents[2].jsonObject["parts"]!!.jsonArray[0].jsonObject["functionResponse"]!!.jsonObject
        assertEquals("wiki_search", fr["name"]!!.jsonPrimitive.content)
        assertEquals("위키결과(wiki_search:절전)", fr["response"]!!.jsonObject["result"]!!.jsonPrimitive.content)
    }

    @Test
    fun neverEndingToolCallsStopAfterMaxRoundsAndLastRoundHasNoTools() {
        responder = { n ->
            if (n <= WikiTools.MAX_ROUNDS) """{"content":[{"type":"tool_use","id":"t$n","name":"wiki_search","input":{"query":"q"}}],"usage":{"input_tokens":1,"output_tokens":1}}"""
            else """{"content":[{"type":"text","text":"마무리"}],"usage":{"input_tokens":1,"output_tokens":1}}"""
        }
        val r = send(ConnectionKind.CLAUDE_API)
        assertEquals("마무리", r.text)
        assertEquals(WikiTools.MAX_ROUNDS + 1, bodies.size)
        assertTrue(body(WikiTools.MAX_ROUNDS - 1).containsKey("tools"))
        assertFalse(body(WikiTools.MAX_ROUNDS).containsKey("tools"))
    }

    @Test
    fun noToolsAreSentWhenOffOrBridgeLacksTheWiki() {
        responder = { """{"choices":[{"message":{"content":"답"}}],"usage":{}}""" }
        send(ConnectionKind.OPENAI_API, wiki = false)
        assertFalse(body(0).containsKey("tools"))
        WikiTools.available = { false }
        send(ConnectionKind.OPENAI_API)
        assertFalse(body(1).containsKey("tools"))
    }
}
