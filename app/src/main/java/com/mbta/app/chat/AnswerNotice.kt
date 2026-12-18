package com.mbta.app.chat

/** 답이 도착했을 때 띄울 알림 한 건 */
internal data class AnswerNotice(val title: String, val body: String, val urgent: Boolean, val actions: List<String>)

/**
 * 끝난 답 → 알림 (순수 함수). 일반 대화(`ChatRunner`)와 오케 v2 메인 답이 같이 씀 — 사용자가 받는 출구를 하나로 하기 위해.
 * 권한 승인(⚠️) > 선택지·질문(❓) > 완료(✅) 순. [replies] 는 [detectQuickReplies] 결과
 */
internal fun answerNotice(name: String, content: String, replies: List<String>): AnswerNotice = when {
    replies.firstOrNull() == "허용" -> AnswerNotice("⚠️ $name 권한 승인 필요", content.take(140), true, listOf("허용", "거부"))
    replies.isNotEmpty() -> AnswerNotice("❓ $name 확인 대기 중", content.take(140), true, replies.take(2))
    A2UiParser.hasQuestionBlock(content) -> AnswerNotice("❓ $name 확인 대기 중", a2uiQuestionBody(content), true, emptyList())
    else -> AnswerNotice("✅ $name 응답 완료", content.take(140), false, emptyList())
}
