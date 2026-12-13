package com.mbta.app.chat

/** 진행 중인 작업 로그(중간 사고과정)를 접기/펼치기 위해 분리한 결과 */
data class ProgressLogSection(
    val prefixText: String,
    val logLines: List<String>,
    val lastSummary: String
)

/** 사용자 메시지에 포함된 첨부 항목 (이름·경로·크기·썸네일) */
data class AttachmentEntry(
    val name: String,
    val path: String = "",
    val size: Long = 0L,
    val thumbPath: String = "",
    val failed: Boolean = false,
    val mime: String = "",
    val rawBlock: String = ""
)

/** 사용자 메시지에서 첨부 블록을 분리한 결과 */
data class ParsedUserMessage(
    val bodyText: String,
    val attachments: List<AttachmentEntry>
)

object CollapsibleMessageParser {
    private const val PROGRESS_HEADER = "⏳ 작업 진행 로그:"
    private val sentenceSplitRegex = Regex("(?<=[.!?。])\\s+")

    private val inlineTextAttRegex = Regex("""(?:\r?\n)*\[📎 첨부:\s*([^\]]+)\]\r?\n```[\s\S]*?```""")
    private val pathAttRegex = Regex("""(?:\r?\n)*\[📎 첨부:\s*([^\]]+)\]\r?\n경로:\s*([^\r\n]+)""")
    private val failedAttRegex = Regex("""(?:\r?\n)*\[📎 첨부 실패:\s*([^\]]+)\]""")

    /**
     * `⏳ 작업 진행 로그:` 블록이 있으면 앞부분, 로그 줄 목록, 접혔을 때 보여줄 마지막 문장을 반환.
     * 진행 로그가 없거나 로그 줄이 비어 있으면 null.
     */
    fun parseProgressLog(text: String): ProgressLogSection? {
        val idx = when {
            text.startsWith(PROGRESS_HEADER) -> 0
            else -> {
                val marker = "\n\n$PROGRESS_HEADER"
                val pos = text.indexOf(marker)
                if (pos >= 0) pos + 2 else -1
            }
        }
        if (idx < 0) return null

        val prefix = text.substring(0, idx).trim()
        val afterHeader = text.substring(idx + PROGRESS_HEADER.length)
        val lines = afterHeader.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null

        return ProgressLogSection(
            prefixText = prefix,
            logLines = lines,
            lastSummary = extractLastSummary(lines.last())
        )
    }

    internal fun extractLastSummary(lastLine: String): String {
        val trimmed = lastLine.trim()
        if (!trimmed.startsWith("💬 ")) return trimmed
        val body = trimmed.removePrefix("💬 ").trim()
        if (body.isEmpty()) return trimmed
        val lastSentence = body.split(sentenceSplitRegex)
            .map { it.trim() }
            .lastOrNull { it.isNotEmpty() }
            ?: body
        return "💬 $lastSentence"
    }

    /**
     * 사용자 메시지 본문(ATT 마커 제거 후)에서 `[📎 첨부: ...]` / `경로: ...` 블록을 추출해
     * 본문 텍스트와 첨부 목록으로 분리하고, `<<ATT>>` 메타데이터(크기·썸네일)와 병합한다.
     */
    fun parseUserMessageAttachments(
        textWithoutMarker: String,
        meta: List<AttachmentEntry> = emptyList()
    ): ParsedUserMessage {
        val extracted = mutableListOf<AttachmentEntry>()
        var remaining = textWithoutMarker

        // 1) 인라인 텍스트 첨부 블록 제거
        remaining = inlineTextAttRegex.replace(remaining) { m ->
            extracted.add(
                AttachmentEntry(
                    name = m.groupValues[1].trim(),
                    rawBlock = m.value.trimStart('\r', '\n')
                )
            )
            ""
        }
        // 2) 경로 첨부 블록 제거
        remaining = pathAttRegex.replace(remaining) { m ->
            extracted.add(
                AttachmentEntry(
                    name = m.groupValues[1].trim(),
                    path = m.groupValues[2].trim(),
                    rawBlock = m.value.trimStart('\r', '\n')
                )
            )
            ""
        }
        // 3) 첨부 실패 블록 제거
        remaining = failedAttRegex.replace(remaining) { m ->
            extracted.add(
                AttachmentEntry(
                    name = m.groupValues[1].trim(),
                    failed = true,
                    rawBlock = m.value.trimStart('\r', '\n')
                )
            )
            ""
        }

        if (extracted.isEmpty() && meta.isEmpty()) {
            return ParsedUserMessage(bodyText = textWithoutMarker, attachments = emptyList())
        }

        // extracted 와 meta 를 이름 기준으로 병합 (순서 보존, 중복 방지)
        val merged = extracted.toMutableList()
        val usedIndices = mutableSetOf<Int>()
        for (m in meta) {
            val matchIdx = merged.indices.firstOrNull { idx -> idx !in usedIndices && merged[idx].name == m.name } ?: -1
            if (matchIdx >= 0) {
                usedIndices.add(matchIdx)
                val cur = merged[matchIdx]
                merged[matchIdx] = cur.copy(
                    size = if (m.size > 0L) m.size else cur.size,
                    thumbPath = m.thumbPath.ifBlank { cur.thumbPath },
                    mime = m.mime.ifBlank { cur.mime }
                )
            } else {
                merged.add(m)
            }
        }

        return ParsedUserMessage(
            bodyText = remaining.trim(),
            attachments = merged
        )
    }

    /** 대기 큐 칩에 표시할 짧은 요약 문구 (첨부 마커·경로 평문은 숨기고 첨부 요약으로 표시) */
    fun formatQueuedPromptLabel(parsed: ParsedUserMessage, maxChars: Int = 24): String {
        val body = parsed.bodyText.replace('\n', ' ').trim()
        val atts = parsed.attachments
        if (atts.isEmpty()) {
            return body.take(maxChars) + if (body.length > maxChars) "…" else ""
        }
        val attBadge = if (atts.size == 1) "📎 ${atts[0].name}" else "📎 ${atts[0].name} 외 ${atts.size - 1}개"
        val combined = if (body.isBlank() || body == "첨부한 파일을 확인해줘.") attBadge else "📎${atts.size} $body"
        return combined.take(maxChars) + if (combined.length > maxChars) "…" else ""
    }
}
