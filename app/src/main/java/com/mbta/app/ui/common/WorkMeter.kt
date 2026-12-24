package com.mbta.app.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.mbta.app.model.WorkStat
import com.mbta.app.model.label
import kotlinx.coroutines.delay

/**
 * 작업 중 표시 글("3분 12초 · 출력 8.4K"). 일하고 있지 않으면 null.
 * 앱이 앞에 있고 이 표시가 화면에 있는 동안만 1초마다 읽음 (배터리). 글만 다시 그리도록 작은 Composable 안에서 부를 것
 */
@Composable
internal fun rememberWorkLabel(read: () -> WorkStat?): String? {
    val latest by rememberUpdatedState(read)
    val owner = LocalLifecycleOwner.current
    val label by produceState(read()?.label(), owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val work = latest()
                value = work?.label()
                // 초가 바뀌는 때에 맞춰 읽어 건너뛰는 초가 없게 함
                delay(1_000L - (work?.elapsedMs ?: 0L) % 1_000L)
            }
        }
    }
    return label
}
