package com.mbta.app.debug

import com.mbta.app.chat.ChatRunState
import com.mbta.app.data.SessionRepository
import com.mbta.app.data.SessionStorage
import com.mbta.app.model.AgentSession
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.MessageRole
import com.mbta.app.ui.AppProbe
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DebugCommandsTest {

    private class FakeStorage(initial: List<AgentSession>) : SessionStorage {
        private var data = initial
        override fun loadSessions(): List<AgentSession> = data
        override fun saveSessions(sessions: List<AgentSession>) { data = sessions }
    }

    @After
    fun tearDown() {
        AppProbe.unbind()
    }

    @Test
    fun 세션이름으로_조회_읽기_보고_PTY상태를_adb없이_수행한다() {
        val sessA = AgentSession(
            id = "sess_1111aaaa",
            title = "번역",
            workDir = "/home/taobao",
            messages = listOf(
                ChatMessage("m1", MessageRole.USER, "점검해"),
                ChatMessage("m2", MessageRole.ASSISTANT, "점검 완료", agentName = "Claude")
            )
        )
        val sessB = AgentSession(
            id = "sess_2222bbbb",
            title = "mbta",
            workDir = "/home/mbta",
            messages = listOf(ChatMessage("m3", MessageRole.ASSISTANT, "대기 중"))
        )
        val repo = SessionRepository(FakeStorage(listOf(sessA, sessB)), restoreInterrupted = false)
        val chatState = ChatRunState()
        val reported = mutableListOf<Triple<String, String, String>>()
        AppProbe.bind(
            AppProbe.Handle(
                repo = repo,
                chatState = chatState,
                activeSessionId = { sessB.id },
                activeFolderKey = { null },
                foreground = { true },
                openSession = {},
                sendText = { _, _ -> true },
                reportToSession = { sid, sender, body ->
                    reported.add(Triple(sid, sender, body))
                    true
                },
                ptySnapshots = {
                    listOf(
                        AppProbe.PtySnapshot(
                            sessionId = sessA.id,
                            status = "TUI 대기",
                            hasOverlay = false,
                            hasQuestion = false,
                            hasBgTasks = false,
                            progressTail = listOf("run_command(git status)")
                        )
                    )
                },
                webLogsText = { "line1\nline2" }
            )
        )

        val cmds = DebugCommands(DebugLog(clock = { 100L }, out = {})) { DebugResult(true, "ok") }

        val listRes = cmds.run("sessions", "", "")
        assertTrue(listRes.ok)
        assertEquals(2, listRes.payload.jsonArray.size)

        val readRes = cmds.run("read", "번역", "5")
        assertTrue(readRes.ok)
        assertEquals(2, readRes.payload.jsonObject["messages"]!!.jsonArray.size)
        assertEquals("점검 완료", readRes.payload.jsonObject["messages"]!!.jsonArray[1].jsonObject["content"]!!.jsonPrimitive.content)

        val reportRes = cmds.run("report", "mbta", "번역 세션에서 버그 1건 보고합니다.")
        assertTrue(reportRes.ok)
        assertEquals(1, reported.size)
        assertEquals(sessB.id, reported[0].first)
        assertEquals("번역 세션에서 버그 1건 보고합니다.", reported[0].third)

        val ptyRes = cmds.run("pty-status", "", "")
        assertTrue(ptyRes.ok)
        assertEquals(1, ptyRes.payload.jsonArray.size)
        assertEquals("TUI 대기", ptyRes.payload.jsonArray[0].jsonObject["status"]!!.jsonPrimitive.content)

        val webLogsRes = cmds.run("web-logs", "10", "")
        assertTrue(webLogsRes.ok)
        assertEquals(2, webLogsRes.payload.jsonArray.size)

        assertTrue(LocalIpcServer.constantTimeEquals("abc123", "abc123"))
        assertFalse(LocalIpcServer.constantTimeEquals("abc123", "abc124"))
        assertFalse(LocalIpcServer.constantTimeEquals("", ""))
    }

    private fun bindFolder(sessions: List<AgentSession>, reflect: Boolean = true): Pair<DebugCommands, () -> String> {
        var active = ""
        AppProbe.bind(
            AppProbe.Handle(
                repo = SessionRepository(FakeStorage(sessions), restoreInterrupted = false),
                chatState = ChatRunState(),
                activeSessionId = { active },
                activeFolderKey = { null },
                foreground = { true },
                openSession = { if (reflect) active = it },
                sendText = { _, _ -> true },
                reportToSession = { _, _, _ -> true },
                ptySnapshots = { emptyList() },
                webLogsText = { "" }
            )
        )
        return DebugCommands(DebugLog(clock = { 100L }, out = {})) { DebugResult(true, "ok") } to { active }
    }

    private val folderSessions = listOf(
        AgentSession(id = "sess_old0", title = "보관", workDir = "/home/p", archived = true),
        AgentSession(id = "sess_1111", title = "첫째", workDir = "/home/p/"),
        AgentSession(id = "sess_2222", title = "메인", workDir = "/home/p", isFolderMain = true),
        AgentSession(id = "sess_arch", title = "보관만", workDir = "/home/q", archived = true)
    )

    @Test
    fun 폴더_경로나_세션id로_그_폴더의_세션을_연다() {
        val (cmds, active) = bindFolder(folderSessions)
        assertTrue(cmds.run("open-folder", "/home/p/", "").ok)
        assertEquals("sess_2222", active())
        assertTrue(cmds.run("open-folder", "sess_1111", "").ok)
        assertEquals("sess_2222", active())
    }

    @Test
    fun 폴더_메인이_없으면_보관하지_않은_첫_세션을_연다() {
        val (cmds, active) = bindFolder(folderSessions.filterNot { it.isFolderMain })
        assertTrue(cmds.run("open-folder", "/home/p", "").ok)
        assertEquals("sess_1111", active())
    }

    @Test
    fun 없는_폴더_보관만_있는_폴더_열기_미반영은_실패() {
        val (cmds, active) = bindFolder(folderSessions)
        assertFalse(cmds.run("open-folder", "/home/none", "").ok)
        assertFalse(cmds.run("open-folder", "/home/q", "").ok)
        assertFalse(cmds.run("open-folder", "", "").ok)
        assertEquals("", active())
        val (stuck, _) = bindFolder(folderSessions, reflect = false)
        assertFalse(stuck.run("open-folder", "/home/p", "").ok)
    }

    @Test
    fun v2_status_는_줄을_payload_배열로_모두_보내고_비밀은_가린다() {
        val cmds = DebugCommands(DebugLog(clock = { 100L }, out = {})) { DebugResult(true, "ok") }
        val lines = (1..20).flatMap { listOf("folder=sess_$it", "t$it 상태=running 제목=긴 작업 이름 $it") } + "token=abcdef123456"
        val res = cmds.v2StatusResult(lines)
        assertTrue(res.ok)
        assertEquals("folders=20 lines=41", res.message)
        val sent = res.payload.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(lines.dropLast(1), sent.dropLast(1))
        assertFalse("abcdef123456" in sent.last())

        assertEquals("엔진 없음", cmds.v2StatusResult(null).message)
    }
}
