package com.mbta.app.service

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** [working]: 끝나지 않은 일이 있음(서비스를 켜 둠). [progressing]: 그중 사용자를 기다리지 않고 진행되는 일이 있음(wakelock 을 이어 잡음) */
internal data class KeepAliveWork(val working: Boolean, val progressing: Boolean)

/**
 * 지금 서비스를 켜 둘 일이 있는지. [sending] 은 보내는 중인 세션, [waitingForUser] 는 사용자의 선택·답을 기다리는 세션.
 * [followingBackground] 는 답이 끝난 뒤 CLI 의 백그라운드 작업을 기다리는 세션이 있음.
 * 사용자를 기다리는 일도 '작업 중'이지만, 기다리는 동안 wakelock 을 새로 늘리지는 않는다
 */
internal fun keepAliveWork(
    sending: Set<String>,
    waitingForUser: Set<String>,
    compacting: Boolean,
    orchActive: Boolean,
    orchProgressing: Boolean,
    followingBackground: Boolean = false,
): KeepAliveWork = KeepAliveWork(
    working = sending.isNotEmpty() || compacting || orchActive || followingBackground,
    progressing = sending.any { it !in waitingForUser } || compacting || (orchActive && orchProgressing) || followingBackground,
)

/**
 * 포그라운드 서비스를 켜고 끄는 판단. 화면 갱신(Compose)과 무관하게 돈다: 앱이 뒤에 있으면 화면 갱신이 멈추기 때문이다.
 * 상태가 바뀔 때마다 [check] 를 부른다. 알림이 빠져도 작업 중에는 [tickMs] 마다 스스로 다시 본다.
 * [scope] 의 스레드(화면 스레드)에서만 부른다. [scope] 가 끝난 뒤에는 아무것도 하지 않는다(그때의 정리는 MainActivity.onDestroy)
 */
internal class KeepAliveGate(
    private val scope: CoroutineScope,
    private val work: () -> KeepAliveWork,
    /** 서비스를 켬. 안드로이드가 막았으면 false */
    private val turnOn: () -> Boolean,
    /** 서비스가 켜져 있거나 켜지는 중인지 */
    private val isOn: () -> Boolean,
    private val turnOff: () -> Unit,
    /** wakelock 의 상한 시간을 지금부터 다시 잡음 */
    private val renew: () -> Unit,
    private val nowMs: () -> Long,
    private val stopGraceMs: Long = STOP_GRACE_MS,
    private val tickMs: Long = TICK_MS,
    private val renewEveryMs: Long = RENEW_EVERY_MS,
) {
    /** 이 화면이 켠 상태. 예약 작업처럼 다른 쪽이 켠 서비스는 끄지 않으려고 따로 기억함 */
    private var mine = false
    private var blocked = false
    private var renewedAt = 0L
    private var tickJob: Job? = null
    private var offJob: Job? = null

    fun check() = check(fromTick = false)

    private fun check(fromTick: Boolean) {
        if (!scope.isActive) return
        val now = work()
        if (now.working) {
            offJob?.cancel()
            offJob = null
            keepOn(now.progressing, fromTick)
        } else if (mine && offJob == null) {
            // 이어지는 작업 사이의 짧은 틈에 껐다 켜지 않게 잠시 두고 다시 봄
            offJob = scope.launch {
                delay(stopGraceMs)
                offJob = null
                if (work().working) check() else off()
            }
        }
    }

    private fun keepOn(progressing: Boolean, fromTick: Boolean) {
        // 막힌 뒤에는 상태가 바뀔 때마다 두드리지 않고 주기 확인에서만 다시 켜 봄
        val tryOn = if (blocked) fromTick else !mine || !isOn()
        mine = true
        if (tryOn) {
            blocked = !turnOn()
            // 막혔으면 서비스 없이 wakelock 만이라도 잡아 작업이 이어지게 함
            if (blocked) renew()
            renewedAt = nowMs()
        } else if (progressing && nowMs() - renewedAt >= renewEveryMs) {
            renew()
            renewedAt = nowMs()
        }
        if (tickJob == null) {
            tickJob = scope.launch {
                while (true) {
                    delay(tickMs)
                    check(fromTick = true)
                }
            }
        }
    }

    private fun off() {
        tickJob?.cancel()
        tickJob = null
        mine = false
        blocked = false
        turnOff()
    }

    companion object {
        const val STOP_GRACE_MS = 5_000L
        const val TICK_MS = 30_000L
        const val RENEW_EVERY_MS = 10L * 60L * 1000L
    }
}
