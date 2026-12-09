package com.mbta.app.chat

/**
 * 폴더 메인창의 '서브 세션 질문' 답을 그 서브 세션의 웹 질문 카드로 바로 보냄.
 * 메인 AI·메인 전송 상태·메인 대기열은 쓰지 않고, 서브 세션의 질문 상태([ChatRunState.webQuestionMap])만 바꾼다.
 * - 보내는 즉시 질문 표시를 지워 서브가 '진행 중'으로 보이게 하고, 실패하면 같은 카드를 되살려 다시 답할 수 있게 함
 * - 같은 서브에 대한 답이 처리 중이면 두 번째 답은 보내지 않음 (중복 답변 방지)
 */
internal class WorkerQuestionAnswerer(
    private val state: ChatRunState,
    private val send: (webKey: String, title: String, indices: List<Int>, text: String, onResult: (Boolean) -> Unit) -> Unit
) {
    private val answering = mutableSetOf<String>()

    fun isAnswering(workerId: String): Boolean = workerId in answering

    /** 보냈으면 true, 이미 처리 중이라 보내지 않았으면 false. 결과는 [done] 으로 */
    fun answer(workerId: String, webKey: String, title: String, indices: List<Int>, text: String, done: (Boolean) -> Unit): Boolean {
        if (!answering.add(workerId)) return false
        val card = state.webQuestionMap[workerId]
        state.webQuestionMap.remove(workerId)
        send(webKey, title, indices, text) { ok ->
            answering.remove(workerId)
            // 그 사이 다른 질문이 올라왔으면 덮어쓰지 않음
            if (!ok && card != null && state.webQuestionMap[workerId] == null) state.webQuestionMap[workerId] = card
            done(ok)
        }
        return true
    }
}

/** 메시지 끝의 질문 표식(`<<ASK>>{json}<</ASK>>`)의 JSON. 없으면 null */
internal fun askJsonOf(content: String): String? =
    com.mbta.app.agent.askMarkerRegex.findAll(content).lastOrNull()?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }

/** 선택지·직접 입력을 서브에 보낼 한 글로 만듦 (세션 화면의 질문창과 같은 모양) */
internal fun composeAskAnswer(options: List<String>, selected: Set<Int>, custom: String): String {
    val chosen = selected.sorted().mapNotNull { options.getOrNull(it) }
    return buildString {
        if (chosen.isNotEmpty()) {
            if (chosen.size == 1) append(chosen.first())
            else {
                append("선택:\n")
                chosen.forEachIndexed { i, c -> append("${i + 1}. $c\n") }
            }
        }
        if (custom.isNotBlank()) {
            if (isNotEmpty()) append("\n\n")
            append(custom.trim())
        }
    }.trim()
}

/** 질문이 여러 개면 각 답을 모아 한 번에 보냄 */
internal fun combineAskAnswers(parts: List<Pair<String, String>>): String =
    if (parts.size <= 1) parts.firstOrNull()?.second.orEmpty()
    else parts.joinToString("\n\n") { (title, body) -> "▪ $title\n→ $body" }

/**
 * CLI·API 서브 세션이 `<<ASK>>` 질문으로 멈춘 뒤, 폴더 메인창의 답을 그 서브 세션 대화로 바로 보냄 (메인 AI·메인 상태·메인 대기열을 쓰지 않음).
 * - [current] 가 지금 서브의 질문 JSON 을 돌려줘, 보려던 질문과 다르면(이미 다음 질문으로 넘어감) 보내지 않음
 * - 서브가 이미 전송 중(바쁨)이거나 같은 서브에 처리 중인 답이 있으면 보내지 않음
 * - 전송이 끝난 뒤 실패하면 [settled] 로 같은 질문을 되살림([restored])
 */
internal class WorkerAskAnswerer(
    private val state: ChatRunState,
    private val current: (workerId: String) -> String?,
    private val send: (workerId: String, text: String) -> Boolean
) {
    private val answering = mutableSetOf<String>()
    /** 전송 실패로 되살린 질문 (서브 세션 ID → 질문 JSON) */
    val restored = androidx.compose.runtime.mutableStateMapOf<String, String>()

    fun isAnswering(workerId: String): Boolean = workerId in answering

    /** 보냈으면 true. 보내지 않았으면(바쁨·중복·질문 어긋남·빈 답·전달 실패) false */
    fun answer(workerId: String, json: String, body: String): Boolean {
        if (body.isBlank() || workerId in answering) return false
        if (state.sendingMap[workerId] == true) return false
        if ((restored[workerId] ?: current(workerId)) != json) return false
        answering.add(workerId)
        restored.remove(workerId)
        if (!send(workerId, body)) {
            answering.remove(workerId)
            restored[workerId] = json
            return false
        }
        return true
    }

    /** 서브의 응답이 끝남. [failed] 면 같은 질문을 되살림 */
    fun settled(workerId: String, json: String, failed: Boolean) {
        answering.remove(workerId)
        if (failed) restored[workerId] = json
    }
}
