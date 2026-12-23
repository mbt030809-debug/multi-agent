package com.mbta.app.terminal

import com.termux.terminal.TerminalEmulator

/**
 * 실시간 인터랙티브 CLI TUI(Claude Code · Antigravity · OpenCode)의 VT100 가상 화면에서
 * 슬래시 자동완성 목록, 방향키 선택 메뉴(/config · /model · 도구 승인), 진행 상태, 답변 본문을
 * 추출해 MbtA 네이티브 앱 UI로 변환하는 순수 파서.
 */
object CliTuiParser {

    data class TuiSlashItem(
        val command: String,
        val description: String = ""
    )

    data class TuiMenuOption(
        val index: Int,
        val label: String,
        val detail: String = "",
        val selected: Boolean = false
    )

    data class TuiInteractiveOverlay(
        val title: String,
        val subtitle: String = "",
        val options: List<TuiMenuOption> = emptyList(),
        val footerHint: String = "",
        val rawLines: List<String> = emptyList()
    )

    /** 지금 선택된 항목에서 [isTarget] 항목까지의 칸 수(아래가 +). 항목이나 선택 표시가 화면에 없으면 null */
    internal fun stepsToOption(options: List<TuiMenuOption>, isTarget: (TuiMenuOption) -> Boolean): Int? {
        val target = options.indexOfFirst(isTarget)
        val current = options.indexOfFirst { it.selected }
        return if (target < 0 || current < 0) null else target - current
    }

    private val BRAILLE_SPINNERS = setOf(
        '⠋', '⠙', '⠹', '⠸', '⠼', '⠴', '⠦', '⠧', '⠇', '⠏',
        '⣾', '⣽', '⣻', '⢿', '⡿', '⣟', '⣯', '⣷'
    )
    private val STAR_SPINNERS = setOf('✶', '✻', '✽', '✢', '✳')
    private val SPINNER_CHARS = BRAILLE_SPINNERS + STAR_SPINNERS
    private val COMPLETED_SUMMARY_REGEX = Regex("^[✶✻✽✢✳·•]\\s+\\S+\\s+for\\s+\\d+[smh].*", RegexOption.IGNORE_CASE)
    private val CURSOR_PREFIXES = listOf("❯ ", "▸ ", "› ", "▶ ", "◉ ", "→ ", "> ")
    private val BOX_BORDER_REGEX = Regex("^[\\s╭╮╰╯─━═│┃┌┐└┘├┤┬┴┼]+$")
    private val BLOCK_ART_REGEX = Regex("^[\\s▀▄█▌▐░▒▓]+$")
    private val SLASH_ROW_REGEX = Regex("^[❯▸›▶>•\\s]*(/[a-zA-Z0-9._:-]+)(?:\\s{2,}|\\s+[-–—:]\\s+|\\s+)(.*)$")
    private val SLASH_ONLY_REGEX = Regex("^[❯▸›▶>•\\s]*(/[a-zA-Z0-9._:-]+)\\s*$")
    private val NUMBERED_OPTION_REGEX = Regex("^([❯▸›▶>\\s]*)(\\d+)\\.\\s+(.+)$")
    private val PAGINATION_REGEX = Regex("^\\[\\d+-\\d+\\s+of\\s+\\d+\\s+items\\]$", RegexOption.IGNORE_CASE)

    /** VT100 에뮬레이터의 현재 보이는 화면을 줄 목록으로 읽는다. */
    fun visibleScreenLines(emulator: TerminalEmulator?): List<String> {
        if (emulator == null) return emptyList()
        val cols = emulator.mColumns.coerceAtLeast(1)
        val rows = emulator.mRows.coerceAtLeast(1)
        val text = runCatching {
            emulator.screen.getSelectedText(0, 0, cols - 1, rows - 1)
        }.getOrDefault("")
        return text.replace("\r\n", "\n").split('\n').map { it.trimEnd() }
    }

    /** VT100 전체 스크롤백 + 화면 텍스트를 읽는다. */
    fun transcriptText(emulator: TerminalEmulator?): String {
        if (emulator == null) return ""
        return runCatching { emulator.screen.transcriptText }.getOrDefault("")
    }

    /** CLI가 `/` 입력 시 TUI 화면에 띄운 실시간 명령·스킬 자동완성 목록을 파싱한다. */
    fun parseSlashSuggestions(lines: List<String>, query: String): List<TuiSlashItem> {
        val q = query.trim().lowercase()
        val result = linkedMapOf<String, TuiSlashItem>()
        for (raw in lines) {
            val line = stripBoxSides(raw).trim()
            if (line.isBlank()) continue
            if (isChromeFooter(line)) continue
            // 사용자가 입력 중인 프롬프트 줄 자체(`❯ /co`)는 제외
            if (q.isNotBlank() && (line == "❯ $q" || line == "> $q" || line == q)) continue

            val m = SLASH_ROW_REGEX.find(line)
            if (m != null) {
                val cmd = m.groupValues[1].trim()
                val desc = m.groupValues[2].trim()
                if (cmd.length >= 2 && !cmd.contains("//") && !cmd.startsWith("/data/") && !cmd.startsWith("/sdcard/")) {
                    if (q.isBlank() || q == "/" || cmd.lowercase().contains(q) || desc.lowercase().contains(q.removePrefix("/"))) {
                        result.putIfAbsent(cmd, TuiSlashItem(cmd, desc))
                    }
                }
                continue
            }
            val mOnly = SLASH_ONLY_REGEX.find(line)
            if (mOnly != null) {
                val cmd = mOnly.groupValues[1].trim()
                if (cmd.length >= 2 && cmd.lowercase() != q && !cmd.contains("//") && !cmd.startsWith("/data/")) {
                    if (q.isBlank() || q == "/" || cmd.lowercase().contains(q)) {
                        result.putIfAbsent(cmd, TuiSlashItem(cmd, ""))
                    }
                }
            }
        }
        return result.values.toList()
    }

    /**
     * `/config`, `/model`, `/mcp`, `/permissions`, 신뢰 확인, 도구 실행 승인 등
     * 방향키·Enter·Esc로 조작하는 인터랙티브 TUI 화면을 감지해 네이티브 UI 모델로 변환한다.
     */
    fun detectInteractiveOverlay(lines: List<String>): TuiInteractiveOverlay? {
        val rawTrimmed = lines.map { it.trim() }
        if (hasInputBox(rawTrimmed)) return null
        // 인터랙티브 메뉴는 항상 화면 하단 푸터 힌트 위에 박스/구분선 블록으로 뜬다.
        // 위쪽 이전 대화 기록(● 답변, ❯ 이전 질문, ✳ 완료 요약, ⎿ 오류)이 메뉴로 오인되지 않도록 하단 블록만 잘라낸다.
        val footerRawIdx = rawTrimmed.indexOfLast { isFooterHint(stripBoxSides(it).trim()) }
        val scopedRaw = if (footerRawIdx >= 0) {
            // 푸터 힌트 위쪽에서 가장 가까운 박스 시작선/구분선까지를 모달 블록으로 한정
            var blockStart = (footerRawIdx - 22).coerceAtLeast(0)
            for (k in (footerRawIdx - 1) downTo blockStart) {
                val r = rawTrimmed[k]
                if (r.startsWith("╭") || r.startsWith("┌") || ((r.contains('─') || r.contains('━') || r.contains('═')) && r.length >= 30 && BOX_BORDER_REGEX.matches(r))) {
                    // 박스 하단선(╰/└)은 무시하고 상단/구분선에서만 끊음
                    if (!r.startsWith("╰") && !r.startsWith("└")) {
                        blockStart = k
                        break
                    }
                }
            }
            lines.subList(blockStart, (footerRawIdx + 1).coerceAtMost(lines.size))
        } else {
            lines.takeLast(20)
        }

        val cleaned = scopedRaw.map { stripBoxSides(it).trimEnd() }
        val nonBlank = cleaned.map { it.trim() }.filter { line ->
            line.isNotBlank() &&
                !BOX_BORDER_REGEX.matches(line) &&
                !isCompletedSummaryLine(line) &&
                !line.startsWith("● ") &&
                !line.startsWith("⏺ ") &&
                !line.startsWith("⎿") &&
                !isPromoBanner(line)
        }
        if (nonBlank.isEmpty()) return null

        val footerHint = nonBlank.lastOrNull { isFooterHint(it) }.orEmpty()
        // `/` 슬래시 자동완성 드롭다운의 하단 힌트는 모달 오버레이가 아님
        if (footerHint.contains("tab complete", ignoreCase = true)) return null

        bypassConsentOverlay(nonBlank, footerHint)?.let { return it }

        // 명확한 대화형 푸터 힌트가 없으면 일반 채팅 화면을 메뉴로 오인하지 않음 (단, 2개 이상 번호 선택지가 있으면 예외)
        val options = mutableListOf<TuiMenuOption>()
        var title = ""
        var subtitle = ""

        // 1) 번호형 선택지 (`❯ 1. Yes`, `  2. No`) 또는 커서형 메뉴 (`❯ Theme   Dark`, `  Auto-compact   true`)
        var hasSelectedCursor = false
        for (i in nonBlank.indices) {
            val line = nonBlank[i]
            if (line == footerHint || isChromeFooter(line)) continue

            val numMatch = NUMBERED_OPTION_REGEX.find(line)
            if (numMatch != null) {
                val prefix = numMatch.groupValues[1]
                val body = numMatch.groupValues[3].trim()
                val sel = CURSOR_PREFIXES.any { prefix.trimStart().startsWith(it.trim()) }
                if (sel) hasSelectedCursor = true
                val (lbl, det) = splitLabelDetail(body)
                options.add(TuiMenuOption(options.size, lbl, det, selected = sel))
                continue
            }

            if (footerHint.isBlank()) continue

            val cursorHit = CURSOR_PREFIXES.firstOrNull { line.startsWith(it) }
            if (cursorHit != null) {
                val rest = line.removePrefix(cursorHit).trim()
                // 일반 빈 입력 프롬프트(`❯` 또는 `❯ /...`)는 메뉴 항목이 아님
                if (rest.isNotBlank() && !rest.startsWith("/") && !isChromeFooter(rest)) {
                    hasSelectedCursor = true
                    val (lbl, det) = splitLabelDetail(rest)
                    options.add(TuiMenuOption(options.size, lbl, det, selected = true))
                    continue
                }
            } else if (options.isNotEmpty()) {
                // 목록 아래쪽 페이지 표시(`[1-10 of 16 items]`)나 Effort 슬라이더(`Effort ◂ ... ▸`)가 나오면 옵션 수집을 끝냄
                if (PAGINATION_REGEX.matches(line) ||
                    (line.contains('◂') && line.contains('▸')) ||
                    line.startsWith("Effort ") ||
                    line.startsWith("Keyboard:")
                ) {
                    break
                }
                // 이미 선택지가 시작된 뒤 이어지는 비선택 형제 행
                if (!line.startsWith("?") &&
                    !line.startsWith("Search:") &&
                    !line.startsWith("Type to search") &&
                    line.length <= 100 &&
                    !line.startsWith("Tip:")
                ) {
                    val (lbl, det) = splitLabelDetail(line)
                    options.add(TuiMenuOption(options.size, lbl, det, selected = false))
                    continue
                }
            }
        }

        // 선택지 앞쪽에서 제목/부제 추출 (프로모션 배너·하단 크롬 제외)
        if (options.isNotEmpty()) {
            val firstOptLabel = options.first().label
            val firstIdx = nonBlank.indexOfFirst { it.contains(firstOptLabel) }.coerceAtLeast(0)
            val headerLines = nonBlank.take(firstIdx)
                .filterNot {
                    isChromeFooter(it) || isPromoBanner(it) ||
                        it.startsWith("❯") || it.startsWith(">") ||
                        it.startsWith("Search:") || it.startsWith("Type to search") ||
                        it.startsWith("Keyboard:")
                }
                .takeLast(2)
            if (headerLines.size == 2 && headerLines[0].length > 40 && headerLines[1].length <= 32) {
                title = headerLines[1]
                subtitle = ""
            } else {
                title = headerLines.firstOrNull().orEmpty().ifBlank { "CLI 메뉴" }
                subtitle = headerLines.drop(1).firstOrNull().orEmpty()
            }
        }

        // 최소 기준: 푸터 힌트가 있거나 (번호 선택지 2개 이상 + 커서 선택)일 때만 오버레이로 판정
        if (options.size >= 2 && (hasSelectedCursor || footerHint.isNotBlank())) {
            return TuiInteractiveOverlay(
                title = title.ifBlank { "CLI 선택 메뉴" },
                subtitle = subtitle,
                options = options,
                footerHint = footerHint,
                rawLines = nonBlank.takeLast(24)
            )
        }
        // 옵션 파싱은 못 했지만 명확한 대화형 푸터 힌트(`Esc to cancel`, `Enter to confirm`)가 뜬 화면
        if (footerHint.isNotBlank() && nonBlank.size >= 2) {
            val bodyLines = nonBlank.filterNot { it == footerHint || isChromeFooter(it) || isPromoBanner(it) }.takeLast(14)
            if (bodyLines.isNotEmpty()) {
                return TuiInteractiveOverlay(
                    title = bodyLines.first().take(60),
                    subtitle = bodyLines.drop(1).firstOrNull().orEmpty().take(90),
                    options = options,
                    footerHint = footerHint,
                    rawLines = bodyLines
                )
            }
        }
        return null
    }

    /** 메뉴가 아직 목록을 불러오는 중인지 (`/resume` 의 `Loading conversations...` 등) */
    fun isOverlayLoading(overlay: TuiInteractiveOverlay): Boolean =
        overlay.options.isEmpty() && overlay.rawLines.any { it.contains("loading", ignoreCase = true) }

    /** 권한 건너뛰기 동의 창. 경고 글이 영어로 길어 무엇에 동의하는지 보이도록 제목을 따로 붙임 */
    private fun bypassConsentOverlay(lines: List<String>, footerHint: String): TuiInteractiveOverlay? {
        if (lines.none { it.contains("running in Bypass Permissions mode") }) return null
        val options = lines.mapNotNull { line ->
            val selected = CURSOR_PREFIXES.any { line.startsWith(it) }
            val label = CURSOR_PREFIXES.fold(line) { acc, p -> acc.removePrefix(p) }.trim()
            val number = NUMBERED_OPTION_REGEX.find(label)
            val text = number?.groupValues?.get(3)?.trim() ?: label
            if (text == "No, exit" || text == "Yes, I accept") text to selected else null
        }.mapIndexed { i, (text, selected) -> TuiMenuOption(i, text, selected = selected) }
        if (options.size != 2) return null
        return TuiInteractiveOverlay(
            title = "권한 건너뛰기 동의",
            subtitle = "Yes 를 고르면 Claude 가 명령을 묻지 않고 실행합니다",
            options = options,
            footerHint = footerHint,
            rawLines = lines.takeLast(24)
        )
    }

    /**
     * 대화 입력창(가로선 두 줄 사이의 `❯ 글`)이 떠 있는지. 실제 메뉴·질문창은 입력창 자리를 대신해 뜨므로,
     * 입력창이 있으면 화면의 번호 목록은 대화 글(내 글·AI 답)이지 선택지가 아니다.
     */
    private fun hasInputBox(trimmed: List<String>): Boolean {
        val rules = trimmed.indices.filter { isHorizontalRule(trimmed[it]) }
        if (rules.size < 2) return false
        val top = rules[rules.size - 2]
        val bottom = rules.last()
        val first = trimmed.subList(top + 1, bottom)
            .map { stripBoxSides(it).trim() }
            .firstOrNull { it.isNotEmpty() } ?: return false
        val isPrompt = first.startsWith("❯") || first == ">" || first.startsWith("> ")
        return isPrompt && trimmed.drop(bottom + 1).none { isFooterHint(it) }
    }

    private fun isHorizontalRule(line: String): Boolean =
        line.length >= 12 && ('─' in line || '━' in line) && BOX_BORDER_REGEX.matches(line)

    /** 메뉴·질문창 맨 아래의 조작 안내 줄(`Enter to select · Esc to cancel` 등) */
    private fun isFooterHint(line: String): Boolean {
        val low = line.lowercase()
        return ("esc" in low && ("cancel" in low || "close" in low || "back" in low || "exit" in low)) ||
            ("enter" in low && ("select" in low || "confirm" in low || "toggle" in low || "save" in low || "continue" in low)) ||
            ("↑" in line && "↓" in line) ||
            ("space" in low && "toggle" in low) ||
            ("tab" in low && ("switch" in low || "next" in low))
    }

    /** Claude Code 등의 완료 요약 줄(`✳ Churned for 3s · done 3:38 AM` 등)인지 판정한다. */
    fun isCompletedSummaryLine(line: String): Boolean {
        val t = line.trim()
        if (t.isEmpty()) return false
        return COMPLETED_SUMMARY_REGEX.matches(t) ||
            (t.firstOrNull() in STAR_SPINNERS && (t.contains("· done", ignoreCase = true) || t.contains(" for ", ignoreCase = true) && !t.contains("…") && !t.contains("...")))
    }

    /** 현재 실제로 응답 생성/도구 실행 중인 활성 스피너 줄인지 판정한다. */
    private fun isActiveWorkingLine(line: String): Boolean {
        val t = line.trim()
        if (t.isEmpty() || isCompletedSummaryLine(t)) return false
        val first = t.firstOrNull()
        if (first in BRAILLE_SPINNERS) return true
        // 답 본문에 같은 문구가 들어 있을 수 있으므로 상태줄 모양일 때만
        val status = t.trimStart('·', '*', ' ').lowercase()
        val low = t.lowercase()
        if (status.startsWith("esc to interrupt") || "(esc to interrupt" in low ||
            "· esc to interrupt" in low || low.endsWith("esc to interrupt)") ||
            status.startsWith("esc to cancel") || "(esc to cancel" in low ||
            "· esc to cancel" in low || low.endsWith("esc to cancel)")
        ) return true
        if (first in STAR_SPINNERS && (t.contains("…") || t.contains("...") || t.contains("ing", ignoreCase = true))) return true
        if (listOf("thinking…", "thinking...", "working…", "working...").any { status.startsWith(it) }) return true
        return false
    }

    /** CLI가 작업을 마치고 입력 프롬프트(`❯` / `>`)에서 대기 중인지 판정한다. */
    fun isPromptReady(lines: List<String>): Boolean {
        val tail = lines.map { stripBoxSides(it).trim() }
            .filter { it.isNotBlank() && !BOX_BORDER_REGEX.matches(it) }
            .takeLast(8)
        if (tail.isEmpty()) return false
        if (tail.any { isActiveWorkingLine(it) }) {
            return false
        }
        return tail.any { line ->
            line == "❯" || line.startsWith("❯ ") ||
                line == ">" || line.startsWith("> ") ||
                line == "›" || line.startsWith("› ") ||
                line.contains("? for shortcuts") ||
                line.contains("Type a message") ||
                line.contains("Ask anything") ||
                isCompletedSummaryLine(line)
        }
    }

    /** 화면의 마지막 입력 표시 줄에 보낸 글이 그대로 남아 있는지 (제출되지 않음) */
    fun isStillInInput(lines: List<String>, prompt: String): Boolean {
        val input = lines.map { stripBoxSides(it).trim() }.lastOrNull { isPromptLine(it) } ?: return false
        val typed = input.drop(1).trim()
        val head = prompt.trim().lineSequence().firstOrNull()?.trim().orEmpty().take(12)
        return typed.startsWith("[Pasted text") || (head.isNotEmpty() && typed.startsWith(head))
    }

    private fun isPromptLine(trimmed: String): Boolean =
        trimmed == "❯" || trimmed.startsWith("❯ ") ||
            trimmed == ">" || trimmed.startsWith("> ") ||
            trimmed == "›" || trimmed.startsWith("› ")

    /** 실행 중 화면에서 스피너·도구 호출 진행 줄을 뽑아낸다. */
    fun extractLiveStatus(lines: List<String>): List<String> {
        return lines.map { stripBoxSides(it).trim() }
            .filter { line ->
                line.isNotBlank() &&
                    !BOX_BORDER_REGEX.matches(line) &&
                    !isChromeFooter(line) &&
                    (line.firstOrNull() in SPINNER_CHARS ||
                        line.startsWith("● ") ||
                        line.startsWith("⏺ ") ||
                        line.startsWith("Read(") ||
                        line.startsWith("Edit(") ||
                        line.startsWith("Bash(") ||
                        line.startsWith("Write(") ||
                        line.startsWith("Grep(") ||
                        line.startsWith("Glob(") ||
                        "Thinking" in line ||
                        "Searching" in line)
            }
            .distinct()
            .takeLast(8)
    }

    /**
     * 전송 전/후 VT100 트랜스크립트를 비교해 이번 턴의 AI 답변 본문만 깔끔하게 추출한다.
     * 박스 테두리, 상태줄, 입력 프롬프트 에코, 스피너 잔여물을 제거한다.
     */
    fun extractTurnReply(beforeTranscript: String, afterTranscript: String, userPrompt: String): String {
        val beforeLines = beforeTranscript.replace("\r\n", "\n").lines()
        val afterLines = afterTranscript.replace("\r\n", "\n").lines()
        val promptLines = userPrompt.trim().lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val promptFirstLine = userPrompt.trim().lineSequence().firstOrNull()?.trim().orEmpty()
        val delta = findDeltaLines(beforeLines, afterLines, promptFirstLine)
        if (delta.isEmpty()) return ""

        val cleaned = mutableListOf<String>()
        var skippedPromptEcho = false

        for (raw in delta) {
            val line = stripBoxSides(raw).trimEnd()
            val trimmed = line.trim()
            if (trimmed.isEmpty()) {
                if (cleaned.isNotEmpty() && cleaned.last().isNotEmpty()) cleaned.add("")
                continue
            }
            if (BOX_BORDER_REGEX.matches(trimmed)) continue
            if (isChromeFooter(trimmed) || isPromoBanner(trimmed) || isCompletedSummaryLine(trimmed)) continue
            if (trimmed == "❯" || trimmed == ">" || trimmed == "›") continue
            if (trimmed.firstOrNull() in SPINNER_CHARS) continue
            // 사용자 입력 프롬프트 에코(`❯ ...` 또는 `> ...`)가 본문 시작 전에 나오면 건너뜀
            if (cleaned.isEmpty() && (trimmed.startsWith("❯ ") || trimmed.startsWith("> ") || trimmed.startsWith("› "))) {
                skippedPromptEcho = true
                continue
            }
            if (!skippedPromptEcho && promptFirstLine.isNotBlank() &&
                (trimmed == promptFirstLine || trimmed == "❯ $promptFirstLine" || trimmed == "> $promptFirstLine" || trimmed == "› $promptFirstLine")
            ) {
                skippedPromptEcho = true
                continue
            }
            if (cleaned.isEmpty() && trimmed in promptLines) {
                continue
            }
            // Claude Code 답변 마커 `⏺ ` / `● ` 정리
            val normalized = when {
                trimmed.startsWith("⏺ ") -> trimmed.removePrefix("⏺ ")
                trimmed.startsWith("● ") -> trimmed.removePrefix("● ")
                else -> line
            }
            cleaned.add(normalized)
        }

        // 앞뒤 빈 줄 제거
        while (cleaned.isNotEmpty() && cleaned.first().isBlank()) cleaned.removeAt(0)
        while (cleaned.isNotEmpty() && cleaned.last().isBlank()) cleaned.removeAt(cleaned.lastIndex)
        return cleaned.joinToString("\n").trim()
    }

    /**
     * 전송 전/후 트랜스크립트 줄 목록에서 새로 추가된 구간만 찾는다.
     * 링 버퍼(TRANSCRIPT_ROWS)가 차서 맨 윗줄이 밀려나도 이전 대화 끝부분을 앵커로 맞춰
     * 전체 스크롤백이 답변으로 쏟아지는 것을 막고, 변화가 없으면 빈 목록을 돌려준다.
     */
    internal fun findDeltaLines(
        beforeLines: List<String>,
        afterLines: List<String>,
        promptFirstLine: String = ""
    ): List<String> {
        if (afterLines.isEmpty()) return emptyList()
        if (beforeLines.isEmpty()) return afterLines

        var prefix = 0
        val maxCommon = minOf(beforeLines.size, afterLines.size)
        while (prefix < maxCommon && beforeLines[prefix] == afterLines[prefix]) {
            prefix++
        }
        if (prefix == beforeLines.size) {
            return afterLines.drop(prefix)
        }

        val beforeBody = trimTrailingInputChrome(beforeLines)
        if (beforeBody.isNotEmpty()) {
            val maxWindow = minOf(12, beforeBody.size)
            val minWindow = minOf(3, beforeBody.size)
            for (w in maxWindow downTo minWindow) {
                val anchor = beforeBody.subList(beforeBody.size - w, beforeBody.size)
                val hit = lastSublistIndex(afterLines, anchor)
                if (hit >= 0) {
                    return afterLines.drop(hit + w)
                }
            }
            val lastDistinct = beforeBody.lastOrNull { it.trim().length >= 12 }
            if (lastDistinct != null) {
                val hit = afterLines.indexOfLast { it == lastDistinct }
                if (hit >= 0) return afterLines.drop(hit + 1)
            }
        }

        if (prefix > 0) return afterLines.drop(prefix)
        if (promptFirstLine.isNotBlank()) {
            val echoIdx = afterLines.indexOfLast { raw ->
                val t = stripBoxSides(raw).trim()
                t == promptFirstLine || t == "❯ $promptFirstLine" || t == "> $promptFirstLine" || t == "› $promptFirstLine"
            }
            if (echoIdx >= 0) return afterLines.drop(echoIdx + 1)
        }
        return afterLines
    }

    private fun trimTrailingInputChrome(lines: List<String>): List<String> {
        var end = lines.size
        while (end > 0) {
            val t = stripBoxSides(lines[end - 1]).trim()
            val skippable = t.isEmpty() ||
                BOX_BORDER_REGEX.matches(t) ||
                isChromeFooter(t) ||
                t == "❯" || t == ">" || t == "›"
            if (!skippable) break
            end--
        }
        return lines.subList(0, end)
    }

    private fun lastSublistIndex(haystack: List<String>, needle: List<String>): Int {
        if (needle.isEmpty() || needle.size > haystack.size) return -1
        outer@ for (start in (haystack.size - needle.size) downTo 0) {
            for (j in needle.indices) {
                if (haystack[start + j] != needle[j]) continue@outer
            }
            return start
        }
        return -1
    }

    private fun stripBoxSides(line: String): String {
        var s = line.trim()
        if (s.startsWith("│") || s.startsWith("┃")) s = s.drop(1)
        if (s.endsWith("│") || s.endsWith("┃")) s = s.dropLast(1)
        return s
    }

    private fun isPromoBanner(trimmed: String): Boolean {
        val low = trimmed.lowercase()
        return low.contains("talk with claude out loud") ||
            low.contains("/voice call") ||
            low.startsWith("tip:") ||
            low.startsWith("update available") ||
            low.startsWith("claude code v") ||
            low.contains("antigravity cli") ||
            (trimmed.any { it in "▀▄█▌▐░▒▓" } && BLOCK_ART_REGEX.matches(trimmed))
    }

    private fun isChromeFooter(trimmed: String): Boolean {
        val low = trimmed.lowercase()
        return low.contains("? for shortcuts") ||
            low.contains("shift+tab") ||
            low.contains("ctrl+c to") ||
            low.contains("bypass permissions") ||
            low.contains("accept edits on") ||
            low.contains("plan mode on") ||
            low.startsWith("esc to interrupt") ||
            low.startsWith("esc to cancel") ||
            low.matches(Regex("^\\d+%\\s+context.*")) ||
            low.matches(Regex("^cost:\\s*\\$.*"))
    }

    private fun splitLabelDetail(text: String): Pair<String, String> {
        val parts = text.split(Regex("\\s{2,}"), limit = 2)
        return if (parts.size == 2) parts[0].trim() to parts[1].trim() else text.trim() to ""
    }

}
