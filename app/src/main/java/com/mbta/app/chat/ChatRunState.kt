package com.mbta.app.chat

import androidx.compose.runtime.mutableStateMapOf
import com.mbta.app.model.ConnectionKind
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex

/** 지금 웹 응답을 받고 있는 전송. split 은 끼워넣은 글을 기준으로 답 말풍선을 나눔 */
internal class LiveWebRun(val webKey: String, val kind: ConnectionKind, val split: (String) -> Unit)

/**
 * 일반 대화 실행 상태 (화면이 살아 있는 동안 유지). 화면은 같은 인스턴스를 지역 이름으로 참조한다.
 */
class ChatRunState {
    /** 질문 대기 서브 때문에 취합을 미룬 오케 라운드 (메인 세션 id → 보관). 끝난 서브의 결과를 화면이 다시 그려도 잃지 않게 여기에 둠 */
    val deferredRounds = mutableStateMapOf<String, DeferredRound>()

    /**
     * 질문 대기였던 [subId] 가 [result] 로 끝남: 보관한 라운드에 합침. 그 라운드의 대기 서브가 아니면 null.
     * 돌려받은 값이 [DeferredRound.ready] 면 마지막 대기 서브였던 것 → 메인 취합을 한 번 돌림
     */
    fun settleDeferred(mainId: String, subId: String, result: String, failed: Boolean): DeferredRound? {
        val d = deferredRounds[mainId] ?: return null
        if (subId !in d.pending) return null
        val next = d.copy(
            results = d.results + (subId to result),
            failed = if (failed) d.failed + subId else d.failed,
            pending = d.pending - subId
        )
        deferredRounds[mainId] = next
        return next
    }

    // ChatRunner 는 화면을 다시 그릴 때마다 새로 만들어지므로 전송 사이에 이어져야 하는 값은 여기에 둠
    internal val liveWebRuns = mutableMapOf<String, LiveWebRun>()
    /** 웹 세션에 전역 지침을 이미 주입한 세션 ID (첫 턴 1회만 주입) */
    internal val globalRulesSent = mutableSetOf<String>()
    /** 위키 표식 안내를 이미 보낸 세션 (웹·브릿지 세션은 대화가 이어지므로 앱을 켠 뒤 한 번이면 됨) */
    internal val wikiHinted = mutableSetOf<String>()
    /** 바로 보내기를 누른 순서대로 처리 */
    internal val sendNowLocks = mutableMapOf<String, Mutex>()
    /** 사용자가 정지를 누른 횟수 (세션별). '바로 보내기'가 기다리는 사이 정지가 눌렸는지 가리는 데 씀 */
    internal val stopCounts = mutableMapOf<String, Int>()
    /** 세션별 전송 중 여부 */
    val sendingMap = mutableStateMapOf<String, Boolean>()
    /** 컨텍스트 압축 중인 세션 → 시작 시각(ms). 알림 줄 표시와 오케가 압축 끝나길 기다리는 데 씀 */
    val compactingSince = mutableStateMapOf<String, Long>()
    /** 세션별 대기열 (전송 중에 들어온 메시지) */
    val queuedPromptsMap = mutableStateMapOf<String, List<String>>()
    /** 세션별 진행 중인 전송 작업 */
    val activeJobs = mutableStateMapOf<String, Job>()
    /** 서브 실행 작업 (실행 id 별) */
    val subagentJobsMap = mutableStateMapOf<String, Job>()
    /** 폴더 오케스트레이션 실행 중인 하위 세션 ID 집합 (메인 세션 ID -> 하위 세션 ID 집합) */
    val folderActiveWorkerIds = mutableStateMapOf<String, Set<String>>()
    /** 웹 AI 의 질문 카드 (세션별 카드 JSON) */
    val webQuestionMap = mutableStateMapOf<String, String>()
    /** 웹이 작업 중인 세션과 그 상태(JSON). 화면에 보이는 세션만 갱신 */
    val webActivityMap = mutableStateMapOf<String, String>()
    /** 답이 끝났지만 화면에서 보지 않은 세션 */
    val unreadDoneSessions = mutableStateMapOf<String, Boolean>()
    /** 일시 오류로 자동 재시도한 횟수 (세션별, 성공하면 0) */

    /** 지운 세션의 실행 작업을 멈추고 세션별 상태를 모두 비움 */
    fun forgetSession(id: String) {
        activeJobs.remove(id)?.cancel()
        sendingMap.remove(id)
        queuedPromptsMap.remove(id)
        webQuestionMap.remove(id)
        webActivityMap.remove(id)
        unreadDoneSessions.remove(id)
        liveWebRuns.remove(id)
        stopCounts.remove(id)
        compactingSince.remove(id)
        sendNowLocks.remove(id)
        globalRulesSent.remove(id)
        wikiHinted.remove(id)
        folderActiveWorkerIds.remove(id)
        deferredRounds.remove(id)
        // 지워진 세션이 대기 서브였던 보관 라운드는 그 서브를 실패로 두고 이어 감
        deferredRounds.keys.toList().forEach { main -> settleDeferred(main, id, "(서브 세션이 삭제되었습니다.)", failed = true) }
        // 다른 폴더 오케의 참여 서브 목록에서도 뺌
        folderActiveWorkerIds.entries.filter { id in it.value }.forEach { (main, ids) -> folderActiveWorkerIds[main] = ids - id }
    }
}

/**
 * 질문 대기 서브가 있어 취합을 미룬 한 라운드.
 * [results]: 이미 끝난 서브 id → 결과(질문 대기가 풀리면 여기에 더해 감), [failed]: 그 중 실패한 서브, [pending]: 질문 답을 기다리는 서브,
 * [text]: 원래 지시, [planBlock]: 메인창 카드(`FolderPlanCodec.encode`)
 */
data class DeferredRound(
    val round: Int,
    val text: String,
    val planBlock: String,
    val results: Map<String, String>,
    val failed: Set<String>,
    val pending: Set<String>
) {
    val ready: Boolean get() = pending.isEmpty()
}

/** 질문 대기 서브가 끝나 메인이 보관한 라운드를 이어 취합하라고 자동으로 보내는 글의 머리 (`subAnsweredNote` 가 씀) */
const val DEFERRED_RESUME_PREFIX = "[자동] 서브 '"

/** 사용자에게 보일 앱 내부 오류 문구. 예외 메시지에는 토큰·키·경로가 섞일 수 있어 종류 이름만 씀 */
internal fun internalErrorText(e: Throwable): String = "앱 내부 오류로 작업을 마치지 못했습니다 (${e.javaClass.simpleName})"
