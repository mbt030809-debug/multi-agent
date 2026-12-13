package com.mbta.app.debug

import com.mbta.app.chat.DeferredRound
import com.mbta.app.model.AgentSession
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.FLOW_DONE
import com.mbta.app.model.FLOW_FAILED
import com.mbta.app.model.FLOW_RUNNING
import com.mbta.app.model.FlowChart
import com.mbta.app.model.FlowStep
import com.mbta.app.model.FlowTask
import com.mbta.app.model.MessageRole
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DebugDumpTest {
    private val secretChat = "SECRET-대화-내용-아주-길게-" + "x".repeat(300)

    private fun main(chart: FlowChart? = null, limitAt: Long = 0L) = AgentSession(
        id = "main0001-aaaa", title = "메인", workDir = "/p/app", isFolderMain = true, mainAiChosen = true,
        flowChart = chart, limitResumeAt = limitAt, limitResumeTries = 1,
        messages = listOf(ChatMessage("m1", MessageRole.ASSISTANT, secretChat))
    )

    private fun sub(id: String, last: ChatMessage? = null, created: Long = 1L) = AgentSession(
        id = id, title = "서브 $id", workDir = "/p/app", createdAt = created, messages = listOfNotNull(last)
    )

    private fun input(
        sessions: List<AgentSession>, sending: Set<String> = emptySet(), unread: Set<String> = emptySet(),
        folder: String? = "/p/app", deferred: List<DeferredRound> = emptyList()
    ) = DumpInput(
        appVersion = "0.8.72-test241", nowMs = 1000L, clockOffsetMs = 5L, foreground = true,
        activeSessionId = "main0001-aaaa", activeFolderKey = folder, sessions = sessions, sending = sending,
        activeJobs = emptySet(), queued = mapOf("main0001-aaaa" to 2), unreadDone = unread, compacting = emptyMap(),
        webQuestion = emptySet(), deferred = deferred
    )

    private fun JsonObject.folder0() = this["folders"]!!.jsonArray[0].jsonObject

    @Test
    fun 폴더_메인창이_열려_있으면_창_종류가_folderMain() {
        val d = buildDump(input(listOf(main(), sub("sub00001"))))
        assertEquals("folderMain", d["window"]!!.jsonObject["kind"]!!.jsonPrimitive.content)
        assertEquals("session", buildDump(input(listOf(main()), folder = null))["window"]!!.jsonObject["kind"]!!.jsonPrimitive.content)
        assertEquals(2, d["counts"]!!.jsonObject["queuedPrompts"]!!.jsonPrimitive.int)
    }

    @Test
    fun 서브가_응답_중이면_폴더_탭_마크가_WORKING_이고_그_단계는_RUNNING() {
        val chart = FlowChart(steps = listOf(FlowStep("s1", "단계", tasks = listOf(FlowTask("sub00001", "t", FLOW_DONE, "r1")))))
        val d = buildDump(input(listOf(main(chart), sub("sub00001")), sending = setOf("sub00001")))
        val f = d.folder0()
        assertEquals("WORKING", f["tabMark"]!!.jsonArray[0].jsonPrimitive.content)
        assertEquals("RUNNING", f["flow"]!!.jsonObject["steps"]!!.jsonArray[0].jsonObject["status"]!!.jsonPrimitive.content)
    }

    @Test
    fun 메인이_계획_중이면_서브가_쉬어도_탭_마크에_메인이_들어간다() {
        val d = buildDump(input(listOf(main(), sub("sub00001")), sending = setOf("main0001-aaaa")))
        assertEquals("WORKING", d.folder0()["tabMark"]!!.jsonArray[0].jsonPrimitive.content)
    }

    @Test
    fun 한도_재개_예약과_흐름도_기록이_덤프에_나온다() {
        val chart = FlowChart(steps = listOf(FlowStep("s1", "한도", tasks = listOf(FlowTask("sub00001", "t", FLOW_FAILED, "run-1234567890", resumeAt = 777L)))), updatedAt = 9L)
        val f = buildDump(input(listOf(main(chart, limitAt = 555L), sub("sub00001")))).folder0()
        assertEquals(555L, f["limitResumeAt"]!!.jsonPrimitive.long)
        assertEquals(1, f["limitResumeTries"]!!.jsonPrimitive.int)
        val task = f["flow"]!!.jsonObject["steps"]!!.jsonArray[0].jsonObject["tasks"]!!.jsonArray[0].jsonObject
        assertEquals(777L, task["resumeAt"]!!.jsonPrimitive.long)
        assertEquals("failed", task["status"]!!.jsonPrimitive.content)
        assertEquals("ATTENTION", f["flow"]!!.jsonObject["steps"]!!.jsonArray[0].jsonObject["status"]!!.jsonPrimitive.content)
    }

    @Test
    fun 서브_번호는_만든_순서이고_메인은_번호가_없다() {
        val d = buildDump(input(listOf(main(), sub("subbbbbb", created = 20L), sub("subaaaaa", created = 10L))))
        val byId = d["sessions"]!!.jsonArray.map { it.jsonObject }.associateBy { it["id"]!!.jsonPrimitive.content }
        assertEquals(1, byId["subaaaaa"]!!["subNo"]!!.jsonPrimitive.int)
        assertEquals(2, byId["subbbbbb"]!!["subNo"]!!.jsonPrimitive.int)
        assertTrue(byId["main0001"]!!["subNo"] is kotlinx.serialization.json.JsonNull)
    }

    @Test
    fun 덤프에_대화_내용이_새지_않고_긴_글은_길이와_앞_글자만() {
        val text = buildDump(input(listOf(main(), sub("sub00001", ChatMessage("m2", MessageRole.USER, "토큰 sk-abcdef123456789 입니다"))))).toString()
        assertFalse(text.contains("SECRET-대화-내용-아주"))
        assertFalse(text.contains("sk-abcdef"))
        assertTrue(text.contains("${secretChat.length}자"))
    }

    @Test
    fun 미확인_완료는_DONE_NEW_이고_보관_라운드_수가_나온다() {
        val d = buildDump(input(
            listOf(main(), sub("sub00001", ChatMessage("m3", MessageRole.ASSISTANT, "끝"))), unread = setOf("sub00001"),
            deferred = listOf(DeferredRound("round-id-1", "main0001-aaaa", 2, "t", "p", emptyMap(), emptySet(), setOf("sub00001")))
        ))
        val s = d["sessions"]!!.jsonArray.map { it.jsonObject }.first { it["id"]!!.jsonPrimitive.content == "sub00001" }
        assertEquals("DONE_NEW", s["badge"]!!.jsonPrimitive.content)
        assertEquals(1, d.folder0()["deferredRounds"]!!.jsonArray.size)
        assertEquals(1, d["unreadDoneIds"]!!.jsonArray.size)
    }

    @Test
    fun 오류로_끝난_서브는_ERROR() {
        val d = buildDump(input(listOf(main(), sub("sub00001", ChatMessage("m4", MessageRole.ASSISTANT, "x", isError = true)))))
        val s = d["sessions"]!!.jsonArray.map { it.jsonObject }.first { it["id"]!!.jsonPrimitive.content == "sub00001" }
        assertEquals("ERROR", s["badge"]!!.jsonPrimitive.content)
    }
}
