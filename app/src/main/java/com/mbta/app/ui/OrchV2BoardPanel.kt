package com.mbta.app.ui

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
)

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

private val S2Blue = Color(0xFF76A0FF)
private val S2BlueBg = Color(0xFF203056)
private val S2Green = Color(0xFF4AD692)
private val S2GreenBg = Color(0xFF183E2E)
private val S2Amber = Color(0xFFF6BA4E)
private val S2AmberBg = Color(0xFF443418)
private val S2Purple = Color(0xFFB290FF)
private val S2PurpleBg = Color(0xFF342854)
private val S2Red = Color(0xFFF47272)
private val S2RedBg = Color(0xFF481E22)
private val S2Cyan = Color(0xFF52D4E8)
private val S2CyanBg = Color(0xFF183A44)

private enum class S2Mode { IDLE, FAST, FULL, WAITING, ALERT, ALL_DONE }

private fun resolveS2Mode(board: OrchV2BoardUi): S2Mode {
    if (board.lanes.isEmpty()) return S2Mode.IDLE
    val hasAlert = board.lanes.any { it.stateName == "FAILED" || it.stateName == "RETRYING" }
    if (hasAlert) return S2Mode.ALERT
    val hasWaiting = board.lanes.any { it.stateName == "WAITING_USER" || it.stateName == "WAITING_APPROVAL" }
    if (hasWaiting) return S2Mode.WAITING
    val allDone = board.lanes.all { it.stateName == "DONE" } &&
        board.activeMergeTaskId == null &&
        board.mergeQueueTaskIds.isEmpty()
    if (allDone) return S2Mode.ALL_DONE
    return if (!board.isFullTrack && board.lanes.size == 1) S2Mode.FAST else S2Mode.FULL
}

/**
 * 오케스트레이터 v2 전용 상단 보드 (S2 · 좌우 분할 컴팩트 스트립).
 * - 대기 중: ~40dp 1줄 초슬림 바
 * - 단건 FAST / 전체 완료: ~64dp
 * - FULL 병렬 / 확인 / 재작업: 최대 ~92dp (4건 이상은 우측 레인 리스트 내부 스크롤)
 * - 보드 또는 레인 행 탭 시 계약·레인·머지 큐 상세 시트 표시
 */
@Composable
internal fun OrchV2BoardPanel(
    board: OrchV2BoardUi,
    onCloseTask: (String) -> Unit = {},
    onCancelTask: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var showDetail by remember { mutableStateOf(false) }
    val mode = resolveS2Mode(board)
    val borderColor = when (mode) {
        S2Mode.IDLE -> if (board.mainBusy) S2Blue.copy(alpha = 0.7f) else MaterialTheme.colorScheme.outlineVariant
        S2Mode.FAST, S2Mode.FULL -> S2Blue.copy(alpha = 0.7f)
        S2Mode.WAITING -> S2Amber.copy(alpha = 0.85f)
        S2Mode.ALERT -> S2Red.copy(alpha = 0.85f)
        S2Mode.ALL_DONE -> S2Green.copy(alpha = 0.8f)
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
            S2Mode.ALL_DONE -> S2AllDoneStrip(board)
            S2Mode.FAST, S2Mode.FULL, S2Mode.WAITING, S2Mode.ALERT -> S2ActiveStrip(board, mode)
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
    val phaseText = board.mainPhase.ifBlank { "브리지 전송·응답 대기 중…" }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SessionBadgeIcon(if (busy) SessionBadgeKind.WORKING else SessionBadgeKind.IDLE)
        Text(
            text = if (busy) phaseText else "대기 중 · 트랙 자동(FAST/FULL) · 게이트·머지큐 준비",
            fontSize = 11.sp,
            color = if (busy) S2Blue else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "상세 ▼",
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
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
            modifier = Modifier.width(126.dp),
            shape = RoundedCornerShape(8.dp),
            color = S2GreenBg.copy(alpha = 0.7f),
            border = BorderStroke(1.dp, S2Green.copy(alpha = 0.5f)),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    SessionBadgeIcon(SessionBadgeKind.DONE_NEW)
                    S2Chip(
                        text = if (board.isFullTrack) "완료 · FULL" else "완료 · FAST",
                        fg = S2Green,
                        bg = Color(0xFF122E24),
                    )
                }
                val contractInfo = if (board.contracts.isNotEmpty()) "계약 ${board.contracts.size}✓ · " else ""
                Text(
                    text = "${contractInfo}레인 ${board.lanes.size}/${board.lanes.size}",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurface,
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
                    border = BorderStroke(1.dp, S2Green.copy(alpha = 0.55f)),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        SessionBadgeIcon(SessionBadgeKind.DONE_NEW)
                        Text(
                            text = "${lane.id} ${lane.title}",
                            fontSize = 10.sp,
                            color = S2Green,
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
private fun S2ActiveStrip(board: OrchV2BoardUi, mode: S2Mode) {
    val leftBg = when (mode) {
        S2Mode.WAITING -> S2AmberBg.copy(alpha = 0.65f)
        S2Mode.ALERT -> S2RedBg.copy(alpha = 0.65f)
        else -> MaterialTheme.colorScheme.surfaceContainer
    }
    val leftBorder = when (mode) {
        S2Mode.WAITING -> S2Amber.copy(alpha = 0.6f)
        S2Mode.ALERT -> S2Red.copy(alpha = 0.6f)
        else -> MaterialTheme.colorScheme.outlineVariant
    }
    val trackPrefix = if (board.isFullTrack) "FULL" else "FAST"
    val (trackLabel, trackFg, trackBg) = when (mode) {
        S2Mode.FAST -> Triple("FAST · Track A", S2Cyan, S2CyanBg)
        S2Mode.WAITING -> Triple("$trackPrefix · 확인 필요", S2Amber, Color(0xFF2E2412))
        S2Mode.ALERT -> Triple("$trackPrefix · 재작업", S2Red, Color(0xFF30161A))
        else -> Triple("FULL · Track B", S2Purple, S2PurpleBg)
    }

    val line1 = when (mode) {
        S2Mode.FAST -> "계약 생략 · 직통 게이트"
        S2Mode.WAITING -> {
            val escalated = board.contracts.count { it.changeRequestCount >= 2 }
            if (escalated > 0) "계약 변경 2회($escalated)" else "승인·답변 대기"
        }
        S2Mode.ALERT -> {
            val retries = board.lanes.count { it.stateName == "RETRYING" }
            val fails = board.lanes.count { it.stateName == "FAILED" }
            buildString {
                if (retries > 0) append("재시도 $retries")
                if (retries > 0 && fails > 0) append(" · ")
                if (fails > 0) append("실패 $fails")
            }
        }
        else -> if (board.contracts.isNotEmpty()) "계약 ${board.contracts.size}건 동결 ✓" else "계약 대기 · 자동"
    }

    val line2 = when {
        board.activeMergeTaskId != null -> {
            val q = board.mergeQueueTaskIds.size
            if (q > 0) "머지: ${board.activeMergeTaskId} (+$q)" else "머지: ${board.activeMergeTaskId} 진행"
        }
        board.mergeQueueTaskIds.isNotEmpty() -> "머지큐 대기 ${board.mergeQueueTaskIds.size}건"
        mode == S2Mode.FAST -> null
        mode == S2Mode.WAITING -> {
            val cnt = board.lanes.count { it.stateName == "WAITING_USER" || it.stateName == "WAITING_APPROVAL" }
            "대기 레인 ${cnt}건 · 탭 확인"
        }
        else -> {
            val running = board.lanes.count { it.stateName == "RUNNING" }
            "활성 레인 $running/${board.lanes.size}"
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            modifier = Modifier.width(126.dp),
            shape = RoundedCornerShape(8.dp),
            color = leftBg,
            border = BorderStroke(1.dp, leftBorder),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                S2Chip(text = trackLabel, fg = trackFg, bg = trackBg)
                Text(
                    text = line1,
                    fontSize = 10.sp,
                    color = when (mode) {
                        S2Mode.WAITING -> S2Amber
                        S2Mode.ALERT -> S2Red
                        S2Mode.FAST -> MaterialTheme.colorScheme.onSurfaceVariant
                        else -> if (board.contracts.isNotEmpty()) S2Green else MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (line2 != null) {
                    Text(
                        text = line2,
                        fontSize = 10.sp,
                        color = if (board.activeMergeTaskId != null) S2Blue else MaterialTheme.colorScheme.onSurfaceVariant,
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
                S2LaneRow(lane)
            }
        }
    }
}

@Composable
private fun S2LaneRow(lane: OrchV2LaneUi) {
    val vis = laneVisual(lane)
    val col = vis.color
    val highlight = vis.highlight
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(
            width = if (highlight) 1.dp else 0.5.dp,
            color = if (highlight) col.copy(alpha = 0.75f) else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 7.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SessionBadgeIcon(vis.badge)
            Text(
                text = "${lane.id} ${lane.title}",
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .width(38.dp)
                    .height(5.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLowest),
            ) {
                if (vis.ratio > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(vis.ratio.coerceIn(0.08f, 1f))
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(3.dp))
                            .background(col),
                    )
                }
            }
            Text(
                text = vis.statusText,
                fontSize = 9.sp,
                fontWeight = FontWeight.SemiBold,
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
        return LaneVisual(SessionBadgeKind.DONE_NEW, "MERGING", S2Green, 1f, true)
    }
    return when (lane.stateName) {
        "RUNNING" -> {
            val r = if (lane.budgetTokens > 0L && lane.spentTokens > 0L) {
                (lane.spentTokens.toFloat() / lane.budgetTokens.toFloat()).coerceIn(0.25f, 0.92f)
            } else {
                0.55f
            }
            val tok = if (lane.spentTokens >= 1000L) "·${lane.spentTokens / 1000}K" else ""
            LaneVisual(SessionBadgeKind.WORKING, "RUN$tok", S2Blue, r, true)
        }
        "DONE" -> LaneVisual(SessionBadgeKind.DONE_NEW, "DONE", S2Green, 1f, false)
        "WAITING_USER" -> LaneVisual(SessionBadgeKind.QUESTION, "WAIT USER", S2Amber, 0.5f, true)
        "WAITING_APPROVAL" -> LaneVisual(SessionBadgeKind.QUESTION, "APPROVAL", S2Amber, 0.5f, true)
        "RETRYING" -> LaneVisual(SessionBadgeKind.ERROR, "RETRY ${lane.attempts}/${lane.maxAttempts}", S2Amber, 0.5f, true)
        "FAILED" -> LaneVisual(SessionBadgeKind.ERROR, "FAILED", S2Red, 1f, true)
        "QUEUED" -> LaneVisual(SessionBadgeKind.IDLE, "QUEUED", S2Amber, 0.14f, false)
        else -> LaneVisual(SessionBadgeKind.IDLE, lane.stateName, Color.Gray, 0f, false)
    }
}

@Composable
private fun S2Chip(text: String, fg: Color, bg: Color) {
    Surface(
        shape = RoundedCornerShape(99.dp),
        color = bg,
    ) {
        Text(
            text = text,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun OrchV2DetailDialog(
    board: OrchV2BoardUi,
    onCloseTask: (String) -> Unit,
    onCancelTask: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("파이프라인 현황", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                S2Chip(
                    text = if (board.isFullTrack) "FULL" else "FAST",
                    fg = if (board.isFullTrack) S2Purple else S2Cyan,
                    bg = if (board.isFullTrack) S2PurpleBg else S2CyanBg,
                )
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
                // 1. 동결 계약
                Text("동결 계약 (ContractRegistry)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = S2Purple)
                if (board.contracts.isEmpty()) {
                    Text("등록된 동결 계약 없음 (FAST 트랙 또는 대기 중)", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    board.contracts.forEach { c ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, S2Purple.copy(alpha = 0.45f)),
                        ) {
                            Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("${c.id} · v${c.version} (#${c.hash.take(8)})", fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                Text(
                                    text = "영향 레인: ${c.affectedTaskIds.ifEmpty { setOf("-") }.joinToString(", ")} · 변경 요청 ${c.changeRequestCount}회",
                                    fontSize = 10.sp,
                                    color = if (c.changeRequestCount >= 2) S2Amber else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                // 2. 레인 작업 상세
                Text("레인 작업 (TaskBoard · ${board.lanes.size}건)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = S2Blue)
                if (board.lanes.isEmpty()) {
                    Text("열린 작업이 없습니다. 폴더 메인에 메시지를 보내면 자동으로 트랙을 판정합니다.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    board.lanes.forEach { lane ->
                        val vis = laneVisual(lane)
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, if (vis.highlight) vis.color.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
                                            text = "${lane.id} ${lane.title}",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(vis.statusText, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = vis.color)
                                }
                                Text(
                                    text = "${lane.trackName} · gen ${lane.generation} · 시도 ${lane.attempts}/${lane.maxAttempts} · 토큰 ${formatTokens(lane.spentTokens)}/${formatTokens(lane.budgetTokens)} · 미독 ${lane.unreadInbox}",
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (lane.contractId != null) {
                                    Text(
                                        text = "계약: ${lane.contractId} (${lane.contractHash?.take(8) ?: "-"})",
                                        fontSize = 10.sp,
                                        color = S2Purple,
                                    )
                                }
                                if (lane.pendingStep != null) {
                                    Text(
                                        text = "승인 대기 단계: ${lane.pendingStep}",
                                        fontSize = 10.sp,
                                        color = S2Amber,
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
                                            Text("닫기", fontSize = 11.sp)
                                        }
                                    } else {
                                        TextButton(onClick = { onCancelTask(lane.id) }) {
                                            Text("취소", fontSize = 11.sp, color = S2Red)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 3. 게이트 & 직렬 머지 큐
                Text("게이트 & 직렬 머지 큐 (FIFO)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = S2Green)
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "실행 중 머지: ${board.activeMergeTaskId ?: "없음"}",
                            fontSize = 11.sp,
                            color = if (board.activeMergeTaskId != null) S2Blue else MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "FIFO 대기열: ${board.mergeQueueTaskIds.ifEmpty { listOf("비어 있음") }.joinToString(" → ")}",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "메인 호출 ${board.mainCalls}회 · 오류 ${board.mainErrors}회",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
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
