package com.mbta.app.chat

import com.mbta.app.agent.withAskMarker
import com.mbta.app.model.AgentSession
import com.mbta.app.model.MessageRole

/**
 * 알림 하나. [actions] 는 알림 버튼 하나당 한 글: 보낼 글 그대로, 또는 `표시 이름 + \u001F + 보낼 글` ([actionLabel]·[actionReply])
 */
internal data class AnswerNotice(val title: String, val body: String, val urgent: Boolean, val actions: List<String>)

private const val ACTION_SEP = '\u001F'
/** '재진행' 버튼이 보내는 값 (대화에 보내는 글이 아니라 앱의 재시도를 부르는 표시) */
internal const val RETRY_REPLY = "mbta:retry"
internal val RETRY_ACTION = "재진행$ACTION_SEP$RETRY_REPLY"
/** 안드로이드 알림에 붙일 수 있는 버튼 수 */
internal const val MAX_NOTICE_ACTIONS = 3

internal fun actionLabel(action: String): String = action.substringBefore(ACTION_SEP)
internal fun actionReply(action: String): String = action.substringAfter(ACTION_SEP)

/** 답에 실린 구조화된 질문. [actions] 가 비면 알림에서 바로 답할 수 없음 (앱의 질문 카드에서 답함) */
internal data class QuestionSignal(val question: String, val actions: List<String>)

/**
 * 상태 마크(?)와 알림이 같이 쓰는 질문 판정: <<ASK>> 마커(웹 카드 제외) 또는 A2UI 질문 블록.
 * A2UI 는 ask_select·ask_submit 버튼, ChoicePicker, 또는 입력칸+버튼이 있을 때만 질문 (다음 작업 버튼만 있는 카드는 완료).
 * 글 모양으로는 추측하지 않는다
 */
internal fun questionSignalOf(content: String): QuestionSignal? {
    A2UiParser.askMarkerToA2UiJson(content)?.let { json -> A2UiParser.parse(json) }?.let { surface ->
        signalOf(surface)?.let { return it }
    }
    return A2UiParser.surfacesIn(content).firstNotNullOfOrNull(::signalOf)
}

private fun signalOf(surface: A2UiSurface): QuestionSignal? {
    val all = surface.components.values
    val model = surface.initialData
    fun typeIs(c: A2UiComponent, vararg names: String) = names.any { c.type.equals(it, ignoreCase = true) }
    val buttons = all.filter { typeIs(it, "Button") && it.action != null }
    val pickers = all.filter { typeIs(it, "ChoicePicker", "MultipleChoice") }
    val textFields = all.filter { typeIs(it, "TextField") }
    val otherInputs = all.any { typeIs(it, "CheckBox", "Slider", "DateTimeInput") }
    val selects = buttons.filter { it.action?.name == "ask_select" }
    val hasSubmit = buttons.any { it.action?.name == "ask_submit" }
    val hasInput = pickers.isNotEmpty() || textFields.isNotEmpty() || otherInputs
    if (selects.isEmpty() && !hasSubmit && pickers.isEmpty() && !(hasInput && buttons.isNotEmpty())) return null

    val buttonLabels = buttons.mapNotNull { it.child }.toSet()
    val question = all.filter { typeIs(it, "Text") && it.id !in buttonLabels }
        .map { A2UiParser.resolveString(it.text, model).trim() }
        .firstOrNull { it.isNotEmpty() } ?: "선택이 필요합니다"

    fun action(label: String, reply: String) = if (label == reply) reply else "$label$ACTION_SEP$reply"
    val picker = pickers.singleOrNull()
    val path = picker?.value as? A2UiValue.Path
    val actions: List<String> = when {
        otherInputs -> emptyList()
        // 버튼 하나를 고르는 질문. 직접 입력칸은 ask_submit 이 딸린 선택 사항일 때만 무시
        pickers.isEmpty() && selects.size in 1..MAX_NOTICE_ACTIONS && buttons.all { it.action?.name == "ask_select" || it.action?.name == "ask_submit" } &&
            (textFields.isEmpty() || hasSubmit) -> selects.map { b ->
            val reply = A2UiParser.formatActionMessage(b.action!!, model)
            val label = b.child?.let { id -> A2UiParser.resolveString(surface.components[id]?.text, model) }.orEmpty()
            action(label.ifBlank { reply }, reply)
        }
        // 단일 선택 ChoicePicker + 버튼 하나: 앱에서 고르고 누른 것과 같은 글을 만듦
        picker != null && path != null && textFields.isEmpty() && buttons.size == 1 && picker.type.equals("ChoicePicker", ignoreCase = true) &&
            !picker.variant.equals("multipleSelection", ignoreCase = true) && picker.options.size in 1..MAX_NOTICE_ACTIONS ->
            picker.options.map { opt ->
                val picked = LinkedHashMap(model)
                A2UiParser.setPath(picked, path.path, listOf(opt.value))
                action(A2UiParser.resolveString(opt.label, model), A2UiParser.formatActionMessage(buttons[0].action!!, picked))
            }
        else -> emptyList()
    }
    return QuestionSignal(question, actions)
}

/**
 * 끝난 답 → 알림 (순수 함수). 일반 대화(`ChatRunner`)·이어받기·오케 v2 메인 답이 같이 씀.
 * 권한 승인(⚠️) > 질문(❓) > 완료(✅) 순
 */
internal fun answerNotice(name: String, content: String): AnswerNotice {
    val q = questionSignalOf(content) ?: return AnswerNotice("✅ $name 응답 완료", content.take(140), false, emptyList())
    return if (q.actions.firstOrNull()?.let(::actionReply) == "허용") {
        AnswerNotice("⚠️ $name 권한 승인 필요", q.question.take(140), true, listOf("허용", "거부"))
    } else {
        AnswerNotice("❓ $name 확인 대기 중", q.question.take(140), true, q.actions)
    }
}

/** 오류로 끝난 답 → 사유 한 줄 + '재진행' 버튼 */
internal fun errorNotice(name: String, reason: String): AnswerNotice = AnswerNotice(
    "❌ $name 작업 오류",
    reason.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty().take(140),
    true,
    listOf(RETRY_ACTION)
)

/** 웹 화면의 질문 카드 → 알림. 버튼으로는 답하지 않고 눌러서 앱의 질문 카드를 봄 */
internal fun webQuestionNotice(name: String, card: String): AnswerNotice =
    AnswerNotice("❓ $name 확인 대기 중", parseAskMarker(withAskMarker("", card))?.title.orEmpty().take(140), true, emptyList())

/**
 * 알림 버튼을 지금 실행해도 되는지. [messageId] 는 알림을 띄울 때 마지막이던 메시지.
 * 재진행: 그 오류가 아직 마지막이고 진행 중이 아닐 때만. 답: 그 뒤에 사용자가 아직 아무 글도 보내지 않았을 때만
 */
internal fun canRunNoticeAction(session: AgentSession, messageId: String, reply: String, working: Boolean): Boolean {
    val idx = session.messages.indexOfLast { it.id == messageId }
    if (idx < 0) return false
    return if (reply == RETRY_REPLY) {
        !working && idx == session.messages.lastIndex && session.messages[idx].isError
    } else {
        session.messages.drop(idx + 1).none { it.role == MessageRole.USER }
    }
}
