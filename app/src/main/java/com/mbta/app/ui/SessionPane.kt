package com.mbta.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.TextUnit
import com.mbta.app.ui.common.rememberWorkLabel
import com.mbta.app.model.answerStats
import com.mbta.app.model.WorkStat
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GppMaybe
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material.icons.filled.ViewColumn
import androidx.compose.material.icons.filled.ViewStream
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import com.mbta.app.chat.attMarkerRegex
import com.mbta.app.chat.codeFenceRegex
import com.mbta.app.chat.detectQuestionPrompt
import com.mbta.app.chat.dismissKey
import com.mbta.app.chat.toggleChoice
import com.mbta.app.chat.parseAskMarker
import com.mbta.app.chat.stripAttMarker
import com.mbta.app.model.supportsOrch
import com.mbta.app.R
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.repeatOnLifecycle
import com.mbta.app.agent.AgentGateway
import com.mbta.app.agent.stripAskMarker
import com.mbta.app.model.InterruptedMessages
import com.mbta.app.agent.withAskMarker
import com.mbta.app.chat.AttachmentEntry
import com.mbta.app.chat.CollapsibleMessageParser
import com.mbta.app.chat.HandoffText
import com.mbta.app.chat.ProgressLogSection
import com.mbta.app.model.AgentSession
import com.mbta.app.model.AgentTokenUsage
import com.mbta.app.model.AiConnection
import com.mbta.app.model.labelIn
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.CustomSkill
import com.mbta.app.model.MessageRole
import com.mbta.app.model.Project
import com.mbta.app.ui.common.ModelDropdownMenu
import com.mbta.app.ui.common.rememberDynamicModels
import com.mbta.app.model.availableEffortsFor
import com.mbta.app.model.availableModelsFor
import com.mbta.app.model.bridgeKind
import com.mbta.app.model.defaultModelFor
import com.mbta.app.model.displayLabel
import com.mbta.app.model.extractParenEffort
import com.mbta.app.model.formatResetSummary
import com.mbta.app.model.formatTokens
import com.mbta.app.model.isHiddenWebBridge
import com.mbta.app.model.readsWebEffort
import com.mbta.app.model.stripParenEffort
import com.mbta.app.model.usesHiddenWebBridge
import com.mbta.app.network.WorkspaceClient
import com.mbta.app.model.WebQueries
import com.mbta.app.webview.WebHost
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal data class FileRef(val name: String, val url: String?, val path: String?)

private const val FILE_EXTS = "apk|zip|pdf|png|jpe?g|gif|webp|mp4|mp3|csv|xlsx?|docx?|pptx?|tar|gz|7z|html?|txt|md|json|log"
private val copyPathRegex = Regex("(?:~/|/(?:data|sdcard|storage|home|etc|usr|tmp)/)[^\\s<>)\"'`\\]]+")
private val pathTailHangul = Regex("(?<=[A-Za-z0-9_.\\-])[가-힣]+$")

/**
 * 경로 끝에 붙은 문장부호와 한국어 조사(예: `/usr/local/bin/bh로`, `a.kt에서`)를 뗌.
 * 영문·숫자 바로 뒤에 붙은 한글만 떼므로 한글 폴더·파일 이름(`~/문서/보고서`)은 그대로 둠
 */
internal fun cleanPathTail(raw: String): String {
    var p = raw
    while (true) {
        val before = p
        p = p.trimEnd('.', ',', ';', ':', '!', '?', '…', '。', '、')
        pathTailHangul.find(p)?.let { p = p.substring(0, it.range.first) }
        if (p == before) return p
    }
}

/** 원문보기에서 복사 버튼으로 보일 경로 (주소 안의 경로는 뺌) */
internal fun extractCopyPaths(text: String, urls: List<String>, limit: Int = 4): List<String> =
    copyPathRegex.findAll(text).map { cleanPathTail(it.value) }
        .filter { p -> urls.none { it.contains(p) } }
        .distinct().take(limit).toList()

private val mdFileLinkRegex = Regex("\\[([^\\]\\n]+)]\\((https?://[^)\\s]+)\\)")
// agy 는 기기의 파일을 [이름](file:///경로) 로 돌려줌
private val fileSchemeLinkRegex = Regex("\\[([^\\]\\n]+)]\\(file://(/[^)\\s]+)\\)")
private val plainFileUrlRegex = Regex("https?://[^\\s)\\]>\"']+?\\.(?:$FILE_EXTS)(?:\\?[^\\s)\\]>\"']*)?(?=[\\s)\\]>\"',;]|$)", RegexOption.IGNORE_CASE)
private val localFilePathRegex = Regex("(?<![\\w:/.])(?:~|/storage|/sdcard|/data/data/com\\.termux)(?:/[\\w.\\-가-힣()+]+)+\\.(?:$FILE_EXTS)\\b", RegexOption.IGNORE_CASE)

private fun canonicalLocalPath(raw: String): String {
    val home = "/data/data/com.termux/files/home"
    var p = raw.trim()
    if (p.startsWith("~/")) p = "$home/${p.removePrefix("~/")}"
    if (p.startsWith("$home/storage/downloads/")) {
        p = "/storage/emulated/0/Download/${p.removePrefix("$home/storage/downloads/")}"
    } else if (p.startsWith("$home/storage/shared/")) {
        p = "/storage/emulated/0/${p.removePrefix("$home/storage/shared/")}"
    } else if (p.startsWith("/sdcard/")) {
        p = "/storage/emulated/0/${p.removePrefix("/sdcard/")}"
    }
    return p
}

private fun isLocalhostUrl(url: String): Boolean =
    url.startsWith("http://127.0.0.1:", ignoreCase = true) ||
        url.startsWith("http://localhost:", ignoreCase = true)

/** AI 응답에서 내려받을 수 있는 파일(링크/기기 경로) 목록 추출 — 다운로드 버튼용 */
internal fun extractFileRefs(text: String): List<FileRef> {
    if (text.isBlank()) return emptyList()
    val out = LinkedHashMap<String, FileRef>()
    val localFileNames = mutableSetOf<String>()
    val localhostUrlNames = mutableSetOf<String>()
    // 본문에 이미 이미지로 그린 주소는 파일 카드를 만들지 않음
    val noCode = com.mbta.app.model.WebMedia.withoutImages(text.replace(codeFenceRegex, " "))

    fun addLocal(path: String) {
        val canon = canonicalLocalPath(path)
        val fname = canon.substringAfterLast('/')
        val fnameKey = fname.lowercase()
        // 같은 파일명의 localhost HTTP 링크가 이미 있으면 중복 추가하지 않음
        if (fnameKey in localhostUrlNames) return
        if (out.putIfAbsent("path:$canon", FileRef(fname, null, path)) == null) {
            localFileNames.add(fnameKey)
        }
    }

    fun addUrl(url: String, label: String) {
        val last = url.substringBefore('?').substringAfterLast('/')
        val name = label.ifBlank { last }
        val fnameKey = last.lowercase()
        // 같은 파일명의 기기 파일이 이미 있고 localhost 링크라면 중복 제거
        if (isLocalhostUrl(url) && fnameKey in localFileNames) return
        if (out.putIfAbsent("url:$url", FileRef(name, url, null)) == null && isLocalhostUrl(url)) {
            localhostUrlNames.add(fnameKey)
        }
    }

    mdFileLinkRegex.findAll(noCode).forEach { m ->
        val url = m.groupValues[2]
        val label = m.groupValues[1].removePrefix("📎").trim()
        val isFile = Regex("\\.(?:$FILE_EXTS)$", RegexOption.IGNORE_CASE).containsMatchIn(url.substringBefore('?')) ||
            Regex("\\.(?:$FILE_EXTS)$", RegexOption.IGNORE_CASE).containsMatchIn(label) || url.contains("/download", true) || url.contains("/files/", true)
        if (isFile) addUrl(url, label)
    }
    fileSchemeLinkRegex.findAll(noCode).forEach { m ->
        val path = java.net.URLDecoder.decode(m.groupValues[2].replace("+", "%2B"), "UTF-8")
        if (Regex("\\.(?:$FILE_EXTS)$", RegexOption.IGNORE_CASE).containsMatchIn(path)) {
            addLocal(path)
        }
    }
    plainFileUrlRegex.findAll(noCode).forEach { m ->
        addUrl(m.value, "")
    }
    localFilePathRegex.findAll(noCode).forEach { m ->
        addLocal(m.value)
    }
    return out.values.take(6).toList()
}

@Composable
private fun FileRefCards(refs: List<FileRef>, fromWeb: Boolean) {
    if (refs.isEmpty()) return
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Column(modifier = Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        refs.forEach { ref ->
            // 카드마다 따로 만든 함수: 파일이 있는지 확인되기 전에는 그리지 않고 건너뛰는데, 건너뛴 자리에서 기억 칸이 늘면 화면이 깨지므로 함수 경계 안에서 건너뜀
            androidx.compose.runtime.key(ref.url ?: ref.path ?: ref.name) { FileRefCard(ref, fromWeb, ctx) }
        }
    }
}

/** 앱에서 질문을 '무시/닫기' 하면 웹 화면의 질문 카드도 '건너뛰기'로 닫음 */
private fun skipWebCard(
    context: android.content.Context,
    gateway: AgentGateway,
    connection: AiConnection?,
    sessionId: String,
    onClosed: () -> Unit
) {
    if (connection == null || !connection.usesHiddenWebBridge()) return
    gateway.skipWebQuestion(com.mbta.app.model.webSessionKey(connection.id, sessionId)) { ok ->
        if (ok) onClosed()
        else android.widget.Toast.makeText(context, "건너뛰지 못함 · 다시 시도", android.widget.Toast.LENGTH_SHORT).show()
    }
}

/** 로그인 경고를 이미 닫은 연결 (앱이 켜진 동안만 기억) */
private val loginWarningDismissed = mutableSetOf<String>()

/** 모든 세션이 함께 쓰는 입력 초안(글 + 전송 전 첨부) 보관소 (메모리 전용) */
class SessionDraftStore {
    val textState: androidx.compose.runtime.MutableState<String> = androidx.compose.runtime.mutableStateOf("")
    val attsState: androidx.compose.runtime.MutableState<List<PendingAttachment>> =
        androidx.compose.runtime.mutableStateOf(emptyList())
}

data class PendingAttachment(
    val name: String,
    val mimeType: String,
    val bytes: ByteArray,
    val uri: Uri? = null,
    val prebuiltRawBlock: String = "",
    val prebuiltSize: Long = -1L,
    val prebuiltThumbPath: String = ""
)

private data class SlashSkill(
    val command: String,
    val title: String,
    val description: String,
    val promptTemplate: String = "",
    val isAction: Boolean = false
)

private val builtInSkills = listOf(
    SlashSkill("/plan", "플랜 작성", "단계별 구현 계획 수립", "다음 작업의 단계별 구현 플랜을 작성해줘:\n"),
    SlashSkill("/review", "코드·문서 리뷰", "버그, 보안, 개선점 점검", "다음 내용을 리뷰하고 문제점과 개선안을 알려줘:\n"),
    SlashSkill("/fix", "오류 분석·해결", "원인 파악 및 수정 코드 제안", "다음 오류의 원인을 분석하고 해결 방법을 알려줘:\n"),
    SlashSkill("/summary", "핵심 요약", "3줄 요약 및 액션 아이템", "다음 내용을 핵심 3줄과 액션 아이템으로 요약해줘:\n"),
    SlashSkill("/refactor", "리팩토링", "가독성·성능 개선", "다음 코드를 더 깔끔하고 효율적으로 리팩토링해줘:\n"),
    SlashSkill("/translate", "번역", "자연스러운 한/영 번역", "다음 내용을 자연스럽게 번역해줘:\n"),
    SlashSkill("/handoff", "세션 전달 요약", "다른 AI에게 넘길 컨텍스트 정리", "지금까지의 대화 핵심과 현재 상태를 다른 AI가 바로 이어서 작업할 수 있게 요약해줘."),
    SlashSkill("/clear", "대화 초기화", "현재 세션 메시지 비우기", isAction = true)
)

@Composable
fun SessionPane(
    session: AgentSession,
    connection: AiConnection?,
    enabledConnections: List<AiConnection>,
    customSkills: List<CustomSkill>,
    tokenUsage: AgentTokenUsage?,
    isLoggedIn: Boolean,
    isSending: Boolean,
    onSendMessage: (String) -> Unit,
    onSendNow: (String) -> Unit = onSendMessage,
    /** '빠르게 보내기' (오케를 거치지 않음) */
    onSendDirect: (String) -> Unit = onSendMessage,
    /** '오케 보내기' (웹·터미널 제외 모든 세션에서 오케 동작) */
    onSendOrch: (String) -> Unit = onSendMessage,
    onRetryLast: () -> Unit,
    onClearSession: () -> Unit,
    onSelectModel: (String) -> Unit,
    /** 머리줄 회사 마크를 누르면: 이 세션의 AI(오케 역할별 또는 단일)를 바꾸는 창을 엶 */
    onChangeAi: () -> Unit = {},
    onSelectEffort: (String) -> Unit = {},
    showModelControls: Boolean = true,
    /** 이 세션을 다른 세션에 전달하는 창을 엶 */
    onHandoff: () -> Unit,
    onOpenTokenDashboard: () -> Unit,
    onOpenSettings: () -> Unit,
    onLoginConnection: (AiConnection) -> Unit,
    onViewWeb: (AiConnection) -> Unit,
    webQueries: WebQueries,
    webHost: WebHost,
    gateway: AgentGateway,
    queuedMessages: List<String> = emptyList(),
    /** 웹에 지금 떠 있는 AI 질문 카드(JSON). 없으면 null */
    webQuestion: String? = null,
    /** 오케 v2 진행 중일 때 채팅 하단에 표시할 현재 단계 문구. 없으면 null */
    liveOrchStatusText: String? = null,
    /** 오케가 일하는 동안의 시간과 토큰 (메인과 워커의 합계) */
    orchWork: () -> WorkStat? = { null },
    /** 이 세션에 오케 v2 이력이 있는지 (오케 카드의 A2UI 버튼을 오케 플래너로 라우팅) */
    hasOrchHistory: Boolean = false,
    /** 웹이 작업 중일 때의 상태(JSON). 아니면 null */
    webActivity: String? = null,
    onWebQuestionClosed: () -> Unit = {},
    /** 질문창에서 보낸 답 (웹·CLI 질문은 새 글로 보내지 않으므로 화면에 내 말풍선으로 남김) */
    onQuestionAnswered: (String) -> Unit = {},
    /** 다시 켠 리모트 세션의 원격 주소가 바뀌었을 때 (Antigravity) */
    onWebUrlChanged: (String) -> Unit = {},
    onCancelSending: () -> Unit = {},
    onRetryStalled: () -> Unit = {},
    onRemoveQueued: (Int) -> Unit = {},
    onSendQueuedNow: (Int) -> Unit = {},
    onRenameSession: (String) -> Unit = {},
    onTogglePinSession: () -> Unit = {},
    availableFolders: List<String> = emptyList(),
    onUpdateSessionFolder: (String) -> Unit = {},
    onUpdateSessionRole: (role: String, pinnedByUser: Boolean) -> Unit = { _, _ -> },
    drafts: SessionDraftStore? = null,
    onCompactSession: () -> Unit = {},
    /** 폴더 메인창: 메인과 팀 세션을 한 번에 압축 */
    onCompactFolder: () -> Unit = {},
    /** 폴더 메인창: 아카이브된 완료 서브 개수 및 열람·복원 창 열기 */
    archivedSubCount: Int = 0,
    onOpenArchivedSubs: () -> Unit = {},
    /** AI 가 컨텍스트를 압축하는 중이면 시작 시각(ms), 아니면 0 */
    compactingSince: Long = 0L,
    onToggleSkipPermissions: () -> Unit = {},
    projectWorkDir: String = "",
    modifier: Modifier = Modifier
) {
    // 입력창의 글/첨부는 모든 세션이 같은 것을 공유(앱이 켜진 동안만): 세션을 옮기거나 설정에 다녀와도 그대로 유지
    val inputState = remember(drafts) { drafts?.textState ?: mutableStateOf("") }
    val attachmentsState = remember(drafts) { drafts?.attsState ?: mutableStateOf<List<PendingAttachment>>(emptyList()) }
    var inputText by inputState
    var attachments by attachmentsState
    // 대기큐·이전 메시지의 첨부 마커(<<ATT>>, [📎 첨부: ...])를 분리해 입력창에는 순수 글자만, 첨부칩에는 첨부 항목을 복원
    fun restoreMessageToInput(raw: String) {
        val msgAtts = parseAttMarker(raw)
        val fullText = stripAttMarker(raw)
        val parsed = CollapsibleMessageParser.parseUserMessageAttachments(
            fullText,
            msgAtts.map { AttachmentEntry(name = it.name, size = it.size, thumbPath = it.thumbPath, mime = it.mime) }
        )
        val body = if (parsed.attachments.isNotEmpty() && parsed.bodyText == "첨부한 파일을 확인해줘.") "" else parsed.bodyText
        if (body.isNotBlank()) {
            inputText = if (inputText.isBlank()) body else inputText.trimEnd() + "\n" + body
        }
        val restored = parsed.attachments.filterNot { it.failed }.map { a ->
            PendingAttachment(
                name = a.name,
                mimeType = a.mime.ifBlank { if (a.thumbPath.isNotBlank()) "image/*" else "application/octet-stream" },
                bytes = ByteArray(0),
                prebuiltRawBlock = a.rawBlock,
                prebuiltSize = a.size,
                prebuiltThumbPath = a.thumbPath
            )
        }
        if (restored.isNotEmpty()) attachments = attachments + restored
    }
    // 팬딩으로 닫힌 웹 창은 글을 쓰기 시작하면 미리 열어 전송 대기를 줄임 (입력 중에는 닫히지 않음)
    val hasInputText = inputText.isNotBlank()
    LaunchedEffect(session.id, hasInputText) {
        if (hasInputText && connection != null && connection.kind.isHiddenWebBridge()) {
            webHost.prewake(
                com.mbta.app.model.webSessionKey(connection.id, session.id),
                session.webConversationUrl.ifBlank { connection.endpointUrl }
            )
        }
    }
    // 세션을 열면 웹 창을 미리 열어 모델 메뉴·첫 전송 대기를 줄임 (쓰지 않으면 잠시 뒤 다시 닫힘)
    LaunchedEffect(session.id, connection?.id) {
        if (connection != null && connection.kind.isHiddenWebBridge()) {
            webHost.prewake(
                com.mbta.app.model.webSessionKey(connection.id, session.id),
                session.webConversationUrl.ifBlank { connection.endpointUrl }
            )
        }
    }
    // 인수인계 요약 중인 세션
    val isSummarizing = session.messages.any { it.role == MessageRole.SYSTEM && it.content.startsWith(HandoffText.PROGRESS_PREFIX) }
    var showCustomModelDialog by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var showRoleDialog by remember { mutableStateOf(false) }
    var dismissedQuestionMsgId by remember(session.id) { mutableStateOf("") }
    var showQuotaDetail by remember { mutableStateOf(false) }
    var showCompactConfirmDialog by remember { mutableStateOf(false) }
    // 로그인이 필요한 웹 연결이면 팝업으로 경고 (시작 직후 로그인 확인 중 깜빡임을 피하려고 잠깐 기다린 뒤 표시)
    var showLoginWarning by remember { mutableStateOf(false) }
    val needsLogin = connection != null && connection.kind.isHiddenWebBridge() && !isLoggedIn
    androidx.compose.runtime.LaunchedEffect(connection?.id, needsLogin) {
        if (needsLogin && connection != null && connection.id !in loginWarningDismissed) {
            kotlinx.coroutines.delay(2500L)
            showLoginWarning = true
        } else {
            showLoginWarning = false
        }
    }
    var expandedQuestionMsgId by remember(session.id) { mutableStateOf<String?>(null) }
    // 질문이 여러 개일 때: 지금 몇 번째 질문인지와 앞에서 모은 답 (마지막 질문에서 한 번에 보냄). 새 메시지가 오면 처음부터
    val cliQuestion = com.mbta.app.terminal.CliPtyBridge.questionMap[session.id]
    var askStep by remember(session.id, session.messages.lastOrNull()?.id, cliQuestion) { mutableStateOf(0) }
    val askAnswers = remember(session.id, session.messages.lastOrNull()?.id, cliQuestion) { mutableStateListOf<String>() }
    var autoOpenedQuestionMsgId by remember(session.id) { mutableStateOf("") }
    var autoApprovedMsgId by remember(session.id) { mutableStateOf("") }
    val listState = remember(session.id) {
        androidx.compose.foundation.lazy.LazyListState(
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffset = 0
        )
    }
    val context = LocalContext.current
    val uiPrefs = remember(context) { context.getSharedPreferences("mbta_ui_prefs", android.content.Context.MODE_PRIVATE) }
    var zoomScale by remember { mutableFloatStateOf(uiPrefs.getFloat("chat_zoom_scale", 1f).coerceIn(0.7f, 1.8f)) }
    fun updateZoom(newScale: Float) {
        val clamped = newScale.coerceIn(0.7f, 1.8f)
        zoomScale = clamped
        uiPrefs.edit().putFloat("chat_zoom_scale", clamped).apply()
    }
    val paneScope = rememberCoroutineScope()
    // 질문창 손잡이를 끄는 동안: 질문창이 대화창 위를 덮어 그리고, 대화창은 같은 자리를 유지(아래 여백만큼 비워 둠)
    val sheetStartPx = remember { floatArrayOf(0f) }
    var sheetDragging by remember { mutableStateOf(false) }
    val sheetDensity = androidx.compose.ui.platform.LocalDensity.current
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val added = mutableListOf<PendingAttachment>()
        var skippedLarge = 0
        for (uri in uris) {
            runCatching {
                val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
                var name = "attachment"
                context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && c.moveToFirst()) name = c.getString(idx) ?: name
                }
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@runCatching
                if (bytes.size <= 10 * 1024 * 1024) {
                    added.add(PendingAttachment(name, mime, bytes, uri))
                } else {
                    skippedLarge++
                }
            }
        }
        if (added.isNotEmpty()) {
            attachments = attachments + added
        }
        if (skippedLarge > 0) {
            android.widget.Toast.makeText(context, "10MB 초과 파일 ${skippedLarge}개는 제외되었습니다.", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(session.id, session.messages.size, session.messages.lastOrNull()?.id) {
        if (session.messages.isNotEmpty()) {
            listState.scrollToItem(0)
        }
    }

    // Termux 터미널 세션: AI 가 아니므로 모델·역할·한도·전달·오케·자동 승인·첨부·Keep going 을 숨기고 보내기만 둠
    val isTerminal = connection?.kind == ConnectionKind.TERMUX_CLI

    Column(
        modifier = modifier
            .background(MaterialTheme.colorScheme.background)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(30.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 정사각형 둥근 네모 버튼: 테두리·안쪽 배경색 통일, 가로세로 동일(22dp)
                val modelBtnColor = MaterialTheme.colorScheme.surfaceVariant
                Surface(
                    onClick = { onChangeAi() },
                    shape = RoundedCornerShape(6.dp),
                    color = modelBtnColor,
                    border = BorderStroke(1.dp, modelBtnColor),
                    modifier = Modifier.padding(end = 5.dp).size(22.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        ProviderMarkIcon(connection = connection, size = 14.dp)
                    }
                }
                Text(
                    text = session.title.ifBlank { connection?.labelIn(enabledConnections) ?: "연결 없음" },
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .widthIn(max = 110.dp)
                        .clickable { showRenameDialog = true }
                        .padding(end = 2.dp)
                )
            }
            IconButton(
                onClick = {
                    val willPin = !session.isPinned
                    onTogglePinSession()
                    android.widget.Toast.makeText(
                        context,
                        if (willPin) "📌 좌측 고정됨" else "핀 고정 해제",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                },
                modifier = Modifier.size(22.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.PushPin,
                    contentDescription = if (session.isPinned) "핀 고정 해제" else "좌측에 핀 고정",
                    tint = if (session.isPinned) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.size(13.dp)
                )
            }
            if (!isTerminal) {
                Spacer(modifier = Modifier.size(4.dp))
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = if (session.role.isNotBlank()) {
                        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.75f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                    },
                    modifier = Modifier.clickable { showRoleDialog = true }
                ) {
                    Text(
                        text = session.role.ifBlank { "+ 역할" },
                        fontSize = 9.sp,
                        color = if (session.role.isNotBlank()) MaterialTheme.colorScheme.onSecondaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .widthIn(max = 88.dp)
                            .padding(horizontal = 5.dp, vertical = 1.dp)
                    )
                }
            }
            // 모델 선택은 좌측 둥근 테두리 아이콘 버튼으로 통일 (중복 텍스트 칩 제거)
            Spacer(modifier = Modifier.weight(1f))

            if (connection != null && !isTerminal) {
                val customLim = tokenUsage?.customLimit
                // 이 세션의 사용자·AI 대화 기록 본문 기준 컨텍스트 토큰 추정치
                val historyCtxTokens = session.messages.sumOf { (it.content.length / 3L).coerceAtLeast(0L) }
                val totalTok = tokenUsage?.totalTokens ?: historyCtxTokens
                // 5시간 한도의 초기화 시각이 지났으면 새 창이 열린 것이므로 100%
                val remPct = tokenUsage?.let { u ->
                    u.quotaPercent?.let { p -> if (u.quotaResetFiveHourMs > 0L && System.currentTimeMillis() >= u.quotaResetFiveHourMs) 100 else p }
                }
                val customRemPct = com.mbta.app.model.customRemainingPercent(customLim, totalTok)
                val effectiveRemPct = remPct?.toDouble() ?: customRemPct
                val badgeText = when {
                    remPct != null -> "$remPct%"
                    customRemPct != null -> "남음 ${customRemPct.roundToInt()}%"
                    else -> null
                }
                val isDarkBg = MaterialTheme.colorScheme.background.luminance() < 0.5f
                val ctxColor = when {
                    historyCtxTokens >= 300_000L -> MaterialTheme.colorScheme.error
                    historyCtxTokens >= 50_000L -> if (isDarkBg) androidx.compose.ui.graphics.Color(0xFFFACC15) else androidx.compose.ui.graphics.Color(0xFFCA8A04)
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f),
                    modifier = Modifier
                        .padding(end = if (badgeText != null) 4.dp else 2.dp)
                        .clickable { showCompactConfirmDialog = true }
                ) {
                    Text(
                        text = "대화 ${formatTokens(historyCtxTokens)}",
                        fontSize = 9.5.sp,
                        color = ctxColor,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                    )
                }
                if (badgeText != null) {
                    val badgeColor = when {
                        effectiveRemPct != null && effectiveRemPct <= 15.0 -> MaterialTheme.colorScheme.error
                        effectiveRemPct != null && effectiveRemPct <= 35.0 -> com.mbta.app.ui.common.AppStatusColors.Warning
                        else -> MaterialTheme.colorScheme.primary
                    }
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f),
                        modifier = Modifier
                            .padding(end = 2.dp)
                            // 실제 한도 정보가 있으면 상세(5시간·주간 남은 양과 초기화 시각)를, 없으면 토큰 대시보드를 염
                            .clickable { if (remPct != null) showQuotaDetail = true else onOpenTokenDashboard() }
                    ) {
                        Text(
                            text = badgeText,
                            fontSize = 9.5.sp,
                            color = badgeColor,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                }
            }

            val skyBlue = androidx.compose.ui.graphics.Color(0xFF38BDF8)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                if (connection != null && connection.kind.isHiddenWebBridge()) {
                    // 로그인 상태 배지는 표시하지 않음 (로그인이 필요하면 팝업으로 경고)
                    Surface(
                        onClick = { onViewWeb(connection) },
                        shape = RoundedCornerShape(6.dp),
                        color = androidx.compose.ui.graphics.Color.Transparent,
                        modifier = Modifier.size(26.dp)
                    ) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.Visibility,
                                contentDescription = "숨김 화면 보기",
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                }

                if (!isTerminal && session.messages.isNotEmpty() && enabledConnections.isNotEmpty()) {
                    Surface(
                        onClick = onHandoff,
                        shape = RoundedCornerShape(6.dp),
                        color = androidx.compose.ui.graphics.Color.Transparent,
                        modifier = Modifier.size(26.dp)
                    ) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_handoff),
                                contentDescription = "세션 전달",
                                tint = skyBlue,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                }

                if (!isTerminal) Surface(
                    onClick = {
                        val nextOn = !session.skipPermissions
                        onToggleSkipPermissions()
                        android.widget.Toast.makeText(
                            context,
                            if (nextOn) "⚡ 자동 승인 켬" else "🔒 자동 승인 끔",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    },
                    shape = RoundedCornerShape(6.dp),
                    color = if (session.skipPermissions) {
                        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.85f)
                    } else {
                        androidx.compose.ui.graphics.Color.Transparent
                    },
                    modifier = Modifier.size(26.dp)
                ) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (session.skipPermissions) Icons.Default.GppMaybe else Icons.Default.Shield,
                            contentDescription = "권한 자동 승인 토글",
                            tint = if (session.skipPermissions) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }
            }

        }

        if (connection == null) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("연결된 AI / CLI가 없습니다", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Text(
                            text = "설정에서 AI를 연결해 주세요.",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(onClick = onOpenSettings) {
                            Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text("연결 설정 열기")
                        }
                    }
                }
            }
        } else {
            // 웹 답변이 한동안 멈추면 대화창 안에서 알려주고, 어떻게 할지는 사용자가 정함
            var stalledSec by remember(session.id) { mutableStateOf(0L) }
            val stallLifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle
            LaunchedEffect(session.id, isSending, stallLifecycle) {
                stallLifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                    stalledSec = 0L
                    while (isSending) {
                        kotlinx.coroutines.delay(5000L)
                        stalledSec = webQueries.stalledSeconds(session.id)
                    }
                }
            }
            val liveWebActivityText = remember(webActivity, webQuestion) {
                if (webActivity != null && webQuestion == null) formatWebActivityText(webActivity) else null
            }
            val stalledWithNoDetail = webActivity == null || (!hasDetailedWebActivity(webActivity) && stalledSec >= 60L)
            val showStallInChat = isSending && !isSummarizing && stalledSec > 0L && webQuestion == null && stalledWithNoDetail

            LazyColumn(
                state = listState,
                reverseLayout = true,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            do {
                                val event = awaitPointerEvent()
                                if (event.changes.count { it.pressed } >= 2) {
                                    val zoom = event.calculateZoom()
                                    if (zoom != 1f) {
                                        updateZoom(zoomScale * zoom)
                                        event.changes.forEach { it.consume() }
                                    }
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    },
                contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 3.dp, bottom = 2.dp + (if (sheetDragging) with(sheetDensity) { sheetStartPx[0].toDp() } else 0.dp)),
                verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.Top)
            ) {
                if (showStallInChat) {
                    item(key = "chat_stall_notice") {
                        NoticeBar("${stalledSec}초째 멈춤 · 재시도 시 중복 가능") {
                            NoticeAction("재시도", onClick = onRetryStalled)
                            NoticeAction("중지", onClick = onCancelSending)
                        }
                    }
                }
                if (compactingSince > 0L) {
                    item(key = "chat_compacting_notice") {
                        var nowMs by remember(compactingSince) { mutableStateOf(System.currentTimeMillis()) }
                        LaunchedEffect(compactingSince) {
                            while (true) {
                                kotlinx.coroutines.delay(1000L)
                                nowMs = System.currentTimeMillis()
                            }
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                    Text(
                                        text = "컨텍스트 압축 중 · ${((nowMs - compactingSince) / 1000L).coerceAtLeast(0L)}초",
                                        fontSize = (10.5f * zoomScale).sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
                val lastIsAssistant = session.messages.lastOrNull()?.role == MessageRole.ASSISTANT
                val showChatWorkingBubble = (isSending && !isSummarizing && (!lastIsAssistant || liveOrchStatusText != null)) ||
                    (liveWebActivityText != null && !isSending)
                if (showChatWorkingBubble) {
                    item(key = "waiting_spinner") {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                    WorkingText(
                                        text = liveOrchStatusText ?: liveWebActivityText ?: "응답 대기 중...",
                                        work = { if (liveOrchStatusText != null) orchWork() else gateway.work(session.id) },
                                        fontSize = (10.5f * zoomScale).sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
                val lastMsgId = session.messages.lastOrNull()?.id
                items(session.messages.asReversed(), key = { it.id }) { msg ->
                    val isBgProgress = msg.id == lastMsgId &&
                        com.mbta.app.model.isBackgroundProgressMessage(msg)
                    val webFallbackUrl = session.webConversationUrl.ifBlank {
                        connection.endpointUrl.takeIf { it.startsWith("http://") || it.startsWith("https://") }.orEmpty()
                    }
                    val openSessionWeb: (() -> Unit)? = if (connection.usesHiddenWebBridge()) {
                        { onViewWeb(connection) }
                    } else null
                    androidx.compose.runtime.CompositionLocalProvider(
                        LocalA2UiMessageId provides msg.id,
                        LocalWebFallbackUrl provides webFallbackUrl,
                        LocalOpenSessionWeb provides openSessionWeb
                    ) {
                    ChatBubble(
                        message = msg,
                        isCli = connection.kind == ConnectionKind.TERMUX_CLI,
                        fontScale = zoomScale,
                        liveStatusText = if (isSending && msg.id == lastMsgId && liveOrchStatusText == null) liveWebActivityText else null,
                        isStreaming = ((isSending && liveOrchStatusText == null) || isBgProgress) && msg.id == lastMsgId && msg.role == MessageRole.ASSISTANT,
                        isLastMessage = msg.id == lastMsgId,
                        work = { gateway.work(session.id) },
                        onRetryLast = onRetryLast,
                        onQuoteToInput = { quoted ->
                            restoreMessageToInput(quoted)
                        },
                        onA2UiAction = { text ->
                            if (text.isNotBlank()) {
                                val fromOrchCard = msg.id.startsWith("orch_msg_") ||
                                    (hasOrchHistory && msg.role == MessageRole.ASSISTANT && msg.agentName.isBlank())
                                if (fromOrchCard && connection.supportsOrch()) onSendOrch(text)
                                else onSendMessage(text)
                            }
                        },
                        onStopSending = onCancelSending
                    )
                    }
                }
            }

            if (inputText.startsWith("@") && !inputText.contains(" ") && !inputText.contains("\n")) {
                val query = inputText.removePrefix("@").lowercase()
                val matchedConns = enabledConnections.filter {
                    it.name.lowercase().contains(query)
                }
                if (matchedConns.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp)
                            .heightIn(max = 170.dp)
                    ) {
                        LazyColumn(contentPadding = PaddingValues(6.dp)) {
                            items(matchedConns, key = { it.id }) { target ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { inputText = "@${target.name} " }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("@${target.name}", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
                                    Text(target.kind.displayLabel(), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }

            // 단순화된 슬래시 메뉴: 로컬 브리지(/commands)에서 즉시 스캔하고, 숨은 WebView 입력창은 건드리지 않음
            val slashOpen = inputText.startsWith("/") && !inputText.contains(" ") && !inputText.contains("\n")
            val bridgeCliKind = connection?.let { conn ->
                when {
                    conn.kind == ConnectionKind.REMOTE_CONTROL -> conn.bridgeKind()
                    conn.kind == ConnectionKind.REMOTE_WEB &&
                        (conn.endpointUrl.lowercase().contains("antigravity.google.com") ||
                            session.webConversationUrl.lowercase().contains("antigravity.google.com")) -> "agy"
                    conn.kind == ConnectionKind.REMOTE_WEB || conn.kind == ConnectionKind.CLAUDE_WEB -> "claude"
                    else -> null
                }
            }
            val effectiveSkillCwd = session.effectiveWorkDir(projectWorkDir)
            val isLocalCliSession = connection?.kind == ConnectionKind.REMOTE_CONTROL
            val tuiScope = rememberCoroutineScope()

            // 로컬 CLI 세션 진입 시 백그라운드 인터랙티브 TUI(PTY)를 즉시 기동해
            // / 자동완성·/config·/model 등 CLI 본체 기능을 앱 UI 위에 바로 덧씌운다
            LaunchedEffect(session.id, connection?.id, effectiveSkillCwd, isLocalCliSession, session.selectedModel, session.selectedEffort, session.skipPermissions, connection?.permissionMode, session.cliSessionId) {
                if (isLocalCliSession && bridgeCliKind != null) {
                    val activeModel = session.selectedModel.ifBlank { connection?.model.orEmpty() }
                    com.mbta.app.terminal.CliPtyBridge.ensureRunning(
                        sessionId = session.id,
                        kind = bridgeCliKind,
                        cwd = effectiveSkillCwd,
                        model = activeModel,
                        effort = session.selectedEffort,
                        skipPermissions = session.skipPermissions,
                        permissionMode = connection?.permissionMode.orEmpty(),
                        cliSessionId = session.cliSessionId
                    )
                }
            }

            // 입력창에서 `/` 입력 시 실행 중인 TUI에 그대로 동기화해 CLI가 띄우는 실시간 스킬/명령 목록을 읽어온다
            LaunchedEffect(session.id, isLocalCliSession, bridgeCliKind, effectiveSkillCwd, slashOpen, inputText) {
                if (isLocalCliSession && bridgeCliKind != null) {
                    com.mbta.app.terminal.CliPtyBridge.syncSlashPrefix(
                        sessionId = session.id,
                        kind = bridgeCliKind,
                        cwd = effectiveSkillCwd,
                        prefix = if (slashOpen) inputText else ""
                    )
                }
            }

            // 백그라운드 TUI에 /config · /model · 도구 승인 등 인터랙티브 메뉴가 열리면 네이티브 앱 UI 카드로 렌더링
            val tuiOverlay = if (isLocalCliSession) com.mbta.app.terminal.CliPtyBridge.overlayMap[session.id] else null
            var showTuiRawPreview by remember(session.id) { mutableStateOf(false) }
            if (tuiOverlay != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = tuiOverlay.title,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (tuiOverlay.subtitle.isNotBlank()) {
                                    Text(
                                        text = tuiOverlay.subtitle,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            TextButton(
                                onClick = { showTuiRawPreview = !showTuiRawPreview },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Text(if (showTuiRawPreview) "원문 숨김" else "원문", fontSize = 11.sp)
                            }
                            TextButton(
                                onClick = {
                                    showTuiRawPreview = false
                                    tuiScope.launch {
                                        com.mbta.app.terminal.CliPtyBridge.sendKey(
                                            session.id,
                                            com.mbta.app.terminal.CliPtyBridge.TuiKey.ESC
                                        )
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text("닫기 (Esc)", fontSize = 11.sp)
                            }
                        }
                        if (tuiOverlay.options.isNotEmpty()) {
                            LazyColumn(
                                modifier = Modifier.heightIn(max = 200.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                items(tuiOverlay.options, key = { "${it.index}_${it.label}" }) { opt ->
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (opt.selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                                        border = BorderStroke(
                                            1.dp,
                                            if (opt.selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                tuiScope.launch {
                                                    com.mbta.app.terminal.CliPtyBridge.selectOverlayOption(session.id, opt.index)
                                                }
                                            }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Text(
                                                text = if (opt.selected) "❯" else "·",
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (opt.selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Text(
                                                text = opt.label,
                                                fontSize = 12.sp,
                                                fontWeight = if (opt.selected) FontWeight.SemiBold else FontWeight.Normal,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.weight(1f),
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (opt.detail.isNotBlank()) {
                                                Text(
                                                    text = opt.detail,
                                                    fontSize = 11.sp,
                                                    color = MaterialTheme.colorScheme.primary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        } else if (tuiOverlay.rawLines.isNotEmpty()) {
                            Text(
                                text = tuiOverlay.rawLines.take(8).joinToString("\n"),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (showTuiRawPreview) {
                            val rawText = remember(tuiOverlay) {
                                com.mbta.app.terminal.CliPtyBridge.currentScreenPreview(session.id)
                                    .ifEmpty { tuiOverlay.rawLines }
                                    .joinToString("\n")
                            }
                            if (rawText.isNotBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = rawText,
                                        fontSize = 10.sp,
                                        lineHeight = 13.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(8.dp)
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            listOf(
                                "↑" to com.mbta.app.terminal.CliPtyBridge.TuiKey.UP,
                                "↓" to com.mbta.app.terminal.CliPtyBridge.TuiKey.DOWN,
                                "←" to com.mbta.app.terminal.CliPtyBridge.TuiKey.LEFT,
                                "→" to com.mbta.app.terminal.CliPtyBridge.TuiKey.RIGHT,
                                "Tab" to com.mbta.app.terminal.CliPtyBridge.TuiKey.TAB,
                                "Space" to com.mbta.app.terminal.CliPtyBridge.TuiKey.SPACE,
                                "Enter" to com.mbta.app.terminal.CliPtyBridge.TuiKey.ENTER
                            ).forEach { (label, key) ->
                                OutlinedButton(
                                    onClick = {
                                        tuiScope.launch {
                                            com.mbta.app.terminal.CliPtyBridge.sendKey(session.id, key)
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    modifier = Modifier.height(30.dp)
                                ) {
                                    Text(label, fontSize = 11.sp, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }

            var cliCommands by remember(connection?.id, bridgeCliKind, effectiveSkillCwd) {
                mutableStateOf<List<WorkspaceClient.CliCommand>>(emptyList())
            }
            LaunchedEffect(connection?.id, bridgeCliKind, effectiveSkillCwd, slashOpen) {
                if (cliCommands.isEmpty() || slashOpen) {
                    val fetched = if (bridgeCliKind != null) {
                        WorkspaceClient.fetchCommands(bridgeCliKind, effectiveSkillCwd)
                    } else {
                        // API·웹 AI 에서도 통합 스킬 목록을 / 팝업에 표시 (전송 시 ChatRunner 가 SKILL.md 본문으로 확장)
                        WorkspaceClient.fetchGlobalSkills().orEmpty().map {
                            WorkspaceClient.CliCommand("/${it.name}", it.description, true)
                        }
                    }
                    cliCommands = fetched
                }
            }
            if (slashOpen) {
                val query = inputText.lowercase()
                val actionSkills = builtInSkills.filter { it.isAction }
                val userSkills = customSkills.map {
                    SlashSkill(it.command, it.title, it.description, it.promptTemplate)
                }
                val liveTuiSkills = if (isLocalCliSession) {
                    com.mbta.app.terminal.CliPtyBridge.slashSuggestionsMap[session.id].orEmpty().map {
                        SlashSkill(it.command, "TUI", it.description, "${it.command} ")
                    }
                } else emptyList()
                val cliSkills = cliCommands.map {
                    SlashSkill(it.command, if (it.isSkill) "스킬" else "명령", it.description, "${it.command} ")
                }
                val templateSkills = builtInSkills.filterNot { it.isAction }
                // 우선순위: 실시간 TUI 명령·스킬 → 앱 액션(/clear·/orchestrate) → 사용자 스킬 → 로컬 스캔 스킬 → 앱 기본 템플릿
                val merged = LinkedHashMap<String, SlashSkill>()
                (liveTuiSkills + actionSkills + userSkills + cliSkills + templateSkills).forEach { s ->
                    merged.putIfAbsent(s.command, s)
                }
                val qBody = query.removePrefix("/")
                val matched = merged.values.filter {
                    it.command.lowercase().contains(query) ||
                        it.title.lowercase().contains(qBody) ||
                        it.description.lowercase().contains(qBody)
                }.let { list ->
                    if (qBody.isEmpty()) list
                    else list.sortedBy { s ->
                        val cmd = s.command.lowercase()
                        when {
                            cmd == query -> 0
                            cmd.startsWith(query) -> 1
                            cmd.contains(query) -> 2
                            s.title.lowercase().contains(qBody) -> 3
                            else -> 4
                        }
                    }
                }
                if (matched.isNotEmpty()) {
                    val slashListState = rememberLazyListState()
                    val firstMatchedCmd = matched.firstOrNull()?.command.orEmpty()
                    LaunchedEffect(query, firstMatchedCmd, matched.size) {
                        slashListState.scrollToItem(0)
                    }
                    Surface(
                        shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp)
                            .heightIn(max = 260.dp)
                    ) {
                        LazyColumn(
                            state = slashListState,
                            contentPadding = PaddingValues(6.dp)
                        ) {
                            items(matched, key = { it.command }) { skill ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            if (skill.isAction) {
                                                inputText = ""
                                                when (skill.command) {
                                                    "/clear" -> onClearSession()
                                                }
                                            } else {
                                                inputText = skill.promptTemplate
                                            }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = skill.command,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = skill.title,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 12.sp
                                    )
                                    Text(
                                        text = skill.description,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 작업 폴더 컨텍스트는 항상 자동 적용 (입력창 위 ON/OFF 칩 제거)

            // 작업 중·압축 중·멈춤 안내는 입력창 위 중복 표시 없이 대화창 내부에서만 표시

            if (queuedMessages.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "대기 큐 (${queuedMessages.size})",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    queuedMessages.forEachIndexed { idx, q ->
                        val parsedQueued = remember(q) {
                            val msgAtts = parseAttMarker(q)
                            CollapsibleMessageParser.parseUserMessageAttachments(
                                stripAttMarker(q),
                                msgAtts.map { AttachmentEntry(name = it.name, size = it.size, thumbPath = it.thumbPath, mime = it.mime) }
                            )
                        }
                        val queuedLabel = remember(parsedQueued) {
                            CollapsibleMessageParser.formatQueuedPromptLabel(parsedQueued)
                        }
                        val firstThumb = parsedQueued.attachments.firstOrNull { it.thumbPath.isNotBlank() }?.thumbPath.orEmpty()
                        val thumbBmp = remember(firstThumb) {
                            if (firstThumb.isNotBlank()) {
                                runCatching { android.graphics.BitmapFactory.decodeFile(firstThumb)?.asImageBitmap() }.getOrNull()
                            } else null
                        }
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            // 글자를 누르면 큐에서 빼서 입력창으로 되돌려 수정 (첨부 마커는 첨부 칩으로 복원)
                            modifier = Modifier.clickable {
                                restoreMessageToInput(q)
                                onRemoveQueued(idx)
                            }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (thumbBmp != null) {
                                    androidx.compose.foundation.Image(
                                        bitmap = thumbBmp,
                                        contentDescription = null,
                                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                        modifier = Modifier
                                            .size(16.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                    )
                                }
                                Text(
                                    text = queuedLabel,
                                    fontSize = 11.sp,
                                    maxLines = 1
                                )
                                Icon(
                                    Icons.AutoMirrored.Filled.Send,
                                    contentDescription = "바로 보내기",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .size(14.dp)
                                        .clickable { onSendQueuedNow(idx) }
                                )
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "큐 제거",
                                    modifier = Modifier
                                        .size(14.dp)
                                        .clickable { onRemoveQueued(idx) }
                                )
                            }
                        }
                    }
                }
            }

            if (attachments.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (attachments.size >= 2) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                            modifier = Modifier.clickable { attachments = emptyList() }
                        ) {
                            Text(
                                text = "${attachments.size}개 · 전체삭제",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                    attachments.forEachIndexed { idx, att ->
                        val chipThumb = remember(att.prebuiltThumbPath) {
                            if (att.prebuiltThumbPath.isNotBlank()) {
                                runCatching { android.graphics.BitmapFactory.decodeFile(att.prebuiltThumbPath)?.asImageBitmap() }.getOrNull()
                            } else null
                        }
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (chipThumb != null) {
                                    androidx.compose.foundation.Image(
                                        bitmap = chipThumb,
                                        contentDescription = att.name,
                                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                        modifier = Modifier
                                            .size(16.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                    )
                                }
                                Text(
                                    text = "📎 ${att.name}",
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 160.dp)
                                )
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "제거",
                                    modifier = Modifier
                                        .size(14.dp)
                                        .clickable { attachments = attachments.filterIndexed { i, _ -> i != idx } }
                                )
                            }
                        }
                    }
                }
            }

            val lastMsg = session.messages.lastOrNull()
            QuestionDismissals.load(context)
            val a2uiRenderOn = com.mbta.app.data.AppPrefs.isA2UiRenderEnabled(context)
            val detectedQuestion = remember(webQuestion, cliQuestion, lastMsg?.id, lastMsg?.content, isSending, dismissedQuestionMsgId, askStep, a2uiRenderOn) {
                if (webQuestion != null) {
                    parseAskMarker(withAskMarker("", webQuestion))
                } else if (cliQuestion != null) {
                    parseAskMarker(withAskMarker("", cliQuestion), askStep)?.copy(cliCard = true)
                } else if (lastMsg == null || lastMsg.role != MessageRole.ASSISTANT || lastMsg.isError) {
                    null
                } else if (a2uiRenderOn && com.mbta.app.chat.A2UiParser.hasA2UiBlock(lastMsg.content)) {
                    // 이미 A2UI 블록이 포함된 메시지는 하단 구형 질문창을 중복으로 띄우지 않음
                    null
                } else {
                    val q = detectQuestionPrompt(lastMsg.content, structuredOnly = true, askStep = askStep)
                    // A2UI 렌더링이 켜져 있으면 일반 <<ASK>> 질문도 말풍선 내 A2UI 카드로 통일 (권한 승인·웹 카드만 예외)
                    val unifiedToA2Ui = a2uiRenderOn && q != null && !q.webCard && !q.isPermission &&
                        com.mbta.app.chat.A2UiParser.askMarkerToA2UiJson(lastMsg.content) != null
                    // 웹 카드는 webQuestion 으로만 보여줌 (예전에 대화에 저장된 카드는 무시)
                    if (!unifiedToA2Ui && q != null && !q.webCard && (!isSending || q.isPermission) && q.dismissKey(lastMsg.id) != dismissedQuestionMsgId && !QuestionDismissals.contains(lastMsg.id)) q else null
                }
            }
            val questionKey = detectedQuestion?.dismissKey(if (detectedQuestion.webCard) "web" else lastMsg?.id.orEmpty()).orEmpty()
            // Gemini 웹에서 자동 승인(빨간 방패)이 켜져 있으면 대기 중인 허용/승인 버튼을 자동으로 클릭
            LaunchedEffect(session.id, connection?.id, connection?.kind, session.skipPermissions, isSending) {
                if (connection?.kind == ConnectionKind.GEMINI_WEB && session.skipPermissions) {
                    val webKey = com.mbta.app.model.webSessionKey(connection.id, session.id)
                    var idleChecks = 0
                    while (true) {
                        gateway.clickWebActionButton(webKey, "허용") { clicked ->
                            if (clicked) {
                                android.widget.Toast.makeText(context, "⚡ Gemini 웹 자동 허용됨", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                        if (!isSending) {
                            idleChecks++
                            if (idleChecks >= 3) break
                            kotlinx.coroutines.delay(2000L)
                        } else {
                            kotlinx.coroutines.delay(1500L)
                        }
                    }
                }
            }
            LaunchedEffect(lastMsg?.id, questionKey, detectedQuestion?.isPermission, session.skipPermissions) {
                if (detectedQuestion != null) {
                    if (detectedQuestion.isPermission && session.skipPermissions && autoApprovedMsgId != questionKey &&
                        connection != null && connection.usesHiddenWebBridge()
                    ) {
                        // 권한 질문인지는 글을 보고 추측하므로, 웹에 실제 승인 버튼이 있을 때만 누름. 글을 대신 보내지 않음
                        autoApprovedMsgId = questionKey
                        gateway.clickWebActionButton(com.mbta.app.model.webSessionKey(connection.id, session.id), "허용") { clicked ->
                            if (clicked) {
                                if (detectedQuestion.webCard) onWebQuestionClosed()
                                dismissedQuestionMsgId = questionKey
                                expandedQuestionMsgId = null
                                android.widget.Toast.makeText(context, "⚡ 권한 자동 승인됨", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                    } else if (autoOpenedQuestionMsgId != questionKey) {
                        autoOpenedQuestionMsgId = questionKey
                        expandedQuestionMsgId = questionKey
                    }
                }
            }
            // 질문창(접힘·펼침 같은 모양): 손잡이를 끄는 만큼 질문 본문 높이가 바뀜. 끄는 동안 대화창은 움직이지 않음
            val sheetOpen = expandedQuestionMsgId == questionKey
            val sheetFrac = remember(questionKey) { Animatable(if (sheetOpen) 1f else 0f) }
            val sheetScope = rememberCoroutineScope()
            val sheetHeightPx = remember { floatArrayOf(520f) }
            val sheetDrawnPx = remember { floatArrayOf(0f) }
            androidx.compose.runtime.LaunchedEffect(questionKey, sheetOpen) {
                sheetFrac.animateTo(if (sheetOpen) 1f else 0f)
            }

            // 질문창이 떠 있는 동안에는 아래의 채팅 입력창을 가림
            val questionPanelOpen = detectedQuestion != null && expandedQuestionMsgId == questionKey
            if (detectedQuestion != null) {
                var selectedOpts by remember(questionKey) { mutableStateOf<Set<Int>>(emptySet()) }
                var customAnswer by remember(questionKey) { mutableStateOf("") }
                // 위의 대화를 볼 수 있게 가운데 창이 아니라 입력창 위에 붙여 보여줌. 키보드는 '기타' 를 고를 때만 엶
                var otherOpen by remember(questionKey) { mutableStateOf(false) }
                val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
                val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
                val otherFocus = remember(questionKey) { androidx.compose.ui.focus.FocusRequester() }
                androidx.compose.runtime.LaunchedEffect(questionKey) {
                    keyboard?.hide()
                    focusManager.clearFocus()
                }
                androidx.compose.runtime.LaunchedEffect(otherOpen) {
                    if (otherOpen) otherFocus.requestFocus() else keyboard?.hide()
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .layout { measurable, constraints ->
                            val placeable = measurable.measure(constraints)
                            sheetDrawnPx[0] = placeable.height.toFloat()
                            // 끄는 동안은 자리를 차지하지 않고 대화창 위를 덮음(대화창은 그만큼 아래 여백을 두어 그대로 있음)
                            val reported = if (sheetDragging) 0 else placeable.height
                            layout(placeable.width, reported) { placeable.placeRelative(0, reported - placeable.height) }
                        }
                ) {
                    Surface(
                        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            // 손잡이: 위아래로 끌거나 탭해서 여닫음
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(24.dp)
                                    .clickable { expandedQuestionMsgId = if (expandedQuestionMsgId == questionKey) null else questionKey }
                                    .pointerInput(questionKey) {
                                        detectVerticalDragGestures(
                                            onDragStart = {
                                                sheetStartPx[0] = sheetDrawnPx[0]
                                                sheetDragging = true
                                            },
                                            onDragEnd = {
                                                sheetDragging = false
                                                sheetScope.launch {
                                                    val wasOpen = expandedQuestionMsgId == questionKey
                                                    val open = if (wasOpen) sheetFrac.value > 0.65f else sheetFrac.value > 0.35f
                                                    expandedQuestionMsgId = if (open) questionKey else null
                                                    sheetFrac.animateTo(if (open) 1f else 0f)
                                                }
                                            },
                                            onDragCancel = {
                                                sheetDragging = false
                                                sheetScope.launch { sheetFrac.animateTo(if (expandedQuestionMsgId == questionKey) 1f else 0f) }
                                            },
                                            onVerticalDrag = { change, dy ->
                                                change.consume()
                                                sheetScope.launch {
                                                    sheetFrac.snapTo((sheetFrac.value - dy / sheetHeightPx[0]).coerceIn(0f, 1f))
                                                }
                                            }
                                        )
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(44.dp)
                                        .height(5.dp)
                                        .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f), RoundedCornerShape(3.dp))
                                )
                            }
                            if (sheetOpen || sheetFrac.value > 0.01f) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 300.dp)
                                    .clipToBounds()
                                    .layout { measurable, constraints ->
                                        val placeable = measurable.measure(constraints)
                                        sheetHeightPx[0] = placeable.height.toFloat()
                                        val h = (placeable.height * sheetFrac.value).roundToInt()
                                        layout(placeable.width, h) { placeable.placeRelative(0, 0) }
                                    }
                                    .padding(horizontal = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 80.dp)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .verticalScroll(rememberScrollState())
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = detectedQuestion.title,
                                        fontSize = 12.5.sp,
                                        lineHeight = 18.sp,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }

                            if (detectedQuestion.isPermission) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    detectedQuestion.options.forEach { choice ->
                                        val lowChoice = choice.trim().lowercase()
                                        val isDeny = lowChoice in setOf("허용 안 함", "허용안함", "거부", "취소", "안 함", "차단", "deny", "reject", "decline", "don't allow", "do not allow", "cancel", "block")
                                        val isApprove = !isDeny && (
                                            lowChoice.contains("허용") || lowChoice.contains("승인") || lowChoice in setOf("실행", "확인", "계속", "계속 진행", "run", "confirm", "continue", "proceed") ||
                                                lowChoice.contains("allow") || lowChoice.contains("approve")
                                            )
                                        Surface(
                                            onClick = {
                                                dismissedQuestionMsgId = questionKey
                                                expandedQuestionMsgId = null
                                                if ((isApprove || isDeny || detectedQuestion.webCard) && connection != null && connection.usesHiddenWebBridge()) {
                                                    gateway.clickWebActionButton(com.mbta.app.model.webSessionKey(connection.id, session.id), choice) { clicked ->
                                                        if (clicked) {
                                                            if (detectedQuestion.webCard) onWebQuestionClosed()
                                                        } else if (!detectedQuestion.webCard) {
                                                            onSendMessage(choice)
                                                        } else {
                                                            sheetScope.launch {
                                                                // 웹에서 이미 답한 카드면 조용히 닫고, 카드가 남아 있을 때만 알림
                                                                val webKey = com.mbta.app.model.webSessionKey(connection.id, session.id)
                                                                if (gateway.pendingQuestion(webKey) == null) onWebQuestionClosed()
                                                                else android.widget.Toast.makeText(context, "웹에서 '$choice' 버튼을 찾지 못했습니다.", android.widget.Toast.LENGTH_SHORT).show()
                                                            }
                                                        }
                                                    }
                                                } else {
                                                    onSendMessage(choice)
                                                }
                                            },
                                            shape = RoundedCornerShape(10.dp),
                                            color = when {
                                                isApprove -> MaterialTheme.colorScheme.primaryContainer
                                                isDeny -> MaterialTheme.colorScheme.errorContainer
                                                else -> MaterialTheme.colorScheme.secondaryContainer
                                            },
                                            border = BorderStroke(
                                                1.dp,
                                                if (isApprove) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error.copy(alpha = 0.6f)
                                            ),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Box(
                                                contentAlignment = Alignment.Center,
                                                modifier = Modifier.padding(vertical = 12.dp, horizontal = 8.dp)
                                            ) {
                                                Text(
                                                    text = choice,
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (isApprove) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                                )
                                            }
                                        }
                                    }
                                }
                            } else {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f, fill = false)
                                        .verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = if (detectedQuestion.multiSelect) "선택지 (복수 선택 가능)" else "선택지 (하나만 선택)",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    detectedQuestion.options.forEachIndexed { idx, opt ->
                                        val isSel = idx in selectedOpts
                                        Surface(
                                            onClick = {
                                                selectedOpts = toggleChoice(selectedOpts, idx, detectedQuestion.multiSelect)
                                                if (!detectedQuestion.multiSelect) otherOpen = false
                                                // 웹의 단일 선택 질문은 선택지와 직접 입력 중 하나만 보낼 수 있음
                                                if (detectedQuestion.webCard && !detectedQuestion.multiSelect && selectedOpts.isNotEmpty()) customAnswer = ""
                                            },
                                            shape = RoundedCornerShape(10.dp),
                                            color = if (isSel) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                                            border = BorderStroke(
                                                if (isSel) 1.5.dp else 1.dp,
                                                if (isSel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                                            ),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.Top,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Text(
                                                    text = when {
                                                        detectedQuestion.multiSelect -> if (isSel) "☑" else "☐"
                                                        else -> if (isSel) "◉" else "○"
                                                    },
                                                    fontSize = 14.sp,
                                                    color = if (isSel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                Text(
                                                    text = opt,
                                                    fontSize = 13.sp,
                                                    lineHeight = 18.sp,
                                                    fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Normal,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    modifier = Modifier.weight(1f)
                                                )
                                            }
                                        }
                                    }
                                    // 선택지에 없는 답: 고르면 직접 입력 칸이 열리고 키보드가 올라옴
                                    Surface(
                                        onClick = {
                                            otherOpen = !otherOpen
                                            if (otherOpen && detectedQuestion.webCard && !detectedQuestion.multiSelect) selectedOpts = emptySet()
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (otherOpen) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                                        border = BorderStroke(
                                            if (otherOpen) 1.5.dp else 1.dp,
                                            if (otherOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                                        ),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = "✎ 기타 (직접 입력)",
                                            fontSize = 13.sp,
                                            fontWeight = if (otherOpen) FontWeight.SemiBold else FontWeight.Normal,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                        )
                                    }
                                }

                                if (otherOpen) {
                                    OutlinedTextField(
                                        value = customAnswer,
                                        onValueChange = {
                                            customAnswer = it
                                            if (detectedQuestion.webCard && !detectedQuestion.multiSelect && it.isNotBlank()) selectedOpts = emptySet()
                                        },
                                        label = { Text("직접 입력", fontSize = 12.sp) },
                                        minLines = 2,
                                        maxLines = 4,
                                        modifier = Modifier.fillMaxWidth().focusRequester(otherFocus)
                                    )
                                }

                            }
                            }
                            }
                            // 제목 줄과 무시·답변 전송(접혀 있으면 열기)은 질문창 맨 아래. 접힘·펼침 모양이 같음
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = if (detectedQuestion.isPermission) "⚠️ 권한 · 실행 확인" else "📋 AI 질문 답변",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (detectedQuestion.isPermission) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                                )
                                if (!detectedQuestion.isPermission) {
                                androidx.compose.runtime.CompositionLocalProvider(
                                    androidx.compose.material3.LocalMinimumInteractiveComponentSize provides androidx.compose.ui.unit.Dp.Unspecified
                                ) {
                                Row(
                                    horizontalArrangement = Arrangement.End,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    TextButton(
                                        modifier = Modifier.height(34.dp),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                        onClick = {
                                            expandedQuestionMsgId = null
                                            if (detectedQuestion.cliCard) {
                                                com.mbta.app.terminal.CliPtyBridge.answerQuestion(session.id, null)
                                            } else if (!detectedQuestion.webCard) {
                                                dismissedQuestionMsgId = questionKey
                                                QuestionDismissals.add(context, lastMsg?.id.orEmpty())
                                            }
                                            else skipWebCard(context, gateway, connection, session.id, onWebQuestionClosed)
                                        }
                                    ) { Text(if (detectedQuestion.webCard || detectedQuestion.cliCard) "건너뛰기" else "무시", fontSize = 13.sp) }
                                    Spacer(modifier = Modifier.size(6.dp))
                                    if (!sheetOpen && sheetFrac.value < 0.5f) {
                                        Button(
                                            modifier = Modifier.height(34.dp),
                                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                                            onClick = { expandedQuestionMsgId = questionKey }
                                        ) { Text("열기") }
                                    } else {
                                        val canSubmitAnswer = selectedOpts.isNotEmpty() || customAnswer.isNotBlank()
                                        val canOrch = connection?.supportsOrch() == true
                                        val showDualAskSend = canOrch && !detectedQuestion.webCard && !detectedQuestion.cliCard &&
                                            detectedQuestion.step >= detectedQuestion.total - 1
                                        fun submitAskAnswer(deliver: (String) -> Unit) {
                                            val chosenText = selectedOpts.sorted().mapNotNull { detectedQuestion.options.getOrNull(it) }
                                            val replyBody = buildString {
                                                if (chosenText.isNotEmpty()) {
                                                    if (chosenText.size == 1) {
                                                        append(chosenText.first())
                                                    } else {
                                                        append("선택:\n")
                                                        chosenText.forEachIndexed { i, c -> append("${i + 1}. $c\n") }
                                                    }
                                                }
                                                if (customAnswer.isNotBlank()) {
                                                    if (isNotEmpty()) append("\n\n")
                                                    append(customAnswer.trim())
                                                }
                                            }.trim()
                                            if (!detectedQuestion.webCard) dismissedQuestionMsgId = questionKey
                                            expandedQuestionMsgId = null
                                            if (detectedQuestion.webCard && connection != null) {
                                                // 웹 화면의 질문 카드에서 직접 선택/입력 (원본이 답을 기다리며 멈춰 있음)
                                                val webKey = com.mbta.app.model.webSessionKey(connection.id, session.id)
                                                val idxs = selectedOpts.sorted()
                                                gateway.answerWebQuestion(webKey, detectedQuestion.title, idxs, customAnswer.trim()) { ok ->
                                                    if (!ok) {
                                                        // 실패하면 질문창을 다시 살려 재시도/수동 선택이 가능하게 함
                                                        expandedQuestionMsgId = questionKey
                                                        android.widget.Toast.makeText(context, "답하지 못함 · 다시 시도", android.widget.Toast.LENGTH_LONG).show()
                                                    } else {
                                                        onQuestionAnswered("▪ ${detectedQuestion.title}\n→ $replyBody")
                                                        onWebQuestionClosed()
                                                    }
                                                }
                                            } else if (replyBody.isNotEmpty() && detectedQuestion.step < detectedQuestion.total - 1) {
                                                // 아직 남은 질문이 있음: 이 답을 모아 두고 다음 질문을 같은 창에 띄움 (아직 보내지 않음)
                                                askAnswers.add("▪ ${detectedQuestion.title}\n→ $replyBody")
                                                dismissedQuestionMsgId = ""
                                                askStep = detectedQuestion.step + 1
                                                expandedQuestionMsgId = "${lastMsg?.id.orEmpty()}#${detectedQuestion.step + 1}"
                                            } else if (replyBody.isNotEmpty()) {
                                                // CLI 에는 늘 질문과 함께 보냄 (답이 `/`·`!` 로 시작해도 명령이 되지 않음)
                                                val all = if (detectedQuestion.total > 1 || detectedQuestion.cliCard) {
                                                    (askAnswers + "▪ ${detectedQuestion.title}\n→ $replyBody").joinToString("\n\n")
                                                } else replyBody
                                                askAnswers.clear()
                                                if (detectedQuestion.cliCard) {
                                                    if (com.mbta.app.terminal.CliPtyBridge.answerQuestion(session.id, all)) onQuestionAnswered(all)
                                                } else deliver(all)
                                            }
                                        }
                                        if (showDualAskSend) {
                                            OutlinedButton(
                                                modifier = Modifier.height(34.dp),
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                                enabled = canSubmitAnswer,
                                                onClick = { submitAskAnswer(onSendOrch) }
                                            ) {
                                                Icon(
                                                    Icons.Default.AccountTree,
                                                    contentDescription = "오케로 전송",
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Spacer(Modifier.width(4.dp))
                                                Text("오케", fontSize = 12.sp)
                                            }
                                            Spacer(modifier = Modifier.size(6.dp))
                                            Button(
                                                modifier = Modifier.height(34.dp),
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                                enabled = canSubmitAnswer,
                                                onClick = { submitAskAnswer(onSendDirect) }
                                            ) {
                                                Text("전송", fontSize = 12.sp)
                                            }
                                        } else Button(
                                            modifier = Modifier.height(34.dp),
                                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                                            enabled = canSubmitAnswer,
                                            onClick = { submitAskAnswer(onSendMessage) }
                                        ) {
                                            Text("답변 전송")
                                        }
                                    }
                                }
                                }
                                }
                            }
                        }
                    }
                }
            }

            // 입력칸의 글과 첨부를 deliver 로 보냄
            val trustPending = com.mbta.app.terminal.CliPtyBridge.isTrustPending(session.id)
            fun submitInput(deliver: (String) -> Unit) {
                // 폴더 신뢰를 승인하기 전에는 보내지 않고 써 둔 글을 남김
                if (com.mbta.app.terminal.CliPtyBridge.isTrustPending(session.id)) return
                val text = inputText.trim()
                val pendingAtts = attachments
                inputText = ""
                attachments = emptyList()
                if (pendingAtts.isEmpty()) {
                    if (text.isNotEmpty()) deliver(text)
                } else {
                    paneScope.launch {
                        val extra = StringBuilder()
                        val textExts = setOf("txt", "md", "kt", "java", "py", "js", "ts", "json", "xml", "yml", "yaml", "sh", "log", "csv", "html", "css", "c", "cpp", "h", "rs", "go")
                        var webAttached = false
                        val attMeta = mutableListOf<MsgAttachment>()
                        for (att in pendingAtts) {
                            if (att.prebuiltSize >= 0L) {
                                if (att.prebuiltRawBlock.isNotBlank()) {
                                    if (att.prebuiltRawBlock.contains("\n```")) extra.append("\n\n") else extra.append("\n")
                                    extra.append(att.prebuiltRawBlock)
                                } else if (connection.usesHiddenWebBridge() && att.prebuiltThumbPath.isNotBlank()) {
                                    val orig = java.io.File(att.prebuiltThumbPath.removeSuffix(".jpg") + ".orig")
                                    val origBytes = if (orig.exists()) runCatching { orig.readBytes() }.getOrNull() else null
                                    if (origBytes != null && origBytes.isNotEmpty()) {
                                        val attached = gateway.attachWebFile(
                                            key = com.mbta.app.model.webSessionKey(connection.id, session.id),
                                            url = connection.endpointUrl,
                                            conversationUrl = session.webConversationUrl,
                                            filename = att.name,
                                            mimeType = att.mimeType,
                                            bytes = origBytes,
                                            contentUri = null
                                        )
                                        if (attached) {
                                            webAttached = true
                                            kotlinx.coroutines.delay(350L)
                                        }
                                    }
                                }
                                attMeta.add(MsgAttachment(att.name, att.mimeType, att.prebuiltSize, att.prebuiltThumbPath))
                                continue
                            }
                            val ext = att.name.substringAfterLast('.', "").lowercase()
                            if ((att.mimeType.startsWith("text/") || ext in textExts) && att.bytes.size <= 65536) {
                                extra.append("\n\n[📎 첨부: ${att.name}]\n```\n${att.bytes.toString(Charsets.UTF_8)}\n```")
                            } else if (connection.usesHiddenWebBridge()) {
                                val attached = gateway.attachWebFile(
                                    key = com.mbta.app.model.webSessionKey(connection.id, session.id),
                                    url = connection.endpointUrl,
                                    conversationUrl = session.webConversationUrl,
                                    filename = att.name,
                                    mimeType = att.mimeType,
                                    bytes = att.bytes,
                                    contentUri = att.uri?.toString()
                                )
                                if (attached) {
                                    webAttached = true
                                    kotlinx.coroutines.delay(350L)
                                } else {
                                    extra.append("\n[📎 첨부 실패: ${att.name}]")
                                }
                            } else {
                                val savedPath = WorkspaceClient.uploadFile(att.name, att.bytes)
                                if (savedPath != null) {
                                    extra.append("\n[📎 첨부: ${att.name}]\n경로: $savedPath")
                                } else {
                                    extra.append("\n[📎 첨부 실패: ${att.name}]")
                                }
                            }
                            val thumb = if (att.mimeType.startsWith("image/")) {
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { makeAttachmentThumb(context, att.bytes) }
                            } else ""
                            attMeta.add(MsgAttachment(att.name, att.mimeType, att.bytes.size.toLong(), thumb))
                        }
                        if (webAttached) kotlinx.coroutines.delay(500L)
                        val combined = (text + extra.toString()).trim().ifBlank { "첨부한 파일을 확인해줘." } + buildAttMarker(attMeta)
                        deliver(combined)
                    }
                }
            }
            if (!questionPanelOpen) {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.material3.LocalMinimumInteractiveComponentSize provides androidx.compose.ui.unit.Dp.Unspecified
            ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (!isTerminal) IconButton(
                    onClick = { filePicker.launch(arrayOf("*/*")) },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(Icons.Default.AttachFile, contentDescription = "파일 첨부", modifier = Modifier.size(18.dp))
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
                    modifier = Modifier.weight(1f)
                ) {
                    var inputFieldValue by remember(session.id) {
                        mutableStateOf(TextFieldValue(inputText, TextRange(inputText.length)))
                    }
                    // 스킬 선택·인용·전송 초기화 등 코드로 글자를 바꿀 때만 composition 을 비워 IME 조합 충돌과 중복 입력을 방지
                    LaunchedEffect(session.id, inputText) {
                        if (inputFieldValue.text != inputText) {
                            inputFieldValue = TextFieldValue(
                                text = inputText,
                                selection = TextRange(inputText.length),
                                composition = null
                            )
                        }
                    }
                    val displayFieldValue = if (inputFieldValue.text == inputText) {
                        inputFieldValue
                    } else {
                        TextFieldValue(
                            text = inputText,
                            selection = TextRange(inputText.length),
                            composition = null
                        )
                    }
                    BasicTextField(
                        value = displayFieldValue,
                        onValueChange = { next ->
                            inputFieldValue = next
                            if (inputText != next.text) inputText = next.text
                        },
                        enabled = !trustPending,
                        maxLines = 4,
                        textStyle = TextStyle(
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 34.dp),
                        decorationBox = { innerTextField ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                if (inputText.isEmpty()) {
                                    Text(
                                        text = if (trustPending) "위의 카드에서 폴더 신뢰를 먼저 승인해 주세요" else "메세지 입력",
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.9f),
                                        maxLines = 1
                                    )
                                }
                                innerTextField()
                            }
                        }
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (!isTerminal) IconButton(
                        onClick = {
                            // 대기열 없이 바로 보냄. 적어둔 글이나 첨부가 있으면 그것을, 없으면 Keep going
                            if (inputText.isBlank() && attachments.isEmpty()) onSendNow("Keep going") else submitInput(onSendNow)
                        },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_whip_keep),
                            contentDescription = "Keep going",
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    if (isSending) {
                        IconButton(
                            onClick = onCancelSending,
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                Icons.Default.Stop,
                                contentDescription = "작업 취소",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    val canSend = !trustPending && (inputText.isNotBlank() || attachments.isNotEmpty())
                    val canOrch = connection?.supportsOrch() == true
                    if (canSend) {
                        if (canOrch) {
                            IconButton(
                                onClick = { submitInput(onSendOrch) },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    Icons.Default.AccountTree,
                                    contentDescription = "오케 보내기",
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                        IconButton(
                            onClick = { submitInput(if (canOrch) onSendDirect else onSendMessage) },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.Send,
                                contentDescription = if (canOrch) "빠르게 보내기" else "전송",
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
            }
            }
        }
    }

    if (showLoginWarning && connection != null) {
        AlertDialog(
            onDismissRequest = {
                loginWarningDismissed.add(connection.id)
                showLoginWarning = false
            },
            title = { Text("로그인이 필요합니다", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = { Text("${connection.labelIn(enabledConnections)} 로그인이 필요합니다.", fontSize = 13.sp) },
            confirmButton = {
                Button(onClick = {
                    showLoginWarning = false
                    onLoginConnection(connection)
                }) { Text("로그인 하기") }
            },
            dismissButton = {
                TextButton(onClick = {
                    loginWarningDismissed.add(connection.id)
                    showLoginWarning = false
                }) { Text("나중에") }
            }
        )
    }

    if (showCompactConfirmDialog) {
        val estTokens = session.messages.sumOf { (it.content.length / 3L).coerceAtLeast(0L) }
        AlertDialog(
            onDismissRequest = { showCompactConfirmDialog = false },
            title = { Text("컨텍스트 압축", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = if (compactingSince > 0L) {
                        "현재 컨텍스트 압축이 진행 중입니다."
                    } else {
                        "대화(약 ${formatTokens(estTokens)})를 압축할까요?"
                    },
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                if (compactingSince > 0L) {
                    TextButton(onClick = { showCompactConfirmDialog = false }) { Text("확인") }
                } else {
                    TextButton(
                        onClick = {
                            showCompactConfirmDialog = false
                            onCompactSession()
                        }
                    ) { Text("압축") }
                }
            },
            dismissButton = {
                if (compactingSince <= 0L) {
                    TextButton(onClick = { showCompactConfirmDialog = false }) { Text("취소") }
                }
            }
        )
    }

    if (showQuotaDetail && tokenUsage != null) {
        val weeklyRem = remember(tokenUsage.quotaLabel) {
            Regex("주간\\s*(\\d{1,3})%").find(tokenUsage.quotaLabel)?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 100)
        }
        val nowMs = System.currentTimeMillis()
        AlertDialog(
            onDismissRequest = { showQuotaDetail = false },
            title = { Text(connection?.labelIn(enabledConnections) ?: "사용 한도", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("5시간 한도", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        val fiveRem = if (tokenUsage.quotaResetFiveHourMs > 0L && nowMs >= tokenUsage.quotaResetFiveHourMs) 100 else tokenUsage.quotaPercent
                        Text("남음 ${fiveRem ?: "?"}%", fontSize = 13.sp)
                        val r5 = formatResetSummary(tokenUsage.quotaResetFiveHourMs, nowMs)
                        Text(
                            if (r5.isNotBlank()) "초기화: $r5" else "초기화 시각 정보 없음",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (weeklyRem != null) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("주간 한도", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            Text("남음 ${weeklyRem}%", fontSize = 13.sp)
                            val r7 = formatResetSummary(tokenUsage.quotaResetWeekMs, nowMs)
                            Text(
                                if (r7.isNotBlank()) "초기화: $r7" else "초기화 시각 정보 없음",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showQuotaDetail = false }) { Text("닫기") } },
            dismissButton = { TextButton(onClick = { showQuotaDetail = false; onOpenTokenDashboard() }) { Text("전체 보기") } }
        )
    }

    if (showRenameDialog) {
        var newTitle by remember(session.id, session.title) { mutableStateOf(session.title) }
        var newWorkDir by remember(session.id, session.workDir) { mutableStateOf(session.workDir) }
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("세션 이름 · 폴더 변경") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = newTitle,
                        onValueChange = { newTitle = it },
                        label = { Text("세션 이름") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    WorkDirField(
                        value = newWorkDir,
                        onValueChange = { newWorkDir = it },
                        placeholder = "비우면 폴더 묶음 해제"
                    )
                    val quickDirs = (availableFolders + listOf("")).distinct()
                    if (quickDirs.size > 1) {
                        androidx.compose.foundation.lazy.LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(quickDirs.size) { idx ->
                                val dir = quickDirs[idx]
                                val label = if (dir.isBlank()) "폴더 없음" else com.mbta.app.model.folderDisplayName(dir)
                                val selected = com.mbta.app.model.normalizedFolderKey(newWorkDir) == dir
                                androidx.compose.material3.FilterChip(
                                    selected = selected,
                                    onClick = { newWorkDir = dir },
                                    label = { Text(label, fontSize = 11.sp) }
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = newTitle.isNotBlank(),
                    onClick = {
                        onRenameSession(newTitle.trim())
                        if (com.mbta.app.model.normalizedFolderKey(newWorkDir) != com.mbta.app.model.normalizedFolderKey(session.workDir)) {
                            onUpdateSessionFolder(newWorkDir)
                        }
                        showRenameDialog = false
                    }
                ) { Text("변경") }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) { Text("취소") }
            }
        )
    }

    if (showRoleDialog) {
        var roleInput by remember(session.id) { mutableStateOf(session.role) }
        AlertDialog(
            onDismissRequest = { showRoleDialog = false },
            title = { Text("세션 역할 설정") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = roleInput,
                        onValueChange = { roleInput = it },
                        label = { Text("역할") },
                        placeholder = { Text("비우면 자동 요약") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = roleInput.trim()
                        onUpdateSessionRole(trimmed, trimmed.isNotEmpty())
                        showRoleDialog = false
                    }
                ) { Text("저장") }
            },
            dismissButton = {
                TextButton(onClick = { showRoleDialog = false }) { Text("취소") }
            }
        )
    }

    if (showCustomModelDialog) {
        var customModel by remember { mutableStateOf(session.selectedModel) }
        AlertDialog(
            onDismissRequest = { showCustomModelDialog = false },
            title = { Text("모델명 직접 입력") },
            text = {
                OutlinedTextField(
                    value = customModel,
                    onValueChange = { customModel = it },
                    label = { Text("모델명") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = customModel.isNotBlank(),
                    onClick = {
                        onSelectModel(customModel.trim())
                        showCustomModelDialog = false
                    }
                ) { Text("적용") }
            },
            dismissButton = {
                TextButton(onClick = { showCustomModelDialog = false }) { Text("취소") }
            }
        )
    }
}

@Composable
internal fun ActionSquareBadge(
    letter: String,
    tint: androidx.compose.ui.graphics.Color? = null,
    onClick: () -> Unit
) {
    val badgeColor = tint ?: when (letter) {
        "C" -> androidx.compose.ui.graphics.Color(0xFF7B93A8)
        "P" -> androidx.compose.ui.graphics.Color(0xFF7D9A84)
        "I" -> androidx.compose.ui.graphics.Color(0xFFA89378)
        "R" -> androidx.compose.ui.graphics.Color(0xFF9C7EA8)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(4.dp),
        color = badgeColor.copy(alpha = 0.1f),
        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.6f)),
        modifier = Modifier.size(22.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = letter,
                fontSize = 11.sp,
                style = androidx.compose.ui.text.TextStyle(
                    lineHeight = 11.sp,
                    platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false)
                ),
                fontWeight = FontWeight.Medium,
                color = badgeColor
            )
        }
    }
}

@Composable
private fun FileRefCard(ref: FileRef, fromWeb: Boolean, ctx: android.content.Context) {
            var state by remember(ref.url, ref.path) { mutableStateOf("idle") } // idle / loading / failed
            // 열 수 있는 파일: 기기 파일은 그 파일 자체, 링크는 전에 받아 둔 파일. 있으면 [열기], 없으면 [다운로드]
            var saved by remember(ref.url, ref.path) { mutableStateOf<com.mbta.app.network.FileDownloader.Saved?>(null) }
            suspend fun findSaved() = if (ref.path != null) com.mbta.app.network.FileDownloader.localSaved(ctx, ref.path)
                else com.mbta.app.network.FileDownloader.savedDownload(ctx, ref.url.orEmpty())
            androidx.compose.runtime.LaunchedEffect(ref.url, ref.path) { findSaved()?.let { saved = it } }
            if (ref.path != null && saved == null) return
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            val isImage = Regex("\\.(png|jpe?g|gif|webp)$", RegexOption.IGNORE_CASE).containsMatchIn(ref.name) ||
                Regex("\\.(png|jpe?g|gif|webp)$", RegexOption.IGNORE_CASE).containsMatchIn((ref.url ?: ref.path).orEmpty().substringBefore('?'))
            var previewBytes by remember(ref.url, ref.path) { mutableStateOf<ByteArray?>(null) }
            var showZoom by remember(ref.url, ref.path) { mutableStateOf(false) }
            if (isImage) {
                androidx.compose.runtime.LaunchedEffect(ref.url, ref.path) {
                    val u = ref.url ?: com.mbta.app.network.FileDownloader.localUrl(ref.path.orEmpty())
                    previewBytes = com.mbta.app.network.FileDownloader.fetchBytes(u, useWebCookies = ref.url != null && fromWeb)
                }
                val pb = previewBytes
                if (pb != null) {
                    val thumb = remember(pb) { decodeSampled(null, pb, 1024) }
                    if (thumb != null) {
                        androidx.compose.foundation.Image(
                            bitmap = thumb,
                            contentDescription = ref.name,
                            contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                            modifier = Modifier
                                .widthIn(max = 280.dp)
                                .heightIn(max = 240.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { showZoom = true }
                        )
                    }
                    if (showZoom) {
                        val full = remember(pb) { decodeSampled(null, pb, 4096) }
                        if (full != null) ZoomImageDialog(full) { showZoom = false }
                    }
                }
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("📄", fontSize = 18.sp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(ref.name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val sub = when {
                            ref.path != null -> "기기 파일"
                            saved != null -> "저장됨 · ${saved?.location}"
                            state == "loading" -> "내려받는 중..."
                            state == "failed" -> "다운로드 실패 · 다시 시도"
                            else -> "링크"
                        }
                        Text(sub, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (saved != null) {
                        TextButton(
                            onClick = {
                                scope.launch {
                                    // 그사이 파일이 지워졌으면 링크 카드는 [다운로드] 로 돌아가고, 기기 파일 카드는 사라짐
                                    val target = findSaved().also { saved = it } ?: return@launch
                                    runCatching {
                                        ctx.startActivity(
                                            android.content.Intent(android.content.Intent.ACTION_VIEW)
                                                .setDataAndType(target.uri, target.mime)
                                                .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    }.onFailure {
                                        val text = if (ref.path != null) "여는 앱 없음" else "여는 앱 없음 · Download 폴더 확인"
                                        android.widget.Toast.makeText(ctx, text, android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        ) { Text("열기", fontSize = 12.sp) }
                    } else {
                        Button(
                            enabled = state != "loading",
                            onClick = {
                                state = "loading"
                                scope.launch {
                                    val got = com.mbta.app.network.FileDownloader.download(ctx, ref.url.orEmpty(), ref.name, useWebCookies = fromWeb)
                                    state = if (got != null) "idle" else "failed"
                                    if (got != null) {
                                        saved = got
                                        android.widget.Toast.makeText(ctx, "저장됨: ${got.location}", android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                        ) { Text("다운로드", fontSize = 12.sp) }
                    }
                }
            }
}

@Composable
private fun WavingDotsIndicator(statusText: String? = null, work: () -> WorkStat? = { null }) {
    val transition = rememberInfiniteTransition(label = "dots")
    val offsets = listOf(0, 130, 260).map { delayMs ->
        transition.animateFloat(
            initialValue = 0f,
            targetValue = -5f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 380),
                repeatMode = RepeatMode.Reverse,
                initialStartOffset = StartOffset(delayMs)
            ),
            label = "dot_$delayMs"
        )
    }
    Row(
        modifier = Modifier.padding(top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        offsets.forEach { anim ->
            Box(
                modifier = Modifier
                    .size(5.dp)
                    // 움직이는 값은 그릴 때만 읽음 (프레임마다 화면을 다시 구성하지 않음). offset 처럼 정수 px 로 맞춤
                    .graphicsLayer { translationY = anim.value.dp.roundToPx().toFloat() }
                    .background(MaterialTheme.colorScheme.primary, CircleShape)
            )
        }
        if (!statusText.isNullOrBlank()) {
            Spacer(modifier = Modifier.size(4.dp))
            Text(
                text = statusText,
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.9f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // 상태 글이 길어도 뒤의 시간·토큰이 잘리지 않게 함
                modifier = Modifier.weight(1f, fill = false)
            )
        }
        WorkSuffix(work, afterText = !statusText.isNullOrBlank())
    }
}

/** 상태 문구 뒤에 붙는 시간·토큰. 1초마다 이 글만 다시 그림 */
@Composable
private fun WorkSuffix(work: () -> WorkStat?, afterText: Boolean) {
    val label = rememberWorkLabel(work) ?: return
    if (!afterText) Spacer(modifier = Modifier.size(4.dp))
    Text(
        text = if (afterText) "· $label" else label,
        fontSize = 10.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.9f),
        maxLines = 1
    )
}

/** "워커 실행 중: … · 3분 12초 · 출력 8.4K" */
@Composable
private fun WorkingText(text: String, work: () -> WorkStat?, fontSize: TextUnit, color: Color) {
    val label = rememberWorkLabel(work)
    Text(text = if (label == null) text else "$text · $label", fontSize = fontSize, color = color)
}

@Composable
private fun ChatBubble(
    message: ChatMessage,
    isCli: Boolean,
    fontScale: Float = 1f,
    liveStatusText: String? = null,
    isStreaming: Boolean = false,
    isLastMessage: Boolean = false,
    work: () -> WorkStat? = { null },
    onRetryLast: () -> Unit,
    onQuoteToInput: (String) -> Unit = {},
    onA2UiAction: (String) -> Unit = {},
    onStopSending: () -> Unit = {}
) {
    val rawContext = LocalContext.current
    val showRawButton = com.mbta.app.data.AppPrefs.isRawViewEnabled(rawContext)
    val clipboardForRaw = LocalClipboardManager.current
    var rawDialogTitle by remember { mutableStateOf("") }
    var rawDialogBody by remember { mutableStateOf<String?>(null) }

    fun openRaw(msg: ChatMessage) {
        when (msg.role) {
            MessageRole.USER -> {
                rawDialogTitle = "송신 원문 (RAW)"
                rawDialogBody = buildString {
                    append("[저장된 메시지]\n").append(msg.content)
                    if (msg.rawPrompt.isNotBlank() && msg.rawPrompt != msg.content) {
                        append("\n\n[실제 AI 전송 원문]\n").append(msg.rawPrompt)
                    }
                }
            }
            MessageRole.ASSISTANT -> {
                rawDialogTitle = "수신 원문 (RAW)"
                rawDialogBody = msg.content
            }
            MessageRole.SYSTEM -> {
                rawDialogTitle = "시스템 원문 (RAW)"
                rawDialogBody = msg.content
            }
        }
    }

    if (rawDialogBody != null) {
        val rawText = rawDialogBody.orEmpty()
        val rawPaths = remember(rawText) {
            val rawUrls = Regex("https?://[^\\s<>)\"'`\\]]+").findAll(rawText).map { trimUrlTail(it.value) }.distinct().toList()
            extractCopyPaths(rawText, rawUrls, limit = 20)
        }
        AlertDialog(
            onDismissRequest = { rawDialogBody = null },
            title = { Text(rawDialogTitle, fontSize = 15.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (rawPaths.isNotEmpty()) {
                        Text(
                            text = "경로 복사 (${rawPaths.size})",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 150.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            rawPaths.forEach { p ->
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = p,
                                            fontSize = 10.5.sp,
                                            fontFamily = FontFamily.Monospace,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        ActionSquareBadge("C") {
                                            clipboardForRaw.setText(AnnotatedString(p))
                                            android.widget.Toast.makeText(rawContext, "경로를 복사했습니다", android.widget.Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            }
                        }
                        HorizontalDivider()
                    }
                    Box(
                        modifier = Modifier
                            .heightIn(max = if (rawPaths.isNotEmpty()) 280.dp else 420.dp)
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                    ) {
                        SelectionContainer {
                            Text(
                                text = rawText,
                                fontSize = 10.5.sp,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        clipboardForRaw.setText(AnnotatedString(rawText))
                        rawDialogBody = null
                    }
                ) { Text("전체 복사") }
            },
            dismissButton = {
                TextButton(onClick = { rawDialogBody = null }) { Text("닫기") }
            }
        )
    }
    when (message.role) {
        MessageRole.SYSTEM -> {
            val clipboard = LocalClipboardManager.current
            val sysUrls = remember(message.content) { extractHttpUrls(message.content) }
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (message.content.contains("불러오는 중") || message.content.startsWith(HandoffText.PROGRESS_PREFIX)) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        }
                        Text(
                            text = message.content,
                            fontSize = (9.5f * fontScale).sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                            style = androidx.compose.material3.LocalTextStyle.current.spaced(com.mbta.app.model.TextSpacing(), 9.5f * fontScale, fontScale)
                        )
                        if (showRawButton) {
                            ActionSquareBadge("R") { openRaw(message) }
                        }
                    }
                    if (sysUrls.isNotEmpty()) {
                        UrlActionCards(urls = sysUrls, clipboard = clipboard)
                    }
                }
            }
        }
        MessageRole.USER -> {
            val clipboard = LocalClipboardManager.current
            // 다크 테마에서는 내 명령(파랑 톤)과 AI 대답(회색 톤)을 확실히 구분
            val userBubbleColor = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) {
                androidx.compose.ui.graphics.Color(0xFF2F4170)
            } else {
                MaterialTheme.colorScheme.primaryContainer
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = userBubbleColor,
                    modifier = Modifier.widthIn(max = 300.dp)
                ) {
                    Column(modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)) {
                        val msgAtts = remember(message.content) { parseAttMarker(message.content) }
                        val fullText = remember(message.content) { stripAttMarker(message.content) }
                        val parsedUser = remember(fullText, msgAtts) {
                            CollapsibleMessageParser.parseUserMessageAttachments(
                                fullText,
                                msgAtts.map { AttachmentEntry(name = it.name, size = it.size, thumbPath = it.thumbPath) }
                            )
                        }
                        val bodyText = parsedUser.bodyText
                        // 새 AI 에게 보낸 인수인계 전문은 화면에서 접어 둠 (이전 대화는 위에 말풍선으로 복사돼 있음)
                        val isHandoffBody = bodyText.startsWith(HandoffText.CONTEXT_PREFIX)
                        var expandedHandoff by remember(message.id) { mutableStateOf(false) }
                        val shownText = if (isHandoffBody && !expandedHandoff) {
                            bodyText.lineSequence().first() + "\n📜 이전 대화 전문을 함께 보냈습니다 (${bodyText.length}자) · 눌러서 펼치기"
                        } else bodyText
                        // 첨부 파일은 기본 접힘(첨부파일 N개), 누르면 이름·경로·썸네일 표시
                        if (parsedUser.attachments.isNotEmpty()) {
                            ZoomedText(fontScale) {
                                CollapsibleAttachmentSection(
                                    messageId = message.id,
                                    atts = parsedUser.attachments,
                                    fontScale = fontScale,
                                    textColor = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                        if (shownText.isNotEmpty()) {
                            SelectionContainer(modifier = if (isHandoffBody) Modifier.clickable { expandedHandoff = !expandedHandoff } else Modifier) {
                                Text(
                                    text = if (isCli) "$ $shownText" else shownText,
                                    fontSize = (11.5f * fontScale).sp,
                                    fontFamily = if (isCli) FontFamily.Monospace else FontFamily.Default,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    style = androidx.compose.material3.LocalTextStyle.current.spaced(rememberChatSpacing(), 11.5f * fontScale, fontScale)
                                )
                            }
                            val userUrls = remember(shownText) { extractHttpUrls(shownText) }
                            if (userUrls.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                UrlActionCards(urls = userUrls, clipboard = clipboard)
                            }
                        }
                        Row(
                            modifier = Modifier.padding(top = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ActionSquareBadge("C") { clipboard.setText(AnnotatedString(stripAttMarker(message.content))) }
                            ActionSquareBadge("P") { onQuoteToInput(message.content) }
                            if (showRawButton) {
                                ActionSquareBadge("R") { openRaw(message) }
                            }
                        }
                    }
                }
            }
        }
        MessageRole.ASSISTANT -> {
            val clipboard = LocalClipboardManager.current
            val isCompactSummary = !isStreaming && (
                message.id.startsWith(com.mbta.app.chat.ContextCompaction.COMPACT_ID_PREFIX) ||
                    message.agentName == "컨텍스트 압축" ||
                    message.content.trimStart().startsWith("[컨텍스트 압축 요약")
                )
            var expandedCompact by remember(message.id) { mutableStateOf(false) }
            if (isCompactSummary && !expandedCompact) {
                val firstLine = remember(message.content) {
                    message.content.lineSequence()
                        .firstOrNull { it.isNotBlank() }
                        ?.trim()
                        ?.removePrefix("[")
                        ?.removeSuffix("]")
                        .orEmpty()
                        .ifBlank { "컨텍스트 압축 요약" }
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { expandedCompact = true }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "📦 $firstLine",
                            fontSize = (10f * fontScale).sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "펼치기 ▾",
                            fontSize = (9.5f * fontScale).sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                return
            }
            val bubbleColor = if (message.isError) {
                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = bubbleColor,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)) {
                        if (isCompactSummary) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { expandedCompact = false }
                                    .padding(bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "📦 컨텍스트 압축 요약",
                                    fontSize = (10f * fontScale).sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "접기 ▴",
                                    fontSize = (9.5f * fontScale).sp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        if (isStreaming && (stripAskMarker(message.content) == "응답 대기 중..." || stripAskMarker(message.content) == "⏳ 작업 중...")) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(vertical = 2.dp)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                WorkingText(
                                    text = liveStatusText?.takeIf { it.isNotBlank() } ?: message.content,
                                    work = work,
                                    fontSize = (10.5f * fontScale).sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            val isChecking = InterruptedMessages.isChecking(message)
                            val (displayBody, processStatus) = remember(message.content, isStreaming, isChecking) {
                                if (!isStreaming) {
                                    val stripped = stripAskMarker(message.content)
                                    val body = if (isChecking) {
                                        stripped.removeSuffix(InterruptedMessages.CHECKING).trimEnd()
                                    } else {
                                        stripped
                                    }
                                    body to null
                                } else {
                                    val statusRegex = Regex("^(?:🟢\\s*)?(프로세스 활성\\s*·\\s*.+경과)$")
                                    var foundStatus: String? = null
                                    val bodyLines = stripAskMarker(message.content).removeSuffix(InterruptedMessages.CHECKING).lines().filter { line ->
                                        val m = statusRegex.matchEntire(line.trim())
                                        if (m != null) {
                                            foundStatus = m.groupValues[1]
                                            false
                                        } else {
                                            true
                                        }
                                    }
                                    bodyLines.joinToString("\n").trim() to foundStatus
                                }
                            }
                            val cleanBody = displayBody
                            val progressSection = remember(cleanBody) { CollapsibleMessageParser.parseProgressLog(cleanBody) }
                            if (progressSection != null) {
                                if (progressSection.prefixText.isNotEmpty()) {
                                    SelectionContainer {
                                        FormattedMessageContent(text = progressSection.prefixText, isCli = isCli, fontScale = fontScale, onA2UiAction = onA2UiAction)
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                }
                                ZoomedText(fontScale) {
                                    CollapsibleProgressSection(
                                        messageId = message.id,
                                        section = progressSection,
                                        fontScale = fontScale
                                    )
                                }
                                val progressUrls = remember(cleanBody, progressSection.prefixText) {
                                    val prefixSet = extractHttpUrls(progressSection.prefixText).toSet()
                                    extractHttpUrls(cleanBody).filterNot { it in prefixSet }
                                }
                                if (progressUrls.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    UrlActionCards(urls = progressUrls, clipboard = clipboard)
                                }
                            } else if (cleanBody.isNotEmpty()) {
                                SelectionContainer {
                                    FormattedMessageContent(text = cleanBody, isCli = isCli, fontScale = fontScale, onA2UiAction = onA2UiAction)
                                }
                            }
                            if (isLastMessage && !isStreaming && !message.isError &&
                                com.mbta.app.data.AppPrefs.isA2UiRenderEnabled(rawContext)
                            ) {
                                QuestionDismissals.load(rawContext)
                                if (!QuestionDismissals.contains(message.id)) {
                                    val askA2UiJson = remember(message.content, cleanBody) {
                                        if (com.mbta.app.chat.A2UiParser.hasA2UiBlock(cleanBody)) null
                                        else com.mbta.app.chat.A2UiParser.askMarkerToA2UiJson(message.content)
                                    }
                                    if (askA2UiJson != null) {
                                        if (cleanBody.isNotEmpty()) Spacer(modifier = Modifier.height(6.dp))
                                        SelectionContainer {
                                            A2UiBlock(askA2UiJson, fontScale = fontScale, onAction = { text ->
                                                if (text.isNotBlank()) onA2UiAction(text)
                                            })
                                        }
                                    }
                                }
                            }
                            if (!isStreaming && !message.isError) {
                                val fileRefs = remember(displayBody) { extractFileRefs(displayBody) }
                                FileRefCards(fileRefs, fromWeb = message.agentName.isNotBlank())
                            }
                            if (isStreaming) {
                                WavingDotsIndicator(statusText = processStatus, work = work)
                            } else if (isChecking) {
                                WavingDotsIndicator(statusText = "답 이어받는 중")
                            }
                        }
                        if (message.isError) {
                            TextButton(
                                onClick = onRetryLast,
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                modifier = Modifier.height(28.dp)
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(modifier = Modifier.size(4.dp))
                                Text("다시 시도", fontSize = 11.sp)
                            }
                        }
                        Row(
                            modifier = Modifier.padding(top = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ActionSquareBadge("C") { clipboard.setText(AnnotatedString(message.content)) }
                            ActionSquareBadge("P") { onQuoteToInput(message.content) }
                            if (showRawButton) {
                                ActionSquareBadge("R") { openRaw(message) }
                            }
                            answerStats(message)?.let { stats ->
                                Text(
                                    text = stats,
                                    fontSize = 9.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.9f)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FormattedMessageContent(text: String, isCli: Boolean, fontScale: Float = 1f, onA2UiAction: (String) -> Unit = {}) {
    val clipboard = LocalClipboardManager.current
    val segments = remember(text) {
        val result = mutableListOf<Triple<Boolean, String, String>>()
        val regex = Regex("```([a-zA-Z0-9_+-]*)\\n([\\s\\S]*?)```")
        var lastIdx = 0
        for (match in regex.findAll(text)) {
            if (match.range.first > lastIdx) {
                val plain = text.substring(lastIdx, match.range.first).trim()
                if (plain.isNotEmpty()) result.add(Triple(false, "", plain))
            }
            val lang = match.groupValues[1].ifBlank { "code" }
            val code = match.groupValues[2].trimEnd()
            result.add(Triple(true, lang, code))
            lastIdx = match.range.last + 1
        }
        if (lastIdx < text.length) {
            val tail = text.substring(lastIdx).trim()
            if (tail.isNotEmpty()) result.add(Triple(false, "", tail))
        }
        if (result.isEmpty()) result.add(Triple(false, "", text))
        result
    }

    var previewHtml by remember { mutableStateOf<String?>(null) }
    val spacing = rememberChatSpacing()

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        segments.forEach { (isCode, lang, body) ->
            if (!isCode && isCli) {
                // 터미널 출력은 기호를 해석하지 않고 그대로 보여줌
                Text(
                    text = body,
                    fontSize = (11.5f * fontScale).sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurface,
                    style = androidx.compose.material3.LocalTextStyle.current.spaced(spacing, 11.5f * fontScale, fontScale)
                )
                // 글은 그대로 두고, 적힌 이미지만 아래에 그림
                body.lines().flatMap { com.mbta.app.model.WebMedia.images(it) }.forEach { InlineImage(it.ref, it.alt, it.link) }
            } else if (!isCode) {
                MarkdownText(body, fontScale, spacing)
            } else if (com.mbta.app.chat.A2UiParser.isA2UiBlock(lang, body) && com.mbta.app.data.AppPrefs.isA2UiRenderEnabled(LocalContext.current)) {
                A2UiBlock(body, fontScale = fontScale, onAction = onA2UiAction)
            } else {
                val canPreviewHtml = com.mbta.app.model.WebMedia.isPreviewableHtml(lang, body)
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(lang, fontSize = 10.sp, color = MaterialTheme.colorScheme.primary)
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (canPreviewHtml) {
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        modifier = Modifier.clickable {
                                            previewHtml = com.mbta.app.model.WebMedia.wrapHtmlForPreview(lang, body)
                                        }
                                    ) {
                                        Text(
                                            text = "미리보기",
                                            fontSize = 10.sp,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                ActionSquareBadge("C") { clipboard.setText(AnnotatedString(body)) }
                            }
                        }
                        Box(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                            ZoomedText(fontScale) {
                                Text(
                                    text = body,
                                    fontSize = (10f * fontScale).sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }
        }

        val urls = remember(text) { extractHttpUrls(text) }
        if (urls.isNotEmpty()) {
            UrlActionCards(urls = urls, clipboard = clipboard)
        }
    }
    previewHtml?.let { html ->
        HtmlPreviewDialog(html = html, onDismiss = { previewHtml = null })
    }
}

/** 주소 끝의 문장부호와, CLI 화면에서 서식이 사라져 바로 붙은 조사(`…/device에`)를 떼어냄. `/` 뒤의 한글 경로는 그대로 둠 */
private fun trimUrlTail(url: String): String =
    url.trimEnd('.', ',', ';', ':').replace(pathTailHangul, "").trimEnd('.', ',', ';', ':')

internal fun extractHttpUrls(text: String): List<String> =
    Regex("https?://[^\\s<>)\"'`\\]]+")
        .findAll(text)
        .map { trimUrlTail(it.value) }
        .distinct()
        .take(10)
        .toList()

internal fun openUrlInSamsungInternet(context: android.content.Context, url: String) {
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            setPackage("com.sec.android.app.sbrowser")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }.onFailure {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}

@Composable
private fun UrlActionCards(urls: List<String>, clipboard: androidx.compose.ui.platform.ClipboardManager) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        urls.forEach { u ->
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { openUrlInSamsungInternet(context, u) }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = u,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    ActionSquareBadge("C") { clipboard.setText(AnnotatedString(u)) }
                    ActionSquareBadge("I") { openUrlInSamsungInternet(context, u) }
                }
            }
        }
    }
}


