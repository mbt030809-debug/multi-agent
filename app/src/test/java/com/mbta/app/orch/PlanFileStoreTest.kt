package com.mbta.app.orch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class PlanFileStoreTest {
    @Test
    fun writesReadsAndAppendsPlanFile() {
        val dir = Files.createTempDirectory("mbta-plan-test").toFile()
        try {
            val plan = TaskPlan(
                id = "run01/step 2",
                title = "흐름도 개선",
                goal = "완료 단계 아카이브 지원",
                scope = "FlowChart.kt, FlowChartPanel.kt",
                acceptance = "단위 테스트 통과",
                verify = VerifyLevel.ADB
            )
            val saved = PlanFileStore.writePlan(dir.absolutePath, plan)
            assertNotNull(saved)
            assertTrue(saved!!.exists())
            assertEquals(".mbta/plans/run01_step_2.md", PlanFileStore.relativePath(plan.id))
            val text = saved.readText()
            assertTrue(text.contains("# 작업 플랜: 흐름도 개선"))
            assertTrue(text.contains("**verify**: `adb`"))
            assertTrue(text.contains("완료 단계 아카이브 지원"))

            assertTrue(PlanFileStore.appendSection(dir.absolutePath, plan.id, "구현 결과 (done)", "수정 완료"))
            assertTrue(saved.readText().contains("## 구현 결과 (done)\n수정 완료"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun returnsNullWhenWorkDirDoesNotExist() {
        val saved = PlanFileStore.writePlan("/nonexistent/mbta/dir", TaskPlan(id = "p1", title = "t", goal = "g"))
        assertNull(saved)
        assertFalse(PlanFileStore.appendSection("/nonexistent/mbta/dir", "p1", "h", "b"))
    }

    @Test
    fun workerDirectiveReferencesPlanPathAndVerifyLevel() {
        val d = PlanFileStore.formatWorkerDirective(".mbta/plans/p1.md", "버튼 수정", VerifyLevel.TEST)
        assertTrue(d.contains(".mbta/plans/p1.md"))
        assertTrue(d.contains("검증 레벨: test"))
        assertTrue(d.contains("버튼 수정"))
    }
}
