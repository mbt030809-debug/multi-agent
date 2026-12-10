package com.mbta.app.data

import android.content.Context

/** UI·기능별 SharedPreferences 키와 기본값을 한곳에서 관리 */
object AppPrefs {
    private const val UI_PREFS = "mbta_ui_prefs"

    private const val KEY_GEMINI_TASK_SESSIONS = "gemini_task_sessions"
    private const val KEY_WIKI_RAG = "wiki_rag_enabled"
    private const val KEY_LLM_WIKI_MODEL = "llm_wiki_model"
    private const val KEY_GLOBAL_RULES_ENABLED = "global_rules_enabled"
    private const val KEY_GLOBAL_RULES_CACHE = "global_rules_cache"
    private const val KEY_A2UI_RENDER = "a2ui_render_enabled"
    private const val KEY_A2UI_AUTO_PROMPT = "a2ui_auto_prompt"
    private const val KEY_SESSION_SORT_MODE = "session_sort_mode"
    private const val KEY_RAW_VIEW = "raw_view_enabled"
    private const val KEY_FLOW_COLLAPSED = "flow_chart_collapsed_folders"

    /** 새 Gemini 세션을 만들 때 '태스크' 로 시작하기로 고른 세션 ID 들 */
    /** 프로젝트 흐름 차트를 접어 둔 폴더들 */
    fun flowCollapsedFolders(context: Context): Set<String> =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getStringSet(KEY_FLOW_COLLAPSED, emptySet()).orEmpty().toSet()
    fun setFlowCollapsedFolders(context: Context, folders: Set<String>) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putStringSet(KEY_FLOW_COLLAPSED, folders).apply()
    }

    fun isGeminiTaskSession(context: Context, sessionId: String): Boolean =
        sessionId.isNotBlank() && context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_GEMINI_TASK_SESSIONS, emptySet()).orEmpty().contains(sessionId)

    fun setGeminiTaskSession(context: Context, sessionId: String, enabled: Boolean) {
        val prefs = context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
        val set = prefs.getStringSet(KEY_GEMINI_TASK_SESSIONS, emptySet()).orEmpty().toMutableSet()
        if (enabled) set.add(sessionId) else set.remove(sessionId)
        prefs.edit().putStringSet(KEY_GEMINI_TASK_SESSIONS, set).apply()
    }
    /** AI 요청 앞에 LLM Wiki 의 관련 문서를 붙일지 (기본 켜짐) */
    fun isWikiRagEnabled(context: Context): Boolean =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getBoolean(KEY_WIKI_RAG, true)
    fun setWikiRagEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_WIKI_RAG, enabled).apply()
    }
    /** 카파시 LLM Wiki 정리 모델 (claude-haiku | gemini-hydrogen | chatgpt-default) */
    fun getLlmWikiModel(context: Context): String =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getString(KEY_LLM_WIKI_MODEL, "claude-haiku") ?: "claude-haiku"
    fun setLlmWikiModel(context: Context, model: String) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LLM_WIKI_MODEL, model).apply()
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
    /** 채팅창에서 ```a2ui 블록을 네이티브 Compose UI 로 렌더링할지 (기본 켜짐) */
    fun isA2UiRenderEnabled(context: Context): Boolean =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getBoolean(KEY_A2UI_RENDER, true)
    fun setA2UiRenderEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_A2UI_RENDER, enabled).apply()
    }
    /** AI 요청 시 A2UI 활용 안내를 자동으로 붙일지 (기본 켜짐) */
    fun isA2UiAutoPromptEnabled(context: Context): Boolean =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getBoolean(KEY_A2UI_AUTO_PROMPT, true)
    fun setA2UiAutoPromptEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_A2UI_AUTO_PROMPT, enabled).apply()
    }
    /** 세션 목록 정렬 방식 (RECENT | NAME | MANUAL) */
    fun getSessionSortMode(context: Context): com.mbta.app.model.SessionSortMode {
        val raw = context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_SESSION_SORT_MODE, com.mbta.app.model.SessionSortMode.MANUAL.name)
            ?: com.mbta.app.model.SessionSortMode.MANUAL.name
        return runCatching { com.mbta.app.model.SessionSortMode.valueOf(raw) }
            .getOrDefault(com.mbta.app.model.SessionSortMode.MANUAL)
    }
    fun setSessionSortMode(context: Context, mode: com.mbta.app.model.SessionSortMode) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putString(KEY_SESSION_SORT_MODE, mode.name).apply()
    }
    /** 채팅 말풍선에서 주고받는 대화의 가공 전 원문(RAW) 보기 버튼 표시 여부 (기본 꺼짐) */
    fun isRawViewEnabled(context: Context): Boolean =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getBoolean(KEY_RAW_VIEW, false)
    fun setRawViewEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_RAW_VIEW, enabled).apply()
    }
}
