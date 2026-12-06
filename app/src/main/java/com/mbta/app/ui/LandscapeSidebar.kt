package com.mbta.app.ui

import com.mbta.app.model.usesHiddenWebBridge
import com.mbta.app.model.readsWebEffort
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material.icons.filled.ViewColumn
import androidx.compose.material.icons.filled.ViewStream
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mbta.app.model.AgentSession
import com.mbta.app.model.AiConnection
import com.mbta.app.model.SessionNavEntry
import com.mbta.app.model.SplitMode
import com.mbta.app.model.groupSessionsByFolder
import com.mbta.app.ui.common.EffortDropdownChip
import com.mbta.app.ui.common.ModelDropdownMenu
import com.mbta.app.ui.common.rememberDynamicModels
import com.mbta.app.model.availableEffortsFor
import com.mbta.app.model.availableModelsFor
import com.mbta.app.model.defaultModelFor
import com.mbta.app.model.labelIn

/** 가로모드 좌측 패널: 도구 · 폴더 자동 묶음 세션 목록 · 모델/effort 선택 */
@Composable
internal fun LandscapeSidebar(
    sessions: List<AgentSession>,
    expandedFolderKey: String?,
    onToggleFolder: (String) -> Unit,
    hasGitWorkDir: Boolean,
    onMoveSession: (String, String) -> Unit,
    onMoveSessionEnd: () -> Unit,
    enabledConnections: List<AiConnection>,
    primarySession: AgentSession?,
    secondarySession: AgentSession?,
    splitMode: SplitMode,
    sendingMap: Map<String, Boolean>,
    unreadDoneSessions: Map<String, Boolean>,
    webQuestionMap: Map<String, String>,
    onSearch: () -> Unit,
    onGit: () -> Unit,
    onCycleSplit: () -> Unit,
    onSettings: () -> Unit,
    onSelectSession: (AgentSession) -> Unit,
    onDeleteSession: (AgentSession) -> Unit,
    onNewSession: () -> Unit,
    onSelectModel: (AgentSession, AiConnection, String) -> Unit,
    onSelectEffort: (AgentSession, AiConnection, String) -> Unit,
    modifier: Modifier = Modifier
) {
    val navEntries = remember(sessions) { groupSessionsByFolder(sessions) }
    Column(
        modifier = modifier
            .width(224.dp)
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surface)
    ) {
        // 도구 아이콘 (프로젝트 바 제거 → 바로 상단 배치)
        Row(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onSearch, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.Search, contentDescription = "통합 검색", modifier = Modifier.size(18.dp))
            }
            if (hasGitWorkDir) {
                IconButton(onClick = onGit, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Code, contentDescription = "Git · Diff · CI", modifier = Modifier.size(18.dp))
                }
            }
            IconButton(onClick = onCycleSplit, modifier = Modifier.size(32.dp)) {
                val icon = when (splitMode) {
                    SplitMode.SINGLE -> Icons.Default.ViewAgenda
                    SplitMode.SPLIT_VERTICAL -> Icons.Default.ViewStream
                    SplitMode.SPLIT_HORIZONTAL -> Icons.Default.ViewColumn
                }
                Icon(icon, contentDescription = "화면 분할", modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onSettings, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.Settings, contentDescription = "설정", modifier = Modifier.size(18.dp))
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

        // 세션 목록 (같은 폴더 2개 이상 자동 묶음, 1개면 단독 세션)
        val listState = rememberLazyListState()
        val reorder = rememberDragReorderState(
            listState = listState,
            canMove = { key -> sessions.any { it.id == key } },
            onMove = onMoveSession
        )
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).reorderContainer(reorder, Orientation.Vertical, onMoveSessionEnd),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            navEntries.forEach { entry ->
                when (entry) {
                    is SessionNavEntry.Single -> {
                        val sess = entry.session
                        item(key = sess.id) {
                            SidebarSessionRow(
                                sess = sess,
                                enabledConnections = enabledConnections,
                                isSelected = if (splitMode == SplitMode.SINGLE) sess.id == primarySession?.id
                                else sess.id == primarySession?.id || sess.id == secondarySession?.id,
                                sending = sendingMap[sess.id] == true,
                                unreadDone = unreadDoneSessions[sess.id] == true,
                                hasQuestion = sess.id in webQuestionMap,
                                onSelect = { onSelectSession(sess) },
                                onDelete = { onDeleteSession(sess) },
                                modifier = Modifier.fillMaxWidth().reorderItem(reorder, sess.id, Orientation.Vertical)
                            )
                        }
                    }
                    is SessionNavEntry.FolderGroup -> {
                        val isExpanded = expandedFolderKey == entry.folderKey
                        val hasActive = entry.sessions.any { s ->
                            s.id == primarySession?.id || (splitMode != SplitMode.SINGLE && s.id == secondarySession?.id)
                        }
                        val anySending = entry.sessions.any { sendingMap[it.id] == true }
                        val anyUnread = entry.sessions.any { unreadDoneSessions[it.id] == true }
                        val anyQuestion = entry.sessions.any { it.id in webQuestionMap }
                        item(key = entry.key) {
                            Surface(
                                onClick = { onToggleFolder(entry.folderKey) },
                                shape = RoundedCornerShape(10.dp),
                                color = if (hasActive || isExpanded) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                border = BorderStroke(
                                    1.dp,
                                    if (hasActive || isExpanded) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(
                                        painter = androidx.compose.ui.res.painterResource(
                                            id = if (isExpanded) com.mbta.app.R.drawable.ic_folder_open_navy
                                            else com.mbta.app.R.drawable.ic_folder_navy
                                        ),
                                        contentDescription = null,
                                        tint = Color.Unspecified,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "${entry.label} (${entry.sessions.size})",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (hasActive || isExpanded) MaterialTheme.colorScheme.onPrimaryContainer
                                        else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (anySending || anyQuestion || anyUnread) {
                                        Text(
                                            text = when {
                                                anyQuestion -> "❓"
                                                anySending -> "●"
                                                else -> "●"
                                            },
                                            fontSize = 9.sp,
                                            color = when {
                                                anyQuestion -> MaterialTheme.colorScheme.error
                                                anySending -> MaterialTheme.colorScheme.primary
                                                else -> Color(0xFF22C55E)
                                            }
                                        )
                                    }
                                    Icon(
                                        Icons.Default.ArrowDropDown,
                                        contentDescription = if (isExpanded) "폴더 접기" else "폴더 펼치기",
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                        if (isExpanded) {
                            items(entry.sessions, key = { it.id }) { sess ->
                                SidebarSessionRow(
                                    sess = sess,
                                    enabledConnections = enabledConnections,
                                    isSelected = if (splitMode == SplitMode.SINGLE) sess.id == primarySession?.id
                                    else sess.id == primarySession?.id || sess.id == secondarySession?.id,
                                    sending = sendingMap[sess.id] == true,
                                    unreadDone = unreadDoneSessions[sess.id] == true,
                                    hasQuestion = sess.id in webQuestionMap,
                                    onSelect = { onSelectSession(sess) },
                                    onDelete = { onDeleteSession(sess) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 10.dp)
                                        .reorderItem(reorder, sess.id, Orientation.Vertical)
                                )
                            }
                        }
                    }
                }
            }
            item {
                Surface(
                    onClick = onNewSession,
                    shape = RoundedCornerShape(10.dp),
                    color = Color.Transparent,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "새 세션", modifier = Modifier.size(16.dp))
                        Text("새 세션", fontSize = 12.sp)
                    }
                }
            }
        }

        // 현재 세션 모델 / effort
        val sess = primarySession
        val conn = sess?.let { s -> enabledConnections.find { it.id == s.connectionId } }
        if (sess != null && conn != null) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
            SidebarModelPicker(sess, conn, onSelectModel, onSelectEffort)
        }
    }
}

@Composable
private fun SidebarSessionRow(
    sess: AgentSession,
    enabledConnections: List<AiConnection>,
    isSelected: Boolean,
    sending: Boolean,
    unreadDone: Boolean,
    hasQuestion: Boolean,
    onSelect: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val conn = enabledConnections.find { it.id == sess.connectionId }
    Surface(
        onClick = onSelect,
        shape = RoundedCornerShape(10.dp),
        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(
            1.dp,
            if (isSelected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
        ),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            SessionStatusBadge(sess, conn, sending, unreadDone, hasQuestion)
            ProviderMarkIcon(connection = conn, size = 19.dp)
            Text(
                text = sess.title.trim().ifBlank { "세션" },
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Icon(
                Icons.Default.Close,
                contentDescription = "세션 삭제",
                modifier = Modifier.size(15.dp).clickable { onDelete() },
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.9f)
            )
        }
    }
}

@Composable
private fun SidebarModelPicker(
    session: AgentSession,
    connection: AiConnection,
    onSelectModel: (AgentSession, AiConnection, String) -> Unit,
    onSelectEffort: (AgentSession, AiConnection, String) -> Unit
) {
    var showModel by remember { mutableStateOf(false) }
    val isWeb = connection.usesHiddenWebBridge()
    val dyn = rememberDynamicModels(connection, session.id, showModel)
    val models = dyn.models.ifEmpty { availableModelsFor(connection) }
    if (models.isEmpty() && !isWeb) return
    val activeModel = session.selectedModel.ifBlank { connection.model.ifBlank { defaultModelFor(connection) } }
    val efforts = availableEffortsFor(connection, activeModel, models)
    val activeEffort = when {
        session.selectedEffort.isNotBlank() && efforts.any { it.equals(session.selectedEffort, ignoreCase = true) } -> session.selectedEffort
        efforts.any { it.equals("medium", ignoreCase = true) } -> "medium"
        else -> efforts.firstOrNull().orEmpty()
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(modifier = Modifier.weight(1f, fill = false)) {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.8f),
                modifier = Modifier.clickable { showModel = true }
            ) {
                Text(
                    text = "${if (isWeb && session.selectedModel.isBlank()) "웹 기본" else activeModel} ▾",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 130.dp).padding(horizontal = 7.dp, vertical = 3.dp)
                )
            }
            ModelDropdownMenu(
                expanded = showModel,
                onDismiss = { showModel = false },
                connection = connection,
                sessionId = session.id,
                models = models,
                activeModel = activeModel,
                loading = dyn.loading,
                stale = dyn.stale,
                onSelectModel = { onSelectModel(session, connection, it) }
            )
        }
        if (connection.readsWebEffort()) {
            WebEffortChip(connection, com.mbta.app.model.webSessionKey(connection.id, session.id), session.selectedEffort, 11.sp) {
                onSelectEffort(session, connection, it)
            }
        } else if (efforts.isNotEmpty()) {
            EffortDropdownChip(
                efforts = efforts,
                activeEffort = activeEffort,
                fontSize = 11.sp,
                cornerRadius = 6.dp,
                horizontalPadding = 7.dp,
                verticalPadding = 3.dp,
                onSelectEffort = { onSelectEffort(session, connection, it) }
            )
        }
    }
}
