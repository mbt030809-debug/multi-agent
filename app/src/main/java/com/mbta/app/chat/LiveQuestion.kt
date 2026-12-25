package com.mbta.app.chat

import com.mbta.app.agent.withAskMarker
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.MessageRole
import org.json.JSONArray
import org.json.JSONObject

/**
 * 지금 답을 기다리는 질문(웹 화면의 질문, CLI 의 질문, 권한 확인). 대화의 맨 아래에 A2UI 카드로 보임.
 * 답은 대화에 새 글로 보내지 않고 물어본 곳에 돌려주므로, 답에 실린 A2UI 카드와 달리 화면이 [answer] 로 답을 꺼내 전함
 */
internal data class LiveQuestion(val source: Source, val questions: List<DetectedQuestion>, val key: String) {

    enum class Source { WEB, CLI, TEXT }

    /** [indices] 는 고른 선택지의 번호, [custom] 은 직접 쓴 글, [text] 는 대화에 남기거나 CLI 에 보낼 글 */
    data class Answer(val indices: List<Int>, val custom: String, val text: String)

    val isPermission: Boolean get() = questions.first().isPermission

    /** 이 질문의 A2UI v1.0 카드 */
    fun card(): String {
        val components = JSONArray()
        val root = JSONArray()
        fun add(id: String, type: String, inRoot: Boolean = true, fill: JSONObject.() -> Unit) {
            components.put(JSONObject().put("id", id).put("component", type).apply(fill))
            if (inRoot) root.put(id)
        }
        fun event(name: String, index: Int? = null) = JSONObject().put(
            "event", JSONObject().put("name", name).apply { if (index != null) put("context", JSONObject().put("index", index)) }
        )
        fun path(p: String) = JSONObject().put("@path", p)
        fun call(name: String, args: JSONObject) = JSONObject().put("@call", name).put("args", args)

        val buttons = JSONArray()
        questions.forEachIndexed { i, q ->
            add("title$i", "Text") { put("text", if (questions.size > 1) "${i + 1}. ${q.title}" else q.title) }
            if (q.note.isNotEmpty()) add("note$i", "Text") { put("text", q.note); put("variant", "caption") }
            if (q.isPermission) return@forEachIndexed
            if (q.options.isNotEmpty()) add("pick$i", "ChoicePicker") {
                put("variant", if (q.multiSelect) "multipleSelection" else "mutuallyExclusive")
                put("displayStyle", "checkbox")
                put("value", path("/pick$i"))
                put("options", JSONArray().apply { q.options.forEachIndexed { at, label -> put(JSONObject().put("label", label).put("value", "$at")) } })
            }
            add("custom$i", "TextField") {
                put("label", if (replacesChoice(q)) "직접 입력 (쓰면 고른 것 대신 보냄)" else "직접 입력")
                put("variant", "longText")
                put("value", path("/custom$i"))
            }
        }
        if (isPermission) {
            questions.first().options.forEachIndexed { at, label ->
                add("choice$at", "Button", inRoot = false) {
                    put("label", label)
                    put("variant", if (isApprove(label)) "primary" else "secondary")
                    put("action", event(PICK, at))
                }
                buttons.put("choice$at")
            }
        } else {
            add("send", "Button", inRoot = false) {
                put("label", "답변 보내기")
                put("action", event(SEND))
                val answered = JSONArray()
                questions.forEachIndexed { i, q ->
                    val ways = JSONArray().put(call("regex", JSONObject().put("value", path("/custom$i")).put("pattern", "\\S")))
                    if (q.options.isNotEmpty()) ways.put(call("required", JSONObject().put("value", path("/pick$i"))))
                    answered.put(call("or", JSONObject().put("values", ways)))
                }
                put("@checks", JSONArray().put(
                    JSONObject().put("condition", call("and", JSONObject().put("values", answered)))
                        .put("message", if (questions.size > 1) "질문에 모두 답하면 보낼 수 있습니다" else "고르거나 직접 입력하면 보낼 수 있습니다")
                ))
            }
            add("skip", "Button", inRoot = false) {
                put("label", "건너뛰기")
                put("variant", "secondary")
                put("action", event(SKIP))
            }
            buttons.put("send").put("skip")
        }
        add("buttons", "Row") { put("children", buttons) }
        components.put(JSONObject().put("id", "root").put("component", "Column").put("children", root))
        return JSONObject().put("version", "v1.0")
            .put("createSurface", JSONObject().put("surfaceId", "live_question").put("components", components)).toString()
    }

    /** 카드에서 고르고 쓴 답. 답하지 않은 질문이 있으면 null */
    fun answer(model: Map<String, Any?>): Answer? {
        val each = questions.mapIndexed { i, q ->
            val custom = model["custom$i"]?.toString().orEmpty().trim()
            val picked = (model["pick$i"] as? Iterable<*> ?: emptyList<Any?>()).mapNotNull { it?.toString()?.toIntOrNull() }.filter { it in q.options.indices }.sorted()
            val indices = if (replacesChoice(q) && custom.isNotEmpty()) emptyList() else picked
            if (indices.isEmpty() && custom.isEmpty()) return null
            val chosen = when (indices.size) {
                0 -> ""
                1 -> q.options[indices[0]]
                else -> "선택:\n" + indices.withIndex().joinToString("\n") { (n, at) -> "${n + 1}. ${q.options[at]}" }
            }
            Answer(indices, custom, "▪ ${q.title}\n→ " + listOf(chosen, custom).filter { it.isNotEmpty() }.joinToString("\n\n"))
        }
        // 질문과 함께 보냄: 답이 `/`·`!` 로 시작해도 CLI 의 명령이 되지 않음
        return Answer(each[0].indices, each[0].custom, each.joinToString("\n\n") { it.text })
    }

    /** 웹의 하나만 고르는 질문에는 선택지와 직접 쓴 글 가운데 하나만 보낼 수 있음 */
    private fun replacesChoice(q: DetectedQuestion) = source == Source.WEB && !q.multiSelect

    companion object {
        const val PICK = "ask_pick"
        const val SEND = "ask_send"
        const val SKIP = "ask_skip"
        private val deny = setOf("허용 안 함", "허용안함", "거부", "취소", "안 함", "차단", "deny", "reject", "decline", "don't allow", "do not allow", "cancel", "block")
        private val approve = setOf("실행", "확인", "계속", "계속 진행", "run", "confirm", "continue", "proceed")

        fun isDeny(choice: String): Boolean = choice.trim().lowercase() in deny

        fun isApprove(choice: String): Boolean {
            val c = choice.trim().lowercase()
            return c !in deny && (c in approve || listOf("허용", "승인", "allow", "approve").any { it in c })
        }

        /** [web]·[cli] 는 웹·CLI 가 기다리는 질문(JSON), [last] 는 대화의 마지막 글. 기다리는 질문이 없으면 null */
        fun of(web: String?, cli: String?, last: ChatMessage?): LiveQuestion? {
            if (web != null) return parseAskQuestions(withAskMarker("", web)).takeIf { it.isNotEmpty() }?.let { LiveQuestion(Source.WEB, it, "web $web") }
            if (cli != null) return parseAskQuestions(withAskMarker("", cli), minOptions = 0).takeIf { it.isNotEmpty() }?.let { LiveQuestion(Source.CLI, it, "cli $cli") }
            if (last == null || last.role != MessageRole.ASSISTANT || last.isError) return null
            // 답에 질문 카드가 실려 있으면 그 카드로 답함
            if (A2UiParser.hasA2UiBlock(last.content) || parseAskMarker(last.content) != null) return null
            return permissionPromptOf(last.content)?.let { LiveQuestion(Source.TEXT, listOf(it), "text ${last.id}") }
        }
    }
}
