package com.mbta.app.terminal

import com.mbta.app.chat.RemoteMerge
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TranscriptPollTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var home: File
    private lateinit var poll: TranscriptPoll
    private var parses = 0
    private var failNext = false
    private val background = mutableListOf<Pair<String, Boolean>>()
    private var app: List<ChatMessage> = emptyList()

    @Before
    fun setUp() {
        home = tmp.newFolder("home")
        poll = newPoll()
    }

    private fun newPoll() = TranscriptPoll(
        home = { home },
        read = { kind, cliId, agentName, dir ->
            parses++
            val history = LocalWorkspaceOps.fetchLocalSessionMessages(kind, cliId, agentName, dir)
            if (failNext) history.copy(messages = emptyList(), complete = false).also { failNext = false } else history
        },
        onBackground = { id, active -> background += id to active }
    )

    private fun user(text: String) = """{"type":"user","message":{"content":"$text"}}"""
    private fun ai(text: String) = """{"type":"assistant","message":{"content":[{"type":"text","text":"$text"}]}}"""

    private fun claude(id: String, vararg lines: String, dir: String = "-p"): File =
        File(home, ".claude/projects/$dir/$id.jsonl").apply {
            parentFile!!.mkdirs()
            writeText(lines.joinToString("") { it + "\n" })
        }

    private fun agy(id: String, vararg lines: String, name: String = "transcript_full.jsonl"): File =
        File(home, ".gemini/antigravity-cli/brain/$id/.system_generated/logs/$name").apply {
            parentFile!!.mkdirs()
            writeText(lines.joinToString("") { it + "\n" })
        }

    /** MainScreen 의 확인 한 번과 같은 순서: 읽고, 반영하고, 더 바꿀 것이 없으면 '읽음' */
    private fun check(session: String = "s", kind: String = "claude", id: String = "c1", agent: String = "Claude", apply: Boolean = true): Boolean {
        val fetched = poll.fetch(session, kind, id, agent, app) ?: return false
        if (!apply) return true
        RemoteMerge.merge(app, fetched.messages)?.let { app = it }
        if (RemoteMerge.merge(app, fetched.messages) == null) poll.settled(session, fetched, app)
        return true
    }

    private fun texts() = app.map { it.content }

    @Test
    fun `안 바뀐 기록은 다시 해석하지 않는다`() {
        claude("c1", user("질문"), ai("답"))
        assertTrue(check())
        assertEquals(listOf("질문", "답"), texts())
        repeat(50) { assertFalse(check()) }
        assertEquals(1, parses)
    }

    @Test
    fun `기록이 늘면 바로 다음 확인에서 읽는다`() {
        val file = claude("c1", user("질문"), ai("답"))
        check()
        file.appendText(user("다음") + "\n" + ai("둘째 답") + "\n")
        assertTrue(check())
        assertEquals(listOf("질문", "답", "다음", "둘째 답"), texts())
        assertFalse(check())
        assertEquals(2, parses)
    }

    @Test
    fun `크기가 같아도 수정 시각이 바뀌면 읽는다`() {
        val file = claude("c1", user("질문"), ai("답가"))
        check()
        val at = file.lastModified()
        file.writeText(user("질문") + "\n" + ai("답나") + "\n")
        file.setLastModified(at + 5_000)
        assertTrue(check())
        assertEquals(listOf("질문", "답나"), texts())
    }

    @Test
    fun `읽는 사이에 붙은 줄은 다음 확인에서 읽는다`() {
        val file = claude("c1", user("질문"), ai("답"))
        val racing = TranscriptPoll({ home }, { kind, id, agent, dir ->
            LocalWorkspaceOps.fetchLocalSessionMessages(kind, id, agent, dir).also { file.appendText(ai("뒤늦은 줄") + "\n") }
        }, { _, _ -> })
        val first = racing.fetch("s", "claude", "c1", "Claude", emptyList())!!
        racing.settled("s", first, first.messages)
        assertNotNull(racing.fetch("s", "claude", "c1", "Claude", first.messages))
    }

    @Test
    fun `다른 세션과 다른 대화는 따로 읽는다`() {
        claude("c1", user("하나"), ai("답1"))
        claude("c2", user("둘"), ai("답2"))
        check(session = "a", id = "c1")
        val first = app
        app = emptyList()
        assertTrue(check(session = "b", id = "c2"))
        assertEquals(listOf("둘", "답2"), texts())
        // 번갈아 봐도 다시 읽지 않음
        assertFalse(check(session = "b", id = "c2"))
        app = first
        assertFalse(check(session = "a", id = "c1"))
        assertEquals(2, parses)
        // 같은 세션이 다른 CLI 대화로 바뀌면 읽음
        assertTrue(check(session = "a", id = "c2"))
    }

    @Test
    fun `같은 대화의 기록이 다른 폴더로 옮겨지면 읽는다`() {
        val old = claude("c1", user("질문"), ai("답"))
        check()
        claude("c1", user("질문"), ai("답"), dir = "-q").setLastModified(old.lastModified())
        old.delete()
        assertTrue(check())
    }

    @Test
    fun `앱의 대화만 바뀌면 한 번 다시 읽는다`() {
        claude("c1", user("질문"), ai("답"))
        check()
        app = emptyList() // 대화 비우기
        assertTrue(check())
        assertEquals(listOf("질문", "답"), texts())
        assertFalse(check())
        app = app.dropLast(1) + app.last().copy(content = "답의 앞")
        assertTrue(check())
        assertEquals("답", app.last().content)
        assertFalse(check())
        app = app + ChatMessage(id = "local", role = MessageRole.SYSTEM, content = "안내")
        assertTrue(check())
        assertFalse(check())
        assertEquals(4, parses)
    }

    @Test
    fun `내용이 같은 대화 목록이면 새 목록이어도 읽지 않는다`() {
        claude("c1", user("질문"), ai("답"))
        check()
        app = app.map { it.copy() }
        assertFalse(check())
    }

    @Test
    fun `연결 이름이 바뀌면 읽는다`() {
        claude("c1", user("질문"), ai("답"))
        check()
        assertTrue(check(agent = "새 이름"))
    }

    @Test
    fun `읽기에 실패하면 읽음으로 남기지 않는다`() {
        claude("c1", user("질문"), ai("답"))
        failNext = true
        assertTrue(check())
        assertTrue(app.isEmpty())
        assertTrue(check())
        assertEquals(listOf("질문", "답"), texts())
        assertFalse(check())
    }

    @Test
    fun `반영하지 못하면 다음에 다시 읽는다`() {
        claude("c1", user("질문"), ai("답"))
        repeat(3) { assertTrue(check(apply = false)) }
        assertEquals(3, parses)
        assertTrue(check())
        assertFalse(check())
    }

    @Test
    fun `기록 파일이 없으면 해석하지 않고 생기면 읽는다`() {
        assertFalse(check())
        assertNull(LocalWorkspaceOps.transcriptFile("claude", "c1", home))
        assertNull(LocalWorkspaceOps.transcriptFile("claude", "", home))
        assertNull(LocalWorkspaceOps.transcriptFile("codex", "c1", home))
        assertEquals(0, parses)
        claude("c1", user("질문"), ai("답"))
        assertTrue(check())
    }

    @Test
    fun `끝까지 읽은 기록만 complete 다`() {
        assertFalse(LocalWorkspaceOps.fetchLocalSessionMessages("claude", "c1", "Claude", home).complete)
        claude("c1", user("질문"))
        assertTrue(LocalWorkspaceOps.fetchLocalSessionMessages("claude", "c1", "Claude", home).complete)
        val locked = agy("a1", """{"type":"USER_INPUT","content":"질문"}""")
        assertTrue(LocalWorkspaceOps.fetchLocalSessionMessages("agy", "a1", "Agy", home).complete)
        // 권한을 무시하는 계정에서는 읽기 실패를 만들 수 없음
        if (locked.setReadable(false, false) && !locked.canRead()) {
            assertFalse(LocalWorkspaceOps.fetchLocalSessionMessages("agy", "a1", "Agy", home).complete)
        }
    }

    @Test
    fun `agy 는 건너뛸 때도 백그라운드 작업 상태를 맞춘다`() {
        val file = agy(
            "a1",
            """{"type":"USER_INPUT","content":"빌드해"}""",
            """{"type":"PLANNER_RESPONSE","tool_calls":[{"name":"run_command","args":{"CommandLine":"sleep 60"}}]}"""
        )
        check(kind = "agy", id = "a1", agent = "Agy")
        assertTrue(com.mbta.app.model.isBackgroundProgressMessage(app.last()))
        assertFalse(check(kind = "agy", id = "a1", agent = "Agy"))
        assertEquals(1, parses)
        assertEquals(listOf("a1" to true), background)
        file.appendText("""{"type":"PLANNER_RESPONSE","content":"끝났습니다","status":"DONE"}""" + "\n")
        assertTrue(check(kind = "agy", id = "a1", agent = "Agy"))
        assertFalse(check(kind = "agy", id = "a1", agent = "Agy"))
        assertEquals(listOf("a1" to true, "a1" to false), background)
        assertEquals(2, parses)
    }

    @Test
    fun `agy 의 원문 기록이 나중에 생기면 그 파일을 읽는다`() {
        agy("a1", """{"type":"USER_INPUT","content":"질문"}""", name = "transcript.jsonl")
        check(kind = "agy", id = "a1")
        assertFalse(check(kind = "agy", id = "a1"))
        agy("a1", """{"type":"USER_INPUT","content":"질문"}""")
        assertTrue(check(kind = "agy", id = "a1"))
    }

    @Test
    fun `오래 안 본 세션은 잊고 다시 읽는다`() {
        claude("c1", user("질문"), ai("답"))
        check(session = "first")
        val kept = app
        repeat(16) { app = kept; check(session = "s$it") }
        app = kept
        assertTrue(check(session = "first"))
    }
}
