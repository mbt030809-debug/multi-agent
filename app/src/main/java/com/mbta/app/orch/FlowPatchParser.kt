package com.mbta.app.orch

import com.mbta.app.model.FlowChart
import com.mbta.app.model.FlowNewStep
import com.mbta.app.model.FlowPatch
import com.mbta.app.model.FlowStatus
import org.json.JSONArray
import org.json.JSONObject

/** 폴더 메인에게 보내는 프로젝트 흐름 안내와, 답의 "chart" 읽기 */
object FlowPatchParser {
    fun prompt(chart: FlowChart?): String = buildString {
        append("[프로젝트 흐름 차트]\n")
        val steps = chart?.activeSteps().orEmpty()
        val archivedCount = chart?.archivedSteps()?.size ?: 0
        if (steps.isEmpty()) {
            append("아직 없습니다. 프로젝트 전체를 큰 단계 4~8개로 만들어 chart.add 에 넣으세요. 이미 끝난 단계는 \"done\":true 를 붙이세요.\n")
        } else {
            steps.forEach { s ->
                val status = when (s.status()) {
                    FlowStatus.WAITING -> "대기"
                    FlowStatus.RUNNING -> "진행"
                    FlowStatus.DONE -> "완료"
                    FlowStatus.ATTENTION -> "확인 필요"
                }
                append("- id: ").append(s.id).append(" | ").append(s.title).append(" | ").append(status)
                if (s.after.isNotEmpty()) append(" | 앞 단계: ").append(s.after.joinToString(","))
                append('\n')
            }
            if (archivedCount > 0) append("(완료 보관된 이전 단계: ").append(archivedCount).append("개)\n")
            append("프로젝트 흐름은 작업 진행에 따라 유기적으로 갱신합니다(추가·이름변경·연결수정·완료단계 archive). 바뀌는 것만 보내세요.\n")
        }
        append("단계는 기능·목표 같은 큰 단위이며 파일 하나 고치는 세부 작업은 단계가 아닙니다. 활성 단계 최대 12개.\n")
        append("각 assignment 에는 해당하는 단계의 id 를 \"stepId\" 로 넣으세요.\n")
        append("\"chart\" 형식: {\"add\":[{\"id\":\"s1\",\"title\":\"단계 이름\",\"after\":[]}],\"rename\":[{\"id\":\"s1\",\"title\":\"새 이름\"}],\"link\":[{\"id\":\"s2\",\"after\":[\"s1\"]}],\"archive\":[\"s1\"]}")
    }

    /** "chart" 가 없거나 깨졌으면 빈 변경 */
    fun parse(raw: String): FlowPatch {
        val s = raw.indexOf('{')
        val e = raw.lastIndexOf('}')
        if (s < 0 || e <= s) return FlowPatch()
        val chart = runCatching { JSONObject(raw.substring(s, e + 1)) }.getOrNull()?.optJSONObject("chart") ?: return FlowPatch()
        return FlowPatch(
            add = chart.objects("add").map {
                FlowNewStep(it.optString("id"), it.optString("title"), it.optJSONArray("after").strings(), it.optBoolean("done"))
            },
            rename = chart.objects("rename").associate { it.optString("id") to it.optString("title") },
            link = chart.objects("link").associate { it.optString("id") to it.optJSONArray("after").strings() },
            archive = chart.optJSONArray("archive").strings()
        )
    }

    private fun JSONObject.objects(key: String): List<JSONObject> {
        val arr = optJSONArray(key) ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }

    private fun JSONArray?.strings(): List<String> =
        if (this == null) emptyList() else (0 until length()).map { optString(it) }.filter { it.isNotBlank() }
}
