package com.mbta.app.network

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit

/** AI 응답의 파일 카드(링크/로컬 경로)를 기기 Download 폴더로 저장 */
object FileDownloader {
    data class Saved(val uri: Uri?, val name: String, val mime: String, val location: String)

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(300, TimeUnit.SECONDS)
        .build()

    private const val UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private const val LOCAL = "local:"

    /** 기기 파일 경로를 [download]·[fetchBytes] 에 넘기는 주소 */
    fun localUrl(path: String): String = LOCAL + path

    private fun localFile(path: String): File? {
        val ctx = com.mbta.app.terminal.DirectCliClient.contextOrNull() ?: return null
        return LocalFileRules.resolve(path, com.mbta.app.terminal.TerminalBootstrap.homeDir(ctx))
    }

    fun guessMime(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "apk" -> "application/vnd.android.package-archive"
            "md", "log" -> "text/plain"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }
    }

    /** 웹 링크(로그인 쿠키 포함) 또는 기기 파일을 내려받아 저장. 실패하면 null */
    suspend fun download(context: Context, url: String, name: String, useWebCookies: Boolean): Saved? =
        withContext(Dispatchers.IO) {
            runCatching {
                if (url.startsWith(LOCAL)) {
                    val file = localFile(url.removePrefix(LOCAL)) ?: return@runCatching null
                    val safe = safeName(name)
                    return@runCatching file.inputStream().use { save(context, it, safe, guessMime(safe)) }
                }
                val rb = Request.Builder().url(url)
                if (useWebCookies) {
                    CookieManager.getInstance().getCookie(url)?.let { rb.addHeader("Cookie", it) }
                    rb.addHeader("User-Agent", UA)
                }
                client.newCall(rb.build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body ?: return@use null
                    val safe = safeName(name)
                    val headerMime = resp.header("Content-Type")?.substringBefore(';')?.trim().orEmpty()
                    val mime = if (headerMime.isBlank() || headerMime == "application/octet-stream" || headerMime.startsWith("text/html")) {
                        guessMime(safe)
                    } else headerMime
                    save(context, body.byteStream(), safe, mime)
                }
            }.getOrNull()
        }

    private fun safeName(name: String): String = name.ifBlank { "download" }.replace(Regex("[\\\\/:*?\"<>|]"), "_")

    private fun save(context: Context, input: InputStream, safe: String, mime: String): Saved? {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safe)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            // 복사가 실패하면 반쯤 쓴 항목이 Download 에 남지 않게 지움
            val copied = runCatching {
                context.contentResolver.openOutputStream(uri)?.use { out -> input.copyTo(out) } != null
            }.getOrDefault(false)
            if (!copied) {
                runCatching { context.contentResolver.delete(uri, null, null) }
                return null
            }
            return Saved(uri, safe, mime, "Download/$safe")
        }
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.apply { mkdirs() } ?: return null
        val f = File(dir, safe)
        f.outputStream().use { out -> input.copyTo(out) }
        return Saved(null, safe, mime, f.absolutePath)
    }

    /** 이미지 미리보기/확대용으로 바이트를 가져옴 (최대 maxBytes). 실패하면 null */
    suspend fun fetchBytes(url: String, useWebCookies: Boolean, maxBytes: Long = 25_000_000L): ByteArray? =
        withContext(Dispatchers.IO) {
            runCatching {
                if (url.startsWith(LOCAL)) {
                    val file = localFile(url.removePrefix(LOCAL))?.takeIf { it.length() <= maxBytes } ?: return@runCatching null
                    return@runCatching file.inputStream().use { readAtMost(it, maxBytes) }
                }
                val rb = Request.Builder().url(url)
                if (useWebCookies) {
                    CookieManager.getInstance().getCookie(url)?.let { rb.addHeader("Cookie", it) }
                    rb.addHeader("User-Agent", UA)
                }
                client.newCall(rb.build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body ?: return@use null
                    if (body.contentLength() > maxBytes) return@use null
                    // 길이를 모르는(-1) 응답도 읽으면서 한도를 지킴
                    body.byteStream().use { readAtMost(it, maxBytes) }
                }
            }.getOrNull()
        }

    /** 카드로 열 수 있는 기기 파일이 있는지 */
    suspend fun localFileExists(path: String): Boolean = withContext(Dispatchers.IO) { localFile(path) != null }
}

/** 스트림을 끝까지 읽되 maxBytes 를 넘으면 null (넘는 순간 멈춤) */
internal fun readAtMost(input: InputStream, maxBytes: Long): ByteArray? {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8192)
    var total = 0L
    while (true) {
        val n = input.read(buf)
        if (n < 0) return out.toByteArray()
        total += n
        if (total > maxBytes) return null
        out.write(buf, 0, n)
    }
}
