package com.mbta.app.ui

import androidx.compose.runtime.Composable
import com.mbta.app.model.AiConnection

/** 웹 작업 상태 JSON을 대화창 버블용 한 줄 텍스트로 변환 */
internal fun formatWebActivityText(activity: String?): String? {
    if (activity.isNullOrBlank()) return null
    val state = runCatching { org.json.JSONObject(activity) }.getOrNull() ?: return null
    val tasks = state.optInt("tasks")
    return listOf(
        if (tasks > 0) "실행 중 작업 ${tasks}개" else "",
        state.optString("elapsed"),
        state.optString("name")
    ).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "작업 중" }
}

/** 작업 이름·경과 시간·작업 수처럼 실제 진행 표시가 있을 때만 true. 중지 버튼만 남아 있는 상태와 구분 */
internal fun hasDetailedWebActivity(activity: String?): Boolean {
    if (activity.isNullOrBlank()) return false
    val state = runCatching { org.json.JSONObject(activity) }.getOrNull() ?: return false
    return state.optInt("tasks") > 0 ||
        state.optString("elapsed").isNotBlank() ||
        state.optString("name").isNotBlank()
}
