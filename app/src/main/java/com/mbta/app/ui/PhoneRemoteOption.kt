package com.mbta.app.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 새 리모트 세션을 이 폰의 Termux 에서 실행하는 설정 */
internal data class PhoneRemote(val enabled: Boolean = false, val dir: String = "", val mode: String = "default") {
    fun save(context: Context) {
        prefs(context).edit().putBoolean("enabled", enabled).putString("dir", dir).putString("mode", mode).apply()
    }

    companion object {
        private fun prefs(context: Context) = context.getSharedPreferences("phone_remote", Context.MODE_PRIVATE)

        fun load(context: Context): PhoneRemote = prefs(context).let {
            PhoneRemote(it.getBoolean("enabled", false), it.getString("dir", "").orEmpty(), it.getString("mode", "default") ?: "default")
        }
    }
}

private val permissionModes = listOf("default" to "매번 확인", "acceptEdits" to "편집 자동", "bypassPermissions" to "전부 허용")

@Composable
internal fun PhoneRemoteOption(value: PhoneRemote, status: String?, onChange: (PhoneRemote) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text("이 폰에서 실행 (Termux 서버 자동 시작)", fontSize = 12.sp)
            Switch(checked = value.enabled, onCheckedChange = { onChange(value.copy(enabled = it)) })
        }
        if (value.enabled) {
            OutlinedTextField(
                value = value.dir,
                onValueChange = { onChange(value.copy(dir = it)) },
                label = { Text("Termux 작업 폴더 (없으면 만듦, 예: ~/MbtA)", fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                permissionModes.forEach { (mode, label) ->
                    FilterChip(selected = value.mode == mode, onClick = { onChange(value.copy(mode = mode)) }, label = { Text(label, fontSize = 10.sp) })
                }
            }
            if (value.mode == "bypassPermissions") {
                Text(
                    "명령 실행·파일 수정·삭제를 승인 없이 진행합니다. 작업 폴더 밖도 막지 않습니다.",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
        if (status != null) SelectionContainer { Text(status, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary) }
    }
}
