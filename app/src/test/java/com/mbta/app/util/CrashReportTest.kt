package com.mbta.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CrashReportTest {
    @Test
    fun versionCodeComesFromTheVersionLine() {
        val report = "시각: x\n버전: 0.8.71-test42 (169)\n스레드: main\n\njava.lang.Error"
        assertEquals(169L, CrashReport.versionCodeOf(report))
    }

    @Test
    fun unreadableVersionIsNull() {
        assertNull(CrashReport.versionCodeOf("버전: ?\n"))
        assertNull(CrashReport.versionCodeOf("그냥 글"))
    }
}
