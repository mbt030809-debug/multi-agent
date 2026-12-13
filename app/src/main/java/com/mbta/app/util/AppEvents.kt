package com.mbta.app.util

/**
 * 앱 본 코드가 중요한 전이를 알리는 얇은 진입점. 받는 쪽([sink])이 없으면(adb 진단이 꺼져 있으면) 아무것도 하지 않는다.
 * 알리는 일이 본 동작을 바꾸지 않도록 모든 예외를 삼키고, 설명 문구는 받는 쪽이 있을 때만 만든다.
 * 받는 쪽은 debug 패키지가 켜질 때 꽂고 꺼질 때 뗀다. 본 코드는 debug 패키지를 import 하지 않는다.
 */
object AppEvents {
    @Volatile
    var sink: ((kind: String, detail: String) -> Unit)? = null

    inline fun emit(kind: String, detail: () -> String = { "" }) {
        val s = sink ?: return
        try {
            s(kind, detail())
        } catch (_: Throwable) {
        }
    }
}
