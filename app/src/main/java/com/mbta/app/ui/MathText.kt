package com.mbta.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import ru.noties.jlatexmath.JLatexMathDrawable
import kotlin.math.roundToInt

/** LaTeX 를 그림으로 만듦. 해석하지 못하는 식이면 null (호출한 쪽은 원문을 글자로 보여줌) */
internal fun formulaDrawable(tex: String, textSizePx: Float, color: Color): JLatexMathDrawable? =
    runCatching { JLatexMathDrawable.builder(tex).textSize(textSizePx).color(color.toArgb()).build() }.getOrNull()

@Composable
private fun FormulaCanvas(drawable: JLatexMathDrawable, modifier: Modifier) {
    // 주어진 크기보다 큰 수식은 비율을 지켜 줄여 그려짐
    Canvas(modifier) {
        drawIntoCanvas {
            drawable.setBounds(0, 0, size.width.roundToInt(), size.height.roundToInt())
            drawable.draw(it.nativeCanvas)
        }
    }
}

/** 문장 속 수식 자리. maxWidthPx 보다 넓으면 줄여서 넣음 */
internal fun inlineFormula(drawable: JLatexMathDrawable, density: Density, maxWidthPx: Float): InlineTextContent {
    val scale = (maxWidthPx / drawable.intrinsicWidth.coerceAtLeast(1)).coerceAtMost(1f)
    val width: TextUnit = with(density) { (drawable.intrinsicWidth * scale).toSp() }
    val height: TextUnit = with(density) { (drawable.intrinsicHeight * scale).toSp() }
    return InlineTextContent(Placeholder(width, height, PlaceholderVerticalAlign.TextCenter)) {
        val size = with(density) { Modifier.size((drawable.intrinsicWidth * scale).toDp(), (drawable.intrinsicHeight * scale).toDp()) }
        FormulaCanvas(drawable, size)
    }
}

/** 따로 한 줄을 차지하는 수식: 가운데에 그리고, 화면보다 넓으면 옆으로 밀어서 봄 */
@Composable
internal fun FormulaBlock(tex: String, textSize: TextUnit, color: Color) {
    val density = LocalDensity.current
    val sizePx = with(density) { textSize.toPx() }
    val drawable = remember(tex, sizePx, color) { formulaDrawable(tex, sizePx, color) }
    if (drawable == null) {
        Text(tex, fontSize = textSize, color = color)
        return
    }
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.Center
    ) {
        val size = with(density) { Modifier.size(drawable.intrinsicWidth.toDp(), drawable.intrinsicHeight.toDp()) }
        FormulaCanvas(drawable, size)
    }
}
