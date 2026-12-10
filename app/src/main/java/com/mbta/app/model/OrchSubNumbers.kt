package com.mbta.app.model

/**
 * 폴더 하위 서브 번호(1부터). 흐름도 단계와 세션카드가 같이 쓰는 한 곳.
 * 같은 폴더에서 폴더 메인을 뺀 세션을, 만든 시각(`createdAt`) 순서(같으면 id 순)로 매겨 고정한다.
 * 카드 끌어 옮기기·정렬 방식과 상관없이 같은 서브는 같은 번호.
 */
fun folderSubNumbers(sessions: List<AgentSession>, folderKey: String): Map<String, Int> {
    val key = normalizedFolderKey(folderKey)
    if (key.isBlank()) return emptyMap()
    return sessions
        .filter { !it.isFolderMain && it.groupFolderKey() == key }
        .sortedWith(compareBy<AgentSession> { it.createdAt }.thenBy { it.id })
        .mapIndexed { i, s -> s.id to i + 1 }
        .toMap()
}
