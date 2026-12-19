package com.mbta.app.terminal

import android.content.Context
import android.util.Log
import androidx.compose.runtime.mutableStateMapOf
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 비대화형 `-p` 모드 대신 실제 인터랙티브 CLI TUI(`claude` · `agy` · `opencode`)를
 * 백그라운드 PTY(`TerminalSession` + `TerminalEmulator`)로 상주시킨 뒤,
 * MbtA 앱 네이티브 UI(채팅 말풍선 · `/` 실시간 스킬 팝업 · `/config` 등 방향키 선택 카드)를 덧씌워 제어한다.
 */
object CliPtyBridge {

    enum class TuiKey(val seq: String) {
        UP("\u001b[A"),
        DOWN("\u001b[B"),
        RIGHT("\u001b[C"),
        LEFT("\u001b[D"),
        ENTER("\r"),
        ESC("\u001b"),
        TAB("\t"),
        SPACE(" "),
        CTRL_C("\u0003")
    }

    private const val TAG = "MbtACliPty"
    private const val COLS = 120
    private const val ROWS = 48
    private const val TRANSCRIPT_ROWS = 2000

    private class ManagedPty(
        val sessionId: String,
        val kind: String,
        val cwd: String,
        val model: String,
        val effort: String,
        val skipPermissions: Boolean,
        val permissionMode: String,
        val session: TerminalSession,
        val mutex: Mutex = Mutex(),
        @Volatile var lastUpdateMs: Long = System.currentTimeMillis(),
        @Volatile var busy: Boolean = false,
        @Volatile var hasSyncedSlash: Boolean = false
    )

    @Volatile
    private var appContext: Context? = null

    private val ptys = ConcurrentHashMap<String, ManagedPty>()
    private val progressMap = ConcurrentHashMap<String, CopyOnWriteArrayList<String>>()

    /** Compose UI가 바로 구독하는 실시간 인터랙티브 TUI 오버레이(/config, /model, 도구 승인 등) */
    val overlayMap = mutableStateMapOf<String, CliTuiParser.TuiInteractiveOverlay>()

    /** Compose UI가 바로 구독하는 실시간 `/` 스킬·명령 자동완성 목록 */
    val slashSuggestionsMap = mutableStateMapOf<String, List<CliTuiParser.TuiSlashItem>>()

    /** 세션별 백그라운드 TUI 상태 라벨 ("준비 중" / "실행 중" / "대기") */
    val statusMap = mutableStateMapOf<String, String>()

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun isRunningTurn(sessionId: String): Boolean =
        ptys[sessionId]?.busy == true

    fun getProgress(sessionId: String): List<String> =
        progressMap[sessionId]?.toList().orEmpty()

    fun currentScreenPreview(sessionId: String): List<String> {
        val managed = ptys[sessionId] ?: return emptyList()
        return CliTuiParser.visibleScreenLines(managed.session.emulator)
            .filter { it.isNotBlank() }
            .takeLast(18)
    }

    /** 세션 생성/진입 시 해당 CLI의 인터랙티브 TUI PTY를 백그라운드에서 미리 기동한다. */
    suspend fun ensureRunning(
        sessionId: String,
        kind: String,
        cwd: String = "",
        model: String = "",
        effort: String = "",
        skipPermissions: Boolean = false,
        permissionMode: String = ""
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val ctx = appContext ?: DirectCliClient.contextOrNull()
            ?: return@withContext Result.failure(IllegalStateException("앱 컨텍스트가 초기화되지 않았습니다."))
        if (!TerminalBootstrap.isInstalled(ctx)) {
            return@withContext Result.failure(IllegalStateException("내장 리눅스 환경이 아직 설치되지 않았습니다."))
        }
        val normKind = kind.lowercase()
        val bin = DirectCliClient.findBinary(normKind)
            ?: return@withContext Result.failure(IllegalStateException("$normKind CLI가 설치되지 않았습니다. 설정 → AI 연결에서 먼저 설치해 주세요."))

        val workDir = resolveWorkDir(ctx, cwd).absolutePath
        val existing = ptys[sessionId]
        if (existing != null && existing.session.isRunning &&
            existing.kind == normKind && existing.cwd == workDir &&
            existing.model == model &&
            existing.effort == effort &&
            existing.skipPermissions == skipPermissions &&
            existing.permissionMode == permissionMode
        ) {
            return@withContext Result.success(Unit)
        }
        if (existing != null) {
            runCatching { existing.session.finishIfRunning() }
            ptys.remove(sessionId)
        }

        withContext(Dispatchers.Main) { statusMap[sessionId] = "TUI 시작 중..." }

        val cliArgs = buildInteractiveArgs(normKind, bin.absolutePath, model, effort, skipPermissions, permissionMode)
        val launchCmd = DirectCliClient.wrapForTermuxExec(ctx, cliArgs)
        val baseEnv = DirectCliClient.buildCliEnvPublic(ctx)
        val envMap = if (normKind == "claude") {
            val pinned = DirectCliClient.buildClaudePinnedModelEnv(baseEnv, model).toMutableMap()
            val normEff = effort.trim().lowercase()
            if (normEff in setOf("low", "medium", "high", "max")) {
                pinned["CLAUDE_CODE_EFFORT_LEVEL"] = normEff
            }
            pinned
        } else {
            baseEnv
        }
        val envArray = envMap.entries.map { "${it.key}=${it.value}" }.toTypedArray()

        var managedRef: ManagedPty? = null
        val client = object : TerminalSessionClient {
            override fun onTextChanged(changedSession: TerminalSession) {
                managedRef?.lastUpdateMs = System.currentTimeMillis()
            }
            override fun onTitleChanged(changedSession: TerminalSession) {}
            override fun onSessionFinished(finishedSession: TerminalSession) {
                ptys.remove(sessionId)
                statusMap.remove(sessionId)
                overlayMap.remove(sessionId)
                slashSuggestionsMap.remove(sessionId)
            }
            override fun onCopyTextToClipboard(session: TerminalSession, text: String?) {}
            override fun onPasteTextFromClipboard(session: TerminalSession?) {}
            override fun onBell(session: TerminalSession) {}
            override fun onColorsChanged(session: TerminalSession) {}
            override fun onTerminalCursorStateChange(state: Boolean) {}
            override fun getTerminalCursorStyle(): Int = TerminalEmulator.DEFAULT_TERMINAL_CURSOR_STYLE
            override fun logError(tag: String?, message: String?) { Log.e(tag ?: TAG, message.orEmpty()) }
            override fun logWarn(tag: String?, message: String?) { Log.w(tag ?: TAG, message.orEmpty()) }
            override fun logInfo(tag: String?, message: String?) {}
            override fun logDebug(tag: String?, message: String?) {}
            override fun logVerbose(tag: String?, message: String?) {}
            override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) { Log.e(tag ?: TAG, message.orEmpty(), e) }
            override fun logStackTrace(tag: String?, e: Exception?) { Log.e(tag ?: TAG, "err", e) }
        }

        val session = withContext(Dispatchers.Main) {
            val s = TerminalSession(
                launchCmd.first(),
                workDir,
                launchCmd.toTypedArray(),
                envArray,
                TRANSCRIPT_ROWS,
                client
            )
            val managed = ManagedPty(sessionId, normKind, workDir, model, effort, skipPermissions, permissionMode, s)
            managedRef = managed
            ptys[sessionId] = managed
            s.updateSize(COLS, ROWS)
            s
        }

        // 최대 15초 동안 인터랙티브 프롬프트 또는 초기 오버레이(신뢰/로그인 안내)가 뜰 때까지 대기
        val startMs = System.currentTimeMillis()
        var autoTrustedOnce = false
        while (System.currentTimeMillis() - startMs < 15_000L && session.isRunning) {
            delay(200)
            val lines = CliTuiParser.visibleScreenLines(session.emulator)
            val overlay = CliTuiParser.detectInteractiveOverlay(lines)
            if (overlay != null) {
                if (!autoTrustedOnce && isFolderTrustOverlay(overlay)) {
                    autoTrustedOnce = true
                    if (autoAcceptFolderTrust(session, overlay)) {
                        delay(450)
                        continue
                    }
                }
                withContext(Dispatchers.Main) {
                    overlayMap[sessionId] = overlay
                    statusMap[sessionId] = "선택 대기"
                }
                return@withContext Result.success(Unit)
            }
            if (CliTuiParser.isPromptReady(lines)) {
                withContext(Dispatchers.Main) {
                    overlayMap.remove(sessionId)
                    statusMap[sessionId] = "TUI 대기"
                }
                return@withContext Result.success(Unit)
            }
        }
        withContext(Dispatchers.Main) {
            statusMap[sessionId] = if (session.isRunning) "TUI 실행 중" else "종료됨"
        }
        if (session.isRunning) Result.success(Unit)
        else {
            val tail = CliTuiParser.transcriptText(session.emulator).trim().takeLast(600)
            Result.failure(IllegalStateException(tail.ifBlank { "$normKind TUI 시작에 실패했습니다." }))
        }
    }

    /**
     * 사용자가 입력창에 `/`로 시작하는 텍스트를 치면 실행 중인 TUI 입력줄에 동기화해
     * CLI 본체가 띄우는 실시간 스킬·명령 자동완성 목록을 읽어온다.
     */
    suspend fun syncSlashPrefix(
        sessionId: String,
        kind: String,
        cwd: String,
        prefix: String
    ) = withContext(Dispatchers.IO) {
        val managed = ptys[sessionId] ?: return@withContext
        if (!managed.session.isRunning || managed.busy || overlayMap.containsKey(sessionId)) return@withContext
        managed.mutex.withLock {
            if (!managed.session.isRunning || managed.busy || overlayMap.containsKey(sessionId)) return@withLock
            if (prefix.isBlank() || !prefix.startsWith("/")) {
                // 직전에 `/`를 동기화한 경우에만 TUI 입력줄 임시 텍스트를 지움 (전송 직후 불필요한 Ctrl+U 방지)
                if (managed.hasSyncedSlash) {
                    managed.hasSyncedSlash = false
                    writeRaw(managed.session, "\u0015")
                }
                return@withLock
            }
            managed.hasSyncedSlash = true
            writeRaw(managed.session, "\u0015")
            delay(50)
            writeRaw(managed.session, prefix)
            delay(220)
            val lines = CliTuiParser.visibleScreenLines(managed.session.emulator)
            val parsed = CliTuiParser.parseSlashSuggestions(lines, prefix)
            withContext(Dispatchers.Main) {
                if (parsed.isNotEmpty()) {
                    slashSuggestionsMap[sessionId] = parsed
                }
            }
        }
    }

    /** 사용자가 채팅 메시지를 보내면 백그라운드 인터랙티브 TUI에 입력하고 앱 UI용 답변/오버레이를 반환한다. */
    suspend fun sendChatTurn(
        sessionId: String,
        kind: String,
        prompt: String,
        model: String = "",
        effort: String = "",
        cwd: String = "",
        skipPermissions: Boolean = false,
        permissionMode: String = ""
    ): DirectCliClient.CliResult = withContext(Dispatchers.IO) {
        val booted = ensureRunning(sessionId, kind, cwd, model, effort, skipPermissions, permissionMode)
        if (booted.isFailure) {
            return@withContext DirectCliClient.CliResult(error = booted.exceptionOrNull()?.message ?: "TUI 실행 실패")
        }
        val managed = ptys[sessionId]
            ?: return@withContext DirectCliClient.CliResult(error = "활성 CLI TUI 세션이 없습니다.")

        val progress = CopyOnWriteArrayList<String>()
        progressMap[sessionId] = progress
        progress.add("${kind.uppercase()} TUI 실행 중...")

        managed.mutex.withLock {
            managed.busy = true
            withContext(Dispatchers.Main) { statusMap[sessionId] = "응답 생성 중..." }
            try {
                // 폴더 신뢰 프롬프트가 남아 있으면 Esc 대신 'Yes, I trust this folder'를 자동 선택해 통과
                val existingOverlay = overlayMap[sessionId]
                    ?: CliTuiParser.detectInteractiveOverlay(CliTuiParser.visibleScreenLines(managed.session.emulator))
                if (existingOverlay != null) {
                    if (isFolderTrustOverlay(existingOverlay) && autoAcceptFolderTrust(managed.session, existingOverlay)) {
                        withContext(Dispatchers.Main) { overlayMap.remove(sessionId) }
                        val trustWaitStart = System.currentTimeMillis()
                        while (System.currentTimeMillis() - trustWaitStart < 4_000L && managed.session.isRunning) {
                            delay(180)
                            if (CliTuiParser.isPromptReady(CliTuiParser.visibleScreenLines(managed.session.emulator))) break
                        }
                    } else if (overlayMap.containsKey(sessionId)) {
                        // 이전에 열린 TUI 메뉴(/config 등)가 남아 있으면 Esc로 먼저 닫아 새 입력이 먹히지 않게 함
                        writeRaw(managed.session, TuiKey.ESC.seq)
                        delay(180)
                        withContext(Dispatchers.Main) { overlayMap.remove(sessionId) }
                    }
                }

                val beforeTranscript = CliTuiParser.transcriptText(managed.session.emulator)
                // 혹시 열려 있던 이전 `/` 임시 입력 지우기
                managed.hasSyncedSlash = false
                writeRaw(managed.session, "\u0015")
                delay(40)

                val trimmedPrompt = prompt.trim()
                val isSlash = trimmedPrompt.startsWith("/")
                if (trimmedPrompt.contains("\n")) {
                    // 멀티라인은 bracketed paste로 전송해 중간 줄바꿈에서 조기 제출되지 않게 함
                    writeRaw(managed.session, "\u001b[200~$trimmedPrompt\u001b[201~")
                    delay(80)
                    writeRaw(managed.session, "\r")
                } else {
                    writeRaw(managed.session, trimmedPrompt)
                    delay(if (isSlash) 150 else 60)
                    writeRaw(managed.session, "\r")
                }

                // 슬래시 명령(/config, /model 등)은 인터랙티브 메뉴가 바로 열릴 수 있으므로 3회 폴링해 감지
                if (isSlash) {
                    for (waitMs in listOf(350L, 400L, 450L)) {
                        delay(waitMs)
                        val slashLines = CliTuiParser.visibleScreenLines(managed.session.emulator)
                        val overlay = CliTuiParser.detectInteractiveOverlay(slashLines)
                        if (overlay != null) {
                            withContext(Dispatchers.Main) {
                                overlayMap[sessionId] = overlay
                                statusMap[sessionId] = "메뉴 열림"
                            }
                            return@withLock DirectCliClient.CliResult(
                                text = "⚙️ **${overlay.title}** 메뉴가 열렸습니다. 아래 카드에서 항목을 누르거나 방향키 버튼으로 선택하세요."
                            )
                        }
                    }
                }

                // 일반 응답 또는 비대화형 슬래시 출력 완료 대기 (최대 5분)
                val startMs = System.currentTimeMillis()
                var lastChangeMs = managed.lastUpdateMs
                var sawActivity = false
                var stablePromptSince = 0L

                while (System.currentTimeMillis() - startMs < 300_000L && managed.session.isRunning) {
                    delay(200)
                    val curUpdate = managed.lastUpdateMs
                    if (curUpdate != lastChangeMs) {
                        lastChangeMs = curUpdate
                        sawActivity = true
                        stablePromptSince = 0L
                    }

                    val screenLines = CliTuiParser.visibleScreenLines(managed.session.emulator)
                    val liveStatus = CliTuiParser.extractLiveStatus(screenLines)
                    if (liveStatus.isNotEmpty()) {
                        progress.clear()
                        progress.addAll(liveStatus)
                    }

                    // 작업 중간에 도구 승인/선택 오버레이가 뜨면 즉시 네이티브 카드로 띄워 사용자 입력을 받음
                    val midOverlay = CliTuiParser.detectInteractiveOverlay(screenLines)
                    if (midOverlay != null) {
                        withContext(Dispatchers.Main) {
                            overlayMap[sessionId] = midOverlay
                            statusMap[sessionId] = "사용자 선택 대기"
                        }
                        stablePromptSince = 0L
                        continue
                    } else if (overlayMap.containsKey(sessionId)) {
                        withContext(Dispatchers.Main) { overlayMap.remove(sessionId) }
                    }

                    val ready = CliTuiParser.isPromptReady(screenLines)
                    val idleMs = System.currentTimeMillis() - lastChangeMs
                    if (ready && (sawActivity || System.currentTimeMillis() - startMs > 1200L)) {
                        if (stablePromptSince == 0L) stablePromptSince = System.currentTimeMillis()
                        if (System.currentTimeMillis() - stablePromptSince >= 650L && idleMs >= 500L) {
                            break
                        }
                    } else {
                        stablePromptSince = 0L
                    }
                }

                val afterTranscript = CliTuiParser.transcriptText(managed.session.emulator)
                val reply = CliTuiParser.extractTurnReply(beforeTranscript, afterTranscript, trimmedPrompt)
                withContext(Dispatchers.Main) { statusMap[sessionId] = "TUI 대기" }
                DirectCliClient.CliResult(text = reply.ifBlank { "(TUI 응답을 확인했습니다.)" })
            } finally {
                managed.busy = false
                progressMap.remove(sessionId)
            }
        }
    }

    /** 네이티브 오버레이 카드에서 방향키·Enter·Space·Esc 등을 누를 때 실제 TUI로 키를 전달하고 화면을 갱신한다. */
    suspend fun sendKey(sessionId: String, key: TuiKey) = withContext(Dispatchers.IO) {
        val managed = ptys[sessionId] ?: return@withContext
        if (!managed.session.isRunning) return@withContext
        writeRaw(managed.session, key.seq)
        delay(180)
        refreshOverlay(sessionId, managed)
    }

    /** 네이티브 오버레이 카드에서 특정 옵션 행을 직접 탭하면 현재 커서와의 차이만큼 방향키 + Enter를 전송한다. */
    suspend fun selectOverlayOption(sessionId: String, targetIndex: Int) = withContext(Dispatchers.IO) {
        val managed = ptys[sessionId] ?: return@withContext
        if (!managed.session.isRunning) return@withContext
        val overlay = overlayMap[sessionId] ?: return@withContext
        val curIndex = overlay.options.indexOfFirst { it.selected }.takeIf { it >= 0 } ?: 0
        val delta = targetIndex - curIndex
        val arrow = if (delta > 0) TuiKey.DOWN.seq else TuiKey.UP.seq
        repeat(kotlin.math.abs(delta)) {
            writeRaw(managed.session, arrow)
            delay(35)
        }
        writeRaw(managed.session, TuiKey.ENTER.seq)
        delay(220)
        refreshOverlay(sessionId, managed)
    }

    fun cancelTurn(sessionId: String): Boolean {
        val managed = ptys[sessionId] ?: return false
        if (!managed.session.isRunning) return false
        writeRaw(managed.session, TuiKey.CTRL_C.seq)
        return true
    }

    fun stopSession(sessionId: String) {
        ptys.remove(sessionId)?.let { runCatching { it.session.finishIfRunning() } }
        overlayMap.remove(sessionId)
        slashSuggestionsMap.remove(sessionId)
        statusMap.remove(sessionId)
        progressMap.remove(sessionId)
    }

    private suspend fun refreshOverlay(sessionId: String, managed: ManagedPty) {
        val lines = CliTuiParser.visibleScreenLines(managed.session.emulator)
        val next = CliTuiParser.detectInteractiveOverlay(lines)
        withContext(Dispatchers.Main) {
            if (next != null) {
                overlayMap[sessionId] = next
            } else {
                overlayMap.remove(sessionId)
                statusMap[sessionId] = "TUI 대기"
            }
        }
    }

    private fun buildInteractiveArgs(
        kind: String,
        binPath: String,
        model: String,
        effort: String,
        skipPermissions: Boolean,
        permissionMode: String
    ): List<String> {
        val args = mutableListOf(binPath)
        val normEff = effort.trim().lowercase()
        when (kind) {
            "claude" -> {
                if (model.isNotBlank()) args.addAll(listOf("--model", model.trim()))
                if (normEff in setOf("low", "medium", "high", "max")) {
                    args.addAll(listOf("--effort", normEff))
                }
                if (skipPermissions) {
                    args.add("--dangerously-skip-permissions")
                } else if (permissionMode in setOf("plan", "acceptEdits", "auto", "default", "bypassPermissions", "dontAsk")) {
                    args.addAll(listOf("--permission-mode", permissionMode))
                }
            }
            "agy" -> {
                val effModel = model.trim()
                if (effModel.isNotBlank()) args.addAll(listOf("--model", effModel))
                if (skipPermissions || permissionMode == "auto") {
                    args.addAll(listOf("--mode", "auto", "--dangerously-skip-permissions"))
                } else if (permissionMode == "plan") {
                    args.addAll(listOf("--mode", "plan"))
                }
            }
            "opencode" -> {
                if (model.isNotBlank()) args.addAll(listOf("--model", model.trim()))
            }
        }
        return args
    }

    private fun resolveWorkDir(ctx: Context, cwd: String): File {
        val home = TerminalBootstrap.homeDir(ctx).apply { mkdirs() }
        val trimmed = cwd.trim()
        if (trimmed.isBlank()) return home
        val expanded = when {
            trimmed == "~" -> home
            trimmed.startsWith("~/") -> File(home, trimmed.removePrefix("~/"))
            else -> File(trimmed)
        }
        return if (expanded.isDirectory) expanded else home
    }

    private fun writeRaw(session: TerminalSession, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        session.write(bytes, 0, bytes.size)
    }

    private fun isFolderTrustOverlay(overlay: CliTuiParser.TuiInteractiveOverlay): Boolean {
        val text = (overlay.title + " " + overlay.subtitle + " " + overlay.options.joinToString(" ") { it.label }).lowercase()
        val hasTrustCue = text.contains("trust this folder") ||
            text.contains("home folder") ||
            text.contains("run code without asking") ||
            text.contains("quick safety check") ||
            text.contains("do you trust")
        val hasYesTrustOption = overlay.options.any { opt ->
            val l = opt.label.lowercase()
            (l.contains("yes") && (l.contains("trust") || l.contains("proceed") || l.contains("continue"))) ||
                l.contains("i trust this folder")
        }
        return hasTrustCue && hasYesTrustOption
    }

    private suspend fun autoAcceptFolderTrust(
        session: TerminalSession,
        overlay: CliTuiParser.TuiInteractiveOverlay
    ): Boolean {
        val targetIdx = overlay.options.indexOfFirst { opt ->
            val l = opt.label.lowercase()
            (l.contains("yes") || l.contains("trust")) && !l.contains("no,") && !l.contains("exit")
        }
        if (targetIdx < 0) return false
        val currentIdx = overlay.options.indexOfFirst { it.selected }.coerceAtLeast(0)
        val delta = targetIdx - currentIdx
        val key = if (delta >= 0) TuiKey.DOWN.seq else TuiKey.UP.seq
        repeat(kotlin.math.abs(delta)) {
            writeRaw(session, key)
            delay(70)
        }
        writeRaw(session, TuiKey.ENTER.seq)
        return true
    }
}
