package com.mbta.app.terminal

import android.content.Context
import android.util.Log
import com.mbta.app.data.AppPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Claude Code · Antigravity(agy) CLI 백그라운드 자동 업데이트.
 * 설정의 ON/OFF 토글이 켜져 있을 때 하루 1회(24시간 주기) 유휴 상태에서 조용히 최신 버전을 확인하고 반영한다.
 */
object CliAutoUpdater {
    private const val TAG = "CliAutoUpdater"
    const val CHECK_INTERVAL_MS = 24 * 60 * 60_000L

    private val running = AtomicBoolean(false)

    data class ToolUpdateResult(
        val label: String,
        val beforeVersion: String,
        val afterVersion: String,
        val updated: Boolean,
        val error: String? = null,
    )

    data class UpdateSummary(
        val updatedAny: Boolean,
        val message: String,
    )

    internal fun isCheckDue(
        enabled: Boolean,
        lastCheckMs: Long,
        nowMs: Long,
        intervalMs: Long = CHECK_INTERVAL_MS,
    ): Boolean {
        if (!enabled) return false
        if (lastCheckMs <= 0L) return true
        return nowMs - lastCheckMs >= intervalMs
    }

    internal fun extractVersion(raw: String): String =
        Regex("""\b\d+\.\d+\.\d+(?:[-+][A-Za-z0-9._-]+)?\b""")
            .find(raw)
            ?.value
            .orEmpty()

    internal fun isNewerVersion(current: String, latest: String): Boolean {
        val cur = extractVersion(current)
        val lat = extractVersion(latest)
        if (lat.isBlank()) return false
        if (cur.isBlank()) return true
        if (cur == lat) return false
        val cParts = cur.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val lParts = lat.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(cParts.size, lParts.size)
        for (i in 0 until maxLen) {
            val c = cParts.getOrElse(i) { 0 }
            val l = lParts.getOrElse(i) { 0 }
            if (l != c) return l > c
        }
        return lat != cur
    }

    internal fun buildClaudeCheckAndUpdateScript(): String = """
        CUR=$(claude --version 2>/dev/null | head -n 1 || true)
        LAT=$(npm view @anthropic-ai/claude-code version 2>/dev/null | head -n 1 || true)
        echo "MBTA_CUR=${'$'}CUR"
        echo "MBTA_LAT=${'$'}LAT"
        if [ -z "${'$'}LAT" ]; then
          echo "MBTA_STATUS=SKIP_NET"
          exit 0
        fi
        if echo "${'$'}CUR" | grep -Fq "${'$'}LAT"; then
          echo "MBTA_AFTER=${'$'}CUR"
          echo "MBTA_STATUS=UP_TO_DATE"
          exit 0
        fi
        npm install -g @anthropic-ai/claude-code@latest >/dev/null 2>&1 && \
          (claude-code-termux update >/dev/null 2>&1 || curl -fsSL https://raw.githubusercontent.com/bd-loser/claude-code-termux/main/install.sh | bash >/dev/null 2>&1)
        RC=${'$'}?
        AFTER=$(claude --version 2>/dev/null | head -n 1 || true)
        echo "MBTA_AFTER=${'$'}AFTER"
        if [ "${'$'}RC" -eq 0 ]; then
          echo "MBTA_STATUS=UPDATED"
        else
          echo "MBTA_STATUS=FAIL"
        fi
    """.trimIndent()

    internal fun buildAgyCheckAndUpdateScript(): String = """
        CUR=$(agy --version 2>/dev/null | head -n 1 || true)
        echo "MBTA_CUR=${'$'}CUR"
        AGY_AUTO_UPDATE=1 agy update -y >/dev/null 2>&1
        RC=${'$'}?
        AFTER=$(agy --version 2>/dev/null | head -n 1 || true)
        echo "MBTA_AFTER=${'$'}AFTER"
        if [ "${'$'}RC" -ne 0 ]; then
          echo "MBTA_STATUS=FAIL"
        elif [ -n "${'$'}AFTER" ] && [ "${'$'}AFTER" != "${'$'}CUR" ]; then
          echo "MBTA_STATUS=UPDATED"
        else
          echo "MBTA_STATUS=UP_TO_DATE"
        fi
    """.trimIndent()

    internal fun parseShellResult(label: String, output: String, shellError: String?): ToolUpdateResult {
        if (!shellError.isNullOrBlank()) {
            return ToolUpdateResult(label, "", "", updated = false, error = shellError.take(120))
        }
        val map = HashMap<String, String>()
        output.lineSequence().forEach { line ->
            val idx = line.indexOf('=')
            if (idx > 0 && line.startsWith("MBTA_")) {
                map[line.substring(0, idx)] = line.substring(idx + 1).trim()
            }
        }
        val cur = extractVersion(map["MBTA_CUR"].orEmpty())
        val after = extractVersion(map["MBTA_AFTER"].orEmpty()).ifBlank { cur }
        val status = map["MBTA_STATUS"].orEmpty()
        return when (status) {
            "UPDATED" -> ToolUpdateResult(label, cur, after, updated = after.isNotBlank() && after != cur)
            "UP_TO_DATE" -> ToolUpdateResult(label, cur, after, updated = false)
            "SKIP_NET" -> ToolUpdateResult(label, cur, cur, updated = false, error = "네트워크 확인 실패")
            else -> ToolUpdateResult(label, cur, after, updated = false, error = "업데이트 실패")
        }
    }

    internal fun summarizeResults(results: List<ToolUpdateResult>): UpdateSummary {
        if (results.isEmpty()) {
            return UpdateSummary(false, "설치된 Claude·Antigravity 없음")
        }
        val updated = results.filter { it.updated }
        if (updated.isNotEmpty()) {
            val parts = updated.map { r ->
                if (r.beforeVersion.isNotBlank() && r.afterVersion.isNotBlank()) {
                    "${r.label} ${r.beforeVersion}→${r.afterVersion}"
                } else {
                    "${r.label} 업데이트됨"
                }
            }
            return UpdateSummary(true, "CLI 자동 업데이트 완료: ${parts.joinToString(" · ")}")
        }
        val failed = results.filter { !it.error.isNullOrBlank() }
        if (failed.size == results.size) {
            return UpdateSummary(false, "자동 업데이트 확인 실패")
        }
        val versions = results.filter { it.error.isNullOrBlank() }.map { r ->
            if (r.afterVersion.isNotBlank()) "${r.label} ${r.afterVersion}" else "${r.label} 최신"
        }
        return UpdateSummary(false, "최신 유지 (${versions.joinToString(" · ")})")
    }

    /**
     * 자동 업데이트가 켜져 있고 마지막 확인 후 24시간이 지났으면 백그라운드에서 실행한다.
     * 작업 중인 세션이나 CLI PTY 가 있으면 건너뛰고 다음 유휴 시점에 다시 확인한다.
     */
    suspend fun runIfDue(
        context: Context,
        force: Boolean = false,
        isBusy: () -> Boolean = { false },
    ): UpdateSummary? = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        if (!DirectCliClient.isReady()) return@withContext null
        val now = System.currentTimeMillis()
        if (!force && !isCheckDue(AppPrefs.isCliAutoUpdateEnabled(appCtx), AppPrefs.getCliAutoUpdateLastMs(appCtx), now)) {
            return@withContext null
        }
        if (isBusy()) return@withContext null
        if (!running.compareAndSet(false, true)) return@withContext null
        try {
            val results = ArrayList<ToolUpdateResult>()
            if (DirectCliClient.isCliInstalled("claude") && !CliPtyBridge.hasBusyPtyForKind("claude")) {
                val r = DirectCliClient.runShell(buildClaudeCheckAndUpdateScript())
                results += parseShellResult("Claude", r.text, r.error)
            }
            if (DirectCliClient.isCliInstalled("agy") && !CliPtyBridge.hasBusyPtyForKind("agy")) {
                val r = DirectCliClient.runShell(buildAgyCheckAndUpdateScript())
                results += parseShellResult("Antigravity", r.text, r.error)
            }
            val summary = summarizeResults(results)
            // 네트워크 일시 실패로 전부 실패한 경우를 제외하고 마지막 확인 시각 기록
            if (results.isEmpty() || results.any { it.error == null }) {
                AppPrefs.setCliAutoUpdateLastMs(appCtx, System.currentTimeMillis())
            }
            AppPrefs.setCliAutoUpdateStatus(appCtx, summary.message)
            Log.i(TAG, "CLI auto-update finished: ${summary.message}")
            summary
        } finally {
            running.set(false)
        }
    }
}
