package com.mbta.app.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream

class HttpReadTest {
    @Test
    fun 한글_본문은_Content_Length_바이트만큼_읽는다() {
        val body = """{"text":"안녕하세요 화면"}"""
        val bytes = body.toByteArray(Charsets.UTF_8)
        val raw = "POST /type HTTP/1.1\r\nContent-Length: ${bytes.size}\r\n\r\n".toByteArray(Charsets.UTF_8) + bytes
        val input = BufferedInputStream(ByteArrayInputStream(raw))
        assertEquals("POST /type HTTP/1.1", readHttpLine(input))
        assertEquals("Content-Length: ${bytes.size}", readHttpLine(input))
        assertEquals("", readHttpLine(input))
        assertEquals(body, readHttpBody(input, bytes.size))
        assertNull(readHttpLine(input))
    }

    @Test
    fun 본문이_짧게_끊기면_읽은_만큼() {
        val input = ByteArrayInputStream("abc".toByteArray())
        assertEquals("abc", readHttpBody(input, 10))
    }
}
