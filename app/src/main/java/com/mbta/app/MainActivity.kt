package com.mbta.app

import android.Manifest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.ValueCallback
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mbta.app.data.WorkspaceStore
import com.mbta.app.service.AgentKeepAliveService
import com.mbta.app.model.AgentTokenUsage
import com.mbta.app.model.AppThemeMode
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.TokenSource
import com.mbta.app.model.defaultContextLimitForKind
import com.mbta.app.ui.MainScreen
import com.mbta.app.ui.theme.MbtATheme
import com.mbta.app.util.NotificationHelper
import com.mbta.app.webview.HeadlessWebBridge

class MainActivity : ComponentActivity() {

    private lateinit var store: WorkspaceStore
    private lateinit var headlessWebBridge: HeadlessWebBridge
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private val tokenUsageMap = mutableStateMapOf<String, AgentTokenUsage>()
    private var themeMode by mutableStateOf(AppThemeMode.DARK)
    private var isAppInForeground = true
    private var pendingNotifSessionId by mutableStateOf<String?>(null)
    private var pendingNotifReply by mutableStateOf<com.mbta.app.ui.NotificationReply?>(null)
    /** 오류 화면만 띄우고 앱 본체를 시작하지 않았는지. 이때 받은 알림 인텐트는 처리하지 않고 '다시 시작' 뒤에 처리함 */
    private var showingCrashScreen = false

    private fun handleNotificationIntent(intent: android.content.Intent?) {
        if (intent == null) return
        val notifId = intent.getIntExtra(NotificationHelper.EXTRA_NOTIF_ID, -1)
        if (notifId > 0) NotificationHelper.cancel(this, notifId)
        val sid = intent.getStringExtra(NotificationHelper.EXTRA_SESSION_ID)
        val quickReply = intent.getStringExtra(NotificationHelper.EXTRA_QUICK_REPLY)
        // 버튼은 알림당 한 번만 (연속 탭·인텐트 재전달에도 같은 글이 두 번 가지 않게)
        val action = if (sid.isNullOrBlank() || quickReply.isNullOrBlank()) null else {
            NotificationHelper.consumeAction(this, notifId, sid)?.let { com.mbta.app.ui.NotificationReply(sid, quickReply, it) }
        }
        // 화면이 이미 있으면 앞으로 오기를 기다리지 않고 바로 처리 (앞으로 못 오는 상태에서도 답이 전송되도록)
        val live = com.mbta.app.ui.NotificationActionBridge.handler
        if (!sid.isNullOrBlank() && live != null) {
            intent.removeExtra(NotificationHelper.EXTRA_SESSION_ID)
            intent.removeExtra(NotificationHelper.EXTRA_QUICK_REPLY)
            intent.removeExtra(NotificationHelper.EXTRA_NOTIF_ID)
            live(sid, action)
            return
        }
        if (!sid.isNullOrBlank()) {
            pendingNotifSessionId = sid
            if (action != null) pendingNotifReply = action
            intent.removeExtra(NotificationHelper.EXTRA_SESSION_ID)
            intent.removeExtra(NotificationHelper.EXTRA_QUICK_REPLY)
            intent.removeExtra(NotificationHelper.EXTRA_NOTIF_ID)
        }
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uris = if (result.resultCode == RESULT_OK) {
            val data = result.data
            when {
                data?.clipData != null -> {
                    Array(data.clipData!!.itemCount) { idx ->
                        data.clipData!!.getItemAt(idx).uri
                    }
                }
                data?.data != null -> arrayOf(data.data!!)
                else -> null
            }
        } else {
            null
        }
        filePathCallback?.onReceiveValue(uris)
        filePathCallback = null
    }

    /** 지난번에 앱이 죽었으면 앱을 시작하지 않고 원인을 보여줌 (같은 원인으로 계속 죽어 열리지 않는 것을 막고 원인을 알 수 있게) */
    private fun showCrashScreen(report: String) {
        val saved = com.mbta.app.util.CrashReport.saveToDownloads(this, report)
        val density = resources.displayMetrics.density
        fun dp(n: Int) = (n * density).toInt()
        val root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(16), dp(48), dp(16), dp(16))
            setBackgroundColor(0xFF11121C.toInt())
        }
        root.addView(android.widget.TextView(this).apply {
            text = "앱이 지난번에 오류로 멈췄습니다"
            textSize = 18f
            setTextColor(0xFFFFFFFF.toInt())
        })
        root.addView(android.widget.TextView(this).apply {
            text = if (saved) "원인을 다운로드 폴더에 mbta-crash.txt 로 저장했습니다. 개발자에게 이 화면이나 파일을 보여 주세요."
            else "아래 내용을 개발자에게 보여 주세요."
            textSize = 13f
            setTextColor(0xFFB8BCD0.toInt())
            setPadding(0, dp(6), 0, dp(10))
        })
        val body = android.widget.TextView(this).apply {
            text = report
            textSize = 10f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(0xFFE8E9F0.toInt())
            setTextIsSelectable(true)
        }
        root.addView(android.widget.ScrollView(this).apply { addView(body) },
            android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(android.widget.Button(this).apply {
            text = "그래도 다시 시작 (저장된 대화는 지워지지 않음)"
            setOnClickListener {
                com.mbta.app.util.CrashReport.clear(this@MainActivity)
                recreate()
            }
        })
        setContentView(root)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.mbta.app.util.CrashReport.install(this)
        com.mbta.app.util.CrashReport.read(this)?.let {
            showingCrashScreen = true
            showCrashScreen(it)
            return
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        com.mbta.app.terminal.DirectCliClient.init(this)
        com.mbta.app.service.TaskScheduler.syncAlarms(this)
        store = WorkspaceStore(this)
        com.mbta.app.debug.DebugHook.install(this)
        // 다시 만들어진 화면(프로세스가 정리된 뒤 최근 앱·아이콘으로 복귀 등)은 처음 띄운 인텐트를 그대로 받음.
        // 그 인텐트가 예전 알림이면 이미 처리한 세션 열기·버튼 답을 또 하게 되므로, 새로 띄운 경우에만 처리
        // 오류 화면의 '다시 시작'(recreate)도 저장 상태를 받지만, 그 화면은 알림 인텐트를 처리하지 않았으므로 여기서 한 번 처리
        val fromCrashScreen = savedInstanceState?.getBoolean(KEY_NOTIF_INTENT_UNHANDLED) == true
        val relaunched = (savedInstanceState != null && !fromCrashScreen) ||
            ((intent?.flags ?: 0) and android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        if (!relaunched) handleNotificationIntent(intent)
        themeMode = store.loadThemeMode()
        tokenUsageMap.putAll(store.loadTokenUsage())
        headlessWebBridge = HeadlessWebBridge(
            context = this,
            onFileChooserRequested = { intent, callback ->
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                fileChooserLauncher.launch(intent)
            }
        )

        com.mbta.app.network.AiApiClient.webModelSource = { conn, key, early -> headlessWebBridge.listWebModels(key, conn.endpointUrl, onEarly = early) }
        com.mbta.app.network.AiApiClient.webAnswering = { key -> headlessWebBridge.isAnswering(key) }
        com.mbta.app.network.AiApiClient.webEffortSource = { conn, key, early -> headlessWebBridge.listWebModels(key, conn.endpointUrl, efforts = true, onEarly = early) }

        setContent {
            MbtATheme(themeMode = themeMode) {
                MainScreen(
                    store = store,
                    headlessWebBridge = headlessWebBridge,
                    themeMode = themeMode,
                    tokenUsageMap = tokenUsageMap,
                    onThemeModeChanged = { newMode ->
                        themeMode = newMode
                        store.saveThemeMode(newMode)
                    },
                    onRecordTokens = { connectionId, kind, inTok, outTok ->
                        val current = tokenUsageMap[connectionId] ?: AgentTokenUsage(
                            panelId = connectionId,
                            contextLimit = defaultContextLimitForKind(kind),
                            source = if (kind == ConnectionKind.TERMUX_CLI || kind == ConnectionKind.REMOTE_CONTROL) {
                                TokenSource.CLI_BRIDGE
                            } else {
                                TokenSource.API_EXACT
                            }
                        )
                        val updated = current.copy(
                            inputTokens = current.inputTokens + inTok,
                            outputTokens = current.outputTokens + outTok,
                            updatedAt = System.currentTimeMillis()
                        )
                        tokenUsageMap[connectionId] = updated
                        store.saveTokenUsage(tokenUsageMap.toMap())
                    },
                    onResetAgentTokens = { connectionId ->
                        tokenUsageMap.remove(connectionId)
                        store.saveTokenUsage(tokenUsageMap.toMap())
                    },
                    onResetAllTokens = {
                        tokenUsageMap.clear()
                        store.saveTokenUsage(emptyMap())
                    },
                    onNotifyEvent = { sessionId, title, body, isUrgent, actions, messageId ->
                        if (!isAppInForeground) {
                            NotificationHelper.notifyEvent(this, sessionId, title, body, isUrgent, actions, messageId)
                        }
                    },
                    pendingNotifSessionId = pendingNotifSessionId,
                    pendingNotifReply = pendingNotifReply,
                    onConsumeNotifAction = {
                        pendingNotifSessionId = null
                        pendingNotifReply = null
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // 오류 화면에서는 앱 본체가 없어 처리할 곳이 없음: 인텐트를 그대로 두고 '다시 시작' 뒤 onCreate 가 처리
        if (showingCrashScreen) return
        handleNotificationIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (showingCrashScreen) outState.putBoolean(KEY_NOTIF_INTENT_UNHANDLED, true)
    }

    override fun onResume() {
        super.onResume()
        AgentKeepAliveService.stopWatching(this)
        isAppInForeground = true
        // 다른 메신저처럼 앱을 켜면 쌓인 알림을 모두 지움 (실행 중 서비스 알림은 시스템이 지우지 않음)
        runCatching { androidx.core.app.NotificationManagerCompat.from(this).cancelAll() }
        // 오류 화면만 띄운 경우에는 앱 본체(웹 브리지)가 만들어지지 않았음
        if (::headlessWebBridge.isInitialized) {
            headlessWebBridge.resumeAll()
            headlessWebBridge.setAppForeground(true)
        }
    }

    override fun onPause() {
        isAppInForeground = false
        if (::headlessWebBridge.isInitialized) {
            headlessWebBridge.setAppForeground(false)
            headlessWebBridge.pauseIdle()
        }
        super.onPause()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val lowMem = level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW &&
            level != android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        if (lowMem) {
            com.mbta.app.terminal.CliPtyBridge.sleepIdleSessions(
                activeSessionId = currentActiveSessionId,
                force = true,
                protectedSessionIds = backgroundProtectedSessionIds
            )
            if (::headlessWebBridge.isInitialized) {
                headlessWebBridge.sleepIdleOnMemoryPressure()
            }
        } else if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            com.mbta.app.terminal.CliPtyBridge.sleepIdleSessions(
                activeSessionId = null,
                force = false,
                protectedSessionIds = backgroundProtectedSessionIds
            )
        }
    }

    override fun onDestroy() {
        // 화면이 끝나면 켜고 끄는 판단도 함께 끝남. 시스템이 화면만 없앤 경우(isFinishing 아님)에도 여기서 정리하지 않으면 켜진 채로 남음.
        // 답을 만드는 중인 CLI 가 있으면 서비스를 끄지 않고 끝날 때까지 지켜보게 함 (앱을 다시 열면 stopWatching 이 넘겨받음)
        val running = com.mbta.app.terminal.CliPtyBridge.unfinishedSessions()
        if (running.isEmpty()) AgentKeepAliveService.stop(this) else AgentKeepAliveService.watch(this, running)
        if (::headlessWebBridge.isInitialized) headlessWebBridge.destroyAll()
        super.onDestroy()
    }

    companion object {
        /** 메모리 압박(onTrimMemory) 시 현재 보고 있는 탭은 슬립에서 제외하기 위한 활성 세션 ID */
        @Volatile
        var currentActiveSessionId: String? = null
        /** 백그라운드 작업·오케 실행 중이라 유휴/메모리 슬립에서 보호할 세션 ID 목록 */
        @Volatile
        var backgroundProtectedSessionIds: Set<String> = emptySet()
        /** 오류 화면이 처리하지 않은 알림 인텐트가 남아 있음 ('다시 시작' 뒤 한 번 처리) */
        private const val KEY_NOTIF_INTENT_UNHANDLED = "mbta_notif_intent_unhandled"
    }
}
