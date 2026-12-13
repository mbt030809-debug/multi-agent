package com.mbta.app.util

/**
 * 앱 시계. 보통은 시스템 시계와 같다. adb 진단(debug 패키지)이 켜져 있을 때만 [offsetMs] 를 바꿔
 * 한도 재개 시각 도달 같은 시간 흐름을 시험할 수 있다. 진단이 꺼져 있으면 offsetMs 는 늘 0 이다.
 */
object AppClock {
    @Volatile
    var offsetMs: Long = 0L

    fun now(): Long = System.currentTimeMillis() + offsetMs
}
