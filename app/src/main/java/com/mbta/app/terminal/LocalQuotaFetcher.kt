package com.mbta.app.terminal

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.OffsetDateTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

data class LocalQuotaResult(
    val pct: Int?,
    val label: String,
    val fiveHourResetMs: Long = 0L,
    val weekResetMs: Long = 0L
)

/**
 * 외부 HTTP 브리지 서버 없이 내장 Termux 환경에서 직접 Claude Code / Antigravity CLI 사용량을 조회한다.
 * - Claude Code: ~/.claude/.credentials.json OAuth 토큰 → https://api.anthropic.com/api/oauth/usage
 * - Antigravity: `agy -p /usage --output-format text` 실행 후 출력 파싱
 */
object LocalQuotaFetcher {
    private const val CACHE_TTL_MS = 120_000L
    private const val BACKOFF_MS = 300_000L
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val cache = ConcurrentHashMap<String, Pair<Long, LocalQuotaResult>>()
    private val backoffUntil = ConcurrentHashMap<String, Long>()

    fun fetchQuota(kind: String, force: Boolean = false): LocalQuotaResult {
        val norm = normalizeKind(kind)
        if (norm.isEmpty()) return LocalQuotaResult(null, "")
        val now = System.currentTimeMillis()
        val cached = cache[norm]
        if (!force && cached != null && (now - cached.first) < CACHE_TTL_MS) {
            return cached.second
        }
        val until = backoffUntil[norm] ?: 0L
        if (!force && now < until) {
            return cached?.second ?: LocalQuotaResult(null, "")
        }

        val (result, rateLimited) = when (norm) {
            "claude" -> fetchClaudeQuota()
            "antigravity" -> fetchAgyQuota()
            else -> LocalQuotaResult(null, "") to false
        }

        if (result.pct != null) {
            cache[norm] = System.currentTimeMillis() to result
            backoffUntil.remove(norm)
            return result
        }
        if (rateLimited) {
            backoffUntil[norm] = System.currentTimeMillis() + BACKOFF_MS
        }
        return cached?.second ?: result
    }

    private fun normalizeKind(kind: String): String {
        val k = kind.trim().lowercase()
        return when {
            k == "claude" || k.contains("claude") -> "claude"
            k == "antigravity" || k == "agy" || k.contains("antigravity") -> "antigravity"
            else -> ""
        }
    }

    private fun resolveHomeDir(): File {
        val ctx = DirectCliClient.contextOrNull()
        return if (ctx != null) {
            TerminalBootstrap.homeDir(ctx)
        } else {
            File("/data/data/com.termux/files/home")
        }
    }

    private fun fetchClaudeQuota(): Pair<LocalQuotaResult, Boolean> {
        return try {
            val credFile = File(resolveHomeDir(), ".claude/.credentials.json")
            if (!credFile.isFile) return LocalQuotaResult(null, "") to false
            val raw = credFile.readText(Charsets.UTF_8)
            val root = json.parseToJsonElement(raw).jsonObject
            val token = root["claudeAiOauth"]?.jsonObject?.get("accessToken")?.jsonPrimitive?.contentOrNull
                ?: root["accessToken"]?.jsonPrimitive?.contentOrNull
                ?: return LocalQuotaResult(null, "") to false
            if (token.isBlank()) return LocalQuotaResult(null, "") to false

            val conn = (URL("https://api.anthropic.com/api/oauth/usage").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("anthropic-beta", "oauth-2025-04-20")
                setRequestProperty("Content-Type", "application/json")
            }
            try {
                val code = conn.responseCode
                if (code == 429) return LocalQuotaResult(null, "") to true
                if (code !in 200..299) return LocalQuotaResult(null, "") to false
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                parseClaudeUsageJson(body) to false
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            LocalQuotaResult(null, "") to false
        }
    }

    private fun fetchAgyQuota(): Pair<LocalQuotaResult, Boolean> {
        return try {
            val ctx = DirectCliClient.contextOrNull()
            val agyBin = DirectCliClient.findBinary("agy")?.absolutePath ?: return LocalQuotaResult(null, "") to false
            val pb = ProcessBuilder(agyBin, "-p", "/usage", "--output-format", "text")
            pb.redirectErrorStream(true)
            val home = resolveHomeDir()
            if (home.isDirectory) pb.directory(home)
            if (ctx != null) {
                val env = pb.environment()
                env.putAll(TerminalBootstrap.buildEnvironmentMap(ctx))
                val homePath = home.absolutePath
                env["PATH"] = "${env["PATH"]}:$homePath/.local/bin:$homePath/bin"
            }
            val proc = pb.start()
            val out = proc.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val finished = proc.waitFor(25L, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return LocalQuotaResult(null, "") to false
            }
            val rateLimited = out.contains("429") || out.contains("rate limit", ignoreCase = true)
            parseAgyUsageOutput(out) to rateLimited
        } catch (_: Exception) {
            LocalQuotaResult(null, "") to false
        }
    }

    internal fun parseClaudeUsageJson(raw: String): LocalQuotaResult {
        return try {
            val obj = json.parseToJsonElement(raw).jsonObject
            val fh = obj["five_hour"]?.jsonObject
            val sd = obj["seven_day"]?.jsonObject
            val h5 = fh?.get("utilization")?.jsonPrimitive?.doubleOrNull?.let { u ->
                (100.0 - u).roundToInt().coerceIn(0, 100)
            }
            val d7 = sd?.get("utilization")?.jsonPrimitive?.doubleOrNull?.let { u ->
                (100.0 - u).roundToInt().coerceIn(0, 100)
            }
            val primary = h5 ?: d7 ?: return LocalQuotaResult(null, "")
            val parts = mutableListOf<String>()
            if (h5 != null) parts.add("5시간 ${h5}%")
            if (d7 != null) parts.add("주간 ${d7}%")
            val r5 = isoToMs(fh?.get("resets_at")?.jsonPrimitive?.contentOrNull)
            val r7 = isoToMs(sd?.get("resets_at")?.jsonPrimitive?.contentOrNull)
            LocalQuotaResult(primary, parts.joinToString(" · "), r5, r7)
        } catch (_: Exception) {
            LocalQuotaResult(null, "")
        }
    }

    internal fun parseAgyUsageOutput(out: String, nowMs: Long = System.currentTimeMillis()): LocalQuotaResult {
        var g5: Int? = null
        var g7: Int? = null
        var c5: Int? = null
        var c7: Int? = null
        var reset5 = 0L
        var reset7 = 0L
        val pctRegex = Regex("(\\d{1,3})\\s*%")
        val multiSpaceRegex = Regex("\\s{2,}")

        for (rawLine in out.lines()) {
            val parts = if (rawLine.contains('\t')) {
                rawLine.split('\t').map { it.trim() }
            } else {
                rawLine.trim().split(multiSpaceRegex).map { it.trim() }
            }
            if (parts.size < 3) continue
            val group = parts[0].lowercase()
            val metric = parts[1].lowercase()
            val pctMatch = pctRegex.find(parts[2]) ?: continue
            val value = pctMatch.groupValues[1].toIntOrNull()?.coerceIn(0, 100) ?: continue
            val rawReset = if (parts.size > 3) parts.drop(3).joinToString(" ").trim() else ""
            val absMs = isoToMs(rawReset)
            val resetTs = if (absMs > 0L) {
                absMs
            } else {
                val dur = durationToMs(rawReset)
                if (dur > 0L) nowMs + dur else 0L
            }
            when {
                group.contains("gemini") -> {
                    when {
                        metric.contains("five hour") || metric.contains("5") -> {
                            g5 = value
                            if (resetTs > 0L) reset5 = resetTs
                        }
                        metric.contains("weekly") || metric.contains("week") -> {
                            g7 = value
                            if (resetTs > 0L) reset7 = resetTs
                        }
                    }
                }
                group.contains("claude") || group.contains("gpt") -> {
                    when {
                        metric.contains("five hour") || metric.contains("5") -> c5 = value
                        metric.contains("weekly") || metric.contains("week") -> c7 = value
                    }
                }
            }
        }

        val primary = g5 ?: g7 ?: c5 ?: return LocalQuotaResult(null, "")
        val lblParts = mutableListOf<String>()
        if (g5 != null) lblParts.add("5시간 ${g5}%")
        if (g7 != null) lblParts.add("주간 ${g7}%")
        if (c5 != null && c7 != null) lblParts.add("Claude/GPT 5시간 ${c5}% · 주간 ${c7}%")
        return LocalQuotaResult(primary, lblParts.joinToString(" · "), reset5, reset7)
    }

    internal fun isoToMs(value: String?): Long {
        if (value.isNullOrBlank()) return 0L
        val s = value.trim()
        return runCatching { Instant.parse(s).toEpochMilli() }
            .recoverCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }
            .getOrDefault(0L)
    }

    internal fun durationToMs(text: String): Long {
        if (text.isBlank()) return 0L
        val regex = Regex("(\\d+)\\s*([dhms])(?![a-z])")
        var totalSec = 0L
        for (m in regex.findAll(text.lowercase())) {
            val n = m.groupValues[1].toLongOrNull() ?: continue
            val mult = when (m.groupValues[2]) {
                "d" -> 86400L
                "h" -> 3600L
                "m" -> 60L
                "s" -> 1L
                else -> 0L
            }
            totalSec += n * mult
        }
        return totalSec * 1000L
    }
}
