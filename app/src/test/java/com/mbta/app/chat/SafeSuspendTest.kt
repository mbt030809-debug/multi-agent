package com.mbta.app.chat

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SafeSuspendTest {
    @Test
    fun cancellationIsRethrownNotSwallowed() = runBlocking {
        try {
            suspendRunCatching<String> { throw CancellationException("취소") }
            fail("취소가 삼켜짐")
        } catch (e: CancellationException) {
            assertEquals("취소", e.message)
        }
    }

    @Test
    fun otherFailuresBecomeFailureAndValuesPass() = runBlocking {
        assertTrue(suspendRunCatching<String> { throw IllegalStateException("x") }.isFailure)
        assertEquals("값", suspendRunCatching { "값" }.getOrDefault("기본"))
        assertEquals("기본", suspendRunCatching<String> { throw IllegalStateException("x") }.getOrDefault("기본"))
    }
}
