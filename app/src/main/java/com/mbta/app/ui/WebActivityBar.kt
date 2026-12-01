package com.mbta.app.ui

import androidx.compose.runtime.Composable
import com.mbta.app.model.AiConnection
import com.mbta.app.model.ConnectionKind

/** 웹이 작업 중일 때 입력창 위에 보이는 줄: Claude 웹의 진행 표시처럼 실행 중인 작업 수·이름·시간 */
@Composable
internal fun WebActivityBar(activity: String, connection: AiConnection) {
    val state = runCatching { org.json.JSONObject(activity) }.getOrNull() ?: return
    val claude = connection.kind == ConnectionKind.REMOTE_WEB || connection.kind == ConnectionKind.CLAUDE_WEB
    val tasks = state.optInt("tasks")
    val text = listOf(
        if (claude) "Clauding…" else "답 생성 중",
        if (tasks > 0) "실행 중 작업 ${tasks}개" else "",
        state.optString("elapsed"),
        state.optString("name")
    ).filter { it.isNotBlank() }.joinToString(" · ")
    NoticeBar(text = text, alert = false, working = true) {}
}
