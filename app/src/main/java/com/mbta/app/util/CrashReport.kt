package com.mbta.app.util

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.util.Date

/**
 * 앱이 죽을 때 원인을 파일에 남기고, 다음에 열 때 오류 화면(CrashScreen)에서 보여줌.
 * 앱이 열리지 않는 문제를 폰의 로그 도구 없이도 알아내기 위한 것. Compose 를 쓰지 않아 앱 화면이 원인이어도 보임
 */
object CrashReport {
    private const val FILE = "last_crash.txt"
    /** 이 기록을 다운로드 폴더에 이미 저장했다는 표시 (열 때마다 같은 파일이 쌓이지 않게) */
    private const val SAVED_FLAG = "last_crash.saved"

    /** 앱이 어떤 화면을 그리기 전에 부름. 이미 붙어 있는 처리(시스템 기본)는 그 뒤에 그대로 실행함 */
    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                File(app.filesDir, FILE).writeText(buildString {
                    append("시각: ").append(Date()).append('\n')
                    append("버전: ").append(versionOf(app)).append('\n')
                    append("스레드: ").append(thread.name).append('\n')
                    append("기기: ").append(Build.MODEL).append(" · Android ").append(Build.VERSION.RELEASE).append('\n')
                    append('\n').append(android.util.Log.getStackTraceString(error))
                })
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** 기록의 `버전: 이름 (번호)` 줄에서 버전 번호. 읽을 수 없으면 null */
    internal fun versionCodeOf(report: String): Long? =
        Regex("^버전: .*\\((\\d+)\\)\\s*$", RegexOption.MULTILINE).find(report)?.groupValues?.get(1)?.toLongOrNull()

    /**
     * 지금 버전이 남긴 오류 기록. 없으면 null.
     * 이전 버전이 남긴 기록은 새 버전이 고쳤을 수 있어 보여주지 않고 지움 (설치해도 앱 데이터는 남아 같은 기록이 계속 뜨는 것을 막음)
     */
    fun read(context: Context): String? {
        val text = runCatching { File(context.filesDir, FILE).takeIf { it.isFile }?.readText()?.takeIf { it.isNotBlank() } }.getOrNull()
            ?: return null
        val current = currentVersionCode(context)
        if (current != null && versionCodeOf(text) != current) {
            clear(context)
            return null
        }
        return text
    }

    fun clear(context: Context) {
        runCatching { File(context.filesDir, FILE).delete() }
        runCatching { File(context.filesDir, SAVED_FLAG).delete() }
    }

    /** 다운로드 폴더에 mbta-crash.txt 로 저장 (Termux 에서 ~/storage/downloads 로 읽을 수 있음). 성공 여부 */
    fun saveToDownloads(context: Context, text: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val flag = File(context.filesDir, SAVED_FLAG)
        if (flag.exists()) return true
        return runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, "mbta-crash.txt")
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
            val ok = context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } != null
            if (ok) flag.writeText("1")
            ok
        }.getOrDefault(false)
    }

    private fun currentVersionCode(context: Context): Long? = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
    }.getOrNull()

    private fun versionOf(context: Context): String = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        "${info.versionName} (${if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()})"
    }.getOrDefault("?")
}
