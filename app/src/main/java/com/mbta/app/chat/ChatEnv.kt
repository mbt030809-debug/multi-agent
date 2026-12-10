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
    /** AI 가 필요할 때 LLM Wiki 를 조회하게 할지 (설정). 기본은 꺼짐 */
    fun wikiRagOn(): Boolean = false
    /** LLM Wiki 에서 검색어와 맞는 문서를 글로 가져옴. explicit 은 AI 가 직접 조회한 경우. 없거나 꺼져 있으면 빈 글 */
    suspend fun wikiContext(query: String, workDir: String, sessionId: String, explicit: Boolean = false): String = ""
    /** 화면에서 지금 보고 있는 세션 id */
    fun currentActiveSessionId(): String
    /** 앱이 현재 포그라운드(화면에 켜져 있음)인지 여부 */
    fun isAppForeground(): Boolean = true
    /** 짧은 안내 (long=false 면 짧게) */
    fun toast(message: String, long: Boolean)
    /** 알림 (백그라운드·상단 카드 등) */
    fun notifyEvent(sessionId: String, title: String, body: String, isUrgent: Boolean, actions: List<String>)
    /** 답 하나의 토큰 사용량과 한도 표시 반영 */
    fun recordReplyUsage(conn: AiConnection, reply: AgentReply)
    /** 웹 질문 카드를 건너뜀 (결과를 onResult 로 알림) */
    /** 웹 쪽 진행 중 요청 취소 */
    fun cancelWebRequest(key: String)
    /** 응답 중인 웹에 작업을 멈추지 않고 글을 넣음. 웹이 받지 않으면 false */
    suspend fun insertWhileAnswering(key: String, kind: ConnectionKind, text: String): Boolean = false
    /** 브리지(CLI·원격) 쪽 세션 취소 */
    suspend fun cancelBridgeSession(sessionId: String)
    /** 일시 오류 자동 재시도 설정 */
    /** 오케스트레이션(지휘 메인 + 서브) 실행. text 는 '@' 처리 전 정리된 글 */
    fun startOrchestration(session: AgentSession, conn: AiConnection, textRaw: String, text: String)
    /** 폴더 기반 오케스트레이션(폴더 메인 세션 → 같은 폴더 하위 세션 배분) 실행 */
    fun startFolderOrchestration(session: AgentSession, conn: AiConnection, textRaw: String, text: String) {}
    /** 폴더 메인 세션 정지 시 같은 폴더의 실행 중인 하위 세션도 함께 정지 */
    fun cancelFolderOrchestration(session: AgentSession) {}

    /** 자동 재시도 전 대기 시간(ms) */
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
}
