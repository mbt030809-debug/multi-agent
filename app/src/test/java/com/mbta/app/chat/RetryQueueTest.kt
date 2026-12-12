package com.mbta.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryQueueTest {
    private val titles = mapOf("s1" to "가", "s2" to "나", "s3" to "다")

    @Test
    fun markerRoundTripsStepIdsAndAutoFlag() {
        val m = retryQueueText(listOf("가", "나"), listOf("s1", "s2"))
        assertTrue(isRetryQueueText(m))
        assertEquals(listOf("s1", "s2"), retryStepIdsOf(m))
        assertFalse(retryIsAuto(m))
        assertTrue(retryIsAuto(retryQueueText(listOf("가"), listOf("s1"), auto = true)))
        assertEquals(emptyList<String>(), retryStepIdsOf("그냥 글"))
        assertFalse(isRetryQueueText("해줘"))
    }

    @Test
    fun userPromptsAlwaysGoBeforeRetryMarkers() {
        val marker = retryQueueText(listOf("가"), listOf("s1"))
        assertEquals(listOf("앞 글", "새 글", marker), queueWithUserPrompt(listOf("앞 글", marker), "새 글"))
        assertEquals(listOf("앞 글", "새 글"), queueWithUserPrompt(listOf("앞 글"), "새 글"))
        assertEquals(listOf("새 글", marker), queueWithUserPrompt(listOf(marker), "새 글"))
    }

    @Test
    fun sameStepQueuesOnlyOnce() {
        val q1 = queueWithRetry(emptyList(), titles, listOf("s1"))
        assertEquals(q1, queueWithRetry(q1, titles, listOf("s1")))
        val q2 = queueWithRetry(q1, titles, listOf("s1", "s2"))
        assertEquals(listOf("s1", "s2"), q2.flatMap { retryStepIdsOf(it) })
        assertEquals(2, q2.size)
    }

    @Test
    fun stepsThatGotNewInstructionLeaveTheQueue() {
        val q = listOf("사용자 글", retryQueueText(listOf("가", "나"), listOf("s1", "s2")))
        val after = queueWithoutRetrySteps(q, setOf("s1"), titles)
        assertEquals("사용자 글", after[0])
        assertEquals(listOf("s2"), retryStepIdsOf(after[1]))
        assertEquals(listOf("사용자 글"), queueWithoutRetrySteps(after, setOf("s2"), titles))
        assertEquals(q, queueWithoutRetrySteps(q, setOf("s3"), titles))
    }
}
