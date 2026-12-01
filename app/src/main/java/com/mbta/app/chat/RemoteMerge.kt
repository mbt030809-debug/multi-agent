package com.mbta.app.chat

import com.mbta.app.agent.stripAskMarker
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.MessageRole

/**
 * 웹·CLI 에서 다시 읽은 대화를 앱에 저장된 대화에 반영.
 * 읽은 목록은 최근 일부일 수 있어 개수로 비교하지 않고, 앱의 마지막 사용자 글이 읽은 목록의 어디인지 찾아 그 뒤를 맞춤.
 */
object RemoteMerge {
    /** 반영한 새 목록. 바꿀 것이 없거나 위치를 찾지 못하면 null (앱의 대화를 지우거나 겹쳐 붙이지 않음) */
    fun merge(local: List<ChatMessage>, fetched: List<ChatMessage>): List<ChatMessage>? {
        if (fetched.isEmpty()) return null
        val talk = local.filter { it.role != MessageRole.SYSTEM }
        if (talk.isEmpty()) return local + fetched

        val localLast = talk.indexOfLast { it.role == MessageRole.USER }
        if (localLast < 0) return null
        val anchor = anchorIn(talk, localLast, fetched) ?: return null

        val nextUser = (anchor + 1 until fetched.size).firstOrNull { fetched[it].role == MessageRole.USER } ?: fetched.size
        val remoteReply = fetched.subList(anchor + 1, nextUser)
        val newTurns = fetched.subList(nextUser, fetched.size)

        val lastUserAt = local.indexOfLast { it.role == MessageRole.USER }
        val head = local.take(lastUserAt + 1)
        val tail = local.drop(lastUserAt + 1)
        val localReply = tail.filter { it.role == MessageRole.ASSISTANT }

        val replace = remoteReply.isNotEmpty() && (localReply.isEmpty() || isInterrupted(localReply) || isCutShort(localReply, remoteReply))
        if (!replace && newTurns.isEmpty()) return null
        val newTail = if (replace) tail.filter { it.role != MessageRole.ASSISTANT } + remoteReply else tail
        return head + newTail + newTurns
    }

    /** 앱의 마지막 사용자 글에 해당하는 읽은 목록의 위치. 같은 글("계속" 등)이 여러 번이면 앞의 대화가 가장 많이 맞는 곳 */
    private fun anchorIn(talk: List<ChatMessage>, localLast: Int, fetched: List<ChatMessage>): Int? {
        var best: Int? = null
        var bestScore = 0
        for (j in fetched.indices) {
            if (fetched[j].role != MessageRole.USER || !same(talk[localLast], fetched[j])) continue
            var score = 1
            var a = localLast - 1
            var b = j - 1
            while (a >= 0 && b >= 0 && talk[a].role == fetched[b].role && same(talk[a], fetched[b])) {
                score++
                a--
                b--
            }
            val localAnswer = talk.getOrNull(localLast + 1)
            val remoteAnswer = fetched.getOrNull(j + 1)
            if (localAnswer != null && remoteAnswer != null && localAnswer.role == remoteAnswer.role && same(localAnswer, remoteAnswer)) score++
            // 점수가 같으면 앞의 것: 그 뒤의 글을 빠뜨리지 않음
            if (score > bestScore) {
                best = j
                bestScore = score
            }
        }
        return best
    }

    /** 읽는 방식에 따라 기호·줄바꿈이 달라서 글자와 숫자만 비교 */
    private fun key(content: String): String {
        val text = stripAttMarker(stripAskMarker(content)).lowercase()
        return text.filter { it.isLetterOrDigit() }.ifEmpty { text.filterNot { it.isWhitespace() } }
    }

    private fun same(a: ChatMessage, b: ChatMessage): Boolean {
        val x = key(a.content)
        val y = key(b.content)
        if (x == y) return true
        // 첨부 이름 등이 덧붙을 수 있어 긴 글은 앞부분이 들어 있으면 같은 글로 봄
        return minOf(x.length, y.length) >= 20 && (x.contains(y.take(60)) || y.contains(x.take(60)))
    }

    private fun isInterrupted(reply: List<ChatMessage>): Boolean =
        reply.any { it.isError && it.content.contains(InterruptedMessages.RESTARTED) }

    /** 앱에 저장된 답이 읽은 답의 앞부분일 뿐인지. 쓰는 중인 답은 조금씩 늘고, 끝부분은 꾸밈이 완성되며 달라질 수 있음 */
    private fun isCutShort(local: List<ChatMessage>, remote: List<ChatMessage>): Boolean {
        val x = local.joinToString("") { key(it.content) }
        val y = remote.joinToString("") { key(it.content) }
        return x.isNotEmpty() && y.length > x.length && x.commonPrefixWith(y).length >= x.length - minOf(20, x.length / 10)
    }
}
