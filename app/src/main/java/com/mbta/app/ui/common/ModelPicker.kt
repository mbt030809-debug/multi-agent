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
import com.mbta.app.model.AgentSession
import com.mbta.app.model.AiConnection
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.availableEffortsFor
import com.mbta.app.model.availableModelsFor
import com.mbta.app.model.collapseEffortVariantModels
import com.mbta.app.model.defaultModelFor
import com.mbta.app.model.extractEffortSuffix
import com.mbta.app.model.readsWebEffort
import com.mbta.app.model.stripEffortSuffix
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
        val displayModels = collapseEffortVariantModels(models)
        val hasCollapsedVariants = displayModels.size < models.size
        displayModels.forEach { m ->
            val selected = m.equals(activeModel, ignoreCase = true) ||
                m.equals(activeBadgeLabel, ignoreCase = true) ||
                ((efforts.isNotEmpty() || hasCollapsedVariants) && m.equals(stripEffortSuffix(activeModel), ignoreCase = true))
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

/**
 * 세로 헤더(SessionPane)와 가로 사이드바(LandscapeSidebar)가 공유하는 단일 모델·Effort 선택 칩.
 * 모델·Effort 해석 규칙과 드롭다운 UI를 한 곳으로 통일한다.
 */
@Composable
internal fun SessionModelChip(
    session: AgentSession,
    connection: AiConnection,
    onSelectModel: (String) -> Unit,
    onSelectEffort: ((String) -> Unit)? = null,
    onCustomInput: (() -> Unit)? = null,
    resolveBadgeLabel: ((String) -> String)? = null,
    fontSize: TextUnit = 9.5.sp,
    cornerRadius: Dp = 6.dp,
    horizontalPadding: Dp = 6.dp,
    verticalPadding: Dp = 2.dp,
    maxWidth: Dp = Dp.Unspecified,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val isWeb = connection.usesHiddenWebBridge()
    val dyn = rememberDynamicModels(connection, session.id, expanded)
    val models = dyn.models.ifEmpty { availableModelsFor(connection) }
    if (models.isEmpty() && session.selectedModel.isBlank() && !isWeb) return

    val activeModel = session.selectedModel.ifBlank {
        connection.model.ifBlank { defaultModelFor(connection) }
    }
    val efforts = availableEffortsFor(connection, activeModel, models)
    val embeddedEffort = if (efforts.isNotEmpty()) extractEffortSuffix(activeModel) else ""
    val modelBadgeLabel = when {
        session.selectedModel.isBlank() && isWeb -> "웹 기본"
        embeddedEffort.isNotBlank() && efforts.isNotEmpty() -> stripEffortSuffix(activeModel)
        resolveBadgeLabel != null -> resolveBadgeLabel(activeModel)
        else -> activeModel
    }
    val activeEffort = when {
        connection.readsWebEffort() -> session.selectedEffort
        session.selectedEffort.isNotBlank() && efforts.any { it.equals(session.selectedEffort, ignoreCase = true) } ->
            efforts.first { it.equals(session.selectedEffort, ignoreCase = true) }
        embeddedEffort.isNotBlank() && efforts.any { it.equals(embeddedEffort, ignoreCase = true) } ->
            efforts.first { it.equals(embeddedEffort, ignoreCase = true) }
        session.selectedEffort.isBlank() -> ""
        efforts.any { it.equals("medium", ignoreCase = true) } -> efforts.first { it.equals("medium", ignoreCase = true) }
        else -> efforts.firstOrNull().orEmpty()
    }
    val chipText = if (activeEffort.isNotBlank()) "$modelBadgeLabel · $activeEffort ▾" else "$modelBadgeLabel ▾"
    val textModifier = if (maxWidth != Dp.Unspecified) {
        Modifier.widthIn(max = maxWidth).padding(horizontal = horizontalPadding, vertical = verticalPadding)
    } else {
        Modifier.padding(horizontal = horizontalPadding, vertical = verticalPadding)
    }

    Box(modifier = modifier) {
        Surface(
            shape = RoundedCornerShape(cornerRadius),
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.8f),
            modifier = Modifier.clickable { expanded = true }
        ) {
            Text(
                text = chipText,
                fontSize = fontSize,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = textModifier
            )
        }
        ModelDropdownMenu(
            expanded = expanded,
            onDismiss = { expanded = false },
            connection = connection,
            sessionId = session.id,
            models = models,
            activeModel = activeModel,
            activeBadgeLabel = modelBadgeLabel,
            loading = dyn.loading,
            stale = dyn.stale,
            onSelectModel = onSelectModel,
            onCustomInput = onCustomInput,
            efforts = efforts,
            activeEffort = activeEffort,
            onSelectEffort = onSelectEffort
        )
    }
}
