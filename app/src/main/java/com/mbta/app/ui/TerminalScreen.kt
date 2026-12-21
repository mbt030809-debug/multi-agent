package com.mbta.app.ui

import android.content.Context
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.mbta.app.data.AppPrefs
import com.mbta.app.terminal.TerminalBootstrap
import com.mbta.app.terminal.TerminalManager
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val TerminalBg = Color(0xFF0E1117)
private val TerminalBarBg = Color(0xFF161B22)
private val TerminalBorder = Color(0xFF30363D)
private val TerminalKeyBg = Color(0xFF21262D)
private val TerminalKeyActiveBg = Color(0xFF1F6FEB)

/**
 * MbtA 내장 네이티브 터미널 화면.
 * - 최초 진입 시 공식 Termux bootstrap(~33MB)을 한 번 설치
 * - 설치 후에는 멀티 탭 TerminalView + 보조 키 바 + /sdcard 저장소 접근 제공
 */
@Composable
fun TerminalScreen(
    onBack: () -> Unit,
    embedded: Boolean = false,
    initialWorkDir: String? = null
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var installed by remember { mutableStateOf(TerminalBootstrap.isInstalled(context)) }
    var hasStorage by remember { mutableStateOf(TerminalBootstrap.hasAllFilesAccess(context)) }
    var installing by remember { mutableStateOf(false) }
    var installStage by remember { mutableStateOf("") }
    var installProgress by remember { mutableFloatStateOf(0f) }
    var installError by remember { mutableStateOf<String?>(null) }

    var fontSizeSp by remember { mutableFloatStateOf(AppPrefs.getTerminalFontSizeSp(context)) }
    var ctrlSticky by remember { mutableStateOf(false) }
    var altSticky by remember { mutableStateOf(false) }
    var shiftSticky by remember { mutableStateOf(false) }
    var terminalViewRef by remember { mutableStateOf<TerminalView?>(null) }
    var uploadingFile by remember { mutableStateOf(false) }
    var sessionPendingClose by remember { mutableStateOf<TerminalSession?>(null) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty() || uploadingFile) return@rememberLauncherForActivityResult
        uploadingFile = true
        scope.launch {
            try {
                val res = TerminalManager.saveUrisToUploads(context, uris)
                if (res.paths.isNotEmpty()) {
                    TerminalManager.sendText(res.paths.joinToString(" ") + " ")
                    terminalViewRef?.requestFocus()
                }
                val notice = buildString {
                    if (res.paths.isNotEmpty()) append("파일 ${res.paths.size}개 경로를 입력했습니다.")
                    if (res.skippedLarge > 0) {
                        if (isNotEmpty()) append(" ")
                        append("25MB 초과 ${res.skippedLarge}개 제외")
                    }
                    if (res.failed > 0) {
                        if (isNotEmpty()) append(" ")
                        append("${res.failed}개 읽기 실패")
                    }
                }
                if (notice.isNotBlank()) {
                    Toast.makeText(context, notice, Toast.LENGTH_SHORT).show()
                }
            } finally {
                uploadingFile = false
            }
        }
    }

    // 설정 화면에서 '모든 파일 접근 허용' 후 돌아오면 즉시 반영
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasStorage = TerminalBootstrap.hasAllFilesAccess(context)
                installed = TerminalBootstrap.isInstalled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 설치가 완료되면 기본 터미널 세션 자동 생성
    LaunchedEffect(installed) {
        if (installed) {
            runCatching {
                TerminalManager.ensureDefaultSession(context, initialWorkDir)
                kotlinx.coroutines.delay(350)
                TerminalManager.flushPendingCommand()
            }.onFailure { installError = "터미널 시작 오류: ${it.message ?: it.javaClass.simpleName}" }
        }
    }

    // 화면을 벗어나도 세션은 살려두고 View 참조만 해제
    DisposableEffect(Unit) {
        onDispose {
            TerminalManager.attachView(null)
        }
    }

    val startInstall: () -> Unit = {
        if (!installing) {
            installing = true
            installError = null
            installProgress = 0.02f
            installStage = "설치 준비 중..."
            scope.launch {
                val res = TerminalBootstrap.install(context) { prog ->
                    installStage = prog.stage
                    installProgress = prog.fraction
                }
                installing = false
                res.onSuccess {
                    runCatching { TerminalManager.ensureDefaultSession(context, initialWorkDir) }
                        .onSuccess { installed = true }
                        .onFailure { err ->
                            installError = "터미널 시작 오류: ${err.message ?: err.javaClass.simpleName}"
                        }
                }.onFailure { err ->
                    installError = err.message ?: err.javaClass.simpleName
                }
            }
        }
    }

    val rootMod = if (embedded) {
        Modifier.fillMaxSize().background(TerminalBg)
    } else {
        Modifier.fillMaxSize().background(TerminalBg).statusBarsPadding().navigationBarsPadding().imePadding()
    }
    Column(modifier = rootMod) {
        // 상단 바: 뒤로가기 · 탭 목록 · 새 탭 · 저장소 권한 배지
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(TerminalBarBg)
                .padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (!embedded) {
                IconButton(onClick = onBack, modifier = Modifier.size(28.dp)) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "채팅으로 돌아가기",
                        tint = Color(0xFFE6EDF3),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            if (installed) {
                // 세션 탭 바
                val tick = TerminalManager.uiTick
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    TerminalManager.sessions.forEachIndexed { idx, sess ->
                        val selected = idx == TerminalManager.activeIndex
                        val running = sess.isRunning
                        val rawTitle = sess.title?.takeIf { it.isNotBlank() }
                            ?: sess.mSessionName?.takeIf { it.isNotBlank() }
                            ?: "터미널 ${idx + 1}"
                        val label = if (running) rawTitle else "$rawTitle (종료)"
                        Surface(
                            onClick = { TerminalManager.selectSession(idx) },
                            shape = RoundedCornerShape(6.dp),
                            color = if (selected) Color(0xFF21262D) else Color.Transparent,
                            border = if (selected) BorderStroke(1.dp, TerminalBorder) else null
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = label,
                                    color = if (selected) Color(0xFFE6EDF3) else Color(0xFF8B949E),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (TerminalManager.sessions.size > 1 || !running) {
                                    Surface(
                                        onClick = { sessionPendingClose = sess },
                                        color = Color.Transparent,
                                        modifier = Modifier.size(16.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                Icons.Default.Close,
                                                contentDescription = "탭 닫기",
                                                tint = Color(0xFF8B949E),
                                                modifier = Modifier.size(12.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    // 새 터미널 탭
                    Surface(
                        onClick = { TerminalManager.createSession(context) },
                        shape = RoundedCornerShape(6.dp),
                        color = Color.Transparent,
                        modifier = Modifier.size(24.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.Add,
                                contentDescription = "새 터미널",
                                tint = Color(0xFF8B949E),
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                }
            } else {
                Text(
                    text = "내장 터미널 설치",
                    color = Color(0xFFE6EDF3),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
            }

            // 저장소 권한 배지
            if (!hasStorage) {
                Surface(
                    onClick = { TerminalBootstrap.openAllFilesAccessSettings(context) },
                    shape = RoundedCornerShape(6.dp),
                    color = Color(0xFF3B2E00),
                    border = BorderStroke(1.dp, Color(0xFFD29922))
                ) {
                    Text(
                        text = "저장소 권한",
                        color = Color(0xFFF2CC60),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }
            }
        }
        }
        HorizontalDivider(color = TerminalBorder)

        if (!installed) {
            // 최초 1회 부트스트랩 설치 화면
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = TerminalBarBg,
                    border = BorderStroke(1.dp, TerminalBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                Icons.Default.Terminal,
                                contentDescription = null,
                                tint = Color(0xFF58A6FF),
                                modifier = Modifier.size(26.dp)
                            )
                            Text(
                                text = "내장 리눅스 터미널 준비",
                                color = Color(0xFFE6EDF3),
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Text(
                            text = "리눅스 환경(~33MB)을 설치합니다.",
                            color = Color(0xFF8B949E),
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        )

                        // 저장소 권한 상태 행
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = TerminalBg,
                            border = BorderStroke(1.dp, TerminalBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "내장 저장소(/sdcard) 접근",
                                        color = Color(0xFFE6EDF3),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = if (hasStorage) "허용됨" else "권한 필요",
                                        color = if (hasStorage) Color(0xFF3FB950) else Color(0xFF8B949E),
                                        fontSize = 11.sp
                                    )
                                }
                                if (!hasStorage) {
                                    OutlinedButton(
                                        onClick = { TerminalBootstrap.openAllFilesAccessSettings(context) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                    ) {
                                        Text("권한 열기", fontSize = 11.sp)
                                    }
                                }
                            }
                        }

                        if (installing) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                LinearProgressIndicator(
                                    progress = { installProgress.coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Text(
                                    text = installStage,
                                    color = Color(0xFF58A6FF),
                                    fontSize = 12.sp
                                )
                            }
                        }

                        if (installError != null) {
                            Text(
                                text = "오류: $installError",
                                color = Color(0xFFF85149),
                                fontSize = 12.sp
                            )
                        }

                        Button(
                            onClick = startInstall,
                            enabled = !installing,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (installing) "설치 중..." else if (installError != null) "다시 시도" else "리눅스 환경 설치 시작")
                        }
                    }
                }
            }
        } else {
            // 본문: 네이티브 TerminalView (키보드가 열려도 PTY 높이를 고정해 재정렬·SIGWINCH를 막고 커서 위치에 맞춰 뷰만 이동)
            val activeSession = TerminalManager.activeSession()
            val density = LocalDensity.current
            val extraImePx = (WindowInsets.ime.getBottom(density) - WindowInsets.navigationBars.getBottom(density)).coerceAtLeast(0)
            val stableBounds = remember { IntArray(2) } // [0]=widthPx, [1]=fullHeightPx
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(TerminalBg)
                    .clipToBounds()
            ) {
                Layout(
                    modifier = Modifier.fillMaxSize(),
                    content = {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                TerminalView(ctx, null).apply {
                                    setBackgroundColor(android.graphics.Color.parseColor("#0E1117"))
                                    keepScreenOn = true
                                    isFocusable = true
                                    isFocusableInTouchMode = true
                                    addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                                        (v as? TerminalView)?.let { TerminalManager.applyImeShift(it) }
                                    }
                                    setOnTouchListener { v, event ->
                                        when (event.actionMasked) {
                                            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE ->
                                                v.parent?.requestDisallowInterceptTouchEvent(true)
                                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                                                v.parent?.requestDisallowInterceptTouchEvent(false)
                                        }
                                        false
                                    }
                                    setTerminalViewClient(object : TerminalViewClient {
                                        override fun onScale(scale: Float): Float {
                                            if (scale < 0.9f || scale > 1.1f) {
                                                val next = TerminalManager.clampFontSizeSp(fontSizeSp * scale)
                                                fontSizeSp = next
                                                AppPrefs.setTerminalFontSizeSp(ctx, next)
                                                applyTextSize(this@apply, next)
                                                return 1.0f
                                            }
                                            return scale
                                        }

                                        override fun onSingleTapUp(e: MotionEvent) {
                                            requestFocus()
                                            val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                                            imm.showSoftInput(this@apply, InputMethodManager.SHOW_IMPLICIT)
                                        }

                                        override fun shouldBackButtonBeMappedToEscape(): Boolean = false
                                        override fun shouldEnforceCharBasedInput(): Boolean = true
                                        override fun shouldUseCtrlSpaceWorkaround(): Boolean = false
                                        override fun isTerminalViewSelected(): Boolean = true
                                        override fun copyModeChanged(copyMode: Boolean) {}

                                        override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession): Boolean {
                                            if (keyCode == KeyEvent.KEYCODE_ENTER && !session.isRunning) {
                                                TerminalManager.closeSession(TerminalManager.activeIndex)
                                                if (TerminalManager.sessions.isEmpty()) {
                                                    TerminalManager.createSession(ctx)
                                                }
                                                return true
                                            }
                                            if (topRow < 0 && keyCode in setOf(
                                                    KeyEvent.KEYCODE_ENTER,
                                                    KeyEvent.KEYCODE_DEL,
                                                    KeyEvent.KEYCODE_DPAD_UP,
                                                    KeyEvent.KEYCODE_DPAD_DOWN,
                                                    KeyEvent.KEYCODE_DPAD_LEFT,
                                                    KeyEvent.KEYCODE_DPAD_RIGHT
                                                )
                                            ) {
                                                topRow = 0
                                                invalidate()
                                            }
                                            return false
                                        }

                                        override fun onKeyUp(keyCode: Int, e: KeyEvent): Boolean = false

                                        override fun onLongPress(event: MotionEvent): Boolean {
                                            startTextSelectionMode(event)
                                            return true
                                        }

                                        override fun readControlKey(): Boolean {
                                            val v = ctrlSticky
                                            if (v) ctrlSticky = false
                                            return v
                                        }

                                        override fun readAltKey(): Boolean {
                                            val v = altSticky
                                            if (v) altSticky = false
                                            return v
                                        }

                                        override fun readShiftKey(): Boolean {
                                            val v = shiftSticky
                                            if (v) shiftSticky = false
                                            return v
                                        }
                                        override fun readFnKey(): Boolean = false

                                        override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession): Boolean {
                                            if (topRow < 0) {
                                                topRow = 0
                                                invalidate()
                                            }
                                            return false
                                        }
                                        override fun onEmulatorSet() {
                                            TerminalManager.applyImeShift(this@apply)
                                        }
                                        override fun logError(tag: String?, message: String?) {}
                                        override fun logWarn(tag: String?, message: String?) {}
                                        override fun logInfo(tag: String?, message: String?) {}
                                        override fun logDebug(tag: String?, message: String?) {}
                                        override fun logVerbose(tag: String?, message: String?) {}
                                        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {}
                                        override fun logStackTrace(tag: String?, e: Exception?) {}
                                    })
                                    // TerminalView.setTypeface()는 mRenderer.mTextSize를 읽으므로 반드시 applyTextSize()로 mRenderer를 먼저 초기화해야 한다.
                                    applyTextSize(this, fontSizeSp)
                                    if (mRenderer != null) {
                                        setTypeface(TerminalManager.loadTerminalTypeface(ctx))
                                    }
                                    terminalViewRef = this
                                    TerminalManager.attachView(this)
                                    requestFocus()
                                }
                            },
                            update = { view ->
                                terminalViewRef = view
                                if (view.mRenderer == null) {
                                    applyTextSize(view, fontSizeSp)
                                    if (view.mRenderer != null) {
                                        view.setTypeface(TerminalManager.loadTerminalTypeface(context))
                                    }
                                }
                                if (activeSession != null && view.currentSession !== activeSession) {
                                    view.attachSession(activeSession)
                                    view.onScreenUpdated()
                                }
                                TerminalManager.applyImeShift(view)
                            }
                        )
                    }
                ) { measurables, constraints ->
                    val w = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.minWidth
                    val visH = if (constraints.hasBoundedHeight) constraints.maxHeight else constraints.minHeight
                    val fullH = TerminalManager.stableTerminalHeightPx(
                        visibleHeightPx = visH,
                        extraImePx = extraImePx,
                        currentWidthPx = w,
                        stableWidthPx = stableBounds[0],
                        stableFullHeightPx = stableBounds[1]
                    )
                    if (extraImePx == 0 || stableBounds[0] != w || fullH > stableBounds[1]) {
                        stableBounds[0] = w
                        stableBounds[1] = fullH
                    }
                    TerminalManager.updateViewportHeight(visH)
                    val placeable = measurables.first().measure(Constraints.fixed(w, fullH))
                    layout(w, visH) {
                        placeable.place(0, 0)
                    }
                }

                // 세션이 종료되었을 때 재시작 플로팅 버튼
                if (activeSession != null && !activeSession.isRunning) {
                    Surface(
                        onClick = {
                            TerminalManager.closeSession(TerminalManager.activeIndex)
                            TerminalManager.createSession(context)
                        },
                        shape = RoundedCornerShape(8.dp),
                        color = TerminalKeyActiveBg,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                            Text("새 셸 시작", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }

            HorizontalDivider(color = TerminalBorder)

            // 하단 보조 키 바 (맨 왼쪽 고정 파일첨부 버튼 + ESC / TAB / CTRL / ALT / SHIFT / 방향키 / ENTER)
            val sendExtra: (String) -> Unit = { key ->
                val seq = TerminalManager.extraKeySequence(
                    key = key,
                    ctrl = ctrlSticky,
                    alt = altSticky,
                    shift = shiftSticky
                )
                if (ctrlSticky) ctrlSticky = false
                if (altSticky) altSticky = false
                if (shiftSticky) shiftSticky = false
                if (seq.isNotEmpty()) TerminalManager.sendText(seq)
            }
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(TerminalBarBg)
                    .padding(horizontal = 6.dp, vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    onClick = { if (!uploadingFile) filePicker.launch(arrayOf("*/*")) },
                    shape = RoundedCornerShape(6.dp),
                    color = if (uploadingFile) TerminalKeyActiveBg else TerminalKeyBg,
                    border = BorderStroke(1.dp, if (uploadingFile) Color(0xFF58A6FF) else TerminalBorder)
                ) {
                    Box(
                        modifier = Modifier
                            .height(28.dp)
                            .padding(horizontal = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.AttachFile,
                            contentDescription = "파일 첨부",
                            tint = if (uploadingFile) Color.White else Color(0xFF58A6FF),
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ExtraKey("ESC") { sendExtra("ESC") }
                    ExtraKey("TAB") { sendExtra("TAB") }
                    ExtraKey("CTRL", active = ctrlSticky) { ctrlSticky = !ctrlSticky }
                    ExtraKey("ALT", active = altSticky) { altSticky = !altSticky }
                    ExtraKey("SHIFT", active = shiftSticky) { shiftSticky = !shiftSticky }
                    ExtraKey("←") { sendExtra("LEFT") }
                    ExtraKey("↓") { sendExtra("DOWN") }
                    ExtraKey("↑") { sendExtra("UP") }
                    ExtraKey("→") { sendExtra("RIGHT") }
                    ExtraKey("ENTER") { sendExtra("ENTER") }
                }
            }
            }
        }
    }

    val closeTarget = sessionPendingClose
    if (closeTarget != null) {
        val targetIdx = TerminalManager.sessions.indexOf(closeTarget)
        val targetTitle = closeTarget.title?.takeIf { it.isNotBlank() }
            ?: closeTarget.mSessionName?.takeIf { it.isNotBlank() }
            ?: if (targetIdx >= 0) "터미널 ${targetIdx + 1}" else "터미널"
        val targetRunning = closeTarget.isRunning
        AlertDialog(
            onDismissRequest = { sessionPendingClose = null },
            title = { Text("터미널 닫기") },
            text = {
                Text(
                    if (targetRunning) "'$targetTitle' 터미널을 닫으시겠습니까?\n실행 중인 작업이 종료됩니다."
                    else "'$targetTitle' 터미널 탭을 닫으시겠습니까?"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val idx = TerminalManager.sessions.indexOf(closeTarget)
                    if (idx >= 0) {
                        TerminalManager.closeSession(idx)
                        if (TerminalManager.sessions.isEmpty()) {
                            TerminalManager.createSession(context)
                        }
                    }
                    sessionPendingClose = null
                }) {
                    Text("닫기", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { sessionPendingClose = null }) {
                    Text("취소")
                }
            }
        )
    }
}

private fun applyTextSize(view: TerminalView?, sp: Float) {
    if (view == null) return
    val px = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP,
        sp,
        view.resources.displayMetrics
    ).roundToInt().coerceAtLeast(16)
    view.setTextSize(px)
}

@Composable
private fun ExtraKey(
    label: String,
    active: Boolean = false,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(6.dp),
        color = if (active) TerminalKeyActiveBg else TerminalKeyBg,
        border = BorderStroke(1.dp, if (active) Color(0xFF58A6FF) else TerminalBorder)
    ) {
        Box(
            modifier = Modifier
                .height(28.dp)
                .padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                color = if (active) Color.White else Color(0xFFE6EDF3),
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
            )
        }
    }
}

