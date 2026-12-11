package com.mbta.app.chat

/** 폴더 메인창에 보일 서브 질문 후보 (화면과 무관한 값) */
internal data class WorkerQCandidate(
    val id: String, val title: String, val folderKey: String, val isFolderMain: Boolean,
    val sending: Boolean, val usesWeb: Boolean,
    /** 웹 질문 카드 JSON (없으면 null) */
    val webCard: String?,
    /** 마지막 답이 `<<ASK>>` 질문이면 그 JSON, 그 메시지의 시각 */
    val askJson: String?, val askMsgTime: Long
)

internal data class WorkerQ(val workerId: String, val title: String, val json: String, val web: Boolean)

/**
 * 폴더 메인창에서 답할 서브 질문 하나를 고름. 이번 폴더 오케에 참여한 서브만 통과함:
 *  - 웹: 카드가 떠 있고, 이 오케 실행에 참여([participants]) 중이며 전송 중이거나 차트에 '질문 대기'로 남은 서브
 *  - CLI·API: 흐름 차트에 '질문 대기'([asking]: 서브→단계 수정 시각)로 남았고, 그 질문이 오케 결과일 때만
 *    (이후 사용자가 그 세션에서 직접 나눈 대화의 질문은 제외 = 질문 시각이 단계 수정 시각 이하)
 * 같은 폴더의 일반 세션·다른 폴더 세션·이전 실행의 흔적은 걸러짐
 */
internal fun pickWorkerQuestion(
    folderKey: String, participants: Set<String>, asking: Map<String, Long>, candidates: List<WorkerQCandidate>
): WorkerQ? {
    val inFolder = candidates.filter { !it.isFolderMain && it.folderKey == folderKey }
    // 웹: 실행이 끝나 참여 집합이 비었어도 차트에 '질문 대기'로 남은 서브의 카드는 인정
    inFolder.firstOrNull { it.webCard != null && ((it.id in participants && it.sending) || it.id in asking) }
        ?.let { return WorkerQ(it.id, it.title, it.webCard!!, true) }
    inFolder.firstOrNull { c ->
        val since = asking[c.id]
        since != null && !c.sending && !c.usesWeb && c.askJson != null && c.askMsgTime <= since
    }?.let { return WorkerQ(it.id, it.title, it.askJson!!, false) }
    return null
}

/** 메인 자신의 질문이 있으면 서브 질문은 그 뒤로 미룸 (한 패널에 하나씩, 메인 우선) */
internal fun questionForPanel(mainCard: String?, worker: WorkerQ?): WorkerQ? = if (mainCard != null) null else worker

/** 메시지 끝의 질문 표식(`<<ASK>>{json}<</ASK>>`)의 JSON. 없으면 null */
internal fun askJsonOf(content: String): String? =
    com.mbta.app.agent.askMarkerRegex.findAll(content).lastOrNull()?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
