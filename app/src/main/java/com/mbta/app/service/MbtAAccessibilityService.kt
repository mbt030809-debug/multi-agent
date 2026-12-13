package com.mbta.app.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * MbtA 접근성 서비스: 로컬(127.0.0.1:8766) HTTP API 로 화면 UI 읽기·터치·스와이프·입력·키 조작을 수행한다.
 */
class MbtAAccessibilityService : AccessibilityService() {

    @Volatile private var server: ServerSocket? = null
    @Volatile private var running = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        startLocalServer()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onDestroy() {
        running = false
        runCatching { server?.close() }
        server = null
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun startLocalServer() {
        if (running) return
        running = true
        thread(isDaemon = true, name = "MbtA-A11yServer") {
            runCatching {
                val ss = ServerSocket(PORT, 16, InetAddress.getByName("127.0.0.1"))
                server = ss
                while (running && !ss.isClosed) {
                    val sock = ss.accept()
                    thread(isDaemon = true) { handleClient(sock) }
                }
            }
        }
    }

    private fun handleClient(sock: Socket) {
        sock.use { s ->
            // Content-Length 는 바이트 수라 글자 단위(Reader)로 읽으면 한글 본문에서 모자라게 기다리다 멈춤. 바이트로 읽음
            val input = BufferedInputStream(s.getInputStream())
            val reqLine = readHttpLine(input) ?: return
            val parts = reqLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0]
            val path = parts[1].substringBefore("?")
            var contentLength = 0
            var fromWebPage = false
            while (true) {
                val line = readHttpLine(input) ?: break
                if (line.isEmpty()) break
                val lower = line.lowercase()
                if (lower.startsWith("content-length:")) {
                    contentLength = (line.substringAfter(":").trim().toIntOrNull() ?: 0).coerceIn(0, MAX_BODY_BYTES)
                } else if (lower.startsWith("origin:")) {
                    // 브라우저 웹페이지가 보낸 요청은 거부 (화면 읽기·조작은 이 기기의 도구만 쓰게)
                    fromWebPage = true
                } else if (lower.startsWith("host:")) {
                    val h = lower.substringAfter(":").trim().substringBeforeLast(":")
                    if (h != "127.0.0.1" && h != "localhost" && h != "[::1]") fromWebPage = true
                }
            }
            if (fromWebPage) {
                s.getOutputStream().write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                return
            }
            val body = if (method == "POST" && contentLength > 0) readHttpBody(input, contentLength) else ""

            val respJson = dispatch(method, path, body)
            val bytes = respJson.toByteArray(Charsets.UTF_8)
            val header = "HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
            s.getOutputStream().write(header.toByteArray(Charsets.UTF_8))
            s.getOutputStream().write(bytes)
            s.getOutputStream().flush()
        }
    }

    private fun dispatch(method: String, path: String, body: String): String {
        val json = runCatching { if (body.isBlank()) JSONObject() else JSONObject(body) }.getOrDefault(JSONObject())
        return when (path) {
            "/health" -> JSONObject().put("ok", true).put("service", "accessibility").toString()
            "/ui" -> JSONObject().put("nodes", dumpUi()).toString()
            "/tap" -> {
                val text = json.optString("text")
                val ok = if (text.isNotBlank()) tapByText(text)
                else tapXY(json.optDouble("x", -1.0).toFloat(), json.optDouble("y", -1.0).toFloat())
                JSONObject().put("ok", ok).toString()
            }
            "/swipe" -> {
                val ok = swipe(
                    json.optDouble("x1").toFloat(),
                    json.optDouble("y1").toFloat(),
                    json.optDouble("x2").toFloat(),
                    json.optDouble("y2").toFloat(),
                    json.optLong("durationMs", 300L)
                )
                JSONObject().put("ok", ok).toString()
            }
            "/type" -> JSONObject().put("ok", typeText(json.optString("text"))).toString()
            "/key" -> {
                val action = when (json.optString("key").uppercase()) {
                    "BACK" -> GLOBAL_ACTION_BACK
                    "HOME" -> GLOBAL_ACTION_HOME
                    "RECENTS" -> GLOBAL_ACTION_RECENTS
                    else -> -1
                }
                val ok = if (action >= 0) performGlobalAction(action) else false
                JSONObject().put("ok", ok).toString()
            }
            else -> JSONObject().put("ok", false).put("error", "unknown path: $path").toString()
        }
    }

    private fun dumpUi(): JSONArray {
        val arr = JSONArray()
        val root = rootInActiveWindow ?: return arr
        fun walk(node: AccessibilityNodeInfo) {
            val txt = node.text?.toString().orEmpty().trim()
            val desc = node.contentDescription?.toString().orEmpty().trim()
            if (txt.isNotEmpty() || desc.isNotEmpty() || node.isClickable || node.isEditable) {
                val r = Rect()
                node.getBoundsInScreen(r)
                arr.put(
                    JSONObject()
                        .put("text", txt)
                        .put("desc", desc)
                        .put("clickable", node.isClickable)
                        .put("editable", node.isEditable)
                        .put("cx", r.centerX())
                        .put("cy", r.centerY())
                )
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { walk(it) }
            }
        }
        walk(root)
        return arr
    }

    private fun tapByText(target: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val matches = root.findAccessibilityNodeInfosByText(target).orEmpty()
        for (node in matches) {
            var cur: AccessibilityNodeInfo? = node
            while (cur != null) {
                if (cur.isClickable) {
                    return cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
                cur = cur.parent
            }
            val r = Rect()
            node.getBoundsInScreen(r)
            if (tapXY(r.centerX().toFloat(), r.centerY().toFloat())) return true
        }
        return false
    }

    private fun tapXY(x: Float, y: Float): Boolean {
        if (x < 0f || y < 0f) return false
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 60L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(50L, 2000L)))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun typeText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        return focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    companion object {
        const val PORT = 8766
        @Volatile var instance: MbtAAccessibilityService? = null
        fun isRunning(): Boolean = instance != null
    }
}

/** 화면 조작 요청 본문 한도 (머리의 Content-Length 를 그대로 믿고 큰 배열을 만들지 않게) */
private const val MAX_BODY_BYTES = 4 * 1024 * 1024

/** HTTP 머리 한 줄 (CRLF·LF 제거). 스트림이 끝났으면 null */
internal fun readHttpLine(input: InputStream): String? {
    val buf = ByteArrayOutputStream()
    while (true) {
        val b = input.read()
        if (b < 0) {
            if (buf.size() == 0) return null
            break
        }
        if (b == '\n'.code) break
        buf.write(b)
    }
    val bytes = buf.toByteArray()
    val end = if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) bytes.size - 1 else bytes.size
    return String(bytes, 0, end, Charsets.UTF_8)
}

/** 본문 length 바이트를 읽어 UTF-8 로 풂 (스트림이 먼저 끝나면 읽은 만큼) */
internal fun readHttpBody(input: InputStream, length: Int): String {
    val buf = ByteArray(length)
    var read = 0
    while (read < length) {
        val r = input.read(buf, read, length - read)
        if (r < 0) break
        read += r
    }
    return String(buf, 0, read, Charsets.UTF_8)
}
