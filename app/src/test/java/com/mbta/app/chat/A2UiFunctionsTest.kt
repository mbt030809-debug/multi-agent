package com.mbta.app.chat

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale
import java.util.TimeZone

/** A2UI v1.0 기본 목록의 함수·검사·새 속성. 예시는 공식 규격 문서에서 가져옴 */
class A2UiFunctionsTest {

    private val locale = Locale.getDefault()
    private val zone = TimeZone.getDefault()

    @Before
    fun fixed() {
        Locale.setDefault(Locale.KOREA)
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"))
    }

    @After
    fun restore() {
        Locale.setDefault(locale)
        TimeZone.setDefault(zone)
    }

    private fun surface(components: String, data: String = "{}") = A2UiParser.parse(
        """{"version":"1.0","createSurface":{"surfaceId":"s","dataModel":$data,"components":$components}}"""
    )!!

    private fun text(value: String, data: String = "{}"): String {
        val s = surface("""[{"id":"root","component":"Text","text":$value}]""", data)
        return A2UiParser.resolveString(s.components["root"]!!.text, s.initialData)
    }

    /** 시험 글에서는 `$` 대신 `~` 를 씀 */
    private fun format(template: String, data: String = "{}") =
        text("""{"@call":"formatString","args":{"value":${JSONObject.quote(template.replace('~', '$'))}}}""", data).replace('$', '~')

    @Test
    fun formatStringFillsPathsFunctionsAndLiterals() {
        val data = """{"user":{"firstName":"민지"},"n":1234.5,"on":true,"none":null,"list":[1,2],"date":"2026-12-25T10:20:00"}"""
        assertEquals("안녕, 민지! 참 true, 빈칸[]", format("안녕, ~{/user/firstName}! 참 ~{/on}, 빈칸[~{/none}~{/nope}]", data))
        assertEquals("~{그대로} 1,234.50", format("\\~{그대로} ~{formatNumber(value: ~{/n}, decimals: 2)}", data))
        assertEquals("2026/12/25 10:20", format("~{formatDate(value:~{/date}, format:'yyyy/MM/dd HH:mm')}", data))
        assertEquals("[1,2]", format("~{/list}", data))
        assertEquals("쉼표, 괄호) }", format("~{formatString(value: '쉼표, 괄호) }')}"))
        // 계산하지 못한 부분만 비고 나머지는 보임. 닫히지 않은 것은 글자 그대로
        assertEquals("앞  뒤 ~{열림", format("앞 ~{upper(value:'a')} 뒤 ~{열림"))
    }

    @Test
    fun numberCurrencyDateAndPlural() {
        assertEquals("1234.6", text("""{"@call":"formatNumber","args":{"value":1234.56,"decimals":1,"grouping":false}}"""))
        val won = text("""{"@call":"formatCurrency","args":{"value":12000,"currency":"KRW"}}""")
        assertTrue(won, won.endsWith("12,000"))
        assertEquals("12월 25일", text("""{"@call":"formatDate","args":{"value":"2026-12-24T18:00:00Z","format":"M월 d일"}}"""))
        assertEquals("", text("""{"@call":"formatDate","args":{"value":"내일","format":"M"}}"""))
        fun plural(n: Int) = text("""{"@call":"pluralize","args":{"value":$n,"zero":"","one":"하나","other":"여럿"}}""")
        assertEquals(listOf("", "하나", "여럿", "여럿"), listOf(0, 1, 2, 5).map(::plural))
        // v0.9 표기
        assertEquals("7", text("""{"call":"formatNumber","args":{"value":7},"returnType":"string"}"""))
    }

    @Test
    fun templateItemsUseTheirOwnValuesAndIndex() {
        val s = surface(
            """[{"id":"root","component":"List","children":{"path":"/people","componentId":"row"}},
                {"id":"row","component":"Text","text":{"@call":"formatString","args":{"value":"#~{@index(offset: 1)} ~{name} / ~{/company}"}}}]""".replace('~', '$'),
            """{"company":"가나","people":[{"name":"철수"},{"name":"영희"}]}"""
        )
        val shown = s.components["root"]!!.children.map { A2UiParser.resolveString(s.components[it]!!.text, s.initialData) }
        assertEquals(listOf("#1 철수 / 가나", "#2 영희 / 가나"), shown)
        assertEquals("[]", format("[~{@index()}]"))
    }

    @Test
    fun officialButtonCheckFollowsTheDataModel() {
        val s = surface(
            """[{"id":"root","component":"Button","child":"l","action":{"event":{"name":"submit_form"}},"@checks":[{"condition":{"@call":"and","args":{"values":[
                {"@call":"required","args":{"value":{"@path":"/f/terms"}}},
                {"@call":"or","args":{"values":[{"@call":"required","args":{"value":{"@path":"/f/email"}}},{"@call":"required","args":{"value":{"@path":"/f/phone"}}}]}}
                ]}},"message":"약관과 연락처가 필요합니다"}]},{"id":"l","component":"Text","text":"보내기"}]"""
        )
        val checks = s.components["root"]!!.checks
        val model = s.initialData.toMutableMap()
        assertEquals("약관과 연락처가 필요합니다", A2UiFunctions.failure(checks, model))
        A2UiParser.setPath(model, "/f/terms", true)
        assertNotNull(A2UiFunctions.failure(checks, model))
        A2UiParser.setPath(model, "/f/phone", "010")
        assertNull(A2UiFunctions.failure(checks, model))
    }

    private fun failure(condition: String, data: String = "{}", message: String = "틀림"): String? {
        val s = surface("""[{"id":"root","component":"TextField","value":{"@path":"/v"},"@checks":[{"condition":$condition,"message":"$message"}]}]""", data)
        return A2UiFunctions.failure(s.components["root"]!!.checks, s.initialData)
    }

    private fun check(name: String, value: String, extra: String = "") =
        failure("""{"@call":"$name","args":{"value":{"@path":"/v"}$extra}}""", """{"v":$value}""") == null

    @Test
    fun validationFunctions() {
        assertEquals(listOf(true, true, false, false, false), listOf("\"a\"", "0", "\"\"", "[]", "null").map { check("required", it) })
        assertEquals(listOf(true, false, false), listOf("\"a@b.co\"", "\"a@b\"", "\"a b@c.d\"").map { check("email", it) })
        assertEquals(listOf(true, false, true), listOf("\"12\"", "\"1\"", "[1,2]").map { check("length", it, ",\"min\":2,\"max\":3") })
        assertEquals(listOf(true, true, false, false), listOf("5", "\"5\"", "11", "\"x\"").map { check("numeric", it, ",\"min\":1,\"max\":10") })
        assertEquals(listOf(true, false), listOf("\"010-1234\"", "\"010\"").map { check("regex", it, ",\"pattern\":\"^\\\\d{3}-\\\\d{4}$\"") })
    }

    @Test
    fun checkMessagesAndUncomputableChecks() {
        assertEquals("카드가 만료됨", failure("""{"@path":"/r"}""", """{"r":{"valid":false,"message":"카드가 만료됨"}}"""))
        assertEquals("틀림", failure("""{"@path":"/none"}"""))
        assertNull(failure("""{"@path":"/r"}""", """{"r":true}"""))
        // 모르는 함수나 위험한 정규식 때문에 버튼이 영영 막히지 않음
        assertNull(failure("""{"@call":"validateCreditCard","args":{}}"""))
        assertTrue(check("regex", "\"bbb\"", ",\"pattern\":\"(a+)+$\""))
    }

    @Test
    fun regexSafetyFollowsOfficialExamples() {
        val ok = listOf("^[a-z]+@[a-z]+\\.com$", "^(?=.*\\d).{8,}$", "\\w+\\s+\\w+", "^(?:foo|bar|baz){1,5}$", "[(|*]+")
        val bad = listOf(
            "(a+)+$", "(a{1,})+", "(a|ab)*c", "(a|ab){13}", "(?=a(?=b", "(\\w)\\1", "(?<n>a)", "(?<=a)b", "\\p{L}", "a".repeat(257)
        )
        assertEquals(emptyList<String>(), ok.filterNot(A2UiFunctions::isSafePattern))
        assertEquals(emptyList<String>(), bad.filter(A2UiFunctions::isSafePattern))
    }

    @Test
    fun linksOpenOnlyWebMailAndPhone() {
        val ok = listOf("https://a2ui.org/x?y=1", "http://10.0.0.1:80/", "mailto:a@b.co", "tel:010")
        val bad = listOf(
            "", "javascript:alert(1)", "file:///sdcard/a", "content://x", "intent://x#Intent;end", "https:host", "//host/a",
            "https://good@evil.example", "https://a b", "https://a\\b", "https:///x", "/a"
        )
        assertEquals(emptyList<String>(), ok.filterNot(A2UiFunctions::isOpenable))
        assertEquals(emptyList<String>(), bad.filter(A2UiFunctions::isOpenable))
    }

    @Test
    fun newPropertiesAreRead() {
        val s = surface(
            """[{"id":"root","component":"Column","children":["a","b","c","d","e","f"]},
                {"id":"a","component":"TextField","label":"이름","placeholder":"홍길동","value":{"@path":"/a"},"@accessibility":{"label":"이름 칸"}},
                {"id":"b","component":"Slider","max":10,"steps":5,"value":{"@path":"/b"},"weight":2},
                {"id":"c","component":"DateTimeInput","enableDate":true,"min":"2026-12-01","value":{"@path":"/c"}},
                {"id":"d","component":"ChoicePicker","displayStyle":"checkbox","filterable":true,"options":[{"label":"가","value":"1"}],"value":{"@path":"/d"}},
                {"id":"e","component":"Video","url":"https://a/v.mp4","posterUrl":"https://a/p.png"},
                {"id":"f","component":"Icon","name":{"svgPath":"M0 0L24 24"}}]"""
        ).components
        assertEquals(A2UiValue.Literal("홍길동"), s["a"]!!.placeholder)
        assertEquals(A2UiValue.Literal("이름 칸"), s["a"]!!.spokenLabel)
        assertEquals(5 to 2f, s["b"]!!.steps to s["b"]!!.weight)
        assertTrue(s["c"]!!.enableDate && !s["c"]!!.enableTime)
        assertEquals(A2UiValue.Literal("2026-12-01"), s["c"]!!.minDate)
        assertTrue(s["d"]!!.filterable && s["d"]!!.displayStyle == "checkbox")
        assertEquals(A2UiValue.Literal("https://a/p.png"), s["e"]!!.posterUrl)
        assertEquals(null to A2UiValue.Literal("M0 0L24 24"), s["f"]!!.iconName to s["f"]!!.iconPath)
    }

    @Test
    fun actionsReadCallDirectiveAndUserMessage() {
        val s = surface(
            """[{"id":"root","component":"Row","children":["a","b"]},
                {"id":"a","component":"Button","action":{"functionCall":{"@call":"openUrl","args":{"url":{"@path":"/url"}}}}},
                {"id":"b","component":"Button","action":{"event":{"name":"order","userMessage":{"@call":"formatString","args":{"value":"~{/n}번 주문"}},"context":{"id":{"@path":"/n"}}}}}]""".replace('~', '$'),
            """{"url":"https://a2ui.org","n":3}"""
        )
        val link = s.components["a"]!!.action!!
        assertEquals(A2UiParser.OPEN_URL to "https://a2ui.org", link.name to A2UiParser.resolveString(link.context["url"], s.initialData))
        assertEquals("[A2UI 액션: order] {\"id\":3}\n3번 주문", A2UiParser.formatActionMessage(s.components["b"]!!.action!!, s.initialData))
    }

    @Test
    fun nullInUpdateDataModelDeletesTheKey() {
        val s = A2UiParser.parse(
            """[{"version":"1.0","createSurface":{"surfaceId":"s","dataModel":{"a":{"x":1,"y":2},"b":3,"l":[1,2]},"components":[{"id":"root","component":"Text","text":"t"}]}},
                {"version":"1.0","updateDataModel":{"surfaceId":"s","path":"/a/x","value":null}},
                {"version":"1.0","updateDataModel":{"surfaceId":"s","path":"/b","value":null}},
                {"version":"1.0","updateDataModel":{"surfaceId":"s","path":"/l/0","value":null}}]"""
        )!!
        assertEquals(mapOf("a" to mapOf("y" to 2), "l" to listOf(null, 2)), s.initialData)
    }

    @Test
    fun datesAreReadWrittenAndLimited() {
        assertEquals("2026-12-25 09:05", A2UiDates.shown("2026-12-25T00:05:00Z"))
        assertEquals("모름", A2UiDates.shown("모름"))
        assertEquals("2026-12-25T09:05", A2UiDates.iso(A2UiDates.dateOf("2026-12-25"), A2UiDates.timeOf("09:05:30")))
        assertEquals("2026-12-10", A2UiDates.clamp("2026-12-01", "2026-12-10", "2026-12-20"))
        assertEquals("2026-12-20", A2UiDates.clamp("2026-12-20", "2026-12-10", "2026-12-20"))
        assertEquals("18:00", A2UiDates.clamp("19:30", "09:00", "18:00"))
        assertEquals("2026-12-20T23:59", A2UiDates.clamp("2026-12-21T01:00", "", "2026-12-20"))
    }
}
