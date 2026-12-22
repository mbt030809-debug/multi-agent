package com.mbta.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class AppPrefsOrchSlotTest {

    @Test
    fun resolveOrchSlotConfig_usesGlobalWhenSessionHasNoOverride() {
        val global = AppPrefs.OrchSlotConfig("conn-claude", "sonnet", "medium")
        val resolved = AppPrefs.resolveOrchSlotConfig(
            hasSessionOverride = false,
            session = AppPrefs.OrchSlotConfig(),
            global = global,
        )
        assertEquals(global, resolved)
    }

    @Test
    fun resolveOrchSlotConfig_prefersSessionOverrideEvenWhenClearedToDefault() {
        val global = AppPrefs.OrchSlotConfig("conn-claude", "haiku", "low")
        val custom = AppPrefs.OrchSlotConfig("conn-agy", "Gemini 3", "high")
        assertEquals(
            custom,
            AppPrefs.resolveOrchSlotConfig(hasSessionOverride = true, session = custom, global = global),
        )
        // 세션에서 명시적으로 '기본값 사용'(빈 값)으로 바꾼 경우 전역 설정으로 되돌아가지 않음
        val cleared = AppPrefs.OrchSlotConfig()
        assertEquals(
            cleared,
            AppPrefs.resolveOrchSlotConfig(hasSessionOverride = true, session = cleared, global = global),
        )
    }
}
