package com.mbta.app.chat

import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.Job

/**
 * 일반 대화 실행 상태 (화면이 살아 있는 동안 유지). 화면은 같은 인스턴스를 지역 이름으로 참조한다.
 */
class ChatRunState {
    /** 세션별 전송 중 여부 */
    val sendingMap = mutableStateMapOf<String, Boolean>()
    /** 세션별 대기열 (전송 중에 들어온 메시지) */
    val queuedPromptsMap = mutableStateMapOf<String, List<String>>()
    /** 세션별 진행 중인 전송 작업 */
    val activeJobs = mutableStateMapOf<String, Job>()
    /** 서브 실행 작업 (실행 id 별) */
    val subagentJobsMap = mutableStateMapOf<String, Job>()
    /** 웹 AI 의 질문 카드 (세션별 카드 JSON) */
    val webQuestionMap = mutableStateMapOf<String, String>()
    /** 답이 끝났지만 화면에서 보지 않은 세션 */
    val unreadDoneSessions = mutableStateMapOf<String, Boolean>()
    /** 일시 오류로 자동 재시도한 횟수 (세션별, 성공하면 0) */
    val autoRetryCountMap = mutableStateMapOf<String, Int>()
}
