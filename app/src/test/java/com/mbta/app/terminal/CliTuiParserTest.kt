package com.mbta.app.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CliTuiParserTest {

    @Test
    fun parseSlashSuggestions_extractsLiveCommandsAndSkills() {
        val screen = listOf(
            "❯ /co",
            "  /config        Open settings and configuration menu",
            "  /compact       Compact conversation context",
            "  /cost          Show token usage and cost",
            "? for shortcuts"
        )
        val items = CliTuiParser.parseSlashSuggestions(screen, "/co")
        assertEquals(3, items.size)
        assertEquals("/config", items[0].command)
        assertEquals("Open settings and configuration menu", items[0].description)
        assertEquals("/compact", items[1].command)
    }

    @Test
    fun detectInteractiveOverlay_parsesConfigArrowMenu() {
        val screen = listOf(
            "╭──────────────────────────────────────────╮",
            "│ Settings                                 │",
            "│ Configure Claude Code preferences        │",
            "│                                          │",
            "│ ❯ Auto-compact enabled    true           │",
            "│   Show tips               false          │",
            "│   Theme                   Dark           │",
            "│                                          │",
            "│ ↑/↓ to navigate · Enter to toggle · Esc to close │",
            "╰──────────────────────────────────────────╯"
        )
        val overlay = CliTuiParser.detectInteractiveOverlay(screen)
        assertNotNull(overlay)
        assertEquals("Settings", overlay!!.title)
        assertEquals(3, overlay.options.size)
        assertTrue(overlay.options[0].selected)
        assertEquals("Auto-compact enabled", overlay.options[0].label)
        assertEquals("true", overlay.options[0].detail)
    }

    @Test
    fun isStillInInput_onlyLooksAtLastPromptLine() {
        assertTrue(CliTuiParser.isStillInInput(listOf("❯ 연결 켰어, 시험해줘"), "연결 켰어, 시험해줘"))
        assertFalse(CliTuiParser.isStillInInput(listOf("❯ 연결 켰어, 시험해줘", "● 답", "❯"), "연결 켰어, 시험해줘"))
    }

    @Test
    fun hasMessage_ignoresStartupRecords() {
        assertFalse(ClaudeTranscript.hasMessage(listOf("""{"type":"mode"}""", """{"type":"user","isMeta":true}""")))
        assertTrue(ClaudeTranscript.hasMessage(listOf("""{"type":"user","message":{"content":"안녕"}}""")))
    }

    @Test
    fun extractTurnReply_stripsChromeAndPromptEcho() {
        val before = "╭──────╮\n│ ❯    │\n╰──────╯"
        val after = before + "\n❯ 안녕\n⠋ Thinking...\n⏺ 안녕하세요! 무엇을 도와드릴까요?\n? for shortcuts\n❯ "
        val reply = CliTuiParser.extractTurnReply(before, after, "안녕")
        assertEquals("안녕하세요! 무엇을 도와드릴까요?", reply)
    }

    @Test
    fun isPromptReady_ignoresCompletedTurnSummaryLine() {
        val doneScreen = listOf(
            "● ㅎㅇ 👋 mbta 작업 준비됐어요. 뭐 할까요?",
            "",
            "✳ Churned for 3s · done 3:38 AM",
            "❯ ",
            "? for shortcuts"
        )
        assertTrue(CliTuiParser.isPromptReady(doneScreen))

        val workingScreen = listOf(
            "✳ Churning… (esc to interrupt)",
            "❯ "
        )
        assertFalse(CliTuiParser.isPromptReady(workingScreen))
    }

    @Test
    fun detectInteractiveOverlay_ignoresVoiceCallPromoBannerAboveModelPicker() {
        val screen = listOf(
            "  ┃ Talk with Claude out loud · /voice call",
            "  Select model",
            "  ❯ 1. Default (recommended)",
            "    2. Sonnet",
            "    3. Opus",
            "  Enter to confirm · Esc to exit"
        )
        val overlay = CliTuiParser.detectInteractiveOverlay(screen)
        assertNotNull(overlay)
        assertEquals("Select model", overlay!!.title)
        assertEquals(3, overlay.options.size)
    }

    @Test
    fun detectInteractiveOverlay_doesNotMistakeChatHistoryForMenu() {
        val chatScreen = listOf(
            "❯ ㅎㅇ",
            "● 안녕하세요! 무엇을 도와드릴까요?",
            "✳ Sautéed for 1s · done 4:31 AM",
            "  ⎿ Voice mode needs SoX to record.",
            "❯ ",
            "? for shortcuts"
        )
        assertNull(CliTuiParser.detectInteractiveOverlay(chatScreen))
    }

    private val rule = "─".repeat(40)

    @Test
    fun detectInteractiveOverlay_doesNotMistakeNumberedMessageForMenu() {
        val screen = listOf(
            "  4. 삭제는 문서 4번 목록이 대상입니다. 브릿지와 별개라 남겨 뒀습니다.",
            "❯ 1. 저장소 경로 안내를 없애라는 뜻",
            "  2. 둘 다 띄워",
            "  3. 자동으로 저장되도록",
            "✻ Thinking… (esc to interrupt)",
            rule,
            "❯ ",
            rule,
            "  ? for shortcuts"
        )
        assertNull(CliTuiParser.detectInteractiveOverlay(screen))
    }

    @Test
    fun detectInteractiveOverlay_doesNotMistakeTypedNumberedTextForMenu() {
        val screen = listOf(
            rule,
            "❯ 1. 둘 다 띄워",
            "  2. 응",
            rule,
            "  ? for shortcuts"
        )
        assertNull(CliTuiParser.detectInteractiveOverlay(screen))
    }

    @Test
    fun detectInteractiveOverlay_stillFindsPermissionPromptBelowNumberedMessage() {
        val screen = listOf(
            "❯ 1. 첫째",
            "  2. 둘째",
            rule,
            "  Bash command",
            "  Do you want to proceed?",
            "  ❯ 1. Yes",
            "    2. No",
            "  Esc to cancel"
        )
        val overlay = CliTuiParser.detectInteractiveOverlay(screen)
        assertNotNull(overlay)
        assertEquals(2, overlay!!.options.size)
    }

    @Test
    fun detectInteractiveOverlay_namesBypassPermissionConsent() {
        val screen = listOf(
            rule,
            "  WARNING: Claude Code running in Bypass Permissions mode",
            "  In Bypass Permissions mode, Claude Code will not ask for your approval before running commands.",
            "  By proceeding, you accept all responsibility for actions taken.",
            "  https://code.claude.com/docs/en/security",
            "  ❯ No, exit",
            "    Yes, I accept",
            "  Enter to confirm · Esc to cancel"
        )
        val overlay = CliTuiParser.detectInteractiveOverlay(screen)
        assertNotNull(overlay)
        assertEquals("권한 건너뛰기 동의", overlay!!.title)
        assertEquals(listOf("No, exit", "Yes, I accept"), overlay.options.map { it.label })
        assertTrue(overlay.options[0].selected)
    }

    @Test
    fun isPromptReady_ignoresWorkingPhrasesInsideAnswerText() {
        val answered = listOf(
            "⏺ 화면에 Thinking… 이나 esc to interrupt 가 보이면 작업 중입니다.",
            rule,
            "❯ ",
            rule,
            "  ? for shortcuts"
        )
        assertTrue(CliTuiParser.isPromptReady(answered))

        val working = listOf(
            "· Thinking…",
            rule,
            "❯ ",
            rule,
            "  ⏵⏵ accept edits on (shift+tab to cycle) · esc to interrupt"
        )
        assertFalse(CliTuiParser.isPromptReady(working))
    }
}
