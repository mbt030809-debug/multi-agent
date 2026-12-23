package com.mbta.app.terminal

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WikiSourceTest {
    private fun body(path: String) = JsonObject(mapOf("path" to JsonPrimitive(path)))

    @Test
    fun savedPathNeedsSuccessAndRawPath() {
        assertEquals("raw/imports/a.md", WikiIngest.savedPath(200, body("raw/imports/a.md")))
        assertNull(WikiIngest.savedPath(400, body("raw/imports/a.md")))
        assertNull(WikiIngest.savedPath(200, body("a.md")))
        assertNull(WikiIngest.savedPath(200, null))
    }

    @Test
    fun serverArgsCarrySource() {
        assertEquals(listOf("cli.py", "--wiki-mcp"), WikiLocal.serverArgs("cli.py"))
        assertEquals(listOf("cli.py", "--wiki-mcp", "--source", "raw/imports/a.md"), WikiLocal.serverArgs("cli.py", "raw/imports/a.md"))
    }
}
