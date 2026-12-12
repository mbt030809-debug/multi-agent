package com.mbta.app.chat

import kotlinx.coroutines.CancellationException

/**
 * runCatching 과 같지만, 코루틴 취소(CancellationException)는 삼키지 않고 다시 던짐.
 * 일시 중지·화면 전환으로 취소된 작업이 실패 값을 받고 뒤의 상태 쓰기를 계속하지 않게 함
 */
internal suspend inline fun <T> suspendRunCatching(crossinline block: suspend () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }
