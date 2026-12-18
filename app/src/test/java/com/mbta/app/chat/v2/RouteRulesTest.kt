package com.mbta.app.chat.v2

import com.mbta.app.model.orch2.TaskState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteRulesTest {
    private val running = listOf(OpenTask("t1", TaskState.RUNNING))
    private val waiting = listOf(OpenTask("t1", TaskState.WAITING_USER))
    private val approval = listOf(OpenTask("t1", TaskState.WAITING_APPROVAL))

    private fun decided(text: String, tasks: List<OpenTask> = running, reply: String? = null): RuleResult.Decided {
        val r = classifyByRule(Incoming(1, text, reply), tasks)
        assertTrue("규칙으로 정해져야 함: $text → $r", r is RuleResult.Decided)
        return r as RuleResult.Decided
    }

    @Test
    fun newCommandIsNew() {
        listOf("/new", "/new 로그인 화면 고쳐줘", "/new  파일 정리", "/new\n버그 수정", "/new 스타일 바꿔").forEach {
            assertEquals(it, Route.NEW, decided(it).route)
        }
    }

    @Test
    fun taskCommandFollowsExistingTaskOnly() {
        listOf("/t1 진행 상황?", "/t1 다음은", "/t1", "/t1 추가 요청", "/t1 확인").forEach {
            val d = decided(it)
            assertEquals(it, Route.FOLLOW, d.route)
            assertEquals("t1", d.taskId)
        }
        assertEquals(Route.UNSURE, decided("/t9 없는 작업", running).route)
    }

    @Test
    fun replyToTaskMessageIsFollow() {
        listOf("그거 다시 해줘", "좋아 그렇게", "테스트도 추가", "이 부분 바꿔", "왜 실패했어", "계속해").forEach {
            val d = decided(it, reply = "t1")
            assertEquals(it, Route.FOLLOW, d.route)
            assertEquals("t1", d.taskId)
        }
    }

    @Test
    fun ackWordsAreAckWhenNoOneIsWaitingForUser() {
        listOf("고마워", "감사합니다", "ㅇㅋ", "좋아요!", "수고했어", "thanks.").forEach {
            assertEquals(it, Route.ACK, decided(it).route)
        }
    }

    @Test
    fun ackWordsAreNotRuledWhileAUserAnswerIsPending() {
        // 질문 대기 중이면 "ㅇㅋ" 도 답일 수 있으니 모델에게 넘긴다
        assertTrue(classifyByRule(Incoming(1, "ㅇㅋ"), waiting) is RuleResult.NeedModel)
        assertTrue(classifyByRule(Incoming(1, "고마워"), approval) is RuleResult.NeedModel)
    }

    @Test
    fun cancelOrApproveWordsAreUnsure() {
        listOf("취소해", "이거 중단해줘", "승인할게", "허용", "그만해", "멈춰", "중지시켜").forEach {
            assertEquals(it, Route.UNSURE, decided(it).route)
        }
    }

    @Test
    fun cancelWordWinsOverReplyAndAck() {
        assertEquals(Route.UNSURE, decided("취소해줘", reply = "t1").route)
    }

    @Test
    fun longTextWithCancelOrApproveWordIsNotCommand() {
        val t = "로그인 승인 화면의 버튼 위치가 이상해서 고치고 싶어요 확인해 주세요"
        assertTrue(t.length > CANCEL_OR_APPROVE_MAX_LEN)
        assertFalse(hasCancelOrApproveWord(t))
        assertTrue(hasCancelOrApproveWord("이거 취소해줘"))
    }

    @Test
    fun plainQuestionsAndChatNeedModel() {
        listOf("이 앱 색깔 어때?", "오늘 날씨 알려줘", "Kotlin 에서 sealed class 가 뭐야?", "점심 뭐 먹지", "테스트 몇 개 통과했어?", "그 파일 어디 있어").forEach {
            assertTrue(it, classifyByRule(Incoming(1, it), running) is RuleResult.NeedModel)
        }
    }

    @Test
    fun ruleExamplesCoverEveryRouteAtLeastSixTimes() {
        val counts = mutableMapOf<Route, Int>()
        val cases: List<Pair<String, Route>> = listOf(
            "/new 새 기능" to Route.NEW, "/new 고쳐" to Route.NEW, "/new 정리" to Route.NEW, "/new a" to Route.NEW, "/new b" to Route.NEW, "/new c" to Route.NEW,
            "/t1 ㅎ" to Route.FOLLOW, "/t1 다음" to Route.FOLLOW, "/t1 질문" to Route.FOLLOW, "/t1 x" to Route.FOLLOW, "/t1 y" to Route.FOLLOW, "/t1 z" to Route.FOLLOW,
            "고마워" to Route.ACK, "감사해요" to Route.ACK, "오케이" to Route.ACK, "굿" to Route.ACK, "수고했어" to Route.ACK, "ok" to Route.ACK,
            "고맙습니다" to Route.ACK, "땡큐" to Route.ACK, "thanks" to Route.ACK, "ㅇㅋ" to Route.ACK, "좋아요" to Route.ACK, "👍" to Route.ACK,
            "취소" to Route.UNSURE, "승인" to Route.UNSURE, "중단해" to Route.UNSURE, "허가" to Route.UNSURE, "그만" to Route.UNSURE, "멈춰줘" to Route.UNSURE,
        )
        cases.forEach { (text, want) ->
            val d = decided(text, running)
            assertEquals(text, want, d.route)
            counts[d.route] = (counts[d.route] ?: 0) + 1
        }
        Route.values().filter { it != Route.CHAT }.forEach { assertTrue("${it} 예문 6개 이상", (counts[it] ?: 0) >= 6) }
        assertTrue(cases.size >= 30)
    }

    @Test
    fun checkBeforeDispatchTurnsStaleFollowIntoUnsure() {
        val tasks = listOf(
            OpenTask("a", TaskState.RUNNING),
            OpenTask("b", TaskState.WAITING_APPROVAL),
            OpenTask("c", TaskState.CLOSED),
            OpenTask("d", TaskState.CANCELLED),
            OpenTask("e", TaskState.WAITING_USER),
        )
        assertEquals(Route.FOLLOW, checkBeforeDispatch(Route.FOLLOW, "a", tasks))
        assertEquals(Route.FOLLOW, checkBeforeDispatch(Route.FOLLOW, "e", tasks))
        assertEquals(Route.UNSURE, checkBeforeDispatch(Route.FOLLOW, "b", tasks))
        assertEquals(Route.UNSURE, checkBeforeDispatch(Route.FOLLOW, "c", tasks))
        assertEquals(Route.UNSURE, checkBeforeDispatch(Route.FOLLOW, "d", tasks))
        assertEquals(Route.UNSURE, checkBeforeDispatch(Route.FOLLOW, "gone", tasks))
        assertEquals(Route.NEW, checkBeforeDispatch(Route.NEW, null, tasks))
    }

    @Test
    fun dispatchFollowsMsgIdOrderWithoutGaps() {
        assertEquals(listOf(1L, 2L), dispatchableInOrder(listOf(2L, 1L, 3L), setOf(1L, 2L)))
        assertEquals(emptyList<Long>(), dispatchableInOrder(listOf(1L, 2L), setOf(2L)))
    }

    @Test
    fun messageBehindUnfinishedMainMessageOfSameTaskIsHeld() {
        val later = Incoming(5, "그 다음 추가")
        assertTrue(heldBehindMain(later, "t1", listOf(3L to "t1")))
        assertTrue(!heldBehindMain(later, "t2", listOf(3L to "t1")))
        assertTrue(!heldBehindMain(Incoming(2, "앞"), "t1", listOf(3L to "t1")))
        assertTrue(!heldBehindMain(later, null, listOf(3L to "t1")))
    }

    @Test
    fun routerConcurrencyLimitIsFour() {
        assertTrue(canStartRouterCall(0))
        assertTrue(canStartRouterCall(3))
        assertTrue(!canStartRouterCall(MAX_ROUTER_CONCURRENCY))
    }

    @Test
    fun routerIsCalledOnlyWhenMainIsBusy() {
        assertEquals(NeedModelAction.CallRouter, whenNeedModel(mainBusy = true))
        assertEquals(NeedModelAction.SendToMain, whenNeedModel(mainBusy = false))
    }
}
