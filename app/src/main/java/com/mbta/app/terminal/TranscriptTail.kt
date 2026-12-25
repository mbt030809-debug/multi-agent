package com.mbta.app.terminal

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

/** 대화 기록의 줄을 차례로 받아 마지막 턴을 읽는 것 */
internal interface TranscriptReader {
    fun add(line: String)
    fun turn(): ClaudeTranscript.Turn
    val background: AgyStreamParser.Background
    /** 사용자 글이나 답 기록이 하나라도 있었는지 */
    val hasMessage: Boolean
    /** 지금까지 끝난 답의 수와 마지막 답의 글. 백그라운드 작업 뒤에 이어진 답을 알아내는 데 씀 */
    val answers: Int
    val lastAnswer: String
}

/**
 * CLI 가 쓰는 중인 기록에서 새로 붙은 줄만 읽어 앞의 해석에 이어 붙임. 턴 하나를 지켜보는 동안만 씀.
 * 결과는 시작 위치부터 매번 다시 읽은 것과 같음. 앞에 읽은 부분이 바뀐 것으로 보이면 처음부터 다시 읽음
 */
internal class TranscriptTail(private val kind: String) {

    class Reading(
        val turn: ClaudeTranscript.Turn,
        val background: AgyStreamParser.Background,
        val hasMessage: Boolean,
        val answers: Int = 0,
        val lastAnswer: String = ""
    )

    private var path: File? = null
    private var start = 0L
    private var fileKey: Any? = null
    /** 해석을 끝낸 마지막 줄의 다음 위치. 줄바꿈이 아직 없는 줄은 다음에 다시 읽음 */
    private var position = 0L
    /** 해석한 부분의 처음과 끝. 같은 파일을 자르고 다시 쓴 것을 알아내는 데 씀 */
    private var head = ByteArray(0)
    private var last = ByteArray(0)
    private var reader = newReader()

    /** 지금까지 해석한 줄 수 (시험·측정용) */
    var parsedLines = 0L
        private set

    /** [file] 의 [offset] 바이트 뒤에 쌓인 완성된 줄을 읽은 결과. 파일을 못 읽으면 빈 결과 */
    fun read(file: File?, offset: Long): Reading {
        if (file == null || file.length() <= offset || runCatching { readNew(file, offset) }.isFailure) restart(null, 0L, null)
        return Reading(reader.turn(), reader.background, reader.hasMessage, reader.answers, reader.lastAnswer)
    }

    private fun readNew(file: File, offset: Long) {
        // 파일을 열기 전에 봄: 그 사이 다른 파일로 바뀌면 다음 확인에서 처음부터 읽음
        val key = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java).fileKey()
        RandomAccessFile(file, "r").use { raf ->
            if (file != path || offset != start || key != fileKey || !isContinued(raf)) restart(file, offset, key)
            val added = raf.bytesAt(position, (raf.length() - position).toInt())
            // 줄바꿈 바이트는 여러 바이트 글자 안에 나오지 않으므로 바이트에서 줄을 나눠도 글자가 깨지지 않음
            val end = added.indexOfLast { it == NEWLINE } + 1
            if (end == 0) return
            String(added, 0, end - 1, Charsets.UTF_8).split('\n').forEach {
                reader.add(it)
                parsedLines++
            }
            if (head.size < CHECK_BYTES) head += added.copyOf(minOf(end, CHECK_BYTES - head.size))
            last = (last + added.copyOfRange(maxOf(0, end - CHECK_BYTES), end)).let { it.copyOfRange(maxOf(0, it.size - CHECK_BYTES), it.size) }
            position += end
        }
    }

    private fun isContinued(raf: RandomAccessFile): Boolean =
        raf.length() >= position &&
            raf.bytesAt(start, head.size).contentEquals(head) &&
            raf.bytesAt(position - last.size, last.size).contentEquals(last)

    private fun restart(file: File?, offset: Long, key: Any?) {
        path = file
        start = offset
        fileKey = key
        position = offset
        head = ByteArray(0)
        last = ByteArray(0)
        reader = newReader()
    }

    private fun newReader(): TranscriptReader = if (kind == "agy") AgyStreamParser.Reader() else ClaudeTranscript.Reader()

    private fun RandomAccessFile.bytesAt(at: Long, size: Int): ByteArray {
        seek(at)
        return ByteArray(size).also { readFully(it) }
    }

    private companion object {
        const val NEWLINE = '\n'.code.toByte()
        const val CHECK_BYTES = 4096
    }
}
