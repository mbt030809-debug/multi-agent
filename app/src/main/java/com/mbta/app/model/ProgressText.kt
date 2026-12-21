package com.mbta.app.model

/** 진행 줄 가운데 로그가 아니라 본문에 보여야 하는 글(질문 앞 설명)의 표시 */
const val PREFACE_MARK = "\u0002"

/** 진행 로그 블록의 머리말 */
const val PROGRESS_LOG_HEADER = "⏳ 작업 진행 로그:"

/**
 * 백그라운드 실행 중(진행 전용) 말풍선인지 판정.
 * 완료된 CLI 답변에도 `본문\n\n⏳ 작업 진행 로그:\n...` 와 토큰 수가 붙으므로,
 * 토큰이 없고 본문 없이 `⏳ 작업 진행 로그:` 로만 시작하는 진행 전용 말풍선만 true 로 본다.
 */
fun isBackgroundProgressMessage(msg: ChatMessage?): Boolean =
    msg != null &&
        msg.role == MessageRole.ASSISTANT &&
        !msg.isError &&
        msg.inputTokens == 0L &&
        msg.outputTokens == 0L &&
        msg.content.trimStart().startsWith(PROGRESS_LOG_HEADER)

/** 진행 줄을 말풍선 글로 만듦. 표시가 붙은 글은 접히는 작업 로그 위의 본문에 둠 */
fun progressContent(lines: List<String>): String {
    val preface = lines.filter { it.startsWith(PREFACE_MARK) }.joinToString("\n\n") { it.removePrefix(PREFACE_MARK) }
    val log = lines.filterNot { it.startsWith(PREFACE_MARK) }
    val block = if (log.isEmpty()) "" else "$PROGRESS_LOG_HEADER\n" + log.joinToString("\n")
    return listOf(preface, block).filter { it.isNotBlank() }.joinToString("\n\n")
}
