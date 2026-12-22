package com.mbta.app.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 앱 본 코드가 중요한 전이를 알리는 얇은 진입점.
 * 내부 링 버퍼(최근 200줄)를 함께 유지해 adb 없이 앱 내 진단 화면에서도 바로 확인할 수 있고,
 * debug 패키지가 연결되면 [sink] 로도 전달한다. 본 코드는 debug 패키지를 import 하지 않는다.
 */
object AppEvents {
    private const val RECENT_CAPACITY = 200
    private val recentLock = Any()
    private val recent = ArrayDeque<String>(RECENT_CAPACITY)
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Volatile
    var sink: ((kind: String, detail: String) -> Unit)? = null

    fun record(kind: String, detail: String) {
        val line = synchronized(recentLock) {
            val ts = timeFmt.format(Date(AppClock.now()))
            val entry = if (detail.isBlank()) "$ts [$kind]" else "$ts [$kind] ${detail.take(240)}"
            if (recent.size >= RECENT_CAPACITY) recent.removeFirst()
            recent.addLast(entry)
            entry
        }
        val s = sink ?: return
        try {
            s(kind, detail)
        } catch (_: Throwable) {
            @Suppress("UNUSED_EXPRESSION")
            line
        }
    }

    fun recentSnapshot(limit: Int = RECENT_CAPACITY): List<String> = synchronized(recentLock) {
        recent.takeLast(limit.coerceIn(1, RECENT_CAPACITY))
    }

    fun clearRecent() = synchronized(recentLock) {
        recent.clear()
    }

    inline fun emit(kind: String, detail: () -> String = { "" }) {
        try {
            record(kind, detail())
        } catch (_: Throwable) {
        }
    }
}
