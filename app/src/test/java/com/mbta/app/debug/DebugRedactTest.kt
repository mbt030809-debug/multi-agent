package com.mbta.app.debug

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DebugRedactTest {
    @Test
    fun 토큰_키_쿠키_이메일을_가린다() {
        val raw = "github_pat_11ABCDEF_xyz sk-abcdef123456 Bearer abcdefgh12345678 cookie: sid=abc mbt@example.com AIzaSyA1234567890abcdefgh"
        val out = DebugRedact.scrub(raw)
        listOf("github_pat_", "sk-abc", "abcdefgh12345678", "sid=abc", "example.com", "AIzaSy").forEach { assertFalse(it, out.contains(it)) }
        assertTrue(out.contains("‹가림›"))
    }

    @Test
    fun 긴_암호문자열도_가린다() {
        assertFalse(DebugRedact.scrub("key " + "a1B2c3D4".repeat(5)).contains("a1B2c3D4a1B2"))
    }

    @Test
    fun 대화_글은_앞_글자와_길이만() {
        val p = DebugRedact.preview("안녕하세요 비밀 이야기를 길게 적었습니다", 4)
        assertTrue(p.startsWith("안녕하세"))
        assertTrue(p.endsWith("자)"))
        assertFalse(p.contains("비밀"))
    }

    @Test
    fun 앞_글자에_비밀이_있어도_가린다() {
        assertFalse(DebugRedact.preview("sk-abcdef123456789", 20).contains("abcdef123456"))
    }

    @Test
    fun line_은_한_줄로_줄이고_길이를_자른다() {
        assertEquals("a b c", DebugRedact.line("a\n b\t c"))
        // 긴 영숫자 덩어리는 비밀로 보아 가려지므로 공백이 섞인 보통 글로 자름을 확인
        assertEquals(5, DebugRedact.line("가나 다라 ".repeat(20), 5).length)
    }
}
