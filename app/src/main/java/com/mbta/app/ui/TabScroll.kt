package com.mbta.app.ui

import com.mbta.app.model.SessionNavEntry
import com.mbta.app.model.normalizedFolderKey

/**
 * 상단 세션 목록에서 지금 선택된 카드의 항목 key.
 * 폴더를 보고 있으면 그 폴더의 묶음 카드(묶음이 없으면 그 폴더의 단독 카드), 아니면 선택된 세션이 든 카드. 정렬·묶기를 거친 [entries] 기준
 */
internal fun selectedNavKey(entries: List<SessionNavEntry>, activeFolderKey: String?, selectedSessionId: String?): String? {
    if (activeFolderKey != null) {
        val folder = normalizedFolderKey(activeFolderKey)
        entries.firstOrNull { it is SessionNavEntry.FolderGroup && normalizedFolderKey(it.folderKey) == folder }?.let { return it.key }
        entries.firstOrNull { it is SessionNavEntry.Single && it.session.groupFolderKey() == folder }?.let { return it.key }
    }
    val id = selectedSessionId ?: return null
    return entries.firstOrNull { e ->
        when (e) {
            is SessionNavEntry.Single -> e.session.id == id
            is SessionNavEntry.FolderGroup -> e.sessions.any { it.id == id }
        }
    }?.key
}

/** 카드가 보이는 영역([viewportStart], [viewportEnd]) 안에 통째로 들어 있는지 (일부만 보이면 안 보이는 것으로 봄) */
internal fun tabCardFullyVisible(itemOffset: Int, itemSize: Int, viewportStart: Int, viewportEnd: Int): Boolean =
    itemOffset >= viewportStart && itemOffset + itemSize <= viewportEnd

/** 선택된 카드를 보이게 하려고 스크롤할 순번. 이미 통째로 보이거나 순번이 없으면 null(움직이지 않음), 첫 카드면 0(맨 왼쪽) */
internal fun scrollTargetForSelected(selectedIndex: Int, itemCount: Int, selectedFullyVisible: Boolean): Int? =
    if (selectedIndex !in 0 until itemCount || selectedFullyVisible) null else selectedIndex

/**
 * 카드 순서가 바뀔 때 보던 자리를 그대로 두기 위한 값. 목록은 맨 앞에 보이던 카드(key)를 따라가므로,
 * 그 카드가 다른 순번으로 옮겨 가면 화면이 저절로 움직임 → 같은 순번·같은 어긋남으로 되돌릴 (순번, 어긋남). 필요 없으면 null
 */
internal fun pinnedScrollAfterReorder(oldKeys: List<String>, newKeys: List<String>, firstVisibleIndex: Int, firstVisibleOffset: Int): Pair<Int, Int>? {
    val firstKey = oldKeys.getOrNull(firstVisibleIndex) ?: return null
    val newIndex = newKeys.indexOf(firstKey)
    if (newIndex < 0 || newIndex == firstVisibleIndex || newKeys.isEmpty()) return null
    return firstVisibleIndex.coerceAtMost(newKeys.lastIndex) to firstVisibleOffset
}
