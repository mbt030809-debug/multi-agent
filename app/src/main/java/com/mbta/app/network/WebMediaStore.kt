package com.mbta.app.network

import java.io.File
import java.security.MessageDigest

/**
 * 웹 답변의 이미지·파일을 기기에 보관 (filesDir/web_media). 같은 내용은 한 번만 저장하고,
 * 전체가 maxTotal 을 넘으면 오래 안 쓴 것부터 지움
 */
internal class WebMediaStore(
    private val dir: File,
    private val maxFile: Long = 25_000_000L,
    private val maxTotal: Long = 200_000_000L
) {
    /** `data:<mime>;base64,<본문>` 을 저장해 file:// 주소를 돌려줌. 잘못됐거나 너무 크면 null */
    fun saveDataUrl(dataUrl: String): String? {
        val bytes = decodeDataUrl(dataUrl, maxFile) ?: return null
        val mime = dataUrl.substringAfter("data:").substringBefore(',').substringBefore(';').lowercase()
        val file = write("${sha256(bytes)}.${extensionOf(mime)}", bytes) ?: return null
        return "file://${file.absolutePath}"
    }

    /** 원격 이미지의 사본. 서명 주소가 만료되거나 오프라인이어도 다시 보이게 함 */
    fun cached(url: String): ByteArray? {
        val file = File(dir, cacheName(url))
        if (!file.isFile) return null
        file.setLastModified(System.currentTimeMillis())
        return runCatching { file.readBytes() }.getOrNull()
    }

    fun cache(url: String, bytes: ByteArray) {
        if (bytes.size <= maxFile) write(cacheName(url), bytes)
    }

    /** 이 저장소 안의 파일이면 그 파일 ('..' 와 심볼릭 링크로 밖을 가리키면 null) */
    fun resolve(path: String): File? {
        val file = runCatching { File(path).canonicalFile }.getOrNull() ?: return null
        val root = runCatching { dir.canonicalPath }.getOrNull() ?: return null
        return file.takeIf { it.isFile && it.path.startsWith(root + File.separator) }
    }

    private fun cacheName(url: String) = "url-${sha256(url.toByteArray())}"

    @Synchronized
    private fun write(name: String, bytes: ByteArray): File? = runCatching {
        dir.mkdirs()
        val file = File(dir, name)
        if (file.isFile && file.length() == bytes.size.toLong()) {
            file.setLastModified(System.currentTimeMillis())
        } else {
            val tmp = File(dir, "$name.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) return@runCatching null
            trim(keep = file)
        }
        file
    }.getOrNull()

    private fun trim(keep: File) {
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        var total = files.sumOf { it.length() }
        for (file in files.sortedBy { it.lastModified() }) {
            if (total <= maxTotal) return
            if (file.name == keep.name) continue
            val size = file.length()
            if (file.delete()) total -= size
        }
    }

    companion object {
        const val DIR_NAME = "web_media"

        fun decodeDataUrl(dataUrl: String, maxBytes: Long = 25_000_000L): ByteArray? {
            if (!dataUrl.startsWith("data:", ignoreCase = true)) return null
            val comma = dataUrl.indexOf(',')
            if (comma < 0 || !dataUrl.substring(0, comma).endsWith(";base64", ignoreCase = true)) return null
            val body = dataUrl.substring(comma + 1)
            if (body.length / 4 * 3 > maxBytes + 3) return null
            return runCatching { java.util.Base64.getDecoder().decode(body) }.getOrNull()
                ?.takeIf { it.isNotEmpty() && it.size <= maxBytes }
        }

        private fun extensionOf(mime: String): String = when (mime) {
            "image/png" -> "png"
            "image/jpeg", "image/jpg" -> "jpg"
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            "image/svg+xml" -> "svg"
            "application/pdf" -> "pdf"
            "application/zip" -> "zip"
            "text/plain" -> "txt"
            "text/csv" -> "csv"
            "text/markdown" -> "md"
            "application/json" -> "json"
            "audio/mpeg" -> "mp3"
            "video/mp4" -> "mp4"
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> "xlsx"
            "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> "pptx"
            else -> "bin"
        }

        private fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
