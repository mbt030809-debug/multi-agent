package com.mbta.app.terminal

/** 터미널 화면 하나를 해석한 결과. 화면 글에만 달린 판정만 두고, 시간에 달린 판정은 [TurnWait] 에 둠 */
internal class ScreenView(private val lines: List<String>, private val prompt: String) {
    val liveStatus: List<String> by lazy(LazyThreadSafetyMode.NONE) { CliTuiParser.extractLiveStatus(lines) }
    val overlay: CliTuiParser.TuiInteractiveOverlay? by lazy(LazyThreadSafetyMode.NONE) { CliTuiParser.detectInteractiveOverlay(lines) }
    /** agy 의 한도 초과 선택 창이 떠 있으면 안내 글 */
    val agyQuotaMenu: String? by lazy(LazyThreadSafetyMode.NONE) { AgyQuota.menuNotice(lines) }
    /** 창 없이 agy 의 한도 초과 문구만 남았으면 안내 글 */
    val agyQuotaMessage: String? by lazy(LazyThreadSafetyMode.NONE) { AgyQuota.messageNotice(lines) }
    val promptReady: Boolean by lazy(LazyThreadSafetyMode.NONE) { CliTuiParser.isPromptReady(lines) }
    val stillInInput: Boolean by lazy(LazyThreadSafetyMode.NONE) { CliTuiParser.isStillInInput(lines, prompt) }
}

/** 화면이 바뀐 횟수가 그대로면 앞서 해석한 화면을 다시 씀 */
internal class ScreenWatch(private val prompt: String, private val readLines: () -> List<String>) {
    private var seen = -1L
    private var view: ScreenView? = null

    /** [changes] 는 이 함수를 부르기 전에 읽은 값이어야 함. 화면을 꺼내는 사이에 바뀐 것은 다음 확인에서 다시 읽음 */
    fun at(changes: Long): ScreenView {
        view?.takeIf { seen == changes }?.let { return it }
        return ScreenView(readLines(), prompt).also {
            view = it
            seen = changes
        }
    }
}

/**
 * 보낸 턴이 끝나기를 기다리는 동안 시간에 달린 판정. 화면과 기록이 그대로여도 확인할 때마다 불러야 함:
 * 취소 뒤 정리, 답이 끝난 뒤 확인, 입력칸에 남은 글의 엔터 재입력, 입력 대기 화면 유지, 무응답 제한
 */
internal class TurnWait(private val startMs: Long, private val sentAt: Long, private var screenChangedAt: Long) {

    enum class Step { KEEP, PRESS_ENTER, FINISH }

    /** 기다리는 동안 화면이 한 번이라도 바뀌었는지 */
    var sawActivity = false
        private set
    private var idleSince = startMs
    private var stablePromptSince = 0L
    private var doneSince = 0L
    private var cancelledSince = 0L
    private var enterRetries = 0

    /** [at] 은 화면이 마지막으로 바뀐 시각. 지난 확인과 같으면 아무것도 하지 않음 */
    fun screen(at: Long, now: Long) {
        if (at == screenChangedAt) return
        screenChangedAt = at
        idleSince = now
        sawActivity = true
        stablePromptSince = 0L
    }

    /** 기록이 늘었음 */
    fun recordGrew(now: Long) {
        idleSince = now
        doneSince = 0L
    }

    /** 질문에 답하기를 기다리는 중 */
    fun asking(now: Long) {
        idleSince = now
        stablePromptSince = 0L
    }

    /** 선택 창이나 백그라운드 작업을 기다리는 중. 답이 끝난 것으로도 세지 않음 */
    fun held(now: Long) {
        asking(now)
        doneSince = 0L
    }

    /** 취소한 뒤 정리할 시간이 지났는지 */
    fun cancelSettled(cancelled: Boolean, now: Long): Boolean {
        if (!cancelled) return false
        if (cancelledSince == 0L) cancelledSince = now
        return now - cancelledSince >= CANCEL_SETTLE_MS
    }

    /**
     * [mayResend] 는 글이 입력칸에 남았으면 엔터를 다시 눌러도 되는지,
     * [readyNeededMs] 는 입력 대기 화면이 이어지면 끝난 것으로 볼 시간
     */
    fun next(now: Long, turnDone: Boolean, screen: ScreenView, mayResend: Boolean, readyNeededMs: Long): Step {
        if (turnDone) {
            if (doneSince == 0L) doneSince = now
            return if (now - doneSince >= DONE_SETTLE_MS) Step.FINISH else Step.KEEP
        }
        val ready = screen.promptReady
        // 엔터가 먹지 않아 글이 입력칸에 남았으면 엔터만 다시 누름 (기록 없는 CLI 도 입력칸에 남아 있으면 완료로 오판하지 않음)
        if (mayResend && ready && screen.stillInInput) {
            stablePromptSince = 0L
            if (enterRetries >= 2 || now - sentAt < RESEND_ENTER_MS * (enterRetries + 1)) return Step.KEEP
            enterRetries++
            return Step.PRESS_ENTER
        }
        if (ready && (sawActivity || now - startMs > START_GRACE_MS)) {
            if (stablePromptSince == 0L) stablePromptSince = now
            if (now - stablePromptSince >= readyNeededMs && now - screenChangedAt >= SCREEN_QUIET_MS) return Step.FINISH
        } else {
            stablePromptSince = 0L
        }
        return if (now - idleSince >= IDLE_LIMIT_MS) Step.FINISH else Step.KEEP
    }

    private companion object {
        const val CANCEL_SETTLE_MS = 1_500L
        const val DONE_SETTLE_MS = 1_200L
        const val START_GRACE_MS = 1_200L
        const val SCREEN_QUIET_MS = 500L
        const val RESEND_ENTER_MS = 3_000L
        const val IDLE_LIMIT_MS = 900_000L
    }
}
