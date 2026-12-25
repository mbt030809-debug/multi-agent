package com.mbta.app.chat

import com.mbta.app.agent.AgentReply
import com.mbta.app.model.AgentSession
import com.mbta.app.model.AiConnection
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.Project

/**
 * 일반 대화 실행이 화면·안드로이드 기능을 쓰는 통로.
 * 값을 읽는 함수는 호출 시점의 최신 값을 돌려준다.
 */
interface ChatEnv {
    /** 전체 연결 목록 (라벨 계산용) */
    fun connectionList(): List<AiConnection>
    /** 사용 설정된 연결 목록 */
    fun enabledConnections(): List<AiConnection>
    /** 세션이 속한 프로젝트 (찾지 못하면 선택된 프로젝트) */
    fun projectFor(session: AgentSession): Project
    /** 프로젝트 지침·작업 경로를 메시지에 붙일지 */
    fun projectContextOn(): Boolean
    /** 화면에서 지금 보고 있는 세션 id */
    fun currentActiveSessionId(): String
    /** 앱이 현재 포그라운드(화면에 켜져 있음)인지 여부 */
    fun isAppForeground(): Boolean = true
    /**
     * 사용자가 지금 그 세션 화면을 보고 있는지. 끝난 답이 '새 결과(완료 미확인)'로 남을지 정함.
     * 같은 세션이 선택돼 있어도 앱이 백그라운드이거나 폴더 본문을 보고 있으면 보고 있는 게 아님
     */
    fun isSessionInView(sessionId: String): Boolean = currentActiveSessionId() == sessionId && isAppForeground()
    /** 짧은 안내 (long=false 면 짧게) */
    fun toast(message: String, long: Boolean)
    /** 알림 (백그라운드·상단 카드 등) */
    fun notifyEvent(sessionId: String, title: String, body: String, isUrgent: Boolean, actions: List<String>)
    /** 답 하나의 토큰 사용량과 한도 표시 반영 */
    fun recordReplyUsage(conn: AiConnection, reply: AgentReply)
    /** 앱이 주기적으로 조회해 둔 연결별 남은 5시간 한도(%). 모르거나 리셋 시각이 지났으면 null */
    fun quotaPercentOf(conn: AiConnection): Int? = null
    /** 웹 질문 카드를 건너뜀 (결과를 onResult 로 알림) */
    /** 웹 쪽 진행 중 요청 취소 */
    fun cancelWebRequest(key: String)
    /** 응답 중인 웹에 작업을 멈추지 않고 글을 넣음. 웹이 받지 않으면 false */
    suspend fun insertWhileAnswering(key: String, kind: ConnectionKind, text: String): Boolean = false
    /** 브리지(CLI·원격) 쪽 세션 취소 */
    suspend fun cancelBridgeSession(sessionId: String)

    /** 웹 중지 뒤 대기열 전송 전 대기 시간(ms) */
    val webCancelDelayMs: Long get() = 1200L
    /** 작업 폴더의 프로젝트 규칙 파일(CLAUDE.md/GEMINI.md 등) 읽기 */
    suspend fun fetchProjectRules(cwd: String): String = ""
    /** 전역 지침(CLAUDE.md·GEMINI.md 통합본) 읽기. 꺼져 있거나 없으면 빈 글 */
    suspend fun fetchGlobalRules(): String = ""
    /** 통합 스킬(SKILL.md) 본문 조회 (API·웹 AI 에서 /스킬명 호출 시 자동 확장용) */
    suspend fun fetchSkillContent(name: String): String = ""
    /** AI 요청 시 A2UI 우선 사용 안내를 자동으로 붙일지 */
    fun a2uiAutoPromptOn(): Boolean = false
    /** 일반 세션 첫 응답 완료 후 비어 있는 역할을 AI로 자동 요약할지 */
    fun autoInferRoleOnReply(): Boolean = false
    /** AI 가 이 대화에 스스로 붙인 제목 (CLI 기록, 웹 화면의 제목). 없으면 빈 글 */
    suspend fun conversationTitle(session: AgentSession, conn: AiConnection): String = ""
    /** 도구 없는 AI 에 위키 표식([[WIKI:]]·[[WIKI+]]) 안내를 붙이고 표식을 처리할지 */
    fun wikiOn(): Boolean = false

    /** 웹 AI 의 답에서 남길 사실을 위키에 저장 (설정이 켜져 있을 때) */
    fun wikiAutoSave(question: String, answer: String) {}
    /** 브리지 위키 검색. 결과 줄들, 또는 실패 안내 */
    suspend fun wikiSearch(query: String): String = ""
    /** 브리지 위키에 사실 한 줄 기록. 결과 안내 (실패면 이유) */
    suspend fun wikiRecord(record: WikiLookup.Record): String = ""
    /** 오케 v2 진입점. null 이면 기존 경로만 쓴다 (기본) */
    fun orchV2(): com.mbta.app.chat.v2.OrchV2Entry? = null
    /** 해당 세션에서 오케 v2(메인·머지·워커)가 현재 실행 중인지. 일반 전송과의 상호 대기열 판정에 씀 */
    fun isOrchBusy(sessionId: String): Boolean = false
    /** 오케 메인이 답을 쓰거나 앞 글을 접수하는 중인지 (워커만 도는 것은 세지 않음). 오케 글을 대기열에 세울지 판정에 씀 */
    fun isOrchMainBusy(sessionId: String): Boolean = false
}
