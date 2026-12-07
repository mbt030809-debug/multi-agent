package com.mbta.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mbta.app.chat.A2UiComponent
import com.mbta.app.chat.A2UiParser
import com.mbta.app.chat.A2UiSurface
import com.mbta.app.chat.A2UiValue

/**
 * A2UI (Agent-to-User Interface) v1.0 / v0.9 선언형 UI 블록의 네이티브 Jetpack Compose 렌더러.
 * AI 응답 안의 ```a2ui 코드 블록을 Material 3 위젯으로 렌더링하고, 버튼 액션을 AI에게 전송한다.
 */
@Composable
internal fun A2UiBlock(
    rawJson: String,
    fontScale: Float = 1f,
    onAction: (String) -> Unit = {}
) {
    val surface = remember(rawJson) { A2UiParser.parse(rawJson) }
    var showRaw by remember(rawJson) { mutableStateOf(false) }

    DisableSelection {
        if (surface == null) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "A2UI (불러오는 중 또는 JSON 형식 오류)",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = rawJson.take(400),
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            return@DisableSelection
        }

        val dataModel = remember(rawJson) {
            mutableStateMapOf<String, Any?>().apply { putAll(surface.initialData) }
        }
        // 중첩 경로 변경 시에도 리컴포지션을 보장하기 위한 버전 카운터
        var dataVersion by remember(rawJson) { mutableIntStateOf(0) }
        var lastActionLabel by remember(rawJson) { mutableStateOf<String?>(null) }

        fun writePath(value: A2UiValue?, newVal: Any?) {
            if (value is A2UiValue.Path) {
                A2UiParser.setPath(dataModel, value.path, newVal)
                dataVersion++
            }
        }

        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "A2UI",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = if (showRaw) "UI 보기" else "JSON",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable { showRaw = !showRaw }
                    )
                }

                if (showRaw) {
                    Text(
                        text = rawJson,
                        fontSize = (10.5f * fontScale).sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    // dataVersion 을 읽어 중첩 데이터 모델 변경 시 재렌더
                    @Suppress("UNUSED_EXPRESSION")
                    dataVersion
                    A2UiNode(
                        surface = surface,
                        componentId = surface.rootId,
                        dataModel = dataModel,
                        fontScale = fontScale,
                        depth = 0,
                        onWrite = ::writePath,
                        onFireAction = { act ->
                            val msg = A2UiParser.formatActionMessage(act, dataModel)
                            lastActionLabel = act.name
                            onAction(msg)
                        }
                    )
                }

                lastActionLabel?.let { actName ->
                    Text(
                        text = "✓ '$actName' 전송됨",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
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
                verticalArrangement = Arrangement.spacedBy(8.dp)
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
                "center" -> Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
                "end" -> Arrangement.spacedBy(8.dp, Alignment.End)
                "spacebetween", "space_between" -> Arrangement.SpaceBetween
                "spacearound", "space_around" -> Arrangement.SpaceAround
                else -> Arrangement.spacedBy(8.dp)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = vAlign,
                horizontalArrangement = hArr
            ) {
                for (cid in comp.children) {
                    A2UiNode(surface, cid, dataModel, fontScale, depth + 1, onWrite, onFireAction)
                }
            }
        }

        "Card" -> {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    comp.child?.let { A2UiNode(surface, it, dataModel, fontScale, depth + 1, onWrite, onFireAction) }
                    for (cid in comp.children) {
                        A2UiNode(surface, cid, dataModel, fontScale, depth + 1, onWrite, onFireAction)
                    }
                }
            }
        }

        "List" -> {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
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
                        MarkdownText(txt, fontScale)
                    } else {
                        Text(txt, fontSize = (12f * fontScale).sp)
                    }
                }
            }
        }

        "Button" -> {
            val labelText = comp.child?.let { cid ->
                val childComp = surface.components[cid]
                if (childComp != null && childComp.type == "Text") {
                    A2UiParser.resolveString(childComp.text, dataModel)
                } else null
            } ?: A2UiParser.resolveString(comp.label, dataModel).ifBlank { comp.action?.name ?: "실행" }
            val onClick = {
                comp.action?.let(onFireAction)
                Unit
            }
            when (comp.variant.lowercase()) {
                "borderless", "text" -> TextButton(
                    onClick = onClick,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) { Text(labelText, fontSize = (12f * fontScale).sp) }
                "secondary", "outlined" -> OutlinedButton(
                    onClick = onClick,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) { Text(labelText, fontSize = (12f * fontScale).sp) }
                else -> Button(
                    onClick = onClick,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                ) { Text(labelText, fontSize = (12f * fontScale).sp) }
            }
        }

        "TextField", "DateTimeInput" -> {
            val lbl = A2UiParser.resolveString(comp.label, dataModel)
            val cur = A2UiParser.resolveString(comp.value, dataModel)
            val isPassword = comp.variant.equals("obscured", ignoreCase = true)
            val isNumber = comp.variant.equals("number", ignoreCase = true)
            val isMultiline = comp.variant.equals("longText", ignoreCase = true)
            OutlinedTextField(
                value = cur,
                onValueChange = { onWrite(comp.value, it) },
                label = if (lbl.isNotBlank()) ({ Text(lbl, fontSize = (11.5f * fontScale).sp) }) else null,
                singleLine = !isMultiline,
                maxLines = if (isMultiline) 4 else 1,
                visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = if (isNumber) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
                modifier = Modifier.fillMaxWidth()
            )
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
                    valueRange = comp.min..comp.max.coerceAtLeast(comp.min + 1f)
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
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (lbl.isNotBlank()) {
                    Text(lbl, fontSize = (11.5f * fontScale).sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    for (opt in comp.options) {
                        val optLabel = A2UiParser.resolveString(opt.label, dataModel)
                        val isSel = opt.value in selectedSet
                        FilterChip(
                            selected = isSel,
                            onClick = {
                                if (multi) {
                                    val next = if (isSel) selectedSet - opt.value else selectedSet + opt.value
                                    onWrite(comp.value, next.toList())
                                } else {
                                    onWrite(comp.value, listOf(opt.value))
                                }
                            },
                            label = { Text(optLabel, fontSize = (11.5f * fontScale).sp) }
                        )
                    }
                }
            }
        }

        "Tabs" -> {
            if (comp.tabs.isNotEmpty()) {
                var selectedIdx by remember(comp.id) { mutableIntStateOf(0) }
                val safeIdx = selectedIdx.coerceIn(0, comp.tabs.lastIndex)
                Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
            val vec = when {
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

        else -> {
            // 알 수 없는 커스텀 컴포넌트는 하위 노드가 있으면 렌더링해 내용 손실을 방지
            comp.child?.let { A2UiNode(surface, it, dataModel, fontScale, depth + 1, onWrite, onFireAction) }
            for (cid in comp.children) {
                A2UiNode(surface, cid, dataModel, fontScale, depth + 1, onWrite, onFireAction)
            }
        }
    }
}
