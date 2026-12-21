package com.mbta.app.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 앱 프로세스 수명으로 살아 있는 내장 터미널 세션 관리자.
 * 채팅 화면으로 돌아가도 실행 중인 셸·에이전트·서버가 유지된다.
 */
object TerminalManager {

    private const val TAG = "MbtATerminal"
    private const val TRANSCRIPT_ROWS = 4000
    private const val BUNDLED_FONT_ASSET = "fonts/D2Coding.ttf"

    const val MIN_FONT_SIZE_SP = 9f
    const val MAX_FONT_SIZE_SP = 24f
    const val DEFAULT_FONT_SIZE_SP = 12f

    @Volatile
    private var cachedCustomFontKey: String = ""
    @Volatile
    private var cachedCustomFont: Typeface? = null
    @Volatile
    private var cachedBundledFont: Typeface? = null

    val sessions = mutableStateListOf<TerminalSession>()
    var activeIndex by mutableIntStateOf(0)
        private set
    var uiTick by mutableIntStateOf(0)
        private set

    private var seq = 0
    @Volatile
    private var appContext: Context? = null
    private var attachedView: TerminalView? = null
    private var visibleViewportHeightPx: Int = 0
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    data class UploadResult(
        val paths: List<String>,
        val skippedLarge: Int = 0,
        val failed: Int = 0
    )

    private const val MAX_UPLOAD_BYTES = 25L * 1024 * 1024
    private val UNSAFE_NAME_CHARS = Regex("[^A-Za-z0-9._가-힣-]")

    /** 하단 보조 키(ESC/TAB/ENTER/방향키)와 CTRL·ALT·SHIFT 조합을 터미널 이스케이프 시퀀스로 변환한다. */
    internal fun extraKeySequence(
        key: String,
        ctrl: Boolean = false,
        alt: Boolean = false,
        shift: Boolean = false
    ): String {
        val mod = 1 + (if (shift) 1 else 0) + (if (alt) 2 else 0) + (if (ctrl) 4 else 0)
        return when (key) {
            "ESC" -> "\u001B"
            "TAB" -> if (shift) "\u001B[Z" else "\t"
            "ENTER" -> when {
                shift -> "\n"        // Ctrl+J (LF): Claude/Antigravity 줄바꿈, CSI u 미지원 에뮬레이터 안전
                alt -> "\u001B\r"
                else -> "\r"
            }
            "UP" -> if (mod > 1) "\u001B[1;${mod}A" else "\u001B[A"
            "DOWN" -> if (mod > 1) "\u001B[1;${mod}B" else "\u001B[B"
            "RIGHT" -> if (mod > 1) "\u001B[1;${mod}C" else "\u001B[C"
            "LEFT" -> if (mod > 1) "\u001B[1;${mod}D" else "\u001B[D"
            else -> ""
        }
    }

    /** 터미널 입력에 안전하게 넣을 업로드 파일명을 만든다 (공백·셸 메타문자 제거, 확장자 보정). */
    internal fun safeUploadName(displayName: String?, mimeType: String?): String {
        val raw = displayName?.trim().orEmpty()
        val extFromMime = extensionForMime(mimeType)
        val cleaned = raw.replace(UNSAFE_NAME_CHARS, "_").trim('_', '.')
        val base = cleaned.ifBlank {
            if (mimeType.orEmpty().lowercase().startsWith("image/")) "photo" else "file"
        }
        val dot = base.lastIndexOf('.')
        val hasExt = dot > 0 && dot < base.lastIndex && base.length - dot - 1 <= 8
        return if (hasExt) base else "$base.$extFromMime"
    }

    private fun extensionForMime(mimeType: String?): String = when (mimeType?.lowercase()?.substringBefore(';')?.trim()) {
        "image/jpeg", "image/jpg" -> "jpg"
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/heic" -> "heic"
        "image/heif" -> "heif"
        "image/bmp" -> "bmp"
        "image/svg+xml" -> "svg"
        "application/pdf" -> "pdf"
        "text/plain" -> "txt"
        "text/markdown" -> "md"
        "application/json" -> "json"
        else -> "bin"
    }

    internal fun clampFontSizeSp(sp: Float): Float =
        if (sp.isNaN() || sp.isInfinite()) DEFAULT_FONT_SIZE_SP
        else sp.coerceIn(MIN_FONT_SIZE_SP, MAX_FONT_SIZE_SP)

    /**
     * 내장 터미널 글꼴을 불러온다.
     * 1순위: 사용자 커스텀 `~/.termux/font.ttf` (파일 수정 시각 기준 캐시)
     * 2순위: 앱 내장 `assets/fonts/D2Coding.ttf`
     * 3순위: 시스템 `Typeface.MONOSPACE`
     */
    fun loadTerminalTypeface(context: Context): Typeface {
        val customFile = File(TerminalBootstrap.homeDir(context), ".termux/font.ttf")
        if (customFile.isFile && customFile.canRead() && customFile.length() > 0L) {
            val key = "${customFile.absolutePath}:${customFile.lastModified()}:${customFile.length()}"
            val hit = cachedCustomFont
            if (hit != null && cachedCustomFontKey == key) return hit
            val loaded = runCatching { Typeface.createFromFile(customFile) }.getOrNull()
            if (loaded != null) {
                cachedCustomFontKey = key
                cachedCustomFont = loaded
                return loaded
            }
        }
        cachedBundledFont?.let { return it }
        val bundled = runCatching { Typeface.createFromAsset(context.assets, BUNDLED_FONT_ASSET) }.getOrNull()
        if (bundled != null) {
            cachedBundledFont = bundled
            return bundled
        }
        return Typeface.MONOSPACE
    }

    /**
     * 터미널 출력 갱신 시 사용자가 위로 올려 읽고 있던 위치(topRow < 0)를 유지한다.
     * 맨 아래(0)에 있을 때만 자동 스크롤하고, 위로 올려둔 상태면 밀려난 줄 수만큼 보정해 읽던 줄을 고정한다.
     */
    internal fun preservedTopRow(prevTopRow: Int, scrollShift: Int, activeTranscriptRows: Int): Int {
        if (prevTopRow >= 0) return 0
        val maxUp = activeTranscriptRows.coerceAtLeast(0)
        val shift = scrollShift.coerceAtLeast(0)
        return (prevTopRow - shift).coerceIn(-maxUp, 0)
    }

    /**
     * 키보드가 열리고 닫힐 때 TerminalView의 측정 높이를 일정하게 유지한다.
     * - 키보드가 닫혀 있으면(extraImePx == 0) 현재 가시 높이를 그대로 사용한다.
     * - 키보드가 열려 있고 가로 폭이 그대로면 기준 높이를 유지해 onSizeChanged·SIGWINCH(재정렬)를 막는다.
     * - 화면 회전 등으로 가로 폭이 바뀌었거나 기준 높이가 없으면 visibleHeight + extraImePx를 사용한다.
     */
    internal fun stableTerminalHeightPx(
        visibleHeightPx: Int,
        extraImePx: Int,
        currentWidthPx: Int,
        stableWidthPx: Int,
        stableFullHeightPx: Int
    ): Int {
        val vis = visibleHeightPx.coerceAtLeast(0)
        val ime = extraImePx.coerceAtLeast(0)
        if (ime == 0) return vis
        if (currentWidthPx == stableWidthPx && stableFullHeightPx >= vis) {
            return stableFullHeightPx
        }
        return vis + ime
    }

    /**
     * 키보드가 열려 가시 높이(visibleHeightPx)가 터미널 전체 높이(fullHeightPx)보다 작을 때,
     * PTY 크기를 바꾸지 않고 뷰만 위로 밀어 올릴 픽셀(>= 0)을 계산한다.
     */
    internal fun imeShiftPx(
        fullHeightPx: Int,
        visibleHeightPx: Int,
        cursorRow: Int,
        totalRows: Int,
        tailMarginRows: Int = 4
    ): Int {
        val maxShift = (fullHeightPx - visibleHeightPx).coerceAtLeast(0)
        if (maxShift == 0 || fullHeightPx <= 0 || totalRows <= 0) return 0
        val targetBottomRow = (cursorRow.coerceIn(0, totalRows - 1) + 1 + tailMarginRows.coerceAtLeast(0))
            .coerceAtMost(totalRows)
        val neededBottomPx = (targetBottomRow.toLong() * fullHeightPx / totalRows).toInt()
        return (neededBottomPx - visibleHeightPx).coerceIn(0, maxShift)
    }

    fun updateViewportHeight(visibleHeightPx: Int) {
        visibleViewportHeightPx = visibleHeightPx.coerceAtLeast(0)
        attachedView?.let { applyImeShift(it) }
    }

    fun applyImeShift(view: TerminalView) {
        val fullH = view.height
        val visH = visibleViewportHeightPx
        val emu = view.currentSession?.emulator
        val shift = if (fullH > 0 && visH > 0 && emu != null) {
            imeShiftPx(fullH, visH, emu.cursorRow, emu.mRows)
        } else {
            0
        }
        val targetY = -shift.toFloat()
        if (view.translationY != targetY) {
            view.translationY = targetY
        }
    }

    private fun updateViewPreservingScroll(view: TerminalView) {
        val prevTop = view.topRow
        val emu = view.currentSession?.emulator
        val scrollShift = emu?.scrollCounter ?: 0
        view.onScreenUpdated()
        if (prevTop < 0 && emu != null) {
            val target = preservedTopRow(prevTop, scrollShift, emu.screen.activeTranscriptRows)
            if (target != view.topRow) {
                view.topRow = target
                view.invalidate()
            }
        }
        applyImeShift(view)
    }

    private val sessionClient = object : TerminalSessionClient {
        override fun onTextChanged(changedSession: TerminalSession) {
            if (activeSession() === changedSession) {
                attachedView?.let { updateViewPreservingScroll(it) }
            }
        }

        override fun onTitleChanged(changedSession: TerminalSession) {
            uiTick++
        }

        override fun onSessionFinished(finishedSession: TerminalSession) {
            uiTick++
            if (activeSession() === finishedSession) {
                attachedView?.let { updateViewPreservingScroll(it) }
            }
        }

        override fun onCopyTextToClipboard(session: TerminalSession, text: String?) {
            val ctx = appContext ?: return
            if (text.isNullOrEmpty()) return
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("MbtA Terminal", text))
            Toast.makeText(ctx, "터미널 텍스트를 복사했습니다.", Toast.LENGTH_SHORT).show()
        }

        override fun onPasteTextFromClipboard(session: TerminalSession?) {
            val ctx = appContext ?: return
            pasteFromClipboard(ctx, session)
        }

        override fun onBell(session: TerminalSession) {}

        override fun onColorsChanged(session: TerminalSession) {
            if (activeSession() === session) {
                attachedView?.let { updateViewPreservingScroll(it) }
            }
        }

        override fun onTerminalCursorStateChange(state: Boolean) {
            attachedView?.setTerminalCursorBlinkerState(state, true)
        }

        override fun getTerminalCursorStyle(): Int = TerminalEmulator.DEFAULT_TERMINAL_CURSOR_STYLE

        override fun logError(tag: String?, message: String?) {
            Log.e(tag ?: TAG, message.orEmpty())
        }

        override fun logWarn(tag: String?, message: String?) {
            Log.w(tag ?: TAG, message.orEmpty())
        }

        override fun logInfo(tag: String?, message: String?) {
            Log.i(tag ?: TAG, message.orEmpty())
        }

        override fun logDebug(tag: String?, message: String?) {
            Log.d(tag ?: TAG, message.orEmpty())
        }

        override fun logVerbose(tag: String?, message: String?) {
            Log.v(tag ?: TAG, message.orEmpty())
        }

        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {
            Log.e(tag ?: TAG, message.orEmpty(), e)
        }

        override fun logStackTrace(tag: String?, e: Exception?) {
            Log.e(tag ?: TAG, "Exception", e)
        }
    }

    fun attachView(view: TerminalView?) {
        attachedView = view
        val cur = activeSession()
        if (view != null && cur != null) {
            if (view.currentSession !== cur) {
                view.attachSession(cur)
            }
            view.onScreenUpdated()
            applyImeShift(view)
        }
    }

    fun activeSession(): TerminalSession? =
        sessions.getOrNull(activeIndex.coerceIn(0, (sessions.size - 1).coerceAtLeast(0)))

    fun ensureDefaultSession(context: Context, workingDir: String? = null): TerminalSession {
        appContext = context.applicationContext
        val existing = activeSession()
        if (existing != null) return existing
        return createSession(context, workingDir)
    }

    fun createSession(context: Context, workingDir: String? = null): TerminalSession {
        val app = context.applicationContext
        appContext = app
        TerminalBootstrap.ensureStorageSymlinks(app)
        val home = TerminalBootstrap.homeDir(app).apply { mkdirs() }
        val cwd = workingDir?.takeIf { java.io.File(it).isDirectory } ?: home.absolutePath

        val bash = TerminalBootstrap.bashFile(app)
        val shellPath = if (bash.isFile && bash.canExecute()) bash.absolutePath else "/system/bin/sh"
        val args = if (shellPath.endsWith("/bash")) arrayOf("-l") else emptyArray()
        val env = TerminalBootstrap.buildEnvironmentArray(app)

        val session = TerminalSession(
            shellPath,
            cwd,
            args,
            env,
            TRANSCRIPT_ROWS,
            sessionClient
        )
        seq++
        session.mSessionName = "터미널 $seq"
        sessions.add(session)
        activeIndex = sessions.lastIndex
        attachedView?.let { v ->
            v.attachSession(session)
            v.onScreenUpdated()
            applyImeShift(v)
        }
        uiTick++
        return session
    }

    fun selectSession(index: Int) {
        if (index !in sessions.indices) return
        activeIndex = index
        val cur = sessions[index]
        attachedView?.let { v ->
            v.attachSession(cur)
            v.onScreenUpdated()
            applyImeShift(v)
        }
        uiTick++
    }

    fun closeSession(index: Int) {
        if (index !in sessions.indices) return
        val removed = sessions.removeAt(index)
        removed.finishIfRunning()
        if (sessions.isEmpty()) {
            activeIndex = 0
        } else {
            activeIndex = activeIndex.coerceIn(0, sessions.lastIndex)
            attachedView?.let { v ->
                v.attachSession(sessions[activeIndex])
                v.onScreenUpdated()
            }
        }
        uiTick++
    }

    @Volatile
    private var pendingCommand: String? = null

    fun queueCommand(cmd: String) {
        val session = activeSession()
        if (session != null && session.isRunning) {
            val bytes = cmd.toByteArray(Charsets.UTF_8)
            session.write(bytes, 0, bytes.size)
        } else {
            pendingCommand = cmd
        }
    }

    fun flushPendingCommand() {
        val cmd = pendingCommand ?: return
        val session = activeSession() ?: return
        pendingCommand = null
        val bytes = cmd.toByteArray(Charsets.UTF_8)
        session.write(bytes, 0, bytes.size)
    }

    fun sendText(text: String) {
        val session = activeSession() ?: return
        attachedView?.let { v ->
            if (v.topRow < 0) {
                v.topRow = 0
                v.invalidate()
            }
        }
        val bytes = text.toByteArray(Charsets.UTF_8)
        session.write(bytes, 0, bytes.size)
    }

    fun pasteFromClipboard(context: Context, sessionOverride: TerminalSession? = null) {
        val target = sessionOverride ?: activeSession() ?: return
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = cm.primaryClip ?: return
        if (clip.itemCount <= 0) return
        val item = clip.getItemAt(0)
        val uri = item.uri
        val plain = item.text?.toString()
        if (!plain.isNullOrEmpty()) {
            val bytes = plain.toByteArray(Charsets.UTF_8)
            target.write(bytes, 0, bytes.size)
            return
        }
        if (uri != null) {
            val app = context.applicationContext
            ioScope.launch {
                val res = saveUrisToUploads(app, listOf(uri))
                withContext(Dispatchers.Main) {
                    if (res.paths.isNotEmpty()) {
                        val out = (res.paths.joinToString(" ") + " ").toByteArray(Charsets.UTF_8)
                        target.write(out, 0, out.size)
                        Toast.makeText(app, "클립보드 파일을 올렸습니다.", Toast.LENGTH_SHORT).show()
                    } else {
                        val fallback = item.coerceToText(app)?.toString().orEmpty()
                        if (fallback.isNotEmpty()) {
                            val bytes = fallback.toByteArray(Charsets.UTF_8)
                            target.write(bytes, 0, bytes.size)
                        }
                    }
                }
            }
            return
        }
        val text = item.coerceToText(context)?.toString() ?: return
        if (text.isNotEmpty()) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            target.write(bytes, 0, bytes.size)
        }
    }

    /** 선택한 사진·파일 URI 들을 `~/.mbta-uploads` 에 복사하고 저장된 절대 경로 목록을 돌려준다. */
    suspend fun saveUrisToUploads(
        context: Context,
        uris: List<Uri>,
        maxBytes: Long = MAX_UPLOAD_BYTES
    ): UploadResult = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val dir = File(TerminalBootstrap.homeDir(app), ".mbta-uploads").apply { mkdirs() }
        val saved = mutableListOf<String>()
        var skippedLarge = 0
        var failed = 0
        val now = System.currentTimeMillis()
        uris.forEachIndexed { idx, uri ->
            val result = runCatching {
                val mime = app.contentResolver.getType(uri)
                var displayName: String? = null
                app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0 && c.moveToFirst()) displayName = c.getString(nameIdx)
                }
                val safe = safeUploadName(displayName, mime)
                val dest = File(dir, "${now}_${idx}_$safe")
                val input = app.contentResolver.openInputStream(uri)
                    ?: error("파일을 열 수 없습니다")
                var total = 0L
                var tooLarge = false
                input.use { ins ->
                    dest.outputStream().use { out ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > maxBytes) {
                                tooLarge = true
                                break
                            }
                            out.write(buf, 0, n)
                        }
                    }
                }
                if (tooLarge) {
                    dest.delete()
                    "LARGE"
                } else {
                    dest.absolutePath
                }
            }
            result.onSuccess { v ->
                if (v == "LARGE") skippedLarge++ else saved.add(v)
            }.onFailure {
                failed++
            }
        }
        UploadResult(paths = saved, skippedLarge = skippedLarge, failed = failed)
    }
}
