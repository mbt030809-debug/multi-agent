package com.mbta.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mbta.app.network.GitBridgeClient
import kotlinx.coroutines.launch

/** 저장된 작업 지식(RAG) 검색 + 연결관계 Mermaid 다이어그램 + 백그라운드 심화 정리 */
@Composable
internal fun KnowledgeDialog(
    refineModel: String,
    apiKey: String = "",
    endpointUrl: String = "",
    kind: String = "",
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<GitBridgeClient.KnowledgeItem>>(emptyList()) }
    var mermaid by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        mermaid = GitBridgeClient.fetchKnowledgeGraph()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("작업 지식 · 연결관계", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("지식 검색 (예: 배터리, 핸드오프)", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = {
                        scope.launch {
                            results = GitBridgeClient.searchKnowledge(query)
                            status = if (results.isEmpty()) "검색 결과 없음" else "${results.size}건 찾음"
                        }
                    }) { Text("검색", fontSize = 12.sp) }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = {
                        scope.launch {
                            val ok = GitBridgeClient.refineKnowledge(refineModel, apiKey, endpointUrl, kind)
                            status = if (ok) "백그라운드 정리 시작됨 (${refineModel.ifBlank { "기본" }})" else "브릿지 연결 실패"
                        }
                    }) { Text("AI 심화 정리", fontSize = 11.sp) }
                    OutlinedButton(onClick = {
                        scope.launch { mermaid = GitBridgeClient.fetchKnowledgeGraph() }
                    }) { Text("그래프 새로고침", fontSize = 11.sp) }
                }

                status?.let { Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary) }

                results.forEach { item ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(item.title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            if (item.tags.isNotBlank()) Text("태그: ${item.tags}", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.primary)
                            Text(item.summary, fontSize = 11.sp)
                            if (item.files.isNotBlank()) Text("파일: ${item.files}", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                if (mermaid.isNotBlank()) {
                    Text("연결관계 다이어그램", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    MermaidBlock(source = mermaid)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("닫기") } }
    )
}
