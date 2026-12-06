package com.mbta.app.ui

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.zIndex

/**
 * LazyRow·LazyColumn 항목을 길게 눌러 끌어 순서를 바꿈.
 * 목록에는 [reorderContainer], 각 항목에는 [reorderItem] 을 붙인다. key 가 String 인 항목만 옮길 수 있음.
 */
internal class DragReorderState(
    private val listState: LazyListState,
    private val canMove: (Any) -> Boolean,
    private val onMove: (String, String) -> Unit
) {
    var draggingKey by mutableStateOf<Any?>(null)
        private set
    private var startOffset = 0
    private var dragged by mutableFloatStateOf(0f)
    private var totalDistance = 0f
    private var didMove = false
    /** 자리를 바꾼 뒤 화면에 반영되기 전의 배치로 다시 바꾸지 않게 함 */
    private var movedLayout: LazyListLayoutInfo? = null

    private fun draggingItem(): LazyListItemInfo? =
        listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == draggingKey }

    /** 끌고 있는 항목을 원래 자리에서 얼마나 옮겨 그릴지 */
    fun offsetOf(key: Any): Float {
        if (key != draggingKey) return 0f
        val item = draggingItem() ?: return 0f
        return startOffset + dragged - item.offset
    }

    fun start(position: Float) {
        val info = listState.layoutInfo
        val at = position + info.viewportStartOffset
        val item = info.visibleItemsInfo.firstOrNull { at >= it.offset && at < it.offset + it.size } ?: return
        if (!canMove(item.key)) return
        draggingKey = item.key
        startOffset = item.offset
        dragged = 0f
        totalDistance = 0f
        didMove = false
        movedLayout = null
    }

    fun drag(delta: Float) {
        if (draggingKey == null) return
        dragged += delta
        totalDistance += kotlin.math.abs(delta)
        swapIfPassed()
    }

    fun wasLongTapWithoutDrag(): Boolean = !didMove && totalDistance < 16f

    fun end() {
        draggingKey = null
        dragged = 0f
        totalDistance = 0f
        didMove = false
    }

    private fun swapIfPassed() {
        val info = listState.layoutInfo
        if (info === movedLayout) return
        val current = draggingItem() ?: return
        val center = startOffset + dragged + current.size / 2f
        // 상대 항목의 가운데를 지나야 바꿈 (크기가 달라도 앞뒤로 반복해서 바뀌지 않음)
        val target = info.visibleItemsInfo.firstOrNull {
            if (it.key == current.key || !canMove(it.key)) return@firstOrNull false
            val middle = it.offset + it.size / 2f
            center >= it.offset && center < it.offset + it.size &&
                if (it.index > current.index) center > middle else center < middle
        } ?: return
        val first = listState.firstVisibleItemIndex
        // 맨 앞에 보이는 항목이 바뀌면 목록이 따라 스크롤되므로 위치를 고정
        if (current.index == first || target.index == first) {
            listState.requestScrollToItem(first, listState.firstVisibleItemScrollOffset)
        }
        movedLayout = info
        didMove = true
        onMove(current.key as String, target.key as String)
    }

    /** 끌고 있는 항목이 목록 끝에 닿으면 그 방향으로 스크롤 */
    suspend fun autoScroll() {
        while (draggingKey != null) {
            withFrameNanos { }
            val current = draggingItem() ?: continue
            val info = listState.layoutInfo
            val start = startOffset + dragged
            val over = when {
                dragged > 0 -> (start + current.size - (info.viewportEndOffset - info.afterContentPadding)).coerceAtLeast(0f)
                dragged < 0 -> (start - (info.viewportStartOffset + info.beforeContentPadding)).coerceAtMost(0f)
                else -> 0f
            }
            if (over != 0f && listState.scrollBy(over.coerceIn(-24f, 24f)) != 0f) swapIfPassed()
        }
    }
}

@Composable
internal fun rememberDragReorderState(
    listState: LazyListState,
    canMove: (Any) -> Boolean,
    onMove: (String, String) -> Unit
): DragReorderState {
    val latestCanMove by rememberUpdatedState(canMove)
    val latestOnMove by rememberUpdatedState(onMove)
    val state = remember(listState) {
        DragReorderState(listState, { latestCanMove(it) }, { from, to -> latestOnMove(from, to) })
    }
    LaunchedEffect(state.draggingKey) { state.autoScroll() }
    return state
}

/** onEnd: 손을 떼거나 취소됐을 때 (순서 저장). onLongClick: 끌지 않고 길게 눌렀다 뗐을 때 */
@Composable
internal fun Modifier.reorderContainer(
    state: DragReorderState,
    orientation: Orientation,
    onEnd: () -> Unit,
    onLongClick: ((String) -> Unit)? = null
): Modifier {
    val haptic = LocalHapticFeedback.current
    val latestOnEnd by rememberUpdatedState(onEnd)
    val latestOnLongClick by rememberUpdatedState(onLongClick)
    return pointerInput(state, orientation) {
        val horizontal = orientation == Orientation.Horizontal
        detectDragGesturesAfterLongPress(
            onDragStart = { position ->
                state.start(if (horizontal) position.x else position.y)
                if (state.draggingKey != null) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            },
            onDrag = { change, amount ->
                change.consume()
                state.drag(if (horizontal) amount.x else amount.y)
            },
            onDragEnd = {
                val key = state.draggingKey as? String
                val isTap = state.wasLongTapWithoutDrag()
                if (key != null) {
                    state.end()
                    if (isTap && latestOnLongClick != null) {
                        latestOnLongClick?.invoke(key)
                    } else {
                        latestOnEnd()
                    }
                }
            },
            onDragCancel = {
                if (state.draggingKey != null) {
                    state.end()
                    latestOnEnd()
                }
            }
        )
    }
}

internal fun Modifier.reorderItem(state: DragReorderState, key: String, orientation: Orientation): Modifier =
    if (state.draggingKey != key) this
    else zIndex(1f).graphicsLayer {
        if (orientation == Orientation.Horizontal) translationX = state.offsetOf(key)
        else translationY = state.offsetOf(key)
        alpha = 0.9f
    }
