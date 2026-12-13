package com.mbta.app.orch

import com.mbta.app.agent.AgentReply
import com.mbta.app.model.AgentSession
import com.mbta.app.model.AiConnection
import com.mbta.app.model.Project

/** 폴더 오케가 화면 값·기기 기능을 쓰는 통로 */
interface OrchEnv {
    fun connectionList(): List<AiConnection>
    fun enabledConnections(): List<AiConnection>
    fun projectFor(session: AgentSession): Project
    fun projectContextOn(): Boolean
    fun currentActiveSessionId(): String
    /** 사용자가 지금 그 세션 화면을 보고 있는지 (끝난 서브·메인의 결과를 '새 결과'로 남길지) */
    fun isSessionInView(sessionId: String): Boolean = currentActiveSessionId() == sessionId
    fun toast(message: String, long: Boolean)
    fun notifyEvent(sessionId: String, title: String, body: String, isUrgent: Boolean, actions: List<String>)
    fun recordReplyUsage(conn: AiConnection, reply: AgentReply)
    fun sendNextQueued(session: AgentSession, conn: AiConnection, prompt: String)
    /** 기기가 인터넷에 연결돼 있는지 (자동 재시도는 연결이 없으면 보내지 않음) */
    fun isOnline(): Boolean = true
    suspend fun fetchGlobalRules(): String = ""
    /** 폴더 오케가 새로 만들 서브들의 AI·모델을 사용자에게 고르게 함(순서대로). 기본은 메인 연결·모델 */
    suspend fun pickNewWorkerModels(
        mainSessionId: String, specs: List<NewWorkerSpec>, mainConn: AiConnection, mainModel: String
    ): List<Pair<AiConnection, String>> = specs.map { mainConn to mainModel }
    /** 작업 플랜 파일 저장(.mbta/plans/<id>.md). 성공 시 상대 경로, 실패 시 null */
    suspend fun writePlanFile(workDir: String, plan: TaskPlan): String? =
        if (PlanFileStore.writePlan(workDir, plan) != null) PlanFileStore.relativePath(plan.id) else null
    /** 작업 플랜 파일에 결과·평가 섹션 추가 */
    suspend fun appendPlanSection(workDir: String, planId: String, heading: String, body: String): Boolean =
        PlanFileStore.appendSection(workDir, planId, heading, body)
    /** 평가 골드피쉬에 전달할 변경 파일 요약(git status/diff 요약). 실패 시 빈 문자열 */
    suspend fun fetchDiffStat(workDir: String): String = ""
}
