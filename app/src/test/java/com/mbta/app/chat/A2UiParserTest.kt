package com.mbta.app.chat

import androidx.compose.runtime.mutableStateMapOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class A2UiParserTest {

    @Test
    fun setPathKeepsLaterNestedWritesInComposeStateMap() {
        val model = mutableStateMapOf<String, Any?>()
        A2UiParser.setPath(model, "/term/how", listOf("a"))
        A2UiParser.setPath(model, "/term/move", listOf("x"))
        A2UiParser.setPath(model, "/term/move", listOf("x", "y"))
        A2UiParser.setPath(model, "/term/note", "메")
        A2UiParser.setPath(model, "/term/note", "메모")
        A2UiParser.setPath(model, "/term/how", listOf("b"))
        assertEquals(listOf("b"), A2UiParser.resolvePath(model, "/term/how"))
        assertEquals(listOf("x", "y"), A2UiParser.resolvePath(model, "/term/move"))
        assertEquals("메모", A2UiParser.resolvePath(model, "/term/note"))
    }

    @Test
    fun setPathReplacesNestedMapsInsteadOfMutating() {
        val form = linkedMapOf<String, Any?>("choice" to listOf("a"))
        val model = linkedMapOf<String, Any?>("form" to form)
        A2UiParser.setPath(model, "/form/choice", listOf("b"))
        assertEquals(listOf("b"), A2UiParser.resolvePath(model, "/form/choice"))
        assertEquals(listOf("a"), form["choice"])
        assertTrue(model["form"] !== form)
    }

    @Test
    fun askSelectHighlightFollowsPickedButton() {
        val a = A2UiAction("ask_select", mapOf("value" to A2UiValue.Literal("A")))
        val b = A2UiAction("ask_select", mapOf("value" to A2UiValue.Literal("B")))
        assertEquals("primary", A2UiParser.buttonVariant(a, "primary", null))
        assertEquals("secondary", A2UiParser.buttonVariant(a, "primary", b))
        assertEquals("primary", A2UiParser.buttonVariant(b, "secondary", b))
        assertEquals("secondary", A2UiParser.buttonVariant(A2UiAction("go"), "secondary", b))
    }

    @Test
    fun parsesOfficialV1LoginFormAndFormatsActionContext() {
        val raw = """
            {
              "messages": [
                {
                  "version": "1.0",
                  "createSurface": { "surfaceId": "login-1" }
                },
                {
                  "version": "1.0",
                  "updateComponents": {
                    "surfaceId": "login-1",
                    "components": [
                      { "id": "root", "component": "Column", "children": ["title", "user", "submit"] },
                      { "id": "title", "component": "Text", "text": "## Login" },
                      { "id": "user", "component": "TextField", "label": "Username", "value": { "@path": "/username" } },
                      {
                        "id": "submit",
                        "component": "Button",
                        "child": "submit_lbl",
                        "variant": "primary",
                        "action": {
                          "event": {
                            "name": "login_submitted",
                            "context": { "user": { "@path": "/username" } }
                          }
                        }
                      },
                      { "id": "submit_lbl", "component": "Text", "text": "Sign In" }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val surface = A2UiParser.parse(raw)
        assertNotNull(surface)
        assertEquals("login-1", surface!!.surfaceId)
        assertEquals("root", surface.rootId)
        assertEquals(5, surface.components.size)

        val model = surface.initialData.toMutableMap()
        A2UiParser.setPath(model, "/username", "kim")
        assertEquals("kim", A2UiParser.resolveString(surface.components["user"]!!.value, model))

        val action = surface.components["submit"]!!.action!!
        val formatted = A2UiParser.formatActionMessage(action, model)
        assertTrue(formatted.startsWith("[A2UI 액션: login_submitted]"))
        assertTrue(formatted.contains("\"user\":\"kim\""))
    }

    @Test
    fun parsesJsonlWithUpdateDataModel() {
        val raw = """
            {"version":"1.0","createSurface":{"surfaceId":"task-1"}}
            {"version":"1.0","updateComponents":{"surfaceId":"task-1","components":[{"id":"root","component":"Card","child":"cb"},{"id":"cb","component":"CheckBox","label":"Done","value":{"@path":"/completed"}}]}}
            {"version":"1.0","updateDataModel":{"surfaceId":"task-1","value":{"completed":true}}}
        """.trimIndent()

        val surface = A2UiParser.parse(raw)
        assertNotNull(surface)
        assertEquals(true, A2UiParser.resolveBoolean(surface!!.components["cb"]!!.value, surface.initialData))
    }

    @Test
    fun returnsNullOnIncompleteOrInvalidJson() {
        assertNull(A2UiParser.parse("{ \"messages\": ["))
        assertNull(A2UiParser.parse("just plain text"))
    }

    @Test
    fun parsesImageModalChartAndMediaComponents() {
        val raw = """
            {
              "messages": [
                {"version": "1.0", "createSurface": {"surfaceId": "ext-1"}},
                {"version": "1.0", "updateComponents": {"surfaceId": "ext-1", "components": [
                  {"id": "root", "component": "Column", "children": ["img", "modal", "chart", "audio"]},
                  {"id": "img", "component": "Image", "url": "https://example.com/a.png", "fit": "cover"},
                  {"id": "modal", "component": "Modal", "entryPointChild": "m_btn", "contentChild": "m_body"},
                  {"id": "m_btn", "component": "Text", "text": "상세 보기"},
                  {"id": "m_body", "component": "Text", "text": "팝업 본문"},
                  {"id": "chart", "component": "VegaChart", "spec": {
                    "title": "주간 사용량",
                    "mark": "bar",
                    "data": {"values": [{"day": "월", "cnt": 10}, {"day": "화", "cnt": 25}]},
                    "encoding": {"x": {"field": "day"}, "y": {"field": "cnt"}}
                  }},
                  {"id": "audio", "component": "AudioPlayer", "url": "https://example.com/a.mp3", "description": "음성 메모"}
                ]}}
              ]
            }
        """.trimIndent()

        val s = A2UiParser.parse(raw)!!
        assertEquals("https://example.com/a.png", A2UiParser.resolveString(s.components["img"]!!.url, s.initialData))
        assertEquals("cover", s.components["img"]!!.fit)
        assertEquals("m_btn", s.components["modal"]!!.entryPointChild)
        assertEquals("m_body", s.components["modal"]!!.contentChild)
        val ch = s.components["chart"]!!.chart!!
        assertEquals("주간 사용량", ch.title)
        assertEquals("bar", ch.chartType)
        assertEquals(2, ch.points.size)
        assertEquals("화", ch.points[1].label)
        assertEquals(25f, ch.points[1].value, 0.01f)
        assertEquals("음성 메모", A2UiParser.resolveString(s.components["audio"]!!.description, s.initialData))
    }

    @Test
    fun repairsMissingClosingBracesAndTrailingCommas() {
        val raw = """
            {"messages":[{"version":"1.0","createSurface":{"surfaceId":"s1"}},{"version":"1.0","updateComponents":{"surfaceId":"s1","components":[{"id":"root","component":"Column","children":["t1"],},{"id":"t1","component":"Text","text":"OK"}]}}
        """.trimIndent()
        val s = A2UiParser.parse(raw)
        assertNotNull(s)
        assertEquals("s1", s!!.surfaceId)
        assertEquals("OK", A2UiParser.resolveString(s.components["t1"]!!.text, s.initialData))
    }

    @Test
    fun webCodeBlockWithA2UiContentIsRenderedEvenWithoutLanguage() {
        val json = """{"messages":[{"version":"1.0","createSurface":{"surfaceId":"s1"}},{"version":"1.0","updateComponents":{"surfaceId":"s1","components":[{"id":"root","component":"Text","text":"안녕"}]}}]}"""
        assertTrue(A2UiParser.isA2UiBlock("a2ui", "아무거나"))
        assertTrue(A2UiParser.isA2UiBlock("code", json))
        assertTrue(A2UiParser.isA2UiBlock("json", json))
        // 다른 언어나 A2UI 가 아닌 JSON 은 그대로 코드
        assertTrue(!A2UiParser.isA2UiBlock("kotlin", json))
        assertTrue(!A2UiParser.isA2UiBlock("json", """{"version":"1.0","name":"x"}"""))
    }

    @Test
    fun hasA2UiBlockAndAskMarkerConversionWork() {
        val withA2Ui = """
            요약입니다.
            ```a2ui
            {"messages":[{"version":"1.0","createSurface":{"surfaceId":"s1"}},{"version":"1.0","updateComponents":{"surfaceId":"s1","components":[{"id":"root","component":"Text","text":"안녕"}]}}]}
            ```
        """.trimIndent()
        assertTrue(A2UiParser.hasA2UiBlock(withA2Ui))
        assertTrue(!A2UiParser.hasA2UiBlock("일반 텍스트만 있습니다."))

        val singleAsk = """진행할까요? <<ASK>>{"question":"빌드 방식을 고르세요","multiSelect":false,"options":["CI 빌드","취소"]}<</ASK>>"""
        val a2uiSingle = A2UiParser.askMarkerToA2UiJson(singleAsk)
        assertNotNull(a2uiSingle)
        val parsedSingle = A2UiParser.parse(a2uiSingle!!)
        assertNotNull(parsedSingle)
        val firstBtn = parsedSingle!!.components["opt_0_0_btn"]!!
        assertEquals("CI 빌드", A2UiParser.formatActionMessage(firstBtn.action!!, parsedSingle.initialData))

        val multiAsk = """<<ASK>>{"question":"적용 항목","multiSelect":true,"options":["UI","테스트"]}<</ASK>>"""
        val a2uiMulti = A2UiParser.askMarkerToA2UiJson(multiAsk)
        assertNotNull(a2uiMulti)
        val parsedMulti = A2UiParser.parse(a2uiMulti!!)!!
        val submitBtn = parsedMulti.components["submit_btn"]!!
        val model = mutableMapOf<String, Any?>("q0" to listOf("UI", "테스트"), "custom" to "추가 메모")
        assertEquals("UI, 테스트\n추가 메모", A2UiParser.formatActionMessage(submitBtn.action!!, model))

        val webAsk = """<<ASK>>{"web":true,"question":"웹 카드","options":["A","B"]}<</ASK>>"""
        assertNull(A2UiParser.askMarkerToA2UiJson(webAsk))
    }

    @Test
    fun askSubmitReturnsEmptyStringWhenSelectionAndCustomAreEmpty() {
        val singleAsk = """<<ASK>>{"question":"진행할까요?","multiSelect":false,"options":["예","아니오"]}<</ASK>>"""
        val parsedSingle = A2UiParser.parse(A2UiParser.askMarkerToA2UiJson(singleAsk)!!)!!
        val singleSubmit = parsedSingle.components["submit_btn"]!!.action!!
        assertEquals("", A2UiParser.formatActionMessage(singleSubmit, mapOf("custom" to "")))
        assertEquals("", A2UiParser.formatActionMessage(singleSubmit, mapOf("custom" to "   ")))
        assertEquals("", A2UiParser.formatActionMessage(singleSubmit, emptyMap()))

        val multiAsk = """<<ASK>>{"question":"항목 선택","multiSelect":true,"options":["A","B"]}<</ASK>>"""
        val parsedMulti = A2UiParser.parse(A2UiParser.askMarkerToA2UiJson(multiAsk)!!)!!
        val multiSubmit = parsedMulti.components["submit_btn"]!!.action!!
        assertEquals(
            "",
            A2UiParser.formatActionMessage(multiSubmit, mapOf("q0" to emptyList<String>(), "custom" to ""))
        )
    }

    @Test
    fun parse_readsComponentsInsideCreateSurface() {
        val json = """{"version":"v1.0","createSurface":{"surfaceId":"t1","components":[
            {"id":"root","component":"Column","children":["q"]},
            {"id":"q","component":"Text","text":"커밋할까요?"}]}}"""
        val surface = A2UiParser.parse(json)!!
        assertEquals("root", surface.rootId)
        assertEquals(2, surface.components.size)
    }

    private fun card(vararg components: String) =
        """{"version":"v1.0","createSurface":{"surfaceId":"s","components":[${components.joinToString(",")}]}}"""

    @Test
    fun parse_readsPrettyPrintedMessagesStuckTogether() {
        val raw = """
            {
              "version": "v1.0",
              "createSurface": { "surfaceId": "s" }
            }
            {
              "version": "v1.0",
              "updateComponents": {
                "surfaceId": "s",
                "components": [ { "id": "root", "component": "Text", "text": "둘" } ]
              }
            }
        """.trimIndent()
        assertEquals(1, A2UiParser.parse(raw)!!.components.size)
    }

    @Test
    fun parse_bindsInputsWithoutPathAndSendsTheirValues() {
        val surface = A2UiParser.parse(
            card(
                """{"id":"root","component":"Column","children":["name","agree","go"]}""",
                """{"id":"name","component":"TextField","label":"이름"}""",
                """{"id":"agree","component":"CheckBox","value":true}""",
                """{"id":"go","component":"Button","action":{"event":{"name":"save"}}}"""
            )
        )!!
        val value = surface.components["name"]!!.value as A2UiValue.Path
        val model = LinkedHashMap(surface.initialData)
        A2UiParser.setPath(model, value.path, "감귤")
        val message = A2UiParser.formatActionMessage(surface.components["go"]!!.action!!, model)
        assertTrue(message, message.startsWith("[A2UI 액션: save] "))
        assertTrue(message, message.contains("감귤") && message.contains("agree"))
    }

    @Test
    fun parse_readsDataModelInsideCreateSurfaceAndOpenUrl() {
        val raw = """{"version":"v1.0","createSurface":{"surfaceId":"s","dataModel":{"title":"제목"},"components":[
            {"id":"root","component":"Column","children":["t","b"]},
            {"id":"t","component":"Text","text":{"path":"/title"}},
            {"id":"b","component":"Button","label":"열기","action":{"functionCall":{"call":"openUrl","args":{"url":"https://example.com"}}}}]}}"""
        val surface = A2UiParser.parse(raw)!!
        assertEquals("제목", A2UiParser.resolveString(surface.components["t"]!!.text, surface.initialData))
        assertEquals(A2UiParser.OPEN_URL, surface.components["b"]!!.action!!.name)
    }

    @Test
    fun hasA2UiBlock_allowsSpaceAfterLanguage() {
        val text = "```a2ui \r\n" + card("""{"id":"root","component":"Text","text":"x"}""") + "\n```"
        assertTrue(A2UiParser.hasA2UiBlock(text))
    }

    @Test
    fun parse_repeatsTemplateForEachItemAndKeepsOtherItemsOnWrite() {
        val raw = """{"version":"v1.0","createSurface":{"surfaceId":"s",
            "dataModel":{"files":[{"name":"a.kt"},{"name":"b.kt"}]},
            "components":[
              {"id":"root","component":"List","children":{"componentId":"row","path":"/files"}},
              {"id":"row","component":"Row","children":["name","pick"]},
              {"id":"name","component":"Text","text":{"path":"name"}},
              {"id":"pick","component":"CheckBox","value":{"path":"picked"}}
            ]}}"""
        val surface = A2UiParser.parse(raw)!!
        val rows = surface.components["root"]!!.children
        assertEquals(listOf("row#0", "row#1"), rows)
        val names = rows.map { row ->
            val nameId = surface.components[row]!!.children.first()
            A2UiParser.resolveString(surface.components[nameId]!!.text, surface.initialData)
        }
        assertEquals(listOf("a.kt", "b.kt"), names)
        assertNull(surface.components["row"])

        val model = LinkedHashMap(surface.initialData)
        A2UiParser.setPath(model, "/files/1/picked", true)
        assertEquals("a.kt", A2UiParser.resolvePath(model, "/files/0/name"))
        assertEquals("b.kt", A2UiParser.resolvePath(model, "/files/1/name"))
        assertEquals(true, A2UiParser.resolvePath(model, "/files/1/picked"))
    }
}
