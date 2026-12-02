package com.mbta.app.ui

import androidx.compose.runtime.Composable
import com.mbta.app.model.AiConnection

/** 웹이 작업 중일 때 입력창 위에 보이는 줄: Claude 웹의 진행 표시처럼 실행 중인 작업 수·이름·시간 */
@Composable
internal fun WebActivityBar(activity: String, connection: AiConnection) {
    val state = runCatching { org.json.JSONObject(activity) }.getOrNull() ?: return
    val tasks = state.optInt("tasks")
    // 웹이 보여주는 것만: 실행 중인 작업 수와 그 작업의 이름·시간. 작업 줄이 없으면 작업 중이라고만 함
    val text = listOf(
        if (tasks > 0) "실행 중 작업 ${tasks}개" else "",
        state.optString("elapsed"),
        state.optString("name")
    ).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "작업 중" }
    NoticeBar(text = text, alert = false, working = true) {}
}

/** 작업 이름·경과 시간·작업 수처럼 실제 진행 표시가 있을 때만 true. 중지 버튼만 남아 있는 상태와 구분 */
internal fun hasDetailedWebActivity(activity: String?): Boolean {
    if (activity.isNullOrBlank()) return false
    val state = runCatching { org.json.JSONObject(activity) }.getOrNull() ?: return false
    return state.optInt("tasks") > 0 ||
        state.optString("elapsed").isNotBlank() ||
        state.optString("name").isNotBlank()
}
