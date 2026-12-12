package com.mbta.app.chat

import com.mbta.app.model.InterruptedMessages
import com.mbta.app.agent.stripAskMarker
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.FROM_LOG_ID_PREFIX
import com.mbta.app.model.MessageRole

/**
 * 웹·CLI 에서 다시 읽은 대화를 앱에 저장된 대화에 반영.
 * 읽은 목록은 최근 일부일 수 있어 개수로 비교하지 않고, 앱의 마지막 사용자 글이 읽은 목록의 어디인지 찾아 그 뒤를 맞춤.
 */
object RemoteMerge {
    /**
     * 이 세션의 대화를 웹·CLI 기록으로 맞춰도 되는지. 폴더 메인은 아님: 메인의 CLI 기록에는 배분 요청 글과 배분 JSON 원문이 들어 있어
     * 앱에 보이는 직접 답·배분 카드·요약을 그 원문으로 바꿔 버림
     */
    fun appliesTo(session: com.mbta.app.model.AgentSession): Boolean = !session.isFolderMain

    /** 반영한 새 목록. 바꿀 것이 없거나 위치를 찾지 못하면 null (앱의 대화를 지우거나 겹쳐 붙이지 않음) */
    fun merge(local: List<ChatMessage>, fetched: List<ChatMessage>): List<ChatMessage>? {
        if (fetched.isEmpty()) return null
        val talk = local.filter { it.role != MessageRole.SYSTEM }
        if (talk.isEmpty()) return local + fetched

        val localLast = talk.indexOfLast { it.role == MessageRole.USER }
        if (localLast < 0) return null
        val anchor = anchorIn(talk, localLast, fetched) ?: return null
        val fromLog = fetched.all { it.id.startsWith(FROM_LOG_ID_PREFIX) }
        // 기록에서 읽은 대화는 앞의 턴 답도 맞춤 (알림 뒤에 이어진 답 등이 나중에 붙음)
        if (fromLog) {
            val fixed = fixEarlierReplies(local, fetched, anchor)
            if (fixed != null) return merge(fixed, fetched) ?: fixed
        }

        val nextUser = (anchor + 1 until fetched.size).firstOrNull { fetched[it].role == MessageRole.USER } ?: fetched.size
        val remoteReply = fetched.subList(anchor + 1, nextUser)
        val newTurns = fetched.subList(nextUser, fetched.size)

        val lastUserAt = local.indexOfLast { it.role == MessageRole.USER }
        val head = local.take(lastUserAt + 1)
        val tail = local.drop(lastUserAt + 1)
        val localReply = tail.filter { it.role == MessageRole.ASSISTANT }

        // 기록에서 읽은 답은 빠짐없는 원본이라 앱의 답과 다르면 바꿈. 화면에서 읽은 답은 앱의 답이 그 앞부분일 때만 바꿈
        val replace = remoteReply.isNotEmpty() && (localReply.isEmpty() || isInterrupted(localReply) ||
            (if (fromLog) differs(localReply, remoteReply) else isCutShort(localReply, remoteReply)))
        if (!replace && newTurns.isEmpty()) return null
        val newTail = if (replace) tail.filter { it.role != MessageRole.ASSISTANT } + keepTime(localReply, remoteReply) else tail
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
        reply.any { InterruptedMessages.isChecking(it) || (it.isError && it.content.contains(InterruptedMessages.RESTARTED)) }

    /**
     * 마지막 사용자 글 앞의 턴들을 뒤에서부터 사용자 글끼리 짝지어, 기록의 답과 다른 앱의 답을 기록의 답으로 바꿈.
     * 짝이 맞지 않는 곳에서 멈춤. 바꾼 것이 없으면 null
     */
    private fun fixEarlierReplies(local: List<ChatMessage>, fetched: List<ChatMessage>, anchor: Int): List<ChatMessage>? {
        val mineUsers = local.indices.filter { local[it].role == MessageRole.USER }
        val theirUsers = fetched.indices.filter { fetched[it].role == MessageRole.USER }
        var i = mineUsers.size - 2
        var j = theirUsers.indexOf(anchor) - 1
        val out = local.toMutableList()
        var changed = false
        while (i >= 0 && j >= 0 && same(local[mineUsers[i]], fetched[theirUsers[j]])) {
            val mine = (mineUsers[i] + 1 until mineUsers[i + 1])
            val theirs = fetched.subList(theirUsers[j] + 1, theirUsers[j + 1]).filter { it.role == MessageRole.ASSISTANT }
            val mineReply = mine.map { local[it] }.filter { it.role == MessageRole.ASSISTANT }
            if (theirs.isNotEmpty() && differs(mineReply, theirs)) {
                val keep = mine.map { local[it] }.filter { it.role != MessageRole.ASSISTANT }
                for (k in mine.reversed()) out.removeAt(k)
                out.addAll(mine.first, keep + keepTime(mineReply, theirs))
                changed = true
            }
            i--
            j--
        }
        return if (changed) out else null
    }

    /** 있던 답을 바꿀 때 시각은 그대로 둠. 열어 보기만 해도 시간순이 바뀌는 것을 막음 */
    private fun keepTime(old: List<ChatMessage>, new: List<ChatMessage>): List<ChatMessage> {
        val time = old.lastOrNull()?.timestamp ?: return new
        return new.map { it.copy(timestamp = time) }
    }

    private fun differs(local: List<ChatMessage>, remote: List<ChatMessage>): Boolean =
        local.joinToString("") { key(it.content) } != remote.joinToString("") { key(it.content) }

    /** 앱에 저장된 답이 읽은 답의 앞부분일 뿐인지. 쓰는 중인 답은 조금씩 늘고, 끝부분은 꾸밈이 완성되며 달라질 수 있음 */
    private fun isCutShort(local: List<ChatMessage>, remote: List<ChatMessage>): Boolean {
        val x = local.joinToString("") { key(it.content) }
        val y = remote.joinToString("") { key(it.content) }
        return x.isNotEmpty() && y.length > x.length && x.commonPrefixWith(y).length >= x.length - minOf(20, x.length / 10)
    }
}
