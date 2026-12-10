package com.mbta.app.model

import org.junit.Assert.assertEquals
import org.junit.Test

class OrchSubNumbersTest {
    private fun s(id: String, dir: String, at: Long, main: Boolean = false) =
        AgentSession(id = id, title = id, workDir = dir, createdAt = at, isFolderMain = main)

    @Test
    fun `메인을 빼고 만든 순서대로 1부터 매긴다`() {
        val list = listOf(s("c", "/f/a", 30), s("m", "/f/a", 5, main = true), s("a", "/f/a", 10), s("x", "/f/b", 1), s("b", "/f/a", 20))
        assertEquals(mapOf("a" to 1, "b" to 2, "c" to 3), folderSubNumbers(list, "/f/a"))
    }

    @Test
    fun `목록 순서를 바꿔도 번호는 그대로이고 같은 시각이면 id 순이다`() {
        val list = listOf(s("b", "/f/a", 10), s("a", "/f/a", 10), s("c", "/f/a/", 5))
        val expected = mapOf("c" to 1, "a" to 2, "b" to 3)
        assertEquals(expected, folderSubNumbers(list, "/f/a/"))
        assertEquals(expected, folderSubNumbers(list.reversed(), "/f/a"))
    }

    @Test
    fun `폴더가 비면 번호가 없다`() {
        assertEquals(emptyMap<String, Int>(), folderSubNumbers(listOf(s("a", "", 1)), ""))
    }
}
