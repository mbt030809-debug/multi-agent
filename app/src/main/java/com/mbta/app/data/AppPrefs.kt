package com.mbta.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** UI·기능별 SharedPreferences 키와 기본값을 한곳에서 관리 */
object AppPrefs {
    private const val UI_PREFS = "mbta_ui_prefs"

    private const val KEY_GEMINI_TASK_SESSIONS = "gemini_task_sessions"
    private const val KEY_GLOBAL_RULES_ENABLED = "global_rules_enabled"
    private const val KEY_GLOBAL_RULES_CACHE = "global_rules_cache"
    private const val KEY_AUTO_TRUST_FOLDER = "auto_trust_folder"
    private const val KEY_WIKI_INGEST_MODEL = "wiki_ingest_model"
    private const val KEY_WIKI_AUTO_SAVE = "wiki_web_auto_save"
    private const val KEY_A2UI_RENDER = "a2ui_render_enabled"
    private const val KEY_A2UI_AUTO_PROMPT = "a2ui_auto_prompt"
    private const val KEY_A2UI_DENSITY = "a2ui_density"
    private const val KEY_CHAT_LINE_PERCENT = "chat_line_percent"
    private const val KEY_CHAT_LETTER_STEP = "chat_letter_step"
    private const val KEY_SESSION_SORT_MODE = "session_sort_mode"
    private const val KEY_RAW_VIEW = "raw_view_enabled"
    private const val KEY_IDLE_COMPACT_ENABLED = "idle_compact_enabled"
    private const val KEY_IDLE_COMPACT_MINUTES = "idle_compact_minutes"
    private const val KEY_IDLE_COMPACT_MIN_TOKENS_K = "idle_compact_min_tokens_k"
    private const val KEY_TERMINAL_FONT_SIZE_SP = "terminal_font_size_sp"
    private const val KEY_CLI_AUTO_UPDATE = "cli_auto_update_enabled"
    private const val KEY_CLI_AUTO_UPDATE_LAST_MS = "cli_auto_update_last_ms"
    private const val KEY_CLI_AUTO_UPDATE_STATUS = "cli_auto_update_status"
    private const val KEY_AUTO_SKILL_ENABLED = "auto_skill_weekly_enabled"
    /** 개발자 · adb 진단 켜짐 키 (진단 장치가 값 변화를 바로 알아챔) */
    const val KEY_DEBUG_DIAG = "debug_adb_diag"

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
    /** CLI 의 폴더 신뢰 창을 앱이 대신 승인할지 (기본 켜짐) */
    fun isAutoTrustFolderEnabled(context: Context): Boolean =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO_TRUST_FOLDER, true)

    fun setAutoTrustFolderEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_AUTO_TRUST_FOLDER, enabled).apply()
    }
    /** 위키 '문서 저장' 에 쓰는 Claude 모델. 비면 CLI 기본 */
    fun getWikiIngestModel(context: Context): String =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getString(KEY_WIKI_INGEST_MODEL, "").orEmpty()

    fun setWikiIngestModel(context: Context, model: String) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putString(KEY_WIKI_INGEST_MODEL, model).apply()
    }
    /** 웹 AI 의 답에서 사실을 골라 위키에 자동 저장 (기본 켜짐) */
    fun isWikiAutoSaveEnabled(context: Context): Boolean =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getBoolean(KEY_WIKI_AUTO_SAVE, true)

    fun setWikiAutoSaveEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_WIKI_AUTO_SAVE, enabled).apply()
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
    private val _a2uiDensityFlow = MutableStateFlow<com.mbta.app.model.A2UiDensity?>(null)
    val a2uiDensityFlow: StateFlow<com.mbta.app.model.A2UiDensity?> = _a2uiDensityFlow

    /** A2UI 카드 내부 여백·간격 밀도 (COMPACT | NORMAL | RELAXED, 기본 보통) */
    fun getA2UiDensity(context: Context): com.mbta.app.model.A2UiDensity {
        val raw = context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_A2UI_DENSITY, com.mbta.app.model.A2UiDensity.NORMAL.name)
            ?: com.mbta.app.model.A2UiDensity.NORMAL.name
        val parsed = runCatching { com.mbta.app.model.A2UiDensity.valueOf(raw) }
            .getOrDefault(com.mbta.app.model.A2UiDensity.NORMAL)
        if (_a2uiDensityFlow.value == null) _a2uiDensityFlow.value = parsed
        return parsed
    }
    fun setA2UiDensity(context: Context, density: com.mbta.app.model.A2UiDensity) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putString(KEY_A2UI_DENSITY, density.name).apply()
        _a2uiDensityFlow.value = density
    }
    private val _chatSpacingFlow = MutableStateFlow<com.mbta.app.model.TextSpacing?>(null)
    val chatSpacingFlow: StateFlow<com.mbta.app.model.TextSpacing?> = _chatSpacingFlow

    /** 대화 글의 줄 간격과 자간 */
    fun getChatSpacing(context: Context): com.mbta.app.model.TextSpacing {
        val prefs = context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
        val saved = com.mbta.app.model.TextSpacing(prefs.getInt(KEY_CHAT_LINE_PERCENT, 100), prefs.getInt(KEY_CHAT_LETTER_STEP, 0)).limited()
        if (_chatSpacingFlow.value == null) _chatSpacingFlow.value = saved
        return saved
    }
    fun setChatSpacing(context: Context, spacing: com.mbta.app.model.TextSpacing) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_CHAT_LINE_PERCENT, spacing.linePercent).putInt(KEY_CHAT_LETTER_STEP, spacing.letterStep).apply()
        _chatSpacingFlow.value = spacing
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

    /** 마지막 명령 이후 일정 시간(기본 59분) 유휴 시 백그라운드 자동 컴팩트 여부 (기본 꺼짐) */
    fun isIdleCompactEnabled(context: Context): Boolean =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getBoolean(KEY_IDLE_COMPACT_ENABLED, false)
    fun setIdleCompactEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_IDLE_COMPACT_ENABLED, enabled).apply()
    }
    /** 유휴 자동 컴팩트 대기 시간(분, 기본 55분 · 1시간 프롬프트 캐시 만료 전 Doze 여유 포함) */
    fun getIdleCompactMinutes(context: Context): Int =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getInt(KEY_IDLE_COMPACT_MINUTES, 55).coerceIn(5, 180)
    fun setIdleCompactMinutes(context: Context, minutes: Int) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_IDLE_COMPACT_MINUTES, minutes.coerceIn(5, 180)).apply()
    }
    /** 유휴 자동 컴팩트 최소 컨텍스트 크기(K 토큰 단위, 기본 30K, 0이면 크기 제한 없음) */
    fun getIdleCompactMinTokensK(context: Context): Int =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getInt(KEY_IDLE_COMPACT_MIN_TOKENS_K, 30).coerceIn(0, 1000)
    fun setIdleCompactMinTokensK(context: Context, k: Int) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_IDLE_COMPACT_MIN_TOKENS_K, k.coerceIn(0, 1000)).apply()
    }
    /** 유휴 자동 컴팩트 최소 컨텍스트 크기(토큰 단위, 0이면 크기 제한 없음) */
    fun getIdleCompactMinTokens(context: Context): Long =
        getIdleCompactMinTokensK(context).toLong() * 1_000L

    /** 오케 v2 트랙·역할별 워커 연결/모델 슬롯 (빈 문자열이면 폴더 메인 연결·모델을 따름) */
    const val ORCH_V2_SLOT_ROUTER = "router"
    const val ORCH_V2_SLOT_TRACK_FAST = "track_fast"
    const val ORCH_V2_SLOT_TRACK_FULL = "track_full"
    const val ORCH_V2_SLOT_ROLE_IMPL = "role_impl"
    const val ORCH_V2_SLOT_ROLE_VERIFY = "role_verify"
    const val ORCH_V2_SLOT_ROLE_RESEARCH = "role_research"

    val ORCH_V2_ALL_SLOTS = listOf(
        ORCH_V2_SLOT_ROUTER,
        ORCH_V2_SLOT_TRACK_FAST,
        ORCH_V2_SLOT_TRACK_FULL,
        ORCH_V2_SLOT_ROLE_IMPL,
        ORCH_V2_SLOT_ROLE_VERIFY,
        ORCH_V2_SLOT_ROLE_RESEARCH,
    )

    fun getOrchV2WorkerConnectionId(context: Context, slot: String): String =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
            .getString("orch_v2_worker_conn_$slot", "").orEmpty()

    fun setOrchV2WorkerConnectionId(context: Context, slot: String, connectionId: String) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit()
            .putString("orch_v2_worker_conn_$slot", connectionId.trim()).apply()
    }

    fun getOrchV2WorkerModel(context: Context, slot: String): String =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
            .getString("orch_v2_worker_model_$slot", "").orEmpty()

    fun setOrchV2WorkerModel(context: Context, slot: String, model: String) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit()
            .putString("orch_v2_worker_model_$slot", model.trim()).apply()
    }

    fun getOrchV2WorkerEffort(context: Context, slot: String): String =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
            .getString("orch_v2_worker_effort_$slot", "").orEmpty()

    fun setOrchV2WorkerEffort(context: Context, slot: String, effort: String) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit()
            .putString("orch_v2_worker_effort_$slot", effort.trim()).apply()
    }

    /** 오케 v2 역할/트랙 슬롯 설정값 (연결 ID·모델·effort) */
    data class OrchSlotConfig(
        val connectionId: String = "",
        val model: String = "",
        val effort: String = "",
    )

    internal fun resolveOrchSlotConfig(
        hasSessionOverride: Boolean,
        session: OrchSlotConfig,
        global: OrchSlotConfig,
    ): OrchSlotConfig = if (hasSessionOverride) session else global

    private fun sessionSlotKey(sessionId: String, field: String, slot: String): String =
        "orch_v2_sess_${sessionId}_${field}_$slot"

    fun hasSessionOrchV2Slot(context: Context, sessionId: String, slot: String): Boolean {
        if (sessionId.isBlank()) return false
        return context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
            .getBoolean(sessionSlotKey(sessionId, "set", slot), false)
    }

    fun setSessionOrchV2Slot(
        context: Context,
        sessionId: String,
        slot: String,
        connectionId: String,
        model: String,
        effort: String,
    ) {
        if (sessionId.isBlank()) return
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(sessionSlotKey(sessionId, "set", slot), true)
            .putString(sessionSlotKey(sessionId, "conn", slot), connectionId.trim())
            .putString(sessionSlotKey(sessionId, "model", slot), model.trim())
            .putString(sessionSlotKey(sessionId, "effort", slot), effort.trim())
            .apply()
    }

    fun getEffectiveOrchV2Slot(context: Context, sessionId: String, slot: String): OrchSlotConfig {
        val prefs = context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
        val global = OrchSlotConfig(
            connectionId = prefs.getString("orch_v2_worker_conn_$slot", "").orEmpty(),
            model = prefs.getString("orch_v2_worker_model_$slot", "").orEmpty(),
            effort = prefs.getString("orch_v2_worker_effort_$slot", "").orEmpty(),
        )
        if (sessionId.isBlank()) return global
        val hasOverride = prefs.getBoolean(sessionSlotKey(sessionId, "set", slot), false)
        val session = OrchSlotConfig(
            connectionId = prefs.getString(sessionSlotKey(sessionId, "conn", slot), "").orEmpty(),
            model = prefs.getString(sessionSlotKey(sessionId, "model", slot), "").orEmpty(),
            effort = prefs.getString(sessionSlotKey(sessionId, "effort", slot), "").orEmpty(),
        )
        return resolveOrchSlotConfig(hasOverride, session, global)
    }

    fun clearSessionOrchV2Overrides(context: Context, sessionId: String) {
        if (sessionId.isBlank()) return
        val ed = context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit()
        ORCH_V2_ALL_SLOTS.forEach { slot ->
            ed.remove(sessionSlotKey(sessionId, "set", slot))
            ed.remove(sessionSlotKey(sessionId, "conn", slot))
            ed.remove(sessionSlotKey(sessionId, "model", slot))
            ed.remove(sessionSlotKey(sessionId, "effort", slot))
        }
        ed.apply()
    }

    fun clearOrchV2WorkerOverrides(context: Context) {
        val ed = context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit()
        ORCH_V2_ALL_SLOTS.forEach { slot ->
            ed.remove("orch_v2_worker_conn_$slot")
            ed.remove("orch_v2_worker_model_$slot")
            ed.remove("orch_v2_worker_effort_$slot")
        }
        ed.apply()
    }

    fun isCliAutoUpdateEnabled(context: Context): Boolean =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getBoolean(KEY_CLI_AUTO_UPDATE, false)
    fun setCliAutoUpdateEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_CLI_AUTO_UPDATE, enabled).apply()
    }
    fun getCliAutoUpdateLastMs(context: Context): Long =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getLong(KEY_CLI_AUTO_UPDATE_LAST_MS, 0L)
    fun setCliAutoUpdateLastMs(context: Context, ts: Long) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_CLI_AUTO_UPDATE_LAST_MS, ts).apply()
    }
    fun getCliAutoUpdateStatus(context: Context): String =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getString(KEY_CLI_AUTO_UPDATE_STATUS, "").orEmpty()
    fun setCliAutoUpdateStatus(context: Context, status: String) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putString(KEY_CLI_AUTO_UPDATE_STATUS, status).apply()
    }
    fun isAutoSkillEnabled(context: Context): Boolean =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO_SKILL_ENABLED, false)
    fun setAutoSkillEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_AUTO_SKILL_ENABLED, enabled).apply()
    }

    /** 개발자 · adb 진단 (기본 꺼짐). 켜면 debug 패키지의 수신기·로그 버퍼가 만들어짐 */
    fun isDebugDiagEnabled(context: Context): Boolean =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getBoolean(KEY_DEBUG_DIAG, false)
    fun setDebugDiagEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_DEBUG_DIAG, enabled).apply()
    }
    /** 내장 터미널 글자 크기(sp). 핀치 줌으로 바꾸면 저장해 유지 */
    fun getTerminalFontSizeSp(context: Context): Float =
        com.mbta.app.terminal.TerminalManager.clampFontSizeSp(
            context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
                .getFloat(KEY_TERMINAL_FONT_SIZE_SP, com.mbta.app.terminal.TerminalManager.DEFAULT_FONT_SIZE_SP)
        )
    fun setTerminalFontSizeSp(context: Context, sp: Float) {
        val clamped = com.mbta.app.terminal.TerminalManager.clampFontSizeSp(sp)
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit()
            .putFloat(KEY_TERMINAL_FONT_SIZE_SP, clamped).apply()
    }
    /** 위 값이 바뀌는 것을 듣기 위한 설정 파일 */
    fun uiPrefs(context: Context): android.content.SharedPreferences =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
}
