package com.mbta.app.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
    fun extractTurnReply_stripsChromeAndPromptEcho() {
        val before = "╭──────╮\n│ ❯    │\n╰──────╯"
        val after = before + "\n❯ 안녕\n⠋ Thinking...\n⏺ 안녕하세요! 무엇을 도와드릴까요?\n? for shortcuts\n❯ "
        val reply = CliTuiParser.extractTurnReply(before, after, "안녕")
        assertEquals("안녕하세요! 무엇을 도와드릴까요?", reply)
    }
}
