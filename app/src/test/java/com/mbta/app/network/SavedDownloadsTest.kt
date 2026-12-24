package com.mbta.app.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SavedDownloadsTest {

    private val one = SavedDownload(5L, "content://media/external/downloads/7", "application/pdf", "Download/표 1.pdf")

    @Test
    fun 받은_기록은_저장했다_읽어도_같음() {
        assertEquals(one, SavedDownloads.decode(one.encode()))
        listOf(null, "", "5\ncontent://a", "x\ncontent://a\nm\nl", "5\n\nm\nl").forEach { assertEquals(null, SavedDownloads.decode(it)) }
    }

    @Test
    fun 키에_주소를_남기지_않고_주소마다_다름() {
        val a = SavedDownloads.key("https://a.example/f.pdf?token=abc")
        assertFalse(a.contains("abc") && a.contains("example"))
        assertEquals(64, a.length)
        assertFalse(a == SavedDownloads.key("https://a.example/f.pdf?token=abd"))
    }

    @Test
    fun 한도를_넘으면_깨진_기록과_오래된_기록부터_지움() {
        val all = mapOf("new" to one.copy(at = 9).encode(), "broken" to "?", "old" to one.copy(at = 1).encode())
        assertEquals(listOf("broken", "old"), SavedDownloads.overflow(all, 1))
        assertEquals(emptyList<String>(), SavedDownloads.overflow(all, 3))
    }
}
