package com.mbta.app.network

import java.io.File

/** 파일 카드로 열어도 되는 기기 파일인지. AI 답에 적힌 경로로 자격 증명 같은 파일이 새지 않게 함 */
internal object LocalFileRules {
    private val EXTS = setOf(
        "apk", "zip", "pdf", "png", "jpg", "jpeg", "gif", "webp", "mp4", "mp3", "csv", "xls", "xlsx",
        "doc", "docx", "ppt", "pptx", "tar", "gz", "7z", "html", "htm", "txt", "md", "json", "log"
    )
    private val AGY_BRAIN = listOf(".gemini", "antigravity-cli", "brain")

    /** 홈 폴더나 공용 저장소 아래의 실제 산출물 파일이면 그 파일, 아니면 null. 숨김 파일·폴더는 막음 */
    fun resolve(raw: String, home: File, shared: List<File> = listOf(File("/storage/emulated/0"), File("/sdcard"))): File? {
        if (raw.isBlank()) return null
        val expanded = if (raw == "~" || raw.startsWith("~/")) home.path + raw.drop(1) else raw
        val file = runCatching { File(expanded).canonicalFile }.getOrNull() ?: return null
        if (!file.isFile || file.extension.lowercase() !in EXTS) return null
        for (root in listOf(home) + shared) {
            val rootPath = runCatching { root.canonicalPath }.getOrNull() ?: continue
            if (!file.path.startsWith(rootPath + File.separator)) continue
            val parts = file.path.substring(rootPath.length + 1).split(File.separatorChar)
            if (parts.any { it.startsWith(".") } && !isAgyArtifact(parts)) return null
            return file
        }
        return null
    }

    /** agy 가 만든 이미지·산출물(`~/.gemini/antigravity-cli/brain/<대화>/…`)은 숨김 폴더 안이어도 허용. 그 안의 기록·로그는 막음 */
    private fun isAgyArtifact(parts: List<String>): Boolean {
        if (parts.size < AGY_BRAIN.size + 2 || parts.take(AGY_BRAIN.size) != AGY_BRAIN) return false
        if (parts.last().startsWith(".")) return false
        val inner = parts.subList(AGY_BRAIN.size + 1, parts.size - 1)
        return inner == listOf(".user_uploaded") || inner == listOf(".system_generated", "logs", "media") ||
            inner.none { it.startsWith(".") }
    }
}
