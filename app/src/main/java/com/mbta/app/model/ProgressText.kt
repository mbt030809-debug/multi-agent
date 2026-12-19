package com.mbta.app.model

/** 진행 줄 가운데 로그가 아니라 본문에 보여야 하는 글(질문 앞 설명)의 표시 */
const val PREFACE_MARK = "\u0002"

/** 진행 줄을 말풍선 글로 만듦. 표시가 붙은 글은 접히는 작업 로그 위의 본문에 둠 */
fun progressContent(lines: List<String>): String {
    val preface = lines.filter { it.startsWith(PREFACE_MARK) }.joinToString("\n\n") { it.removePrefix(PREFACE_MARK) }
    val log = lines.filterNot { it.startsWith(PREFACE_MARK) }
    val block = if (log.isEmpty()) "" else "⏳ 작업 진행 로그:\n" + log.joinToString("\n")
    return listOf(preface, block).filter { it.isNotBlank() }.joinToString("\n\n")
}
