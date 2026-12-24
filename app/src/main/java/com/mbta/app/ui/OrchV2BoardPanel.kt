package com.mbta.app.ui

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import com.mbta.app.ui.common.rememberWorkLabel
import com.mbta.app.model.WorkStat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mbta.app.ui.common.AppStatusColors
import com.mbta.app.ui.common.StatusChip

/** S2 상단 보드 표시용 순수 UI 모델 (orch/v2 계층을 직접 참조하지 않음) */
internal data class OrchV2BoardUi(
    val isFullTrack: Boolean = false,
    val lanes: List<OrchV2LaneUi> = emptyList(),
    val contracts: List<OrchV2ContractUi> = emptyList(),
    val activeMergeTaskId: String? = null,
    val mergeQueueTaskIds: List<String> = emptyList(),
    val mainCalls: Int = 0,
    val mainErrors: Int = 0,
    val mainBusy: Boolean = false,
    val mainPhase: String = "",
    /** 답을 모으는 중인 명령들의 작업: 끝난 수와 맡긴 수 */
    val roundDone: Int = 0,
    val roundTotal: Int = 0,
)

/** "3개 중 1개 완료". 작업이 하나뿐이면 null */
internal fun roundProgressText(board: OrchV2BoardUi): String? =
    if (board.roundTotal > 1) "${board.roundTotal}개 중 ${board.roundDone}개 완료" else null

internal data class OrchV2LaneUi(
    val id: String,
    val title: String,
    val stateName: String,
    val trackName: String,
    val generation: Int,
    val attempts: Int,
    val maxAttempts: Int,
    val spentTokens: Long,
    val budgetTokens: Long,
    val unreadInbox: Int,
    val contractId: String?,
    val contractHash: String?,
    val pendingStep: String?,
    val isMerging: Boolean,
)

internal data class OrchV2ContractUi(
    val id: String,
    val hash: String,
    val version: Int,
    val affectedTaskIds: Set<String>,
    val changeRequestCount: Int,
)

// 앱 공통 상태 색상 토큰(AppStatusColors) 참조
private val StatusBlue = AppStatusColors.Running
private val StatusGreen = AppStatusColors.Success
private val StatusAmber = AppStatusColors.Warning
private val StatusRed = AppStatusColors.Error
private val StatusIdle = AppStatusColors.Idle

internal enum class S2Mode { IDLE, FAST, FULL, WAITING, ALERT, SUMMARIZING, ALL_DONE }

internal fun resolveS2Mode(board: OrchV2BoardUi): S2Mode {
    if (board.lanes.isEmpty()) return S2Mode.IDLE
    val hasAlert = board.lanes.any { laneBadgeKind(it.stateName) == SessionBadgeKind.ERROR }
    if (hasAlert) return S2Mode.ALERT
    val hasWaiting = board.lanes.any { laneBadgeKind(it.stateName) == SessionBadgeKind.QUESTION }
    if (hasWaiting) return S2Mode.WAITING
    val allDone = board.lanes.all { it.stateName == "DONE" } &&
        board.activeMergeTaskId == null &&
        board.mergeQueueTaskIds.isEmpty()
    if (allDone) return if (board.mainBusy) S2Mode.SUMMARIZING else S2Mode.ALL_DONE
    return if (!board.isFullTrack && board.lanes.size == 1) S2Mode.FAST else S2Mode.FULL
}

internal fun shouldShowOrchBoard(board: OrchV2BoardUi): Boolean =
    board.lanes.isNotEmpty() || board.mainBusy

/**
 * 오케스트레이터 상단 보드 (좌우 분할 컴팩트 스트립).
 * 대기 중(열린 레인 없음 && 메인 비활성)일 때는 표시하지 않는다.
 * 앱 공통 MaterialTheme 색상과 SessionStatusBadge 상태 마크를 따른다.
 */
@Composable
internal fun OrchV2BoardPanel(
    board: OrchV2BoardUi,
    onCloseTask: (String) -> Unit = {},
    onCancelTask: (String) -> Unit = {},
    /** 워커(작업 id)가 지금 일한 시간과 만든 토큰. 일하고 있지 않으면 null */
    workOf: (String) -> WorkStat? = { null },
    modifier: Modifier = Modifier,
) {
    if (!shouldShowOrchBoard(board)) return
    var showDetail by remember { mutableStateOf(false) }
    val mode = resolveS2Mode(board)
    val borderColor = when (mode) {
        S2Mode.IDLE -> if (board.mainBusy) StatusBlue.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outlineVariant
        S2Mode.FAST, S2Mode.FULL, S2Mode.SUMMARIZING -> StatusBlue.copy(alpha = 0.50f)
        S2Mode.WAITING -> StatusAmber.copy(alpha = 0.65f)
        S2Mode.ALERT -> StatusRed.copy(alpha = 0.65f)
        S2Mode.ALL_DONE -> StatusGreen.copy(alpha = 0.55f)
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clickable { showDetail = true },
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, borderColor),
    ) {
        when (mode) {
            S2Mode.IDLE -> S2IdleStrip(board)
            S2Mode.SUMMARIZING -> S2SummarizingStrip(board)
            S2Mode.ALL_DONE -> S2AllDoneStrip(board)
            S2Mode.FAST, S2Mode.FULL, S2Mode.WAITING, S2Mode.ALERT -> S2ActiveStrip(board, mode, workOf)
        }
    }

    if (showDetail) {
        OrchV2DetailDialog(
            board = board,
            onCloseTask = onCloseTask,
            onCancelTask = onCancelTask,
            onDismiss = { showDetail = false },
        )
    }
}

@Composable
private fun S2IdleStrip(board: OrchV2BoardUi) {
    val busy = board.mainBusy
    val phaseText = board.mainPhase.ifBlank { "요청 처리 중…" }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SessionBadgeIcon(if (busy) SessionBadgeKind.WORKING else SessionBadgeKind.IDLE)
        Text(
            text = if (busy) phaseText else "대기 중",
            fontSize = 11.5.sp,
            color = if (busy) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "현황",
            fontSize = 10.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun S2SummarizingStrip(board: OrchV2BoardUi) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            modifier = Modifier.width(126.dp),
            shape = RoundedCornerShape(8.dp),
            color = StatusBlue.copy(alpha = 0.10f),
            border = BorderStroke(1.dp, StatusBlue.copy(alpha = 0.40f)),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    SessionBadgeIcon(SessionBadgeKind.WORKING)
                    StatusChip(
                        text = "답변 정리 중",
                        fg = StatusBlue,
                        bg = StatusBlue.copy(alpha = 0.14f),
                    )
                }
                Text(
                    text = board.mainPhase.ifBlank { "최종 답변 작성 중…" },
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            board.lanes.forEach { lane ->
                Surface(
                    shape = RoundedCornerShape(99.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        SessionBadgeIcon(SessionBadgeKind.DONE_NEW)
                        Text(
                            text = lane.title.ifBlank { lane.id },
                            fontSize = 10.5.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun S2AllDoneStrip(board: OrchV2BoardUi) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            modifier = Modifier.width(114.dp),
            shape = RoundedCornerShape(8.dp),
            color = StatusGreen.copy(alpha = 0.10f),
            border = BorderStroke(1.dp, StatusGreen.copy(alpha = 0.35f)),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    SessionBadgeIcon(SessionBadgeKind.DONE_NEW)
                    StatusChip(
                        text = "완료",
                        fg = StatusGreen,
                        bg = StatusGreen.copy(alpha = 0.14f),
                    )
                }
                Text(
                    text = "작업 ${board.lanes.size}건 완료",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            board.lanes.forEach { lane ->
                Surface(
                    shape = RoundedCornerShape(99.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        SessionBadgeIcon(SessionBadgeKind.DONE_NEW)
                        Text(
                            text = lane.title.ifBlank { lane.id },
                            fontSize = 10.5.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun S2ActiveStrip(board: OrchV2BoardUi, mode: S2Mode, workOf: (String) -> WorkStat?) {
    val leftBg = when (mode) {
        S2Mode.WAITING -> StatusAmber.copy(alpha = 0.10f)
        S2Mode.ALERT -> StatusRed.copy(alpha = 0.10f)
        else -> MaterialTheme.colorScheme.surfaceContainer
    }
    val leftBorder = when (mode) {
        S2Mode.WAITING -> StatusAmber.copy(alpha = 0.45f)
        S2Mode.ALERT -> StatusRed.copy(alpha = 0.45f)
        else -> MaterialTheme.colorScheme.outlineVariant
    }
    val (modeLabel, modeFg, modeBg) = when (mode) {
        S2Mode.FAST -> Triple("단일 작업", StatusBlue, StatusBlue.copy(alpha = 0.14f))
        S2Mode.WAITING -> Triple("확인 필요", StatusAmber, StatusAmber.copy(alpha = 0.16f))
        S2Mode.ALERT -> Triple("문제 발생", StatusRed, StatusRed.copy(alpha = 0.16f))
        else -> Triple("병렬 작업", MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primaryContainer)
    }

    val running = board.lanes.count { it.stateName == "RUNNING" }
    val line1 = when (mode) {
        S2Mode.FAST -> roundProgressText(board) ?: "진행 중"
        S2Mode.WAITING -> {
            val escalated = board.contracts.count { it.changeRequestCount >= 2 }
            if (escalated > 0) "규칙 변경 확인 ($escalated)" else "답변·승인 대기"
        }
        S2Mode.ALERT -> {
            "실패 ${board.lanes.count { it.stateName == "FAILED" }}"
        }
        else -> if (board.contracts.isNotEmpty()) {
            "공유 규칙 ${board.contracts.size}건"
        } else {
            roundProgressText(board) ?: "진행 $running/${board.lanes.size}"
        }
    }

    val line2 = when {
        board.activeMergeTaskId != null -> {
            val q = board.mergeQueueTaskIds.size
            if (q > 0) "결과 반영 중 (+$q)" else "결과 반영 중"
        }
        board.mergeQueueTaskIds.isNotEmpty() -> "반영 대기 ${board.mergeQueueTaskIds.size}건"
        mode == S2Mode.WAITING -> {
            val cnt = board.lanes.count { it.stateName == "WAITING_USER" || it.stateName == "WAITING_APPROVAL" }
            "대기 ${cnt}건 · 눌러서 확인"
        }
        mode == S2Mode.FULL && board.contracts.isNotEmpty() -> roundProgressText(board) ?: "진행 $running/${board.lanes.size}"
        else -> null
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            modifier = Modifier.width(114.dp),
            shape = RoundedCornerShape(8.dp),
            color = leftBg,
            border = BorderStroke(1.dp, leftBorder),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                StatusChip(text = modeLabel, fg = modeFg, bg = modeBg)
                Text(
                    text = line1,
                    fontSize = 10.sp,
                    color = when (mode) {
                        S2Mode.WAITING -> StatusAmber
                        S2Mode.ALERT -> StatusRed
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (line2 != null) {
                    Text(
                        text = line2,
                        fontSize = 10.sp,
                        color = if (board.activeMergeTaskId != null) StatusBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .heightIn(max = 82.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            board.lanes.forEach { lane ->
                S2LaneRow(lane, workOf)
            }
        }
    }
}

/** 워커 줄의 시간·토큰. 1초마다 이 글만 다시 그림 */
@Composable
private fun LaneWork(work: () -> WorkStat?) {
    val label = rememberWorkLabel(work) ?: return
    Text(
        text = "· $label",
        fontSize = 9.5.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun S2LaneRow(lane: OrchV2LaneUi, workOf: (String) -> WorkStat?) {
    val vis = laneVisual(lane)
    val col = vis.color
    val highlight = vis.highlight
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            width = if (highlight) 1.dp else 0.5.dp,
            color = if (highlight) col.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SessionBadgeIcon(vis.badge)
            // 한 줄에 다 들어가지 않으면 시간·토큰이 제목 아래로 내려감
            FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = lane.title.ifBlank { lane.id },
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                LaneWork { workOf(lane.id) }
            }
            Box(
                modifier = Modifier
                    .width(32.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                if (vis.ratio > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(vis.ratio.coerceIn(0.08f, 1f))
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(2.dp))
                            .background(col),
                    )
                }
            }
            Text(
                text = vis.statusText,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Medium,
                color = col,
                maxLines = 1,
            )
        }
    }
}

private data class LaneVisual(
    val badge: SessionBadgeKind,
    val statusText: String,
    val color: Color,
    val ratio: Float,
    val highlight: Boolean,
)

private fun laneVisual(lane: OrchV2LaneUi): LaneVisual {
    if (lane.isMerging) {
        return LaneVisual(SessionBadgeKind.DONE_NEW, "반영 중", StatusGreen, 1f, true)
    }
    return when (lane.stateName) {
        "RUNNING" -> {
            val r = if (lane.budgetTokens > 0L && lane.spentTokens > 0L) {
                (lane.spentTokens.toFloat() / lane.budgetTokens.toFloat()).coerceIn(0.25f, 0.92f)
            } else {
                0.55f
            }
            LaneVisual(SessionBadgeKind.WORKING, "진행 중", StatusBlue, r, true)
        }
        "DONE" -> LaneVisual(SessionBadgeKind.DONE_NEW, "완료", StatusGreen, 1f, false)
        "WAITING_USER" -> LaneVisual(SessionBadgeKind.QUESTION, "답변 대기", StatusAmber, 0.5f, true)
        "WAITING_APPROVAL" -> LaneVisual(SessionBadgeKind.QUESTION, "승인 대기", StatusAmber, 0.5f, true)
        "RETRYING" -> LaneVisual(laneBadgeKind(lane.stateName), "재시도 ${lane.attempts}/${lane.maxAttempts}", StatusBlue, 0.5f, true)
        "FAILED" -> LaneVisual(SessionBadgeKind.ERROR, "실패", StatusRed, 1f, true)
        "QUEUED" -> LaneVisual(SessionBadgeKind.IDLE, "대기", StatusIdle, 0.14f, false)
        else -> LaneVisual(SessionBadgeKind.IDLE, lane.stateName, StatusIdle, 0f, false)
    }
}

@Composable
private fun OrchV2DetailDialog(
    board: OrchV2BoardUi,
    onCloseTask: (String) -> Unit,
    onCancelTask: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val hasMergeActivity = board.activeMergeTaskId != null || board.mergeQueueTaskIds.isNotEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("작업 현황", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                if (board.lanes.isNotEmpty()) {
                    StatusChip(
                        text = if (board.isFullTrack) "병렬" else "단일",
                        fg = MaterialTheme.colorScheme.onSecondaryContainer,
                        bg = MaterialTheme.colorScheme.secondaryContainer,
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // 1. 작업 목록
                Text(
                    text = if (board.lanes.isEmpty()) "진행 작업" else "진행 작업 (${board.lanes.size}건)",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (board.lanes.isEmpty()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Text(
                            text = "열린 작업 없음",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                } else {
                    board.lanes.forEach { lane ->
                        val vis = laneVisual(lane)
                        val metaParts = buildList {
                            if (lane.spentTokens > 0L) add("토큰 ${formatTokens(lane.spentTokens)}")
                            if (lane.attempts > 0) add("재시도 ${lane.attempts}/${lane.maxAttempts}")
                            if (lane.unreadInbox > 0) add("새 전달 ${lane.unreadInbox}건")
                        }
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(
                                width = 1.dp,
                                color = if (vis.highlight) vis.color.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outlineVariant,
                            ),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        SessionBadgeIcon(vis.badge)
                                        Text(
                                            text = "${lane.id} · ${lane.title.ifBlank { "작업" }}",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = vis.statusText,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = vis.color,
                                    )
                                }
                                if (metaParts.isNotEmpty()) {
                                    Text(
                                        text = metaParts.joinToString(" · "),
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (lane.contractId != null) {
                                    Text(
                                        text = "공유 규칙: ${lane.contractId}",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                if (lane.pendingStep != null) {
                                    Text(
                                        text = "승인 대기: ${lane.pendingStep}",
                                        fontSize = 11.sp,
                                        color = StatusAmber,
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    val canClose = lane.stateName == "WAITING_USER" || lane.stateName == "DONE" || lane.stateName == "FAILED"
                                    if (canClose) {
                                        TextButton(onClick = { onCloseTask(lane.id) }) {
                                            Text("닫기", fontSize = 11.5.sp)
                                        }
                                    } else {
                                        TextButton(onClick = { onCancelTask(lane.id) }) {
                                            Text("취소", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.error)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 2. 공유 규칙 (있을 때만 표시)
                if (board.contracts.isNotEmpty()) {
                    Text(
                        text = "공유 규칙 (${board.contracts.size}건)",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    board.contracts.forEach { c ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = "${c.id} (v${c.version})",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                val linked = c.affectedTaskIds.ifEmpty { setOf("-") }.joinToString(", ")
                                val changeNote = if (c.changeRequestCount > 0) " · 수정 요청 ${c.changeRequestCount}회" else ""
                                Text(
                                    text = "연결 작업: $linked$changeNote",
                                    fontSize = 11.sp,
                                    color = if (c.changeRequestCount >= 2) StatusAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                // 3. 결과 반영 순서 (진행/대기가 있을 때만 표시)
                if (hasMergeActivity) {
                    Text(
                        text = "결과 반영 순서",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            if (board.activeMergeTaskId != null) {
                                Text(
                                    text = "반영 중: ${board.activeMergeTaskId}",
                                    fontSize = 11.5.sp,
                                    color = StatusBlue,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                            if (board.mergeQueueTaskIds.isNotEmpty()) {
                                Text(
                                    text = "대기: ${board.mergeQueueTaskIds.joinToString(" → ")}",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                // 4. 오류가 있거나 처리 이력이 있을 때만 간단히 표시
                if (board.mainErrors > 0 || board.mainCalls > 0) {
                    val summary = buildString {
                        if (board.mainCalls > 0) append("처리 ${board.mainCalls}회")
                        if (board.mainErrors > 0) {
                            if (isNotEmpty()) append(" · ")
                            append("오류 ${board.mainErrors}건")
                        }
                    }
                    Text(
                        text = summary,
                        fontSize = 11.sp,
                        color = if (board.mainErrors > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("닫기") }
        },
    )
}

private fun formatTokens(n: Long): String = when {
    n >= 1_000_000L -> "${"%.1f".format(n / 1_000_000.0)}M"
    n >= 1_000L -> "${"%.1f".format(n / 1_000.0)}K"
    else -> n.toString()
}
