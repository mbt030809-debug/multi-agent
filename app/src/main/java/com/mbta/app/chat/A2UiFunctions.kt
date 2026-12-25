package com.mbta.app.chat

import org.json.JSONArray
import org.json.JSONObject
import java.math.RoundingMode
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Currency
import java.util.Locale

/**
 * A2UI v1.0 기본 목록의 함수(`{"@call": 이름, "args": {…}}`)를 계산하는 순수 함수.
 * 글 만들기(formatString 등), 입력 검사(required 등), 참·거짓(and·or·not), 목록 순번(@index).
 */
object A2UiFunctions {

    private const val MAX_DEPTH = 20
    private const val MAX_PATTERN = 256
    private const val MAX_REGEX_VALUE = 4096
    private const val MAX_BRANCH_REPEAT = 12
    private val EMAIL = Regex("""^[^\s@]+@[^\s@]+\.[^\s@]+$""")
    private val NUMBER = Regex("""-?\d+(\.\d+)?""")
    private val CALL = Regex("""(?s)(@?[\p{L}_][\p{L}\p{N}_]*)\s*\((.*)\)""")
    private val ARG = Regex("""(?s)\s*([\p{L}_][\p{L}\p{N}_]*)\s*:(.*)""")

    private class Failed(message: String) : Exception(message)

    /** 함수의 값. 모르는 함수이거나 계산하지 못하면 null (카드의 다른 부분은 그대로 보임) */
    fun evaluate(call: A2UiValue.Call, model: Map<String, Any?>): Any? = runCatching { Scope(model, call.base, call.index).run(call, 0) }.getOrNull()

    /**
     * [checks] 가운데 처음 어긋난 것의 안내 글. 모두 맞으면 null, 안내 글이 없으면 "".
     * 규격과 다른 점: 계산하지 못한 함수(모르는 이름, 쓸 수 없는 정규식)는 건너뜀. 어긋난 것으로 치면 버튼을 영영 누를 수 없음
     */
    fun failure(checks: List<A2UiCheck>, model: Map<String, Any?>): String? {
        for (check in checks) {
            val condition = check.condition
            val result = A2UiParser.resolveValue(condition, model)
            if (truth(result) || (result == null && condition is A2UiValue.Call)) continue
            val own = A2UiParser.resolveString(check.message, model)
            val given = (result as? Map<*, *>)?.get("message")?.toString().orEmpty()
            return if (condition is A2UiValue.Path) given.ifBlank { own } else own.ifBlank { given }
        }
        return null
    }

    /** 규격의 참·거짓 바꾸기. 검사 결과는 `valid`, 글은 "true" 만 참, 수는 0 이 아니면 참 */
    fun truth(value: Any?): Boolean = when (value) {
        is Boolean -> value
        is String -> value.equals("true", ignoreCase = true)
        is Number -> value.toDouble() != 0.0
        is Map<*, *> -> value["valid"] == true
        else -> false
    }

    /** 링크로 열어도 되는 주소인지. 앱 안의 파일이나 다른 앱의 기능을 여는 주소는 막음 */
    fun isOpenable(url: String): Boolean {
        if (url.isEmpty() || url.any { it.isWhitespace() || it.isISOControl() || it == '\\' || Character.getType(it) == Character.FORMAT.toInt() }) return false
        val scheme = url.substringBefore(':', "").lowercase()
        if (scheme == "mailto" || scheme == "tel") return url.length > scheme.length + 1
        if (scheme != "http" && scheme != "https") return false
        val rest = url.substring(scheme.length + 1)
        if (!rest.startsWith("//")) return false
        val host = rest.drop(2).takeWhile { it != '/' && it != '?' && it != '#' }
        return host.isNotEmpty() && '@' !in host
    }

    private class Scope(val model: Map<String, Any?>, val base: String?, val index: Int?) {

        fun run(call: A2UiValue.Call, depth: Int): Any? {
            if (depth > MAX_DEPTH) throw Failed("너무 깊음")
            return apply(call.name, call.args.mapValues { (_, v) -> value(v, depth + 1) }, depth)
        }

        fun value(v: A2UiValue, depth: Int): Any? = when (v) {
            is A2UiValue.Literal -> v.value
            is A2UiValue.Path -> path(v.path)
            is A2UiValue.Many -> v.items.map { value(it, depth + 1) }
            is A2UiValue.Call -> run(v, depth)
        }

        fun path(path: String): Any? = A2UiParser.resolvePath(model, A2UiParser.absolutePath(base, path))

        fun apply(name: String, args: Map<String, Any?>, depth: Int): Any? {
            val value = args["value"]
            return when (name) {
                "@index" -> (index ?: throw Failed("목록 밖의 @index")) + (number(args["offset"])?.toInt() ?: 0)
                "required" -> valid(value != null && value != "" && (value as? Collection<*>)?.isEmpty() != true)
                "regex" -> valid(matches(text(args["pattern"]), text(value)))
                "length" -> {
                    val size = (value as? Collection<*>)?.size ?: text(value).let { it.codePointCount(0, it.length) }
                    valid(inRange(size.toDouble(), args))
                }
                "numeric" -> valid(number(value)?.let { inRange(it, args) } == true)
                "email" -> valid(EMAIL.matches(text(value)))
                "and" -> list(args["values"]).all(::truth)
                "or" -> list(args["values"]).any(::truth)
                "not" -> !truth(value)
                "formatString" -> interpolate(text(value), depth + 1)
                "formatNumber" -> number(value)?.let { format(NumberFormat.getNumberInstance(), it, args) }
                "formatCurrency" -> number(value)?.let { n ->
                    val unit = Currency.getInstance(text(args["currency"]).uppercase(Locale.ROOT))
                    val style = NumberFormat.getCurrencyInstance().apply {
                        currency = unit
                        minimumFractionDigits = unit.defaultFractionDigits.coerceAtLeast(0)
                        maximumFractionDigits = unit.defaultFractionDigits.coerceAtLeast(0)
                    }
                    format(style, n, args)
                }
                "formatDate" -> date(value)?.format(DateTimeFormatter.ofPattern(text(args["format"]), Locale.getDefault()))
                "pluralize" -> {
                    // 0·1·2 는 규격이 정한 대로, 그 밖에는 언어마다 다른 갈래 대신 other 를 씀 (한국어는 갈래가 없음)
                    val key = when (number(value)) { 0.0 -> "zero"; 1.0 -> "one"; 2.0 -> "two"; else -> "other" }
                    text(args[key] ?: args["other"])
                }
                else -> throw Failed("모르는 함수 $name")
            }
        }

        /** 글 안의 `${…}` 를 값으로 바꿈. `\${` 는 글자 그대로의 `${` */
        fun interpolate(source: String, depth: Int): String {
            if (depth > MAX_DEPTH) throw Failed("너무 깊음")
            val out = StringBuilder()
            var i = 0
            while (i < source.length) {
                when {
                    source.startsWith("\\\${", i) -> { out.append("\${"); i += 3 }
                    source.startsWith("\${", i) -> {
                        val end = closing(source, i + 2)
                        if (end < 0) { out.append(source, i, source.length); i = source.length } else {
                            out.append(text(runCatching { expression(source.substring(i + 2, end), depth + 1) }.getOrNull()))
                            i = end + 1
                        }
                    }
                    else -> out.append(source[i++])
                }
            }
            return out.toString()
        }

        private fun expression(raw: String, depth: Int): Any? {
            if (depth > MAX_DEPTH) throw Failed("너무 깊음")
            val s = raw.trim()
            if (s.startsWith("\${") && closing(s, 2) == s.length - 1) return expression(s.substring(2, s.length - 1), depth + 1)
            if (s.length >= 2 && (s[0] == '\'' || s[0] == '"') && s.last() == s[0]) {
                return s.substring(1, s.length - 1).replace(Regex("""\\(.)"""), "$1")
            }
            when (s) { "true" -> return true; "false" -> return false; "null" -> return null }
            if (NUMBER.matches(s)) return s.toDouble()
            val call = CALL.matchEntire(s) ?: return path(s)
            val args = split(call.groupValues[2]).associate { part ->
                val m = ARG.matchEntire(part) ?: throw Failed("이름 없는 값")
                m.groupValues[1] to expression(m.groupValues[2], depth + 1)
            }
            return apply(call.groupValues[1], args, depth + 1)
        }
    }

    /** [from] 부터 읽어, 이미 열린 `${` 를 닫는 `}` 의 위치. 없으면 -1 */
    private fun closing(s: String, from: Int): Int {
        var open = 1
        var quote = 0.toChar()
        var i = from
        while (i < s.length) {
            val c = s[i]
            when {
                quote != 0.toChar() -> if (c == '\\') i++ else if (c == quote) quote = 0.toChar()
                c == '\'' || c == '"' -> quote = c
                c == '{' -> open++
                c == '}' -> if (--open == 0) return i
            }
            i++
        }
        return -1
    }

    /** 괄호와 따옴표 밖의 쉼표로 나눔 */
    private fun split(s: String): List<String> {
        val parts = mutableListOf<String>()
        var depth = 0
        var quote = 0.toChar()
        var start = 0
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                quote != 0.toChar() -> if (c == '\\') i++ else if (c == quote) quote = 0.toChar()
                c == '\'' || c == '"' -> quote = c
                c == '(' || c == '{' -> depth++
                c == ')' || c == '}' -> depth--
                c == ',' && depth == 0 -> { parts.add(s.substring(start, i)); start = i + 1 }
            }
            i++
        }
        parts.add(s.substring(start))
        return parts.filter { it.isNotBlank() }
    }

    private fun valid(ok: Boolean): Map<String, Any?> = mapOf("valid" to ok)

    private fun list(v: Any?): List<Any?> = (v as? Iterable<*>)?.toList() ?: throw Failed("목록이 아님")

    private fun inRange(n: Double, args: Map<String, Any?>): Boolean =
        n >= (number(args["min"]) ?: Double.NEGATIVE_INFINITY) && n <= (number(args["max"]) ?: Double.POSITIVE_INFINITY)

    private fun number(v: Any?): Double? = when (v) {
        is Number -> v.toDouble()
        is String -> v.trim().toDoubleOrNull()
        else -> null
    }?.takeIf { it.isFinite() }

    /** 값을 글로. 정수인 소수는 ".0" 을 떼고, 목록과 묶음은 JSON 으로 */
    internal fun text(v: Any?): String = when (v) {
        null -> ""
        is Double, is Float -> (v as Number).toDouble().let { d -> if (d == Math.rint(d) && Math.abs(d) < 1e15) d.toLong().toString() else v.toString() }
        is Map<*, *> -> JSONObject(v).toString()
        is Iterable<*> -> JSONArray(v.toList()).toString()
        else -> v.toString()
    }

    private fun format(style: NumberFormat, n: Double, args: Map<String, Any?>): String {
        style.roundingMode = RoundingMode.HALF_UP
        number(args["decimals"])?.toInt()?.coerceIn(0, 20)?.let {
            style.minimumFractionDigits = it
            style.maximumFractionDigits = it
        }
        style.isGroupingUsed = args["grouping"]?.let(::truth) ?: true
        return style.format(n)
    }

    /** ISO 8601 글이나 1970년부터의 밀리초를 폰의 시간대로 읽음 */
    private fun date(v: Any?): ZonedDateTime? {
        val zone = ZoneId.systemDefault()
        if (v is Number) return Instant.ofEpochMilli(v.toLong()).atZone(zone)
        val s = text(v).trim()
        if (s.isEmpty()) return null
        return runCatching { OffsetDateTime.parse(s).atZoneSameInstant(zone) }
            .recoverCatching { LocalDateTime.parse(s).atZone(zone) }
            .recoverCatching { LocalDate.parse(s).atStartOfDay(zone) }
            .recoverCatching { LocalTime.parse(s).atDate(LocalDate.now(zone)).atZone(zone) }
            .getOrNull()
    }

    private fun matches(pattern: String, value: String): Boolean {
        if (!isSafePattern(pattern)) throw Failed("쓸 수 없는 정규식")
        if (value.codePointCount(0, value.length) > MAX_REGEX_VALUE) return false
        return Regex(pattern).containsMatchIn(value)
    }

    /**
     * 화면을 멈추게 할 수 있는 정규식을 막음: 너무 김, 되돌아보기·이름·앞 묶음 다시 쓰기,
     * 끝없는 반복이 든 묶음을 다시 반복하는 것, 갈래(|)가 든 묶음을 끝없이 또는 많이 반복하는 것. 규격의 검사보다 단순해서 안전한 것도 일부 막힐 수 있음
     */
    internal fun isSafePattern(p: String): Boolean {
        if (p.codePointCount(0, p.length) > MAX_PATTERN) return false
        class Group { var loops = false; var branches = false }
        val stack = ArrayDeque(listOf(Group()))
        var inClass = false
        var closed: Group? = null
        var i = 0
        while (i < p.length) {
            val c = p[i]
            var justClosed: Group? = null
            when {
                c == '\\' -> {
                    val next = p.getOrNull(i + 1) ?: return false
                    if (!inClass && next in '1'..'9' || next in "kpPcQEGAZz") return false
                    i++
                }
                inClass -> if (c == ']') inClass = false
                c == '[' -> inClass = true
                c == '(' -> {
                    if (p.startsWith("(?", i)) {
                        val kind = p.getOrNull(i + 2)
                        if (kind != ':' && kind != '=' && kind != '!') return false
                        i += 2
                    }
                    stack.addLast(Group())
                }
                c == ')' -> {
                    if (stack.size < 2) return false
                    justClosed = stack.removeLast()
                    if (justClosed.loops) stack.last().loops = true
                    if (justClosed.branches) stack.last().branches = true
                }
                c == '|' -> stack.last().branches = true
                c == '*' || c == '+' || c == '{' -> {
                    val body = if (c == '{') Regex("""\{(\d+)(,(\d*))?}""").matchAt(p, i) else null
                    if (c != '{' || body != null) {
                        val unbounded = body == null || (body.groupValues[2].isNotEmpty() && body.groupValues[3].isEmpty())
                        val upper = if (unbounded) Int.MAX_VALUE else body!!.groupValues[3].ifEmpty { body.groupValues[1] }.toIntOrNull() ?: return false
                        if (upper > 1 && closed?.loops == true || upper > MAX_BRANCH_REPEAT && closed?.branches == true) return false
                        if (unbounded) stack.last().loops = true
                        if (body != null) i = body.range.last
                    }
                }
            }
            closed = justClosed
            i++
        }
        return stack.size == 1 && !inClass && runCatching { Regex(p) }.isSuccess
    }
}
