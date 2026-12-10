package com.mbta.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 세션 전달 중인 상태: 원래 세션과 전달 방식. 받을 세션은 새 세션 창에서 고르거나 만듦 */
internal data class PendingTransfer(
    val sourceId: String,
    /** true 면 AI 요약 + 최근 원문, false 면 전체 원문 */
    val smartSummary: Boolean = true,
    val includeGit: Boolean = false,
    val autoSend: Boolean = true
)

/** 전달받을 수 있는 열린 세션 */
internal data class OpenTarget(val sessionId: String, val title: String, val connectionLabel: String)

/** 새 세션 창을 세션 전달로 열 때 필요한 것 */
internal data class TransferUi(
    val state: PendingTransfer,
    val hasWorkDir: Boolean,
    val openTargets: List<OpenTarget>,
    val onChange: (PendingTransfer) -> Unit,
    val onSendToOpen: (String) -> Unit
)

/** 받을 곳 고르기: 열린 세션 / 새 세션 */
@Composable
internal fun TransferTabs(openTab: Boolean, onSelect: (Boolean) -> Unit) {
    TabRow(selectedTabIndex = if (openTab) 0 else 1, containerColor = Color.Transparent) {
        Tab(selected = openTab, onClick = { onSelect(true) }, text = { Text("열린 세션", fontSize = 14.sp, fontWeight = FontWeight.Bold) })
        Tab(selected = !openTab, onClick = { onSelect(false) }, text = { Text("새 세션", fontSize = 14.sp, fontWeight = FontWeight.Bold) })
    }
}

@Composable
internal fun OpenTargetList(targets: List<OpenTarget>, pickedId: String?, onPick: (String) -> Unit) {
    Column(
        modifier = Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (targets.isEmpty()) {
            Text("열린 다른 세션이 없습니다.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        targets.forEach { target ->
            val picked = target.sessionId == pickedId
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (picked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    1.dp,
                    if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                ),
                modifier = Modifier.fillMaxWidth().clickable { onPick(target.sessionId) }
            ) {
                Row(modifier = Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = picked, onClick = null, modifier = Modifier.size(20.dp))
                    Text(target.title, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text(target.connectionLabel, fontSize = 11.sp, maxLines = 1, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

/** 어느 탭에서든 함께 적용되는 전달 방식. 목록 아래에 고정 */
@Composable
internal fun TransferOptions(ui: TransferUi) {
    val state = ui.state
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
        Row(modifier = Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = state.smartSummary,
                onClick = { ui.onChange(state.copy(smartSummary = true)) },
                label = { Text("⚡ AI 요약", fontSize = 12.sp) },
                modifier = Modifier.weight(1f)
            )
            FilterChip(
                selected = !state.smartSummary,
                onClick = { ui.onChange(state.copy(smartSummary = false)) },
                label = { Text("📄 전체 원문", fontSize = 12.sp) },
                modifier = Modifier.weight(1f)
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            TransferCheck("바로 전송", state.autoSend) { ui.onChange(state.copy(autoSend = it)) }
            if (ui.hasWorkDir) TransferCheck("Git 상태 포함", state.includeGit) { ui.onChange(state.copy(includeGit = it)) }
        }
    }
}

@Composable
private fun TransferCheck(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(label, fontSize = 12.sp)
    }
}
