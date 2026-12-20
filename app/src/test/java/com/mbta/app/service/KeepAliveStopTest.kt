package com.mbta.app.service

import org.junit.Assert.assertEquals
import org.junit.Test

class KeepAliveStopTest {
    @Test
    fun 자동_압축이_돌면_끄기를_미룬다() {
        assertEquals(StopAction.AFTER_COMPACT, keepAliveStopAction(startPending = false, headlessActive = true))
        assertEquals(StopAction.AFTER_COMPACT, keepAliveStopAction(startPending = true, headlessActive = true))
    }

    @Test
    fun 압축이_없으면_시작_여부에_따라_끈다() {
        assertEquals(StopAction.AFTER_START, keepAliveStopAction(startPending = true, headlessActive = false))
        assertEquals(StopAction.NOW, keepAliveStopAction(startPending = false, headlessActive = false))
    }
}
