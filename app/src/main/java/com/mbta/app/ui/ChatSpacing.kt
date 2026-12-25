package com.mbta.app.ui

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ProvideTextStyle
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

/** 이 글 모양에 줄 간격과 자간을 입힘. [fontScale] 은 대화 글자의 확대. 줄 높이가 정해져 있지 않으면 그대로 둠 */
internal fun TextStyle.spaced(spacing: TextSpacing, textSize: Float, fontScale: Float): TextStyle = copy(
    lineHeight = if (lineHeight.isSp) spacing.lineHeight(lineHeight.value, textSize, fontScale).sp else lineHeight,
    letterSpacing = spacing.letterSpacing(if (letterSpacing.isSp) letterSpacing.value else 0f, fontScale).sp
)

/** 줄 간격 설정은 따르지 않지만 글자와 함께 확대되는 글(코드 상자, A2UI 카드, 접힌 로그 등)의 줄 높이와 자간을 확대에 맞춤 */
@Composable
internal fun ZoomedText(fontScale: Float, content: @Composable () -> Unit) =
    ProvideTextStyle(LocalTextStyle.current.spaced(TextSpacing(), 11.5f * fontScale, fontScale), content)
