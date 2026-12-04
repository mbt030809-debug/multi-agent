package com.mbta.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mbta.app.chat.AttachmentEntry
import com.mbta.app.chat.ProgressLogSection
import com.mbta.app.chat.attMarkerRegex

internal data class MsgAttachment(val name: String, val mime: String, val size: Long, val thumbPath: String)

internal fun parseAttMarker(text: String): List<MsgAttachment> {
    val body = attMarkerRegex.find(text)?.groupValues?.getOrNull(1) ?: return emptyList()
    return runCatching {
        val arr = org.json.JSONArray(body)
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            MsgAttachment(o.optString("n"), o.optString("m"), o.optLong("s"), o.optString("t"))
        }
    }.getOrDefault(emptyList())
}

internal fun buildAttMarker(list: List<MsgAttachment>): String {
    if (list.isEmpty()) return ""
    val arr = org.json.JSONArray()
    list.forEach { a ->
        arr.put(org.json.JSONObject().put("n", a.name).put("m", a.mime).put("s", a.size).put("t", a.thumbPath))
    }
    return "\n<<ATT>>$arr<</ATT>>"
}

/** 이미지 첨부는 앱 내부 저장소에 작은 썸네일을 만들어 말풍선에 보여줌 */
internal fun makeAttachmentThumb(context: android.content.Context, bytes: ByteArray): String {
    return runCatching {
        val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        var sample = 1
        while (opts.outWidth / sample > 1024 || opts.outHeight / sample > 1024) sample *= 2
        val bmp = android.graphics.BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
        ) ?: return ""
        val dir = java.io.File(context.filesDir, "att_thumbs").apply { mkdirs() }
        val f = java.io.File(dir, "${java.util.UUID.randomUUID()}.jpg")
        f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }
        // 확대 보기용 원본 보관 (같은 이름 + .orig)
        runCatching { java.io.File(dir, f.nameWithoutExtension + ".orig").writeBytes(bytes) }
        f.absolutePath
    }.getOrDefault("")
}

@Composable
internal fun CollapsibleAttachmentSection(
    messageId: String,
    atts: List<AttachmentEntry>,
    fontScale: Float,
    textColor: androidx.compose.ui.graphics.Color
) {
    var expanded by remember(messageId) { mutableStateOf(false) }
    var zoomPath by remember { mutableStateOf<String?>(null) }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.2f),
        modifier = Modifier
            .padding(bottom = 5.dp)
            .clickable { expanded = !expanded }
    ) {
        Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "📎 첨부파일 ${atts.size}개",
                    fontSize = (10.5f * fontScale).sp,
                    fontWeight = FontWeight.Medium,
                    color = textColor
                )
                Text(
                    text = if (expanded) "▾" else "▸",
                    fontSize = (10.5f * fontScale).sp,
                    color = textColor.copy(alpha = 0.75f)
                )
            }
            if (expanded) {
                Spacer(modifier = Modifier.height(5.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    atts.forEach { a ->
                        val bmp = remember(a.thumbPath) {
                            if (a.thumbPath.isNotBlank()) {
                                runCatching { android.graphics.BitmapFactory.decodeFile(a.thumbPath)?.asImageBitmap() }.getOrNull()
                            } else null
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            if (bmp != null) {
                                androidx.compose.foundation.Image(
                                    bitmap = bmp,
                                    contentDescription = a.name,
                                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                                    modifier = Modifier
                                        .widthIn(max = 220.dp)
                                        .heightIn(max = 180.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable { zoomPath = a.thumbPath }
                                )
                            }
                            Text(
                                text = "• ${a.name}${if (a.size > 0) " (${formatBytes(a.size)})" else ""}${if (a.failed) " · 첨부 실패" else ""}",
                                fontSize = (10.5f * fontScale).sp,
                                fontWeight = FontWeight.Medium,
                                color = textColor
                            )
                            if (a.path.isNotBlank()) {
                                Text(
                                    text = a.path,
                                    fontSize = (9.5f * fontScale).sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = textColor.copy(alpha = 0.8f)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    val zp = zoomPath
    if (zp != null) {
        val orig = java.io.File(zp.removeSuffix(".jpg") + ".orig")
        val zb = remember(zp) { decodeSampled(if (orig.exists()) orig.absolutePath else zp, null, 4096) }
        if (zb != null) ZoomImageDialog(zb) { zoomPath = null }
    }
}

@Composable
internal fun CollapsibleProgressSection(
    messageId: String,
    section: ProgressLogSection,
    fontScale: Float
) {
    var expanded by remember(messageId) { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.45f),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
    ) {
        if (!expanded) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = section.lastSummary,
                    fontSize = (10.5f * fontScale).sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = if (section.logLines.size > 1) "${section.logLines.size}단계 ▸" else "▸",
                    fontSize = (9.5f * fontScale).sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                )
            }
        } else {
            Column(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "⏳ 작업 진행 로그 (${section.logLines.size}단계)",
                        fontSize = (10f * fontScale).sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "▾ 접기",
                        fontSize = (9.5f * fontScale).sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                    )
                }
                section.logLines.forEach { line ->
                    Text(
                        text = line,
                        fontSize = (10f * fontScale).sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/** 큰 이미지는 긴 변이 maxSide 이하가 되도록 샘플링해 디코딩 (파일 경로 또는 바이트) */
internal fun decodeSampled(path: String?, bytes: ByteArray?, maxSide: Int): androidx.compose.ui.graphics.ImageBitmap? = runCatching {
    val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    if (path != null) android.graphics.BitmapFactory.decodeFile(path, o) else android.graphics.BitmapFactory.decodeByteArray(bytes!!, 0, bytes.size, o)
    var sample = 1
    while (o.outWidth / sample > maxSide || o.outHeight / sample > maxSide) sample *= 2
    val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
    (if (path != null) android.graphics.BitmapFactory.decodeFile(path, opts) else android.graphics.BitmapFactory.decodeByteArray(bytes!!, 0, bytes.size, opts))?.asImageBitmap()
}.getOrNull()

/** 전체 화면 이미지 보기: 핀치 확대·이동, 더블탭 초기화, 바깥 탭으로 닫기 */
@Composable
internal fun ZoomImageDialog(bmp: androidx.compose.ui.graphics.ImageBitmap, onDismiss: () -> Unit) {
    var scale by remember { mutableStateOf(1f) }
    var offset by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.92f))
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        scale = (scale * zoom).coerceIn(1f, 8f)
                        offset = if (scale <= 1f) androidx.compose.ui.geometry.Offset.Zero else offset + pan
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = { if (scale > 1f) { scale = 1f; offset = androidx.compose.ui.geometry.Offset.Zero } else scale = 3f },
                        onTap = { if (scale <= 1f) onDismiss() }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            androidx.compose.foundation.Image(
                bitmap = bmp,
                contentDescription = null,
                contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y)
            )
            Text(
                "✕",
                color = androidx.compose.ui.graphics.Color.White,
                fontSize = 22.sp,
                modifier = Modifier.align(Alignment.TopEnd).padding(16.dp).clickable { onDismiss() }
            )
        }
    }
}

internal fun formatBytes(n: Long): String = when {
    n >= 1_048_576L -> String.format(java.util.Locale.US, "%.1fMB", n / 1_048_576.0)
    n >= 1024L -> "${n / 1024}KB"
    else -> "${n}B"
}
