package com.mbta.app.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

class WebMediaStoreTest {
    private val dir: File = Files.createTempDirectory("web_media").toFile()

    @Test
    fun data_주소를_파일로_저장하고_같은_내용은_같은_파일() {
        val store = WebMediaStore(dir)
        val saved = store.saveDataUrl("data:image/png;base64,aGVsbG8=")!!
        assertEquals(saved, store.saveDataUrl("data:image/png;base64,aGVsbG8="))
        assertEquals("hello", store.resolve(saved.removePrefix("file://"))?.readText())
    }

    @Test
    fun 폴더_밖은_읽지_않고_큰_것은_저장하지_않음() {
        val store = WebMediaStore(dir, maxFile = 3)
        assertNull(store.resolve(File(dir, "../x").path))
        assertNull(store.saveDataUrl("data:image/png;base64,aGVsbG8="))
    }

    @Test
    fun 원격_사본을_다시_읽음() {
        val store = WebMediaStore(dir)
        store.cache("https://x.test/a.png", byteArrayOf(1, 2))
        assertNotNull(store.cached("https://x.test/a.png"))
        assertNull(store.cached("https://x.test/b.png"))
    }
}
