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
}
