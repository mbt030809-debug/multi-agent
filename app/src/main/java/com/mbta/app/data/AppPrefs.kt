package com.mbta.app.data

import android.content.Context

/** UI·기능별 SharedPreferences 키와 기본값을 한곳에서 관리 */
object AppPrefs {
    private const val UI_PREFS = "mbta_ui_prefs"
    private const val KNOWLEDGE_PREFS = "mbta_knowledge"

    private const val KEY_GEMINI_TASK_SESSIONS = "gemini_task_sessions"
    private const val KEY_WIKI_RAG = "wiki_rag_enabled"
    private const val KEY_GLOBAL_RULES_ENABLED = "global_rules_enabled"
    private const val KEY_GLOBAL_RULES_CACHE = "global_rules_cache"
    private const val KEY_REFINE_MODEL = "refine_model"
    const val DEFAULT_REFINE_MODEL = "Gemini 4 Hydrogen (Low)"

    private const val KEY_REFINE_MODE = "refine_mode"
    private const val KEY_REFINE_HOURS = "refine_hours"
    private const val KEY_REFINE_LAST = "refine_last_at"
    /** AI 심화 정리 자동 실행 방식: 수동 / 작업 끝날 때마다 / N시간마다 */
    const val REFINE_MANUAL = "manual"
    const val REFINE_ON_DONE = "on_done"
    const val REFINE_INTERVAL = "interval"
    const val DEFAULT_REFINE_HOURS = 6



    fun getKnowledgeRefineModel(context: Context): String =
        context.getSharedPreferences(KNOWLEDGE_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_REFINE_MODEL, DEFAULT_REFINE_MODEL) ?: DEFAULT_REFINE_MODEL

    fun setKnowledgeRefineModel(context: Context, model: String) {
        context.getSharedPreferences(KNOWLEDGE_PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_REFINE_MODEL, model).apply()
    }

    fun getRefineMode(context: Context): String =
        context.getSharedPreferences(KNOWLEDGE_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_REFINE_MODE, REFINE_MANUAL) ?: REFINE_MANUAL

    fun setRefineMode(context: Context, mode: String) {
        context.getSharedPreferences(KNOWLEDGE_PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_REFINE_MODE, mode).apply()
    }

    fun getRefineHours(context: Context): Int =
        context.getSharedPreferences(KNOWLEDGE_PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_REFINE_HOURS, DEFAULT_REFINE_HOURS)

    fun setRefineHours(context: Context, hours: Int) {
        context.getSharedPreferences(KNOWLEDGE_PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY_REFINE_HOURS, hours).apply()
    }

    fun getRefineLastAt(context: Context): Long =
        context.getSharedPreferences(KNOWLEDGE_PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_REFINE_LAST, 0L)

    fun setRefineLastAt(context: Context, at: Long) {
        context.getSharedPreferences(KNOWLEDGE_PREFS, Context.MODE_PRIVATE)
            .edit().putLong(KEY_REFINE_LAST, at).apply()
    }

    /** 새 Gemini 세션을 만들 때 '태스크' 로 시작하기로 고른 세션 ID 들 */
    fun isGeminiTaskSession(context: Context, sessionId: String): Boolean =
        sessionId.isNotBlank() && context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_GEMINI_TASK_SESSIONS, emptySet()).orEmpty().contains(sessionId)

    fun setGeminiTaskSession(context: Context, sessionId: String, enabled: Boolean) {
        val prefs = context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
        val set = prefs.getStringSet(KEY_GEMINI_TASK_SESSIONS, emptySet()).orEmpty().toMutableSet()
        if (enabled) set.add(sessionId) else set.remove(sessionId)
        prefs.edit().putStringSet(KEY_GEMINI_TASK_SESSIONS, set).apply()
    }
    /** AI 요청 앞에 wiki-connect 의 관련 노트를 붙일지 (기본 켜짐) */
    fun isWikiRagEnabled(context: Context): Boolean =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getBoolean(KEY_WIKI_RAG, true)
    fun setWikiRagEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_WIKI_RAG, enabled).apply()
    }
    /** 모든 AI(API·웹·오케스트레이션)에 전역 지침을 자동 적용할지 (기본 켜짐) */
    fun isGlobalRulesEnabled(context: Context): Boolean =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getBoolean(KEY_GLOBAL_RULES_ENABLED, true)
    fun setGlobalRulesEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_GLOBAL_RULES_ENABLED, enabled).apply()
    }
    /** 브리지가 꺼져 있을 때 대비한 전역 지침 로컬 캐시 */
    fun getCachedGlobalRules(context: Context): String =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getString(KEY_GLOBAL_RULES_CACHE, "").orEmpty()
    fun setCachedGlobalRules(context: Context, rules: String) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putString(KEY_GLOBAL_RULES_CACHE, rules).apply()
    }
}
