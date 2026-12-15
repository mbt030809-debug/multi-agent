package com.mbta.app.model.orch2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LaneSchedulerTest {
    @Test
    fun detectsExactDirectoryAndGlobOverlap() {
        assertTrue(LaneScheduler.patternsOverlap("app/ui/Main.kt", "app/ui/Main.kt"))
        assertTrue(LaneScheduler.patternsOverlap("app/ui/*", "app/ui/Settings.kt"))
        assertTrue(LaneScheduler.patternsOverlap("scripts/", "scripts/mbta-bridge.py"))
        assertFalse(LaneScheduler.patternsOverlap("scripts/mbta-bridge.py", "app/ui/Settings.kt"))
    }

    @Test
    fun serializesSharedResourcesAndOverlappingScopes() {
        val running = listOf(
            WorkSpec("t0", listOf("app/ui/SettingsScreen.kt"), setOf(ResourceTag.PORT_8765)),
        )
        val queued = listOf(
            // scope 충돌 → 보류
            WorkSpec("t1", listOf("app/ui/*")),
            // 공유 자원(PORT_8765) 충돌 → 보류
            WorkSpec("t2", listOf("scripts/mbta-bridge.py"), setOf(ResourceTag.PORT_8765)),
            // 완전 독립 → 실행 가능
            WorkSpec("t3", listOf("mbta-wiki-rs/src/web.rs"), setOf(ResourceTag.GRADLE_BUILD)),
            // t3와 scope·자원 독립 (단, GRADLE_BUILD 태그 겹침 → 같은 레인으로 보류)
            WorkSpec("t4", listOf("docs/ORCH_V2.md"), setOf(ResourceTag.GRADLE_BUILD)),
            // t3와 완전 독립 → 동시 실행 가능
            WorkSpec("t5", listOf("docs/README.md")),
        )

        val picked = LaneScheduler.pickRunnable(queued, running, maxWorkers = 4, buildSlots = 2)
        assertEquals(listOf("t3", "t5"), picked)
    }

    @Test
    fun respectsMaxWorkersLimit() {
        val queued = (1..5).map { WorkSpec("t$it", listOf("mod$it/file.kt")) }
        val picked = LaneScheduler.pickRunnable(queued, emptyList(), maxWorkers = 3, buildSlots = 2)
        assertEquals(listOf("t1", "t2", "t3"), picked)
    }
}
