package com.mbta.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mbta.app.agent.withAskMarker
import com.mbta.app.chat.parseAskMarker
import com.mbta.app.chat.combineAskAnswers
import com.mbta.app.chat.composeAskAnswer
import com.mbta.app.chat.toggleChoice

/**
 * 폴더 하위 세션의 질문(웹 질문 카드, CLI·API 의 `<<ASK>>` 질문)을 폴더 메인창에서 답하는 창. 답은 메인 AI 를 거치지 않고 그 세션으로 감.
 * 질문이 여러 개(CLI·API)면 차례로 묻고 마지막에 한 번에 보냄. 웹 카드는 질문 제목을 대조해(answerWebQuestion) 두 번 답해지지 않음.
 * [onAnswer] 인자: 마지막 질문 제목, 고른 선택지 번호, 직접 입력, 보낼 글(모은 답 포함), 결과 콜백
 */
@Composable
internal fun WorkerQuestionDialog(
    workerTitle: String,
    cardJson: String,
    onAnswer: (title: String, indices: List<Int>, custom: String, body: String, done: (Boolean) -> Unit) -> Unit,
    onLater: () -> Unit
) {
    var step by remember(cardJson) { mutableStateOf(0) }
    val parts = remember(cardJson) { mutableStateListOf<Pair<String, String>>() }
    val q = remember(cardJson, step) { parseAskMarker(withAskMarker("", cardJson), step) } ?: return
    var selected by remember(cardJson, step) { mutableStateOf(setOf<Int>()) }
    var custom by remember(cardJson, step) { mutableStateOf("") }
    var failed by remember(cardJson) { mutableStateOf(false) }
    var sending by remember(cardJson) { mutableStateOf(false) }
    val last = step >= q.total - 1
    AlertDialog(
        onDismissRequest = onLater,
        title = { Text("서브 세션 질문 · $workerTitle", fontSize = 15.sp) },
        text = {
            Column(modifier = Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                Text(q.title, fontSize = 13.sp, modifier = Modifier.padding(bottom = 6.dp))
                q.options.forEachIndexed { i, opt ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { selected = toggleChoice(selected, i, q.multiSelect) },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = i in selected, onCheckedChange = { selected = toggleChoice(selected, i, q.multiSelect) })
                        Text(opt, fontSize = 13.sp)
                    }
                }
                OutlinedTextField(value = custom, onValueChange = { custom = it }, label = { Text("직접 입력") }, modifier = Modifier.fillMaxWidth())
                if (failed) Text("답하지 못함 · 그 세션 화면에서 답해 주세요", fontSize = 12.sp, color = androidx.compose.material3.MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(
                enabled = !sending && (selected.isNotEmpty() || custom.isNotBlank()),
                onClick = {
                    val one = composeAskAnswer(q.options, selected, custom)
                    if (!last) {
                        parts.add(q.title to one)
                        step += 1
                    } else {
                        sending = true
                        val all = parts + (q.title to one)
                        onAnswer(q.title, selected.sorted(), custom.trim(), combineAskAnswers(all)) { ok -> sending = false; failed = !ok }
                    }
                }
            ) { Text(if (last) "답변 전송" else "다음") }
        },
        dismissButton = { TextButton(onClick = onLater) { Text("나중에") } }
    )
}
