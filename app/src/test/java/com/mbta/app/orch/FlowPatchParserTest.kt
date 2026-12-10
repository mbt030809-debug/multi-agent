package com.mbta.app.orch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlowPatchParserTest {
    @Test
    fun `chart 의 바꿀 것을 읽는다`() {
        val patch = FlowPatchParser.parse(
            """```json
{"chart":{"add":[{"id":"s1","title":"분석","done":true},{"id":"s2","title":"수정","after":["s1"]}],"rename":[{"id":"s1","title":"원인"}]},"assignments":[]}
```"""
        )
        assertEquals(listOf("s1", "s2"), patch.add.map { it.id })
        assertEquals(listOf("s1"), patch.add[1].after)
        assertEquals("원인", patch.rename["s1"])
    }

    @Test
    fun `chart 가 없거나 깨지면 바꾸지 않는다`() {
        assertTrue(FlowPatchParser.parse("그냥 답변").isEmpty)
        assertTrue(FlowPatchParser.parse("""{"chart":"x","assignments":[]}""").isEmpty)
    }
}
