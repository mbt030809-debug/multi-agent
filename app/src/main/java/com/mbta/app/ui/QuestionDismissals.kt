package com.mbta.app.ui

import android.content.Context
import androidx.compose.runtime.mutableStateListOf

/** '무시'한 질문(그 질문이 담긴 AI 메시지 id). 탭을 옮기거나 앱을 다시 켜도 질문창·? 표시가 다시 뜨지 않게 저장함 */
internal object QuestionDismissals {
    private const val PREFS = "mbta_question_dismissals"
    private const val KEY = "ids"
    private val ids = mutableStateListOf<String>()
    private var loaded = false

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            ?.split('\n')?.filter { it.isNotBlank() }?.let { ids.addAll(it) }
    }

    fun contains(messageId: String): Boolean = messageId.isNotBlank() && messageId in ids

    fun add(context: Context, messageId: String) {
        load(context)
        if (messageId.isBlank() || messageId in ids) return
        ids.add(messageId)
        while (ids.size > 200) ids.removeAt(0)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, ids.joinToString("\n")).apply()
    }
}
