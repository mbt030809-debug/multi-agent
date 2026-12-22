package com.mbta.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.mbta.app.model.AgentSession
import com.mbta.app.util.AppEvents

/**
 * 설정 → 자주 쓰는 도구 → 세션 진단 (무-adb 앱 내 세션 간 조회·보고·디버깅 화면).
 * debug 패키지를 참조하지 않고 AppProbe · AppEvents 읽기 창구만 사용한다.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SessionDebugDialog(
    onOpenSessionAndClose: (String) -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var tab by remember { mutableIntStateOf(0) } // 0: 세션, 1: PTY, 2: 이벤트 로그
    var tick by remember { mutableIntStateOf(0) }
    var reportingTarget by remember { mutableStateOf<AgentSession?>(null) }
    var reportDraft by remember { mutableStateOf("") }

    val handle = remember(tick) { AppProbe.handle }
    val sessions = remember(tick, handle) { handle?.repo?.sessions.orEmpty() }
    val sendingIds = remember(tick, handle) {
        handle?.chatState?.sendingMap?.filterValues { it }?.keys.orEmpty()
    }
    val ptys = remember(tick, handle) { handle?.ptySnapshots?.invoke().orEmpty() }
    val eventLines = remember(tick) { AppEvents.recentSnapshot(150).asReversed() }

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.fillMaxWidth(0.94f),
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("세션 진단", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Text(
                        "무-adb 세션 간 조회 · 보고 · CLI(mbta-ctl)",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = { tick += 1 }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.Refresh, contentDescription = "새로고침", modifier = Modifier.size(17.dp))
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = tab == 0,
                        onClick = { tab = 0; tick += 1 },
                        label = { Text("세션 (${sessions.size})", fontSize = 11.sp) }
                    )
                    FilterChip(
                        selected = tab == 1,
                        onClick = { tab = 1; tick += 1 },
                        label = { Text("PTY (${ptys.size})", fontSize = 11.sp) }
                    )
                    FilterChip(
                        selected = tab == 2,
                        onClick = { tab = 2; tick += 1 },
                        label = { Text("이벤트 (${eventLines.size})", fontSize = 11.sp) }
                    )
                }

                when (tab) {
                    0 -> {
                        if (sessions.isEmpty()) {
                            Text("열려 있는 세션이 없습니다.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 380.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(sessions, key = { it.id }) { sess ->
                                    val isRunning = sess.id in sendingIds
                                    val last = sess.messages.lastOrNull()
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = sess.title.ifBlank { sess.id.take(10) },
                                                    fontWeight = FontWeight.SemiBold,
                                                    fontSize = 13.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                Text(
                                                    text = if (isRunning) "실행 중" else "대기",
                                                    fontSize = 10.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = if (isRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Text(
                                                text = "ID ${sess.id.take(12)} · 메시지 ${sess.messages.size}건 · ${sess.workDir.ifBlank { "~" }}",
                                                fontSize = 10.5.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (last != null) {
                                                Text(
                                                    text = "[${last.role.name}] ${last.content.replace("\n", " ").take(120)}",
                                                    fontSize = 11.sp,
                                                    color = if (last.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)
                                            ) {
                                                OutlinedButton(
                                                    onClick = {
                                                        reportingTarget = sess
                                                        reportDraft = ""
                                                    },
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                                    modifier = Modifier.height(26.dp)
                                                ) {
                                                    Text("보고 남기기", fontSize = 10.5.sp)
                                                }
                                                OutlinedButton(
                                                    onClick = { onOpenSessionAndClose(sess.id) },
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                                    modifier = Modifier.height(26.dp)
                                                ) {
                                                    Text("열기", fontSize = 10.5.sp)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    1 -> {
                        if (ptys.isEmpty()) {
                            Text("실행 중인 CLI PTY가 없습니다.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 380.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(ptys, key = { it.sessionId }) { pty ->
                                    val flags = buildList {
                                        if (pty.hasOverlay) add("선택창")
                                        if (pty.hasQuestion) add("질문")
                                        if (pty.hasBgTasks) add("백그라운드")
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                            verticalArrangement = Arrangement.spacedBy(3.dp)
                                        ) {
                                            Text(
                                                text = pty.sessionId,
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 11.5.sp,
                                                fontFamily = FontFamily.Monospace
                                            )
                                            Text(
                                                text = listOfNotNull(
                                                    pty.status.ifBlank { null },
                                                    flags.takeIf { it.isNotEmpty() }?.joinToString(" · ")
                                                ).joinToString(" | ").ifBlank { "-" },
                                                fontSize = 10.5.sp,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                            pty.progressTail.forEach { line ->
                                                Text(
                                                    text = line,
                                                    fontSize = 10.5.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(eventLines.asReversed().joinToString("\n")))
                                    android.widget.Toast.makeText(context, "이벤트 로그를 복사했습니다.", android.widget.Toast.LENGTH_SHORT).show()
                                },
                                enabled = eventLines.isNotEmpty(),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.height(26.dp)
                            ) {
                                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(13.dp))
                                Text(" 복사", fontSize = 10.5.sp)
                            }
                            OutlinedButton(
                                onClick = {
                                    AppEvents.clearRecent()
                                    tick += 1
                                },
                                enabled = eventLines.isNotEmpty(),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.height(26.dp)
                            ) {
                                Text("비우기", fontSize = 10.5.sp)
                            }
                        }
                        if (eventLines.isEmpty()) {
                            Text("기록된 이벤트가 없습니다.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 350.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                items(eventLines) { line ->
                                    Text(
                                        text = line,
                                        fontSize = 10.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                }

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "CLI에서 바로 사용: mbta-ctl sessions | read <세션> | report <세션> <내용> | pty-status | log",
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("닫기")
            }
        }
    )

    reportingTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { reportingTarget = null },
            title = { Text("'${target.title.ifBlank { target.id.take(8) }}'에 보고 남기기", fontWeight = FontWeight.Bold, fontSize = 15.sp) },
            text = {
                OutlinedTextField(
                    value = reportDraft,
                    onValueChange = { reportDraft = it },
                    label = { Text("보고 내용") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = reportDraft.trim().isNotEmpty(),
                    onClick = {
                        val ok = handle?.reportToSession?.invoke(target.id, "세션 진단 보고", reportDraft.trim()) == true
                        android.widget.Toast.makeText(
                            context,
                            if (ok) "보고를 남겼습니다." else "보고 전송에 실패했습니다.",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                        reportingTarget = null
                        tick += 1
                    }
                ) {
                    Text("전송")
                }
            },
            dismissButton = {
                TextButton(onClick = { reportingTarget = null }) { Text("취소") }
            }
        )
    }
}
