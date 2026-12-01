package com.mbta.app.data

import com.mbta.app.model.AgentSession

/** fromId 세션을 toId 세션의 자리로 옮김. 없는 id 면 그대로 */
fun List<AgentSession>.moved(fromId: String, toId: String): List<AgentSession> {
    val from = indexOfFirst { it.id == fromId }
    val to = indexOfFirst { it.id == toId }
    if (from < 0 || to < 0 || from == to) return this
    return toMutableList().apply { add(to, removeAt(from)) }
}

/** 이름 없는 세션에 표시할 번호. 만든 순서로 매겨서 위치를 옮겨도 번호가 따라감 */
fun creationNumbers(sessions: List<AgentSession>): Map<String, Int> =
    sessions.sortedBy { it.createdAt }.mapIndexed { i, s -> s.id to i + 1 }.toMap()
