package com.mbta.app.chat.v2

import com.mbta.app.model.AiConnection
import com.mbta.app.model.AgentSession

/**
 * 오케 v2 진입점 (채팅 쪽 인터페이스). [com.mbta.app.chat.ChatRunner.send] 의 분기 한 곳만 이 인터페이스를 부른다.
 * 구현은 orch/v2 의 [com.mbta.app.orch.v2.OrchV2Engine].
 */
interface OrchV2Entry {
    /** 이 메시지를 v2 가 맡을지 (폴더 메인 세션 여부) */
    fun accepts(session: AgentSession): Boolean
    /** 사용자 메시지를 넘긴다. 응답 중이어도 받는다(메인이 기다리지 않음) */
    fun submit(session: AgentSession, conn: AiConnection, textRaw: String)
    /** 폴더 메인 상단 표시용 상태 요약 (트랙·레인·계약·머지 큐. 열린 작업이 없으면 null) */
    fun statusSummary(folderSessionId: String): String? = null
    /** 폴더 메인 상단 S2 보드 표시용 구조화 스냅샷 (런타임 미생성 시 null) */
    fun uiBoardSnapshot(folderSessionId: String): OrchV2BoardSnapshot? = null
    /** 어느 폴더든 일이 남아 있는지 (메인 호출·대기열·실행 중 워커·승인 단계 실행). 백그라운드에서도 앱을 살려 둘지 정하는 데 씀 */
    fun isActive(): Boolean = false

    /** [isActive] 인 일 중에 사용자의 선택을 기다리지 않고 진행되는 것이 있는지. [waitingCli] 는 선택을 기다리는 CLI 세션 이름 */
    fun isProgressing(waitingCli: Set<String>): Boolean = isActive()
    /** 전체 활성 폴더들의 상태 요약 (설정 화면 표시용. 열린 작업이 없으면 null) */
    fun overallStatusSummary(): String? = null
    /** 사용자가 보드 상세 시트에서 완료·대기·실패 작업을 직접 닫음 */
    fun closeTask(folderSessionId: String, taskId: String) {}
    /** 사용자가 보드 상세 시트에서 실행·대기 중인 작업을 직접 취소함 */
    fun cancelTask(folderSessionId: String, taskId: String) {}
    /** 진행 중인 메인·라우터 대기와 모든 열린 작업을 한꺼번에 취소함 */
    fun cancelAll(folderSessionId: String) {}
    /** 앱을 켤 때 디스크에 오케 기록이 남은 폴더 메인들을 모두 되살린다 (보지 않던 폴더도 이어받기·못 보낸 글 재전송이 돈다) */
    fun restoreAll(folderSessionIds: Collection<String>) {}
    /** 폴더 메인의 빨간 방패(자동 승인)를 켰을 때: 이미 승인을 기다리던 단계도 바로 승인 */
    fun autoApproveEnabled(folderSessionId: String) {}
    /** 앱을 다시 열거나 포그라운드로 복귀했을 때 응답 지연으로 보류된 메인·워커 작업을 즉시 재시도 */
    fun onAppResume() {}
}

/** S2 상단 보드 및 상세 시트 표시용 불변 스냅샷 (UI 계층과 orch/v2 사이의 경계 DTO) */
data class OrchV2BoardSnapshot(
    val isFullTrack: Boolean = false,
    val lanes: List<OrchV2LaneSnapshot> = emptyList(),
    val contracts: List<OrchV2ContractSnapshot> = emptyList(),
    val activeMergeTaskId: String? = null,
    val mergeQueueTaskIds: List<String> = emptyList(),
    val mainCalls: Int = 0,
    val mainErrors: Int = 0,
    val mainBusy: Boolean = false,
    val mainPhase: String = "",
    /** 답을 모으는 중인 명령들의 작업: 끝난 수와 맡긴 수 */
    val roundDone: Int = 0,
    val roundTotal: Int = 0,
)

data class OrchV2LaneSnapshot(
    val id: String,
    val title: String,
    val stateName: String,
    val trackName: String,
    val generation: Int,
    val attempts: Int,
    val maxAttempts: Int,
    val spentTokens: Long,
    val budgetTokens: Long,
    val unreadInbox: Int,
    val contractId: String?,
    val contractHash: String?,
    val pendingStep: String?,
    val isMerging: Boolean,
)

data class OrchV2ContractSnapshot(
    val id: String,
    val hash: String,
    val version: Int,
    val affectedTaskIds: Set<String>,
    val changeRequestCount: Int,
)

/** 명령을 보낸 때부터 답을 보여 줄 때까지 걸린 시간과, 그동안 메인과 워커가 쓴 토큰 */
data class OrchRoundWork(val elapsedMs: Long, val inputTokens: Long, val outputTokens: Long)

/** 화면이 채우는 창구: 설정 읽기, 세션 읽기·말풍선 추가·고정 알림. 오케 v2 는 화면 객체를 직접 모른다 */
interface OrchV2Host {
    fun session(folderSessionId: String): AgentSession?
    /** 폴더 메인의 빨간 방패(자동 승인)가 켜져 있는지: 켜져 있으면 승인 단계를 사용자에게 묻지 않고 실행 */
    fun autoApprove(folderSessionId: String): Boolean = session(folderSessionId)?.skipPermissions == true
    fun appendUser(folderSessionId: String, text: String)
    fun appendAssistant(folderSessionId: String, text: String)
    /** 모든 일이 끝난 뒤의 답 */
    fun appendAnswer(folderSessionId: String, text: String, work: OrchRoundWork) = appendAssistant(folderSessionId, text)
    /** 메인의 답을 알릴 때(완료·질문 알림, 새 결과 표시). 작업이 남아 있는 동안의 중간 답은 부르지 않고 모두 끝난 뒤 한 번 부름 */
    fun answerReady(folderSessionId: String, text: String) {}
    /** 고정 문구 알림만 (생성 문장 아님) */
    fun notice(folderSessionId: String, text: String)
    /** 사용자 조치가 필요한 고정 문구 오류 (오류 마크 ! 와 알림이 붙음). 기본은 일반 알림과 같음 */
    fun noticeError(folderSessionId: String, text: String) = notice(folderSessionId, text)
    /** 웹 메인의 대화 주소 저장 (다음 호출을 같은 대화로 잇기 위해) */
    fun saveMainWebUrl(folderSessionId: String, url: String)
    /** 런타임 상태(트랙·계약·머지 큐 등)가 바뀔 때 UI 갱신 신호 */
    fun onStateChanged(folderSessionId: String) {}
    /**
     * 워커 실행에 쓸 AI 연결·모델 해석 (우선순위: 역할별 > 트랙별 > 폴더 메인 연결·모델 기본 추종).
     * null 이면 OrchV2Engine 기본 WORKER_CONNECTION 폴백.
     */
    fun resolveWorkerConnection(folderSessionId: String, trackName: String, role: String): AiConnection? = null
    /** 오케 v2 라우터 실행에 쓸 AI 연결·모델 해석 (null 이면 기본 Haiku 라우터 폴백) */
    fun resolveRouterConnection(folderSessionId: String): AiConnection? = null
    /** 앱 재시작 복원 시 폴더 메인에 쓸 AI 연결 (null 이면 첫 submit 까지 대기) */
    fun mainConnection(folderSessionId: String): AiConnection? = null
}
