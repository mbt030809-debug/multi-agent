package com.mbta.app.ui.common

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 앱 전체(세션 배지·오케 보드·토큰 대시보드·설정)가 공유하는 단일 상태 색상 토큰.
 * 라이트/다크 테마 모두에서 일관된 의미 색상을 유지한다.
 */
internal object AppStatusColors {
    val Running = Color(0xFF3B82F6)
    val Success = Color(0xFF22C55E)
    val Warning = Color(0xFFF59E0B)
    val Error = Color(0xFFEF4444)
    val Idle = Color(0xFF8B90A5)
}

/** 앱 공통 캡슐형 상태 칩 */
@Composable
internal fun StatusChip(
    text: String,
    fg: Color,
    bg: Color = fg.copy(alpha = 0.14f),
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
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
