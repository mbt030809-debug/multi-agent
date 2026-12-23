package com.mbta.app.terminal

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** 앱에 담아 둔 위키 도구(`scripts/mbta_wiki_cli.py`)를 내장 터미널의 python 으로 실행. 브리지 서버를 쓰지 않음 */
object WikiLocal {
    const val NEEDS_PYTHON = "위키를 쓰려면 내장 터미널에서 pkg install python 을 한 번 실행해 주세요."
    private val TOOLS = listOf("wiki_search", "wiki_read", "wiki_record")

    @Volatile
    private var installed: File? = null

    private fun python(ctx: Context): File = File(TerminalBootstrap.prefixDir(ctx), "bin/python3")

    /** 앱 자산의 도구를 앱 폴더에 풀어 둠 (앱을 켤 때마다 한 번) */
    @Synchronized
    private fun script(ctx: Context): File {
        installed?.let { if (it.isFile) return it }
        val dir = File(TerminalBootstrap.filesDir(ctx), "wiki-tool")
        fun copy(asset: String, target: File) {
            val children = ctx.assets.list(asset).orEmpty()
            if (children.isEmpty()) {
                target.parentFile?.mkdirs()
                ctx.assets.open(asset).use { input -> target.outputStream().use { input.copyTo(it) } }
            } else children.forEach { copy("$asset/$it", File(target, it)) }
        }
        copy("wiki", dir)
        return File(dir, "mbta_wiki_cli.py").also { installed = it }
    }

    /** 상태 코드와 JSON. 실행하지 못하면 0 과 `error` */
    fun run(ctx: Context, args: List<String>, stdin: String = ""): Pair<Int, JsonObject?> =
        run(ctx, args, stdin.toByteArray())

    fun run(ctx: Context, args: List<String>, stdin: ByteArray): Pair<Int, JsonObject?> {
        val py = python(ctx)
        if (!py.canExecute()) return 0 to error(NEEDS_PYTHON)
        return runCatching {
            val builder = ProcessBuilder(listOf(py.absolutePath, script(ctx).absolutePath) + args)
            builder.environment().putAll(TerminalBootstrap.buildEnvironmentMap(ctx))
            val errors = File(TerminalBootstrap.filesDir(ctx), "wiki-tool.err")
            builder.redirectError(errors)
            val process = builder.start()
            process.outputStream.use { it.write(stdin) }
            val output = process.inputStream.bufferedReader().readText()
            if (!process.waitFor(30, TimeUnit.SECONDS)) process.destroy()
            val code = output.substringBefore('\n').trim().toIntOrNull()
                ?: return@runCatching 0 to error(errors.readText().trim().lines().last().take(160))
            code to (Json.parseToJsonElement(output.substringAfter('\n')) as? JsonObject)
        }.getOrElse { 0 to error("위키를 실행하지 못했습니다: ${it.message}") }
    }

    private fun error(message: String) = buildJsonObject { put("error", JsonPrimitive(message)) }

    /** MCP 서버 인자. [source] 가 있으면 그 원문 경로를 모든 기록의 출처에 넣음 */
    fun serverArgs(script: String, source: String = ""): List<String> =
        listOf(script, "--wiki-mcp") + if (source.isBlank()) emptyList() else listOf("--source", source)

    /** Claude Code 에 위키 MCP 도구를 붙이는 인자. python 이 없으면 빈 목록 */
    fun claudeArgs(ctx: Context, source: String = ""): List<String> {
        val py = python(ctx)
        if (!py.canExecute()) return emptyList()
        val path = runCatching { script(ctx).absolutePath }.getOrNull() ?: return emptyList()
        val server = buildJsonObject {
            put("command", JsonPrimitive(py.absolutePath))
            put("args", JsonArray(serverArgs(path, source).map { JsonPrimitive(it) }))
        }
        val config = buildJsonObject { put("mcpServers", buildJsonObject { put("mbta_wiki", server) }) }
        return listOf("--mcp-config", config.toString(), "--allowedTools") + TOOLS.map { "mcp__mbta_wiki__$it" }
    }
}
