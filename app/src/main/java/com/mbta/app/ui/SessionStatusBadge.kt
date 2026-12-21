package com.mbta.app.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mbta.app.model.AgentSession
import com.mbta.app.model.AiConnection
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.MessageRole
import com.mbta.app.ui.common.AppStatusColors

/** 모든 상태 마크가 차지하는 칸 */
private val BadgeSize = 12.dp

/** 마크를 그리는 격자 크기. 아래 모든 좌표는 이 격자 기준이며 마크는 칸을 거의 가득 채움 */
private const val GRID = 24f
private const val STROKE = 4f

/** 선으로 긋는 부분(strokes), 채우는 부분(fills), 점(dots: x, y, 반지름), 바운딩 박스 중심 보정(offsetX/Y) */
private class Mark(
    val strokes: List<String> = emptyList(),
    val fills: List<String> = emptyList(),
    val dots: List<Triple<Float, Float, Float>> = emptyList(),
    val strokeWidth: Float = STROKE,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
)

private val ExclaimMark = Mark(
    strokes = listOf("M12 4.2 L12 12.8"),
    dots = listOf(Triple(12f, 20.2f, 3.2f)),
    // 폭이 좁은 모양이라 다른 마크와 비슷한 무게로 보이도록 더 굵게
    strokeWidth = 5.8f,
    offsetY = 0.35f,
)
private val QuestionMark = Mark(
    strokes = listOf("M6 7.8 C6 4.4 8.6 2.6 12 2.6 C15.5 2.6 18.1 4.6 18.1 7.8 C18.1 11.8 12 11.7 12 15.4"),
    dots = listOf(Triple(12f, 21f, 2.6f)),
    offsetX = 0.05f,
    offsetY = 0.10f,
)
private val CheckMark = Mark(
    strokes = listOf("M3.4 12.8 L9.2 18.6 L20.6 6"),
    offsetY = 0.30f,
)
private val SpinnerMark = Mark(
    strokes = listOf(
        "M19.73 9.93 C18.18 4.16 11.09 2.06 6.65 6.05",
        "M4.27 14.07 C5.82 19.84 12.91 21.94 17.35 17.95"
    ),
    fills = listOf(
        "M3.76 8.66 L4.52 2.72 L9.74 8.52 Z",
        "M20.24 15.34 L19.48 21.28 L14.26 15.48 Z"
    )
)
/** 확인을 마치고 쉬는 세션: 초승달 */
private val MoonMark = Mark(
    fills = listOf("M13.6 2.4 C7.6 3 3 7.8 3 13.4 C3 18.4 7.2 22 12.4 22 C16.6 22 20.2 19.6 21.6 15.8 C15.2 17.8 9.8 13.6 10.2 8.2 C10.4 5.8 11.6 3.8 13.6 2.4 Z"),
    offsetX = 0.30f,
    offsetY = 0.20f,
)

@Composable
private fun StatusIcon(description: String, color: Color, mark: Mark, rotation: Float = 0f) {
    val strokes = remember(mark) { mark.strokes.map { PathParser().parsePathString(it).toPath() } }
    val fills = remember(mark) { mark.fills.map { PathParser().parsePathString(it).toPath() } }
    Canvas(Modifier.size(BadgeSize).semantics { contentDescription = description }) {
        val unit = size.minDimension / GRID
        scale(unit, unit, pivot = Offset.Zero) {
            rotate(rotation, pivot = Offset(GRID / 2, GRID / 2)) {
                translate(left = -mark.offsetX, top = -mark.offsetY) {
                    strokes.forEach { drawPath(it, color, style = Stroke(mark.strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
                    fills.forEach { drawPath(it, color) }
                    mark.dots.forEach { (x, y, r) -> drawCircle(color, radius = r, center = Offset(x, y)) }
                }
            }
        }
    }
}

internal fun isBackgroundProgressMessage(msg: ChatMessage?): Boolean =
    msg != null &&
        msg.role == MessageRole.ASSISTANT &&
        !msg.isError &&
        msg.content.contains("⏳ 작업 진행 로그:")

internal fun isSessionWorking(sess: AgentSession, sending: Boolean): Boolean {
    val last = sess.messages.lastOrNull()
    return sending ||
        (last != null && com.mbta.app.model.InterruptedMessages.isChecking(last)) ||
        isBackgroundProgressMessage(last)
}

internal fun hasPendingQuestion(sess: AgentSession, isWorking: Boolean, webQuestion: Boolean): Boolean {
    if (webQuestion) return true
    if (isWorking) return false
    val last = sess.messages.lastOrNull() ?: return false
    if (QuestionDismissals.contains(last.id)) return false
    if (last.role != MessageRole.ASSISTANT || last.isError) return false
    // 알림과 같은 판정: <<ASK>>·A2UI 질문 (웹 질문 카드는 webQuestion 신호)
    return com.mbta.app.chat.questionSignalOf(last.content) != null
}

/** 세션 상태 마크(배경 없이 색을 마크에 넣음): 진행중(파랑 회전 화살표) / 오류(빨강 !) / 질문(주황 ?) / 완료 미확인(초록 체크) / 확인함(회색 초승달) */
@Composable
internal fun SessionStatusBadge(
    sess: AgentSession,
    conn: AiConnection?,
    sending: Boolean,
    unreadDone: Boolean,
    webQuestion: Boolean = false
) {
    val last = sess.messages.lastOrNull()
    val isWorking = isSessionWorking(sess, sending)
    QuestionDismissals.load(androidx.compose.ui.platform.LocalContext.current)
    // '무시'한 질문은 ? 표시도 내림
    val ignored = last != null && QuestionDismissals.contains(last.id)
    val hasQuestion = remember(last?.id, last?.content, isWorking, ignored, webQuestion) {
        hasPendingQuestion(sess, isWorking, webQuestion)
    }
    SessionBadgeIcon(sessionBadgeKind(isWorking, LimitedConnections.has(sess.connectionId), hasQuestion, unreadDone))
}

/** 세션·오케 공통 상태 마크: 진행중(회전 화살표) / 오류(!) / 질문(?) / 완료(v) / 대기(달) */
@Composable
internal fun SessionBadgeIcon(kind: SessionBadgeKind) {
    when (kind) {
        SessionBadgeKind.WORKING -> {
            val rot by rememberInfiniteTransition(label = "spin").animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(tween(1000, easing = LinearEasing), RepeatMode.Restart),
                label = "rot"
            )
            // 화살촉이 반시계 방향이므로 반대로 회전
            StatusIcon("진행 중", AppStatusColors.Running, SpinnerMark, rotation = -rot)
        }
        SessionBadgeKind.ERROR -> StatusIcon("한도 소진", AppStatusColors.Error, ExclaimMark)
        SessionBadgeKind.QUESTION -> StatusIcon("질문", AppStatusColors.Warning, QuestionMark)
        SessionBadgeKind.DONE_NEW -> StatusIcon("완료(새 결과)", AppStatusColors.Success, CheckMark)
        SessionBadgeKind.IDLE -> StatusIcon("확인함·대기", AppStatusColors.Idle, MoonMark)
    }
}

/** 오케 폴더 탭 전용 상태 마크: 일반 세션 탭과 동일하게 스피너 / ! / ? / v / 달 표시 */
@Composable
internal fun OrchFolderStatusBadge(
    folderMain: AgentSession?,
    sending: Boolean,
    unreadDone: Boolean,
    webQuestion: Boolean,
    v2Working: Boolean = false,
    v2Question: Boolean = false,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    QuestionDismissals.load(context)
    val last = folderMain?.messages?.lastOrNull()
    val isWorking = v2Working || (folderMain != null && isSessionWorking(folderMain, sending))
    val limitHit = folderMain != null && LimitedConnections.has(folderMain.connectionId)
    val ignored = last != null && QuestionDismissals.contains(last.id)
    val hasQuestion = v2Question || (folderMain != null && !ignored && hasPendingQuestion(folderMain, isWorking, webQuestion))
    SessionBadgeIcon(sessionBadgeKind(isWorking, limitHit, hasQuestion, unreadDone))
}

/**
 * 폴더 그룹 왼쪽 상태 배지: 하위 세션 중 대기(달)를 제외한 활성 상태 색상을 원으로 분할 표시.
 * - 활성 없음: 미표시 / 1개: 단색 원 / 2개(?·!): 반반 원 / 3개(작업중·?·!): 3등분 원
 */
@Composable
internal fun FolderStatusBadge(
    sessions: List<AgentSession>,
    sendingMap: Map<String, Boolean>,
    unreadDoneSessions: Map<String, Boolean>,
    webQuestionMap: Map<String, String>
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    QuestionDismissals.load(context)
    val colors = remember(sessions, sendingMap.toMap(), unreadDoneSessions.toMap(), webQuestionMap.keys.toSet(), LimitedConnections.ids.keys.toSet()) {
        val kinds = sessions.map { sess ->
            val last = sess.messages.lastOrNull()
            val isWorking = isSessionWorking(sess, sendingMap[sess.id] == true)
            val hasQ = hasPendingQuestion(sess, isWorking, sess.id in webQuestionMap)
            sessionBadgeKind(isWorking, LimitedConnections.has(sess.connectionId), hasQ, unreadDoneSessions[sess.id] == true)
        }
        // 작업 중: 파랑 · 질문: 노랑 · 오류: 빨강 · 완료 미읽음: 초록 (작업 중이 있으면 초록은 올리지 않음)
        folderGroupKinds(kinds).mapNotNull { k ->
            when (k) {
                SessionBadgeKind.WORKING -> AppStatusColors.Running
                SessionBadgeKind.QUESTION -> AppStatusColors.Warning
                SessionBadgeKind.ERROR -> AppStatusColors.Error
                SessionBadgeKind.DONE_NEW -> AppStatusColors.Success
                SessionBadgeKind.IDLE -> null
            }
        }
    }
    if (colors.isEmpty()) return
    androidx.compose.foundation.Canvas(modifier = Modifier.size(11.dp)) {
        if (colors.size == 1) {
            drawCircle(color = colors[0])
        } else {
            val sweep = 360f / colors.size
            colors.forEachIndexed { idx, color ->
                drawArc(
                    color = color,
                    startAngle = -90f + idx * sweep,
                    sweepAngle = sweep,
                    useCenter = true
                )
            }
        }
    }
}
