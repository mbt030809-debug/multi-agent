package com.mbta.app.debug

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import com.mbta.app.terminal.TerminalBootstrap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * adb 없이 앱 내부 CLI 세션(agy·claude·opencode·터미널) 간 자유로운 조회·보고·디버깅을 위한
 * 로컬 전용(127.0.0.1) 인증 HTTP IPC 서버.
 *
 * 보안:
 * - loopback(127.0.0.1) 임의 빈 포트에만 바인딩
 * - 앱 시작마다 32바이트 SecureRandom 토큰 생성 후 앱 전용 홈(~/.mbta/ipc.json, chmod 0600)에만 기록
 * - 브라우저 Origin 헤더 차단 및 상수 시간 Bearer 토큰 검증
 * - 모든 명령 실행은 Main Looper 로 안전하게 디스패치
 */
internal object LocalIpcServer {
    private const val TAG = "MbtAIpc"
    private const val MAX_BODY_BYTES = 256 * 1024

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var started = false

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val json = Json { ignoreUnknownKeys = true }

    @Synchronized
    fun start(ctx: Context, commands: DebugCommands, versionName: String) {
        if (started) return
        val appCtx = ctx.applicationContext
        val token = generateToken()
        val ss = runCatching { ServerSocket(0, 16, InetAddress.getByName("127.0.0.1")) }
            .onFailure { Log.e(TAG, "Failed to bind loopback IPC server", it) }
            .getOrNull() ?: return
        serverSocket = ss
        started = true
        val port = ss.localPort
        writeIpcInfo(appCtx, port, token, versionName)
        installCliWrapper(appCtx)

        Thread({
            while (started && !ss.isClosed) {
                val client = runCatching { ss.accept() }.getOrNull() ?: break
                Thread({
                    handleClient(client, token, commands, versionName)
                }, "mbta-ipc-req").apply { isDaemon = true }.start()
            }
        }, "mbta-ipc-accept").apply { isDaemon = true }.start()
        Log.i(TAG, "Local IPC server started on 127.0.0.1:$port")
    }

    private fun handleClient(socket: Socket, expectedToken: String, commands: DebugCommands, versionName: String) {
        socket.use { s ->
            runCatching {
                s.soTimeout = 10_000
                val input = BufferedInputStream(s.getInputStream())
                val headerBytes = readUntilHeadersEnd(input) ?: return
                val headerText = String(headerBytes, Charsets.ISO_8859_1)
                val lines = headerText.split("\r\n")
                val reqLine = lines.firstOrNull().orEmpty().split(' ')
                if (reqLine.size < 2) {
                    writeHttp(s, 400, """{"ok":false,"message":"bad request"}""")
                    return
                }
                val method = reqLine[0].uppercase()
                val path = reqLine[1].substringBefore('?')
                val headers = HashMap<String, String>()
                lines.drop(1).forEach { line ->
                    val idx = line.indexOf(':')
                    if (idx > 0) {
                        headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                    }
                }
                // 브라우저·WebView 교차 출처 요청 차단
                if (headers.containsKey("origin")) {
                    writeHttp(s, 403, """{"ok":false,"message":"origin forbidden"}""")
                    return
                }
                val auth = headers["authorization"].orEmpty()
                val provided = if (auth.startsWith("Bearer ", ignoreCase = true)) auth.substring(7).trim() else ""
                if (!constantTimeEquals(provided, expectedToken)) {
                    writeHttp(s, 401, """{"ok":false,"message":"unauthorized"}""")
                    return
                }

                if (method == "GET" && path == "/ping") {
                    val body = buildJsonObject {
                        put("ok", true)
                        put("message", "pong")
                        put("version", versionName)
                        put("pid", Process.myPid())
                    }.toString()
                    writeHttp(s, 200, body)
                    return
                }

                if (method != "POST" || path != "/cmd") {
                    writeHttp(s, 404, """{"ok":false,"message":"not found"}""")
                    return
                }

                val contentLen = headers["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_BODY_BYTES) ?: 0
                val bodyBytes = ByteArray(contentLen)
                var read = 0
                while (read < contentLen) {
                    val n = input.read(bodyBytes, read, contentLen - read)
                    if (n <= 0) break
                    read += n
                }
                val bodyObj = runCatching {
                    json.parseToJsonElement(String(bodyBytes, 0, read, Charsets.UTF_8)) as? JsonObject
                }.getOrNull()
                if (bodyObj == null) {
                    writeHttp(s, 400, """{"ok":false,"message":"invalid json"}""")
                    return
                }
                val cmd = bodyObj["cmd"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val a1 = bodyObj["a1"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val text = bodyObj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (cmd.isEmpty()) {
                    writeHttp(s, 400, """{"ok":false,"message":"cmd required"}""")
                    return
                }

                val result = runOnMainThread(15_000L) {
                    try {
                        commands.run(cmd, a1, text)
                    } catch (e: Throwable) {
                        DebugResult(false, "예외 ${e.javaClass.simpleName}: ${e.message.orEmpty().take(120)}")
                    }
                }
                val resp = buildJsonObject {
                    put("ok", result.ok)
                    put("cmd", cmd)
                    put("message", result.message)
                    put("payload", result.payload)
                }.toString()
                writeHttp(s, 200, resp)
            }
        }
    }

    private fun runOnMainThread(timeoutMs: Long, block: () -> DebugResult): DebugResult {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val ref = AtomicReference<DebugResult>()
        val latch = CountDownLatch(1)
        mainHandler.post {
            try {
                ref.set(block())
            } catch (e: Throwable) {
                ref.set(DebugResult(false, "예외 ${e.javaClass.simpleName}"))
            } finally {
                latch.countDown()
            }
        }
        return if (latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
            ref.get() ?: DebugResult(false, "결과 없음")
        } else {
            DebugResult(false, "메인 스레드 응답 시간 초과")
        }
    }

    private fun readUntilHeadersEnd(input: BufferedInputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        var matched = 0
        while (out.size() < 16_384) {
            val b = input.read()
            if (b < 0) return null
            out.write(b)
            matched = when {
                matched == 0 && b == '\r'.code -> 1
                matched == 1 && b == '\n'.code -> 2
                matched == 2 && b == '\r'.code -> 3
                matched == 3 && b == '\n'.code -> return out.toByteArray()
                b == '\r'.code -> 1
                else -> 0
            }
        }
        return null
    }

    private fun writeHttp(socket: Socket, code: Int, jsonBody: String) {
        val bodyBytes = jsonBody.toByteArray(Charsets.UTF_8)
        val status = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            else -> "Error"
        }
        val header = "HTTP/1.1 $code $status\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bodyBytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        val out = socket.getOutputStream()
        out.write(header.toByteArray(Charsets.ISO_8859_1))
        out.write(bodyBytes)
        out.flush()
    }

    private fun writeIpcInfo(ctx: Context, port: Int, token: String, versionName: String) {
        runCatching {
            val home = TerminalBootstrap.homeDir(ctx)
            val dir = File(home, ".mbta").apply { mkdirs() }
            val info = buildJsonObject {
                put("port", port)
                put("token", token)
                put("pid", Process.myPid())
                put("version", versionName)
            }.toString() + "\n"
            val target = File(dir, "ipc.json")
            val tmp = File(dir, "ipc.json.tmp")
            tmp.writeText(info, Charsets.UTF_8)
            tmp.setReadable(false, false)
            tmp.setWritable(false, false)
            tmp.setReadable(true, true)
            tmp.setWritable(true, true)
            if (!tmp.renameTo(target)) {
                target.writeText(info, Charsets.UTF_8)
                tmp.delete()
            }
            target.setReadable(false, false)
            target.setWritable(false, false)
            target.setReadable(true, true)
            target.setWritable(true, true)
        }.onFailure { Log.w(TAG, "Failed to write ipc.json", it) }
    }

    /** 번들된 mbta_ctl.py 를 ~/.local/bin/mbta-ctl 로 자동 배치해 모든 CLI 세션에서 바로 실행 가능하게 함 */
    private fun installCliWrapper(ctx: Context) {
        runCatching {
            val scriptBytes = ctx.assets.open("tools/mbta_ctl.py").use { it.readBytes() }
            val home = TerminalBootstrap.homeDir(ctx)
            val binDir = File(home, ".local/bin").apply { mkdirs() }
            val dest = File(binDir, "mbta-ctl")
            if (!dest.isFile || !dest.readBytes().contentEquals(scriptBytes)) {
                dest.writeBytes(scriptBytes)
            }
            dest.setReadable(true, true)
            dest.setWritable(true, true)
            dest.setExecutable(true, true)
        }.onFailure { Log.w(TAG, "Failed to install mbta-ctl helper", it) }
    }

    private fun generateToken(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    internal fun constantTimeEquals(a: String, b: String): Boolean {
        val ba = a.toByteArray(Charsets.UTF_8)
        val bb = b.toByteArray(Charsets.UTF_8)
        return ba.isNotEmpty() && MessageDigest.isEqual(ba, bb)
    }
}
