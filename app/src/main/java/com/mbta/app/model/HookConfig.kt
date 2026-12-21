package com.mbta.app.model

enum class HookTarget {
    CLAUDE,
    ANTIGRAVITY
}

/**
 * Claude Code (~/.claude/settings.json) 및 Antigravity (~/.gemini/config/hooks.json) 훅 항목.
 */
data class LocalHookEntry(
    val id: String,
    val target: HookTarget,
    val name: String,
    val event: String,
    val matcher: String = "",
    val command: String,
    val timeoutSec: Int? = null,
    val enabled: Boolean = true
)

object HookEvents {
    val CLAUDE = listOf(
        "PreToolUse",
        "PostToolUse",
        "UserPromptSubmit",
        "Notification",
        "Stop",
        "SessionStart"
    )

    val ANTIGRAVITY = listOf(
        "PreToolUse",
        "PostToolUse",
        "SessionStart",
        "PreInvocation",
        "PostInvocation",
        "Stop"
    )

    fun eventsFor(target: HookTarget): List<String> = when (target) {
        HookTarget.CLAUDE -> CLAUDE
        HookTarget.ANTIGRAVITY -> ANTIGRAVITY
    }

    fun usesMatcher(event: String): Boolean =
        event == "PreToolUse" || event == "PostToolUse"
}
