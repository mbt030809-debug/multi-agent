package com.mbta.app.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp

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
