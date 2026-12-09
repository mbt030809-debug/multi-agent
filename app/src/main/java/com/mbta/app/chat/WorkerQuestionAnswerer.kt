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
