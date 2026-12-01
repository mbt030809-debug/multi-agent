package com.mbta.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mbta.app.chat.HandoffText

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

/** 새 세션 창을 세션 전달로 열었을 때 위에 붙는 부분: 전달 방식, 열린 세션 목록 */
@Composable
internal fun TransferHeader(
    transfer: PendingTransfer,
    hasWorkDir: Boolean,
    openTargets: List<OpenTarget>,
    onChange: (PendingTransfer) -> Unit,
    onPickOpen: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("원래 세션은 그대로 두고, 고른 세션에 인수인계를 보냅니다.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = transfer.smartSummary,
                onClick = { onChange(transfer.copy(smartSummary = true)) },
                label = { Text("⚡ 스마트 압축", fontSize = 12.sp) },
                modifier = Modifier.weight(1f)
            )
            FilterChip(
                selected = !transfer.smartSummary,
                onClick = { onChange(transfer.copy(smartSummary = false)) },
                label = { Text("📄 전체 원문", fontSize = 12.sp) },
                modifier = Modifier.weight(1f)
            )
        }
        Text(
            if (transfer.smartSummary) "원래 AI가 핵심 내용과 파일 경로를 요약하고, 최근 대화 ${HandoffText.RECENT_COUNT}개는 원문으로 보냅니다. AI 사용량이 추가로 듭니다."
            else "앱에 저장된 대화 전체를 요약 없이 보냅니다.",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (hasWorkDir) {
            TransferSwitch("Git 현재 상태(수정 파일·diff) 포함", transfer.includeGit) { onChange(transfer.copy(includeGit = it)) }
        }
        TransferSwitch("받는 AI에 바로 전송", transfer.autoSend) { onChange(transfer.copy(autoSend = it)) }
        if (openTargets.isNotEmpty()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
            Text("열린 세션에 전달 (누르면 바로 전달)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            openTargets.forEach { target ->
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth().clickable { onPickOpen(target.sessionId) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(target.title, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text(target.connectionLabel, fontSize = 11.sp, maxLines = 1, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
        Text("새 세션을 만들거나 기존 세션을 불러와 전달", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun TransferSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, fontSize = 12.sp)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
