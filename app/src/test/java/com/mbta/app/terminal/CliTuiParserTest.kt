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

    @Test
    fun extractTurnReply_스크롤백_링버퍼가_밀려도_이번턴_답변만_추출한다() {
        val before = buildString {
            for (i in 1..40) appendLine("이전 대화 줄 $i — 충분히 긴 과거 기록")
            appendLine("────────────────────────")
            appendLine("> ")
            appendLine("────────────────────────")
        }
        // 맨 위 5줄이 링 버퍼 밖으로 밀려나고 새 질문·답변이 뒤에 추가된 상황
        val after = buildString {
            for (i in 6..40) appendLine("이전 대화 줄 $i — 충분히 긴 과거 기록")
            appendLine("> 내 마지막 요청사항은?")
            appendLine("마지막 요청사항은 두 가지였습니다.")
            appendLine("────────────────────────")
            appendLine("> ")
            appendLine("────────────────────────")
        }
        val reply = CliTuiParser.extractTurnReply(before, after, "내 마지막 요청사항은?")
        assertEquals("마지막 요청사항은 두 가지였습니다.", reply)
    }

    @Test
    fun extractTurnReply_화면변화가_없으면_시작로고를_답으로_긁지_않는다() {
        val startup = listOf(
            "▄▀▀▄        Antigravity CLI 1.5.32",
            "▀▀▀▀▀▀       user@example.com",
            "▀▀▀▀▀▀▀▀      ~/mbta",
            "▄▀▀    ▀▀▄",
            "▄▀▀      ▀▀▄",
            "> "
        ).joinToString("\n")
        val reply = CliTuiParser.extractTurnReply(startup, startup, "요약해줘")
        assertEquals("", reply)
    }

    @Test
    fun isStillInInput_화살표와_꺽쇠_프롬프트를_모두_인식한다() {
        assertTrue(CliTuiParser.isStillInInput(listOf("> 버그있다 확인해봐"), "버그있다 확인해봐"))
        assertTrue(CliTuiParser.isStillInInput(listOf("› [Pasted text #1 +50 lines]"), "긴 글"))
        assertFalse(CliTuiParser.isStillInInput(listOf("> 버그있다 확인해봐", "확인했습니다.", "> "), "버그있다 확인해봐"))
    }

    @Test
    fun isPromptReady_agy_7점스피너와_esc_to_cancel_진행중에는_완료로_보지않는다() {
        val working = listOf(
            "⣽  0/4 steps · Inspect worklog and agy CLI behavior 24s",
            "⎿  ● Inspect worklog and agy CLI behavior",
            "○ Implement agy structured runner and TUI fixes",
            "> ",
            "esc to cancel                                              Gemini Neon · high"
        )
        assertFalse(CliTuiParser.isPromptReady(working))

        val escCancelOnly = listOf(
            "> ",
            "esc to cancel                                              Gemini Neon · high"
        )
        assertFalse(CliTuiParser.isPromptReady(escCancelOnly))

        val answeredMentioningPhrase = listOf(
            "진행 중에 esc to cancel 이 보이면 아직 작업 중입니다.",
            "> "
        )
        assertTrue(CliTuiParser.isPromptReady(answeredMentioningPhrase))
    }

    @Test
    fun parseSlashSuggestions_agy의_꺽쇠커서_자동완성도_추출한다() {
        val screen = listOf(
            "────────────────────────────────────────",
            "> /re",
            "────────────────────────────────────────",
            "> /resume          Browse and resume past conversations",
            "  /rename          Rename the current conversation",
            "  ↑/↓ Navigate · enter Select · tab Complete",
            "? for shortcuts                                         accept-edits"
        )
        val items = CliTuiParser.parseSlashSuggestions(screen, "/re")
        assertEquals(listOf("/resume", "/rename"), items.map { it.command })
        // 자동완성 드롭다운은 모달 오버레이로 오인하지 않음
        assertNull(CliTuiParser.detectInteractiveOverlay(screen))
    }

    @Test
    fun detectInteractiveOverlay_agy의_resume과_model_메뉴를_정확히_파싱한다() {
        val resumeLoading = listOf(
            "   CLI    Other   (tab to cycle)",
            "  Conversations",
            "  Loading conversations...",
            "Keyboard: ↑/↓ Navigate  ←/→ Page  enter Select  f2 Rename  f4 Delete  tab Switch Tab  esc Go back / Clear search"
        )
        val loadingOverlay = CliTuiParser.detectInteractiveOverlay(resumeLoading)
        assertNotNull(loadingOverlay)
        assertTrue(CliTuiParser.isOverlayLoading(loadingOverlay!!))

        val resumeLoaded = listOf(
            "   CLI    Other   (tab to cycle)",
            "  Conversations",
            "Type to search conversations...  (type title:<query> to filter by title)",
            "> Termux Screenshot Error Troubleshooting    52 steps      just now",
            "  Android Dangerous Permission Workaround   265 steps       15m ago",
            "  [1-2 of 16 items]",
            "Keyboard: ↑/↓ Navigate  ←/→ Page  enter Select  f2 Rename  f4 Delete  tab Switch Tab  esc Go back / Clear search"
        )
        val resumeOverlay = CliTuiParser.detectInteractiveOverlay(resumeLoaded)
        assertNotNull(resumeOverlay)
        assertFalse(CliTuiParser.isOverlayLoading(resumeOverlay!!))
        assertEquals(2, resumeOverlay.options.size)
        assertTrue(resumeOverlay.options[0].selected)
        assertEquals("Termux Screenshot Error Troubleshooting", resumeOverlay.options[0].label)

        val modelScreen = listOf(
            "Switch Model",
            "  Search:  ",
            "────────────────────",
            "> Gemini Neon       (current)",
            "  Gemini Carbon",
            "  Gemini Helium",
            "  Effort  ◂      ●━━━━━━━━━━◉──────────○──────────○      ▸",
            "    low      medium      high       xhigh",
            "Balanced speed and reasoning quality for most tasks",
            "Keyboard: ↑/↓ Navigate  ←/→ Effort  enter Select  esc Go Back"
        )
        val modelOverlay = CliTuiParser.detectInteractiveOverlay(modelScreen)
        assertNotNull(modelOverlay)
        assertEquals("Switch Model", modelOverlay!!.title)
        assertEquals(listOf("Gemini Neon", "Gemini Carbon", "Gemini Helium"), modelOverlay.options.map { it.label })
        assertTrue(modelOverlay.options[0].selected)
        assertEquals("(current)", modelOverlay.options[0].detail)
    }

    @Test
    fun stepsToOption_readsFolderTrustCursorFromTheScreen() {
        fun trust(vararg choices: String) = CliTuiParser.detectInteractiveOverlay(
            listOf("─".repeat(116), " Trust this folder?", "", " /data/user/0/시험", "",
                " Files here can run code without asking. Learn more: https://code.claude.com/docs/en/permissions", "",
                *choices, "", " enter to confirm · esc to cancel")
        )!!.options
        val yes = { opt: CliTuiParser.TuiMenuOption -> opt.label.startsWith("Yes") }
        // 방향키가 무시되어 선택이 "No" 에 남은 화면에서는 0 이 아니므로 Enter 를 누르지 않음
        assertEquals(1, CliTuiParser.stepsToOption(trust(" ❯ No, exit", "   Yes, I trust this folder"), yes))
        assertEquals(0, CliTuiParser.stepsToOption(trust("   No, exit", " ❯ Yes, I trust this folder"), yes))
        assertNull(CliTuiParser.stepsToOption(emptyList(), yes))
    }
}
