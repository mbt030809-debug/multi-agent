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

    @Test
    fun extraKeySequence_기본키와_SHIFT_ALT_CTRL_조합을_정확히_반환한다() {
        assertEquals("\u001B", TerminalManager.extraKeySequence("ESC"))
        assertEquals("\t", TerminalManager.extraKeySequence("TAB"))
        assertEquals("\u001B[Z", TerminalManager.extraKeySequence("TAB", shift = true))
        assertEquals("\r", TerminalManager.extraKeySequence("ENTER"))
        assertEquals("\n", TerminalManager.extraKeySequence("ENTER", shift = true))
        assertEquals("\u001B\r", TerminalManager.extraKeySequence("ENTER", alt = true))
        assertEquals("\u001B[A", TerminalManager.extraKeySequence("UP"))
        assertEquals("\u001B[B", TerminalManager.extraKeySequence("DOWN"))
        assertEquals("\u001B[C", TerminalManager.extraKeySequence("RIGHT"))
        assertEquals("\u001B[D", TerminalManager.extraKeySequence("LEFT"))
        assertEquals("\u001B[1;2A", TerminalManager.extraKeySequence("UP", shift = true))
        assertEquals("\u001B[1;2B", TerminalManager.extraKeySequence("DOWN", shift = true))
        assertEquals("\u001B[1;5D", TerminalManager.extraKeySequence("LEFT", ctrl = true))
        assertEquals("\u001B[1;6C", TerminalManager.extraKeySequence("RIGHT", ctrl = true, shift = true))
    }

    @Test
    fun preservedTopRow_맨아래면_자동스크롤하고_위로_올린_상태면_읽던_위치를_유지한다() {
        assertEquals(0, TerminalManager.preservedTopRow(prevTopRow = 0, scrollShift = 5, activeTranscriptRows = 100))
        assertEquals(-30, TerminalManager.preservedTopRow(prevTopRow = -30, scrollShift = 0, activeTranscriptRows = 100))
        assertEquals(-34, TerminalManager.preservedTopRow(prevTopRow = -30, scrollShift = 4, activeTranscriptRows = 104))
        assertEquals(-200, TerminalManager.preservedTopRow(prevTopRow = -198, scrollShift = 5, activeTranscriptRows = 200))
        assertEquals(0, TerminalManager.preservedTopRow(prevTopRow = -10, scrollShift = 0, activeTranscriptRows = 0))
    }

    @Test
    fun clampFontSizeSp_범위와_비정상값을_안전하게_보정한다() {
        assertEquals(TerminalManager.MIN_FONT_SIZE_SP, TerminalManager.clampFontSizeSp(5f), 0.001f)
        assertEquals(TerminalManager.MAX_FONT_SIZE_SP, TerminalManager.clampFontSizeSp(40f), 0.001f)
        assertEquals(13.5f, TerminalManager.clampFontSizeSp(13.5f), 0.001f)
        assertEquals(TerminalManager.DEFAULT_FONT_SIZE_SP, TerminalManager.clampFontSizeSp(Float.NaN), 0.001f)
        assertEquals(TerminalManager.DEFAULT_FONT_SIZE_SP, TerminalManager.clampFontSizeSp(Float.POSITIVE_INFINITY), 0.001f)
    }

    @Test
    fun stableTerminalHeightPx_키보드_열림닫힘에도_측정_높이를_고정하고_회전시만_갱신한다() {
        // 키보드 닫힘: 가시 높이 그대로
        assertEquals(1500, TerminalManager.stableTerminalHeightPx(1500, 0, 1248, 1248, 1500))
        // 키보드 열리는 중 / 다 열림: 가로 폭 같으면 기준 높이 1500 유지 (SIGWINCH 방지)
        assertEquals(1500, TerminalManager.stableTerminalHeightPx(1200, 300, 1248, 1248, 1500))
        assertEquals(1500, TerminalManager.stableTerminalHeightPx(800, 700, 1248, 1248, 1500))
        // 키보드 열린 채 처음 진입 (기준 없음): vis + ime 사용
        assertEquals(1500, TerminalManager.stableTerminalHeightPx(800, 700, 1248, 0, 0))
        // 화면 회전으로 가로 폭 변경: 새 크기 반영
        assertEquals(900, TerminalManager.stableTerminalHeightPx(400, 500, 1972, 1248, 1500))
    }

    @Test
    fun imeShiftPx_커서가_위에_있으면_0이고_아래로_내려가면_키보드_위로_이동한다() {
        // 키보드 닫힘
        assertEquals(0, TerminalManager.imeShiftPx(1500, 1500, cursorRow = 35, totalRows = 40))
        // 커서가 상단(row 1): 가시 높이 800 안이라 이동 불필요
        assertEquals(0, TerminalManager.imeShiftPx(1500, 800, cursorRow = 1, totalRows = 40))
        // 커서가 하단 근처(row 35, tailMargin=4 -> row 40까지 보임 -> 1500 - 800 = 700)
        assertEquals(700, TerminalManager.imeShiftPx(1500, 800, cursorRow = 35, totalRows = 40))
        // 커서가 중간(row 22, tailMargin=4 -> 27/40 * 1500 = 1012 -> 1012 - 800 = 212)
        assertEquals(212, TerminalManager.imeShiftPx(1500, 800, cursorRow = 22, totalRows = 40))
    }
}
