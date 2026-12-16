package com.mbta.app.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mbta.app.model.AiConnection
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.readsWebEffort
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

/** SessionPane · LandscapeSidebar 공통 모델 선택 드롭다운 메뉴 (우측 effort 선택 패널 통합 지원) */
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
    onCustomInput: (() -> Unit)? = null,
    efforts: List<String> = emptyList(),
    activeEffort: String = "",
    onSelectEffort: ((String) -> Unit)? = null
) {
    val isWeb = connection.usesHiddenWebBridge()
    val readsWebEffort = connection.readsWebEffort()
    val webKey = webSessionKey(connection.id, sessionId)
    val showEffortPane = onSelectEffort != null && (readsWebEffort || efforts.isNotEmpty())

    var webEfforts by remember(webKey) { mutableStateOf<List<String>>(emptyList()) }
    var webEffortLoading by remember(webKey) { mutableStateOf(false) }
    var webEffortStale by remember(webKey) { mutableStateOf(false) }
    LaunchedEffect(expanded, webKey, readsWebEffort, showEffortPane) {
        if (expanded && readsWebEffort && showEffortPane) {
            webEffortLoading = true
            webEfforts = emptyList()
            webEffortStale = false
            val read = AiApiClient.fetchWebEfforts(connection, webKey) { webEfforts = it }
            webEffortStale = read.isEmpty() && webEfforts.isNotEmpty()
            if (!webEffortStale) webEfforts = read
            webEffortLoading = false
        }
    }

    @Composable
    fun ModelColumnContent() {
        if (isWeb) {
            DropdownMenuItem(
                text = { Text("웹 기본", fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                onClick = { onDismiss(); onSelectModel("") }
            )
            if (models.isEmpty()) {
                DropdownMenuItem(
                    text = {
                        Text(
                            AiApiClient.webListNotice(
                                webKey, loading, "웹에서 모델 목록을 읽지 못함"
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
            val selected = m == activeModel || m == activeBadgeLabel
            DropdownMenuItem(
                text = {
                    Text(
                        m,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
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

    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (!showEffortPane) {
            ModelColumnContent()
        } else {
            Row(modifier = Modifier.height(IntrinsicSize.Min)) {
                Column(
                    modifier = Modifier
                        .widthIn(min = 136.dp, max = 210.dp)
                        .width(IntrinsicSize.Max)
                ) {
                    Text(
                        text = "모델",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                    ModelColumnContent()
                }
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
                )
                Column(
                    modifier = Modifier
                        .widthIn(min = 96.dp, max = 132.dp)
                        .width(IntrinsicSize.Max)
                ) {
                    Text(
                        text = "Effort",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                    if (readsWebEffort) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    "웹 기본",
                                    fontSize = 13.sp,
                                    fontWeight = if (activeEffort.isBlank()) FontWeight.Bold else FontWeight.Normal,
                                    color = if (activeEffort.isBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            onClick = { onDismiss(); onSelectEffort?.invoke("") }
                        )
                        if (webEfforts.isEmpty()) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        AiApiClient.webListNotice(webKey, webEffortLoading, "읽지 못함"),
                                        fontSize = 11.sp
                                    )
                                },
                                enabled = false,
                                onClick = {}
                            )
                        }
                        val efStatus = AiApiClient.webListStatus(webEffortLoading, webEffortStale)
                        if (webEfforts.isNotEmpty() && efStatus != null) {
                            DropdownMenuItem(text = { Text(efStatus, fontSize = 10.sp) }, enabled = false, onClick = {})
                        }
                        webEfforts.forEach { ef ->
                            val selected = ef.equals(activeEffort, ignoreCase = true)
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        ef,
                                        fontSize = 13.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                onClick = { onDismiss(); onSelectEffort?.invoke(ef) }
                            )
                        }
                    } else {
                        efforts.forEach { ef ->
                            val selected = ef.equals(activeEffort, ignoreCase = true)
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        ef,
                                        fontSize = 13.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                onClick = { onDismiss(); onSelectEffort?.invoke(ef) }
                            )
                        }
                    }
                }
            }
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
