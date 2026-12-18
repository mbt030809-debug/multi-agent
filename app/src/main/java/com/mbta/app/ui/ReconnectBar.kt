package com.mbta.app.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.mbta.app.network.GitBridgeClient
import com.mbta.app.util.TermuxRemote
import com.mbta.app.model.WebQueries
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

private const val CHECK_INTERVAL_MS = 20_000L
private const val BUSY_CHECK_INTERVAL_MS = 2_500L
/** Termux 의 Antigravity 연결은 Termux 에 물어 확인하므로 덜 자주 */
private const val AGY_CHECK_INTERVAL_MS = 45_000L
/** Termux 가 켜졌다고 한 뒤에도 이 시간 안에 연결 표시가 안 바뀌면 버튼을 다시 누를 수 있게 함 */
private const val CONNECT_WAIT_MS = 60_000L

/** 끊김이 감지됐을 때 자동 재실행/켜기를 시작할 조건 */
internal fun shouldAutoReconnect(
    offline: Boolean,
    autoTried: Boolean,
    busy: Boolean,
    cancelled: Boolean,
    hasPermission: Boolean
): Boolean = offline && !autoTried && !busy && !cancelled && hasPermission

/**
 * 리모트 세션이 Termux 와 끊기면 자동으로 재실행을 시작함 (Claude Code 와 Antigravity).
 * 자동 실행 중에는 X 버튼으로 취소할 수 있고, 취소·실패 뒤에는 재시도 버튼으로 수동 재시도.
 * 다른 세션 탭에 갔다 돌아오면 상태가 초기화되어 다시 자동 실행됨.
 */
@Composable
internal fun ReconnectBar(
    webQueries: WebQueries,
    key: String,
    conversationUrl: String,
    onUrlChanged: (String) -> Unit = {}
) {
    val remoteKey = TermuxRemote.remoteKeyOf(conversationUrl) ?: return
    val agy = remoteKey.startsWith("https://antigravity.google.com/")
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var offline by remember(key, remoteKey) { mutableStateOf(false) }
    var busy by remember(key, remoteKey) { mutableStateOf(false) }
    var autoTried by remember(key, remoteKey) { mutableStateOf(false) }
    var cancelled by remember(key, remoteKey) { mutableStateOf(false) }
    var status by remember(key, remoteKey) { mutableStateOf<String?>(null) }
    var activeJob by remember(key, remoteKey) { mutableStateOf<Job?>(null) }

    fun start() {
        activeJob?.cancel()
        busy = true
        cancelled = false
        status = null
        val job = scope.launch {
            try {
                // Antigravity 는 다시 켜는 권한 모드를 알 수 없어 새 세션을 만들 때 고른 설정을 씀
                val result = TermuxRemote.resumeSession(context, remoteKey, PhoneRemote.load(context).mode)
                val failure = result.exceptionOrNull()
                // Antigravity 는 다시 켜면 원격 주소가 새로 만들어지므로 세션의 주소를 바꿈 (Claude Code 는 같은 주소)
                if (agy) result.getOrNull()?.takeIf { it != conversationUrl }?.let(onUrlChanged)
                if (failure == null) delay(if (agy) 0L else CONNECT_WAIT_MS)
                status = failure?.message
                if (failure == null && agy) {
                    offline = false
                    autoTried = false
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                busy = false
            }
        }
        activeJob = job
    }

    fun cancelStart() {
        activeJob?.cancel()
        activeJob = null
        busy = false
        cancelled = true
        status = null
    }

    LaunchedEffect(key, remoteKey, lifecycle, busy) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val answer: Boolean? = if (agy) {
                    // 권한이 없으면 Termux 를 부르지 않음 (버튼을 누를 때 안내)
                    if (TermuxRemote.hasPermission(context)) TermuxRemote.isAgyAlive(context, remoteKey)?.not() else null
                } else {
                    suspendCancellableCoroutine<Boolean?> { cont ->
                        webQueries.fetchCodeSessionOffline(key, remoteKey) { if (cont.isActive) cont.resume(it) }
                    }
                }
                // 읽지 못한 때는 보이던 상태를 유지
                if (answer != null) offline = answer
                if (answer == false) {
                    status = null
                    busy = false
                    autoTried = false
                    cancelled = false
                }
                delay(if (busy) BUSY_CHECK_INTERVAL_MS else if (agy) AGY_CHECK_INTERVAL_MS else CHECK_INTERVAL_MS)
            }
        }
    }

    LaunchedEffect(key, remoteKey, offline, autoTried, busy, cancelled) {
        if (shouldAutoReconnect(offline, autoTried, busy, cancelled, TermuxRemote.hasPermission(context))) {
            autoTried = true
            start()
        }
    }

    val askPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted -> if (granted) { autoTried = true; start() } else status = TermuxRemote.PERMISSION_DENIED }

    if (!offline) return
    NoticeBar(
        text = when {
            busy -> "Termux 자동 재연결 중…"
            cancelled -> "자동 재연결 취소됨"
            else -> "Termux 연결 끊김"
        },
        alert = !busy,
        working = busy,
        detail = { status?.let { PhoneRemoteStatus(it) } }
    ) {
        if (busy) {
            IconButton(onClick = ::cancelStart, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.Close, contentDescription = "취소", modifier = Modifier.size(16.dp))
            }
        } else {
            NoticeAction(if (cancelled || status != null) "재시도" else "재실행") {
                autoTried = true
                if (TermuxRemote.hasPermission(context)) start() else askPermission.launch(TermuxRemote.PERMISSION)
            }
        }
    }
}

/**
 * 로컬 브릿지(Termux CLI·Claude Code·Antigravity 로컬 연결이 씀)가 꺼져 있으면 자동으로 켬.
 * 실행 중에는 X 버튼으로 취소, 취소·실패 뒤에는 재시도 버튼. 다른 세션 탭에 갔다 돌아오면 다시 자동 실행.
 */
@Composable
internal fun BridgeBar(sessionKey: String = "") {
    if (com.mbta.app.terminal.DirectCliClient.isReady()) return
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var down by remember(sessionKey) { mutableStateOf(false) }
    var bridgeVersion by remember(sessionKey) { mutableStateOf<Int?>(null) }
    var busy by remember(sessionKey) { mutableStateOf(false) }
    var autoTried by remember(sessionKey) { mutableStateOf(false) }
    var cancelled by remember(sessionKey) { mutableStateOf(false) }
    var status by remember(sessionKey) { mutableStateOf<String?>(null) }
    var activeJob by remember(sessionKey) { mutableStateOf<Job?>(null) }

    fun start() {
        activeJob?.cancel()
        busy = true
        cancelled = false
        status = null
        val job = scope.launch {
            try {
                val failure = TermuxRemote.ensureBridge(context).exceptionOrNull()
                if (failure != null) {
                    status = failure.message
                } else {
                    val v = GitBridgeClient.fetchBridgeVersion()
                    bridgeVersion = v
                    if ((v ?: -1) >= GitBridgeClient.MIN_BRIDGE_VERSION) {
                        down = false
                        autoTried = false
                        status = null
                    } else {
                        down = true
                        status = "브릿지 스크립트가 구버전입니다 (현재 v${v ?: 0}, 필요 v${GitBridgeClient.MIN_BRIDGE_VERSION})"
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                busy = false
            }
        }
        activeJob = job
    }

    fun cancelStart() {
        activeJob?.cancel()
        activeJob = null
        busy = false
        cancelled = true
        status = null
    }

    LaunchedEffect(sessionKey, lifecycle, busy) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val v = GitBridgeClient.fetchBridgeVersion()
                bridgeVersion = v
                down = (v ?: -1) < GitBridgeClient.MIN_BRIDGE_VERSION
                if (!down) {
                    status = null
                    autoTried = false
                    cancelled = false
                }
                delay(if (busy) BUSY_CHECK_INTERVAL_MS else CHECK_INTERVAL_MS)
            }
        }
    }

    LaunchedEffect(sessionKey, down, autoTried, busy, cancelled) {
        if (shouldAutoReconnect(down, autoTried, busy, cancelled, TermuxRemote.hasPermission(context))) {
            autoTried = true
            start()
        }
    }

    val askPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted -> if (granted) { autoTried = true; start() } else status = TermuxRemote.PERMISSION_DENIED }

    if (!down) return
    val outdated = bridgeVersion != null
    NoticeBar(
        text = when {
            busy -> if (outdated) "브릿지 업데이트 재시작 중…" else "브릿지 자동 시작 중…"
            cancelled -> "브릿지 시작 취소됨"
            outdated -> "브릿지 구버전 (v$bridgeVersion → v${GitBridgeClient.MIN_BRIDGE_VERSION})"
            else -> "브릿지 꺼짐"
        },
        alert = !busy,
        working = busy,
        detail = { status?.let { PhoneRemoteStatus(it) } }
    ) {
        if (busy) {
            IconButton(onClick = ::cancelStart, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.Close, contentDescription = "취소", modifier = Modifier.size(16.dp))
            }
        } else {
            NoticeAction(if (cancelled || status != null) "재시도" else "켜기") {
                autoTried = true
                if (TermuxRemote.hasPermission(context)) start() else askPermission.launch(TermuxRemote.PERMISSION)
            }
        }
    }
}
