package com.mbta.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import com.mbta.app.data.AppPrefs
import com.mbta.app.model.TextSpacing

/** 설정에서 고른 대화 글의 줄 간격과 자간. 바꾸면 열려 있는 대화에 바로 반영됨 */
@Composable
internal fun rememberChatSpacing(): TextSpacing {
    val context = LocalContext.current
    val live by AppPrefs.chatSpacingFlow.collectAsState()
    return live ?: remember(context) { AppPrefs.getChatSpacing(context) }
}

/** 이 글 모양에 줄 간격과 자간을 입힘. 원래 값이 정해져 있지 않은 것은 그대로 둠 */
internal fun TextStyle.spaced(spacing: TextSpacing, textSize: Float): TextStyle = copy(
    lineHeight = if (lineHeight.isSp) spacing.lineHeight(lineHeight.value, textSize).sp else lineHeight,
    letterSpacing = if (letterSpacing.isSp) (letterSpacing.value + spacing.extraLetter).sp
        else if (spacing.letterStep == 0) letterSpacing else spacing.extraLetter.sp
)
