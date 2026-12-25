package com.mbta.app.chat

import com.mbta.app.model.WebMedia
import com.mbta.app.model.InterruptedMessages
import com.mbta.app.agent.stripAskMarker
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.FROM_LOG_ID_PREFIX
import com.mbta.app.model.MessageRole
import com.mbta.app.model.QUESTION_ANSWER_ID_PREFIX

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

    /**
     * 이 세션의 대화를 맞출 CLI 기록의 대화 ID. 읽을 것이 없으면 "".
     * 압축·비우기 뒤 새 대화로 시작하기 전에는 [saved] 가 압축 전 대화이므로 읽지 않음.
     * Claude 는 늘 [saved] 로 이어가므로 세션에 옛 ID 가 남아 있어도 [saved] 를 먼저 씀
     */
    fun cliIdToRead(session: com.mbta.app.model.AgentSession, kind: String, saved: String): String = when {
        session.freshConversation -> ""
        kind == "claude" -> saved.ifBlank { session.cliSessionId }
        else -> session.cliSessionId.ifBlank { saved }
    }

    /** 반영한 새 목록. 바꿀 것이 없거나 위치를 찾지 못하면 null (앱의 대화를 지우거나 겹쳐 붙이지 않음) */
    fun merge(local: List<ChatMessage>, fetched: List<ChatMessage>): List<ChatMessage>? {
        if (fetched.isEmpty()) return null
        // 질문 카드의 답은 웹 화면에 사용자 글로 남지 않음: 읽은 목록에 없는 것은 빼고 맞춘 뒤 제자리에 되돌림
        val theirUsers = fetched.filter { it.role == MessageRole.USER }
        val hidden = local.filter { m -> m.id.startsWith(QUESTION_ANSWER_ID_PREFIX) && theirUsers.none { same(m, it) } }
        if (hidden.isNotEmpty()) {
            val ids = hidden.mapTo(HashSet()) { it.id }
            return merge(local.filterNot { it.id in ids }, fetched)?.let { putBack(it, local, ids) }
        }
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
        val newTail = if (replace) tail.filter { it.role != MessageRole.ASSISTANT } + keepTimeAndMeta(localReply, remoteReply) else tail
        return head + newTail + newTurns
    }

    /** 빼 두었던 글([ids])을 앞에 있던 글 바로 뒤에 넣음. 앞의 글이 바뀌어 사라졌으면 더 앞의 글을 찾음 */
    private fun putBack(merged: List<ChatMessage>, before: List<ChatMessage>, ids: Set<String>): List<ChatMessage> {
        val out = merged.toMutableList()
        before.forEachIndexed { i, m ->
            if (m.id !in ids) return@forEachIndexed
            val prev = (i - 1 downTo 0).firstNotNullOfOrNull { k -> out.indexOfFirst { it.id == before[k].id }.takeIf { it >= 0 } }
            out.add((prev ?: -1) + 1, m)
        }
        return out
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

    private const val PROGRESS_BLOCK_SEP = "\n\n${com.mbta.app.model.PROGRESS_LOG_HEADER}"

    /**
     * 완료된 로컬 답 뒤에 붙은 `\n\n⏳ 작업 진행 로그:...` 는 기록 파일 파서가 생략하므로
     * 비교 시 본문만 꺼낸다. 진행 전용 말풍선(`⏳ 작업 진행 로그:` 로 시작)은 그대로 둔다.
     */
    private fun bodyForCompare(content: String): String {
        val idx = content.indexOf(PROGRESS_BLOCK_SEP)
        return if (idx > 0) content.substring(0, idx) else content
    }

    /** 읽는 방식에 따라 기호·줄바꿈이 달라서 글자와 숫자만 비교 */
    private fun key(content: String): String {
        val text = WebMedia.compareKey(stripAttMarker(stripAskMarker(bodyForCompare(content)))).lowercase()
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
                out.addAll(mine.first, keep + keepTimeAndMeta(mineReply, theirs))
                changed = true
            }
            i--
            j--
        }
        return if (changed) out else null
    }

    /**
     * 있던 답을 바꿀 때 시각을 유지하고, 본문이 같은 완료 로컬 말풍선은 ID·작업 로그·토큰·모델 표시를 보존한다.
     * 본문이 달라 기록의 글로 바꾸는 답(중간 설명이 붙은 글 등)에는 있던 답의 토큰과 걸린 시간만 옮긴다. 기록의 글에는 그 값이 없음.
     * (ID 가 바뀌면 A2UI 버튼 잠금·질문 무시가 풀리고, 작업 로그·토큰 수가 증발하는 것을 막음)
     */
    private fun keepTimeAndMeta(old: List<ChatMessage>, new: List<ChatMessage>): List<ChatMessage> {
        val time = old.lastOrNull()?.timestamp
        val usableOld = old.filter {
            !it.isError &&
                !InterruptedMessages.isChecking(it) &&
                !com.mbta.app.model.isBackgroundProgressMessage(it)
        }
        val used = BooleanArray(usableOld.size)
        val merged = new.map { incoming ->
            val incKey = key(incoming.content)
            val matchIdx = if (incKey.isNotEmpty() && !incoming.isError && !com.mbta.app.model.isBackgroundProgressMessage(incoming)) {
                usableOld.indices.firstOrNull { i -> !used[i] && key(usableOld[i].content) == incKey }
            } else null
            when {
                matchIdx != null -> {
                    used[matchIdx] = true
                    usableOld[matchIdx]
                }
                time != null -> incoming.copy(timestamp = time)
                else -> incoming
            }
        }
        val replaced = usableOld.filterIndexed { i, _ -> !used[i] }
        val last = merged.lastOrNull() ?: return merged
        val hasStats = last.inputTokens > 0L || last.outputTokens > 0L || last.elapsedMs > 0L
        if (replaced.isEmpty() || hasStats || last.isError || com.mbta.app.model.isBackgroundProgressMessage(last)) return merged
        return merged.dropLast(1) + last.copy(
            inputTokens = replaced.sumOf { it.inputTokens },
            outputTokens = replaced.sumOf { it.outputTokens },
            elapsedMs = replaced.sumOf { it.elapsedMs }
        )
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
