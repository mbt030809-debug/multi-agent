package com.mbta.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mbta.app.model.AiConnection
import com.mbta.app.model.ConnectionKind
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// 목록에서 상태 마크보다 튀지 않도록 채도·밝기를 낮춘 브랜드 색
private val ClaudeTone = Color(0xFF9A6B5A)
private val GeminiTone = Color(0xFF546C96)
private val OpenAiTone = Color(0xFF3F7164)
private val AntigravityTone = Color(0xFF60628F)
private val TermuxTone = Color(0xFF263238)
private val TermuxText = Color(0xFF74A586)
private val OpenCodeTone = Color(0xFF44505A)
private val OpenCodeText = Color(0xFFB7C7D6)
private val OtherTone = Color(0xFF56656E)
/** 마크 안의 무늬·글자 */
private val MarkInk = Color(0xFFD6D7DE)

internal enum class ProviderBrand {
    CLAUDE,
    GEMINI,
    OPENAI,
    ANTIGRAVITY,
    OPENCODE,
    TERMUX,
    OTHER
}

internal fun detectProviderBrand(connection: AiConnection?): ProviderBrand {
    if (connection == null) return ProviderBrand.OTHER
    val kind = connection.kind
    val name = connection.name.lowercase()
    val url = connection.endpointUrl.lowercase()
    return when {
        kind == ConnectionKind.TERMUX_CLI -> ProviderBrand.TERMUX
        kind == ConnectionKind.CLAUDE_WEB ||
            kind == ConnectionKind.CLAUDE_API ||
            name.contains("claude") ||
            url.contains("/claude") -> ProviderBrand.CLAUDE
        kind == ConnectionKind.GEMINI_WEB ||
            kind == ConnectionKind.GEMINI_API ||
            name.contains("gemini") -> ProviderBrand.GEMINI
        kind == ConnectionKind.CHATGPT_WEB ||
            kind == ConnectionKind.OPENAI_API ||
            name.contains("gpt") ||
            name.contains("openai") ||
            name.contains("codex") ||
            url.contains("/codex") -> ProviderBrand.OPENAI
        name.contains("antigravity") ||
            name.contains("agy") ||
            url.contains("/agy") -> ProviderBrand.ANTIGRAVITY
        name.contains("opencode") ||
            url.contains("/opencode") -> ProviderBrand.OPENCODE
        else -> ProviderBrand.OTHER
    }
}

@Composable
fun ProviderMarkIcon(
    connection: AiConnection?,
    size: Dp = 16.dp,
    monochrome: Boolean = false
) {
    val monoBg = Color(0xFF52525B)
    when (detectProviderBrand(connection)) {
        ProviderBrand.CLAUDE -> {
            Box(
                modifier = Modifier
                    .size(size)
                    .background(if (monochrome) monoBg else ClaudeTone, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.size(size)) {
                    val cx = this.size.width / 2f
                    val cy = this.size.height / 2f
                    val r = this.size.minDimension * 0.30f
                    val diag = r * 0.7071f
                    val stroke = (this.size.minDimension * 0.12f).coerceAtLeast(1.2f)
                    drawLine(MarkInk, Offset(cx - r, cy), Offset(cx + r, cy), strokeWidth = stroke, cap = StrokeCap.Round)
                    drawLine(MarkInk, Offset(cx, cy - r), Offset(cx, cy + r), strokeWidth = stroke, cap = StrokeCap.Round)
                    drawLine(MarkInk, Offset(cx - diag, cy - diag), Offset(cx + diag, cy + diag), strokeWidth = stroke, cap = StrokeCap.Round)
                    drawLine(MarkInk, Offset(cx - diag, cy + diag), Offset(cx + diag, cy - diag), strokeWidth = stroke, cap = StrokeCap.Round)
                }
            }
        }
        ProviderBrand.GEMINI -> {
            Box(
                modifier = Modifier
                    .size(size)
                    .background(if (monochrome) monoBg else GeminiTone, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.size(size)) {
                    val cx = this.size.width / 2f
                    val cy = this.size.height / 2f
                    val r = this.size.minDimension * 0.34f
                    val path = Path().apply {
                        moveTo(cx, cy - r)
                        quadraticTo(cx, cy, cx + r, cy)
                        quadraticTo(cx, cy, cx, cy + r)
                        quadraticTo(cx, cy, cx - r, cy)
                        quadraticTo(cx, cy, cx, cy - r)
                        close()
                    }
                    drawPath(path, color = MarkInk)
                }
            }
        }
        ProviderBrand.OPENAI -> {
            Box(
                modifier = Modifier
                    .size(size)
                    .background(if (monochrome) monoBg else OpenAiTone, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.size(size)) {
                    val cx = this.size.width / 2f
                    val cy = this.size.height / 2f
                    val ringR = this.size.minDimension * 0.15f
                    val offsetR = this.size.minDimension * 0.14f
                    val stroke = (this.size.minDimension * 0.08f).coerceAtLeast(1f)
                    for (i in 0 until 6) {
                        val angle = (i * 60.0) * PI / 180.0
                        val px = cx + (offsetR * cos(angle)).toFloat()
                        val py = cy + (offsetR * sin(angle)).toFloat()
                        drawCircle(
                            color = MarkInk,
                            radius = ringR,
                            center = Offset(px, py),
                            style = Stroke(width = stroke)
                        )
                    }
                }
            }
        }
        ProviderBrand.ANTIGRAVITY -> {
            Box(
                modifier = Modifier
                    .size(size)
                    .background(if (monochrome) monoBg else AntigravityTone, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.size(size)) {
                    val cx = this.size.width / 2f
                    val cy = this.size.height / 2f
                    val r = this.size.minDimension * 0.28f
                    val stroke = (this.size.minDimension * 0.13f).coerceAtLeast(1.3f)
                    val path = Path().apply {
                        moveTo(cx - r, cy + r * 0.75f)
                        lineTo(cx, cy - r * 0.75f)
                        lineTo(cx + r, cy + r * 0.75f)
                    }
                    drawPath(path, color = MarkInk, style = Stroke(width = stroke, cap = StrokeCap.Round))
                }
            }
        }
        ProviderBrand.OPENCODE -> {
            Box(
                modifier = Modifier
                    .size(size)
                    .background(if (monochrome) monoBg else OpenCodeTone, RoundedCornerShape(4.dp)),
                contentAlignment = Alignment.Center
            ) {
                val fs = (size.value * 0.42f).sp
                Text(
                    text = "OC",
                    color = if (monochrome) MarkInk else OpenCodeText,
                    fontSize = fs,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    style = TextStyle(lineHeight = fs, platformStyle = PlatformTextStyle(includeFontPadding = false))
                )
            }
        }
        ProviderBrand.TERMUX -> {
            Box(
                modifier = Modifier
                    .size(size)
                    .background(if (monochrome) monoBg else TermuxTone, RoundedCornerShape(4.dp)),
                contentAlignment = Alignment.Center
            ) {
                val fs = (size.value * 0.48f).sp
                Text(
                    text = ">_",
                    color = if (monochrome) MarkInk else TermuxText,
                    fontSize = fs,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    style = TextStyle(lineHeight = fs, platformStyle = PlatformTextStyle(includeFontPadding = false))
                )
            }
        }
        ProviderBrand.OTHER -> {
            val initial = connection?.name?.firstOrNull()?.uppercase() ?: "?"
            Box(
                modifier = Modifier
                    .size(size)
                    .background(if (monochrome) monoBg else OtherTone, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                val fs = (size.value * 0.58f).sp
                Text(
                    text = initial,
                    color = MarkInk,
                    fontSize = fs,
                    fontWeight = FontWeight.Bold,
                    style = TextStyle(lineHeight = fs, platformStyle = PlatformTextStyle(includeFontPadding = false))
                )
            }
        }
    }
}
