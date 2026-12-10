package com.mbta.app.ui.common

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mbta.app.model.AiConnection
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.usesHiddenWebBridge
import com.mbta.app.model.webSessionKey
import com.mbta.app.network.AiApiClient

/** 연결별 동적 모델 목록 로딩 상태 */
internal data class DynamicModelState(
    val models: List<String>,
    val loading: Boolean,
    val stale: Boolean
)

/**
 * 웹/API/CLI 연결의 동적 모델 목록을 가져옴.
 * 웹 연결은 메뉴를 열 때(`menuOpen == true`)마다 갱신하고, 실패 시 이전 목록을 유지한다.
 */
@Composable
internal fun rememberDynamicModels(
    connection: AiConnection,
    sessionId: String,
    menuOpen: Boolean
): DynamicModelState {
    var dynamicModels by remember(connection.id, sessionId) { mutableStateOf<List<String>>(emptyList()) }
    var loadingModels by remember(connection.id, sessionId) { mutableStateOf(false) }
    var staleModels by remember(connection.id, sessionId) { mutableStateOf(false) }
    val isWeb = connection.usesHiddenWebBridge()
    val isBridge = connection.kind == ConnectionKind.REMOTE_CONTROL
    LaunchedEffect(connection.id, connection.endpointUrl, if (isWeb || isBridge) menuOpen else true) {
        if ((!isWeb && !isBridge) || menuOpen || (isBridge && dynamicModels.isEmpty())) {
            loadingModels = true
            staleModels = false
            val read = AiApiClient.fetchAvailableModels(
                connection,
                webSessionKey(connection.id, sessionId),
                forceRefresh = isBridge && menuOpen
            ) { dynamicModels = it }
            staleModels = read.isEmpty() && dynamicModels.isNotEmpty() && isWeb
            if (!staleModels && (read.isNotEmpty() || !isBridge)) dynamicModels = read
            loadingModels = false
        }
    }
    return DynamicModelState(dynamicModels, loadingModels, staleModels)
}

/** SessionPane · LandscapeSidebar 공통 모델 선택 드롭다운 메뉴 */
@Composable
internal fun ModelDropdownMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    connection: AiConnection,
    sessionId: String,
    models: List<String>,
    activeModel: String,
    activeBadgeLabel: String = activeModel,
    loading: Boolean,
    stale: Boolean,
    onSelectModel: (String) -> Unit,
    onCustomInput: (() -> Unit)? = null
) {
    val isWeb = connection.usesHiddenWebBridge()
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (isWeb) {
            DropdownMenuItem(
                text = { Text("웹 기본", fontSize = 13.sp) },
                onClick = { onDismiss(); onSelectModel("") }
            )
            if (models.isEmpty()) {
                DropdownMenuItem(
                    text = {
                        Text(
                            AiApiClient.webListNotice(
                                webSessionKey(connection.id, sessionId), loading, "웹에서 모델 목록을 읽지 못함"
                            ),
                            fontSize = 12.sp
                        )
                    },
                    enabled = false,
                    onClick = {}
                )
            }
        }
        val listStatus = AiApiClient.webListStatus(loading, stale)
        if (isWeb && models.isNotEmpty() && listStatus != null) {
            DropdownMenuItem(text = { Text(listStatus, fontSize = 11.sp) }, enabled = false, onClick = {})
        } else if (connection.kind == ConnectionKind.REMOTE_CONTROL && loading) {
            DropdownMenuItem(text = { Text("모델 목록 갱신 중…", fontSize = 11.sp) }, enabled = false, onClick = {})
        }
        models.forEach { m ->
            DropdownMenuItem(
                text = {
                    Text(
                        m,
                        fontWeight = if (m == activeModel || m == activeBadgeLabel) FontWeight.Bold else FontWeight.Normal,
                        fontSize = 13.sp
                    )
                },
                onClick = { onDismiss(); onSelectModel(m) }
            )
        }
        if (onCustomInput != null) {
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("직접 입력...", fontSize = 13.sp) },
                onClick = { onDismiss(); onCustomInput() }
            )
        }
    }
}

/** SessionPane · LandscapeSidebar 공통 effort 선택 배지 + 드롭다운 */
@Composable
internal fun EffortDropdownChip(
    efforts: List<String>,
    activeEffort: String,
    fontSize: TextUnit,
    cornerRadius: Dp,
    horizontalPadding: Dp,
    verticalPadding: Dp,
    onSelectEffort: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Surface(
            shape = RoundedCornerShape(cornerRadius),
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.85f),
            modifier = Modifier.clickable { expanded = true }
        ) {
            Text(
                text = "$activeEffort ▾",
                fontSize = fontSize,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = horizontalPadding, vertical = verticalPadding)
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            efforts.forEach { ef ->
                DropdownMenuItem(
                    text = {
                        Text(
                            ef,
                            fontWeight = if (ef.equals(activeEffort, ignoreCase = true)) FontWeight.Bold else FontWeight.Normal,
                            fontSize = 13.sp
                        )
                    },
                    onClick = { expanded = false; onSelectEffort(ef) }
                )
            }
        }
    }
}
