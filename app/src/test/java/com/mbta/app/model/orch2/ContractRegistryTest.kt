package com.mbta.app.model.orch2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContractRegistryTest {
    @Test
    fun freezeAndHashMatchingTracksVersionAndAffectedTasks() {
        val reg1 = ContractRegistry().freeze("api-v1", "sha-111", setOf("t1", "t2"))
        assertTrue(reg1.isHashMatching("api-v1", "sha-111"))
        assertFalse(reg1.isHashMatching("api-v1", "sha-222"))
        assertEquals(setOf("t1", "t2"), reg1.affectedTasks("api-v1"))
        assertEquals(1, reg1.contracts["api-v1"]?.version)

        val reg2 = reg1.freeze("api-v1", "sha-222", setOf("t3"))
        assertEquals(2, reg2.contracts["api-v1"]?.version)
        assertEquals(setOf("t1", "t2", "t3"), reg2.affectedTasks("api-v1"))
    }

    @Test
    fun changeRequestCounterIsIndependentPerContractId() {
        var reg = ContractRegistry()
            .freeze("contract-A", "hA", setOf("t1"))
            .freeze("contract-B", "hB", setOf("t2"))

        // 계약 A 1회차 → 자동 승인
        val (r1, d1) = reg.requestChange("contract-A")
        assertEquals(ContractChangeDecision.AUTO_APPROVE, d1)
        reg = r1

        // 계약 B 1회차 → 계약 A와 무관하게 자동 승인
        val (r2, d2) = reg.requestChange("contract-B")
        assertEquals(ContractChangeDecision.AUTO_APPROVE, d2)
        reg = r2

        // 계약 A 2회차 → 사용자 확인 에스컬레이션
        val (r3, d3) = reg.requestChange("contract-A")
        assertEquals(ContractChangeDecision.ESCALATE_USER, d3)
        assertEquals(2, r3.contracts["contract-A"]?.changeRequestCount)
        assertEquals(1, r3.contracts["contract-B"]?.changeRequestCount)

        // 미등록 계약
        val (_, dUnknown) = r3.requestChange("no-such")
        assertEquals(ContractChangeDecision.UNKNOWN_CONTRACT, dUnknown)
    }
}
