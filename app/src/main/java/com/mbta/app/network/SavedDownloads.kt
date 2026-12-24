package com.mbta.app.network

import java.security.MessageDigest

/** 파일 카드의 링크를 받은 기록 한 건. 앱을 다시 켜도 카드가 [열기] 로 남게 함 */
internal data class SavedDownload(val at: Long, val uri: String, val mime: String, val location: String) {
    fun encode(): String = listOf(at.toString(), uri, mime, location).joinToString("\n")
}

/** 받은 기록의 저장 형식과 개수 제한 */
internal object SavedDownloads {
    const val MAX = 300

    /** 주소에 토큰이 들어 있을 수 있어 주소 대신 해시를 남김 */
    fun key(url: String): String =
        MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }

    fun decode(raw: String?): SavedDownload? {
        val parts = raw?.split("\n", limit = 4)?.takeIf { it.size == 4 } ?: return null
        val at = parts[0].toLongOrNull() ?: return null
        if (parts[1].isBlank()) return null
        return SavedDownload(at, parts[1], parts[2], parts[3])
    }

    /** [max] 개를 넘으면 지울 오래된 기록의 키. 읽을 수 없는 기록부터 지움 */
    fun overflow(all: Map<String, *>, max: Int = MAX): List<String> =
        all.entries.sortedBy { decode(it.value as? String)?.at ?: 0L }.take((all.size - max).coerceAtLeast(0)).map { it.key }
}
