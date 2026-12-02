package com.mbta.app.data

import com.mbta.app.model.AgentSession

/** fromId 세션을 toId 세션의 자리로 옮김. 없는 id 면 그대로 */
fun List<AgentSession>.moved(fromId: String, toId: String): List<AgentSession> {
    val from = indexOfFirst { it.id == fromId }
    val to = indexOfFirst { it.id == toId }
    if (from < 0 || to < 0 || from == to) return this
    return toMutableList().apply { add(to, removeAt(from)) }
}
