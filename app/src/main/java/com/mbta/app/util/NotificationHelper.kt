package com.mbta.app.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.mbta.app.MainActivity
import com.mbta.app.chat.MAX_NOTICE_ACTIONS
import com.mbta.app.chat.actionLabel
import com.mbta.app.chat.actionReply

/** 알림 번호의 처음 값. 백그라운드 실행 알림(8765)과 겹치지 않게 그보다 크게 */
internal const val FIRST_NOTIF_ID = 10_000
/** 알림 번호의 마지막 값. 넘으면 처음으로 돌아감 (요청 코드 = 번호×4+3 이 Int 안에 들게) */
internal const val LAST_NOTIF_ID = 50_000_000

/** 다음 알림 번호: 지난 번호 다음 (범위 밖이면 처음 값). 시각으로 만들면 같은 ms 의 두 알림이 서로를 덮었음 */
internal fun nextNotifId(last: Int): Int = if (last < FIRST_NOTIF_ID || last >= LAST_NOTIF_ID) FIRST_NOTIF_ID else last + 1

/**
 * 알림 하나의 PendingIntent 요청 코드. 본문은 번호×4, 버튼은 번호×4+1·+2·+3 이라 다른 알림의 요청 코드와 겹치지 않음.
 * (예전에는 버튼 코드 번호×10+1 이 다른 알림의 본문 코드와 겹쳐 FLAG_UPDATE_CURRENT 가 서로의 내용을 덮었음)
 */
internal fun notifBodyRequestCode(notifId: Int): Int = notifId * 4
internal fun notifActionRequestCode(notifId: Int, actionIdx: Int): Int = notifId * 4 + 1 + actionIdx

object NotificationHelper {
    private const val CHANNEL_DONE = "mbta_done"
    private const val CHANNEL_ACTION = "mbta_action"

    const val EXTRA_SESSION_ID = "mbta_notif_session_id"
    const val EXTRA_QUICK_REPLY = "mbta_notif_quick_reply"
    const val EXTRA_NOTIF_ID = "mbta_notif_id"

    private const val PREFS = "mbta_notifications"
    private const val KEY_LAST_ID = "last_id"

    private const val KEY_ACTION = "action_"
    /** 버튼 기록을 남겨 두는 최근 알림 수 */
    private const val KEEP_ACTIONS = 100

    /**
     * 알림의 버튼은 한 번만 실행. 처음이면 알림을 띄울 때 적어 둔 메시지 id 를 돌려주고 기록을 지움.
     * 연속 탭·같은 인텐트 재전달·앱 프로세스 재시작 뒤에도 두 번째부터는 null (저장한 값이라 commit 으로 바로 씀)
     */
    @Synchronized
    fun consumeAction(context: Context, notifId: Int, sessionId: String): String? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_ACTION + notifId, null) ?: return null
        if (saved.substringBefore('\n') != sessionId) return null
        prefs.edit().remove(KEY_ACTION + notifId).commit()
        return saved.substringAfter('\n')
    }

    /** 겹치지 않는 알림 번호. 앱을 다시 켜도 이어지게 저장 (예전 알림이 남아 있어도 번호·요청 코드가 겹치지 않게) */
    @Synchronized
    private fun allocateNotifId(context: Context): Int {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val id = nextNotifId(prefs.getInt(KEY_LAST_ID, 0))
        prefs.edit().putInt(KEY_LAST_ID, id).apply()
        return id
    }

    private fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (mgr.getNotificationChannel(CHANNEL_DONE) == null) {
                mgr.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_DONE,
                        "MbtA 응답 완료",
                        NotificationManager.IMPORTANCE_DEFAULT
                    )
                )
            }
            if (mgr.getNotificationChannel(CHANNEL_ACTION) == null) {
                mgr.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ACTION,
                        "MbtA 권한·질문·오류 알림",
                        NotificationManager.IMPORTANCE_HIGH
                    )
                )
            }
        }
    }

    fun notifyDone(context: Context, title: String, body: String) {
        notifyEvent(context, sessionId = "", title = title, body = body, isUrgent = false, actions = emptyList())
    }

    fun notifyEvent(
        context: Context,
        sessionId: String,
        title: String,
        body: String,
        isUrgent: Boolean = false,
        actions: List<String> = emptyList(),
        messageId: String = ""
    ) {
        ensureChannels(context)
        val notifId = allocateNotifId(context)
        // 오류가 아닌 알림(인수인계 실패 등 대화에 오류 글이 없는 것)은 재진행해도 canRunNoticeAction 이 막음
        if (sessionId.isNotBlank() && messageId.isNotBlank() && actions.isNotEmpty()) {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_ACTION + notifId, "$sessionId\n$messageId")
                .remove(KEY_ACTION + (notifId - KEEP_ACTIONS))
                .apply()
        }
        val channelId = if (isUrgent) CHANNEL_ACTION else CHANNEL_DONE

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (sessionId.isNotBlank()) putExtra(EXTRA_SESSION_ID, sessionId)
            putExtra(EXTRA_NOTIF_ID, notifId)
        }
        val openPi = PendingIntent.getActivity(
            context,
            notifBodyRequestCode(notifId),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            launchOptions()
        )

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(com.mbta.app.R.drawable.ic_stat_mbta)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(if (isUrgent) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(openPi)

        if (sessionId.isNotBlank()) {
            actions.take(MAX_NOTICE_ACTIONS).forEachIndexed { idx, action ->
                val actionIntent = Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra(EXTRA_SESSION_ID, sessionId)
                    putExtra(EXTRA_QUICK_REPLY, actionReply(action))
                    putExtra(EXTRA_NOTIF_ID, notifId)
                }
                val actionPi = PendingIntent.getActivity(
                    context,
                    notifActionRequestCode(notifId, idx),
                    actionIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    launchOptions()
                )
                builder.addAction(0, actionLabel(action).take(18), actionPi)
            }
        }

        try {
            NotificationManagerCompat.from(context).notify(notifId, builder.build())
        } catch (_: SecurityException) {
            // Permission not granted
        }
    }

    /**
     * 알림을 눌렀을 때 앱 화면을 앞으로 가져올 수 있도록 PendingIntent 만든 쪽(이 앱)의 백그라운드 실행 권한을 명시.
     * targetSdk 35 부터는 이것이 없으면 알림 버튼을 눌러도 앱이 앞으로 오지 않고 인텐트만 전달돼, 화면을 열 때까지 답이 안 보내짐
     */
    private fun launchOptions(): android.os.Bundle? =
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            android.app.ActivityOptions.makeBasic()
                .setPendingIntentCreatorBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                .toBundle()
        } else null

    fun cancel(context: Context, notifId: Int) {
        if (notifId > 0) {
            runCatching { NotificationManagerCompat.from(context).cancel(notifId) }
        }
    }
}
