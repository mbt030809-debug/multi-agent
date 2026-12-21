package com.mbta.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 예약 작업(스케줄러) 알람 수신기 */
class TaskAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != null && intent.action != TaskScheduler.ACTION_SCHEDULED_TASK) {
            return
        }
        TaskScheduler.onAlarmFired(context.applicationContext)
    }
}
