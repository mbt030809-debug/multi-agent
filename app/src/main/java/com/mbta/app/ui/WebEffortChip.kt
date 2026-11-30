package com.mbta.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mbta.app.model.AiConnection

/** 웹의 effort 선택 (Claude 의 effort, Gemini 의 사고 수준). 메뉴를 열면 전에 읽은 목록을 먼저 보여주고 웹 모델 메뉴에서 다시 읽음 */
@Composable
internal fun WebEffortChip(
    connection: AiConnection,
    webKey: String,
    selected: String,
    fontSize: TextUnit,
    onSelect: (String) -> Unit
) {
    var open by remember(webKey) { mutableStateOf(false) }
    var loading by remember(webKey) { mutableStateOf(false) }
    var efforts by remember(webKey) { mutableStateOf<List<String>>(emptyList()) }
    var stale by remember(webKey) { mutableStateOf(false) }
    LaunchedEffect(open, webKey) {
        if (open) {
            loading = true
            efforts = emptyList()
            stale = false
            val read = com.mbta.app.network.AiApiClient.fetchWebEfforts(connection, webKey) { efforts = it }
            stale = read.isEmpty() && efforts.isNotEmpty()
            if (!stale) efforts = read
            loading = false
        }
    }
    Box {
        Surface(
            shape = RoundedCornerShape(4.dp),
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.85f),
            modifier = Modifier.clickable { open = true }
        ) {
            Text(
                text = "${selected.ifBlank { "effort" }} ▾",
                fontSize = fontSize,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            // 앱이 바꾸지 않고 웹 화면의 설정을 그대로 쓰는 상태
            DropdownMenuItem(
                text = { Text("웹 기본", fontSize = 13.sp, fontWeight = if (selected.isBlank()) FontWeight.Bold else FontWeight.Normal) },
                onClick = { open = false; onSelect("") }
            )
            if (efforts.isEmpty()) {
                DropdownMenuItem(
                    text = { Text(com.mbta.app.network.AiApiClient.webListNotice(webKey, loading, "웹에서 effort 를 읽지 못함"), fontSize = 12.sp) },
                    enabled = false,
                    onClick = {}
                )
            }
            val listStatus = com.mbta.app.network.AiApiClient.webListStatus(loading, stale)
            if (efforts.isNotEmpty() && listStatus != null) {
                DropdownMenuItem(text = { Text(listStatus, fontSize = 11.sp) }, enabled = false, onClick = {})
            }
            efforts.forEach { effort ->
                DropdownMenuItem(
                    text = { Text(effort, fontSize = 13.sp, fontWeight = if (effort.equals(selected, ignoreCase = true)) FontWeight.Bold else FontWeight.Normal) },
                    onClick = { open = false; onSelect(effort) }
                )
            }
        }
    }
}
