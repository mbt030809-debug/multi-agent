package com.mbta.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mbta.app.network.FileDownloader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 본문·A2UI 가 함께 쓰는 이미지. 원격 주소·기기 파일·data 주소를 받아 줄여서 그리고, 누르면 확대함.
 * 불러오지 못하면 지우지 않고 이름과 다시 시도·원본 열기를 남김
 */
@Composable
internal fun InlineImage(
    ref: String,
    alt: String,
    link: String? = null,
    modifier: Modifier = Modifier.widthIn(max = 320.dp).heightIn(max = 320.dp).clip(RoundedCornerShape(8.dp)),
    contentScale: ContentScale = ContentScale.Fit,
    fontScale: Float = 1f
) {
    var attempt by remember(ref) { mutableStateOf(0) }
    var bytes by remember(ref) { mutableStateOf<ByteArray?>(null) }
    var bitmap by remember(ref) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(ref) { mutableStateOf(false) }
    var zoom by remember(ref) { mutableStateOf(false) }
    LaunchedEffect(ref, attempt) {
        failed = false
        val loaded = FileDownloader.imageBytes(ref)
        val decoded = loaded?.let { withContext(Dispatchers.Default) { decodeSampled(null, it, 1280) } }
        bytes = loaded
        bitmap = decoded
        failed = decoded == null
    }
    val uriHandler = LocalUriHandler.current
    val source = link ?: ref.takeIf { it.startsWith("http") }
    val small = (11f * fontScale).sp
    DisableSelection {
        Column {
            val bmp = bitmap
            when {
                bmp != null -> {
                    Image(
                        bitmap = bmp,
                        contentDescription = alt.ifBlank { "이미지" },
                        contentScale = contentScale,
                        modifier = modifier.clickable { zoom = true }
                    )
                    if (link != null) TextButton(onClick = { runCatching { uriHandler.openUri(link) } }) { Text("원본 열기", fontSize = small) }
                }
                failed -> Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                        Text("🖼 ${alt.ifBlank { "이미지" }} — 불러오지 못했습니다", fontSize = small, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = { attempt++ }) { Text("다시 시도", fontSize = small) }
                        if (source != null) TextButton(onClick = { runCatching { uriHandler.openUri(source) } }) { Text("원본 열기", fontSize = small) }
                    }
                }
                else -> Text("🖼 이미지 불러오는 중...", fontSize = small, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (zoom) {
        val data = bytes
        val full = remember(data) { data?.let { decodeSampled(null, it, 4096) } }
        if (full != null) ZoomImageDialog(full) { zoom = false }
    }
}
