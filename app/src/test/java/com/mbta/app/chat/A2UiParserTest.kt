package com.mbta.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class A2UiParserTest {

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
}
