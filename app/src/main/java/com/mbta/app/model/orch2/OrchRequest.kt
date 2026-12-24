package com.mbta.app.model.orch2

import kotlinx.serialization.Serializable

/** 오케에 보낸 사용자 명령 한 건과 그 명령을 맡은 작업들. 답을 모두 모아 보여 줄 때까지 장부에 남는다 */
@Serializable
data class OrchRequest(
    val msgId: Long,
    val text: String,
    val taskIds: List<String> = emptyList(),
    /** 보낸 시각. 0 이면 걸린 시간을 세지 않음 */
    val atMs: Long = 0L,
)
