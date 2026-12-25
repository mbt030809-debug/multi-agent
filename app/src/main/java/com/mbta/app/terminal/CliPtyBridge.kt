package com.mbta.app.terminal

import android.content.Context
import android.os.FileObserver
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.mutableStateMapOf
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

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

    private const val A2UI_SYSTEM_PROMPT = "사용자는 모바일 앱에서 답을 본다. 비교·표·차트·폼처럼 카드가 더 읽기 좋을 때만, " +
        "마지막 답에 ```a2ui 코드 블록(v1.0 JSON: Column/Row/Card/Text/Button/TextField/CheckBox/Slider/ChoicePicker/Tabs/Image/VegaChart)을 넣을 수 있다. 중간 설명에는 넣지 않는다."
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
        val noShip: Boolean,
        /** CLI 대화 ID (Claude 세션 ID 또는 Antigravity 대화 ID). OpenCode 는 빈 값 */
        @Volatile var cliSessionId: String,
        val session: TerminalSession,
        val mutex: Mutex = Mutex(),
        @Volatile var lastUpdateMs: Long = System.currentTimeMillis(),
        /** 화면이 바뀐 횟수. 시각은 같은 1/1000초에 두 번 바뀌면 구별되지 않아 따로 셈 */
        val screenChanges: AtomicLong = AtomicLong(),
        @Volatile var busy: Boolean = false,
        /** 돌고 있는 턴이 지금까지 만든 출력 토큰 (작업 중 표시용) */
        @Volatile var liveOutput: Int = 0,
        @Volatile var hasSyncedSlash: Boolean = false,
        /** 사용자가 `/` 명령으로 연 메뉴가 남아 있음 (다음 전송 전에 닫아도 되는 것) */
        @Volatile var menuFromSlash: Boolean = false,
        /** 질문 카드에서 온 답. 완료 대기 루프가 가져가 CLI 에 전달 */
        @Volatile var questionReply: QuestionReply? = null,
        /** 턴 종료 시점에 실행 중인 백그라운드 태스크·서브에이전트가 남아 있는지 (폴링 전 onTrimMemory 슬립 보호용) */
        @Volatile var hasActiveBackgroundTasks: Boolean = false
    ) {
        /** 이 CLI 를 켠 뒤의 기록 전체를 이어 읽음 (백그라운드 작업은 턴이 끝난 뒤에도 남음). 읽을 때는 이것을 잠금 */
        val follow = TranscriptTail(kind)
        /** [follow] 를 읽기 시작하는 위치. 음수면 아직 보낸 글이 없음 */
        @Volatile var followFrom: Long = -1L
    }

    /** [text] 가 null 이면 건너뜀 */
    private class QuestionReply(val text: String?)

    @Volatile
    private var appContext: Context? = null

    private val ptys = ConcurrentHashMap<String, ManagedPty>()
    private val progressMap = ConcurrentHashMap<String, CopyOnWriteArrayList<String>>()
    private val bootLocks = ConcurrentHashMap<String, Mutex>()
    /** 지운 세션의 오케 이름: 늦게 끝난 턴이 대화 ID 를 다시 저장하지 않게 함 (세션 id 는 다시 쓰이지 않음) */
    private val forgottenOrch: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val agyClaimLock = Any()
    /** 글을 보냈지만 어느 대화에 기록됐는지 아직 모르는 `agy` 세션 → 보낸 글 ([agyClaimLock] 안에서 넣음) */
    private val agyAwaiting = ConcurrentHashMap<String, String>()
    private val cancels = TurnCancels()

    private val followScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val followLock = Any()
    /** 답이 끝난 뒤 남은 백그라운드 작업을 지켜보는 중인 세션. 화면이 앱을 살려 둘지 정하는 데 씀 */
    private val follows = mutableStateMapOf<String, Job>()
    /** 백그라운드 작업 뒤에 이어진 답이 끝남 (세션, 답의 글). 화면이 채움 */
    @Volatile
    var onFollowUp: (suspend (sessionId: String, answer: String) -> Unit)? = null

    private const val PREFS = "mbta_cli_sessions"
    private const val DIALOG_WAIT_MS = 120_000L
    private const val NO_RECORD_WAIT_MS = 15_000L
    /** `agy` 새 대화 초기화(샌드박스·대화 생성·첫 메시지 전송)는 10~15초 이상 걸릴 수 있어 여유를 둠 */
    private const val AGY_NEW_CONV_WAIT_MS = 35_000L
    private const val BOOT_QUIET_MS = 800L
    /** 비활성 유휴 CLI PTY 자동 슬립 기준 (5분) */
    internal const val CLI_IDLE_SLEEP_MS = 5 * 60_000L

    /** 유휴 CLI PTY 를 슬립(프로세스 종료, 대화 ID 보존)시킬지 판정하는 순수 규칙 */
    internal fun shouldSleepPty(
        isActiveSession: Boolean,
        busy: Boolean,
        hasOverlay: Boolean,
        hasQuestion: Boolean,
        idleMs: Long,
        force: Boolean = false,
        hasBackgroundWork: Boolean = false
    ): Boolean {
        if (busy || hasOverlay || hasQuestion || hasBackgroundWork) return false
        if (isActiveSession) return false
        return force || idleMs >= CLI_IDLE_SLEEP_MS
    }

    /** 한 번 쓰고 버리는 내부 호출 (라우터 분류·압축·역할 요약·승인 단계 실행). 대화를 저장하지 않고 끝나면 PTY 를 닫음 */
    fun isOneOff(sessionId: String): Boolean =
        sessionId.startsWith("role_") || sessionId.startsWith("compact_") ||
            sessionId.startsWith("orch2-router-") || sessionId.startsWith("orch2-approve-")

    /** 오케 v2 폴더 메인 전용 백그라운드 PTY (대화는 유지하되 UI 권한 카드가 없으므로 자동 수락 대상) */
    internal fun isOrchMain(sessionId: String): Boolean = sessionId.startsWith("orch2-main-")

    /** 오케가 쓰는 CLI (메인·워커·라우터·승인 실행). 화면이 따로 없어 사용자가 선택 창을 볼 수 없음 */
    internal fun isOrchSession(sessionId: String): Boolean = sessionId.startsWith("orch2-")

    /** 저장 키 앞에 붙는 말 (`agy:` 대화, `turn:` 보내 둔 턴) */
    private val KEY_PREFIXES = listOf("agy:", "turn:")

    /**
     * [keys] 중 오케 세션 [folderId] 가 쓴 이름: 워커 `orch2-<id>-t숫자`, 승인 `orch2-approve-<id>-t숫자`, 메인 `orch2-main-<id>`.
     * 이름 전체가 맞는 것만 고름. 앞부분만 같은 다른 세션이나, 누구 것인지 정할 수 없는 이름은 고르지 않음
     */
    internal fun orchSessionNames(keys: Collection<String>, folderId: String): Set<String> {
        if (folderId.isBlank()) return emptySet()
        val id = Regex.escape(folderId)
        // 'main-x' 의 워커와 'x-t1' 의 메인은 이름이 같을 수 있음
        val workerOk = !folderId.startsWith("main-") && !folderId.startsWith("approve-")
        val mainOk = !Regex(".*-t[0-9]+").matches(folderId)
        val worker = Regex("orch2-(approve-)?$id-t[0-9]+")
        return keys.map { key -> KEY_PREFIXES.firstOrNull { key.startsWith(it) }?.let { key.removePrefix(it) } ?: key }
            .filterTo(HashSet()) { (workerOk && worker.matches(it)) || (mainOk && it == "orch2-main-$folderId") }
    }

    private fun prefs() = appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 저장된 (대화 ID, 작업 폴더) */
    internal fun savedSession(sessionId: String): Pair<String, String>? =
        prefs()?.getString(sessionId, null)?.split('\n', limit = 2)?.takeIf { it.size == 2 }?.let { it[0] to it[1] }

    /** 새로 만든 세션처럼 `AgentSession.cliSessionId` 가 비어 있을 때 저장된 CLI 대화 ID 를 조회 */
    fun savedCliId(sessionId: String, kind: String): String {
        val norm = kind.lowercase()
        ptys[sessionId]?.takeIf { it.kind == norm }?.cliSessionId?.takeIf { it.isNotBlank() }?.let { return it }
        return when (norm) {
            "agy" -> savedAgySession(sessionId)?.first.orEmpty()
            "claude" -> savedSession(sessionId)?.first.orEmpty()
            else -> ""
        }
    }

    /** AI 연결을 바꿀 때 예전 CLI 대화 ID 저장값만 비움 (실행 중인 이전 턴 PTY 는 끊지 않음) */
    fun clearSavedSessionIds(sessionId: String) {
        if (sessionId.isBlank()) return
        prefs()?.edit()?.remove(sessionId)?.remove("agy:$sessionId")?.apply()
    }

    /** 세션이 이어갈 (대화 ID, 작업 폴더) 저장값 */
    internal fun sessionRecord(cliSessionId: String, workDir: String): String = "$cliSessionId\n$workDir"

    /**
     * 불러온 Claude 대화를 앱 세션에 묶어, 첫 글이 새 대화가 아니라 `--resume` 으로 이어지게 함.
     * PTY 를 켜기 전(세션을 목록에 넣기 전)에 불러야 함
     */
    fun adoptSession(sessionId: String, cliSessionId: String, cwd: String) {
        val ctx = appContext ?: return
        if (sessionId.isBlank() || cliSessionId.isBlank()) return
        prefs()?.edit()?.putString(sessionId, sessionRecord(cliSessionId, resolveWorkDir(ctx, cwd).absolutePath))?.apply()
    }

    private fun transcriptFile(cliSessionId: String): File? {
        val ctx = appContext ?: return null
        if (cliSessionId.isBlank()) return null
        return File(TerminalBootstrap.homeDir(ctx), ".claude/projects").listFiles()
            ?.map { File(it, "$cliSessionId.jsonl") }
            ?.firstOrNull { it.isFile }
    }

    private fun agyBrainRoot(ctx: Context): File =
        File(TerminalBootstrap.homeDir(ctx), ".gemini/antigravity-cli/brain")

    internal fun agyBrainDir(ctx: Context, conversationId: String): File =
        File(agyBrainRoot(ctx), conversationId)

    /**
     * `agy` 는 compact(`transcript.jsonl`)에서 긴 USER_INPUT·PLANNER_RESPONSE 중간을 `<truncated N bytes>` 로 자르므로
     * 원문이 그대로 기록되는 `transcript_full.jsonl` 을 우선 사용하고, 없을 때만 `transcript.jsonl` 로 폴백한다.
     */
    internal fun agyTranscriptFileInDir(dir: File): File? {
        val logs = File(dir, ".system_generated/logs")
        val full = File(logs, "transcript_full.jsonl")
        if (full.isFile) return full
        val compact = File(logs, "transcript.jsonl")
        return compact.takeIf { it.isFile }
    }

    internal fun agyTranscriptFile(conversationId: String): File? {
        val ctx = appContext ?: return null
        if (conversationId.isBlank()) return null
        return agyTranscriptFileInDir(agyBrainDir(ctx, conversationId))
    }

    private fun usesTranscript(kind: String): Boolean = kind == "claude" || kind == "agy"

    private fun transcriptFileFor(kind: String, cliSessionId: String): File? = when (kind) {
        "claude" -> transcriptFile(cliSessionId)
        "agy" -> agyTranscriptFile(cliSessionId)
        else -> null
    }

    private fun turnMarkId(kind: String, cliSessionId: String): String =
        if (kind == "agy") "agy:$cliSessionId" else cliSessionId

    private fun parseTurnLines(kind: String, lines: List<String>): ClaudeTranscript.Turn =
        if (kind == "agy") AgyStreamParser.parseTranscriptTurn(lines) else ClaudeTranscript.parseTurn(lines)

    private fun hasTurnMessage(kind: String, lines: List<String>): Boolean =
        if (kind == "agy") AgyStreamParser.hasMessage(lines) else ClaudeTranscript.hasMessage(lines)

    private fun snapshotAgyTranscripts(): Map<String, Long> {
        val ctx = appContext ?: DirectCliClient.contextOrNull() ?: return emptyMap()
        val root = agyBrainRoot(ctx)
        if (!root.isDirectory) return emptyMap()
        val out = HashMap<String, Long>()
        root.listFiles()?.forEach { dir ->
            if (!dir.isDirectory) return@forEach
            val f = agyTranscriptFileInDir(dir)
            if (f != null && f.isFile) out[dir.name] = f.length()
        }
        return out
    }

    /**
     * 전송 직전 스냅샷 대비 새로 쓰인 `agy` `transcript.jsonl` 중 [prompt] 와 일치하는
     * `USER_INPUT` 을 가진 대화를 찾는다. 다른 세션이 이미 점유한 대화 ID 는 제외하고, 하나로 정할 수 없으면 null.
     */
    private fun detectAgyConversationForPrompt(
        sessionId: String,
        preLengths: Map<String, Long>,
        prompt: String
    ): Triple<String, File, Long>? {
        val ctx = appContext ?: DirectCliClient.contextOrNull() ?: return null
        val root = agyBrainRoot(ctx)
        if (!root.isDirectory) return null
        val claimedByOthers = ptys.entries
            .filter { it.key != sessionId }
            .mapNotNull { it.value.cliSessionId.takeIf { id -> id.isNotBlank() } }
            .toSet()
        val candidates = root.listFiles()
            ?.filter { it.isDirectory && it.name !in claimedByOthers }
            ?.mapNotNull { dir ->
                val f = agyTranscriptFileInDir(dir) ?: return@mapNotNull null
                val prev = preLengths[dir.name] ?: 0L
                val len = f.length()
                if (len > prev) Triple(dir.name, f, prev) else null
            }
            .orEmpty()
        val picked = AgyStreamParser.pickConversation(
            candidates.map { (convId, f, prev) -> convId to linesAfter(f, prev) },
            prompt,
            agyAwaiting.filterKeys { it != sessionId }.values
        ) ?: return null
        return candidates.first { it.first == picked }
    }

    /**
     * 같은 글을 보낸 다른 `agy` 세션이 자기 대화를 찾을 때까지 기다린 뒤 [prompt] 를 등록한다.
     * 같은 글 둘이 함께 기록되면 어느 것이 자기 대화인지 구별할 수 없음. 시간 안에 못 하거나 취소되면 false
     */
    private suspend fun reserveAgyPrompt(sessionId: String, prompt: String, cancelled: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + AGY_NEW_CONV_WAIT_MS
        while (!cancelled()) {
            val reserved = synchronized(agyClaimLock) {
                val free = agyAwaiting.none { it.key != sessionId && AgyStreamParser.isSamePrompt(it.value, prompt) }
                if (free) agyAwaiting[sessionId] = prompt
                free
            }
            if (reserved) return true
            if (System.currentTimeMillis() >= deadline) return false
            delay(250)
        }
        return false
    }

    /** 저장된 Antigravity (대화 ID, 작업 폴더) */
    internal fun savedAgySession(sessionId: String): Pair<String, String>? =
        prefs()?.getString("agy:$sessionId", null)?.split('\n', limit = 2)?.takeIf { it.size == 2 }?.let { it[0] to it[1] }

    internal fun saveAgySession(sessionId: String, conversationId: String, workDir: String) {
        if (sessionId.isBlank() || conversationId.isBlank() || isOneOff(sessionId) || sessionId in forgottenOrch) return
        prefs()?.edit()?.putString("agy:$sessionId", sessionRecord(conversationId, workDir))?.apply()
    }

    internal fun saveTurnMark(sessionId: String, mark: TurnMark) {
        if (sessionId.isBlank() || isOneOff(sessionId) || sessionId in forgottenOrch) return
        prefs()?.edit()?.putString("turn:$sessionId", mark.encode())?.apply()
    }

    internal fun clearTurnMark(sessionId: String) {
        if (sessionId.isBlank()) return
        prefs()?.edit()?.remove("turn:$sessionId")?.apply()
    }

    /** `offset` 바이트 뒤에 새로 쌓인 완성된 줄 */
    private fun linesAfter(file: File?, offset: Long): List<String> {
        if (file == null || file.length() <= offset) return emptyList()
        return runCatching {
            java.io.RandomAccessFile(file, "r").use { raf ->
                raf.seek(offset)
                val bytes = ByteArray((raf.length() - offset).toInt())
                raf.readFully(bytes)
                String(bytes, Charsets.UTF_8).substringBeforeLast('\n', "").split('\n')
            }
        }.getOrDefault(emptyList())
    }

    private fun otherTranscriptChanged(file: File?, since: Long): Boolean =
        file?.parentFile?.listFiles()?.any { it != file && it.name.endsWith(".jsonl") && it.lastModified() > since } == true

    /** 보내 둔 턴의 기록 위치. `turn:<세션>` 에 저장해 다시 붙을 때 씀 */
    data class TurnMark(val cliSessionId: String, val offset: Long, val toolLog: Boolean) {
        fun encode(): String = "$cliSessionId\n$offset\n$toolLog"

        companion object {
            /** 예전 저장값(두 줄)은 작업 로그를 붙이는 것으로 읽음 */
            fun decode(value: String?): TurnMark? {
                val parts = value?.split('\n') ?: return null
                val offset = parts.getOrNull(1)?.toLongOrNull() ?: return null
                return TurnMark(parts[0], offset, parts.getOrNull(2) != "false")
            }
        }
    }

    private fun turnMark(sessionId: String): TurnMark? = TurnMark.decode(prefs()?.getString("turn:$sessionId", null))

    /** 다시 붙을 때, 끝날 때까지 기다려야 하는 상태인지 */
    internal fun isUnfinished(watch: Watch): Boolean = watch is Watch.Running || watch is Watch.Waiting

    /**
     * 화면을 다시 만든 뒤에도 CLI 가 답하는 중이면, 글을 보내지 않고 끝날 때까지 지켜봄 (진행·질문·승인 창 포함).
     * 지켜볼 턴이 없으면 null
     */
    suspend fun resumeTurn(sessionId: String): DirectCliClient.CliResult? {
        if (!isUnfinished(watchTurn(sessionId))) return null
        val mark = turnMark(sessionId) ?: return null
        val managed = ptys[sessionId] ?: return null
        return sendChatTurn(sessionId = sessionId, kind = managed.kind, prompt = "", toolLog = mark.toolLog, resume = mark)
    }

    /** 지시문이 붙는 내부 호출(오케)에만 대화 ID 를 돌려줌. 일반 대화에 채우면 새로고침이 CLI 기록으로 말풍선을 바꿈 */
    internal fun reportedCliId(sessionId: String, toolLog: Boolean, cliSessionId: String): String =
        if (!toolLog && !isOneOff(sessionId)) cliSessionId else ""

    /** 앱이 다시 시작된 뒤, 보내 둔 턴이 끝났으면 그 답. 다시 보내지 않음 */
    fun recoverTurn(sessionId: String): DirectCliClient.CliResult? {
        val mark = turnMark(sessionId) ?: return null
        val (turn, rawId) = parseMarkedTurn(mark)
        val reportedId = reportedCliId(sessionId, mark.toolLog, rawId)
        if (!turn.done || turn.text.isBlank()) return null
        clearTurnMark(sessionId)
        return resultOf(turn, mark.toolLog, reportedId).copy(recovered = true)
    }

    private fun parseMarkedTurn(mark: TurnMark): Pair<ClaudeTranscript.Turn, String> {
        if (mark.cliSessionId.startsWith("agy:")) {
            val convId = mark.cliSessionId.removePrefix("agy:")
            val lines = linesAfter(agyTranscriptFile(convId), mark.offset)
            var turn = AgyStreamParser.parseTranscriptTurn(lines)
            // 워커가 백그라운드 작업을 기다리는 동안은 끝난 턴이 아님
            val worker = ptys.values.any { it.cliSessionId == convId && it.noShip && it.session.isRunning }
            if (worker && !turn.isError && AgyStreamParser.backgroundState(lines).pending) turn = turn.copy(done = false)
            return turn to convId
        }
        val turn = ClaudeTranscript.parseTurn(linesAfter(transcriptFile(mark.cliSessionId), mark.offset))
        return turn to mark.cliSessionId
    }

    /** 답이 끝나기 전에 CLI 가 죽었을 때의 오류 글. [exitStatus] 가 음수면 그 번호의 신호로 죽은 것 */
    internal fun diedNotice(exitStatus: Int, partial: String, log: List<String>): String {
        val how = if (exitStatus < 0) "signal ${-exitStatus}" else "종료 코드 $exitStatus"
        val last = if (log.isEmpty()) "" else "마지막 작업:\n" + log.takeLast(5).joinToString("\n")
        return listOf("${com.mbta.app.model.InterruptedMessages.CLI_DIED} ($how).", partial, last)
            .filter { it.isNotBlank() }.joinToString("\n\n")
    }

    private fun joinText(a: String, b: String): String = listOf(a, b).filter { it.isNotBlank() }.joinToString("\n\n")

    /** 화면이 닫힌 뒤에도 답을 만드는 중인 세션 */
    fun unfinishedSessions(): List<String> =
        ptys.keys.filter { !isOneOff(it) && watchTurn(it) is Watch.Running }

    sealed class Watch {
        object Running : Watch()
        object Gone : Watch()
        data class Done(val text: String, val isError: Boolean) : Watch()
        data class Waiting(val question: String) : Watch()
    }

    /** 보낸 턴이 지금 어떤 상태인지. 대화 기록이 있는 CLI(Claude · Antigravity)에서 확인 */
    fun watchTurn(sessionId: String): Watch {
        val mark = turnMark(sessionId)
        if (mark != null) {
            val (turn, _) = parseMarkedTurn(mark)
            if (turn.done) return Watch.Done(turn.text, turn.isError)
            val managed = ptys[sessionId]?.takeIf { it.session.isRunning } ?: return Watch.Gone
            if (turn.question != null) return Watch.Waiting("질문에 답해 주세요")
            val overlay = CliTuiParser.detectInteractiveOverlay(CliTuiParser.visibleScreenLines(managed.session.emulator))
            return if (overlay != null) Watch.Waiting(overlay.title) else Watch.Running
        }
        val managed = ptys[sessionId]?.takeIf { it.session.isRunning && it.busy } ?: return Watch.Gone
        val overlay = CliTuiParser.detectInteractiveOverlay(CliTuiParser.visibleScreenLines(managed.session.emulator))
        return if (overlay != null) Watch.Waiting(overlay.title) else Watch.Running
    }

    private fun resultOf(turn: ClaudeTranscript.Turn, toolLog: Boolean, cliSessionId: String = ""): DirectCliClient.CliResult {
        val body = if (toolLog && turn.log.isNotEmpty()) {
            turn.text + "\n\n⏳ 작업 진행 로그:\n" + turn.log.joinToString("\n")
        } else {
            turn.text
        }
        return DirectCliClient.CliResult(
            text = if (turn.isError) "" else body,
            error = if (turn.isError) turn.text.ifBlank { "CLI 오류" } else null,
            inputTokens = turn.inputTokens,
            outputTokens = turn.outputTokens,
            servedModel = turn.model,
            cliSessionId = cliSessionId
        )
    }

    /** Compose UI가 바로 구독하는 실시간 인터랙티브 TUI 오버레이(/config, /model, 도구 승인 등) */
    val overlayMap = mutableStateMapOf<String, CliTuiParser.TuiInteractiveOverlay>()

    /** CLI 가 답을 기다리는 질문(AskUserQuestion 입력 JSON). 화면은 메뉴 카드 대신 대화 안의 A2UI 카드로 보여줌(`LiveQuestion`) */
    val questionMap = mutableStateMapOf<String, String>()

    /** 사용자의 선택이나 답을 기다리는 세션들 */
    fun waitingForUser(): Set<String> = overlayMap.keys.toSet() + questionMap.keys.toSet()

    /** 질문 카드의 답([answer] 가 null 이면 건너뜀). CLI 의 질문창을 Esc 로 닫고 답을 글로 보냄. 기다리던 질문이 없으면 false */
    fun answerQuestion(sessionId: String, answer: String?): Boolean {
        val managed = ptys[sessionId] ?: return false
        if (questionMap.remove(sessionId) == null) return false
        managed.questionReply = QuestionReply(answer)
        return true
    }

    /** Compose UI가 바로 구독하는 실시간 `/` 스킬·명령 자동완성 목록 */
    val slashSuggestionsMap = mutableStateMapOf<String, List<CliTuiParser.TuiSlashItem>>()

    /** 세션별 백그라운드 TUI 상태 라벨 ("준비 중" / "실행 중" / "대기") */
    val statusMap = mutableStateMapOf<String, String>()

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun isRunningTurn(sessionId: String): Boolean =
        ptys[sessionId]?.busy == true

    /** 지정 CLI 종류(claude·agy) 중 지금 실행 중인 PTY 가 있는지 */
    fun hasBusyPtyForKind(kind: String): Boolean {
        val norm = kind.lowercase()
        return ptys.values.any { it.kind == norm && it.session.isRunning && (it.busy || it.mutex.isLocked) }
    }

    /** 턴 종료 후에도 백그라운드 태스크·서브에이전트가 실행 중인 CLI 세션인지 (메모리 조회, I/O 없음) */
    fun hasActiveBackgroundTasks(sessionId: String): Boolean =
        ptys[sessionId]?.hasActiveBackgroundTasks == true

    /** 돌고 있는 턴이 지금까지 만든 출력 토큰 (메모리 조회, I/O 없음) */
    fun liveOutputTokens(sessionId: String): Long =
        ptys[sessionId]?.takeIf { it.busy }?.liveOutput?.toLong() ?: 0L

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
        permissionMode: String = "",
        noShip: Boolean = false,
        cliSessionId: String = ""
    ): Result<Unit> {
        return bootLocks.getOrPut(sessionId) { Mutex() }.withLock {
            // 화면을 다시 만든 직후에는 busy 가 풀려 있으므로, 답하는 중인 CLI 는 설정이 달라도 끊지 않음
            if (isUnfinished(watchTurn(sessionId))) return@withLock Result.success(Unit)
            boot(sessionId, kind, cwd, model, effort, skipPermissions, permissionMode, noShip, allowResume = true, explicitCliSessionId = cliSessionId)
        }
    }

    private suspend fun boot(
        sessionId: String,
        kind: String,
        cwd: String,
        model: String,
        effort: String,
        skipPermissions: Boolean,
        permissionMode: String,
        noShip: Boolean,
        allowResume: Boolean,
        explicitCliSessionId: String = ""
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val ctx = appContext ?: DirectCliClient.contextOrNull()
            ?: return@withContext Result.failure(IllegalStateException("앱 컨텍스트가 초기화되지 않았습니다."))
        if (!TerminalBootstrap.isInstalled(ctx)) {
            return@withContext Result.failure(IllegalStateException("내장 리눅스 환경이 아직 설치되지 않았습니다."))
        }
        val normKind = kind.lowercase()
        val effectiveModel = if (normKind == "agy") DirectCliClient.resolveAgyModel(model, effort) else model
        val bin = DirectCliClient.findBinary(normKind)
            ?: return@withContext Result.failure(IllegalStateException("$normKind CLI가 설치되지 않았습니다. 설정 → AI 연결에서 먼저 설치해 주세요."))

        val existing = ptys[sessionId]
        val saved = if (normKind == "agy") savedAgySession(sessionId) ?: savedSession(sessionId) else savedSession(sessionId)
        // 작업 폴더를 안 넘기는 호출(오케 메인)은 그 세션이 쓰던 폴더를 그대로 씀
        val workDir = if (cwd.isBlank()) {
            existing?.cwd ?: saved?.second ?: resolveWorkDir(ctx, cwd).absolutePath
        } else {
            resolveWorkDir(ctx, cwd).absolutePath
        }
        val explicitAgyId = explicitCliSessionId.trim().takeIf {
            allowResume && normKind == "agy" && it.isNotBlank() && agyBrainDir(ctx, it).isDirectory
        }
        if (existing != null && existing.session.isRunning &&
            // 답을 만드는 중에는 설정이 달라도 끊지 않음 (다음 전송 때 적용)
            (existing.busy || (existing.kind == normKind && existing.cwd == workDir &&
                existing.model == effectiveModel &&
                existing.effort == effort &&
                existing.skipPermissions == skipPermissions &&
                existing.permissionMode == permissionMode &&
                existing.noShip == noShip &&
                (explicitAgyId == null || existing.cliSessionId == explicitAgyId)))
        ) {
            return@withContext Result.success(Unit)
        }
        if (existing != null) {
            runCatching { existing.session.finishIfRunning() }
            ptys.remove(sessionId)
        }

        withContext(Dispatchers.Main) { statusMap[sessionId] = "TUI 시작 중..." }

        val resumeId = saved?.takeIf {
            allowResume && normKind == "claude" && it.second == workDir && transcriptFile(it.first) != null
        }?.first
        val agyResumeId = if (normKind == "agy") {
            AgyStreamParser.resolveResumeId(
                newConversation = !allowResume,
                explicitCliSessionId = explicitCliSessionId,
                savedAgy = savedAgySession(sessionId),
                workDirPath = workDir,
                hasBrainDir = { id -> agyBrainDir(ctx, id).isDirectory }
            ).takeIf { it.isNotBlank() }
        } else null
        val cliSessionId = when (normKind) {
            "claude" -> resumeId ?: java.util.UUID.randomUUID().toString()
            "agy" -> agyResumeId.orEmpty()
            else -> ""
        }
        val sessionArgs = when {
            normKind == "claude" && resumeId != null -> listOf("--resume", resumeId)
            normKind == "claude" -> listOf("--session-id", cliSessionId)
            else -> emptyList()
        }
        if (normKind == "claude" && !isOneOff(sessionId) && sessionId !in forgottenOrch) {
            prefs()?.edit()?.putString(sessionId, sessionRecord(cliSessionId, workDir))?.apply()
        } else if (normKind == "agy" && agyResumeId != null && !isOneOff(sessionId)) {
            saveAgySession(sessionId, agyResumeId, workDir)
        }
        // --disallowedTools 는 뒤의 인자를 모두 삼키므로 맨 끝에 둠
        val blocked = if (noShip && normKind == "claude") listOf("--disallowedTools") + DirectCliClient.NO_SHIP_TOOLS else emptyList()
        // 위키 도구 (--mcp-config·--allowedTools 도 뒤의 값을 삼키므로 뒤에 다른 옵션이 와야 함). 워커·내부 호출에는 안 붙임
        val wiki = if (normKind == "claude" && !noShip && !isOneOff(sessionId)) WikiLocal.claudeArgs(ctx) else emptyList()
        // A2UI 안내는 글마다 붙이지 않고 CLI 를 켤 때 한 번만
        val a2ui = if (normKind == "claude" && !noShip && !isOneOff(sessionId) && com.mbta.app.data.AppPrefs.isA2UiAutoPromptEnabled(ctx)) {
            listOf("--append-system-prompt", A2UI_SYSTEM_PROMPT)
        } else emptyList()
        val cliArgs = buildInteractiveArgs(normKind, bin.absolutePath, effectiveModel, effort, skipPermissions, permissionMode, agyResumeId.orEmpty()) +
            a2ui + wiki + sessionArgs + blocked
        val launchCmd = DirectCliClient.wrapForTermuxExec(ctx, cliArgs)
        val baseEnv = DirectCliClient.buildCliEnvPublic(ctx)
        val envMap = if (normKind == "claude") {
            val pinned = DirectCliClient.buildClaudePinnedModelEnv(baseEnv, effectiveModel).toMutableMap()
            val normEff = effort.trim().lowercase().let { if (it == "extra") "xhigh" else it }
            if (normEff in setOf("low", "medium", "high", "xhigh", "max")) {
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
                val managed = managedRef ?: return
                managed.lastUpdateMs = System.currentTimeMillis()
                managed.screenChanges.incrementAndGet()
            }
            override fun onTitleChanged(changedSession: TerminalSession) {}
            override fun onSessionFinished(finishedSession: TerminalSession) {
                // 새로 띄운 PTY 를 이전 프로세스의 종료 알림이 지우지 않게 함
                if (ptys[sessionId]?.session !== finishedSession) return
                stopFollowing(sessionId)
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
            val managed = ManagedPty(sessionId, normKind, workDir, effectiveModel, effort, skipPermissions, permissionMode, noShip, cliSessionId, s)
            managedRef = managed
            ptys[sessionId] = managed
            s.updateSize(COLS, ROWS)
            s
        }

        // 최대 15초 동안 인터랙티브 프롬프트 또는 초기 오버레이(신뢰/로그인 안내)가 뜰 때까지 대기
        val startMs = System.currentTimeMillis()
        var autoTrustedOnce = false
        var autoBypassedOnce = false
        while (System.currentTimeMillis() - startMs < 15_000L && session.isRunning) {
            delay(200)
            val lines = CliTuiParser.visibleScreenLines(session.emulator)
            val overlay = CliTuiParser.detectInteractiveOverlay(lines)
            if (overlay != null) {
                if (!autoTrustedOnce && isFolderTrustOverlay(overlay) && autoTrusts(sessionId, noShip)) {
                    autoTrustedOnce = true
                    if (autoAcceptFolderTrust(session)) {
                        // 화면이 바뀌기 전에 다시 읽으면 지나간 신뢰 창이 카드로 남음
                        awaitTrustGone(session)
                        continue
                    }
                }
                if (!autoBypassedOnce && isBypassConsentOverlay(overlay) && autoAcceptsBypass(sessionId, noShip, skipPermissions, permissionMode)) {
                    autoBypassedOnce = true
                    if (autoAcceptBypassConsent(session)) {
                        awaitOverlayGone(session, ::isBypassConsentOverlay)
                        continue
                    }
                }
                withContext(Dispatchers.Main) {
                    overlayMap[sessionId] = overlay
                    statusMap[sessionId] = "선택 대기"
                }
                return@withContext Result.success(Unit)
            }
            // 이전 대화를 다시 그리는 중에도 입력 표시가 보이므로, 화면이 잠잠해진 뒤에 글을 보냄
            val quiet = System.currentTimeMillis() - (managedRef?.lastUpdateMs ?: 0L) >= BOOT_QUIET_MS
            if (quiet && CliTuiParser.isPromptReady(lines)) {
                withContext(Dispatchers.Main) {
                    overlayMap.remove(sessionId)
                    statusMap[sessionId] = "TUI 대기"
                }
                return@withContext Result.success(Unit)
            }
        }
        if (!session.isRunning && (resumeId != null || agyResumeId != null)) {
            return@withContext boot(sessionId, kind, cwd, model, effort, skipPermissions, permissionMode, noShip, allowResume = false)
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
        cliSessionId: String = "",
        skipPermissions: Boolean = false,
        permissionMode: String = "",
        noShip: Boolean = false,
        toolLog: Boolean = true,
        resume: TurnMark? = null
    ): DirectCliClient.CliResult = withContext(Dispatchers.IO) {
        val trimmedPrompt = prompt.trim()
        if (trimmedPrompt == "/clear") {
            forgetSession(sessionId)
            return@withContext DirectCliClient.CliResult(text = "대화를 새로 시작합니다.")
        }
        // 취소 표는 boot 전에 받음: boot 중(PTY 가 없을 수 있음)에 누른 취소도 이 턴에 남음
        val ticket = cancels.begin(sessionId)
        try {
            val result = runTurn(ticket, sessionId, kind, trimmedPrompt, model, effort, cwd, cliSessionId, skipPermissions, permissionMode, noShip, toolLog, resume)
            // 턴이 결과를 정상 반환했으면(앱 종료가 아님) 복구 마크를 지워 다음 턴 부팅 중 재시작돼도 구 턴을 재탕하지 않게 함
            if (!cancels.hasOtherActive(sessionId)) clearTurnMark(sessionId)
            result
        } finally {
            cancels.end(sessionId)
        }
    }

    private suspend fun runTurn(
        ticket: Long,
        sessionId: String,
        kind: String,
        trimmedPrompt: String,
        model: String,
        effort: String,
        cwd: String,
        explicitCliSessionId: String,
        skipPermissions: Boolean,
        permissionMode: String,
        noShip: Boolean,
        toolLog: Boolean,
        resume: TurnMark?
    ): DirectCliClient.CliResult = withContext(Dispatchers.IO) {
        fun cancelled() = cancels.isCancelled(sessionId, ticket)
        val cancelledResult = DirectCliClient.CliResult(error = com.mbta.app.model.InterruptedMessages.CANCELLED)
        // busy 를 실행 잠금 안에서 세워, 화면의 선행 실행이 그 사이 다른 설정(noShip 없음)으로 PTY 를 갈아치우지 않게 함
        var booted = Result.success(Unit)
        val started = bootLocks.getOrPut(sessionId) { Mutex() }.withLock {
            if (resume == null) {
                // 이전 버전·예외로 남은 구 턴 마크가 있으면 boot 전에 지워 부팅 중 앱이 꺼져도 구 턴 보고를 재탕하지 않게 함
                if (ptys[sessionId]?.busy != true) clearTurnMark(sessionId)
                booted = boot(sessionId, kind, cwd, model, effort, skipPermissions, permissionMode, noShip, allowResume = true, explicitCliSessionId = explicitCliSessionId)
            }
            ptys[sessionId]?.also { if (booted.isSuccess) it.busy = true }
        }
        if (cancelled()) {
            if (booted.isSuccess) started?.busy = false
            return@withContext cancelledResult
        }
        if (booted.isFailure) {
            return@withContext DirectCliClient.CliResult(error = booted.exceptionOrNull()?.message ?: "TUI 실행 실패")
        }
        val managed = started
            ?: return@withContext DirectCliClient.CliResult(error = "CLI 가 바로 종료되었습니다. 내장 터미널에서 CLI 가 실행되는지 확인해 주세요.")

        val progress = CopyOnWriteArrayList<String>()
        progressMap[sessionId] = progress
        progress.add("${kind.uppercase()} TUI 실행 중...")

        managed.mutex.withLock {
            // 새 턴이 도는 동안의 기록은 턴이 읽음. 남은 작업은 턴이 끝난 뒤 다시 지켜봄
            stopFollowing(sessionId)
            managed.liveOutput = 0
            managed.busy = true
            // 앞 턴이 끝나기를 기다리던 중에 취소됨
            if (cancelled()) {
                managed.busy = false
                progressMap.remove(sessionId)
                return@withLock cancelledResult
            }
            managed.questionReply = null
            // 잠금 획득 뒤에만 이전 turn 기록을 지워, 같은 세션의 대기 전송이 진행 중인 오케 턴 기록을 먼저 지우지 않게 함
            if (resume == null) prefs()?.edit()?.remove("turn:$sessionId")?.apply()
            withContext(Dispatchers.Main) { statusMap[sessionId] = "응답 생성 중..." }
            try {
                if (resume == null && !clearDialogBeforeSend(sessionId, managed, ::cancelled)) {
                    if (cancelled()) return@withLock cancelledResult
                    return@withLock DirectCliClient.CliResult(
                        error = "CLI 가 선택을 기다리고 있어 글을 보내지 않았습니다. 선택 카드에서 고른 뒤 다시 보내 주세요. " +
                            "(권한 건너뛰기 동의 창이면 방패를 켠 CLI 세션에서 한 번 동의해야 합니다)"
                    )
                }

                val beforeTranscript = CliTuiParser.transcriptText(managed.session.emulator)
                if (resume != null && managed.kind == "agy" && managed.cliSessionId.isBlank() && resume.cliSessionId.startsWith("agy:")) {
                    managed.cliSessionId = resume.cliSessionId.removePrefix("agy:")
                }
                val usesRecord = usesTranscript(managed.kind)
                // 슬래시 명령은 기록에 글이 남지 않을 수 있어 등록하지 않음
                if (resume == null && managed.kind == "agy" && !trimmedPrompt.startsWith("/") &&
                    !reserveAgyPrompt(sessionId, trimmedPrompt, ::cancelled)
                ) {
                    if (cancelled()) return@withLock cancelledResult
                    return@withLock DirectCliClient.CliResult(
                        error = "다른 Antigravity 세션이 같은 글을 처리하는 중이라 보내지 않았습니다. 잠시 뒤 다시 보내 주세요."
                    )
                }
                val agyPreLengths = if (resume == null && managed.kind == "agy") snapshotAgyTranscripts() else emptyMap()
                var offset = resume?.offset ?: transcriptFileFor(managed.kind, managed.cliSessionId)?.length() ?: 0L
                if (managed.followFrom < 0L) managed.followFrom = offset
                val isSlash = trimmedPrompt.startsWith("/")
                val sentAt = System.currentTimeMillis()
                if (resume == null) {
                    if (managed.cliSessionId.isNotBlank() && !isOneOff(sessionId)) {
                        saveTurnMark(sessionId, TurnMark(turnMarkId(managed.kind, managed.cliSessionId), offset, toolLog))
                    }
                    // 혹시 열려 있던 이전 `/` 임시 입력 지우기
                    managed.hasSyncedSlash = false
                    writeRaw(managed.session, "\u0015")
                    delay(40)
                    // 입력 직전 확인: 취소한 턴은 글을 넣지 않음
                    if (cancelled()) {
                        prefs()?.edit()?.remove("turn:$sessionId")?.apply()
                        return@withLock cancelledResult
                    }
                    typePrompt(managed.session, trimmedPrompt)
                }
                // 대화 기록을 남기는 CLI(Claude·Antigravity)는 기록에 글이 생겨야 받은 것
                val recorded = resume == null && usesRecord && !isSlash

                // 슬래시 명령(/config, /model, /resume 등)은 인터랙티브 메뉴가 바로 열릴 수 있으므로 폴링해 감지
                if (isSlash) {
                    var detectedOverlay: CliTuiParser.TuiInteractiveOverlay? = null
                    for (waitMs in listOf(350L, 400L, 450L)) {
                        delay(waitMs)
                        val slashLines = CliTuiParser.visibleScreenLines(managed.session.emulator)
                        val overlay = CliTuiParser.detectInteractiveOverlay(slashLines)
                        if (overlay != null) {
                            detectedOverlay = overlay
                            break
                        }
                    }
                    if (detectedOverlay != null) {
                        var finalOverlay: CliTuiParser.TuiInteractiveOverlay = detectedOverlay
                        if (CliTuiParser.isOverlayLoading(finalOverlay)) {
                            for (i in 0 until 8) {
                                delay(500L)
                                val next = CliTuiParser.detectInteractiveOverlay(CliTuiParser.visibleScreenLines(managed.session.emulator))
                                if (next != null) {
                                    finalOverlay = next
                                    if (!CliTuiParser.isOverlayLoading(next)) break
                                }
                            }
                        }
                        val shownOverlay = finalOverlay
                        managed.menuFromSlash = true
                        withContext(Dispatchers.Main) {
                            overlayMap[sessionId] = shownOverlay
                            statusMap[sessionId] = "메뉴 열림"
                        }
                        return@withLock DirectCliClient.CliResult(
                            text = "⚙️ **${shownOverlay.title}** 메뉴가 열렸습니다. 아래 카드에서 항목을 누르거나 방향키 버튼으로 선택하세요."
                        )
                    }
                }

                // 완료 대기. Claude 는 대화 기록의 턴 종료로, 그 밖의 CLI 는 화면의 입력 대기로 판정
                // 화면이 그대로면 화면 해석만 건너뜀. 시간에 달린 판정(TurnWait·백그라운드 대기)은 확인할 때마다 함
                val wait = TurnWait(System.currentTimeMillis(), sentAt, managed.lastUpdateMs)
                val screens = ScreenWatch(trimmedPrompt) { CliTuiParser.visibleScreenLines(managed.session.emulator) }
                val tail = TranscriptTail(managed.kind)
                var file: File? = null
                var readLength = -1L
                var turn = ClaudeTranscript.Turn()
                var hasRecords = false
                // 질문에 답하기 전의 도구 기록
                var priorLog = emptyList<String>()
                // 질문에 답하기 전에 쓴 토큰
                var priorInput = 0
                var priorOutput = 0
                // 질문 앞의 설명. 답한 뒤에도 본문에 남김
                var preface = ""
                var skipped = false
                // 오케가 쓰는 agy 가 사용 한도에 걸렸을 때의 안내
                val watchesQuota = managed.kind == "agy" && isOrchSession(sessionId)
                var quotaNotice: String? = null
                // 끝나면 CLI 를 닫는 agy 세션은 백그라운드 작업까지 끝나야 완료
                val waitsBackground = managed.kind == "agy" && (managed.noShip || isOneOff(sessionId))
                var background = AgyStreamParser.Background(emptyList(), false)
                val backgroundWait = AgyStreamParser.BackgroundWait()
                var backgroundTimedOut = false

                while (managed.session.isRunning) {
                    delay(250)
                    val now = System.currentTimeMillis()
                    backgroundWait.nextCheck(background)
                    wait.screen(managed.lastUpdateMs, now)

                    val reply = managed.questionReply
                    if (reply != null) {
                        managed.questionReply = null
                        writeRaw(managed.session, TuiKey.ESC.seq)
                        val rejectStart = System.currentTimeMillis()
                        var closed = false
                        while (!closed && managed.session.isRunning && System.currentTimeMillis() - rejectStart < 5_000L) {
                            delay(150)
                            closed = tail.read(file, offset).turn.done
                        }
                        // 창이 안 닫혔으면 글을 치지 않음 (질문은 다음 확인에서 다시 뜸)
                        if (closed) {
                            if (reply.text == null) {
                                skipped = true
                                break
                            }
                            priorLog = priorLog + turn.log
                            priorInput += turn.inputTokens
                            priorOutput += turn.outputTokens
                            preface = joinText(preface, turn.text)
                            offset = file?.length() ?: offset
                            turn = ClaudeTranscript.Turn()
                            hasRecords = false
                            wait.held(System.currentTimeMillis())
                            delay(300)
                            if (cancelled()) break
                            typePrompt(managed.session, reply.text)
                        }
                        readLength = -1L
                        wait.asking(System.currentTimeMillis())
                        continue
                    }

                    if (managed.kind == "agy") {
                        if (managed.cliSessionId.isNotBlank()) {
                            if (file == null) file = agyTranscriptFile(managed.cliSessionId)
                            val length = file?.length() ?: 0L
                            if (length != readLength && length > offset) {
                                readLength = length
                                wait.recordGrew(now)
                                val record = tail.read(file, offset)
                                turn = record.turn
                                if (waitsBackground) background = record.background
                                hasRecords = hasRecords || record.hasMessage
                                if (hasRecords) agyAwaiting.remove(sessionId)
                            }
                        }
                        if (!hasRecords && resume == null) {
                            val detected = synchronized(agyClaimLock) {
                                detectAgyConversationForPrompt(sessionId, agyPreLengths, trimmedPrompt)?.also { (convId, _, _) ->
                                    managed.cliSessionId = convId
                                    agyAwaiting.remove(sessionId)
                                }
                            }
                            if (detected != null) {
                                val (convId, detectedFile, prevOffset) = detected
                                file = detectedFile
                                offset = prevOffset
                                readLength = detectedFile.length()
                                wait.recordGrew(now)
                                val record = tail.read(detectedFile, prevOffset)
                                turn = record.turn
                                if (waitsBackground) background = record.background
                                hasRecords = record.hasMessage
                                if (!isOneOff(sessionId)) {
                                    saveAgySession(sessionId, convId, managed.cwd)
                                    saveTurnMark(sessionId, TurnMark("agy:$convId", prevOffset, toolLog))
                                }
                            }
                        }
                    } else if (managed.cliSessionId.isNotBlank()) {
                        if (file == null) file = transcriptFile(managed.cliSessionId)
                        val length = file?.length() ?: 0L
                        if (length != readLength && length > offset) {
                            readLength = length
                            wait.recordGrew(now)
                            val record = tail.read(file, offset)
                            turn = record.turn
                            // 모드 같은 부가 기록만 생긴 것은 아직 받지 않은 것
                            hasRecords = hasRecords || record.hasMessage
                        }
                    }

                    managed.liveOutput = priorOutput + turn.outputTokens
                    val screen = screens.at(managed.screenChanges.get())
                    // 질문·선택 창을 기다리는 중에도 취소는 바로 끝냄 (남은 창은 Esc 로 닫음)
                    if (wait.cancelSettled(cancelled(), now)) {
                        if (screen.overlay != null) writeRaw(managed.session, TuiKey.ESC.seq)
                        break
                    }
                    // 한도 창의 항목(업그레이드·크레딧)은 고르지 않고 Esc 로 닫기만 함
                    quotaNotice = if (watchesQuota) screen.agyQuotaMenu else null
                    if (quotaNotice != null) {
                        writeRaw(managed.session, TuiKey.ESC.seq)
                        break
                    }
                    val shownPreface = if (turn.question != null) joinText(preface, turn.text) else preface
                    val head = if (shownPreface.isBlank()) emptyList() else listOf(com.mbta.app.model.PREFACE_MARK + shownPreface)
                    val recordLive = if (hasRecords) {
                        priorLog + turn.log + if (turn.question != null) emptyList() else turn.text.lines().filter { it.isNotBlank() }.map { "💬 ${it.trim()}" }
                    } else {
                        emptyList()
                    }
                    val waiting = if (turn.done && background.taskIds.isNotEmpty()) {
                        listOf("🔄 백그라운드 실행 중: " + background.taskIds.joinToString(", ") { it.substringAfterLast('/') })
                    } else {
                        emptyList()
                    }
                    val live = head + recordLive.ifEmpty { priorLog + screen.liveStatus } + waiting
                    if (live.isNotEmpty() && live != progress.toList()) {
                        progress.clear()
                        progress.addAll(live)
                    }

                    val question = turn.question?.takeIf { !cancelled() }
                    if (question != null) {
                        withContext(Dispatchers.Main) {
                            questionMap[sessionId] = question
                            overlayMap.remove(sessionId)
                            statusMap[sessionId] = "사용자 선택 대기"
                        }
                        wait.asking(now)
                        continue
                    } else if (questionMap.containsKey(sessionId)) {
                        withContext(Dispatchers.Main) { questionMap.remove(sessionId) }
                    }

                    // 작업 중간에 도구 승인/선택 창이 뜨면 카드로 띄우고 사용자를 기다림 (시간 제한 없음)
                    val midOverlay = screen.overlay
                    if (midOverlay != null) {
                        withContext(Dispatchers.Main) {
                            overlayMap[sessionId] = midOverlay
                            statusMap[sessionId] = "사용자 선택 대기"
                        }
                        wait.held(now)
                        continue
                    } else if (overlayMap.containsKey(sessionId)) {
                        withContext(Dispatchers.Main) { overlayMap.remove(sessionId) }
                    }

                    // 작업이 도는 채 답이 끝났거나 입력 대기 화면이면, 화면·무응답 제한으로 끝내지 않고 기다림
                    if (!turn.isError && background.pending &&
                        (turn.done || (background.taskIds.isNotEmpty() && screen.promptReady))
                    ) {
                        wait.held(now)
                        val waitedMs = backgroundWait.waiting(background, now)
                        val outcome = AgyStreamParser.turnOutcome(
                            turn.done, background.pending, managed.session.isRunning, waitedMs
                        )
                        if (outcome == AgyStreamParser.TurnOutcome.FAIL) {
                            backgroundTimedOut = waitedMs >= AgyStreamParser.BACKGROUND_WAIT_MS
                            break
                        }
                        continue
                    }
                    val mayResend = ((recorded && !hasRecords) || !usesRecord) && !cancelled() && !isSlash
                    // 기록이 있는 CLI 는 턴 종료를 기다림. 기록이 안 생기면(로컬 명령 등) 화면으로 끝냄
                    val readyNeededMs = when {
                        !usesRecord -> 650L
                        hasRecords -> 60_000L
                        managed.kind == "agy" && managed.cliSessionId.isBlank() -> AGY_NEW_CONV_WAIT_MS
                        else -> NO_RECORD_WAIT_MS
                    }
                    when (wait.next(now, turn.done, screen, mayResend, readyNeededMs)) {
                        TurnWait.Step.FINISH -> break
                        TurnWait.Step.PRESS_ENTER -> writeRaw(managed.session, "\r")
                        TurnWait.Step.KEEP -> Unit
                    }
                }

                if (cancelled()) {
                    withContext(Dispatchers.Main) { statusMap[sessionId] = "TUI 대기" }
                    withContext(Dispatchers.Main) { overlayMap.remove(sessionId) }
                    clearTurnMark(sessionId)
                    return@withLock cancelledResult
                }
                if (watchesQuota && quotaNotice == null && turn.text.isBlank()) {
                    quotaNotice = screens.at(managed.screenChanges.get()).agyQuotaMessage
                }
                if (quotaNotice != null) {
                    withContext(Dispatchers.Main) { statusMap[sessionId] = "TUI 대기" }
                    withContext(Dispatchers.Main) { overlayMap.remove(sessionId) }
                    clearTurnMark(sessionId)
                    return@withLock DirectCliClient.CliResult(
                        error = quotaNotice,
                        inputTokens = priorInput + turn.inputTokens,
                        outputTokens = priorOutput + turn.outputTokens,
                        cliSessionId = reportedCliId(sessionId, toolLog, managed.cliSessionId)
                    )
                }

                if (managed.kind == "agy" && !hasRecords && resume == null) {
                    val detected = synchronized(agyClaimLock) {
                        detectAgyConversationForPrompt(sessionId, agyPreLengths, trimmedPrompt)?.also { (convId, _, _) ->
                            managed.cliSessionId = convId
                        }
                    }
                    if (detected != null) {
                        val (convId, detectedFile, prevOffset) = detected
                        file = detectedFile
                        offset = prevOffset
                        if (!isOneOff(sessionId)) {
                            saveAgySession(sessionId, convId, managed.cwd)
                            saveTurnMark(sessionId, TurnMark("agy:$convId", prevOffset, toolLog))
                        }
                    }
                }
                if (file == null && managed.cliSessionId.isNotBlank()) file = transcriptFileFor(managed.kind, managed.cliSessionId)
                // 새 대화(offset == 0)에서 transcript.jsonl 이 먼저 감지됐더라도 최종 읽기 시 transcript_full.jsonl 이 있으면 원문 파일을 사용
                if (managed.kind == "agy" && offset == 0L && file?.name == "transcript.jsonl") {
                    File(file.parentFile, "transcript_full.jsonl").takeIf { it.isFile }?.let { file = it }
                }
                val finalLines = linesAfter(file, offset)
                if (hasTurnMessage(managed.kind, finalLines)) hasRecords = true
                if (hasRecords) turn = parseTurnLines(managed.kind, finalLines)
                if (managed.kind == "agy" && file != null && file.isFile) {
                    managed.hasActiveBackgroundTasks = runCatching {
                        file.useLines(Charsets.UTF_8) { seq -> AgyStreamParser.hasRunningBackgroundTasks(seq) }
                    }.getOrDefault(false)
                }
                val leftBackground = if (waitsBackground) AgyStreamParser.backgroundState(finalLines) else background
                if (waitsBackground && !turn.isError && !cancelled() && !skipped && leftBackground.pending) {
                    return@withLock DirectCliClient.CliResult(
                        error = AgyStreamParser.backgroundFailure(backgroundTimedOut, managed.session.isRunning, leftBackground),
                        inputTokens = priorInput + turn.inputTokens,
                        outputTokens = priorOutput + turn.outputTokens,
                        cliSessionId = reportedCliId(sessionId, toolLog, managed.cliSessionId)
                    )
                }
                // 받지 않은 글의 화면(시작 로고·이전 대화)을 답으로 저장하지 않음.
                // 같은 폴더의 다른 기록이 그 사이 바뀌었으면 CLI 안에서 대화를 바꾼 것일 수 있어 화면을 읽음
                val otherChanged = managed.kind == "claude" && otherTranscriptChanged(file, sentAt)
                if (recorded && !hasRecords && !cancelled() && !skipped && !otherChanged) {
                    writeRaw(managed.session, "\u0015")
                    return@withLock DirectCliClient.CliResult(error = "CLI 가 글을 받지 못했습니다. 다시 보내 주세요.")
                }
                withContext(Dispatchers.Main) { statusMap[sessionId] = "TUI 대기" }
                if (skipped) turn = turn.copy(text = joinText(turn.text, "(질문을 건너뛰었습니다.)"), isError = false)
                val reportedId = reportedCliId(sessionId, toolLog, managed.cliSessionId)
                // 답이 끝나기 전에 CLI 가 죽은 것은 완료가 아님. 남은 화면 글을 답으로 저장하지 않음
                if (!managed.session.isRunning && !turn.done && !cancelled() && !skipped && !isSlash) {
                    return@withLock DirectCliClient.CliResult(
                        error = diedNotice(managed.session.exitStatus, joinText(preface, turn.text), priorLog + turn.log),
                        inputTokens = priorInput + turn.inputTokens,
                        outputTokens = priorOutput + turn.outputTokens,
                        cliSessionId = reportedId
                    )
                }
                if (turn.text.isNotBlank()) {
                    return@withLock resultOf(
                        turn.copy(
                            text = joinText(preface, turn.text), log = priorLog + turn.log,
                            inputTokens = priorInput + turn.inputTokens, outputTokens = priorOutput + turn.outputTokens
                        ),
                        toolLog, reportedId
                    )
                }

                // 이어받기는 보낸 글을 모르므로 화면에서 답을 긁지 않음
                if (resume != null) {
                    return@withLock DirectCliClient.CliResult(error = com.mbta.app.model.InterruptedMessages.RESTARTED)
                }
                val reply = CliTuiParser.extractTurnReply(beforeTranscript, CliTuiParser.transcriptText(managed.session.emulator), trimmedPrompt)
                if (reply.isBlank() && !isSlash && !cancelled() &&
                    (!wait.sawActivity || CliTuiParser.isStillInInput(CliTuiParser.visibleScreenLines(managed.session.emulator), trimmedPrompt))
                ) {
                    writeRaw(managed.session, "\u0015")
                    return@withLock DirectCliClient.CliResult(error = "CLI 가 글을 받지 못했습니다. 다시 보내 주세요.")
                }
                DirectCliClient.CliResult(text = reply.ifBlank { "(TUI 응답을 확인했습니다.)" }, cliSessionId = reportedId)
            } finally {
                agyAwaiting.remove(sessionId)
                managed.busy = false
                progressMap.remove(sessionId)
                questionMap.remove(sessionId)
                // 답을 돌려주기 전에 시작해, 앱을 살려 두는 서비스가 그 사이에 꺼지지 않게 함
                runCatching { followBackground(managed) }.onFailure { Log.w(TAG, "background follow failed", it) }
            }
        }
    }

    /** 답이 끝난 뒤 백그라운드 작업을 지켜보는 중인 세션들 */
    fun waitingForBackground(): Set<String> = follows.keys.toSet()

    private fun stopFollowing(sessionId: String) {
        synchronized(followLock) { follows.remove(sessionId) }?.cancel()
    }

    /**
     * 백그라운드 작업이 남았으면 기록 파일의 변경 신호를 받아 이어진 답을 알림. 앱이 뒤에 있어도 동작함.
     * 오케·예약 작업·한 번 쓰는 호출은 이어진 답을 보여 줄 대화가 없어 지켜보지 않음
     */
    private fun followBackground(managed: ManagedPty) {
        val sessionId = managed.sessionId
        if (managed.followFrom < 0L || !managed.session.isRunning || managed.noShip) return
        if (isOneOff(sessionId) || isOrchSession(sessionId) || sessionId.startsWith("sched_")) return
        val file = transcriptFileFor(managed.kind, managed.cliSessionId) ?: return
        fun read() = synchronized(managed.follow) { managed.follow.read(file, managed.followFrom) }
        val first = read()
        if (!first.background.pending) return
        val changes = Channel<Unit>(Channel.CONFLATED)
        @Suppress("DEPRECATION") // File 을 받는 생성자는 안드로이드 10 부터 있음
        val observer = object : FileObserver(file.path, FileObserver.MODIFY or FileObserver.CLOSE_WRITE) {
            override fun onEvent(event: Int, path: String?) {
                changes.trySend(Unit)
            }
        }
        val job = followScope.launch(start = CoroutineStart.LAZY) {
            val me = coroutineContext[Job]
            try {
                observer.startWatching()
                BackgroundFollow(
                    read = ::read,
                    changes = changes,
                    alive = { managed.session.isRunning },
                    onAnswer = { answer -> onFollowUp?.invoke(sessionId, answer) },
                    nowMs = { SystemClock.elapsedRealtime() },
                ).run(first.answers)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "background follow stopped", e)
            } finally {
                observer.stopWatching()
                synchronized(followLock) { if (follows[sessionId] === me) follows.remove(sessionId) }
            }
        }
        synchronized(followLock) { follows.put(sessionId, job) }?.cancel()
        job.start()
    }

    /**
     * 글을 보내기 전에 화면에 남은 창을 정리. 폴더 신뢰 창은 통과, 사용자가 `/` 로 연 메뉴는 닫음.
     * 그 밖의 선택 창(권한 동의 등)은 앱이 대신 누르거나 닫지 않고 사용자를 기다림. 끝까지 남으면 false
     */
    private suspend fun clearDialogBeforeSend(sessionId: String, managed: ManagedPty, cancelled: () -> Boolean): Boolean {
        fun screenOverlay() = CliTuiParser.detectInteractiveOverlay(CliTuiParser.visibleScreenLines(managed.session.emulator))
        var overlay = screenOverlay()
        if (overlay != null && isFolderTrustOverlay(overlay) && autoTrusts(sessionId, managed.noShip) &&
            autoAcceptFolderTrust(managed.session)
        ) {
            val trustWaitStart = System.currentTimeMillis()
            while (System.currentTimeMillis() - trustWaitStart < 4_000L && managed.session.isRunning) {
                delay(180)
                if (CliTuiParser.isPromptReady(CliTuiParser.visibleScreenLines(managed.session.emulator))) break
            }
            overlay = screenOverlay()
        } else if (overlay != null && isBypassConsentOverlay(overlay) &&
            autoAcceptsBypass(sessionId, managed.noShip, managed.skipPermissions, managed.permissionMode) &&
            autoAcceptBypassConsent(managed.session)
        ) {
            awaitOverlayGone(managed.session, ::isBypassConsentOverlay)
            overlay = screenOverlay()
        } else if (overlay != null && managed.menuFromSlash) {
            writeRaw(managed.session, TuiKey.ESC.seq)
            delay(180)
            overlay = screenOverlay()
        }
        managed.menuFromSlash = false
        val waitStart = System.currentTimeMillis()
        while (overlay != null && managed.session.isRunning && !cancelled() &&
            System.currentTimeMillis() - waitStart < DIALOG_WAIT_MS
        ) {
            val shown = overlay
            withContext(Dispatchers.Main) {
                overlayMap[sessionId] = shown
                statusMap[sessionId] = "사용자 선택 대기"
            }
            delay(500)
            overlay = screenOverlay()
        }
        if (overlay == null) withContext(Dispatchers.Main) { overlayMap.remove(sessionId) }
        return overlay == null && !cancelled() && managed.session.isRunning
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
        if (isFolderTrustOverlay(overlay)) awaitTrustGone(managed.session)
        refreshOverlay(sessionId, managed)
    }

    fun cancelTurn(sessionId: String): Boolean {
        // PTY 가 아직 없어도(boot 중) 진행 중인 턴에는 취소를 남김
        val pending = cancels.cancel(sessionId)
        val managed = ptys[sessionId] ?: return pending
        if (!managed.session.isRunning) return pending
        // 진행 중인 턴이 없는 유휴 PTY 에는 Ctrl+C 를 보내지 않음 (오케 정지 시 일반 PTY 오입력 방지)
        if (!pending && !managed.busy) return false
        writeRaw(managed.session, TuiKey.CTRL_C.seq)
        return true
    }

    fun stopSession(sessionId: String) {
        stopFollowing(sessionId)
        ptys.remove(sessionId)?.let { runCatching { it.session.finishIfRunning() } }
        overlayMap.remove(sessionId)
        slashSuggestionsMap.remove(sessionId)
        statusMap.remove(sessionId)
        progressMap.remove(sessionId)
        questionMap.remove(sessionId)
    }

    /** 기록 파일 폴링으로 백그라운드 태스크 완료를 감지했을 때 PTY 슬립 보호 플래그를 즉시 동기화 */
    internal fun updateBackgroundTaskState(cliSessionId: String, active: Boolean) {
        if (cliSessionId.isBlank()) return
        ptys.values.forEach { if (it.cliSessionId == cliSessionId) it.hasActiveBackgroundTasks = active }
    }

    /**
     * 비활성 유휴 CLI PTY 를 슬립시켜 RAM 을 반환한다.
     * `forgetSession` 과 달리 저장된 대화 ID(`--resume`/`--conversation`)는 유지하므로
     * 사용자가 다시 탭을 열거나 전송하면 맥락을 이어서 자동 기상한다.
     * Main 스레드(`onTrimMemory` 등)에서도 ANR 없이 안전하도록 메모리 내 상태만 확인한다.
     */
    fun sleepIdleSessions(
        activeSessionId: String? = null,
        force: Boolean = false,
        protectedSessionIds: Set<String> = emptySet()
    ): Int {
        val now = System.currentTimeMillis()
        var slept = 0
        ptys.entries.toList().forEach { (sid, managed) ->
            val sleep = shouldSleepPty(
                isActiveSession = sid == activeSessionId,
                busy = managed.busy || managed.mutex.isLocked,
                hasOverlay = overlayMap.containsKey(sid),
                hasQuestion = questionMap.containsKey(sid),
                idleMs = now - managed.lastUpdateMs,
                force = force,
                hasBackgroundWork = managed.hasActiveBackgroundTasks || sid in follows || sid in protectedSessionIds
            )
            if (sleep) {
                stopSession(sid)
                slept++
            }
        }
        if (slept > 0) {
            android.util.Log.i("CliPtyBridge", "sleepIdleSessions slept=$slept force=$force active=${activeSessionId?.take(8)}")
        }
        return slept
    }

    /** 세션 삭제·대화 비우기: PTY 를 닫고 이어갈 대화도 잊음 */
    fun forgetSession(sessionId: String) {
        stopSession(sessionId)
        bootLocks.remove(sessionId)
        prefs()?.edit()?.remove(sessionId)?.remove("agy:$sessionId")?.remove("turn:$sessionId")?.apply()
    }

    /** 세션 삭제: 그 세션의 오케 워커·메인이 쓰던 PTY 와 연결 기록을 잊음. 오케 취소가 끝난 뒤에 부름 */
    fun forgetOrchSessions(folderId: String) {
        val names = orchSessionNames(prefs()?.all?.keys.orEmpty() + ptys.keys + bootLocks.keys, folderId)
        for (name in names) {
            forgottenOrch.add(name)
            // 승인된 단계는 도중에 끊지 않음. 한 번 쓰는 호출이라 끝나면 스스로 닫힘
            if (isOneOff(name) && ptys[name]?.busy == true) continue
            forgetSession(name)
        }
    }

    private suspend fun refreshOverlay(sessionId: String, managed: ManagedPty) {
        var next = CliTuiParser.detectInteractiveOverlay(CliTuiParser.visibleScreenLines(managed.session.emulator))
        if (next != null && CliTuiParser.isOverlayLoading(next)) {
            for (i in 0 until 5) {
                delay(400L)
                val updated = CliTuiParser.detectInteractiveOverlay(CliTuiParser.visibleScreenLines(managed.session.emulator))
                next = updated
                if (updated == null || !CliTuiParser.isOverlayLoading(updated)) break
            }
        }
        val finalNext = next
        withContext(Dispatchers.Main) {
            if (finalNext != null) {
                overlayMap[sessionId] = finalNext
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
        permissionMode: String,
        conversationId: String = ""
    ): List<String> {
        val args = mutableListOf(binPath)
        val normEff = effort.trim().lowercase().let { if (it == "extra") "xhigh" else it }
        when (kind) {
            "claude" -> {
                if (model.isNotBlank()) args.addAll(listOf("--model", model.trim()))
                if (normEff in setOf("low", "medium", "high", "xhigh", "max")) {
                    args.addAll(listOf("--effort", normEff))
                }
                if (skipPermissions) {
                    args.add("--dangerously-skip-permissions")
                } else if (permissionMode in setOf("plan", "acceptEdits", "auto", "default", "bypassPermissions", "dontAsk")) {
                    args.addAll(listOf("--permission-mode", permissionMode))
                }
            }
            "agy" -> {
                return AgyStreamParser.buildInteractiveArgs(
                    binPath = binPath,
                    model = model,
                    effort = effort,
                    conversationId = conversationId,
                    skipPermissions = skipPermissions,
                    permissionMode = permissionMode
                )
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

    private suspend fun typePrompt(session: TerminalSession, text: String) {
        if (text.contains("\n")) {
            // 멀티라인은 bracketed paste로 전송해 중간 줄바꿈에서 조기 제출되지 않게 함
            writeRaw(session, "\u001b[200~$text\u001b[201~")
            delay(80)
        } else {
            writeRaw(session, text)
            delay(if (text.startsWith("/")) 150 else 60)
        }
        writeRaw(session, "\r")
    }

    /** 폴더 신뢰 창이 승인을 기다리는 중 (그동안 입력창을 막음) */
    fun isTrustPending(sessionId: String): Boolean = overlayMap[sessionId]?.let(::isFolderTrustOverlay) == true

    /** 오케 워커·메인·내부 호출은 누를 화면이 없으므로 설정과 상관없이 승인 */
    private fun autoTrusts(sessionId: String, noShip: Boolean): Boolean =
        noShip || isOneOff(sessionId) || isOrchMain(sessionId) ||
            (appContext?.let { com.mbta.app.data.AppPrefs.isAutoTrustFolderEnabled(it) } ?: true)

    private suspend fun awaitTrustGone(session: TerminalSession) =
        awaitOverlayGone(session, ::isFolderTrustOverlay)

    private suspend fun awaitOverlayGone(
        session: TerminalSession,
        matcher: (CliTuiParser.TuiInteractiveOverlay) -> Boolean
    ) {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < 4_000L && session.isRunning) {
            delay(180)
            val overlay = CliTuiParser.detectInteractiveOverlay(CliTuiParser.visibleScreenLines(session.emulator))
            if (overlay == null || !matcher(overlay)) return
        }
    }

    /** 오케 워커·메인·내부 호출처럼 UI 선택 카드가 없는 백그라운드 PTY 에서만 권한 건너뛰기 동의 창을 자동 수락 */
    private fun autoAcceptsBypass(
        sessionId: String,
        noShip: Boolean,
        skipPermissions: Boolean,
        permissionMode: String
    ): Boolean = (noShip || isOneOff(sessionId) || isOrchMain(sessionId)) && (skipPermissions || permissionMode == "bypassPermissions")

    private fun isBypassConsentOverlay(overlay: CliTuiParser.TuiInteractiveOverlay): Boolean =
        overlay.title == "권한 건너뛰기 동의" &&
            overlay.options.any { it.label.equals("Yes, I accept", ignoreCase = true) }

    private suspend fun autoAcceptBypassConsent(session: TerminalSession): Boolean =
        pickMenuOption(session, ::isBypassConsentOverlay) { it.label.equals("Yes, I accept", ignoreCase = true) }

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

    private suspend fun autoAcceptFolderTrust(session: TerminalSession): Boolean =
        pickMenuOption(session, ::isFolderTrustOverlay) { opt ->
            val l = opt.label.lowercase()
            (l.contains("yes") || l.contains("trust")) && !l.contains("no,") && !l.contains("exit")
        }

    /**
     * 선택 창에서 [isTarget] 항목을 골라 Enter 를 누름. 창이 막 떴을 때 보낸 방향키는 CLI 가 버리므로,
     * 한 칸씩 옮기고 화면에서 그 항목이 선택된 것을 본 뒤에만 Enter 를 누름 (기본 선택이 "No, exit" 임).
     * 고르지 못하면 Enter 없이 false. 그 사이 창이 사라졌으면 true
     */
    private suspend fun pickMenuOption(
        session: TerminalSession,
        matches: (CliTuiParser.TuiInteractiveOverlay) -> Boolean,
        isTarget: (CliTuiParser.TuiMenuOption) -> Boolean
    ): Boolean {
        fun current() = CliTuiParser.detectInteractiveOverlay(CliTuiParser.visibleScreenLines(session.emulator))?.takeIf(matches)
        val start = System.currentTimeMillis()
        var settled = false
        while (System.currentTimeMillis() - start < 5_000L && session.isRunning) {
            var overlay = current()
            if (overlay == null) {
                // 다시 그리는 순간일 수 있어 한 번 더 봄
                delay(150)
                overlay = current() ?: return true
            }
            val options = overlay.options
            if (options.none(isTarget)) return false
            val steps = CliTuiParser.stepsToOption(options, isTarget)
            if (steps == 0) {
                // 늦게 처리된 방향키로 선택이 다시 바뀌지 않았는지 한 번 더 봄
                if (settled) {
                    writeRaw(session, TuiKey.ENTER.seq)
                    return true
                }
                settled = true
                delay(150)
                continue
            }
            settled = false
            if (steps != null) writeRaw(session, if (steps > 0) TuiKey.DOWN.seq else TuiKey.UP.seq)
            val sentAt = System.currentTimeMillis()
            while (System.currentTimeMillis() - sentAt < 500L) {
                delay(50)
                if (current()?.let { CliTuiParser.stepsToOption(it.options, isTarget) } != steps) break
            }
        }
        return false
    }
}

/**
 * 세션별 CLI 턴 취소 표. 취소는 그때까지 시작한 턴에만 걸리고, 그 뒤에 시작한 턴에는 걸리지 않음.
 * 턴마다 [begin] 으로 번호를 받고 끝나면 [end] 를 부름
 */
internal class TurnCancels {
    private var seq = 0L
    private val active = HashMap<String, Int>()
    private val cancelledUpTo = HashMap<String, Long>()

    @Synchronized
    fun begin(sessionId: String): Long {
        active[sessionId] = (active[sessionId] ?: 0) + 1
        return ++seq
    }

    @Synchronized
    fun end(sessionId: String) {
        val left = (active[sessionId] ?: return) - 1
        if (left > 0) active[sessionId] = left else {
            active.remove(sessionId)
            cancelledUpTo.remove(sessionId)
        }
    }

    /** 취소할 턴이 있었으면 true */
    @Synchronized
    fun cancel(sessionId: String): Boolean {
        if (sessionId !in active) return false
        cancelledUpTo[sessionId] = seq
        return true
    }

    @Synchronized
    fun hasOtherActive(sessionId: String): Boolean = (active[sessionId] ?: 0) > 1

    @Synchronized
    fun isCancelled(sessionId: String, ticket: Long): Boolean = ticket <= (cancelledUpTo[sessionId] ?: 0L)
}
