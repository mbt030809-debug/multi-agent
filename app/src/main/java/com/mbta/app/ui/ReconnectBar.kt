package com.mbta.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.mbta.app.network.GitBridgeClient
import com.mbta.app.util.TermuxRemote
import com.mbta.app.webview.HeadlessWebBridge
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

private const val CHECK_INTERVAL_MS = 10_000L
private const val BUSY_CHECK_INTERVAL_MS = 2_000L
/** Termux 의 Antigravity 연결은 Termux 에 물어 확인하므로 덜 자주 */
private const val AGY_CHECK_INTERVAL_MS = 20_000L
/** Termux 가 켜졌다고 한 뒤에도 이 시간 안에 연결 표시가 안 바뀌면 버튼을 다시 누를 수 있게 함 */
private const val CONNECT_WAIT_MS = 60_000L

/**
 * 리모트 세션이 Termux 와 끊기면 '재실행' 버튼을 보여줌 (Claude Code 와 Antigravity).
 * 누르면 Termux 에서 그 세션을 같은 작업 폴더·대화로 다시 연결. 화면에 보이는 동안만 확인함.
 * 끊김은 Claude Code 는 웹의 세션 상태, Antigravity 는 Termux 의 실행 목록으로 알아냄
 */
@Composable
internal fun ReconnectBar(
    bridge: HeadlessWebBridge,
    key: String,
    conversationUrl: String,
    onUrlChanged: (String) -> Unit = {}
) {
    val remoteKey = TermuxRemote.remoteKeyOf(conversationUrl) ?: return
    val agy = remoteKey.startsWith("https://antigravity.google.com/")
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var offline by remember(remoteKey) { mutableStateOf(false) }
    var busy by remember(remoteKey) { mutableStateOf(false) }
    var status by remember(remoteKey) { mutableStateOf<String?>(null) }

    LaunchedEffect(key, remoteKey, lifecycle, busy) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val answer: Boolean? = if (agy) {
                    // 권한이 없으면 Termux 를 부르지 않음 (버튼을 누를 때 안내)
                    if (TermuxRemote.hasPermission(context)) TermuxRemote.isAgyAlive(context, remoteKey)?.not() else null
                } else {
                    suspendCancellableCoroutine<Boolean?> { cont ->
                        bridge.fetchCodeSessionOffline(key, remoteKey) { if (cont.isActive) cont.resume(it) }
                    }
                }
                // 읽지 못한 때는 보이던 상태를 유지
                if (answer != null) offline = answer
                if (answer == false) {
                    status = null
                    busy = false
                }
                delay(if (busy) BUSY_CHECK_INTERVAL_MS else if (agy) AGY_CHECK_INTERVAL_MS else CHECK_INTERVAL_MS)
            }
        }
    }

    fun start() {
        busy = true
        status = null
        scope.launch {
            // Antigravity 는 다시 켜는 권한 모드를 알 수 없어 새 세션을 만들 때 고른 설정을 씀
            val result = TermuxRemote.resumeSession(context, remoteKey, PhoneRemote.load(context).mode)
            val failure = result.exceptionOrNull()
            // Antigravity 는 다시 켜면 원격 주소가 새로 만들어지므로 세션의 주소를 바꿈 (Claude Code 는 같은 주소)
            if (agy) result.getOrNull()?.takeIf { it != conversationUrl }?.let(onUrlChanged)
            if (failure == null) delay(if (agy) 0L else CONNECT_WAIT_MS)
            status = failure?.message
            if (failure == null && agy) offline = false
            busy = false
        }
    }

    val askPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted -> if (granted) start() else status = TermuxRemote.PERMISSION_DENIED }

    if (!offline) return
    NoticeBar(
        text = "Termux 연결 끊김",
        detail = { status?.let { PhoneRemoteStatus(it) } }
    ) {
        NoticeAction("재실행", loading = busy) {
            if (TermuxRemote.hasPermission(context)) start() else askPermission.launch(TermuxRemote.PERMISSION)
        }
    }
}

/** 로컬 브릿지(Termux CLI·Claude Code·Antigravity 로컬 연결이 씀)가 꺼져 있으면 켜는 줄 */
@Composable
internal fun BridgeBar() {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var down by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(lifecycle, busy) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                down = !GitBridgeClient.checkHealth()
                if (!down) status = null
                delay(if (busy) BUSY_CHECK_INTERVAL_MS else CHECK_INTERVAL_MS)
            }
        }
    }

    fun start() {
        busy = true
        status = null
        scope.launch {
            val failure = TermuxRemote.ensureBridge(context).exceptionOrNull()
            status = failure?.message
            if (failure == null) down = false
            busy = false
        }
    }

    val askPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted -> if (granted) start() else status = TermuxRemote.PERMISSION_DENIED }

    if (!down) return
    NoticeBar(
        text = "브릿지 꺼짐",
        detail = { status?.let { PhoneRemoteStatus(it) } }
    ) {
        NoticeAction("켜기", loading = busy) {
            if (TermuxRemote.hasPermission(context)) start() else askPermission.launch(TermuxRemote.PERMISSION)
        }
    }
}
