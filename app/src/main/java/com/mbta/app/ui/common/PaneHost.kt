package com.mbta.app.ui.common

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mbta.app.model.AgentSession
import com.mbta.app.model.AiConnection
import com.mbta.app.model.SplitMode

/** 단일·세로 분할·가로 분할 화면에서 대화 창 배치를 한 곳에서 처리 */
@Composable
internal fun PaneHost(
    splitMode: SplitMode,
    primarySession: AgentSession,
    primaryConn: AiConnection?,
    secondarySession: AgentSession?,
    secondaryConn: AiConnection?,
    focusedPane: Int,
    pane: @Composable (
        session: AgentSession,
        connection: AiConnection?,
        paneIndex: Int,
        isFocused: Boolean,
        showFocusBorder: Boolean,
        modifier: Modifier
    ) -> Unit
) {
    val second = secondarySession ?: primarySession
    when (splitMode) {
        SplitMode.SINGLE -> {
            pane(primarySession, primaryConn, 0, true, false, Modifier.fillMaxSize())
        }
        SplitMode.SPLIT_VERTICAL -> {
            Column(modifier = Modifier.fillMaxSize()) {
                pane(primarySession, primaryConn, 0, focusedPane == 0, true, Modifier.fillMaxWidth().weight(1f))
                HorizontalDivider(thickness = 2.dp, color = MaterialTheme.colorScheme.outline)
                pane(second, secondaryConn, 1, focusedPane == 1, true, Modifier.fillMaxWidth().weight(1f))
            }
        }
        SplitMode.SPLIT_HORIZONTAL -> {
            Row(modifier = Modifier.fillMaxSize()) {
                pane(primarySession, primaryConn, 0, focusedPane == 0, true, Modifier.fillMaxSize().weight(1f))
                VerticalDivider(thickness = 2.dp, color = MaterialTheme.colorScheme.outline)
                pane(second, secondaryConn, 1, focusedPane == 1, true, Modifier.fillMaxSize().weight(1f))
            }
        }
    }
}
