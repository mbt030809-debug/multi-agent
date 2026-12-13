package com.mbta.app.debug

import android.util.Log

/** 사건 로그 링 버퍼 (최근 [CAPACITY] 줄)와 logcat 출력. 켜질 때만 만들어지고 꺼지면 비운다 */
class DebugLog(private val clock: () -> Long, private val out: (String) -> Unit = { Log.i(TAG, it) }) {
    private val lines = ArrayDeque<String>()

    @Synchronized
    fun add(kind: String, detail: String) {
        val line = "${clock()} ${DebugRedact.line(kind, 40)} ${DebugRedact.line(detail)}".trimEnd()
        if (lines.size >= CAPACITY) lines.removeFirst()
        lines.addLast(line)
        out(line)
    }

    @Synchronized
    fun snapshot(): List<String> = lines.toList()

    @Synchronized
    fun clear() = lines.clear()

    companion object {
        const val TAG = "MbtADebug"
        const val CAPACITY = 500
    }
}
