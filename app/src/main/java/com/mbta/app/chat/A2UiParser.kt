package com.mbta.app.chat

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** A2UI 바인딩 값: 고정 리터럴, 데이터 모델 경로(`@path` / `path`), 함수(`@call` / `call`) */
sealed class A2UiValue {
    data class Literal(val value: Any?) : A2UiValue()
    data class Path(val path: String) : A2UiValue()
    /** [base]·[index] 는 템플릿 목록 안에서 그 항목의 경로와 순번. 계산은 [A2UiFunctions] */
    data class Call(val name: String, val args: Map<String, A2UiValue>, val base: String? = null, val index: Int? = null) : A2UiValue()
    /** 함수에 넘기는 목록 (안에 경로나 함수가 들 수 있음) */
    data class Many(val items: List<A2UiValue>) : A2UiValue()
}

/** 입력 검사 하나 (`@checks`). 어긋나면 [message] 를 보이고, 버튼이면 누를 수 없음 */
data class A2UiCheck(val condition: A2UiValue, val message: A2UiValue? = null)

data class A2UiAction(
    val name: String,
    val context: Map<String, A2UiValue> = emptyMap(),
    /** 함께 보낼, 사람이 읽는 글 */
    val userMessage: A2UiValue? = null
)

data class A2UiTab(
    val title: A2UiValue,
    val child: String
)

data class A2UiOption(
    val label: A2UiValue,
    val value: String
)

data class A2UiChartPoint(
    val label: String,
    val value: Float
)

data class A2UiChart(
    val title: String = "",
    val chartType: String = "bar",
    val points: List<A2UiChartPoint> = emptyList()
)

/** 데이터 목록(path)의 항목마다 componentId 모양을 반복 */
data class A2UiTemplate(val componentId: String, val path: String)

data class A2UiComponent(
    val id: String,
    val type: String,
    val child: String? = null,
    val children: List<String> = emptyList(),
    val text: A2UiValue? = null,
    val label: A2UiValue? = null,
    val value: A2UiValue? = null,
    val variant: String = "",
    val justify: String = "",
    val align: String = "",
    val iconName: A2UiValue? = null,
    val min: Float = 0f,
    val max: Float = 100f,
    val tabs: List<A2UiTab> = emptyList(),
    val options: List<A2UiOption> = emptyList(),
    val action: A2UiAction? = null,
    val axis: String = "horizontal",
    val url: A2UiValue? = null,
    val fit: String = "contain",
    val description: A2UiValue? = null,
    val entryPointChild: String? = null,
    val contentChild: String? = null,
    val chart: A2UiChart? = null,
    val template: A2UiTemplate? = null,
    val checks: List<A2UiCheck> = emptyList(),
    val weight: Float = 0f,
    val placeholder: A2UiValue? = null,
    /** Slider 를 나누는 칸 수. 0 이면 나누지 않음 */
    val steps: Int = 0,
    val posterUrl: A2UiValue? = null,
    val displayStyle: String = "",
    val filterable: Boolean = false,
    val direction: String = "",
    val enableDate: Boolean = false,
    val enableTime: Boolean = false,
    val minDate: A2UiValue? = null,
    val maxDate: A2UiValue? = null,
    val iconPath: A2UiValue? = null,
    val spokenLabel: A2UiValue? = null
)

data class A2UiSurface(
    val surfaceId: String,
    val rootId: String,
    val components: Map<String, A2UiComponent>,
    val initialData: Map<String, Any?>
)

/**
 * A2UI (v1.0 / v0.9) 선언형 JSON·JSONL 메시지 파서 및 데이터 모델 경로 유틸.
 * 순수 Kotlin + org.json 만 사용해 JVM 단위 테스트가 가능하다.
 */
object A2UiParser {

    const val OPEN_URL = "openUrl"
    private const val MAX_TEMPLATE_ITEMS = 50
    private const val MAX_TEMPLATE_NODES = 1000
    private const val AUTO_INPUT = "_input"
    private val INPUT_TYPES = setOf("TextField", "DateTimeInput", "CheckBox", "Slider", "ChoicePicker", "MultipleChoice")

    private val codeFencePattern = Regex("```([a-zA-Z0-9_+-]*)[ \\t]*\\r?\\n([\\s\\S]*?)```")

    /**
     * 코드 블록을 A2UI 로 그릴지. 언어가 a2ui 이거나, 웹 AI 처럼 언어 표시가 빠지거나 json 으로 바뀌어도
     * 내용이 A2UI 메시지(version + createSurface/updateComponents)면 그림
     */
    fun isA2UiBlock(lang: String, body: String): Boolean {
        if (lang.equals("a2ui", ignoreCase = true)) return true
        if (!(lang.isBlank() || lang.equals("code", ignoreCase = true) || lang.equals("json", ignoreCase = true))) return false
        val t = body.trim()
        return t.startsWith("{") && t.contains("\"version\"") &&
            (t.contains("\"createSurface\"") || t.contains("\"updateComponents\"")) && parse(t) != null
    }

    /** 본문 안에 유효한 A2UI 코드 블록이 하나 이상 있는지 검사 */
    fun hasA2UiBlock(text: String): Boolean {
        if (text.isBlank() || !text.contains("```")) return false
        return codeFencePattern.findAll(text).any { m ->
            val lang = m.groupValues[1].ifBlank { "code" }
            val body = m.groupValues[2].trimEnd()
            isA2UiBlock(lang, body)
        }
    }

    /** 본문의 A2UI 코드 블록들을 순서대로 파싱 */
    fun surfacesIn(text: String): List<A2UiSurface> {
        if (!text.contains("```")) return emptyList()
        return codeFencePattern.findAll(text).mapNotNull { m ->
            val body = m.groupValues[2].trimEnd()
            if (isA2UiBlock(m.groupValues[1].ifBlank { "code" }, body)) parse(body) else null
        }.toList()
    }

    /**
     * 구형 <<ASK>>{json}<</ASK>> 마커를 네이티브 A2UI v1.0 JSON 카드로 변환한다.
     * 웹뷰 전용 질문 카드(web=true)나 유효하지 않은 마커면 null 을 반환한다.
     */
    fun askMarkerToA2UiJson(rawContent: String): String? {
        val body = com.mbta.app.agent.lastAskMarkerJson(rawContent) ?: return null
        return runCatching {
            val obj = JSONObject(body)
            if (obj.optBoolean("web", false)) return@runCatching null
            val qsArr = obj.optJSONArray("questions")
            val qObjs = if (qsArr != null && qsArr.length() > 0) {
                (0 until qsArr.length()).mapNotNull { qsArr.optJSONObject(it) }
            } else {
                listOf(obj)
            }
            if (qObjs.isEmpty()) return@runCatching null

            val components = JSONArray()
            val rootChildren = JSONArray()
            val singleSimple = qObjs.size == 1 && !qObjs[0].optBoolean("multiSelect", false)

            qObjs.forEachIndexed { qIdx, qObj ->
                val question = qObj.optString("question").ifBlank { qObj.optString("header") }.trim()
                val arr = qObj.optJSONArray("options") ?: return@runCatching null
                val opts = (0 until arr.length()).mapNotNull { i ->
                    val o = arr.opt(i)
                    val label = if (o is JSONObject) {
                        val l = o.optString("label")
                        val d = o.optString("description")
                        if (d.isNotBlank()) "$l — $d" else l
                    } else o?.toString().orEmpty()
                    label.trim().takeIf { it.isNotEmpty() }
                }
                if (question.isBlank() || opts.size < 2) return@runCatching null

                val qTextId = "q_${qIdx}_title"
                rootChildren.put(qTextId)
                components.put(JSONObject().apply {
                    put("id", qTextId)
                    put("component", "Text")
                    put("text", question)
                    put("variant", "h4")
                })

                if (singleSimple) {
                    opts.forEachIndexed { oIdx, opt ->
                        val lblId = "opt_${qIdx}_${oIdx}_lbl"
                        val btnId = "opt_${qIdx}_${oIdx}_btn"
                        rootChildren.put(btnId)
                        components.put(JSONObject().apply {
                            put("id", lblId)
                            put("component", "Text")
                            put("text", opt)
                        })
                        components.put(JSONObject().apply {
                            put("id", btnId)
                            put("component", "Button")
                            put("child", lblId)
                            put("variant", if (oIdx == 0) "primary" else "secondary")
                            put("action", JSONObject().apply {
                                put("event", JSONObject().apply {
                                    put("name", "ask_select")
                                    put("context", JSONObject().apply {
                                        put("value", opt)
                                    })
                                })
                            })
                        })
                    }
                } else {
                    val multi = qObj.optBoolean("multiSelect", true)
                    val pickerId = "picker_$qIdx"
                    rootChildren.put(pickerId)
                    val optArr = JSONArray()
                    opts.forEach { opt ->
                        optArr.put(JSONObject().apply {
                            put("label", opt)
                            put("value", opt)
                        })
                    }
                    components.put(JSONObject().apply {
                        put("id", pickerId)
                        put("component", "ChoicePicker")
                        put("variant", if (multi) "multipleSelection" else "mutuallyExclusive")
                        put("value", JSONObject().apply { put("path", "/q$qIdx") })
                        put("options", optArr)
                    })
                }
            }

            // 기타 직접 입력 + 전송 버튼
            rootChildren.put("custom_input")
            components.put(JSONObject().apply {
                put("id", "custom_input")
                put("component", "TextField")
                put("label", "직접 입력 (선택)")
                put("value", JSONObject().apply { put("path", "/custom") })
            })
            val submitLblId = "submit_lbl"
            val submitBtnId = "submit_btn"
            rootChildren.put(submitBtnId)
            components.put(JSONObject().apply {
                put("id", submitLblId)
                put("component", "Text")
                put("text", if (singleSimple) "직접 입력 보내기" else "답변 보내기")
            })
            val submitContext = JSONObject().apply {
                if (!singleSimple) {
                    qObjs.indices.forEach { qIdx ->
                        put("q$qIdx", JSONObject().apply { put("path", "/q$qIdx") })
                    }
                }
                put("custom", JSONObject().apply { put("path", "/custom") })
            }
            components.put(JSONObject().apply {
                put("id", submitBtnId)
                put("component", "Button")
                put("child", submitLblId)
                put("variant", if (singleSimple) "secondary" else "primary")
                put("action", JSONObject().apply {
                    put("event", JSONObject().apply {
                        put("name", "ask_submit")
                        put("context", submitContext)
                    })
                })
            })

            components.put(JSONObject().apply {
                put("id", "card_col")
                put("component", "Column")
                put("children", rootChildren)
            })
            components.put(JSONObject().apply {
                put("id", "root")
                put("component", "Card")
                put("child", "card_col")
            })

            JSONObject().apply {
                put("messages", JSONArray().apply {
                    put(JSONObject().apply {
                        put("version", "1.0")
                        put("createSurface", JSONObject().apply { put("surfaceId", "ask") })
                    })
                    put(JSONObject().apply {
                        put("version", "1.0")
                        put("updateComponents", JSONObject().apply {
                            put("surfaceId", "ask")
                            put("components", components)
                        })
                    })
                })
            }.toString()
        }.getOrNull()
    }

    fun parse(raw: String): A2UiSurface? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val messages = extractMessages(trimmed)
        if (messages.isEmpty()) return null

        var surfaceId = "default"
        var rootId: String? = null
        val components = linkedMapOf<String, A2UiComponent>()
        val dataModel = linkedMapOf<String, Any?>()

        for (msg in messages) {
            msg.optJSONObject("createSurface")?.let { cs ->
                cs.optString("surfaceId").takeIf { it.isNotBlank() }?.let { surfaceId = it }
                cs.optString("root").takeIf { it.isNotBlank() }?.let { rootId = it }
                (jsonToAny(cs.optJSONObject("dataModel")) as? Map<*, *>)?.forEach { (k, v) -> if (k is String) dataModel[k] = v }
            }
            msg.optJSONObject("beginRendering")?.let { br ->
                br.optString("surfaceId").takeIf { it.isNotBlank() }?.let { surfaceId = it }
                br.optString("root").takeIf { it.isNotBlank() }?.let { rootId = it }
            }
            val compContainer = msg.optJSONObject("updateComponents")
                ?: msg.optJSONObject("surfaceUpdate")
                ?: msg.takeIf { it.has("components") }
                // v1.0 은 createSurface 안에 구성 요소를 바로 넣을 수도 있음
                ?: msg.optJSONObject("createSurface")?.takeIf { it.has("components") }
            if (compContainer != null) {
                compContainer.optString("surfaceId").takeIf { it.isNotBlank() }?.let { surfaceId = it }
                compContainer.optString("root").takeIf { it.isNotBlank() }?.let { rootId = it }
                val arr = compContainer.optJSONArray("components")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        parseComponent(obj)?.let { c -> components[c.id] = c }
                    }
                }
            }
            val dataContainer = msg.optJSONObject("updateDataModel")
                ?: msg.optJSONObject("dataModelUpdate")
            if (dataContainer != null) {
                val path = dataContainer.optString("path", "")
                val value = dataContainer.opt("value")
                if (path.isBlank() || path == "/") {
                    if (value is JSONObject) {
                        val map = jsonToAny(value) as? Map<*, *>
                        map?.forEach { (k, v) -> if (k is String) dataModel[k] = v }
                    }
                } else {
                    // v1.0: null 은 그 값을 지움
                    if (jsonToAny(value) == null) removePath(dataModel, path) else setPath(dataModel, path, jsonToAny(value))
                }
            }
        }

        if (components.isEmpty()) return null
        expandTemplates(components, dataModel)
        // 데이터 경로가 없는 입력칸은 글자가 써지지 않으므로 칸마다 자리를 만들어 줌
        for ((id, c) in components.toMap()) {
            if (c.type !in INPUT_TYPES || c.value is A2UiValue.Path) continue
            val path = "/$AUTO_INPUT/$id"
            resolveValue(c.value, dataModel)?.let { setPath(dataModel, path, it) }
            components[id] = c.copy(value = A2UiValue.Path(path))
        }
        val resolvedRoot = rootId?.takeIf { it in components }
            ?: "root".takeIf { it in components }
            ?: components.keys.first()
        return A2UiSurface(
            surfaceId = surfaceId,
            rootId = resolvedRoot,
            components = components,
            initialData = dataModel
        )
    }

    private fun extractMessages(trimmed: String): List<JSONObject> {
        val candidates = listOf(trimmed, repairJsonClosures(trimmed)).distinct()
        for (candidate in candidates) {
            val msgs = extractMessagesStrict(candidate)
            if (msgs.isNotEmpty()) return msgs
        }
        return emptyList()
    }

    private fun extractMessagesStrict(trimmed: String): List<JSONObject> {
        // 1. JSON 배열: [ {...}, {...} ]
        if (trimmed.startsWith("[")) {
            val arr = runCatching { JSONArray(trimmed) }.getOrNull() ?: return emptyList()
            return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        }
        // 2. JSONL (여러 줄, 각 줄이 JSON 객체 1개 — org.json.JSONObject 가 첫 줄만 읽고 나머지를 무시하는 문제 방지)
        val nonBlankLines = trimmed.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (nonBlankLines.size > 1 && nonBlankLines.all { it.startsWith("{") && it.endsWith("}") }) {
            val parsedLines = nonBlankLines.mapNotNull { line -> runCatching { JSONObject(line) }.getOrNull() }
            if (parsedLines.size == nonBlankLines.size) return parsedLines
        }
        // 3. 여러 줄로 쓴 객체가 이어 붙은 경우까지 차례로 읽음
        val objects = runCatching {
            val tokens = JSONTokener(trimmed)
            buildList {
                while (true) {
                    var next = tokens.nextClean()
                    while (next == ',') next = tokens.nextClean()
                    if (next == 0.toChar()) break
                    tokens.back()
                    add(tokens.nextValue() as JSONObject)
                }
            }
        }.getOrDefault(emptyList())
        if (objects.size > 1) return objects
        // 4. 단일 JSON 객체 또는 { "messages": [...] }
        val singleObj = objects.singleOrNull()
        if (singleObj != null) {
            val inner = singleObj.optJSONArray("messages")
            return if (inner != null) {
                (0 until inner.length()).mapNotNull { inner.optJSONObject(it) }
            } else {
                listOf(singleObj)
            }
        }
        return emptyList()
    }

    /** AI 응답 끝에서 닫는 괄호(`}`/`]`)가 몇 개 누락되거나 trailing comma 가 남은 JSON을 보정 */
    internal fun repairJsonClosures(raw: String): String {
        val cleaned = raw.replace(Regex(",\\s*([}\\]])"), "$1")
        val stack = ArrayDeque<Char>()
        var inString = false
        var escaped = false
        for (ch in cleaned) {
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{', '[' -> stack.addLast(ch)
                '}' -> if (stack.lastOrNull() == '{') stack.removeLast()
                ']' -> if (stack.lastOrNull() == '[') stack.removeLast()
            }
        }
        if (stack.isEmpty()) return cleaned
        val sb = StringBuilder(cleaned)
        while (stack.isNotEmpty()) {
            sb.append(if (stack.removeLast() == '{') '}' else ']')
        }
        return sb.toString()
    }

    private fun parseComponent(obj: JSONObject): A2UiComponent? {
        val id = obj.optString("id").trim()
        if (id.isEmpty()) return null
        // v1.0: "component": "Text", props at top level
        // v0.8/0.9 legacy: "component": { "Text": { ... } }
        val rawComp = obj.opt("component")
        val type: String
        val props: JSONObject
        when (rawComp) {
            is String -> {
                type = rawComp
                props = obj
            }
            is JSONObject -> {
                val firstKey = rawComp.keys().asSequence().firstOrNull() ?: return null
                type = firstKey
                props = rawComp.optJSONObject(firstKey) ?: obj
            }
            else -> return null
        }

        val children = buildList {
            val rawChildren = props.opt("children")
            when (rawChildren) {
                is JSONArray -> {
                    for (i in 0 until rawChildren.length()) {
                        rawChildren.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
                    }
                }
                is JSONObject -> {
                    val explicit = rawChildren.optJSONArray("explicitList")
                    if (explicit != null) {
                        for (i in 0 until explicit.length()) {
                            explicit.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
                        }
                    }
                }
            }
        }

        val tabs = buildList {
            val arr = props.optJSONArray("tabs") ?: props.optJSONArray("tabItems")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val t = arr.optJSONObject(i) ?: continue
                    val title = parseValue(t.opt("title")) ?: A2UiValue.Literal("탭 ${i + 1}")
                    val ch = t.optString("child").trim()
                    if (ch.isNotEmpty()) add(A2UiTab(title, ch))
                }
            }
        }

        val options = buildList {
            val arr = props.optJSONArray("options")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.opt(i)
                    when (item) {
                        is JSONObject -> {
                            val lbl = parseValue(item.opt("label")) ?: A2UiValue.Literal(item.optString("value"))
                            val v = item.optString("value").ifBlank { item.optString("label") }
                            if (v.isNotBlank()) add(A2UiOption(lbl, v))
                        }
                        is String -> if (item.isNotBlank()) add(A2UiOption(A2UiValue.Literal(item), item))
                    }
                }
            }
        }

        return A2UiComponent(
            id = id,
            type = type,
            child = props.optString("child").takeIf { it.isNotBlank() },
            children = children,
            text = parseValue(props.opt("text")),
            label = parseValue(props.opt("label")),
            value = parseValue(props.opt("value") ?: props.opt("selections")),
            variant = props.optString("variant").ifBlank { props.optString("usageHint") },
            justify = props.optString("justify").ifBlank { props.optString("distribution") },
            align = props.optString("align").ifBlank { props.optString("alignment") },
            iconName = parseValue(props.opt("name")).takeIf { (props.opt("name") as? JSONObject)?.has("svgPath") != true },
            min = props.optDouble("min", 0.0).toFloat(),
            max = props.optDouble("max", 100.0).toFloat(),
            tabs = tabs,
            options = options,
            action = parseAction(props.optJSONObject("action")),
            axis = props.optString("axis", "horizontal"),
            url = parseValue(props.opt("url") ?: props.opt("src")),
            fit = props.optString("fit", "contain"),
            description = parseValue(props.opt("description") ?: props.opt("alt") ?: props.opt("title")),
            entryPointChild = props.optString("entryPointChild").ifBlank { props.optString("trigger") }.takeIf { it.isNotBlank() },
            contentChild = props.optString("contentChild").ifBlank { props.optString("content") }.takeIf { it.isNotBlank() },
            chart = parseChart(props),
            template = parseTemplate(props.opt("children")),
            checks = parseChecks(props.optJSONArray("@checks") ?: props.optJSONArray("checks")),
            weight = props.optDouble("weight", 0.0).toFloat().coerceAtLeast(0f),
            placeholder = parseValue(props.opt("placeholder")),
            steps = props.optInt("steps", 0).coerceIn(0, 1000),
            posterUrl = parseValue(props.opt("posterUrl")),
            displayStyle = props.optString("displayStyle"),
            filterable = props.optBoolean("filterable", false),
            direction = props.optString("direction"),
            enableDate = props.optBoolean("enableDate", false),
            enableTime = props.optBoolean("enableTime", false),
            minDate = parseValue(props.opt("min").takeIf { type == "DateTimeInput" }),
            maxDate = parseValue(props.opt("max").takeIf { type == "DateTimeInput" }),
            iconPath = parseValue((props.opt("name") as? JSONObject)?.opt("svgPath")),
            spokenLabel = parseValue((props.optJSONObject("@accessibility") ?: props.optJSONObject("accessibility"))?.opt("label"))
        )
    }

    private fun parseChecks(arr: JSONArray?): List<A2UiCheck> = (0 until (arr?.length() ?: 0)).mapNotNull { i ->
        val rule = arr?.optJSONObject(i) ?: return@mapNotNull null
        // v0.9 는 조건을 감싸지 않고 함수를 바로 적기도 함
        val condition = parseValue(rule.opt("condition") ?: rule.takeIf { it.has("call") }) ?: return@mapNotNull null
        A2UiCheck(condition, parseValue(rule.opt("message")))
    }

    private fun parseTemplate(raw: Any?): A2UiTemplate? {
        val obj = raw as? JSONObject ?: return null
        val spec = obj.optJSONObject("template") ?: obj
        val id = spec.optString("componentId")
        val path = spec.optString("path").ifBlank { spec.optString("dataBinding") }
        return if (id.isBlank() || path.isBlank()) null else A2UiTemplate(id, path)
    }

    /** 템플릿 목록을 항목 수만큼 복제해 보통의 children 으로 바꿈. 복제본의 상대 경로는 그 항목을 가리킴 */
    private fun expandTemplates(components: MutableMap<String, A2UiComponent>, data: Map<String, Any?>) {
        val source = components.toMap()
        val templated = mutableSetOf<String>()
        var made = 0

        fun rebase(value: A2UiValue?, base: String, index: Int): A2UiValue? = when (value) {
            is A2UiValue.Path -> A2UiValue.Path(absolutePath(base, value.path))
            is A2UiValue.Call -> value.copy(base = base, index = index)
            else -> value
        }

        /** [id] 를 복제하거나(base 가 있을 때) 그대로 두고 안의 템플릿을 펼쳐, 쓸 id 를 돌려줌 */
        fun build(id: String, base: String?, index: Int, suffix: String, depth: Int): String {
            val c = source[id] ?: return id
            if (depth > 12 || made > MAX_TEMPLATE_NODES) return id
            val newId = id + suffix
            fun child(childId: String) = build(childId, base, index, suffix, depth + 1)
            val template = c.template
            val children = if (template == null) {
                c.children.map { child(it) }
            } else {
                val listPath = absolutePath(base, template.path)
                val items = resolvePath(data, listPath)
                val keys: List<String> = when (items) {
                    is List<*> -> items.indices.map { it.toString() }
                    is Map<*, *> -> items.keys.map { it.toString() }
                    else -> emptyList()
                }
                templated.add(template.componentId)
                keys.take(MAX_TEMPLATE_ITEMS).mapIndexed { at, key ->
                    build(template.componentId, "${listPath.trimEnd('/')}/$key", at, "$suffix#$key", depth + 1)
                }
            }
            var next = c.copy(
                id = newId,
                children = children,
                template = null,
                child = c.child?.let { child(it) },
                tabs = c.tabs.map { it.copy(child = child(it.child)) },
                entryPointChild = c.entryPointChild?.let { child(it) },
                contentChild = c.contentChild?.let { child(it) }
            )
            if (base != null) {
                made++
                fun own(value: A2UiValue?) = rebase(value, base, index)
                next = next.copy(
                    text = own(next.text),
                    label = own(next.label),
                    value = own(next.value),
                    iconName = own(next.iconName),
                    url = own(next.url),
                    description = own(next.description),
                    tabs = next.tabs.map { it.copy(title = own(it.title)!!) },
                    options = next.options.map { it.copy(label = own(it.label)!!) },
                    action = next.action?.let { a -> a.copy(context = a.context.mapValues { own(it.value)!! }, userMessage = own(a.userMessage)) },
                    checks = next.checks.map { A2UiCheck(own(it.condition)!!, own(it.message)) },
                    placeholder = own(next.placeholder),
                    posterUrl = own(next.posterUrl),
                    minDate = own(next.minDate),
                    maxDate = own(next.maxDate),
                    iconPath = own(next.iconPath),
                    spokenLabel = own(next.spokenLabel)
                )
            }
            components[newId] = next
            return newId
        }

        if (source.values.none { it.template != null }) return
        val inside = source.values.mapNotNull { it.template?.componentId }.toSet()
        val referenced = source.values.flatMap { c ->
            c.children + listOfNotNull(c.child, c.entryPointChild, c.contentChild) + c.tabs.map { it.child }
        }.toSet()
        source.keys.filter { it !in referenced && it !in inside }.forEach { build(it, null, 0, "", 0) }
        // 원본 모양은 복제본으로 대신했으므로 뺌 (입력칸 값이 겹쳐 보내지지 않게)
        fun drop(id: String) {
            val c = source[id] ?: return
            if (id in referenced && id !in inside) return
            components.remove(id)
            (c.children + listOfNotNull(c.child, c.entryPointChild, c.contentChild) + c.tabs.map { it.child }).forEach { drop(it) }
        }
        templated.forEach { drop(it) }
    }

    private fun parseChart(props: JSONObject): A2UiChart? {
        val spec = props.optJSONObject("spec") ?: props.optJSONObject("vegaLiteSpec")
        if (spec != null) {
            val markRaw = spec.opt("mark")
            val mark = when (markRaw) {
                is String -> markRaw.lowercase()
                is JSONObject -> markRaw.optString("type", "bar").lowercase()
                else -> "bar"
            }
            val chartType = when {
                mark.contains("line") || mark.contains("area") -> "line"
                mark.contains("arc") || mark.contains("pie") -> "pie"
                else -> "bar"
            }
            val titleRaw = spec.opt("title")
            val title = when (titleRaw) {
                is String -> titleRaw
                is JSONObject -> titleRaw.optString("text")
                else -> props.optString("title")
            }
            val enc = spec.optJSONObject("encoding")
            val xField = enc?.optJSONObject("x")?.optString("field").orEmpty()
                .ifBlank { enc?.optJSONObject("color")?.optString("field").orEmpty() }
            val yField = enc?.optJSONObject("y")?.optString("field").orEmpty()
                .ifBlank { enc?.optJSONObject("theta")?.optString("field").orEmpty() }
            val values = spec.optJSONObject("data")?.optJSONArray("values")
            if (values != null && values.length() > 0) {
                val points = (0 until values.length()).mapNotNull { i ->
                    val row = values.optJSONObject(i) ?: return@mapNotNull null
                    val lblKey = xField.ifBlank { row.keys().asSequence().firstOrNull { row.opt(it) is String } ?: "label" }
                    val valKey = yField.ifBlank { row.keys().asSequence().firstOrNull { row.opt(it) is Number } ?: "value" }
                    val lbl = row.optString(lblKey).ifBlank { "#${i + 1}" }
                    val v = row.optDouble(valKey, Double.NaN)
                    if (v.isNaN()) null else A2UiChartPoint(lbl, v.toFloat())
                }
                if (points.isNotEmpty()) return A2UiChart(title = title, chartType = chartType, points = points)
            }
        }
        val arr = props.optJSONArray("data") ?: return null
        val points = (0 until arr.length()).mapNotNull { i ->
            val row = arr.optJSONObject(i) ?: return@mapNotNull null
            val lbl = row.optString("label").ifBlank { row.optString("name").ifBlank { row.optString("x") } }
            val v = row.optDouble("value", row.optDouble("y", Double.NaN))
            if (lbl.isBlank() || v.isNaN()) null else A2UiChartPoint(lbl, v.toFloat())
        }
        if (points.isEmpty()) return null
        return A2UiChart(
            title = props.optString("title"),
            chartType = props.optString("chartType", "bar").lowercase(),
            points = points
        )
    }

    private fun parseValue(raw: Any?): A2UiValue? {
        if (raw == null || raw === JSONObject.NULL) return null
        if (raw is JSONObject) {
            val path = raw.optString("@path").ifBlank { raw.optString("path") }
            if (path.isNotBlank()) return A2UiValue.Path(path)
            // 앞에 @ 가 없는 v0.9 표기는 args 나 returnType 이 함께 있을 때만 함수로 봄 (보통 값의 "call" 과 구별)
            val call = raw.optString("@call").ifBlank { raw.optString("call").takeIf { raw.has("args") || raw.has("returnType") }.orEmpty() }
            if (call.isNotBlank()) return A2UiValue.Call(call, parseArgs(raw.optJSONObject("args")))
            if (raw.has("literalString")) return A2UiValue.Literal(raw.optString("literalString"))
            if (raw.has("literalNumber")) return A2UiValue.Literal(raw.optDouble("literalNumber"))
            if (raw.has("literalBoolean")) return A2UiValue.Literal(raw.optBoolean("literalBoolean"))
            return A2UiValue.Literal(jsonToAny(raw))
        }
        return A2UiValue.Literal(jsonToAny(raw))
    }

    private fun parseArgs(obj: JSONObject?): Map<String, A2UiValue> =
        obj?.keys()?.asSequence()?.mapNotNull { k -> parseArg(obj.opt(k))?.let { k to it } }?.toMap().orEmpty()

    private fun parseArg(raw: Any?): A2UiValue? =
        if (raw is JSONArray) A2UiValue.Many((0 until raw.length()).map { parseArg(raw.opt(it)) ?: A2UiValue.Literal(null) }) else parseValue(raw)

    /** 템플릿 목록 안의 상대 경로를 그 항목([base])의 경로로 바꿈 */
    internal fun absolutePath(base: String?, path: String): String = when {
        base == null || path.startsWith("/") -> path
        path == "." || path.isEmpty() -> base
        else -> "$base/$path"
    }

    private fun parseAction(obj: JSONObject?): A2UiAction? {
        if (obj == null) return null
        // v1.0 의 앱 안 동작: 링크 열기만 지원
        obj.optJSONObject("functionCall")?.let { call ->
            if (call.optString("@call").ifBlank { call.optString("call") } != OPEN_URL) return null
            val url = parseValue(call.optJSONObject("args")?.opt("url")) ?: return null
            return A2UiAction(OPEN_URL, mapOf("url" to url))
        }
        val target = obj.optJSONObject("event") ?: obj
        val name = target.optString("name").trim()
        if (name.isEmpty()) return null
        val ctxMap = linkedMapOf<String, A2UiValue>()
        val ctxObj = target.optJSONObject("context")
        if (ctxObj != null) {
            ctxObj.keys().forEach { k ->
                parseValue(ctxObj.opt(k))?.let { ctxMap[k] = it }
            }
        } else {
            val ctxArr = target.optJSONArray("context")
            if (ctxArr != null) {
                for (i in 0 until ctxArr.length()) {
                    val entry = ctxArr.optJSONObject(i) ?: continue
                    val k = entry.optString("key").trim()
                    val v = parseValue(entry.opt("value"))
                    if (k.isNotEmpty() && v != null) ctxMap[k] = v
                }
            }
        }
        return A2UiAction(name = name, context = ctxMap, userMessage = parseValue(target.opt("userMessage")))
    }

    private fun jsonToAny(raw: Any?): Any? = when (raw) {
        null, JSONObject.NULL -> null
        is JSONObject -> {
            val m = linkedMapOf<String, Any?>()
            raw.keys().forEach { k -> m[k] = jsonToAny(raw.opt(k)) }
            m
        }
        is JSONArray -> (0 until raw.length()).map { jsonToAny(raw.opt(it)) }
        else -> raw
    }

    fun resolveValue(value: A2UiValue?, model: Map<String, Any?>): Any? = when (value) {
        null -> null
        is A2UiValue.Literal -> value.value
        is A2UiValue.Path -> resolvePath(model, value.path)
        is A2UiValue.Call -> A2UiFunctions.evaluate(value, model)
        is A2UiValue.Many -> value.items.map { resolveValue(it, model) }
    }

    fun resolveString(value: A2UiValue?, model: Map<String, Any?>): String =
        resolveValue(value, model)?.toString().orEmpty()

    fun resolveBoolean(value: A2UiValue?, model: Map<String, Any?>): Boolean = A2UiFunctions.truth(resolveValue(value, model))

    fun resolveFloat(value: A2UiValue?, model: Map<String, Any?>, default: Float = 0f): Float = when (val v = resolveValue(value, model)) {
        is Number -> v.toFloat()
        is String -> v.toFloatOrNull() ?: default
        else -> default
    }

    fun resolvePath(model: Map<String, Any?>, path: String): Any? {
        val parts = path.trim().trimStart('/').split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return model
        var cur: Any? = model
        for (p in parts) {
            cur = when (cur) {
                is Map<*, *> -> cur[p]
                is List<*> -> p.toIntOrNull()?.let { cur.getOrNull(it) }
                else -> return null
            }
        }
        return cur
    }

    /**
     * 중첩 맵은 복사본에 값을 다 쓴 뒤 최상위에 한 번만 넣는다.
     * Compose 상태 맵은 내용이 같은(==) 새 값을 버리므로, 복사본을 먼저 넣고 나중에 고치면 두 번째 입력부터 사라진다.
     */
    fun setPath(model: MutableMap<String, Any?>, path: String, newValue: Any?) {
        val parts = path.trim().trimStart('/').split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return
        model[parts[0]] = withPath(model[parts[0]], parts.drop(1), newValue)
    }

    private fun withPath(node: Any?, parts: List<String>, newValue: Any?): Any? {
        if (parts.isEmpty()) return newValue
        val index = parts[0].toIntOrNull()
        if (node is List<*> && index != null && index in node.indices) {
            return node.toMutableList().also { it[index] = withPath(it[index], parts.drop(1), newValue) }
        }
        val copy = LinkedHashMap<String, Any?>()
        (node as? Map<*, *>)?.forEach { (k, v) -> if (k is String) copy[k] = v }
        copy[parts[0]] = withPath(copy[parts[0]], parts.drop(1), newValue)
        return copy
    }

    /** 그 경로의 값을 지움. 목록의 항목은 자리를 지키도록 null 로 둠 */
    internal fun removePath(model: MutableMap<String, Any?>, path: String) {
        val parts = path.trim().trimStart('/').split('/').filter { it.isNotEmpty() }
        val parent = resolvePath(model, parts.dropLast(1).joinToString("/"))
        when {
            parts.size == 1 -> model.remove(parts[0])
            parent is Map<*, *> -> if (parts.last() in parent) setPath(model, parts.dropLast(1).joinToString("/"), parent - parts.last())
            parent is List<*> -> if (parts.last().toIntOrNull() in parent.indices) setPath(model, path, null)
        }
    }

    /** 질문 선택지 버튼(ask_select)은 하나를 누른 뒤부터 누른 것만 강조한다. 그 밖에는 원래 variant. */
    fun buttonVariant(action: A2UiAction?, variant: String, picked: Any?): String = when {
        picked == null || action?.name != "ask_select" -> variant.lowercase()
        action == picked -> "primary"
        else -> "secondary"
    }

    /** 사용자가 버튼을 눌렀을 때 AI에게 보낼 표준 액션 메시지 생성 */
    fun formatActionMessage(action: A2UiAction, model: Map<String, Any?>): String {
        if (action.name == "ask_select") {
            val selected = resolveString(action.context["value"], model).trim()
            if (selected.isNotEmpty()) return selected
        }
        if (action.name == "ask_submit") {
            val parts = mutableListOf<String>()
            action.context.entries.sortedBy { it.key }.forEach { (k, v) ->
                if (k == "custom") return@forEach
                when (val resolved = resolveValue(v, model)) {
                    is List<*> -> {
                        val joined = resolved.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }.joinToString(", ")
                        if (joined.isNotEmpty()) parts.add(joined)
                    }
                    is String -> if (resolved.isNotBlank()) parts.add(resolved.trim())
                }
            }
            val custom = resolveString(action.context["custom"], model).trim()
            if (custom.isNotEmpty()) parts.add(custom)
            return parts.joinToString("\n")
        }
        val jsonObj = contextJson(action, model)
        // 데이터 경로 없이 만든 입력칸의 값도 함께 보냄
        (model[AUTO_INPUT] as? Map<*, *>)?.forEach { (k, v) -> if (k is String && !jsonObj.has(k)) jsonObj.put(k, anyToJson(v)) }
        val said = resolveString(action.userMessage, model).trim()
        return (if (jsonObj.length() == 0) "[A2UI 액션: ${action.name}]" else "[A2UI 액션: ${action.name}] $jsonObj") +
            if (said.isEmpty()) "" else "\n$said"
    }

    /** 질문 여러 개를 한 번에 보낼 때 쓰는 답 하나. 표준 메시지의 괄호 없이 이름과 값만 씀 */
    fun formatActionAnswer(action: A2UiAction, model: Map<String, Any?>): String {
        if (action.name == "ask_select" || action.name == "ask_submit") {
            return formatActionMessage(action, model).ifBlank { action.name }
        }
        val json = contextJson(action, model)
        return if (json.length() == 0) action.name else "${action.name} $json"
    }

    /** 데이터 경로 없이 만든 입력칸의 값. 없으면 null */
    fun looseInputs(model: Map<String, Any?>): String? =
        (model[AUTO_INPUT] as? Map<*, *>)?.takeIf { it.isNotEmpty() }?.let { anyToJson(it).toString() }

    private fun contextJson(action: A2UiAction, model: Map<String, Any?>): JSONObject =
        JSONObject().apply { action.context.forEach { (k, v) -> put(k, anyToJson(resolveValue(v, model))) } }

    private fun anyToJson(v: Any?): Any = when (v) {
        null -> JSONObject.NULL
        is Map<*, *> -> JSONObject().apply { v.forEach { (k, item) -> if (k is String) put(k, anyToJson(item)) } }
        is Iterable<*> -> JSONArray().apply { v.forEach { put(anyToJson(it)) } }
        else -> v
    }
}
