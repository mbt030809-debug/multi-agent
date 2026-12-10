package com.mbta.app.webview

import com.mbta.app.model.ExternalSessionItem
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 마지막으로 읽은 모델·effort·기존 세션 목록을 폰에 보관.
 * 선택창을 열면 바로 보여주기 위한 것이며, 열 때마다 웹에서 다시 읽어 바꾼다.
 * 세션 제목이 들어가므로 백업되지 않는 폴더의 파일을 받는다.
 */
internal class WebListStore(private val file: File) {
    private val data: JSONObject by lazy {
        runCatching { JSONObject(file.readText()) }.getOrElse { JSONObject() }
    }

    fun models(key: String): List<String>? {
        val array = data.optJSONArray(key) ?: return null
        return List(array.length()) { array.optString(it) }.takeIf { it.isNotEmpty() }
    }

    fun saveModels(key: String, names: List<String>) = put(key, JSONArray(names))

    fun sessions(connectionId: String): List<ExternalSessionItem>? {
        val array = data.optJSONArray("sessions:$connectionId") ?: return null
        return List(array.length()) { i ->
            val o = array.getJSONObject(i)
            ExternalSessionItem(
                id = o.optString("id"),
                title = o.optString("title"),
                url = o.optString("url"),
                updatedLabel = o.optString("updatedLabel")
            )
        }.takeIf { it.isNotEmpty() }
    }

    fun saveSessions(connectionId: String, items: List<ExternalSessionItem>) = put(
        "sessions:$connectionId",
        JSONArray(items.map {
            JSONObject().put("id", it.id).put("title", it.title).put("url", it.url).put("updatedLabel", it.updatedLabel)
        })
    )

    private fun put(key: String, value: JSONArray) {
        if (data.optJSONArray(key)?.toString() == value.toString()) return
        data.put(key, value)
        runCatching {
            // 쓰는 중에 앱이 꺼져도 이전 파일이 깨지지 않게 임시 파일을 만든 뒤 바꿈
            val temp = File(file.path + ".tmp")
            temp.writeText(data.toString())
            temp.renameTo(file)
        }
    }
}
