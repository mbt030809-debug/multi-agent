package com.mbta.app.terminal

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.system.Os
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * MbtA 내장 리눅스(Termux 공식 bootstrap) 환경 설치·경로·권한 관리.
 * applicationId = "com.termux", targetSdk = 28 로 네이티브 속도로 bash·pkg·git·node·claude 등을 실행한다.
 */
object TerminalBootstrap {

    private const val GITHUB_LATEST_RELEASE_API =
        "https://api.github.com/repos/termux/termux-packages/releases/latest"
    private const val FALLBACK_BOOTSTRAP_BASE =
        "https://github.com/termux/termux-packages/releases/download/bootstrap-2026.12.13-r1%2Bapt.android-7"

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun filesDir(context: Context): File = context.applicationContext.filesDir
    fun prefixDir(context: Context): File = File(filesDir(context), "usr")
    fun homeDir(context: Context): File = File(filesDir(context), "home")
    fun tmpDir(context: Context): File = File(prefixDir(context), "tmp")
    fun bashFile(context: Context): File = File(prefixDir(context), "bin/bash")

    /** 공식 bootstrap 이 설치되어 bash 를 실행할 수 있는지 */
    fun isInstalled(context: Context): Boolean {
        val bash = bashFile(context)
        return bash.isFile && bash.canExecute()
    }

    /** 내장 저장소(/sdcard) 전체 접근 권한 여부 */
    fun hasAllFilesAccess(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    /** 안드로이드 '모든 파일 접근 허용' 설정 화면 열기 */
    fun openAllFilesAccessSettings(context: Context) {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}")
            )
        } else {
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}")
            )
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }.onFailure {
            val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(fallback) }
        }
    }

    /** 기기 ABI 에 맞는 Termux bootstrap 아키텍처 이름 */
    fun determineTermuxArch(): String {
        for (abi in Build.SUPPORTED_ABIS) {
            when (abi) {
                "arm64-v8a" -> return "aarch64"
                "armeabi-v7a" -> return "arm"
                "x86_64" -> return "x86_64"
                "x86" -> return "i686"
            }
        }
        return "aarch64"
    }

    /** 내장 셸/프로세스 실행용 표준 환경변수 */
    fun buildEnvironmentMap(context: Context): Map<String, String> {
        val prefix = prefixDir(context).absolutePath
        val home = homeDir(context).absolutePath
        val tmp = tmpDir(context).absolutePath
        val env = linkedMapOf(
            "TERM" to "xterm-256color",
            "COLORTERM" to "truecolor",
            "HOME" to home,
            "PREFIX" to prefix,
            "TMPDIR" to tmp,
            "PATH" to "$prefix/bin:/system/bin:/system/xbin",
            "LANG" to "en_US.UTF-8",
            "SHELL" to "$prefix/bin/bash",
            "ANDROID_DATA" to (System.getenv("ANDROID_DATA") ?: "/data"),
            "ANDROID_ROOT" to (System.getenv("ANDROID_ROOT") ?: "/system"),
            "EXTERNAL_STORAGE" to "/sdcard",
            "TERMUX_VERSION" to "0.118.0-mbta",
            // gh 등이 실행할 때마다 dbus-daemon 을 띄워 남김. 쌓이면 안드로이드가 자식 프로세스 한도로 CLI 를 죽임
            "DBUS_SESSION_BUS_ADDRESS" to "disabled:"
        )
        val execLib = listOf(
            File(prefix, "lib/libtermux-exec-ld-preload.so"),
            File(prefix, "lib/libtermux-exec.so")
        ).firstOrNull { it.isFile }
        if (execLib != null) {
            env["LD_PRELOAD"] = execLib.absolutePath
        }
        return env
    }

    fun buildEnvironmentArray(context: Context): Array<String> =
        buildEnvironmentMap(context).entries.map { "${it.key}=${it.value}" }.toTypedArray()

    data class InstallProgress(
        val stage: String,
        val fraction: Float
    )

    /**
     * 공식 Termux bootstrap zip 을 내려받아 /data/data/com.termux/files/usr 에 설치한다.
     * SYMLINKS.txt 처리, 실행 권한(0700), HOME/TMPDIR/~/storage 심볼릭 링크까지 일괄 구성.
     */
    suspend fun install(
        context: Context,
        onProgress: (InstallProgress) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val reportProgress: (InstallProgress) -> Unit = { prog ->
            mainHandler.post { onProgress(prog) }
        }
        runCatching {
            val app = context.applicationContext
            val arch = determineTermuxArch()
            val assetName = "bootstrap-$arch.zip"

            reportProgress(InstallProgress("최신 리눅스 환경 주소 확인 중...", 0.03f))
            val downloadUrl = resolveBootstrapUrl(assetName)

            val files = filesDir(app)
            val prefix = prefixDir(app)
            val staging = File(files, "usr-staging")
            val home = homeDir(app)
            val zipFile = File(app.cacheDir, assetName)

            if (staging.exists()) staging.deleteRecursively()
            staging.mkdirs()

            reportProgress(InstallProgress("$assetName 다운로드 중...", 0.08f))
            downloadFile(downloadUrl, zipFile) { dlFrac ->
                onProgress(
                    InstallProgress(
                        "리눅스 환경 다운로드 중 (${(dlFrac * 100).toInt()}%)...",
                        0.08f + dlFrac * 0.52f
                    )
                )
            }

            reportProgress(InstallProgress("압축 해제 및 심볼릭 링크 구성 중...", 0.62f))
            val symlinks = mutableListOf<Pair<String, String>>()
            val buffer = ByteArray(16384)
            var extractedCount = 0

            ZipInputStream(BufferedInputStream(zipFile.inputStream())).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val name = entry.name
                    if (name == "SYMLINKS.txt") {
                        val reader = BufferedReader(InputStreamReader(zis))
                        var line = reader.readLine()
                        while (line != null) {
                            val parts = line.split("←")
                            if (parts.size == 2) {
                                val target = parts[0]
                                val linkPath = File(staging, parts[1]).absolutePath
                                symlinks.add(target to linkPath)
                            }
                            line = reader.readLine()
                        }
                    } else {
                        val targetFile = File(staging, name)
                        // Zip-slip 방어
                        if (!targetFile.canonicalPath.startsWith(staging.canonicalPath)) {
                            zis.closeEntry()
                            continue
                        }
                        if (entry.isDirectory) {
                            targetFile.mkdirs()
                        } else {
                            targetFile.parentFile?.mkdirs()
                            FileOutputStream(targetFile).use { fos ->
                                while (true) {
                                    val n = zis.read(buffer)
                                    if (n <= 0) break
                                    fos.write(buffer, 0, n)
                                }
                            }
                            if (name.startsWith("bin/") ||
                                name.startsWith("libexec/") ||
                                name.startsWith("lib/apt/methods/") ||
                                name.startsWith("lib/apt/solvers/") ||
                                name.startsWith("lib/apt/planners/")
                            ) {
                                runCatching { Os.chmod(targetFile.absolutePath, 0b111_000_000) } // 0700
                            }
                        }
                    }
                    zis.closeEntry()
                    extractedCount++
                    if (extractedCount % 120 == 0) {
                        val frac = (0.62f + (extractedCount / 3000f).coerceAtMost(0.28f))
                        reportProgress(InstallProgress("파일 설치 중 (${extractedCount}개)...", frac))
                    }
                }
            }

            reportProgress(InstallProgress("심볼릭 링크 적용 중 (${symlinks.size}개)...", 0.92f))
            for ((target, linkPath) in symlinks) {
                val linkFile = File(linkPath)
                linkFile.parentFile?.mkdirs()
                if (linkFile.exists()) linkFile.delete()
                runCatching { Os.symlink(target, linkPath) }
            }

            // 기존 usr 교체
            if (prefix.exists()) prefix.deleteRecursively()
            check(staging.renameTo(prefix)) { "usr 폴더 배치에 실패했습니다." }

            // 필수 폴더 및 권한 정리
            val tmp = tmpDir(app)
            tmp.mkdirs()
            runCatching { Os.chmod(tmp.absolutePath, 0b111_000_000) }
            home.mkdirs()
            runCatching { Os.chmod(home.absolutePath, 0b111_000_000) }

            ensureStorageSymlinks(app)
            zipFile.delete()

            reportProgress(InstallProgress("설치 완료!", 1.0f))
        }
    }

    /** ~/storage/shared -> /storage/emulated/0 등 편의 링크 생성 */
    fun ensureStorageSymlinks(context: Context) {
        val home = homeDir(context)
        home.mkdirs()
        val storageDir = File(home, "storage")
        storageDir.mkdirs()
        val sharedRoot = Environment.getExternalStorageDirectory().absolutePath
        val links = listOf(
            "shared" to sharedRoot,
            "downloads" to "$sharedRoot/Download",
            "dcim" to "$sharedRoot/DCIM",
            "documents" to "$sharedRoot/Documents"
        )
        for ((name, target) in links) {
            val link = File(storageDir, name)
            if (!link.exists()) {
                runCatching { Os.symlink(target, link.absolutePath) }
            }
        }
    }

    private fun resolveBootstrapUrl(assetName: String): String {
        val fromApi = runCatching {
            val req = Request.Builder()
                .url(GITHUB_LATEST_RELEASE_API)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "MbtA-Android")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val body = resp.body?.string().orEmpty()
                val assets = JSONObject(body).optJSONArray("assets") ?: return@runCatching null
                for (i in 0 until assets.length()) {
                    val obj = assets.getJSONObject(i)
                    if (obj.optString("name") == assetName) {
                        return@runCatching obj.optString("browser_download_url").takeIf { it.isNotBlank() }
                    }
                }
                null
            }
        }.getOrNull()
        return fromApi ?: "$FALLBACK_BOOTSTRAP_BASE/$assetName"
    }

    private fun downloadFile(url: String, dest: File, onFraction: (Float) -> Unit) {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "MbtA-Android")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            check(resp.isSuccessful) { "다운로드 실패 (HTTP ${resp.code})" }
            val body = checkNotNull(resp.body) { "응답 본문이 비어 있습니다." }
            val total = body.contentLength()
            var copied = 0L
            val buf = ByteArray(16384)
            var lastReported = -1
            body.byteStream().use { input ->
                FileOutputStream(dest).use { output ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        copied += n
                        if (total > 0) {
                            val pct = ((copied * 100) / total).toInt()
                            if (pct != lastReported) {
                                lastReported = pct
                                onFraction((copied.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                            }
                        }
                    }
                }
            }
        }
    }
}
