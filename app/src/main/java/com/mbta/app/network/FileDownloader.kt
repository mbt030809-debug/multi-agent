package com.mbta.app.network

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit

/** AI 응답의 파일 카드: 링크는 기기 Download 폴더로 저장하고, 기기 파일은 복사하지 않고 그 자리에서 엶 */
object FileDownloader {
    data class Saved(val uri: Uri, val name: String, val mime: String, val location: String)

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(300, TimeUnit.SECONDS)
        .build()

    private const val UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private const val LOCAL = "local:"

    /** 기기 파일 경로를 [fetchBytes] 에 넘기는 주소 */
    fun localUrl(path: String): String = LOCAL + path

    private fun localFile(path: String): File? {
        val ctx = com.mbta.app.terminal.DirectCliClient.contextOrNull() ?: return null
        return webMedia(ctx).resolve(path)
            ?: LocalFileRules.resolve(path, com.mbta.app.terminal.TerminalBootstrap.homeDir(ctx))
    }

    internal fun webMedia(context: Context): WebMediaStore =
        WebMediaStore(File(context.applicationContext.filesDir, WebMediaStore.DIR_NAME))

    /**
     * 본문에 그릴 이미지의 바이트. data:, 기기 파일(file:// 또는 절대 경로), 원격 주소를 받음. 실패하면 null.
     * 원격 이미지는 사본을 남기고, 쿠키는 AI 사이트에만 보내며 리다이렉트마다 다시 계산함. 내부망 주소는 받지 않음
     */
    suspend fun imageBytes(ref: String, maxBytes: Long = 25_000_000L): ByteArray? {
        if (ref.startsWith("data:", ignoreCase = true)) return withContext(Dispatchers.IO) { WebMediaStore.decodeDataUrl(ref, maxBytes) }
        if (ref.startsWith("file://") || ref.startsWith("/")) {
            val raw = ref.removePrefix("file://")
            val path = runCatching { java.net.URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }.getOrDefault(raw)
            return fetchBytes(localUrl(path), useWebCookies = false, maxBytes = maxBytes)
        }
        return withContext(Dispatchers.IO) {
            runCatching {
                val store = com.mbta.app.terminal.DirectCliClient.contextOrNull()?.let { webMedia(it) }
                store?.cached(ref) ?: remoteImage(ref, maxBytes)?.also { store?.cache(ref, it) }
            }.getOrNull()
        }
    }

    private val noRedirect by lazy { client.newBuilder().followRedirects(false).followSslRedirects(false).build() }

    private fun remoteImage(start: String, maxBytes: Long): ByteArray? {
        var url = start
        repeat(5) {
            if (com.mbta.app.model.WebMedia.isPrivateHost(url)) return null
            val request = Request.Builder().url(url).header("User-Agent", UA)
            if (com.mbta.app.model.WebMedia.sendsCookie(url)) {
                CookieManager.getInstance().getCookie(url)?.let { request.header("Cookie", it) }
            }
            noRedirect.newCall(request.build()).execute().use { resp ->
                if (resp.isRedirect) {
                    url = resp.header("Location")?.let { resp.request.url.resolve(it)?.toString() } ?: return null
                } else {
                    val body = resp.body?.takeIf { resp.isSuccessful && it.contentLength() <= maxBytes } ?: return null
                    // 로그인 화면 같은 HTML 을 이미지 사본으로 남기지 않음
                    if (resp.header("Content-Type").orEmpty().startsWith("text/html")) return null
                    return body.byteStream().use { readAtMost(it, maxBytes) }
                }
            }
        }
        return null
    }

    fun guessMime(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "apk" -> "application/vnd.android.package-archive"
            "md", "log" -> "text/plain"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }
    }

    /** 웹 링크(로그인 쿠키 포함)를 내려받아 저장하고 받은 위치를 기록함. 실패하면 null */
    suspend fun download(context: Context, url: String, name: String, useWebCookies: Boolean): Saved? =
        withContext(Dispatchers.IO) {
            runCatching {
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
                    save(context, body.byteStream(), safe, mime)?.also { remember(context, url, it) }
                }
            }.getOrNull()
        }

    private fun records(context: Context) =
        context.applicationContext.getSharedPreferences("mbta_downloads", Context.MODE_PRIVATE)

    private fun remember(context: Context, url: String, saved: Saved) {
        val prefs = records(context)
        val record = SavedDownload(System.currentTimeMillis(), saved.uri.toString(), saved.mime, saved.location)
        prefs.edit().putString(SavedDownloads.key(url), record.encode()).apply()
        val old = SavedDownloads.overflow(prefs.all)
        if (old.isNotEmpty()) prefs.edit().apply { old.forEach { remove(it) } }.apply()
    }

    /** 전에 받은 링크의 파일. 받은 적이 없거나 파일이 지워졌으면 null */
    suspend fun savedDownload(context: Context, url: String): Saved? = withContext(Dispatchers.IO) {
        val record = SavedDownloads.decode(records(context).getString(SavedDownloads.key(url), null)) ?: return@withContext null
        val uri = Uri.parse(record.uri)
        val readable = runCatching { context.contentResolver.openFileDescriptor(uri, "r")?.use { true } }.getOrNull() == true
        if (readable) Saved(uri, record.location.substringAfterLast('/'), record.mime, record.location) else null
    }

    /** 카드로 열 수 있는 기기 파일. 복사하지 않고 다른 앱에 읽기만 허락하는 주소로 바꿈. 없으면 null */
    suspend fun localSaved(context: Context, path: String): Saved? = withContext(Dispatchers.IO) {
        val file = localFile(path) ?: return@withContext null
        runCatching { Saved(contentUri(context, file), file.name, guessMime(file.name), file.path) }.getOrNull()
    }

    private fun contentUri(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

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
        return Saved(contentUri(context, f), safe, mime, f.absolutePath)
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
