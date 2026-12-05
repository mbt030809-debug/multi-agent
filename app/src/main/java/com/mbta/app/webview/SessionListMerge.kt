package com.mbta.app.webview

import com.mbta.app.model.ExternalSessionItem
/** 전에 읽은 세션 목록에 새로 읽힌 일부를 합침 (안드로이드와 분리해 테스트 가능) */
internal object SessionListMerge {
    /** 늘어나기만 하지 않도록 두는 한도 */
    const val MAX_ITEMS = 50

    /** 새로 읽힌 항목을 읽힌 순서대로 위에 두고, 나머지는 전의 순서를 유지. 삭제는 전체를 다 읽었을 때만 반영 */
    fun merge(remembered: List<ExternalSessionItem>, partial: List<ExternalSessionItem>): List<ExternalSessionItem> {
        val read = partial.map { it.id }.toSet()
        return (partial + remembered.filterNot { it.id in read }).take(MAX_ITEMS)
    }
}
