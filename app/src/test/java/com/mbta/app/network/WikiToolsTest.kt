package com.mbta.app.network

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WikiToolsTest {
    private val original = WikiTools.executor

    @After
    fun restore() { WikiTools.executor = original }

    private fun obj(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test
    fun toolSchemasFollowEachApisShape() {
        val claude = WikiTools.claudeTools()
        assertEquals(listOf("wiki_search", "wiki_read", "wiki_write"), claude.map { it.jsonObject["name"]!!.jsonPrimitive.content })
        assertEquals("object", claude[0].jsonObject["input_schema"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        val oa = WikiTools.openAiTools()[0].jsonObject
        assertEquals("function", oa["type"]!!.jsonPrimitive.content)
        assertEquals("wiki_search", oa["function"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        // Gemini 는 스키마 type 이 대문자
        val g = WikiTools.geminiTools()[0].jsonObject["functionDeclarations"]!!.jsonArray[0].jsonObject
        assertEquals("OBJECT", g["parameters"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("STRING", g["parameters"]!!.jsonObject["properties"]!!.jsonObject["query"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun claudeToolUseBecomesToolResult() = runBlocking {
        WikiTools.executor = { c -> "결과:${c.name}:${c.args["query"]!!.jsonPrimitive.content}" }
        val content = Json.parseToJsonElement("""[{"type":"thinking","thinking":"..."},{"type":"text","text":"찾아볼게"},
            {"type":"tool_use","id":"tu1","name":"wiki_search","input":{"query":"배터리"}}]""").jsonArray
        val calls = WikiTools.claudeCalls(content)
        assertEquals(1, calls.size)
        assertEquals("tu1", calls[0].id)
        val msg = WikiTools.claudeResults(calls)
        assertEquals("user", msg["role"]!!.jsonPrimitive.content)
        val block = msg["content"]!!.jsonArray[0].jsonObject
        assertEquals("tool_result", block["type"]!!.jsonPrimitive.content)
        assertEquals("tu1", block["tool_use_id"]!!.jsonPrimitive.content)
        assertEquals("결과:wiki_search:배터리", block["content"]!!.jsonPrimitive.content)
        assertTrue(WikiTools.claudeCalls(Json.parseToJsonElement("""[{"type":"text","text":"끝"}]""").jsonArray).isEmpty())
    }

    @Test
    fun openAiArgumentsAreAJsonString() = runBlocking {
        WikiTools.executor = { c -> "읽음:${c.args["id"]!!.jsonPrimitive.content}" }
        val message = obj("""{"role":"assistant","content":null,"tool_calls":[{"id":"c1","type":"function","function":{"name":"wiki_read","arguments":"{\"id\":\"n1\"}"}}]}""")
        val calls = WikiTools.openAiCalls(message)
        assertEquals("wiki_read", calls[0].name)
        val res = WikiTools.openAiResults(calls)[0]
        assertEquals("tool", res["role"]!!.jsonPrimitive.content)
        assertEquals("c1", res["tool_call_id"]!!.jsonPrimitive.content)
        assertEquals("읽음:n1", res["content"]!!.jsonPrimitive.content)
        // 깨진 인자는 빈 인자로 처리
        val bad = obj("""{"tool_calls":[{"id":"c2","function":{"name":"wiki_search","arguments":"{깨짐"}}]}""")
        assertTrue(WikiTools.openAiCalls(bad)[0].args.isEmpty())
        assertTrue(WikiTools.openAiCalls(obj("""{"content":"답"}""")).isEmpty())
    }

    @Test
    fun geminiFunctionCallBecomesFunctionResponse() = runBlocking {
        WikiTools.executor = { "결과" }
        val parts = Json.parseToJsonElement("""[{"functionCall":{"name":"wiki_search","args":{"query":"절전"}}}]""").jsonArray
        val calls = WikiTools.geminiCalls(parts)
        assertEquals("절전", calls[0].args["query"]!!.jsonPrimitive.content)
        val fr = WikiTools.geminiResults(calls)["parts"]!!.jsonArray[0].jsonObject["functionResponse"]!!.jsonObject
        assertEquals("wiki_search", fr["name"]!!.jsonPrimitive.content)
        assertEquals("결과", fr["response"]!!.jsonObject["result"]!!.jsonPrimitive.content)
    }

    @Test
    fun formatsMatchTheBridgeMcpText() {
        assertEquals("일치하는 기록이 없습니다.", WikiTools.formatItems(emptyList()))
        assertEquals("[n1] 제목\n요약", WikiTools.formatItems(listOf(GitBridgeClient.KnowledgeItem("n1", "P", "제목", "요약", "", ""))))
        assertEquals("노트를 찾을 수 없습니다.", WikiTools.formatNote(null))
    }
}
