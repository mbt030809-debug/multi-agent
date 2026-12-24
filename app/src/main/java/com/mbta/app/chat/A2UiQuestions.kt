package com.mbta.app.chat

/**
 * 한 카드에 버튼으로 답하는 질문이 여러 개인지 가려냄. 여러 개면 버튼은 고르기만 하고, 모두 고른 뒤 한 번에 보냄.
 * 질문이 하나인 카드(선택지마다 상자가 따로 있는 카드 포함)는 전처럼 누르면 바로 보냄.
 */
object A2UiQuestions {

    /** [options] 는 이 질문에 답하는 버튼의 id. 버튼이 하나뿐이면 고르지 않아도 됨 */
    data class Question(val title: A2UiValue?, val options: List<String>) {
        val required: Boolean get() = options.size >= 2
    }

    private val NUMBERED = Regex("^\\s*(?:Q|질문\\s*)?\\d+\\s*[.):번]", RegexOption.IGNORE_CASE)
    private val WALKED = setOf("Column", "Row", "Card", "List")
    private const val MAX_DEPTH = 20

    private class Section {
        val texts = mutableListOf<A2UiValue>()
        val options = mutableListOf<String>()
    }

    /** 질문이 두 개 이상이면 그 목록, 아니면 빈 목록 */
    fun of(surface: A2UiSurface): List<Question> {
        val sections = mutableListOf(Section())

        fun plain(value: A2UiValue?): String = A2UiParser.resolveString(value, surface.initialData).trim()

        fun next() {
            if (sections.last().options.isNotEmpty()) sections.add(Section())
        }

        fun walk(id: String, depth: Int) {
            val comp = surface.components[id]?.takeIf { depth <= MAX_DEPTH } ?: return
            when {
                sends(comp) -> if (id !in sections.last().options) sections.last().options.add(id)
                comp.type == "Divider" -> next()
                comp.type == "Text" -> if (!comp.variant.equals("caption", ignoreCase = true) && plain(comp.text).isNotEmpty()) {
                    next()
                    comp.text?.let { sections.last().texts.add(it) }
                }
                comp.type in WALKED -> {
                    // 설명과 버튼 하나를 묶은 상자는 질문이 아니라 선택지 하나. 번호가 붙은 글이 있으면 따로 된 질문으로 봄
                    val inside = under(surface, id, depth)
                    val single = inside.filter { sends(it) }.takeIf { depth > 0 && it.size == 1 }
                    if (single != null && inside.none { it.type == "Text" && NUMBERED.containsMatchIn(plain(it.text)) }) {
                        walk(single[0].id, depth + 1)
                    } else {
                        below(comp).forEach { walk(it, depth + 1) }
                    }
                }
            }
        }
        walk(surface.rootId, 0)

        val found = sections.filter { it.options.isNotEmpty() }
        if (found.count { it.options.size >= 2 } < 2) return emptyList()
        // 탭·창 안에 숨은 보내기 버튼이 있으면 모두 골랐는지 알 수 없으므로 전처럼 바로 보냄
        val counted = found.flatMap { it.options }
        val labels = surface.components.values.filter { it.type == "Button" }.mapNotNull { it.child }.toSet()
        if (surface.components.values.any { sends(it) && it.id !in counted && it.id !in labels }) return emptyList()
        return found.map { s ->
            val title = s.texts.firstOrNull { NUMBERED.containsMatchIn(plain(it)) }
                ?: s.texts.firstOrNull { plain(it).endsWith("?") } ?: s.texts.firstOrNull()
            Question(title, s.options.toList())
        }
    }

    /** 고른 뒤의 상태. 같은 버튼을 다시 누르면 고른 것을 취소함 */
    fun pick(questions: List<Question>, picked: Map<Int, String>, buttonId: String): Map<Int, String> {
        val index = questions.indexOfFirst { buttonId in it.options }
        return when {
            index < 0 -> picked
            picked[index] == buttonId -> picked - index
            else -> picked + (index to buttonId)
        }
    }

    fun ready(questions: List<Question>, picked: Map<Int, String>): Boolean =
        questions.withIndex().all { (i, q) -> !q.required || picked[i] in q.options }

    /** 고른 답을 모두 담은 글 하나 */
    fun message(surface: A2UiSurface, questions: List<Question>, picked: Map<Int, String>, model: Map<String, Any?>): String {
        val lines = questions.mapIndexedNotNull { i, q ->
            val action = surface.components[picked[i]]?.action ?: return@mapIndexedNotNull null
            val title = A2UiParser.resolveString(q.title, model).trim()
            val answer = A2UiParser.formatActionAnswer(action, model)
            if (title.isEmpty()) "- $answer" else "- $title → $answer"
        }
        val loose = A2UiParser.looseInputs(model)
        return (listOf("[A2UI 액션: 질문 ${lines.size}개에 답함]") + lines + listOfNotNull(loose?.let { "- 입력값 → $it" })).joinToString("\n")
    }

    private fun sends(comp: A2UiComponent): Boolean =
        comp.type == "Button" && comp.action != null && comp.action.name != A2UiParser.OPEN_URL

    private fun below(comp: A2UiComponent): List<String> = listOfNotNull(comp.child) + comp.children

    private fun under(surface: A2UiSurface, id: String, depth: Int): List<A2UiComponent> {
        val comp = surface.components[id]?.takeIf { depth <= MAX_DEPTH } ?: return emptyList()
        if (comp.type !in WALKED) return listOf(comp)
        return below(comp).flatMap { under(surface, it, depth + 1) }
    }
}
