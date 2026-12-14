package com.mbta.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 유휴 자동 컴팩트 알람 수신기 */
class IdleCompactReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != null && intent.action != IdleCompactScheduler.ACTION_IDLE_COMPACT) {
            return
        }
        IdleCompactScheduler.dispatchAlarm(context.applicationContext)
    }
}
