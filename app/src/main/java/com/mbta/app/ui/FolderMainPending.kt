package com.mbta.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 폴더 탭 아이콘: 메인이 있는 오케는 오케 아이콘, 그냥 폴더는 폴더 아이콘(펼침·접힘) */
@Composable
internal fun FolderKindIcon(isOrch: Boolean, isExpanded: Boolean, size: Dp) {
    if (isOrch) {
        Icon(Icons.Default.AccountTree, contentDescription = "오케", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(size))
    } else {
        Icon(
            painter = painterResource(if (isExpanded) com.mbta.app.R.drawable.ic_folder_open_navy else com.mbta.app.R.drawable.ic_folder_navy),
            contentDescription = "폴더",
            tint = Color.Unspecified,
            modifier = Modifier.size(size)
        )
    }
}

/** 메인이 없는 폴더의 메인창: 입력창을 막아 두고, 누르면 메인 AI 를 골라 이 폴더를 오케로 바꿈 */
@Composable
internal fun FolderMainPendingPane(folderLabel: String, onPickMain: () -> Unit) {
    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
            Text("$folderLabel 메인창", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        }
        // 비활성 입력창: 글을 받지 않고, 누르면 메인 만들기 창을 띄움
        Surface(
            onClick = onPickMain,
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.AccountTree, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f), modifier = Modifier.size(18.dp))
                Text(
                    "Tap to start orchestration",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                )
            }
        }
    }
}

/** 오케 서브 화면 맨 위: 눌러서 메인창으로 돌아감 (오케 폴더는 서브 탭이 없음) */
@Composable
internal fun SubBackBar(onBack: () -> Unit) {
    Surface(
        onClick = onBack,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            "← 메인", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}

/** 오케 메인창: 서브가 질문 대기 중이면 보이는 바로가기. 눌러서 그 서브로 가서 답함 */
@Composable
internal fun SubQuestionBar(title: String, onOpen: () -> Unit) {
    Surface(
        onClick = onOpen,
        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.6f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            "? $title 질문 대기 · 눌러서 답하기 →", fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}

/** 폴더 하위 세션카드 오른쪽의 작은 서브 번호. 흐름도 단계의 번호와 같음(`folderSubNumbers`) */
@Composable
internal fun SubNumberBadge(n: Int, modifier: Modifier = Modifier) {
    Surface(shape = RoundedCornerShape(4.dp), color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f), modifier = modifier) {
        Text(
            "$n", fontSize = 9.sp, lineHeight = 10.sp, fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
        )
    }
}
