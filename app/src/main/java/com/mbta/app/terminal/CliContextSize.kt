package com.mbta.app.terminal

import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/**
 * CLI 대화가 실제로 차지하는 컨텍스트 토큰 수. 화면에 보이는 글뿐 아니라 읽은 파일·명령 결과까지 든 크기로,
 * CLI 가 답마다 기록에 남기는 사용량에서 읽음
 */
object CliContextSize {
    private const val FIRST_BYTES = 256 * 1024L

    /** 기록이 없거나 사용량을 남기지 않는 CLI 면 null. 파일을 읽으므로 화면 스레드에서 부르지 말 것 */
    fun read(kind: String, cliId: String, home: File = LocalWorkspaceOps.homeDir()): Long? =
        runCatching { LocalWorkspaceOps.transcriptFile(kind, cliId, home)?.let { ofFile(it, FIRST_BYTES) } }.getOrNull()

    /** 마지막 사용량은 끝 가까이에 있으므로 끝의 [firstBytes] 부터 읽고, 없으면 읽는 범위를 늘림 */
    internal fun ofFile(file: File, firstBytes: Long): Long? = RandomAccessFile(file, "r").use { raf ->
        generateSequence(firstBytes) { it * 8 }.takeWhile { it < raf.length() }.firstNotNullOfOrNull { size ->
            // 중간부터 읽은 첫 줄은 앞이 잘린 줄
            lastSize(raf.linesFrom(raf.length() - size).drop(1))
        } ?: lastSize(raf.linesFrom(0L))
    }

    private fun RandomAccessFile.linesFrom(at: Long): List<String> {
        seek(at)
        return String(ByteArray((length() - at).toInt()).also { readFully(it) }, Charsets.UTF_8).split('\n')
    }

    internal fun lastSize(lines: List<String>): Long? = lines.asReversed().firstNotNullOfOrNull(::sizeAt)

    private fun sizeAt(line: String): Long? {
        if ("_tokens\"" !in line && "compact_boundary" !in line) return null
        val obj = runCatching { JSONObject(line) }.getOrNull() ?: return null
        val size = when (obj.optString("type")) {
            // 서브에이전트의 사용량은 이 대화의 크기가 아님
            "assistant" -> obj.optJSONObject("message")?.optJSONObject("usage")?.takeIf { !obj.optBoolean("isSidechain") }
                ?.sum("input_tokens", "cache_creation_input_tokens", "cache_read_input_tokens", "output_tokens")
            // CLI 가 스스로 압축한 뒤에는 앞의 사용량이 맞지 않음
            "system" -> obj.optJSONObject("compactMetadata")?.takeIf { obj.optString("subtype") == "compact_boundary" }?.sum("postTokens")
            "PLANNER_RESPONSE" -> obj.sum("input_tokens", "cache_read_tokens", "output_tokens")
            else -> null
        }
        return size?.takeIf { it > 0L }
    }

    private fun JSONObject.sum(vararg keys: String): Long = keys.sumOf { optLong(it, 0L) }
}
