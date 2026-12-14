package com.mbta.app.ui

import com.mbta.app.model.ExternalSessionItem
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mbta.app.model.AiConnection
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.MessageRole
import com.mbta.app.model.bridgeKind
import com.mbta.app.model.labelIn
import com.mbta.app.agent.WebDiagnostics
import com.mbta.app.model.WebQueries
import com.mbta.app.model.usesHiddenWebBridge
import com.mbta.app.network.GitBridgeClient

/** 기존 세션 대화 내역 미리보기 (CLI·웹 공통) */
@Composable
private fun ExistingSessionPreview(
    conn: AiConnection,
    item: com.mbta.app.model.ExternalSessionItem,
    webQueries: WebQueries
) {
    var loading by remember(conn.id, item.id) { mutableStateOf(true) }
    var messages by remember(conn.id, item.id) { mutableStateOf<List<ChatMessage>>(emptyList()) }

    LaunchedEffect(conn.id, item.id) {
        loading = true
        messages = emptyList()
        if (conn.usesHiddenWebBridge() && item.url.isNotBlank()) {
            webQueries.fetchWebSessionMessages(conn.id, conn.kind, item.url, conn.name) { fetched ->
                messages = fetched
                loading = false
            }
        } else {
            val bridgeKind = conn.bridgeKind()
            messages = GitBridgeClient.fetchSessionMessages(bridgeKind, item.id, conn.name)
            loading = false
        }
    }

    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val previewBg = if (isDark) androidx.compose.ui.graphics.Color(0xFF0F1218) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f)
    val trackColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.18f)
    val thumbColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.72f)
    val previewScroll = rememberScrollState()
    val blockParentScroll = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                Offset(0f, available.y)

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
                Velocity(0f, available.y)
        }
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = previewBg,
        border = BorderStroke(1.2.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
        shadowElevation = 4.dp,
        tonalElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .nestedScroll(blockParentScroll)
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            when {
                loading -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(vertical = 6.dp)
                    ) {
                        androidx.compose.material3.CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp
                        )
                        Text("대화 내역 불러오는 중...", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                messages.isEmpty() -> {
                    Text(
                        "표시할 대화 내역이 없습니다",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 6.dp)
                    )
                }
                else -> {
                    Text(
                        "💬 대화 내역 (${messages.size}개) · 아래 '생성' 버튼으로 불러오기",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(bottom = 5.dp)
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(bottom = 6.dp),
                        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
                    )
                    androidx.compose.foundation.layout.Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 200.dp)
                            .drawWithContent {
                                drawContent()
                                val max = previewScroll.maxValue
                                if (max > 0 && size.height > 0f) {
                                    val barWidth = 4.dp.toPx()
                                    val barX = size.width - barWidth - 1.dp.toPx()
                                    val radius = CornerRadius(barWidth / 2f, barWidth / 2f)
                                    drawRoundRect(
                                        color = trackColor,
                                        topLeft = Offset(barX, 0f),
                                        size = Size(barWidth, size.height),
                                        cornerRadius = radius
                                    )
                                    val totalHeight = size.height + max.toFloat()
                                    val thumbHeight = (size.height / totalHeight * size.height)
                                        .coerceIn(22.dp.toPx(), size.height)
                                    val thumbY = (previewScroll.value.toFloat() / max.toFloat()) *
                                        (size.height - thumbHeight)
                                    drawRoundRect(
                                        color = thumbColor,
                                        topLeft = Offset(barX, thumbY),
                                        size = Size(barWidth, thumbHeight),
                                        cornerRadius = radius
                                    )
                                }
                            }
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(previewScroll)
                                .padding(end = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            messages.forEach { msg ->
                                val isUser = msg.role == MessageRole.USER
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (isUser) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f)
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)) {
                                        Text(
                                            text = if (isUser) "나" else (msg.agentName.ifBlank { "AI" }),
                                            fontSize = 9.5f.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (isUser) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = msg.content.trim(),
                                            fontSize = 11.sp,
                                            maxLines = 4,
                                            overflow = TextOverflow.Ellipsis,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** AI 하나의 기존 세션 목록. 상태는 AI·새로고침마다 새로 만들어 이전 AI 의 늦은 결과가 섞이지 않음 */
@Composable
internal fun ExistingSessionList(
    conn: AiConnection,
    webQueries: WebQueries,
    webDiagnostics: WebDiagnostics,
    selectedItemId: String?,
    onSelect: (AiConnection, com.mbta.app.model.ExternalSessionItem?) -> Unit
) {
    var reloadNonce by remember(conn.id) { mutableIntStateOf(0) }
    var loading by remember(conn.id, reloadNonce) { mutableStateOf(true) }
    var items by remember(conn.id, reloadNonce) { mutableStateOf<List<com.mbta.app.model.ExternalSessionItem>>(emptyList()) }

    var stale by remember(conn.id, reloadNonce) { mutableStateOf(false) }

    LaunchedEffect(conn.id, reloadNonce) {
        if (conn.usesHiddenWebBridge()) {
            val read = webQueries.refreshAndFetchSessions(conn.id, conn.kind, conn.endpointUrl) { items = it }
            stale = read.isEmpty() && items.isNotEmpty()
            if (!stale) items = read
            loading = false
        } else {
            val bridgeKind = conn.bridgeKind()
            items = GitBridgeClient.fetchBridgeSessions(bridgeKind)
            loading = false
        }
    }

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // 먼저 보여줄 목록이 있으면 갱신 중에도 목록을 보여줌
                    if (loading && items.isEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            androidx.compose.material3.CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                            Text(
                                if (conn.usesHiddenWebBridge()) {
                                    "목록 불러오는 중…"
                                } else {
                                    "세션 목록 불러오는 중..."
                                },
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else if (items.isEmpty()) {
                        Text(
                            "세션 없음 · 로그인 확인",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        val diagCtx = androidx.compose.ui.platform.LocalContext.current
                        if (conn.usesHiddenWebBridge()) {
                            TextButton(onClick = {
                                webDiagnostics.dumpSidebar(conn.id) { dump ->
                                    val cm = diagCtx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                    cm.setPrimaryClip(android.content.ClipData.newPlainText("MbtA Sidebar", dump))
                                    android.widget.Toast.makeText(diagCtx, "진단 정보 복사됨", android.widget.Toast.LENGTH_LONG).show()
                                }
                            }) { Text("진단 정보 복사", fontSize = 12.sp) }
                        }
                        TextButton(onClick = { reloadNonce++ }) { Text("다시 불러오기", fontSize = 12.sp) }
                    } else {
                        com.mbta.app.network.AiApiClient.webListStatus(loading, stale)?.let {
                            Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        val sortedItems = remember(items) {
                            if (items.any { it.updatedAt > 0L }) {
                                items.withIndex()
                                    .sortedWith(compareByDescending<IndexedValue<ExternalSessionItem>> { it.value.updatedAt }.thenBy { it.index })
                                    .map { it.value }
                            } else items
                        }
                        LazyColumn(
                            modifier = Modifier.heightIn(max = 320.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(sortedItems, key = { it.id }) { item ->
                                val isSelected = item.id == selectedItemId
                                val timeText = remember(item.updatedAt, item.updatedLabel) {
                                    formatExternalSessionTime(item.updatedAt, item.updatedLabel)
                                }
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                                    } else {
                                        MaterialTheme.colorScheme.surface.copy(alpha = 0.6f)
                                    },
                                    border = if (isSelected) {
                                        BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
                                    } else null,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSelect(conn, if (isSelected) null else item) }
                                ) {
                                    Column(
                                        modifier = Modifier.padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Text(
                                            text = item.title,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (timeText.isNotBlank()) {
                                            Text(
                                                text = "수정: $timeText",
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        if (isSelected) {
                                            ExistingSessionPreview(conn, item, webQueries)
                                        }
                                    }
                                }
                            }
                        }
                    }
        if (!loading && items.isNotEmpty()) {
            TextButton(onClick = { reloadNonce++ }, modifier = Modifier.align(Alignment.End)) {
                Text("새로고침", fontSize = 12.sp)
            }
        }
    }
}

@Composable
internal fun ExistingSessionPickerDialog(
    enabledConnections: List<AiConnection>,
    webQueries: WebQueries,
    webDiagnostics: WebDiagnostics,
    onDismiss: () -> Unit,
    onPick: (AiConnection, com.mbta.app.model.ExternalSessionItem) -> Unit
) {
    val selectable = enabledConnections.filter {
        it.usesHiddenWebBridge() || it.kind == ConnectionKind.REMOTE_CONTROL
    }
    var selectedConn by remember { mutableStateOf(selectable.firstOrNull()) }
    var selectedItem by remember(selectedConn?.id) { mutableStateOf<com.mbta.app.model.ExternalSessionItem?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("기존 세션 불러오기") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (selectable.isEmpty()) {
                    Text("불러올 연결 없음", fontSize = 13.sp)
                } else {
                    if (selectable.size > 1) Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        selectable.forEach { c ->
                            FilterChip(
                                selected = c.id == selectedConn?.id,
                                onClick = { selectedConn = c },
                                label = { Text(c.labelIn(enabledConnections), fontSize = 11.sp) }
                            )
                        }
                    }
                    selectedConn?.let { c ->
                        ExistingSessionList(
                            conn = c,
                            webQueries = webQueries,
                            webDiagnostics = webDiagnostics,
                            selectedItemId = selectedItem?.id,
                            onSelect = { _, item -> selectedItem = item }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = selectedConn != null && selectedItem != null,
                onClick = {
                    val c = selectedConn
                    val item = selectedItem
                    if (c != null && item != null) onPick(c, item)
                }
            ) { Text("생성") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("닫기") } }
    )
}

private fun formatExternalSessionTime(updatedAt: Long, updatedLabel: String): String {
    if (updatedAt > 0L) {
        val now = System.currentTimeMillis()
        val diffMs = now - updatedAt
        if (diffMs in 0..59_999L) return "방금 전"
        if (diffMs in 60_000L..3_599_999L) return "${diffMs / 60_000L}분 전"

        val calNow = java.util.Calendar.getInstance()
        val calThen = java.util.Calendar.getInstance().apply { timeInMillis = updatedAt }
        val sameYear = calNow.get(java.util.Calendar.YEAR) == calThen.get(java.util.Calendar.YEAR)
        val sameDay = sameYear && calNow.get(java.util.Calendar.DAY_OF_YEAR) == calThen.get(java.util.Calendar.DAY_OF_YEAR)
        val yesterday = sameYear && calNow.get(java.util.Calendar.DAY_OF_YEAR) - calThen.get(java.util.Calendar.DAY_OF_YEAR) == 1
        val hm = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(updatedAt))
        return when {
            sameDay -> "오늘 $hm"
            yesterday -> "어제 $hm"
            sameYear -> java.text.SimpleDateFormat("MM/dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(updatedAt))
            else -> java.text.SimpleDateFormat("yyyy/MM/dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(updatedAt))
        }
    }
    return updatedLabel.trim()
}

