package com.mbta.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mbta.app.network.GitBridgeClient
import com.mbta.app.network.WikiHit
import com.mbta.app.network.WikiLine
import com.mbta.app.network.WikiPage
import com.mbta.app.network.WikiPageInfo
import kotlinx.coroutines.delay

/** 브리지 위키 읽기 전용 화면: 검색, 페이지 목록, 페이지(끝난 사실은 취소선), 연결·역링크로 이동 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WikiDialog(onDismiss: () -> Unit) {
    var error by remember { mutableStateOf<String?>(null) }
    var pages by remember { mutableStateOf<List<WikiPageInfo>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<WikiHit>>(emptyList()) }
    var page by remember { mutableStateOf<WikiPage?>(null) }
    // 지나온 페이지 (뒤로 가기용)
    val trail = remember { mutableStateListOf<String>() }
    var openName by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        val ver = GitBridgeClient.fetchBridgeVersion()
        error = when {
            ver == null -> "브리지가 꺼져 있습니다. Termux 에서 브리지를 켜 주세요."
            ver < GitBridgeClient.WIKI_BRIDGE_VERSION -> "위키 화면은 브리지 v${GitBridgeClient.WIKI_BRIDGE_VERSION} 이상이 필요합니다 (지금 v$ver). Termux 에서 브리지를 새로 받아 다시 켜 주세요."
            else -> null
        }
        if (error == null) pages = GitBridgeClient.wikiPages() ?: emptyList<WikiPageInfo>().also { error = "페이지 목록을 읽지 못했습니다" }
    }
    LaunchedEffect(query) {
        if (query.isBlank()) { hits = emptyList(); return@LaunchedEffect }
        delay(300)
        hits = GitBridgeClient.wikiSearch(query).orEmpty()
    }
    LaunchedEffect(openName) {
        val name = openName ?: run { page = null; return@LaunchedEffect }
        page = GitBridgeClient.wikiPage(name)
        if (page == null) error = "'$name' 페이지가 없습니다"
    }

    fun open(name: String) {
        openName?.let { trail.add(it) }
        error = null
        openName = name
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(openName ?: "위키", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                error?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error) }
                val current = page
                if (openName != null && current != null) {
                    PageView(current, onOpen = ::open)
                } else if (openName == null) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text("검색", fontSize = 13.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                        if (query.isNotBlank()) {
                            if (hits.isEmpty()) item { Text("일치하는 사실이 없습니다", fontSize = 12.sp) }
                            items(hits) { h ->
                                Column(Modifier.fillMaxWidth().clickable { open(h.page) }.padding(vertical = 6.dp)) {
                                    Text(h.page, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                    Text(
                                        h.line.replace("~~", ""), fontSize = 12.sp,
                                        color = if (h.ended) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                                        textDecoration = if (h.ended) TextDecoration.LineThrough else null
                                    )
                                }
                                HorizontalDivider()
                            }
                        } else {
                            if (pages.isEmpty() && error == null) item { Text("위키가 비어 있습니다", fontSize = 12.sp) }
                            items(pages) { p ->
                                Row(
                                    Modifier.fillMaxWidth().clickable { open(p.name) }.padding(vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(p.name, fontSize = 13.sp)
                                    Text(
                                        if (p.current == 0 && p.ended == 0) "문서"
                                        else "사실 ${p.current}" + if (p.ended > 0) " · 끝남 ${p.ended}" else "",
                                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                HorizontalDivider()
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("닫기") } },
        dismissButton = if (openName != null) {
            {
                TextButton(onClick = {
                    error = null
                    openName = trail.removeLastOrNull()
                }) { Text("뒤로") }
            }
        } else null
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PageView(page: WikiPage, onOpen: (String) -> Unit) {
    LazyColumn(modifier = Modifier.heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(page.lines) { line -> WikiLineRow(line) }
        if (page.links.isNotEmpty()) item { LinkRow("연결", page.links, onOpen) }
        if (page.backlinks.isNotEmpty()) item { LinkRow("역링크", page.backlinks, onOpen) }
    }
}

@Composable
private fun WikiLineRow(line: WikiLine) {
    if (line.id.isBlank()) {
        Text(line.text, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val ended = line.end.isNotBlank()
    Column {
        Text(
            "${line.id} ${line.text}", fontSize = 13.sp,
            color = if (ended) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            textDecoration = if (ended) TextDecoration.LineThrough else null
        )
        Text(
            "출처: ${line.source} · ${line.start}~${line.end}" + if (line.by.isNotBlank()) " · 대체 ${line.by}" else "",
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LinkRow(label: String, names: List<String>, onOpen: (String) -> Unit) {
    Column {
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            names.forEach { n -> AssistChip(onClick = { onOpen(n) }, label = { Text(n, fontSize = 12.sp) }) }
        }
    }
}
