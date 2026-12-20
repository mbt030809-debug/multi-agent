package com.mbta.app.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class TerminalManagerTest {

    @Test
    fun safeUploadName_공백과_특수문자를_안전하게_바꾸고_확장자를_보정한다() {
        assertEquals("내_사진_1.png", TerminalManager.safeUploadName("내 사진 1.png", "image/png"))
        assertEquals("IMG_001.jpg", TerminalManager.safeUploadName("IMG_001", "image/jpeg"))
        assertEquals("photo.webp", TerminalManager.safeUploadName(null, "image/webp"))
        assertEquals("file.pdf", TerminalManager.safeUploadName("   ", "application/pdf"))
        assertEquals("screenshot.png", TerminalManager.safeUploadName("screenshot.", "image/png"))
    }

    @Test
    fun safeUploadName_셸_메타문자와_경로구분자를_제거한다() {
        val out = TerminalManager.safeUploadName("../$(rm -rf);a&b.jpg", "image/jpeg")
        assertFalse(out.contains('/'))
        assertFalse(out.contains(' '))
        assertFalse(out.contains('$'))
        assertFalse(out.contains(';'))
        assertFalse(out.contains('&'))
        assertEquals("rm_-rf__a_b.jpg", out)
    }
}
