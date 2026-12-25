package com.mbta.app.ui

import android.content.Intent
import android.media.MediaPlayer
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mbta.app.chat.A2UiChart
import com.mbta.app.chat.A2UiComponent
import com.mbta.app.chat.A2UiFunctions
import com.mbta.app.chat.A2UiParser
import com.mbta.app.chat.A2UiQuestions
import com.mbta.app.chat.A2UiSurface
import com.mbta.app.chat.A2UiValue
import com.mbta.app.model.A2UiDensity

/**
 * A2UI (Agent-to-User Interface) v1.0 / v0.9 선언형 UI 블록의 네이티브 Jetpack Compose 렌더러.
 * AI 응답 안의 ```a2ui 코드 블록을 Material 3 위젯으로 렌더링하고, 버튼 액션을 AI에게 전송한다.
 */
/** 카드가 실린 글의 ID. 같은 내용의 카드가 다른 글에 있으면 따로 잠금 */
internal val LocalA2UiMessageId = androidx.compose.runtime.compositionLocalOf { "" }

/** 이 카드의 보내기 버튼을 이미 눌렀는지 */
private val LocalA2UiSent = androidx.compose.runtime.compositionLocalOf { false }

/** 질문이 여러 개인 카드에서 고른 버튼. 질문이 하나면 null 이고, 버튼을 누르면 바로 보냄 */
private class A2UiPicks(
    val questions: List<A2UiQuestions.Question>,
    val picked: Map<Int, String>,
    val onPick: (String) -> Unit
) {
    fun handles(buttonId: String): Boolean = questions.any { buttonId in it.options }
}

private val LocalA2UiPicks = androidx.compose.runtime.compositionLocalOf<A2UiPicks?> { null }

/** A2UI 여백 밀도(좁게 / 보통 / 넓게)별 패딩·간격 토큰 */
internal data class A2UiSpacing(
    val outerH: Dp,
    val outerV: Dp,
    val outerGap: Dp,
    val columnGap: Dp,
    val rowGap: Dp,
    val flowRowVGap: Dp,
    val cardPad: Dp,
    val cardGap: Dp,
    val listGap: Dp,
    val buttonPadH: Dp,
    val buttonPadV: Dp,
    val buttonMinHeight: Dp,
    val minTouchSize: Dp
)

internal fun a2uiSpacingFor(density: A2UiDensity): A2UiSpacing = when (density) {
    A2UiDensity.COMPACT -> A2UiSpacing(
        outerH = 5.dp,
        outerV = 4.dp,
        outerGap = 2.dp,
        columnGap = 4.dp,
        rowGap = 4.dp,
        flowRowVGap = 2.dp,
        cardPad = 6.dp,
        cardGap = 3.dp,
        listGap = 3.dp,
        buttonPadH = 9.dp,
        buttonPadV = 3.dp,
        buttonMinHeight = 30.dp,
        minTouchSize = 30.dp
    )
    A2UiDensity.NORMAL -> A2UiSpacing(
        outerH = 8.dp,
        outerV = 6.dp,
        outerGap = 4.dp,
        columnGap = 8.dp,
        rowGap = 8.dp,
        flowRowVGap = 4.dp,
        cardPad = 10.dp,
        cardGap = 6.dp,
        listGap = 6.dp,
        buttonPadH = 12.dp,
        buttonPadV = 6.dp,
        buttonMinHeight = 38.dp,
        minTouchSize = 40.dp
    )
    A2UiDensity.RELAXED -> A2UiSpacing(
        outerH = 12.dp,
        outerV = 10.dp,
        outerGap = 6.dp,
        columnGap = 12.dp,
        rowGap = 12.dp,
        flowRowVGap = 6.dp,
        cardPad = 14.dp,
        cardGap = 9.dp,
        listGap = 9.dp,
        buttonPadH = 16.dp,
        buttonPadV = 9.dp,
        buttonMinHeight = 44.dp,
        minTouchSize = 48.dp
    )
}

private val LocalA2UiSpacing = androidx.compose.runtime.compositionLocalOf { a2uiSpacingFor(A2UiDensity.NORMAL) }

private const val SENT_PREFS = "mbta_a2ui_sent"
private const val SENT_KEEP = 300

/** 누른 카드는 앱을 다시 켜도 잠긴 채로 둠. 오래된 것부터 지움 */
private fun rememberSent(context: android.content.Context, key: String) {
    val prefs = context.getSharedPreferences(SENT_PREFS, android.content.Context.MODE_PRIVATE)
    val edit = prefs.edit().putLong(key, System.currentTimeMillis())
    prefs.all.entries.sortedByDescending { it.value as? Long ?: 0L }.drop(SENT_KEEP).forEach { edit.remove(it.key) }
    edit.apply()
}

/**
 * 지금 답을 기다리는 질문 카드의 연결. 누른 동작을 글로 바꿔 보내지 않고 [onAction] 에 그대로 넘기며, '전송됨' 으로 잠그지 않음
 * (답을 전하지 못하면 다시 누를 수 있어야 함). [model] 은 화면이 들고 있어, 카드가 스크롤로 사라졌다 나와도 고른 것이 남음
 */
internal class A2UiLive(
    val model: androidx.compose.runtime.snapshots.SnapshotStateMap<String, Any?>,
    val busy: Boolean,
    val onAction: (com.mbta.app.chat.A2UiAction, Map<String, Any?>) -> Unit
)

@Composable
internal fun A2UiBlock(
    rawJson: String,
    fontScale: Float = 1f,
    live: A2UiLive? = null,
    onAction: (String) -> Unit = {}
) {
    val surface = remember(rawJson) { A2UiParser.parse(rawJson) }

    if (surface == null) {
            var showErrorRaw by remember(rawJson) { mutableStateOf(false) }
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showErrorRaw = !showErrorRaw }
            ) {
                Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    DisableSelection {
                        Text(
                            text = if (showErrorRaw) "A2UI (JSON 형식 오류 — 탭하여 접기)" else "A2UI (불러오는 중 또는 형식 오류 — 탭하여 원문 보기)",
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                        )
                    }
                    if (showErrorRaw) {
                        Text(
                            text = rawJson.take(400),
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            return
        }

        val dataModel = live?.model ?: remember(rawJson) {
            mutableStateMapOf<String, Any?>().apply { putAll(surface.initialData) }
        }
        val context = LocalContext.current
        val openSessionWeb = LocalOpenSessionWeb.current
        val liveDensity by com.mbta.app.data.AppPrefs.a2uiDensityFlow.collectAsState()
        val density = liveDensity ?: remember(context) { com.mbta.app.data.AppPrefs.getA2UiDensity(context) }
        val spacing = remember(density) { a2uiSpacingFor(density) }
        val sentKey = "${LocalA2UiMessageId.current}:${rawJson.hashCode()}"
        var lastActionLabel by remember(sentKey) {
            mutableStateOf<String?>(
                if (live == null && context.getSharedPreferences(SENT_PREFS, android.content.Context.MODE_PRIVATE).contains(sentKey)) "sent" else null
            )
        }

        val questions = remember(surface) { A2UiQuestions.of(surface) }
        var picked by androidx.compose.runtime.saveable.rememberSaveable(sentKey) { mutableStateOf(emptyMap<Int, String>()) }

        fun sendOnce(msg: String, label: String) {
            lastActionLabel = label
            rememberSent(context, sentKey)
            onAction(msg)
        }

        fun writePath(value: A2UiValue?, newVal: Any?) {
            if (value is A2UiValue.Path) {
                A2UiParser.setPath(dataModel, value.path, newVal)
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(Color.Black.copy(alpha = 0.14f))
                .padding(horizontal = spacing.outerH, vertical = spacing.outerV),
            verticalArrangement = Arrangement.spacedBy(spacing.outerGap)
        ) {
                androidx.compose.runtime.CompositionLocalProvider(
                    LocalA2UiSent provides (lastActionLabel != null || live?.busy == true),
                    LocalA2UiPicks provides (if (questions.isEmpty()) null
                        else A2UiPicks(questions, picked) { picked = A2UiQuestions.pick(questions, picked, it) }),
                    LocalA2UiSpacing provides spacing,
                    LocalMinimumInteractiveComponentSize provides spacing.minTouchSize,
                    // 카드 글도 대화 글자를 확대한 만큼 줄 높이와 자간이 함께 바뀜
                    androidx.compose.material3.LocalTextStyle provides
                        androidx.compose.material3.LocalTextStyle.current.spaced(com.mbta.app.model.TextSpacing(), 12f * fontScale, fontScale)
                ) {
                A2UiNode(
                    surface = surface,
                    componentId = surface.rootId,
                    dataModel = dataModel,
                    fontScale = fontScale,
                    depth = 0,
                    onWrite = ::writePath,
                    onFireAction = { act ->
                        if (act.name == A2UiParser.OPEN_URL) {
                            val url = A2UiParser.resolveString(act.context["url"], dataModel)
                            if (surface.surfaceId == "web-media" && openSessionWeb != null && com.mbta.app.model.WebMedia.sendsCookie(url)) {
                                openSessionWeb()
                            } else if (A2UiFunctions.isOpenable(url)) {
                                openUrlInSamsungInternet(context, url)
                            } else {
                                android.widget.Toast.makeText(context, "열 수 없는 주소입니다", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        } else if (live != null) {
                            live.onAction(act, dataModel)
                        } else {
                            val msg = A2UiParser.formatActionMessage(act, dataModel)
                            // 고른 것이 없으면 보내지 않으므로 '전송됨' 도 띄우지 않음
                            if (msg.isNotBlank()) {
                                if (act.name == "ask_select") dataModel[ASK_PICKED_KEY] = act
                                sendOnce(msg, act.name)
                            }
                        }
                    }
                )
                }

                DisableSelection {
                    // 질문이 여러 개면 모두 고른 뒤 이 버튼으로 한 번에 보냄
                    if (questions.isNotEmpty() && lastActionLabel == null) {
                        Button(
                            onClick = { sendOnce(A2UiQuestions.message(surface, questions, picked, dataModel), "questions") },
                            enabled = A2UiQuestions.ready(questions, picked),
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = spacing.buttonPadH, vertical = spacing.buttonPadV)
                        ) { Text("보내기", fontSize = (12f * fontScale).sp) }
                    }

                    if (lastActionLabel != null) {
                        Text(
                            text = "✓ 전송됨",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    Text(
                        text = "A2UI",
                        fontSize = 7.sp,
                        lineHeight = 8.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
                        modifier = Modifier.align(Alignment.End)
                    )
                }
            }
    }

/** 마지막으로 누른 질문 선택지를 데이터 모델에 두는 키. 경로(/...)로는 만들 수 없어 AI 값과 겹치지 않는다. */
private const val ASK_PICKED_KEY = "/ask_picked"

/** 버튼 글: 안에 든 첫 Text, 없으면 label, 그것도 없으면 동작 이름 */
private fun buttonLabel(surface: A2UiSurface, comp: A2UiComponent, dataModel: Map<String, Any?>): String {
    fun firstText(id: String?, depth: Int): String? {
        val c = surface.components[id ?: return null] ?: return null
        if (c.type == "Text") return A2UiParser.resolveString(c.text, dataModel).takeIf { it.isNotBlank() }
        if (depth > 5) return null
        return (listOfNotNull(c.child) + c.children).firstNotNullOfOrNull { firstText(it, depth + 1) }
    }
    return firstText(comp.child, 0) ?: A2UiParser.resolveString(comp.label, dataModel).ifBlank { comp.action?.name ?: "실행" }
}

/** 입력 검사(`@checks`)에 어긋난 이유. [text] 가 비면 아무것도 그리지 않음 */
@Composable
private fun A2UiCheckText(text: String?, fontScale: Float) {
    if (!text.isNullOrBlank()) Text(text, fontSize = (10.5f * fontScale).sp, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun A2UiNode(
    surface: A2UiSurface,
    componentId: String,
    dataModel: Map<String, Any?>,
    fontScale: Float,
    depth: Int,
    onWrite: (A2UiValue?, Any?) -> Unit,
    onFireAction: (com.mbta.app.chat.A2UiAction) -> Unit
) {
    if (depth > 20) return
    val comp = surface.components[componentId] ?: return
    val spoken = A2UiParser.resolveString(comp.spokenLabel, dataModel)
    val isInput = comp.checks.isNotEmpty() && comp.type != "Button"
    if (spoken.isBlank() && !isInput) return A2UiNodeBody(surface, comp, dataModel, fontScale, depth, onWrite, onFireAction)
    // 아직 손대지 않은 입력칸에는 어긋난 이유를 보이지 않음
    var touched by remember(comp.id) { mutableStateOf(false) }
    Column(modifier = if (spoken.isBlank()) Modifier else Modifier.semantics { contentDescription = spoken }) {
        A2UiNodeBody(surface, comp, dataModel, fontScale, depth, { path, v -> if (path == comp.value) touched = true; onWrite(path, v) }, onFireAction)
        if (isInput && touched) A2UiCheckText(A2UiFunctions.failure(comp.checks, dataModel), fontScale)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun A2UiNodeBody(
    surface: A2UiSurface,
    comp: A2UiComponent,
    dataModel: Map<String, Any?>,
    fontScale: Float,
    depth: Int,
    onWrite: (A2UiValue?, Any?) -> Unit,
    onFireAction: (com.mbta.app.chat.A2UiAction) -> Unit
) {
    val spacing = LocalA2UiSpacing.current

    when (comp.type) {
        "Column" -> {
            val hAlign = when (comp.align.lowercase()) {
                "center" -> Alignment.CenterHorizontally
                "end" -> Alignment.End
                else -> Alignment.Start
            }
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = hAlign,
                verticalArrangement = Arrangement.spacedBy(spacing.columnGap)
            ) {
                for (cid in comp.children) {
                    A2UiNode(surface, cid, dataModel, fontScale, depth + 1, onWrite, onFireAction)
                }
            }
        }

        "Row" -> {
            val vAlign = when (comp.align.lowercase()) {
                "start", "top" -> Alignment.Top
                "end", "bottom" -> Alignment.Bottom
                else -> Alignment.CenterVertically
            }
            val hArr = when (comp.justify.lowercase()) {
                "center" -> Arrangement.spacedBy(spacing.rowGap, Alignment.CenterHorizontally)
                "end" -> Arrangement.spacedBy(spacing.rowGap, Alignment.End)
                "spacebetween", "space_between" -> Arrangement.SpaceBetween
                "spacearound", "space_around" -> Arrangement.SpaceAround
                "spaceevenly" -> Arrangement.SpaceEvenly
                else -> Arrangement.spacedBy(spacing.rowGap)
            }
            if (comp.children.all { surface.components[it]?.let { c -> c.type == "Button" && c.weight == 0f } == true }) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = hArr,
                    verticalArrangement = Arrangement.spacedBy(spacing.flowRowVGap)
                ) {
                    for (cid in comp.children) {
                        A2UiNode(surface, cid, dataModel, fontScale, depth + 1, onWrite, onFireAction)
                    }
                }
            } else {
                // 가로 스크롤 안에서는 너비가 끝이 없어 글이 안 접히고 탭·차트가 깨짐
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = vAlign,
                    horizontalArrangement = hArr
                ) {
                    for (cid in comp.children) {
                        val fixed = surface.components[cid]?.type in setOf("Button", "Icon", "Divider")
                        val weight = surface.components[cid]?.weight ?: 0f
                        Box(modifier = if (weight > 0f) Modifier.weight(weight) else if (fixed) Modifier else Modifier.weight(1f, fill = false)) {
                            A2UiNode(surface, cid, dataModel, fontScale, depth + 1, onWrite, onFireAction)
                        }
                    }
                }
            }
        }

        "Card" -> {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = Color.Black.copy(alpha = 0.16f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(spacing.cardPad),
                    verticalArrangement = Arrangement.spacedBy(spacing.cardGap)
                ) {
                    comp.child?.let { A2UiNode(surface, it, dataModel, fontScale, depth + 1, onWrite, onFireAction) }
                    for (cid in comp.children) {
                        A2UiNode(surface, cid, dataModel, fontScale, depth + 1, onWrite, onFireAction)
                    }
                }
            }
        }

        "List" -> if (comp.direction.equals("horizontal", ignoreCase = true)) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(spacing.rowGap)
            ) {
                for (cid in comp.children) {
                    // 가로 스크롤 안에서는 너비가 끝이 없으므로 한 칸의 너비를 정함
                    Box(modifier = Modifier.width(220.dp)) {
                        A2UiNode(surface, cid, dataModel, fontScale, depth + 1, onWrite, onFireAction)
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(spacing.listGap)
            ) {
                for (cid in comp.children) {
                    A2UiNode(surface, cid, dataModel, fontScale, depth + 1, onWrite, onFireAction)
                }
            }
        }

        "Text" -> {
            val txt = A2UiParser.resolveString(comp.text, dataModel)
            when (comp.variant.lowercase()) {
                "h1" -> Text(txt, fontSize = (17f * fontScale).sp, fontWeight = FontWeight.Bold)
                "h2" -> Text(txt, fontSize = (15f * fontScale).sp, fontWeight = FontWeight.Bold)
                "h3" -> Text(txt, fontSize = (13.5f * fontScale).sp, fontWeight = FontWeight.SemiBold)
                "h4", "h5" -> Text(txt, fontSize = (12.5f * fontScale).sp, fontWeight = FontWeight.SemiBold)
                "caption" -> Text(txt, fontSize = (10.5f * fontScale).sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> {
                    if (txt.contains("#") || txt.contains("**") || txt.contains("`") || txt.contains("\n")) {
                        MarkdownText(txt, fontScale, spacing = null)
                    } else {
                        Text(txt, fontSize = (12f * fontScale).sp)
                    }
                }
            }
        }

        "Button" -> {
            val labelText = buttonLabel(surface, comp, dataModel)
            // 보내기 버튼은 한 번만. 링크 열기·동작 없는 버튼은 계속 쓸 수 있음
            val failed = A2UiFunctions.failure(comp.checks, dataModel)
            val usable = failed == null && !(LocalA2UiSent.current && comp.action != null && comp.action.name != A2UiParser.OPEN_URL)
            val picks = LocalA2UiPicks.current?.takeIf { it.handles(comp.id) }
            val onClick = {
                if (picks != null) picks.onPick(comp.id) else comp.action?.let(onFireAction)
                Unit
            }
            // 고르는 버튼은 고른 것만 채워서 보여 줌
            val look = if (picks != null) (if (comp.id in picks.picked.values) "primary" else "secondary")
                else A2UiParser.buttonVariant(comp.action, comp.variant, dataModel[ASK_PICKED_KEY])
            val btnMod = Modifier.defaultMinSize(minWidth = 1.dp, minHeight = spacing.buttonMinHeight)
            DisableSelection {
                Column {
                    when (look) {
                        "borderless", "text" -> TextButton(
                            onClick = onClick,
                            enabled = usable,
                            modifier = btnMod,
                            contentPadding = PaddingValues(horizontal = spacing.buttonPadH, vertical = spacing.buttonPadV)
                        ) { Text(labelText, fontSize = (12f * fontScale).sp) }
                        "secondary", "outlined" -> OutlinedButton(
                            onClick = onClick,
                            enabled = usable,
                            modifier = btnMod,
                            contentPadding = PaddingValues(horizontal = spacing.buttonPadH, vertical = spacing.buttonPadV)
                        ) { Text(labelText, fontSize = (12f * fontScale).sp) }
                        else -> Button(
                            onClick = onClick,
                            enabled = usable,
                            modifier = btnMod,
                            contentPadding = PaddingValues(horizontal = spacing.buttonPadH + 2.dp, vertical = spacing.buttonPadV)
                        ) { Text(labelText, fontSize = (12f * fontScale).sp) }
                    }
                    // 누를 수 없는 버튼에는 이유를 함께 보임
                    if (!LocalA2UiSent.current) A2UiCheckText(failed, fontScale)
                }
            }
        }

        "TextField", "DateTimeInput" -> if (comp.type == "DateTimeInput" && (comp.enableDate || comp.enableTime)) {
            DisableSelection {
                A2UiDateField(
                    label = A2UiParser.resolveString(comp.label, dataModel), value = A2UiParser.resolveString(comp.value, dataModel),
                    date = comp.enableDate, time = comp.enableTime,
                    min = A2UiParser.resolveString(comp.minDate, dataModel), max = A2UiParser.resolveString(comp.maxDate, dataModel),
                    fontScale = fontScale, onPick = { onWrite(comp.value, it) }
                )
            }
        } else {
            val hint = A2UiParser.resolveString(comp.placeholder, dataModel)
            val lbl = A2UiParser.resolveString(comp.label, dataModel)
            val cur = A2UiParser.resolveString(comp.value, dataModel)
            val isPassword = comp.variant.equals("obscured", ignoreCase = true)
            val isNumber = comp.variant.equals("number", ignoreCase = true)
            val isMultiline = comp.variant.equals("longText", ignoreCase = true)
            DisableSelection {
                OutlinedTextField(
                    value = cur,
                    onValueChange = { onWrite(comp.value, it) },
                    label = if (lbl.isNotBlank()) ({ Text(lbl, fontSize = (11.5f * fontScale).sp) }) else null,
                    placeholder = if (hint.isNotBlank()) ({ Text(hint, fontSize = (12f * fontScale).sp) }) else null,
                    singleLine = !isMultiline,
                    maxLines = if (isMultiline) 4 else 1,
                    visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = if (isNumber) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        "CheckBox" -> {
            val lbl = A2UiParser.resolveString(comp.label, dataModel)
            val checked = A2UiParser.resolveBoolean(comp.value, dataModel)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.clickable { onWrite(comp.value, !checked) }
            ) {
                Checkbox(
                    checked = checked,
                    onCheckedChange = { onWrite(comp.value, it) }
                )
                if (lbl.isNotBlank()) {
                    Text(lbl, fontSize = (12f * fontScale).sp)
                }
            }
        }

        "Slider" -> {
            val lbl = A2UiParser.resolveString(comp.label, dataModel)
            val cur = A2UiParser.resolveFloat(comp.value, dataModel, comp.min).coerceIn(comp.min, comp.max.coerceAtLeast(comp.min + 1f))
            Column(modifier = Modifier.fillMaxWidth()) {
                if (lbl.isNotBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(lbl, fontSize = (11.5f * fontScale).sp)
                        Text(
                            text = if (cur == cur.toInt().toFloat()) cur.toInt().toString() else String.format("%.1f", cur),
                            fontSize = (11.5f * fontScale).sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Slider(
                    value = cur,
                    onValueChange = { onWrite(comp.value, it) },
                    valueRange = comp.min..comp.max.coerceAtLeast(comp.min + 1f),
                    // 규격은 나눈 칸의 수, Compose 는 그 사이의 눈금 수
                    steps = (comp.steps - 1).coerceAtLeast(0)
                )
            }
        }

        "ChoicePicker", "MultipleChoice" -> {
            val lbl = A2UiParser.resolveString(comp.label, dataModel)
            val multi = comp.variant.equals("multipleSelection", ignoreCase = true) ||
                comp.type == "MultipleChoice"
            val curVal = A2UiParser.resolveValue(comp.value, dataModel)
            val selectedSet: Set<String> = when (curVal) {
                is Iterable<*> -> curVal.mapNotNull { it?.toString() }.toSet()
                is String -> if (curVal.isBlank()) emptySet() else setOf(curVal)
                else -> emptySet()
            }
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(spacing.outerGap)) {
                if (lbl.isNotBlank()) {
                    Text(lbl, fontSize = (11.5f * fontScale).sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                var filter by remember(comp.id) { mutableStateOf("") }
                if (comp.filterable) DisableSelection {
                    OutlinedTextField(
                        value = filter, onValueChange = { filter = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("선택지 찾기", fontSize = (12f * fontScale).sp) }
                    )
                }
                val shown = comp.options.filter {
                    !comp.filterable || A2UiParser.resolveString(it.label, dataModel).contains(filter.trim(), ignoreCase = true)
                }
                fun choose(value: String) = onWrite(
                    comp.value,
                    if (!multi) listOf(value) else (if (value in selectedSet) selectedSet - value else selectedSet + value).toList()
                )
                if (comp.displayStyle.equals("checkbox", ignoreCase = true)) DisableSelection {
                    A2UiChoiceList(shown.map { A2UiParser.resolveString(it.label, dataModel) to it.value }, selectedSet, multi, fontScale, ::choose)
                } else DisableSelection {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(spacing.cardGap),
                        verticalArrangement = Arrangement.spacedBy(spacing.flowRowVGap)
                    ) {
                        for (opt in shown) {
                            val optLabel = A2UiParser.resolveString(opt.label, dataModel)
                            val isSel = opt.value in selectedSet
                            FilterChip(
                                selected = isSel,
                                onClick = { choose(opt.value) },
                                label = { Text(optLabel, fontSize = (11.5f * fontScale).sp) }
                            )
                        }
                    }
                }
            }
        }

        "Tabs" -> {
            if (comp.tabs.isNotEmpty()) {
                var selectedIdx by remember(comp.id) { mutableIntStateOf(0) }
                val safeIdx = selectedIdx.coerceIn(0, comp.tabs.lastIndex)
                Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(spacing.columnGap)) {
                    DisableSelection {
                        TabRow(selectedTabIndex = safeIdx) {
                            comp.tabs.forEachIndexed { idx, tab ->
                                val title = A2UiParser.resolveString(tab.title, dataModel)
                                Tab(
                                    selected = safeIdx == idx,
                                    onClick = { selectedIdx = idx },
                                    text = { Text(title, fontSize = (11.5f * fontScale).sp) }
                                )
                            }
                        }
                    }
                    A2UiNode(surface, comp.tabs[safeIdx].child, dataModel, fontScale, depth + 1, onWrite, onFireAction)
                }
            }
        }

        "Divider" -> {
            if (comp.axis.equals("vertical", ignoreCase = true)) {
                VerticalDivider(modifier = Modifier.height(20.dp))
            } else {
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
            }
        }

        "Icon" -> {
            val name = A2UiParser.resolveString(comp.iconName, dataModel).lowercase()
            val path = A2UiParser.resolveString(comp.iconPath, dataModel)
            val vec = remember(path) { a2uiPathIcon(path) } ?: a2uiIcon(name) ?: when {
                name.contains("warn") || name.contains("alert") -> Icons.Default.Warning
                name.contains("check") || name.contains("done") -> Icons.Default.Check
                name.contains("close") || name.contains("cancel") -> Icons.Default.Close
                name.contains("star") -> Icons.Default.Star
                name.contains("search") -> Icons.Default.Search
                name.contains("setting") -> Icons.Default.Settings
                name.contains("person") || name.contains("user") -> Icons.Default.Person
                name.contains("notif") || name.contains("bell") -> Icons.Default.Notifications
                else -> Icons.Default.Info
            }
            Icon(
                imageVector = vec,
                contentDescription = name,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
        }

        "Image" -> {
            val url = A2UiParser.resolveString(comp.url, dataModel)
            val alt = A2UiParser.resolveString(comp.description, dataModel)
            A2UiImageView(url = url, alt = alt, fit = comp.fit, variant = comp.variant, fontScale = fontScale)
        }

        "Modal" -> {
            var open by remember(comp.id) { mutableStateOf(false) }
            val triggerId = comp.entryPointChild
            val bodyId = comp.contentChild ?: comp.child
            val triggerButton = triggerId?.let { surface.components[it] }?.takeIf { it.type == "Button" }
            DisableSelection {
                if (triggerButton != null) {
                    // 버튼이 누름을 가져가 창이 안 열리므로 같은 글의 버튼을 대신 그림
                    OutlinedButton(onClick = { open = true }) {
                        Text(buttonLabel(surface, triggerButton, dataModel), fontSize = (12f * fontScale).sp)
                    }
                } else if (triggerId != null) {
                    Box(modifier = Modifier.clickable { open = true }) {
                        val triggerComp = surface.components[triggerId]
                        if (triggerComp != null && triggerComp.type == "Text") {
                            OutlinedButton(onClick = { open = true }) {
                                Text(A2UiParser.resolveString(triggerComp.text, dataModel), fontSize = (12f * fontScale).sp)
                            }
                        } else {
                            A2UiNode(surface, triggerId, dataModel, fontScale, depth + 1, onWrite, onFireAction)
                        }
                    }
                } else {
                    OutlinedButton(onClick = { open = true }) {
                        Text(A2UiParser.resolveString(comp.label, dataModel).ifBlank { "상세 보기" }, fontSize = (12f * fontScale).sp)
                    }
                }
            }
            if (open) {
                AlertDialog(
                    onDismissRequest = { open = false },
                    text = {
                        if (bodyId != null) {
                            SelectionContainer {
                                A2UiNode(surface, bodyId, dataModel, fontScale, depth + 1, onWrite, onFireAction)
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { open = false }) { Text("닫기") }
                    }
                )
            }
        }

        "VegaChart", "Chart" -> {
            val chart = comp.chart
            if (chart != null) A2UiChartView(chart = chart, fontScale = fontScale)
            else Text("차트 데이터를 읽지 못했습니다", fontSize = (11f * fontScale).sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        "AudioPlayer" -> {
            val url = A2UiParser.resolveString(comp.url, dataModel)
            val title = A2UiParser.resolveString(comp.description, dataModel).ifBlank { "오디오" }
            A2UiAudioCard(url = url, title = title, fontScale = fontScale)
        }

        "Video" -> {
            val url = A2UiParser.resolveString(comp.url, dataModel)
            val title = A2UiParser.resolveString(comp.description, dataModel).ifBlank { "동영상" }
            val poster = A2UiParser.resolveString(comp.posterUrl, dataModel)
            Column(verticalArrangement = Arrangement.spacedBy(spacing.outerGap)) {
                if (poster.isNotBlank()) A2UiImageView(url = poster, alt = title, fit = "contain", variant = "", fontScale = fontScale)
                A2UiVideoCard(url = url, title = title, fontScale = fontScale)
            }
        }

        else -> {
            // 알 수 없는 커스텀 컴포넌트는 글과 하위 노드를 그려 내용 손실을 방지
            val unknownText = A2UiParser.resolveString(comp.text ?: comp.label, dataModel)
            if (unknownText.isNotBlank()) Text(unknownText, fontSize = (12f * fontScale).sp)
            comp.child?.let { A2UiNode(surface, it, dataModel, fontScale, depth + 1, onWrite, onFireAction) }
            for (cid in comp.children) {
                A2UiNode(surface, cid, dataModel, fontScale, depth + 1, onWrite, onFireAction)
            }
        }
    }
}

@Composable
private fun A2UiImageView(url: String, alt: String, fit: String, variant: String, fontScale: Float) {
    val contentScale = when (fit.lowercase()) {
        "cover" -> ContentScale.Crop
        "fill" -> ContentScale.FillBounds
        "none" -> ContentScale.None
        "scaledown" -> ContentScale.Inside
        else -> ContentScale.Fit
    }
    // 불러오기·쿠키·축소·확대·실패 표시는 본문 이미지와 같은 규칙
    if (variant.equals("avatar", ignoreCase = true)) {
        InlineImage(url, alt, modifier = Modifier.size(48.dp).clip(CircleShape), contentScale = contentScale, fontScale = fontScale)
    } else if (variant.equals("icon", ignoreCase = true)) {
        InlineImage(url, alt, modifier = Modifier.size(24.dp), contentScale = contentScale, fontScale = fontScale)
    } else if (variant.equals("smallFeature", ignoreCase = true)) {
        InlineImage(url, alt, modifier = Modifier.widthIn(max = 100.dp).heightIn(max = 100.dp).clip(RoundedCornerShape(8.dp)), contentScale = contentScale, fontScale = fontScale)
    } else if (variant.equals("header", ignoreCase = true)) {
        InlineImage(url, alt, modifier = Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop, fontScale = fontScale)
    } else {
        InlineImage(url, alt, modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp).clip(RoundedCornerShape(8.dp)), contentScale = contentScale, fontScale = fontScale)
    }
}

private val chartPalette = listOf(
    Color(0xFF3B82F6),
    Color(0xFF22C55E),
    Color(0xFFF59E0B),
    Color(0xFFEF4444),
    Color(0xFFA855F7),
    Color(0xFF06B6D4)
)

@Composable
private fun A2UiChartView(chart: A2UiChart, fontScale: Float) {
    if (chart.points.isEmpty()) return
    val maxVal = chart.points.maxOf { it.value }.coerceAtLeast(1f)
    val primary = MaterialTheme.colorScheme.primary
    val outline = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
        border = BorderStroke(1.dp, outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (chart.title.isNotBlank()) {
                Text(chart.title, fontSize = (12f * fontScale).sp, fontWeight = FontWeight.SemiBold)
            }
            when (chart.chartType) {
                "pie" -> {
                    val total = chart.points.sumOf { it.value.coerceAtLeast(0f).toDouble() }.toFloat().coerceAtLeast(1f)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Canvas(modifier = Modifier.size(110.dp)) {
                            var start = -90f
                            chart.points.forEachIndexed { idx, pt ->
                                val sweep = (pt.value.coerceAtLeast(0f) / total) * 360f
                                drawArc(
                                    color = chartPalette[idx % chartPalette.size],
                                    startAngle = start,
                                    sweepAngle = sweep,
                                    useCenter = true,
                                    size = Size(size.width, size.height)
                                )
                                start += sweep
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
                            chart.points.forEachIndexed { idx, pt ->
                                val pct = ((pt.value.coerceAtLeast(0f) / total) * 100f).toInt()
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Box(modifier = Modifier.size(8.dp).background(chartPalette[idx % chartPalette.size], CircleShape))
                                    Text(
                                        text = "${pt.label} (${pct}%)",
                                        fontSize = (11f * fontScale).sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
                "line" -> {
                    Canvas(modifier = Modifier.fillMaxWidth().height(120.dp)) {
                        val stepX = if (chart.points.size > 1) size.width / (chart.points.size - 1) else size.width / 2f
                        val path = Path()
                        chart.points.forEachIndexed { idx, pt ->
                            val x = idx * stepX
                            val y = size.height - (pt.value / maxVal) * (size.height - 16f) - 8f
                            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        drawPath(path, color = primary, style = Stroke(width = 4f))
                        chart.points.forEachIndexed { idx, pt ->
                            val x = idx * stepX
                            val y = size.height - (pt.value / maxVal) * (size.height - 16f) - 8f
                            drawCircle(color = primary, radius = 6f, center = Offset(x, y))
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        chart.points.forEach { pt ->
                            Text(pt.label, fontSize = (10f * fontScale).sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                    }
                }
                else -> {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        chart.points.forEachIndexed { idx, pt ->
                            val ratio = (pt.value / maxVal).coerceIn(0f, 1f)
                            val valText = if (pt.value == pt.value.toInt().toFloat()) pt.value.toInt().toString() else String.format("%.1f", pt.value)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = pt.label,
                                    fontSize = (11f * fontScale).sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.width(56.dp)
                                )
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(14.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(outline.copy(alpha = 0.25f))
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(ratio.coerceAtLeast(0.03f))
                                            .height(14.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(chartPalette[idx % chartPalette.size])
                                    )
                                }
                                Text(valText, fontSize = (11f * fontScale).sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun A2UiAudioCard(url: String, title: String, fontScale: Float) {
    val context = LocalContext.current
    var playing by remember(url) { mutableStateOf(false) }
    var player by remember(url) { mutableStateOf<MediaPlayer?>(null) }

    DisposableEffect(url) {
        onDispose {
            runCatching { player?.stop(); player?.release() }
            player = null
        }
    }

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = {
                    if (playing) {
                        runCatching { player?.stop(); player?.release() }
                        player = null
                        playing = false
                    } else if (url.isNotBlank()) {
                        runCatching {
                            val mp = MediaPlayer().apply {
                                setDataSource(url)
                                setOnPreparedListener { start(); playing = true }
                                setOnCompletionListener { playing = false }
                                setOnErrorListener { _, _, _ -> playing = false; true }
                                prepareAsync()
                            }
                            player = mp
                        }.onFailure {
                            openUrlInSamsungInternet(context, url)
                        }
                    }
                },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp)
            ) {
                Icon(if (playing) Icons.Default.Stop else Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.size(4.dp))
                Text(if (playing) "정지" else "재생", fontSize = (11.5f * fontScale).sp)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontSize = (12f * fontScale).sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (url.isNotBlank()) {
                    Text(url, fontSize = (10f * fontScale).sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun A2UiVideoCard(url: String, title: String, fontScale: Float) {
    val context = LocalContext.current
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    if (url.isNotBlank()) {
                        openUrlInSamsungInternet(context, url)
                    }
                },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp)
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.size(4.dp))
                Text("영상 열기", fontSize = (11.5f * fontScale).sp)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontSize = (12f * fontScale).sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (url.isNotBlank()) {
                    Text(url, fontSize = (10f * fontScale).sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
