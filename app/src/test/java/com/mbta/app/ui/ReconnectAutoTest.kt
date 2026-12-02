package com.mbta.app.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconnectAutoTest {
    @Test
    fun autoReconnectsOnlyWhenOfflineFreshAndPermitted() {
        assertTrue(shouldAutoReconnect(offline = true, autoTried = false, busy = false, cancelled = false, hasPermission = true))
        assertFalse(shouldAutoReconnect(offline = false, autoTried = false, busy = false, cancelled = false, hasPermission = true))
        assertFalse(shouldAutoReconnect(offline = true, autoTried = true, busy = false, cancelled = false, hasPermission = true))
        assertFalse(shouldAutoReconnect(offline = true, autoTried = false, busy = true, cancelled = false, hasPermission = true))
        assertFalse(shouldAutoReconnect(offline = true, autoTried = false, busy = false, cancelled = true, hasPermission = true))
        assertFalse(shouldAutoReconnect(offline = true, autoTried = false, busy = false, cancelled = false, hasPermission = false))
    }
}
