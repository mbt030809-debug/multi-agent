package com.mbta.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 입력창 위 알림 줄의 공통 모양: 짧은 상태 글 + 오른쪽 동작.
 * 사용자가 확인·조치해야 하는 문제는 alert, 답을 고르는 것처럼 정상 흐름은 alert = false
 */
@Composable
internal fun NoticeBar(
    text: String,
    alert: Boolean = true,
    onClick: (() -> Unit)? = null,
    working: Boolean = false,
    detail: @Composable ColumnScope.() -> Unit = {},
    actions: @Composable RowScope.() -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val color = if (alert) scheme.errorContainer else scheme.primaryContainer
    Surface(
        color = color.copy(alpha = 0.55f),
        modifier = Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp)) {
            Row(modifier = Modifier.defaultMinSize(minHeight = 36.dp), verticalAlignment = Alignment.CenterVertically) {
                if (working) CircularProgressIndicator(modifier = Modifier.padding(end = 8.dp).size(12.dp), strokeWidth = 2.dp)
                Text(
                    text = text,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (alert) scheme.onErrorContainer else scheme.onPrimaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                actions()
            }
            detail()
        }
    }
}

/** 알림 줄의 글자 버튼. 처리 중에는 글자 자리에 로딩 표시를 보이고 누를 수 없음 */
@Composable
internal fun NoticeAction(label: String, loading: Boolean = false, onClick: () -> Unit) {
    TextButton(enabled = !loading, onClick = onClick) {
        if (loading) CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
        else Text(label, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
    }
}
