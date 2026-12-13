package com.mbta.app.data

import android.content.Context
import com.mbta.app.model.AgentSession
import com.mbta.app.model.AgentTokenUsage
import com.mbta.app.model.AiConnection
import com.mbta.app.model.AppThemeMode
import com.mbta.app.model.CustomSkill
import com.mbta.app.model.Project
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class WorkspaceStore(context: Context) : SessionStorage {
    private val prefs = context.getSharedPreferences("mbta_prefs", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    fun loadConnections(): List<AiConnection> {
        val raw = prefs.getString(KEY_CONNECTIONS, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<AiConnection>>(raw) }
            .getOrElse { emptyList() }
    }

    fun saveConnections(connections: List<AiConnection>) {
        prefs.edit().putString(KEY_CONNECTIONS, json.encodeToString(connections)).apply()
    }

    fun loadProjects(): List<Project> {
        val raw = prefs.getString(KEY_PROJECTS, null) ?: return defaultProjects
        return runCatching { json.decodeFromString<List<Project>>(raw) }
            .getOrElse { defaultProjects }
            .ifEmpty { defaultProjects }
    }

    override fun loadSessions(): List<AgentSession> {
        val raw = prefs.getString(KEY_SESSIONS, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<AgentSession>>(raw) }
            .getOrElse { emptyList() }
            .filter { it.connectionId != null }
    }

    override fun saveSessions(sessions: List<AgentSession>) {
        prefs.edit().putString(KEY_SESSIONS, json.encodeToString(sessions)).commit()
    }

    fun loadActiveSessionId(): String =
        prefs.getString(KEY_ACTIVE_SESSION, "") ?: ""

    fun saveActiveSessionId(id: String) {
        prefs.edit().putString(KEY_ACTIVE_SESSION, id).apply()
    }

    /** 폴더 메인창을 보고 있었을 때의 폴더 키 (없으면 빈 값). 앱을 다시 켤 때 같은 창을 열기 위함 */
    fun loadActiveFolderKey(): String = prefs.getString(KEY_ACTIVE_FOLDER, "") ?: ""

    fun saveActiveFolderKey(key: String) {
        prefs.edit().putString(KEY_ACTIVE_FOLDER, key).apply()
    }

    fun loadTokenUsage(): Map<String, AgentTokenUsage> {
        val raw = prefs.getString(KEY_TOKEN_USAGE, null) ?: return emptyMap()
        return runCatching { json.decodeFromString<Map<String, AgentTokenUsage>>(raw) }
            .getOrElse { emptyMap() }
    }

    fun saveTokenUsage(map: Map<String, AgentTokenUsage>) {
        prefs.edit().putString(KEY_TOKEN_USAGE, json.encodeToString(map)).apply()
    }

    fun loadThemeMode(): AppThemeMode {
        val raw = prefs.getString(KEY_THEME_MODE, AppThemeMode.DARK.name) ?: AppThemeMode.DARK.name
        return runCatching { AppThemeMode.valueOf(raw) }.getOrElse { AppThemeMode.DARK }
    }

    fun saveThemeMode(mode: AppThemeMode) {
        prefs.edit().putString(KEY_THEME_MODE, mode.name).apply()
    }

    fun loadCustomSkills(): List<CustomSkill> {
        val raw = prefs.getString(KEY_CUSTOM_SKILLS, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<CustomSkill>>(raw) }
            .getOrElse { emptyList() }
    }

    fun saveCustomSkills(skills: List<CustomSkill>) {
        prefs.edit().putString(KEY_CUSTOM_SKILLS, json.encodeToString(skills)).apply()
    }

    fun loadConfirmedLogins(): Set<String> =
        prefs.getStringSet(KEY_CONFIRMED_LOGINS, emptySet())?.toSet() ?: emptySet()

    fun saveConfirmedLogins(ids: Set<String>) {
        prefs.edit().putStringSet(KEY_CONFIRMED_LOGINS, ids).apply()
    }

    companion object {
        private val defaultProjects = listOf(Project(id = "proj_default", name = "기본 프로젝트"))

        private const val KEY_CONNECTIONS = "connections"
        private const val KEY_PROJECTS = "projects"
        private const val KEY_SESSIONS = "sessions"
        private const val KEY_ACTIVE_SESSION = "active_session_id"
        private const val KEY_ACTIVE_FOLDER = "active_folder_key"
        private const val KEY_TOKEN_USAGE = "token_usage"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_CUSTOM_SKILLS = "custom_skills"
        private const val KEY_CONFIRMED_LOGINS = "confirmed_logins"
    }
}
