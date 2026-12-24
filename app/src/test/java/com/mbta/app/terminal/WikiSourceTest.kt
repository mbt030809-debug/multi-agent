package com.mbta.app.terminal

import java.io.File
import java.nio.file.Files
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    private val source = "raw/imports/20261224-180000-a.md"

    @Test
    fun countFactsCountsOnlyFactLinesWithThisSource() {
        val page = """
            # 페이지
            - [f1] 가 | 출처: $source | 2026-12-24~
            - [f2] ~~나~~ | 출처: $source (3쪽) | 2026-12-24~2026-12-24 | 대체: f3
            - [f3] $source 를 넣음 | 출처: 대화 | 2026-12-24~
            - [f4] 다 | 출처: raw/imports/20261224-180000-a-2.md | 2026-12-24~
            원문은 $source 에 있음
        """.trimIndent()
        assertEquals(2, WikiIngest.countFacts(page, source))
        assertEquals(0, WikiIngest.countFacts("", source))
    }

    @Test
    fun savedCountReadsAllPagesButNotHiddenFolders() {
        val top = Files.createTempDirectory("wiki").toFile()
        try {
            val wiki = File(top, "wiki")
            val fact = "- [f1] 가 | 출처: $source | 2026-12-24~\n"
            listOf("a.md", "projects/b.md", ".git/c.md", "d.txt").forEach {
                File(wiki, it).apply { parentFile!!.mkdirs() }.writeText(fact)
            }
            assertEquals(2, WikiIngest.savedCount(wiki, source))
            assertEquals(0, WikiIngest.savedCount(wiki, "raw/imports/none.md"))
            assertNull(WikiIngest.savedCount(File(top, "none"), source))
            assertEquals(File(top, source).absoluteFile, WikiIngest.savedFile(wiki, source))
        } finally {
            top.deleteRecursively()
        }
    }

    @Test
    fun countNoteTellsZeroAndUnknownApart() {
        assertEquals("새로 저장한 사실이 없습니다", WikiIngest.countNote(0))
        assertEquals("새 사실 3건을 저장했습니다", WikiIngest.countNote(3))
        assertEquals("저장한 건수를 확인하지 못했습니다", WikiIngest.countNote(null))
    }

    @Test
    fun onlyUtf8TextAndRealPdfAreReadable() {
        val cp949 = byteArrayOf(0xB0.toByte(), 0xA1.toByte())
        assertTrue(WikiIngest.isReadable("a.md", "가나다".toByteArray()))
        assertFalse(WikiIngest.isReadable("a.md", cp949))
        assertTrue(WikiIngest.isReadable("a.pdf", "%PDF-1.7\n".toByteArray() + cp949))
        assertFalse(WikiIngest.isReadable("a.txt", "%PDF-1.7\n".toByteArray() + cp949))
    }

    @Test
    fun serverArgsCarrySource() {
        assertEquals(listOf("cli.py", "--wiki-mcp"), WikiLocal.serverArgs("cli.py"))
        assertEquals(listOf("cli.py", "--wiki-mcp", "--source", "raw/imports/a.md"), WikiLocal.serverArgs("cli.py", "raw/imports/a.md"))
    }
}
