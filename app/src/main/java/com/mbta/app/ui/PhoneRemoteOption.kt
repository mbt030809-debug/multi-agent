package com.mbta.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mbta.app.util.TermuxRemote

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
        if (status != null && value.enabled) PhoneRemoteStatus(status)
        else if (status != null) SelectionContainer { Text(status, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary) }
    }
}

/** Termux 실행의 진행·실패 문구와, 실패 원인에 맞는 설정 안내 */
@Composable
internal fun PhoneRemoteStatus(status: String) {
    SelectionContainer { Text(status, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary) }
    PhoneRemoteSetup(status)
}

/** 실패 원인에 따라 앱 권한 화면이나 Termux 설정으로 안내 */
@Composable
private fun PhoneRemoteSetup(status: String) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    if (status == TermuxRemote.PERMISSION_DENIED) {
        OutlinedButton(onClick = {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            )
        }) { Text("앱 설정 열기", fontSize = 12.sp) }
    } else if (TermuxRemote.needsSetup(status)) {
        OutlinedButton(onClick = {
            clipboard.setText(AnnotatedString(TermuxRemote.SETUP_COMMAND))
            if (!TermuxRemote.openTermux(context)) Toast.makeText(context, "Termux 를 찾지 못했습니다", Toast.LENGTH_SHORT).show()
        }) { Text("설정 명령 복사하고 Termux 열기", fontSize = 12.sp) }
        Text(
            "Termux 에서 길게 눌러 붙여넣고 Enter → 'MbtA 설정 완료' 가 보이면 돌아와 방금 누른 버튼을 다시 누르세요. " +
                "켜면 Termux 실행 권한을 허용한 앱이 Termux 에서 명령을 실행할 수 있습니다.",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
