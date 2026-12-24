package com.mbta.app.terminal

import com.mbta.app.terminal.AgyStreamParser.Background
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.random.Random

/**
 * 새로 붙은 줄만 읽어 이어 해석한 결과([TranscriptTail])가, 그때마다 처음부터 해석한 결과([FullParse])와 같은지 비교.
 * 기록은 실제 CLI 기록의 구조만 본떠 지어낸 것
 */
class TranscriptTailTest {

    @get:Rule
    val folder = TemporaryFolder()

    // ---- Claude

    private fun user(text: String, extra: String = "") =
        """{"parentUuid":null,"isSidechain":false,"type":"user","message":{"role":"user","content":"$text"}$extra}"""

    private fun answer(id: String, stop: String, vararg blocks: String, extra: String = "", side: Boolean = false) =
        """{"isSidechain":$side,"type":"assistant","message":{"id":"$id","model":"claude-test","role":"assistant","stop_reason":"$stop",""" +
            """"content":[${blocks.joinToString(",")}],"usage":{"input_tokens":2,"cache_read_input_tokens":30,"output_tokens":5}}$extra}"""

    private fun text(value: String) = """{"type":"text","text":"$value"}"""
    private fun thinking(value: String) = """{"type":"thinking","thinking":"$value"}"""
    private fun tool(id: String, name: String, input: String) = """{"type":"tool_use","id":"$id","name":"$name","input":$input}"""
    private fun result(id: String, value: String) =
        """{"isSidechain":false,"type":"user","message":{"role":"user","content":[{"tool_use_id":"$id","type":"tool_result","content":"$value"}]}}"""

    private val duration = """{"type":"system","subtype":"turn_duration","durationMs":1200,"isMeta":false}"""
    private val ask = tool("q1", "AskUserQuestion", """{"questions":[{"question":"어느 쪽?","options":[{"label":"가"},{"label":"나"}]}]}""")
    private val interrupted =
        """{"type":"user","message":{"role":"user","content":[{"type":"text","text":"[Request interrupted by user for tool use]"}]}}"""
    private val broken = """{"type":"assistant","message":{"id":"깨진"""

    private val claudeTurn = listOf(
        """{"type":"mode","mode":"normal","sessionId":"s"}""",
        user("파일을 고쳐 줘 🙂"),
        """{"type":"attachment","attachment":{"type":"date"},"isSidechain":false}""",
        answer("m1", "tool_use", thinking("먼저 읽는다")),
        answer("m1", "tool_use", text("먼저 볼게요")),
        answer("m1", "tool_use", tool("t1", "Bash", """{"command":"ls\n-al","description":"목록"}""")),
        answer("m1", "tool_use", tool("t2", "Read", """{"file_path":"/tmp/가나다.txt"}""")),
        """{"type":"file-history-snapshot","messageId":"x","snapshot":{}}""",
        result("t2", "둘째 결과가 먼저"),
        broken,
        "",
        result("t1", "첫째 결과"),
        answer("m2", "end_turn", thinking("정리한다")),
        answer("m2", "end_turn", text("## 결과\\n\\n- 한글 **굵게** 🙂\\n- 끝")),
        duration
    )
    private val claudeSubagent = listOf(
        user("하위 에이전트로 찾아 줘"),
        answer("m1", "tool_use", tool("t1", "Task", """{"description":"찾기","prompt":"찾아라"}""")),
        """{"isSidechain":true,"type":"user","message":{"role":"user","content":"찾아라"}}""",
        answer("s1", "tool_use", tool("t9", "Grep", """{"pattern":"가"}"""), side = true),
        answer("s2", "end_turn", text("하위 답"), side = true),
        result("t1", "하위 답"),
        user("<task-notification>끝남</task-notification>"),
        user("부가 안내", extra = ""","isMeta":true"""),
        answer("m2", "end_turn", text("찾았습니다"))
    )
    private val claudeQuestion = listOf(
        user("골라서 해 줘"),
        answer("m1", "tool_use", text("긴 설명 1줄\\n둘째 줄")),
        answer("m1", "tool_use", tool("t1", "Bash", """{"command":"pwd"}""")),
        result("t1", "ok"),
        answer("m2", "tool_use", thinking("고르게 하자")),
        answer("m2", "tool_use", ask),
        result("q1", "User rejected"),
        interrupted,
        user("가로 해"),
        answer("m3", "tool_use", text("가로 합니다"), tool("t2", "Edit", """{"file_path":"a.kt"}""")),
        result("t2", "ok"),
        answer("m4", "max_tokens", text("했습니다"))
    )
    private val claudeOther = listOf(
        """{"type":"system","subtype":"local_command","content":"<local-command-stdout>\u001b[1m비용\u001b[0m 0</local-command-stdout>"}""",
        user("다음 질문"),
        answer("e1", "stop_sequence", text("API Error: 529"), extra = ""","isApiErrorMessage":true"""),
        user("다시"),
        answer("m5", "tool_use", text("하는 중")),
        interrupted
    )

    // ---- Antigravity

    private fun agyUser(text: String) =
        """{"step_index":0,"source":"USER","type":"USER_INPUT","status":"DONE","content":"<USER_REQUEST>\n$text\n</USER_REQUEST>"}"""

    private fun plan(step: Int, content: String = "", calls: String = "", status: String = "DONE", extra: String = "") =
        """{"step_index":$step,"type":"PLANNER_RESPONSE","status":"$status","model":"gemini-test","input_tokens":10,"cache_read_tokens":3,"output_tokens":4,""" +
            """"thinking":"생각"${if (content.isEmpty()) "" else ""","content":"$content""""}${if (calls.isEmpty()) "" else ""","tool_calls":[$calls]"""}$extra}"""

    private fun call(name: String, args: String) = """{"name":"$name","args":$args}"""
    private fun generic(content: String, status: String = "DONE") = """{"type":"GENERIC","status":"$status","content":"$content"}"""
    private fun notice(content: String) = """{"type":"SYSTEM_MESSAGE","status":"DONE","content":"$content"}"""
    private val stopped = notice("All your subagents and background tasks have been stopped due to server restart")

    private fun started(id: String) = generic("Tool is running as a background task with task id: conv/$id\\n", "RUNNING")
    private fun finished(id: String) = notice("sender=conv/$id content=Task id \\\"conv/$id\\\" finished with result: OK")

    private val agyTurn = listOf(
        agyUser("폴더를 정리해 줘 🙂"),
        plan(1, "먼저 봅니다", call("run_command", """{"CommandLine":"\"ls -al\"","toolSummary":"목록"}""") + "," + call("view_file", """{"AbsolutePath":"/tmp/가.txt"}""")),
        generic("첫 결과\\nCommand exited with code 0"),
        """{"step_index":2,"type":"PLANNER_RESPONSE","status":"DO""",
        generic("둘째 결과"),
        plan(4, "가운데 글", status = "RUNNING"),
        plan(5, "정리했습니다.\\n\\n- 한글"),
        agyUser("하나 더"),
        plan(6, "했습니다")
    )
    private val agyBackground = listOf(
        agyUser("시험을 돌려"),
        plan(1, calls = call("run_command", """{"CommandLine":"test"}""") + "," + call("run_command", """{"CommandLine":"serve","IsDaemon":true}""")),
        started("task-1"),
        started("daemon-1"),
        plan(2, "기다리는 중입니다"),
        finished("task-1"),
        plan(3, calls = call("invoke_subagent", """{"prompt":"봐라"}""")),
        generic("Created the following subagent: {\\\"conversationId\\\": \\\"sub-9\\\"}"),
        plan(4, "하위 작업을 기다립니다"),
        notice("[Message] sender=sub-9, content=끝"),
        plan(5, "모두 끝났습니다"),
        plan(6, calls = call("run_command", """{"CommandLine":"more"}""")),
        started("task-2"),
        plan(7, calls = call("manage_task", """{"Action":"kill","TaskId":"conv/task-2"}""")),
        generic("Task id \\\"conv/task-2\\\" killed"),
        plan(8, "정리 끝")
    )
    private val agyStopped = listOf(
        agyUser("오래 걸리는 일"),
        plan(1, calls = call("run_command", """{"CommandLine":"sleep"}""")),
        started("task-3"),
        plan(2, "기다립니다"),
        stopped,
        plan(3, extra = ""","error":"한도를 넘음"""", status = "ERROR"),
        """{"type":"ERROR_MESSAGE","status":"DONE","error":"한도를 넘음"}""",
        agyUser("너는 폴더 메인(오케 v2 플래너)이다. 나눠라"),
        plan(4, calls = call("run_command", """{"CommandLine":"skip"}""")),
        started("task-4"),
        stopped,
        plan(5, "{}")
    )

    private val claude = mapOf("도구" to claudeTurn, "하위 에이전트" to claudeSubagent, "질문" to claudeQuestion, "오류·명령" to claudeOther)
    private val agy = mapOf("도구" to agyTurn, "백그라운드" to agyBackground, "중지" to agyStopped)
    private val all = claude.map { Triple("claude", it.key, it.value) } + agy.map { Triple("agy", it.key, it.value) }

    // ---- 비교

    private fun assertSame(at: String, kind: String, tail: TranscriptTail, file: File?, offset: Long = 0L) {
        val lines = FullParse.linesAfter(file, offset)
        val got = tail.read(file, offset)
        if (kind == "agy") {
            assertEquals(at, FullParse.Agy.parseTranscriptTurn(lines), got.turn)
            assertEquals(at, FullParse.Agy.backgroundState(lines), got.background)
            assertEquals(at, FullParse.Agy.hasMessage(lines), got.hasMessage)
        } else {
            assertEquals(at, FullParse.Claude.parseTurn(lines), got.turn)
            assertEquals(at, Background(emptyList(), false), got.background)
            assertEquals(at, FullParse.Claude.hasMessage(lines), got.hasMessage)
        }
    }

    private fun bytes(lines: List<String>, lastNewline: Boolean = true) =
        (lines.joinToString("\n") + if (lastNewline) "\n" else "").toByteArray()

    /** [data] 를 [next] 바이트씩 붙이며 단계마다 비교 */
    private fun grow(name: String, kind: String, data: ByteArray, before: ByteArray = ByteArray(0), next: () -> Int) {
        val file = folder.newFile()
        file.writeBytes(before)
        val tail = TranscriptTail(kind)
        var at = 0
        while (at < data.size) {
            val end = minOf(data.size, at + next())
            file.appendBytes(data.copyOfRange(at, end))
            at = end
            assertSame("$kind $name $at", kind, tail, file, before.size.toLong())
        }
    }

    @Test
    fun 한_줄씩_붙여도_모든_단계에서_같다() {
        for ((kind, name, lines) in all) {
            val sizes = lines.map { (it + "\n").toByteArray().size }.iterator()
            grow(name, kind, bytes(lines)) { sizes.next() }
        }
    }

    @Test
    fun 줄과_한글이_어디서_잘려도_모든_단계에서_같다() {
        for ((kind, name, lines) in all) {
            grow("$name 1바이트", kind, bytes(lines)) { 1 }
            for (size in listOf(2, 7, 100, 1000)) grow("$name $size", kind, bytes(lines)) { size }
        }
    }

    @Test
    fun 마지막_줄에_줄바꿈이_없으면_생길_때까지_세지_않는다() {
        for ((kind, name, lines) in all) {
            val file = folder.newFile()
            val tail = TranscriptTail(kind)
            file.writeBytes(bytes(lines, lastNewline = false))
            assertSame(name, kind, tail, file)
            file.appendText("\n")
            assertSame("$name 줄바꿈", kind, tail, file)
        }
    }

    @Test
    fun 앞_턴이_있는_파일의_중간부터_읽어도_같다() {
        for ((kind, name, lines) in all) {
            val before = bytes(lines)
            grow(name, kind, bytes(lines), before) { 37 }
            // 앞 턴의 마지막 줄이 아직 다 써지지 않았을 때 보낸 글
            grow("$name 잘린 앞 줄", kind, bytes(lines), before.copyOf(before.size - 9)) { 37 }
        }
    }

    @Test
    fun 형식을_섞은_무작위_순서에서도_같다() {
        for ((kind, pool) in listOf("claude" to claude, "agy" to agy)) {
            val lines = pool.values.flatten()
            repeat(150) { seed ->
                val random = Random(seed)
                val picked = List(30) { lines[random.nextInt(lines.size)] }
                grow("무작위 $seed", kind, bytes(picked)) { random.nextInt(1, 700) }
            }
        }
    }

    @Test
    fun 깨진_글자가_있어도_같다() {
        val bad = byteArrayOf(0xED.toByte(), 0x95.toByte(), '\n'.code.toByte(), 0xC0.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
        for ((kind, name, lines) in all) {
            val inside = bytes(listOf(lines[0], lines[1].replace("a", "\uFFFF"))) + bad + bytes(lines)
            grow(name, kind, inside) { 5 }
        }
    }

    @Test
    fun 파일이_줄거나_비거나_없어져도_같다() {
        for ((kind, name, lines) in all) {
            val file = folder.newFile()
            val tail = TranscriptTail(kind)
            assertSame("$name 빈 파일", kind, tail, file)
            file.writeBytes(bytes(lines))
            assertSame(name, kind, tail, file)
            for (keep in lines.size - 1 downTo 0) {
                RandomAccessFile(file, "rw").use { it.setLength(if (keep == 0) 0L else bytes(lines.take(keep)).size.toLong()) }
                assertSame("$name ${keep}줄로 줄어듦", kind, tail, file)
            }
            file.writeBytes(bytes(lines.drop(1)))
            assertSame("$name 다시 씀", kind, tail, file)
            assertTrue(file.delete())
            assertSame("$name 지움", kind, tail, file)
            file.writeBytes(bytes(lines + lines))
            assertSame("$name 새로 만듦", kind, tail, file)
            assertSame("$name 없음", kind, tail, null)
            assertSame("$name 다시", kind, tail, file)
        }
    }

    @Test
    fun 줄었다가_확인하기_전에_더_커져도_같다() {
        for ((kind, name, lines) in all) {
            for (keep in 0 until lines.size) {
                val file = folder.newFile()
                val tail = TranscriptTail(kind)
                file.writeBytes(bytes(lines))
                assertSame(name, kind, tail, file)
                // 같은 파일에서 뒤를 자르고 다른 줄을 더 길게 붙임
                RandomAccessFile(file, "rw").use { it.setLength(if (keep == 0) 0L else bytes(lines.take(keep)).size.toLong()) }
                file.appendBytes(bytes(lines.reversed() + lines))
                assertSame("$name ${keep}줄 뒤로 다시 씀", kind, tail, file)
            }
        }
    }

    @Test
    fun 같은_이름의_다른_파일로_바뀌면_처음부터_읽는다() {
        for ((kind, name, lines) in all) {
            val file = folder.newFile()
            val tail = TranscriptTail(kind)
            file.writeBytes(bytes(lines))
            assertSame(name, kind, tail, file)
            // 앞뒤가 같고 가운데 한 글자만 다르며 크기도 같은 파일. 내용으로는 구별되지 않음
            val filler = """{"type":"padding","x":"${"가".repeat(3000)}"}"""
            val old = listOf(filler) + lines + filler
            val new = listOf(filler) + lines.map { it.replace("test", "swap") } + filler
            file.writeBytes(bytes(old))
            assertSame("$name 채움", kind, tail, file)
            val other = folder.newFile()
            other.writeBytes(bytes(new))
            Files.move(other.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            assertSame("$name 교체", kind, tail, file)
            file.appendBytes(bytes(lines))
            assertSame("$name 교체 뒤 추가", kind, tail, file)
        }
    }

    @Test
    fun 다른_파일이나_다른_시작_위치로_바꾸면_앞의_상태가_남지_않는다() {
        for ((kind, name, lines) in all) {
            val first = folder.newFile().apply { writeBytes(bytes(lines)) }
            val second = folder.newFile().apply { writeBytes(bytes(lines.drop(2))) }
            val tail = TranscriptTail(kind)
            assertSame(name, kind, tail, first)
            assertSame("$name 다른 파일", kind, tail, second)
            assertSame("$name 돌아옴", kind, tail, first)
            // 같은 파일에서 새 턴
            val offset = first.length()
            assertSame("$name 새 턴 빈 상태", kind, tail, first, offset)
            for (line in lines.reversed()) {
                first.appendText(line + "\n")
                assertSame("$name 새 턴", kind, tail, first, offset)
            }
            assertSame("$name 앞 위치", kind, tail, first, 0L)
        }
    }

    @Test
    fun 두_세션을_번갈아_읽어도_섞이지_않는다() {
        for ((kind, name, lines) in all) {
            val files = List(2) { folder.newFile() }
            val tails = List(2) { TranscriptTail(kind) }
            for (i in lines.indices) {
                files[0].appendText(lines[i] + "\n")
                files[1].appendText(lines[lines.size - 1 - i] + "\n")
                for (n in 0..1) assertSame("$name $n $i", kind, tails[n], files[n])
            }
        }
    }

    @Test
    fun 돌려준_결과는_뒤에_줄이_붙어도_바뀌지_않는다() {
        for ((kind, name, lines) in all) {
            val file = folder.newFile()
            val tail = TranscriptTail(kind)
            val kept = lines.map { line ->
                file.appendText(line + "\n")
                val got = tail.read(file, 0L)
                Triple(got.turn, got.turn.toString(), got.background.toString() to got.background)
            }
            for ((turn, turnText, background) in kept) {
                assertEquals(name, turnText, turn.toString())
                assertEquals(name, background.first, background.second.toString())
            }
        }
    }

    @Test
    fun 줄마다_한_번만_해석한다() {
        for ((kind, name, lines) in all) {
            val file = folder.newFile()
            val tail = TranscriptTail(kind)
            for (line in lines) {
                file.appendText(line + "\n")
                repeat(3) { tail.read(file, 0L) }
            }
            assertEquals("$kind $name", lines.size.toLong(), tail.parsedLines)
        }
    }
}
