package com.mbta.app.data

import android.content.Context

/** UI·기능별 SharedPreferences 키와 기본값을 한곳에서 관리 */
object AppPrefs {
    private const val UI_PREFS = "mbta_ui_prefs"
    private const val KNOWLEDGE_PREFS = "mbta_knowledge"

    private const val KEY_AUTO_RESUME = "auto_resume_enabled"
    private const val KEY_REFINE_MODEL = "refine_model"
    const val DEFAULT_REFINE_MODEL = "Gemini 4 Hydrogen (Low)"

    fun isAutoResumeEnabled(context: Context): Boolean =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_RESUME, true)

    fun setAutoResumeEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUTO_RESUME, enabled).apply()
    }

    fun getKnowledgeRefineModel(context: Context): String =
        context.getSharedPreferences(KNOWLEDGE_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_REFINE_MODEL, DEFAULT_REFINE_MODEL) ?: DEFAULT_REFINE_MODEL

    fun setKnowledgeRefineModel(context: Context, model: String) {
        context.getSharedPreferences(KNOWLEDGE_PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_REFINE_MODEL, model).apply()
    }
}
