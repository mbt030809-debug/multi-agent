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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mbta.app.agent.withAskMarker
import com.mbta.app.chat.parseAskMarker
import com.mbta.app.chat.toggleChoice

/**
 * 폴더 하위 세션의 웹 질문 카드를 폴더 메인창에서 답하는 창. 답은 그 세션의 웹 대화로 가며,
 * 카드가 이미 닫혔거나 다른 질문이면 눌리지 않아(answerWebQuestion 이 질문 제목을 대조) 두 번 답해지지 않음.
 */
@Composable
internal fun WorkerQuestionDialog(
    workerTitle: String,
    cardJson: String,
    onAnswer: (title: String, indices: List<Int>, text: String, done: (Boolean) -> Unit) -> Unit,
    onLater: () -> Unit
) {
    val q = remember(cardJson) { parseAskMarker(withAskMarker("", cardJson)) } ?: return
    var selected by remember(cardJson) { mutableStateOf(setOf<Int>()) }
    var custom by remember(cardJson) { mutableStateOf("") }
    var failed by remember(cardJson) { mutableStateOf(false) }
    var sending by remember(cardJson) { mutableStateOf(false) }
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
                    sending = true
                    onAnswer(q.title, selected.sorted(), custom.trim()) { ok -> sending = false; failed = !ok }
                }
            ) { Text("답변 전송") }
        },
        dismissButton = { TextButton(onClick = onLater) { Text("나중에") } }
    )
}
