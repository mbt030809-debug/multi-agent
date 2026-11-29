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
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mbta.app.model.AgentSession
import com.mbta.app.model.AiConnection
import com.mbta.app.model.MessageRole

/** 모든 상태 아이콘의 지름 */
private val BadgeSize = 18.dp

/** 마크를 그리는 격자 크기. 아래 모든 좌표는 이 격자(배지 전체) 기준 */
private const val GRID = 24f
private const val STROKE = 3.2f

/** 선으로 긋는 부분(strokes), 채우는 부분(fills), 점(dots: x, y, 반지름) */
private class Mark(
    val strokes: List<String> = emptyList(),
    val fills: List<String> = emptyList(),
    val dots: List<Triple<Float, Float, Float>> = emptyList()
)

private val ExclaimMark = Mark(
    strokes = listOf("M12 5.8 L12 13.2"),
    dots = listOf(Triple(12f, 18.2f, 2.1f))
)
private val QuestionMark = Mark(
    strokes = listOf("M7.9 8.7 C7.9 6.4 9.7 5.1 12 5.1 C14.4 5.1 16.1 6.5 16.1 8.7 C16.1 11.4 12 11.5 12 14.2"),
    dots = listOf(Triple(12f, 18.7f, 2.1f))
)
private val CheckMark = Mark(
    strokes = listOf("M6.1 12.5 L10.3 16.7 L17.9 8.3")
)
private val SpinnerMark = Mark(
    strokes = listOf(
        "M18.09 10.37 C16.83 5.68 10.97 4.12 7.55 7.55",
        "M5.91 13.63 C7.17 18.32 13.03 19.88 16.45 16.45"
    ),
    fills = listOf(
        "M5.32 9.77 L5.65 5.06 L10.03 9.44 Z",
        "M18.68 14.23 L18.35 18.94 L13.97 14.56 Z"
    )
)

@Composable
private fun StatusIcon(description: String, background: Color, mark: Mark? = null, markColor: Color = Color.White, rotation: Float = 0f) {
    val strokes = remember(mark) { mark?.strokes.orEmpty().map { PathParser().parsePathString(it).toPath() } }
    val fills = remember(mark) { mark?.fills.orEmpty().map { PathParser().parsePathString(it).toPath() } }
    Canvas(Modifier.size(BadgeSize).semantics { contentDescription = description }) {
        drawCircle(background)
        if (mark == null) return@Canvas
        val unit = size.minDimension / GRID
        scale(unit, unit, pivot = Offset.Zero) {
            rotate(rotation, pivot = Offset(GRID / 2, GRID / 2)) {
                strokes.forEach { drawPath(it, markColor, style = Stroke(STROKE, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
                fills.forEach { drawPath(it, markColor) }
                mark.dots.forEach { (x, y, r) -> drawCircle(markColor, radius = r, center = Offset(x, y)) }
            }
        }
    }
}

/** 세션 상태 배지: 진행중(파랑 회전 화살표) / 오류(빨강 !) / 질문(노랑 ?) / 완료 미확인(초록 체크) / 확인함(검정 원) */
@Composable
internal fun SessionStatusBadge(
    sess: AgentSession,
    conn: AiConnection?,
    sending: Boolean,
    unreadDone: Boolean
) {
    val last = sess.messages.lastOrNull()
    val hasQuestion = remember(last?.id, last?.content, sending) {
        !sending && last != null && last.role == MessageRole.ASSISTANT && !last.isError &&
            detectQuestionPrompt(
                last.content,
                structuredOnly = conn?.endpointUrl?.lowercase()?.let { it.contains("/claude") || it.contains("claude.ai") } == true
            ) != null
    }
    when {
        sending -> {
            val rot by rememberInfiniteTransition(label = "spin").animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(tween(1000, easing = LinearEasing), RepeatMode.Restart),
                label = "rot"
            )
            // 화살촉이 반시계 방향이므로 반대로 회전
            StatusIcon("진행 중", Color(0xFF3B82F6), SpinnerMark, rotation = -rot)
        }
        last?.isError == true -> StatusIcon("오류", Color(0xFFEF4444), ExclaimMark)
        hasQuestion -> StatusIcon("질문", Color(0xFFFACC15), QuestionMark, markColor = Color.Black)
        unreadDone -> StatusIcon("완료", Color(0xFF22C55E), CheckMark)
        else -> StatusIcon("대기", Color.Black)
    }
}
