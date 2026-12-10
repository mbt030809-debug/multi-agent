package com.mbta.app.ui

/**
 * 알림 버튼(허용·선택지 등)을 눌렀을 때 [MainScreen] 이 떠 있으면 바로 처리하게 해 주는 연결 고리.
 * 화면이 앞으로 오지 못하는 상태(백그라운드 실행 제한)에서도 답이 지연 없이 전송되게 함. 화면이 없으면 null
 */
object NotificationActionBridge {
    @Volatile
    var handler: ((sessionId: String, reply: String?) -> Unit)? = null
}
