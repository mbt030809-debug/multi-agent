package com.mbta.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

/** wiki-connect: 작업 노트 검색·태그 모아보기·노트 상세(링크·백링크·이력)·연결관계 다이어그램·심화 정리·마크다운 내보내기 */
@OptIn(ExperimentalMaterial3Api::class)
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
    var tags by remember { mutableStateOf(GitBridgeClient.WikiTags(emptyList(), emptyList())) }
    var graph by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<GitBridgeClient.WikiNote?>(null) }
    fun search(q: String) {
        query = q
        scope.launch {
            results = GitBridgeClient.searchKnowledge(q, limit = 20)
            status = if (results.isEmpty()) "검색 결과 없음" else "${results.size}건"
        }
    }
    fun open(id: String) {
        scope.launch { note = GitBridgeClient.fetchWikiNote(id) ?: note.also { status = "노트를 열 수 없습니다" } }
    }
    LaunchedEffect(Unit) {
        graph = GitBridgeClient.fetchWikiGraph()
        tags = GitBridgeClient.fetchWikiTags()
        results = GitBridgeClient.searchKnowledge("", limit = 20)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("wiki-connect", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val current = note
                if (current != null) {
                    WikiNoteView(current, onOpen = ::open, onTag = { note = null; search("#$it") }, onBack = { note = null })
                    return@Column
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("검색 (예: 배터리, #태그)", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = { search(query) }) { Text("검색", fontSize = 12.sp) }
                }
                if (tags.tags.isNotEmpty() || tags.projects.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                        tags.projects.forEach { (p, n) ->
                            AssistChip(onClick = { query = ""; scope.launch { results = GitBridgeClient.searchKnowledge("", limit = 20, project = p); status = "📁 $p ${results.size}건" } }, label = { Text("📁 $p $n", fontSize = 11.sp) })
                        }
                        tags.tags.forEach { (t, n) ->
                            AssistChip(onClick = { search("#$t") }, label = { Text("#$t $n", fontSize = 11.sp) })
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    OutlinedButton(onClick = {
                        scope.launch {
                            val ok = GitBridgeClient.refineKnowledge(refineModel, apiKey, endpointUrl, kind)
                            status = if (ok) "백그라운드 정리 시작됨 (${refineModel.ifBlank { "기본" }})" else "브릿지 연결 실패"
                        }
                    }) { Text("AI 심화 정리", fontSize = 11.sp) }
                    OutlinedButton(onClick = {
                        scope.launch {
                            graph = GitBridgeClient.fetchWikiGraph()
                            tags = GitBridgeClient.fetchWikiTags()
                        }
                    }) { Text("새로고침", fontSize = 11.sp) }
                    OutlinedButton(onClick = {
                        scope.launch { status = GitBridgeClient.exportWiki()?.let { "마크다운 $it" } ?: "내보내기 실패 (브릿지 v14 이상 필요)" }
                    }) { Text("마크다운 내보내기", fontSize = 11.sp) }
                }
                if (tags.noteCount > 0) {
                    val kinds = mapOf("file" to "파일", "tag" to "태그", "commit" to "커밋", "term" to "핵심어")
                    Text(
                        "노트 ${tags.noteCount} · 색인 " + tags.index.filter { it.first in kinds }.joinToString(" ") { "${kinds[it.first]} ${it.second}" },
                        fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                status?.let { Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary) }
                results.forEach { item ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth().clickable { open(item.sessionId) }
                    ) {
                        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(item.title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            if (item.tags.isNotBlank()) Text("태그: ${item.tags}", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.primary)
                            Text(item.summary, fontSize = 11.sp, maxLines = 3)
                            if (item.files.isNotBlank()) Text("파일: ${item.files}", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                    }
                }
                if (graph.isNotBlank()) {
                    Text("전체 연결관계 (끌어서 이동·두 손가락 확대, 점을 누르면 이웃 강조, 한 번 더 누르면 열기)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    WikiGraphView(graph, onOpen = ::open)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("닫기") } }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WikiNoteView(
    note: GitBridgeClient.WikiNote,
    onOpen: (String) -> Unit,
    onTag: (String) -> Unit,
    onBack: () -> Unit
) {
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.KOREA) }
    val scope = rememberCoroutineScope()
    TextButton(onClick = onBack) { Text("← 목록", fontSize = 12.sp) }
    Text(note.title, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    Text(
        listOf(note.project.ifBlank { "_기타" }, fmt.format(Date(note.updatedAt)), note.commit).filter { it.isNotBlank() }.joinToString(" · "),
        fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    val tagList = note.tags.split(',', '\n').map { it.trim().trimStart('#').trim() }.filter { it.isNotEmpty() }
    if (tagList.isNotEmpty()) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            tagList.forEach { AssistChip(onClick = { onTag(it) }, label = { Text("#$it", fontSize = 11.sp) }) }
        }
    }
    Text(note.summary, fontSize = 12.sp)
    if (note.files.isNotBlank()) Text("파일: ${note.files}", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    WikiRefList("링크", note.links, onOpen)
    WikiRefList("백링크", note.backlinks, onOpen)
    Text("관련 노트 ${note.related.size}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    if (note.related.isEmpty()) Text("없음 (같은 파일·커밋·태그·핵심어가 겹치는 노트가 없습니다)", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    note.related.forEach { r ->
        Column(modifier = Modifier.fillMaxWidth().clickable { onOpen(r.id) }) {
            Text("[[${r.title}]] · ${r.score}점", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.primary)
            Text(r.reasons.joinToString(" · "), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
        }
    }
    var localGraph by remember(note.id) { mutableStateOf("") }
    OutlinedButton(onClick = { scope.launch { localGraph = if (localGraph.isBlank()) GitBridgeClient.fetchWikiGraph(30, note.id) else "" } }) {
        Text(if (localGraph.isBlank()) "이웃 그래프 보기" else "이웃 그래프 닫기", fontSize = 11.sp)
    }
    if (localGraph.isNotBlank()) WikiGraphView(localGraph, onOpen = onOpen, height = 240.dp)
    if (note.revisions.size > 1) {
        Text("이력 ${note.revisions.size}건", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        note.revisions.drop(1).forEach { (ts, sm) ->
            Text("${fmt.format(Date(ts))}  ${sm.replace('\n', ' ').take(90)}", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun WikiRefList(label: String, refs: List<GitBridgeClient.WikiRef>, onOpen: (String) -> Unit) {
    Text("$label ${refs.size}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    if (refs.isEmpty()) Text("없음", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    refs.forEach { r ->
        Text(
            "[[${r.title}]] · ${r.rel}" + if (r.exists) "" else " · 아직 없는 노트",
            fontSize = 11.5.sp,
            color = if (r.exists) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = if (r.exists) Modifier.clickable { onOpen(r.id) } else Modifier
        )
    }
}
