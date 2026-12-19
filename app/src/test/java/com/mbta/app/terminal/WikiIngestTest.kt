package com.mbta.app.terminal

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Test

class WikiIngestTest {

    private fun zip(vararg parts: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            parts.forEach { (name, body) -> z.putNextEntry(ZipEntry(name)); z.write(body.toByteArray()); z.closeEntry() }
        }
        return out.toByteArray()
    }

    @Test
    fun officeText_readsSlidesInNumberOrder() {
        val bytes = zip(
            "ppt/slides/slide10.xml" to "<a:p><a:t>열째</a:t></a:p>",
            "ppt/slides/slide2.xml" to "<a:p><a:t>둘째 &amp; 끝</a:t></a:p>",
            "ppt/notes.xml" to "<a:t>무시</a:t>"
        )
        assertEquals("둘째 & 끝\n\n열째", WikiIngest.officeText("pptx", bytes.inputStream()))
    }

    @Test
    fun officeText_splitsDocxParagraphs() {
        val bytes = zip("word/document.xml" to "<w:p><w:t>첫</w:t></w:p><w:p><w:t>둘</w:t></w:p>")
        assertEquals("첫\n둘", WikiIngest.officeText("docx", bytes.inputStream()))
    }
}
