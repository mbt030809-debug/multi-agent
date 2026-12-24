package com.mbta.app.terminal

import org.junit.Assert.assertEquals
import org.junit.Test

/** 세션을 지울 때 그 세션의 오케 CLI 키만 고르는지 (이름 전체가 맞는 것만) */
class OrchSessionNamesTest {
    private fun names(id: String, vararg keys: String) = CliPtyBridge.orchSessionNames(keys.toList(), id)

    @Test
    fun picksWorkerApproveAndMainKeysOfTheSession() {
        assertEquals(
            setOf("orch2-s1-t1", "orch2-s1-t23", "orch2-approve-s1-t2", "orch2-main-s1"),
            names(
                "s1", "orch2-s1-t1", "agy:orch2-s1-t1", "turn:orch2-s1-t23", "orch2-approve-s1-t2",
                "orch2-main-s1", "agy:orch2-main-s1", "turn:orch2-main-s1",
            ),
        )
    }

    @Test
    fun keepsKeysOfSimilarSessions() {
        assertEquals(
            setOf("orch2-s1-t1"),
            names(
                "s1", "orch2-s1-t1", "orch2-s1-extra-t1", "orch2-s10-t1", "orch2-xs1-t1", "orch2-s1-t1-t1", "orch2-s1-t", "orch2-s1-t1x",
                "orch2-s1-t1\n", "orch2-main-s1-extra", "orch2-main-s10", "orch2-router-s1", "x:orch2-s1-t1", "s1", "agy:s1", "s10",
            ),
        )
    }

    @Test
    fun treatsTheIdAsPlainText() {
        assertEquals(emptySet<String>(), names("s.", "orch2-s1-t1", "orch2-main-s1"))
        assertEquals(emptySet<String>(), names(".*", "orch2-s1-t1", "orch2-main-s1"))
    }

    @Test
    fun blankIdPicksNothing() {
        for (id in listOf("", " ", "\t")) {
            assertEquals(emptySet<String>(), names(id, "orch2--t1", "orch2-main-", "orch2-$id-t1", "orch2-main-$id", "orch2-s1-t1", id))
        }
    }

    /** `orch2-main-s1-t1` 은 'main-s1' 의 워커일 수도 's1-t1' 의 메인일 수도 있음: 누구 것인지 모르면 남김 */
    @Test
    fun keepsKeysWhoseOwnerIsAmbiguous() {
        assertEquals(emptySet<String>(), names("main-s1", "orch2-main-s1-t1"))
        assertEquals(emptySet<String>(), names("s1-t1", "orch2-main-s1-t1"))
        assertEquals(emptySet<String>(), names("approve-s1", "orch2-approve-s1-t1"))
    }
}
