package com.mbta.app.chat

import com.mbta.app.model.AgentSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionNamingTest {
    private fun session(title: String) = AgentSession(id = "s", title = title)

    @Test
    fun onlyNumberedNamesAreDefault() {
        assertEquals(listOf(true, true, true, false, false, false), listOf("세션 1", " 세션 10 ", "", "세션 정리", "주식", "세션 10 복사").map(SessionNaming::isDefault))
    }

    @Test
    fun titlesAreCleanedAndUselessOnesRejected() {
        assertEquals("주식 앱 실행 오류", SessionNaming.clean("**주식 앱 실행 오류**."))
        assertEquals(listOf("여행 계획", "여행 계획", "여행 계획"), listOf("여행 계획 - Claude", "ChatGPT - 여행 계획", "여행 계획 | Google Gemini").map(SessionNaming::clean))
        val useless = listOf(null, "", "  ", "ChatGPT", "Google Gemini", "새 채팅", "New chat", "[[WIKI: streaming bug]]", "https://a.b/c", "가")
        assertEquals(emptyList<String?>(), useless.filter { SessionNaming.clean(it).isNotEmpty() })
        // 도구 이름이 들어간 진짜 제목은 남김
        assertEquals("Claude 설정 정리", SessionNaming.clean("Claude 설정 정리"))
    }

    @Test
    fun longNamesAreCutBetweenWords() {
        val name = SessionNaming.clean("아주 긴 제목을 가진 대화의 이름을 낱말 사이에서 자르는지 보는 시험")
        assertTrue(name, name.length <= 30 && "아주 긴 제목을 가진 대화의 이름을 낱말 사이에서 자르는지 보는 시험".startsWith("$name "))
    }

    @Test
    fun requestsSkipGreetingsAndBareLinks() {
        assertEquals("깃허브 웹툰뷰어 확인해 줘", SessionNaming.fromRequests(listOf("ㅎㅇ", "https://github.com/a/b 깃허브 웹툰뷰어 확인해 줘")))
        assertEquals("threads.com", SessionNaming.fromRequests(listOf("https://www.threads.com/@x/post/1?s=2")))
        assertEquals("", SessionNaming.fromRequests(listOf("ㅎㅇ", "/compact")))
    }

    @Test
    fun roleSetByTheUserBecomesTheNameOfAnUnnamedSession() {
        val pinned = session("세션 2").copy(role = "백엔드", rolePinnedByUser = true)
        assertTrue(SessionNaming.needsName(pinned))
        val named = SessionNaming.named(pinned, "다른 제목", final = true)
        assertEquals("백엔드" to "백엔드", named.title to named.role)
        assertFalse(SessionNaming.needsName(named))
        assertFalse(SessionNaming.needsName(session("세션 2").copy(isFolderMain = true)))
    }
}
