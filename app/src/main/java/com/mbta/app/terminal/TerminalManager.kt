package com.mbta.app.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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

/**
 * 앱 프로세스 수명으로 살아 있는 내장 터미널 세션 관리자.
 * 채팅 화면으로 돌아가도 실행 중인 셸·에이전트·서버가 유지된다.
 */
object TerminalManager {

    private const val TAG = "MbtATerminal"
    private const val TRANSCRIPT_ROWS = 2000

    val sessions = mutableStateListOf<TerminalSession>()
    var activeIndex by mutableIntStateOf(0)
        private set
    var uiTick by mutableIntStateOf(0)
        private set

    private var seq = 0
    @Volatile
    private var appContext: Context? = null
    private var attachedView: TerminalView? = null

    private val sessionClient = object : TerminalSessionClient {
        override fun onTextChanged(changedSession: TerminalSession) {
            if (activeSession() === changedSession) {
                attachedView?.onScreenUpdated()
            }
        }

        override fun onTitleChanged(changedSession: TerminalSession) {
            uiTick++
        }

        override fun onSessionFinished(finishedSession: TerminalSession) {
            uiTick++
            if (activeSession() === finishedSession) {
                attachedView?.onScreenUpdated()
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
            val target = session ?: activeSession() ?: return
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val text = cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString() ?: return
            if (text.isNotEmpty()) {
                val bytes = text.toByteArray(Charsets.UTF_8)
                target.write(bytes, 0, bytes.size)
            }
        }

        override fun onBell(session: TerminalSession) {}

        override fun onColorsChanged(session: TerminalSession) {
            if (activeSession() === session) {
                attachedView?.onScreenUpdated()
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
        val bytes = text.toByteArray(Charsets.UTF_8)
        session.write(bytes, 0, bytes.size)
    }

    fun pasteFromClipboard(context: Context) {
        val session = activeSession() ?: return
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString() ?: return
        if (text.isNotEmpty()) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            session.write(bytes, 0, bytes.size)
        }
    }
}
