package com.mbta.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.mbta.app.util.TermuxRemote
import com.mbta.app.webview.HeadlessWebBridge
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

private const val CHECK_INTERVAL_MS = 10_000L
private const val BUSY_CHECK_INTERVAL_MS = 2_000L
/** Termux 가 켜졌다고 한 뒤에도 이 시간 안에 연결 표시가 안 바뀌면 버튼을 다시 누를 수 있게 함 */
private const val CONNECT_WAIT_MS = 60_000L

/**
 * 입력창 위의 다른 경고와 같은 자리·모양.
 * Claude Code 리모트 세션이 Termux 와 끊기면 '재실행' 버튼을 보여줌.
 * 누르면 Termux 에서 그 세션을 같은 작업 폴더·대화로 다시 연결. 화면에 보이는 동안만 확인함
 */
@Composable
internal fun ReconnectBar(bridge: HeadlessWebBridge, key: String, conversationUrl: String) {
    val sessionId = TermuxRemote.sessionIdOf(conversationUrl) ?: return
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var offline by remember(sessionId) { mutableStateOf(false) }
    var busy by remember(sessionId) { mutableStateOf(false) }
    var status by remember(sessionId) { mutableStateOf<String?>(null) }

    LaunchedEffect(key, sessionId, lifecycle, busy) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val answer = suspendCancellableCoroutine<Boolean?> { cont ->
                    bridge.fetchCodeSessionOffline(key, sessionId) { if (cont.isActive) cont.resume(it) }
                }
                // 읽지 못한 때는 보이던 상태를 유지
                if (answer != null) offline = answer
                if (answer == false) {
                    status = null
                    busy = false
                }
                delay(if (busy) BUSY_CHECK_INTERVAL_MS else CHECK_INTERVAL_MS)
            }
        }
    }

    fun start() {
        busy = true
        status = null
        scope.launch {
            val failure = TermuxRemote.resumeSession(context, sessionId).exceptionOrNull()
            if (failure == null) delay(CONNECT_WAIT_MS)
            status = failure?.message
            busy = false
        }
    }

    val askPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted -> if (granted) start() else status = TermuxRemote.PERMISSION_DENIED }

    if (!offline) return
    Surface(color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Termux 리모트 연결이 끊겼습니다",
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    enabled = !busy,
                    onClick = { if (TermuxRemote.hasPermission(context)) start() else askPermission.launch(TermuxRemote.PERMISSION) }
                ) {
                    if (busy) CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    else Text("재실행", fontSize = 11.sp)
                }
            }
            status?.let { PhoneRemoteStatus(it) }
        }
    }
}
