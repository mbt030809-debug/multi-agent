package com.mbta.app.terminal

import com.mbta.app.model.HookEvents
import com.mbta.app.model.HookTarget
import com.mbta.app.model.LocalHookEntry
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Claude Code (~/.claude/settings.json) 및 Antigravity (~/.gemini/config/hooks.json) 훅을
 * 안전하게 조회·추가·수정·켜기/끄기·삭제한다.
 * Claude Code settings.json 의 다른 키(env, permissions, model 등)는 그대로 보존하며,
 * 비활성화된 Claude 훅은 별도 파일(~/.claude/mbta_disabled_hooks.json)에 보관해 스키마 호환성을 유지한다.
 */
object LocalHooksOps {
    private val lock = Any()

    private fun homeDir(): File {
        val ctx = DirectCliClient.contextOrNull()
        if (ctx != null) return TerminalBootstrap.homeDir(ctx)
        return File(System.getProperty("user.home") ?: "/data/data/com.termux/files/home")
    }

    private fun claudeSettingsFile(home: File) = File(home, ".claude/settings.json")
    private fun claudeDisabledFile(home: File) = File(home, ".claude/mbta_disabled_hooks.json")
    private fun agyHooksFile(home: File) = File(home, ".gemini/config/hooks.json")

    fun listHooks(home: File = homeDir()): List<LocalHookEntry> = synchronized(lock) {
        val result = mutableListOf<LocalHookEntry>()
        result.addAll(readClaudeHooks(home))
        result.addAll(readAgyHooks(home))
        result
    }

    fun upsertHook(entry: LocalHookEntry, home: File = homeDir()): Boolean = synchronized(lock) {
        val cleanCmd = entry.command.trim()
        val cleanEvent = entry.event.trim()
        if (cleanCmd.isEmpty() || cleanEvent.isEmpty()) return false
        return when (entry.target) {
            HookTarget.CLAUDE -> upsertClaudeHook(entry.copy(command = cleanCmd, event = cleanEvent), home)
            HookTarget.ANTIGRAVITY -> upsertAgyHook(entry.copy(command = cleanCmd, event = cleanEvent), home)
        }
    }

    fun toggleHook(id: String, enabled: Boolean, home: File = homeDir()): Boolean = synchronized(lock) {
        val target = listHooks(home).firstOrNull { it.id == id } ?: return false
        if (target.enabled == enabled) return true
        return upsertHook(target.copy(enabled = enabled), home)
    }

    fun deleteHook(id: String, home: File = homeDir()): Boolean = synchronized(lock) {
        val target = listHooks(home).firstOrNull { it.id == id } ?: return false
        return when (target.target) {
            HookTarget.CLAUDE -> deleteClaudeHook(target, home)
            HookTarget.ANTIGRAVITY -> deleteAgyHook(target, home)
        }
    }

    // -------------------------------------------------------------------------
    // Claude Code (~/.claude/settings.json + ~/.claude/mbta_disabled_hooks.json)
    // -------------------------------------------------------------------------

    private fun readClaudeHooks(home: File): List<LocalHookEntry> {
        val active = mutableListOf<LocalHookEntry>()
        val settingsObj = readJsonObject(claudeSettingsFile(home))
        val hooksObj = settingsObj?.optJSONObject("hooks")
        if (hooksObj != null) {
            active.addAll(parseClaudeHooksObject(hooksObj, enabled = true))
        }
        val disabledObj = readJsonObject(claudeDisabledFile(home))
        val disabledHooks = disabledObj?.optJSONObject("hooks")
        if (disabledHooks != null) {
            active.addAll(parseClaudeHooksObject(disabledHooks, enabled = false))
        }
        return active
    }

    private fun parseClaudeHooksObject(hooksObj: JSONObject, enabled: Boolean): List<LocalHookEntry> {
        val out = mutableListOf<LocalHookEntry>()
        val keys = hooksObj.keys()
        while (keys.hasNext()) {
            val event = keys.next()
            val arr = hooksObj.optJSONArray(event) ?: continue
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val matcher = item.optString("matcher", "")
                val innerHooks = item.optJSONArray("hooks")
                if (innerHooks != null) {
                    for (j in 0 until innerHooks.length()) {
                        val h = innerHooks.optJSONObject(j) ?: continue
                        val cmd = h.optString("command", "").trim()
                        if (cmd.isEmpty()) continue
                        val timeout = if (h.has("timeout") && !h.isNull("timeout")) h.optInt("timeout") else null
                        val id = claudeHookId(event, matcher, cmd)
                        out.add(
                            LocalHookEntry(
                                id = id,
                                target = HookTarget.CLAUDE,
                                name = if (matcher.isNotBlank()) "$event ($matcher)" else event,
                                event = event,
                                matcher = matcher,
                                command = cmd,
                                timeoutSec = timeout,
                                enabled = enabled
                            )
                        )
                    }
                } else {
                    val cmd = item.optString("command", "").trim()
                    if (cmd.isNotEmpty()) {
                        val timeout = if (item.has("timeout") && !item.isNull("timeout")) item.optInt("timeout") else null
                        out.add(
                            LocalHookEntry(
                                id = claudeHookId(event, "", cmd),
                                target = HookTarget.CLAUDE,
                                name = event,
                                event = event,
                                matcher = "",
                                command = cmd,
                                timeoutSec = timeout,
                                enabled = enabled
                            )
                        )
                    }
                }
            }
        }
        return out
    }

    private fun claudeHookId(event: String, matcher: String, command: String): String =
        "claude|$event|$matcher|${command.hashCode()}"

    private fun upsertClaudeHook(entry: LocalHookEntry, home: File): Boolean {
        val all = readClaudeHooks(home).toMutableList()
        val oldIdx = all.indexOfFirst { it.id == entry.id }
        val updatedEntry = entry.copy(
            id = claudeHookId(entry.event, entry.matcher.trim(), entry.command),
            matcher = if (HookEvents.usesMatcher(entry.event)) entry.matcher.trim() else "",
            name = entry.name.ifBlank {
                if (entry.matcher.isNotBlank()) "${entry.event} (${entry.matcher.trim()})" else entry.event
            }
        )
        if (oldIdx >= 0) {
            all[oldIdx] = updatedEntry
        } else {
            // 중복 id 가 있으면 덮어쓰기
            val dupIdx = all.indexOfFirst { it.id == updatedEntry.id }
            if (dupIdx >= 0) all[dupIdx] = updatedEntry else all.add(updatedEntry)
        }
        return writeClaudeHooks(all, home)
    }

    private fun deleteClaudeHook(entry: LocalHookEntry, home: File): Boolean {
        val all = readClaudeHooks(home).filterNot { it.id == entry.id }
        return writeClaudeHooks(all, home)
    }

    private fun writeClaudeHooks(entries: List<LocalHookEntry>, home: File): Boolean {
        val activeEntries = entries.filter { it.enabled }
        val disabledEntries = entries.filterNot { it.enabled }

        val settingsFile = claudeSettingsFile(home)
        val settingsObj = readJsonObject(settingsFile) ?: JSONObject()
        val activeHooksObj = buildClaudeHooksJson(activeEntries)
        if (activeHooksObj.length() > 0) {
            settingsObj.put("hooks", activeHooksObj)
        } else {
            settingsObj.remove("hooks")
        }
        val okActive = writeJsonObjectSafely(settingsFile, settingsObj)

        val disabledFile = claudeDisabledFile(home)
        val okDisabled = if (disabledEntries.isEmpty()) {
            if (disabledFile.exists()) disabledFile.delete() else true
        } else {
            val wrapper = JSONObject().put("hooks", buildClaudeHooksJson(disabledEntries))
            writeJsonObjectSafely(disabledFile, wrapper)
        }
        return okActive && okDisabled
    }

    private fun buildClaudeHooksJson(entries: List<LocalHookEntry>): JSONObject {
        val root = JSONObject()
        val byEvent = entries.groupBy { it.event }
        for ((event, list) in byEvent) {
            val eventArr = JSONArray()
            val byMatcher = list.groupBy { it.matcher }
            for ((matcher, group) in byMatcher) {
                val handlerArr = JSONArray()
                for (h in group) {
                    val hObj = JSONObject()
                        .put("type", "command")
                        .put("command", h.command)
                    if (h.timeoutSec != null && h.timeoutSec > 0) {
                        hObj.put("timeout", h.timeoutSec)
                    }
                    handlerArr.put(hObj)
                }
                val groupObj = JSONObject()
                if (matcher.isNotBlank()) {
                    groupObj.put("matcher", matcher)
                }
                groupObj.put("hooks", handlerArr)
                eventArr.put(groupObj)
            }
            root.put(event, eventArr)
        }
        return root
    }

    // -------------------------------------------------------------------------
    // Antigravity (~/.gemini/config/hooks.json)
    // -------------------------------------------------------------------------

    private fun agyHookId(name: String, event: String, matcher: String, command: String): String =
        "agy|$name|$event|$matcher|${command.hashCode()}"

    private fun readAgyHooks(home: File): List<LocalHookEntry> {
        val root = readJsonObject(agyHooksFile(home)) ?: return emptyList()
        val out = mutableListOf<LocalHookEntry>()
        val hookNames = root.keys()
        while (hookNames.hasNext()) {
            val hookName = hookNames.next()
            val spec = root.optJSONObject(hookName) ?: continue
            val enabled = spec.optBoolean("enabled", true)
            val eventKeys = spec.keys()
            while (eventKeys.hasNext()) {
                val event = eventKeys.next()
                if (event == "enabled") continue
                val arr = spec.optJSONArray(event) ?: continue
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val innerHooks = item.optJSONArray("hooks")
                    if (innerHooks != null) {
                        val matcher = item.optString("matcher", "")
                        for (j in 0 until innerHooks.length()) {
                            val h = innerHooks.optJSONObject(j) ?: continue
                            val cmd = h.optString("command", "").trim()
                            if (cmd.isEmpty()) continue
                            val timeout = if (h.has("timeout") && !h.isNull("timeout")) h.optInt("timeout") else null
                            out.add(
                                LocalHookEntry(
                                    id = agyHookId(hookName, event, matcher, cmd),
                                    target = HookTarget.ANTIGRAVITY,
                                    name = hookName,
                                    event = event,
                                    matcher = matcher,
                                    command = cmd,
                                    timeoutSec = timeout,
                                    enabled = enabled
                                )
                            )
                        }
                    } else {
                        val cmd = item.optString("command", "").trim()
                        if (cmd.isEmpty()) continue
                        val timeout = if (item.has("timeout") && !item.isNull("timeout")) item.optInt("timeout") else null
                        out.add(
                            LocalHookEntry(
                                id = agyHookId(hookName, event, "", cmd),
                                target = HookTarget.ANTIGRAVITY,
                                name = hookName,
                                event = event,
                                matcher = "",
                                command = cmd,
                                timeoutSec = timeout,
                                enabled = enabled
                            )
                        )
                    }
                }
            }
        }
        return out
    }

    private fun upsertAgyHook(entry: LocalHookEntry, home: File): Boolean {
        val file = agyHooksFile(home)
        val root = readJsonObject(file) ?: JSONObject()
        val oldList = readAgyHooks(home)
        val existing = oldList.firstOrNull { it.id == entry.id }

        val cleanName = entry.name.trim()
            .ifBlank { "hook-${entry.event.lowercase()}" }
            .replace(Regex("[^a-zA-Z0-9._가-힣-]"), "-")
        val cleanMatcher = if (HookEvents.usesMatcher(entry.event)) entry.matcher.trim() else ""

        // 기존 항목이 있었다면 먼저 제거
        if (existing != null) {
            removeEntryFromAgyJson(root, existing)
        }
        // 새 항목 추가
        val spec = root.optJSONObject(cleanName) ?: JSONObject().also { root.put(cleanName, it) }
        if (!entry.enabled) {
            spec.put("enabled", false)
        } else {
            spec.remove("enabled")
        }

        val handlerObj = JSONObject()
            .put("type", "command")
            .put("command", entry.command)
        if (entry.timeoutSec != null && entry.timeoutSec > 0) {
            handlerObj.put("timeout", entry.timeoutSec)
        }

        val eventArr = spec.optJSONArray(entry.event) ?: JSONArray().also { spec.put(entry.event, it) }
        if (HookEvents.usesMatcher(entry.event)) {
            var matchedGroup: JSONObject? = null
            for (i in 0 until eventArr.length()) {
                val g = eventArr.optJSONObject(i) ?: continue
                if (g.optString("matcher", "") == cleanMatcher && g.optJSONArray("hooks") != null) {
                    matchedGroup = g
                    break
                }
            }
            if (matchedGroup != null) {
                matchedGroup.optJSONArray("hooks")?.put(handlerObj)
            } else {
                val g = JSONObject()
                if (cleanMatcher.isNotBlank()) g.put("matcher", cleanMatcher)
                g.put("hooks", JSONArray().put(handlerObj))
                eventArr.put(g)
            }
        } else {
            eventArr.put(handlerObj)
        }
        return writeJsonObjectSafely(file, root)
    }

    private fun deleteAgyHook(entry: LocalHookEntry, home: File): Boolean {
        val file = agyHooksFile(home)
        val root = readJsonObject(file) ?: return false
        removeEntryFromAgyJson(root, entry)
        return writeJsonObjectSafely(file, root)
    }

    private fun removeEntryFromAgyJson(root: JSONObject, target: LocalHookEntry) {
        val spec = root.optJSONObject(target.name) ?: return
        val eventArr = spec.optJSONArray(target.event) ?: return
        val nextEventArr = JSONArray()
        var removedOne = false
        for (i in 0 until eventArr.length()) {
            val item = eventArr.optJSONObject(i) ?: continue
            val innerHooks = item.optJSONArray("hooks")
            if (innerHooks != null) {
                val matcher = item.optString("matcher", "")
                val nextInner = JSONArray()
                for (j in 0 until innerHooks.length()) {
                    val h = innerHooks.optJSONObject(j) ?: continue
                    val cmd = h.optString("command", "").trim()
                    if (!removedOne && matcher == target.matcher && cmd == target.command) {
                        removedOne = true
                    } else {
                        nextInner.put(h)
                    }
                }
                if (nextInner.length() > 0) {
                    val copyGroup = JSONObject(item.toString())
                    copyGroup.put("hooks", nextInner)
                    nextEventArr.put(copyGroup)
                }
            } else {
                val cmd = item.optString("command", "").trim()
                if (!removedOne && target.matcher.isEmpty() && cmd == target.command) {
                    removedOne = true
                } else {
                    nextEventArr.put(item)
                }
            }
        }
        if (nextEventArr.length() > 0) {
            spec.put(target.event, nextEventArr)
        } else {
            spec.remove(target.event)
        }
        // 이벤트 키가 하나도 남지 않았으면 훅 엔트리 자체를 제거
        var hasEvents = false
        val keys = spec.keys()
        while (keys.hasNext()) {
            if (keys.next() != "enabled") {
                hasEvents = true
                break
            }
        }
        if (!hasEvents) {
            root.remove(target.name)
        }
    }

    // -------------------------------------------------------------------------
    // JSON 파일 안전 입출력
    // -------------------------------------------------------------------------

    private fun readJsonObject(file: File): JSONObject? {
        if (!file.isFile) return null
        return runCatching {
            val raw = file.readText(Charsets.UTF_8).trim()
            if (raw.isEmpty()) JSONObject() else JSONObject(raw)
        }.getOrNull()
    }

    private fun writeJsonObjectSafely(file: File, obj: JSONObject): Boolean = runCatching {
        file.parentFile?.mkdirs()
        if (file.isFile) {
            val bak = File(file.parentFile, "${file.name}.bak")
            runCatching { file.copyTo(bak, overwrite = true) }
        }
        val rendered = obj.toString(2) + "\n"
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(rendered, Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(rendered, Charsets.UTF_8)
            tmp.delete()
        }
        true
    }.getOrDefault(false)
}
