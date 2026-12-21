package com.mbta.app.terminal

import com.mbta.app.model.HookTarget
import com.mbta.app.model.LocalHookEntry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class LocalHooksOpsTest {

    @Test
    fun claudeHooksPreserveOtherSettingsAndToggleViaSidecarFile() {
        val home = Files.createTempDirectory("mbta-hooks-claude").toFile()
        try {
            val settingsFile = File(home, ".claude/settings.json").apply {
                parentFile?.mkdirs()
                writeText(
                    """
                    {
                      "model": "sonnet",
                      "env": { "DISABLE_AUTOUPDATER": "1" },
                      "hooks": {
                        "PreToolUse": [
                          {
                            "matcher": "Bash|Edit",
                            "hooks": [
                              { "type": "command", "command": "python3 guard.py", "timeout": 5 }
                            ]
                          }
                        ]
                      }
                    }
                    """.trimIndent()
                )
            }

            val initial = LocalHooksOps.listHooks(home)
            assertEquals(1, initial.size)
            assertEquals(HookTarget.CLAUDE, initial[0].target)
            assertEquals("PreToolUse", initial[0].event)
            assertEquals("Bash|Edit", initial[0].matcher)
            assertEquals("python3 guard.py", initial[0].command)
            assertEquals(5, initial[0].timeoutSec)
            assertTrue(initial[0].enabled)

            // 비활성화하면 settings.json 의 hooks 에서 빠지고 다른 설정 키는 유지됨
            assertTrue(LocalHooksOps.toggleHook(initial[0].id, false, home))
            val afterDisableJson = JSONObject(settingsFile.readText())
            assertEquals("sonnet", afterDisableJson.getString("model"))
            assertFalse(afterDisableJson.has("hooks"))

            val listedDisabled = LocalHooksOps.listHooks(home)
            assertEquals(1, listedDisabled.size)
            assertFalse(listedDisabled[0].enabled)

            // 다시 활성화하면 settings.json 으로 복원됨
            assertTrue(LocalHooksOps.toggleHook(listedDisabled[0].id, true, home))
            val afterEnableJson = JSONObject(settingsFile.readText())
            assertTrue(afterEnableJson.has("hooks"))
            assertTrue(LocalHooksOps.listHooks(home)[0].enabled)

            // 삭제
            assertTrue(LocalHooksOps.deleteHook(LocalHooksOps.listHooks(home)[0].id, home))
            assertTrue(LocalHooksOps.listHooks(home).isEmpty())
            assertEquals("sonnet", JSONObject(settingsFile.readText()).getString("model"))
        } finally {
            home.deleteRecursively()
        }
    }

    @Test
    fun antigravityHooksSupportGroupedAndFlatEvents() {
        val home = Files.createTempDirectory("mbta-hooks-agy").toFile()
        try {
            val grouped = LocalHookEntry(
                id = "",
                target = HookTarget.ANTIGRAVITY,
                name = "lint-guard",
                event = "PreToolUse",
                matcher = "run_command",
                command = "./lint.sh",
                timeoutSec = 10,
                enabled = true
            )
            assertTrue(LocalHooksOps.upsertHook(grouped, home))

            val flat = LocalHookEntry(
                id = "",
                target = HookTarget.ANTIGRAVITY,
                name = "session-notice",
                event = "Stop",
                matcher = "",
                command = "echo done",
                timeoutSec = null,
                enabled = true
            )
            assertTrue(LocalHooksOps.upsertHook(flat, home))

            val hooks = LocalHooksOps.listHooks(home)
            assertEquals(2, hooks.size)

            val lint = hooks.first { it.name == "lint-guard" }
            assertEquals("run_command", lint.matcher)
            assertTrue(LocalHooksOps.toggleHook(lint.id, false, home))
            val toggled = LocalHooksOps.listHooks(home).first { it.name == "lint-guard" }
            assertFalse(toggled.enabled)

            assertTrue(LocalHooksOps.deleteHook(toggled.id, home))
            val remaining = LocalHooksOps.listHooks(home)
            assertEquals(1, remaining.size)
            assertEquals("session-notice", remaining[0].name)
        } finally {
            home.deleteRecursively()
        }
    }
}
