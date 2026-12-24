package com.mbta.app.terminal

import com.mbta.app.model.ChatMessage
import com.mbta.app.model.isBackgroundProgressMessage
import java.io.File

/**
 * 보고 있는 CLI 세션의 기록을 주기적으로 확인할 때, 바뀌지 않은 기록을 다시 읽지 않게 함.
 * 파일(경로·크기·수정 시각), 앱의 대화, 표시 이름이 모두 지난번에 맞춰 둔 것과 같을 때만 건너뜀.
 * 반영까지 끝난 뒤 [settled] 를 불러야 '읽음'이 됨: 읽기나 반영에 실패하면 다음 확인에서 다시 읽음
 */
class TranscriptPoll(
    private val home: () -> File = { LocalWorkspaceOps.homeDir() },
    private val read: (kind: String, cliId: String, agentName: String, home: File) -> LocalWorkspaceOps.LocalSessionHistory =
        { kind, cliId, agentName, dir -> LocalWorkspaceOps.fetchLocalSessionMessages(kind, cliId, agentName, dir) },
    private val onBackground: (cliId: String, active: Boolean) -> Unit = CliPtyBridge::updateBackgroundTaskState
) {
    private data class Stamp(val path: String, val length: Long, val modifiedAt: Long)

    private class Seen(val stamp: Stamp, val agentName: String, val appMessages: List<ChatMessage>, val background: Boolean)

    class Fetched internal constructor(
        val messages: List<ChatMessage>,
        internal val mark: Any?
    )

    private class Mark(val stamp: Stamp, val agentName: String, val background: Boolean)

    // 오래 안 본 세션의 대화를 붙들고 있지 않게 최근 것만 둠. 빠진 세션은 한 번 더 읽을 뿐임
    private val seen = object : LinkedHashMap<String, Seen>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Seen>) = size > MAX_SESSIONS
    }

    /** 새로 읽은 대화. 지난번과 같아 읽을 것이 없거나 기록 파일이 없으면 null */
    fun fetch(sessionId: String, kind: String, cliId: String, agentName: String, appMessages: List<ChatMessage>): Fetched? {
        val dir = home()
        val file = LocalWorkspaceOps.transcriptFile(kind, cliId, dir) ?: return null
        // 읽기 전에 재어 둠: 읽는 사이에 붙은 줄은 다음 확인에서 다시 읽음
        val stamp = Stamp(file.path, file.length(), file.lastModified())
        val last = synchronized(seen) { seen[sessionId] }
        val isAgy = kind.equals("agy", ignoreCase = true)
        if (last != null && last.stamp == stamp && last.agentName == agentName && last.appMessages == appMessages) {
            // 읽을 때마다 하던 갱신: 그 사이 CLI 를 새로 켰거나 턴이 끝나며 바뀐 표시를 기록에 맞춤
            if (isAgy) onBackground(cliId, last.background)
            return null
        }
        val history = read(kind, cliId, agentName, dir)
        val background = isAgy && isBackgroundProgressMessage(history.messages.lastOrNull())
        return Fetched(history.messages, if (history.complete) Mark(stamp, agentName, background) else null)
    }

    /** [fetched] 를 반영했고 앱의 대화가 [appMessages] 이면 더 바꿀 것이 없음 */
    fun settled(sessionId: String, fetched: Fetched, appMessages: List<ChatMessage>) {
        val mark = fetched.mark as? Mark ?: return
        synchronized(seen) { seen[sessionId] = Seen(mark.stamp, mark.agentName, appMessages, mark.background) }
    }

    private companion object {
        const val MAX_SESSIONS = 16
    }
}
