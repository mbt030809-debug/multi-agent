package com.mbta.app.terminal

import android.content.Context
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.ExternalSessionItem
import com.mbta.app.model.MessageRole
import com.mbta.app.model.NotGitRepositoryException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * 브릿지 서버(127.0.0.1:8765) 없이 앱 프로세스에서 직접 수행하는
 * 로컬 파일시스템 · Git · 전역/프로젝트 지침 · 통합 스킬 · 플랜 파일 · CLI 세션 조회 유틸리티.
 */
object LocalWorkspaceOps {

    data class LocalDirList(
        val path: String,
        val parent: String,
        val dirs: List<String>,
        val error: String? = null
    )

    data class LocalGitStatus(
        val isGit: Boolean = false,
        val branch: String = "",
        val files: List<String> = emptyList(),
        val diff: String = "",
        val error: String? = null
    )

    data class LocalWorktree(
        val worktreePath: String,
        val branch: String,
        val baseCwd: String
    )

    data class LocalSkillEntry(
        val name: String,
        val description: String,
        val content: String
    )

    data class LocalCommandEntry(
        val command: String,
        val description: String,
        val isSkill: Boolean
    )

    data class LocalSessionHistory(
        val messages: List<ChatMessage>,
        val cliSessionId: String = "",
        /** 기록 파일을 끝까지 읽었는지. 파일이 없거나 읽다가 실패했으면 false */
        val complete: Boolean = false
    )

    fun homeDir(context: Context? = DirectCliClient.contextOrNull()): File {
        val dir = if (context != null) {
            TerminalBootstrap.homeDir(context)
        } else {
            File(System.getProperty("user.home") ?: "/data/data/com.termux/files/home")
        }
        if (!dir.exists()) runCatching { dir.mkdirs() }
        return dir
    }

    fun resolvePath(raw: String, home: File = homeDir()): File {
        val trimmed = raw.trim()
        return when {
            trimmed.isEmpty() || trimmed == "~" -> home
            trimmed.startsWith("~/") -> File(home, trimmed.removePrefix("~/"))
            trimmed.startsWith("/") -> File(trimmed)
            else -> File(home, trimmed)
        }
    }

    // -------------------------------------------------------------------------
    // 1. 디렉토리 탐색 / 생성 (순수 파일시스템 — 부트스트랩 전에도 동작)
    // -------------------------------------------------------------------------

    fun listDirs(path: String = "~", showHidden: Boolean = false, home: File = homeDir()): LocalDirList {
        val target = resolvePath(path, home)
        if (!target.exists()) {
            return LocalDirList(path = target.absolutePath, parent = target.parent.orEmpty(), dirs = emptyList(), error = "폴더를 찾을 수 없습니다: ${target.absolutePath}")
        }
        if (!target.isDirectory) {
            return LocalDirList(path = target.absolutePath, parent = target.parent.orEmpty(), dirs = emptyList(), error = "폴더가 아닙니다: ${target.absolutePath}")
        }
        val children = target.listFiles()
            ?: return LocalDirList(path = target.absolutePath, parent = target.parent.orEmpty(), dirs = emptyList(), error = "폴더 읽기 권한이 없습니다 (내장 터미널에서 저장소 권한을 허용해 주세요)")
        val dirs = children
            .filter { it.isDirectory && (showHidden || !it.name.startsWith(".")) }
            .map { it.name }
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
        return LocalDirList(
            path = target.absolutePath,
            parent = target.parent.orEmpty(),
            dirs = dirs
        )
    }

    fun createDir(parent: String, name: String, home: File = homeDir()): Result<String> {
        val clean = name.trim()
        if (clean.isEmpty() || clean.contains('/') || clean == "." || clean == "..") {
            return Result.failure(IllegalArgumentException("올바르지 않은 폴더 이름입니다: $clean"))
        }
        val parentDir = resolvePath(parent, home)
        if (!parentDir.exists() && !parentDir.mkdirs()) {
            return Result.failure(IllegalStateException("상위 폴더를 만들 수 없습니다: ${parentDir.absolutePath}"))
        }
        val target = File(parentDir, clean)
        if (target.exists()) {
            return if (target.isDirectory) Result.success(target.absolutePath)
            else Result.failure(IllegalStateException("같은 이름의 파일이 이미 있습니다"))
        }
        return if (target.mkdirs()) Result.success(target.absolutePath)
        else Result.failure(IllegalStateException("폴더 생성 실패: ${target.absolutePath}"))
    }

    // -------------------------------------------------------------------------
    // 2. Git 직접 실행 (내장 $PREFIX/bin/git 사용)
    // -------------------------------------------------------------------------

    private fun runGit(cwd: File, vararg args: String, timeoutSec: Long = 60L): Pair<Int, String> {
        val ctx = DirectCliClient.contextOrNull()
        val gitBin = DirectCliClient.findBinary("git")?.absolutePath ?: "git"
        val cmd = mutableListOf(gitBin)
        cmd.addAll(args)
        return try {
            val pb = ProcessBuilder(cmd)
            if (cwd.isDirectory) pb.directory(cwd)
            pb.redirectErrorStream(true)
            if (ctx != null) {
                val env = pb.environment()
                env.putAll(TerminalBootstrap.buildEnvironmentMap(ctx))
                val home = TerminalBootstrap.homeDir(ctx).absolutePath
                env["PATH"] = "${env["PATH"]}:$home/.local/bin:$home/bin"
            }
            val proc = pb.start()
            val output = proc.inputStream.bufferedReader(Charsets.UTF_8).readText()
            val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return -1 to "git 명령 시간 초과 (${timeoutSec}초)"
            }
            proc.exitValue() to output.trim()
        } catch (e: Exception) {
            -1 to "git 실행 실패 (내장 터미널에서 pkg install git 필요): ${e.message ?: "알 수 없는 오류"}"
        }
    }

    fun fetchGitStatus(cwd: String): LocalGitStatus {
        val dir = resolvePath(cwd)
        if (!dir.isDirectory) return LocalGitStatus(isGit = false, error = "폴더가 존재하지 않습니다")
        val (checkCode, checkOut) = runGit(dir, "rev-parse", "--is-inside-work-tree", timeoutSec = 15L)
        if (checkCode != 0 || !checkOut.contains("true")) {
            return LocalGitStatus(isGit = false)
        }
        val (_, branch) = runGit(dir, "rev-parse", "--abbrev-ref", "HEAD", timeoutSec = 15L)
        val (_, statusOut) = runGit(dir, "status", "--short", timeoutSec = 15L)
        val files = statusOut.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
        val (_, diffOut) = runGit(dir, "diff", "--stat", timeoutSec = 20L)
        return LocalGitStatus(
            isGit = true,
            branch = branch.ifBlank { "HEAD" },
            files = files,
            diff = diffOut.take(12_000)
        )
    }

    fun createWorktreeInfo(cwd: String, name: String): LocalWorktree? {
        val baseDir = resolvePath(cwd)
        if (!baseDir.isDirectory) return null
        val (checkCode, checkOut) = runGit(baseDir, "rev-parse", "--show-toplevel", timeoutSec = 15L)
        if (checkCode != 0 || checkOut.isBlank()) return null
        val repoRoot = File(checkOut.lines().first().trim())
        val slug = name.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9_-]+"), "-")
            .trim('-')
            .ifBlank { "wt-${System.currentTimeMillis() % 100000}" }
        val suffix = (System.currentTimeMillis() % 10000).toString()
        val branch = "mbta/$slug-$suffix"
        val wtRoot = File(repoRoot.parentFile ?: homeDir(), ".mbta-worktrees")
        wtRoot.mkdirs()
        val wtDir = File(wtRoot, "${repoRoot.name}-$slug-$suffix")
        val (code, _) = runGit(repoRoot, "worktree", "add", "-b", branch, wtDir.absolutePath, timeoutSec = 60L)
        if (code != 0) return null
        return LocalWorktree(
            worktreePath = wtDir.absolutePath,
            branch = branch,
            baseCwd = repoRoot.absolutePath
        )
    }

    fun mergeWorktree(baseCwd: String, worktreePath: String, branch: String, removeAfter: Boolean = true): Pair<Boolean, String> {
        val baseDir = resolvePath(baseCwd)
        val wtDir = resolvePath(worktreePath)
        if (!baseDir.isDirectory) return false to "기본 저장소 폴더를 찾을 수 없습니다"
        if (wtDir.isDirectory) {
            val (_, dirty) = runGit(wtDir, "status", "--porcelain", timeoutSec = 15L)
            if (dirty.isNotBlank()) {
                runGit(wtDir, "add", "-A", timeoutSec = 30L)
                runGit(wtDir, "commit", "-m", "wip: merge $branch", timeoutSec = 30L)
            }
        }
        val (mergeCode, mergeOut) = runGit(baseDir, "merge", "--no-edit", branch, timeoutSec = 120L)
        if (mergeCode != 0) {
            return false to (mergeOut.ifBlank { "git merge 실패" })
        }
        if (removeAfter) {
            if (worktreePath.isNotBlank()) {
                runGit(baseDir, "worktree", "remove", "--force", worktreePath, timeoutSec = 30L)
                runGit(baseDir, "worktree", "prune", timeoutSec = 15L)
            }
            if (branch.isNotBlank()) {
                runGit(baseDir, "branch", "-d", branch, timeoutSec = 15L)
            }
        }
        return true to (mergeOut.ifBlank { "병합 완료" })
    }

    fun commit(cwd: String, message: String): Pair<Boolean, String> {
        val dir = resolvePath(cwd)
        if (!dir.isDirectory) return false to "폴더를 찾을 수 없습니다"
        val (addCode, addOut) = runGit(dir, "add", "-A", timeoutSec = 30L)
        if (addCode != 0) return false to addOut.ifBlank { "git add 실패" }
        val (commitCode, commitOut) = runGit(dir, "commit", "-m", message, timeoutSec = 60L)
        return (commitCode == 0) to commitOut.ifBlank { if (commitCode == 0) "커밋 완료" else "커밋 실패" }
    }

    fun push(cwd: String): Pair<Boolean, String> {
        val dir = resolvePath(cwd)
        if (!dir.isDirectory) return false to "폴더를 찾을 수 없습니다"
        val (code, out) = runGit(dir, "push", timeoutSec = 180L)
        return (code == 0) to out.ifBlank { if (code == 0) "푸시 완료" else "푸시 실패" }
    }

    fun fetchGitDiffNames(cwd: String, baseRef: String = "HEAD"): Result<List<String>> {
        val dir = resolvePath(cwd)
        if (!dir.isDirectory) return Result.failure(IllegalStateException("폴더를 찾을 수 없습니다"))
        // git 오류와 구분: 위쪽 어디에도 .git 이 없을 때만 저장소가 아닌 것으로 봄
        if (generateSequence(dir.canonicalFile) { it.parentFile }.none { File(it, ".git").exists() }) {
            return Result.failure(NotGitRepositoryException())
        }
        // 커밋이 아직 없는 저장소는 HEAD 가 없으므로 빈 트리를 기준으로 함
        val base = if (baseRef == "HEAD" && runGit(dir, "rev-parse", "--verify", "-q", "HEAD", timeoutSec = 15L).first != 0) {
            runGit(dir, "hash-object", "-t", "tree", "/dev/null", timeoutSec = 15L).second
        } else baseRef
        val (diffCode, diffOut) = runGit(dir, "-c", "core.quotePath=false", "diff", "--name-only", base, timeoutSec = 30L)
        if (diffCode != 0) return Result.failure(IllegalStateException(diffOut.ifBlank { "git diff 실패" }))
        val (_, untrackedOut) = runGit(dir, "-c", "core.quotePath=false", "ls-files", "--others", "--exclude-standard", timeoutSec = 20L)
        val merged = linkedSetOf<String>()
        diffOut.lines().map { it.trim() }.filter { it.isNotBlank() }.forEach { merged.add(it) }
        untrackedOut.lines().map { it.trim() }.filter { it.isNotBlank() }.forEach { merged.add(it) }
        return Result.success(merged.toList())
    }

    /**
     * 변경 파일의 내용 해시. diff 는 저장소 루트 기준, 미추적 목록은 [cwd] 기준 경로라 두 곳을 모두 봄.
     * 폴더(서브모듈 등)나 읽지 못한 파일은 빈 값
     */
    fun fetchGitFileHashes(cwd: String, files: Collection<String>): Map<String, String> {
        val dir = resolvePath(cwd)
        val (code, top) = runGit(dir, "rev-parse", "--show-toplevel", timeoutSec = 15L)
        val root = if (code == 0) File(top) else dir
        fun hash(f: File): String? = when {
            !f.exists() -> "-"
            !f.isFile -> null
            else -> runCatching {
                val md = java.security.MessageDigest.getInstance("SHA-256")
                f.inputStream().use { input ->
                    val buf = ByteArray(65536)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        md.update(buf, 0, n)
                    }
                }
                md.digest().joinToString("") { "%02x".format(it) } + if (f.canExecute()) "x" else ""
            }.getOrNull()
        }
        return files.associateWith { path ->
            val a = hash(File(root, path))
            val b = hash(File(dir, path))
            if (a == null || b == null) "" else "$a|$b"
        }
    }

    // -------------------------------------------------------------------------
    // 3. 프로젝트·전역 지침 (CLAUDE.md · GEMINI.md)
    // -------------------------------------------------------------------------

    fun fetchProjectRules(cwd: String, home: File = homeDir()): String {
        if (cwd.isBlank()) return ""
        val dir = resolvePath(cwd, home)
        if (!dir.isDirectory) return ""
        val candidates = listOf("CLAUDE.md", "AGENTS.md", "GEMINI.md", ".claude/CLAUDE.md")
        for (rel in candidates) {
            val f = File(dir, rel)
            if (f.isFile) {
                return runCatching { f.readText(Charsets.UTF_8).take(24_000) }.getOrDefault("")
            }
        }
        return ""
    }

    fun fetchGlobalRules(home: File = homeDir()): String {
        val claudeFile = File(home, ".claude/CLAUDE.md")
        val geminiFile = File(home, ".gemini/GEMINI.md")
        val existing = listOf(claudeFile, geminiFile).filter { it.isFile }
        if (existing.isEmpty()) return ""
        val latest = existing.maxByOrNull { it.lastModified() } ?: return ""
        return runCatching { latest.readText(Charsets.UTF_8) }.getOrDefault("")
    }

    fun saveGlobalRules(rules: String, home: File = homeDir()): Boolean {
        return runCatching {
            val targets = listOf(
                File(home, ".claude/CLAUDE.md"),
                File(home, ".gemini/GEMINI.md")
            )
            targets.forEach { file ->
                file.parentFile?.mkdirs()
                file.writeText(rules, Charsets.UTF_8)
            }
            true
        }.getOrDefault(false)
    }

    // -------------------------------------------------------------------------
    // 4. 통합 스킬 & 슬래시 명령 (~/.claude/skills, ~/.gemini/config/skills)
    // -------------------------------------------------------------------------

    internal fun parseSkillMarkdown(defaultName: String, raw: String): LocalSkillEntry {
        var name = defaultName
        var description = ""
        var body = raw
        val normalized = raw.replace("\r\n", "\n")
        if (normalized.startsWith("---\n")) {
            val endIdx = normalized.indexOf("\n---\n", startIndex = 4)
            if (endIdx > 0) {
                val fm = normalized.substring(4, endIdx)
                body = normalized.substring(endIdx + 5).trimStart('\n')
                for (line in fm.lines()) {
                    val idx = line.indexOf(':')
                    if (idx <= 0) continue
                    val key = line.substring(0, idx).trim().lowercase(Locale.US)
                    val value = line.substring(idx + 1).trim().trim('"', '\'')
                    when (key) {
                        "name" -> if (value.isNotBlank()) name = value
                        "description" -> if (value.isNotBlank()) description = value
                    }
                }
            }
        }
        if (description.isBlank()) {
            description = body.lines().firstOrNull { it.trim().isNotBlank() && !it.trim().startsWith("#") }?.trim().orEmpty().take(120)
        }
        return LocalSkillEntry(name = name, description = description, content = body.trim())
    }

    fun fetchGlobalSkills(home: File = homeDir()): List<LocalSkillEntry> {
        val skillsDir = File(home, ".claude/skills")
        if (!skillsDir.isDirectory) return emptyList()
        val result = mutableListOf<LocalSkillEntry>()
        skillsDir.listFiles()?.sortedBy { it.name.lowercase(Locale.US) }?.forEach { entry ->
            when {
                entry.isDirectory -> {
                    val skillMd = File(entry, "SKILL.md")
                    if (skillMd.isFile) {
                        val raw = runCatching { skillMd.readText(Charsets.UTF_8) }.getOrDefault("")
                        result.add(parseSkillMarkdown(entry.name, raw))
                    }
                }
                entry.isFile && entry.name.endsWith(".md", ignoreCase = true) -> {
                    val base = entry.name.removeSuffix(".md")
                    val raw = runCatching { entry.readText(Charsets.UTF_8) }.getOrDefault("")
                    result.add(parseSkillMarkdown(base, raw))
                }
            }
        }
        return result
    }

    fun fetchGlobalSkill(name: String, home: File = homeDir()): LocalSkillEntry? {
        val clean = name.removePrefix("/").trim()
        if (clean.isEmpty()) return null
        return fetchGlobalSkills(home).firstOrNull { it.name.equals(clean, ignoreCase = true) }
    }

    fun saveGlobalSkill(name: String, description: String, content: String, home: File = homeDir()): Boolean {
        val clean = name.removePrefix("/").trim().replace(Regex("[^a-zA-Z0-9._가-힣-]"), "-")
        if (clean.isEmpty()) return false
        val safeDesc = description.replace("\n", " ").replace("\"", "'").trim()
        val markdown = buildString {
            append("---\n")
            append("name: ").append(clean).append('\n')
            if (safeDesc.isNotBlank()) append("description: \"").append(safeDesc).append("\"\n")
            append("---\n\n")
            append(content.trim()).append('\n')
        }
        return runCatching {
            val claudeSkill = File(home, ".claude/skills/$clean/SKILL.md")
            claudeSkill.parentFile?.mkdirs()
            claudeSkill.writeText(markdown, Charsets.UTF_8)
            val geminiSkill = File(home, ".gemini/config/skills/$clean/SKILL.md")
            geminiSkill.parentFile?.mkdirs()
            geminiSkill.writeText(markdown, Charsets.UTF_8)
            true
        }.getOrDefault(false)
    }

    fun deleteGlobalSkill(name: String, home: File = homeDir()): Boolean {
        val clean = name.removePrefix("/").trim()
        if (clean.isEmpty() || clean.contains('/') || clean.contains("..")) return false
        return runCatching {
            val trash = File(home, ".trash")
            trash.mkdirs()
            val ts = System.currentTimeMillis()
            val claudeDir = File(home, ".claude/skills/$clean")
            val claudeFile = File(home, ".claude/skills/$clean.md")
            var removed = false
            if (claudeDir.exists()) {
                removed = claudeDir.renameTo(File(trash, "$clean-$ts")) || claudeDir.deleteRecursively()
            } else if (claudeFile.exists()) {
                removed = claudeFile.renameTo(File(trash, "$clean-$ts.md")) || claudeFile.delete()
            }
            val geminiDir = File(home, ".gemini/config/skills/$clean")
            if (geminiDir.exists()) geminiDir.deleteRecursively()
            removed
        }.getOrDefault(false)
    }

    private fun scanSkillsDir(dir: File, out: LinkedHashMap<String, LocalCommandEntry>) {
        if (!dir.isDirectory) return
        dir.listFiles()?.sortedBy { it.name.lowercase(Locale.US) }?.forEach { entry ->
            when {
                entry.isDirectory -> {
                    val md = File(entry, "SKILL.md")
                    if (md.isFile) {
                        val parsed = parseSkillMarkdown(entry.name, runCatching { md.readText(Charsets.UTF_8) }.getOrDefault(""))
                        val cmd = "/${parsed.name.removePrefix("/")}"
                        out.putIfAbsent(cmd, LocalCommandEntry(cmd, parsed.description, isSkill = true))
                    }
                }
                entry.isFile && entry.name.endsWith(".md", ignoreCase = true) && !entry.name.equals("README.md", ignoreCase = true) -> {
                    val base = entry.name.removeSuffix(".md")
                    val parsed = parseSkillMarkdown(base, runCatching { entry.readText(Charsets.UTF_8) }.getOrDefault(""))
                    val cmd = "/${parsed.name.removePrefix("/")}"
                    out.putIfAbsent(cmd, LocalCommandEntry(cmd, parsed.description, isSkill = true))
                }
            }
        }
    }

    private fun scanCommandsDir(dir: File, out: LinkedHashMap<String, LocalCommandEntry>, prefix: String = "", depth: Int = 0) {
        if (!dir.isDirectory || depth > 3) return
        dir.listFiles()?.sortedBy { it.name.lowercase(Locale.US) }?.forEach { entry ->
            when {
                entry.isDirectory && !entry.name.startsWith(".") -> {
                    val nextPrefix = if (prefix.isBlank()) entry.name else "$prefix:${entry.name}"
                    scanCommandsDir(entry, out, nextPrefix, depth + 1)
                }
                entry.isFile && entry.name.endsWith(".md", ignoreCase = true) -> {
                    val base = entry.name.removeSuffix(".md")
                    val raw = runCatching { entry.readText(Charsets.UTF_8) }.getOrDefault("")
                    val parsed = parseSkillMarkdown(base, raw)
                    val fullName = if (prefix.isBlank()) base else "$prefix:$base"
                    val cmd = "/$fullName"
                    out.putIfAbsent(cmd, LocalCommandEntry(cmd, parsed.description.take(100), isSkill = false))
                }
            }
        }
    }

    private fun scanPluginRoots(root: File, out: LinkedHashMap<String, LocalCommandEntry>, depth: Int = 0) {
        if (!root.isDirectory || depth > 5) return
        root.listFiles()?.sortedBy { it.name.lowercase(Locale.US) }?.forEach { entry ->
            if (!entry.isDirectory) return@forEach
            val n = entry.name
            if (n == ".git" || n == "node_modules" || n == ".trash") return@forEach
            when (n) {
                "skills" -> scanSkillsDir(entry, out)
                "commands" -> scanCommandsDir(entry, out)
                else -> scanPluginRoots(entry, out, depth + 1)
            }
        }
    }

    fun fetchCommands(cwd: String = "", home: File = homeDir()): List<LocalCommandEntry> {
        val out = linkedMapOf<String, LocalCommandEntry>()
        // 프로젝트 로컬 스킬·커맨드 우선
        if (cwd.isNotBlank()) {
            val dir = resolvePath(cwd, home)
            scanSkillsDir(File(dir, ".claude/skills"), out)
            scanCommandsDir(File(dir, ".claude/commands"), out)
            scanSkillsDir(File(dir, ".agents/skills"), out)
            scanSkillsDir(File(dir, ".gemini/skills"), out)
            scanSkillsDir(File(dir, ".opencode/skills"), out)
            scanCommandsDir(File(dir, ".opencode/commands"), out)
        }
        // 전역 스킬·커맨드 (~/.claude, ~/.gemini, ~/.agents, ~/.config/opencode, 플러그인)
        for (skill in fetchGlobalSkills(home)) {
            val cmd = "/${skill.name.removePrefix("/")}"
            out.putIfAbsent(cmd, LocalCommandEntry(cmd, skill.description, isSkill = true))
        }
        scanCommandsDir(File(home, ".claude/commands"), out)
        scanSkillsDir(File(home, ".gemini/config/skills"), out)
        scanSkillsDir(File(home, ".gemini/skills"), out)
        scanSkillsDir(File(home, ".agents/skills"), out)
        scanSkillsDir(File(home, ".config/opencode/skills"), out)
        scanCommandsDir(File(home, ".config/opencode/commands"), out)
        scanPluginRoots(File(home, ".claude/plugins/cache"), out)
        scanPluginRoots(File(home, ".claude/plugins/marketplaces"), out)
        // 앱에서 직접 지원하는 CLI 모델 전환 명령
        out.putIfAbsent("/model", LocalCommandEntry("/model", "현재 모델 확인·변경 (예: /model opus, /model sonnet)", isSkill = false))
        return out.values.toList()
    }

    // -------------------------------------------------------------------------
    // 5. 플랜 파일 (.mbta/plans/<planId>.md)
    // -------------------------------------------------------------------------

    fun writePlanFile(workDir: String, planId: String, content: String, home: File = homeDir()): String? {
        if (workDir.isBlank() || planId.isBlank()) return null
        val safeId = planId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return runCatching {
            val dir = File(resolvePath(workDir, home), ".mbta/plans")
            dir.mkdirs()
            val file = File(dir, "$safeId.md")
            file.writeText(content, Charsets.UTF_8)
            file.absolutePath
        }.getOrNull()
    }

    fun appendPlanFile(workDir: String, planId: String, heading: String, bodyText: String, home: File = homeDir()): Boolean {
        if (workDir.isBlank() || planId.isBlank()) return false
        val safeId = planId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return runCatching {
            val dir = File(resolvePath(workDir, home), ".mbta/plans")
            dir.mkdirs()
            val file = File(dir, "$safeId.md")
            val chunk = buildString {
                if (file.exists() && file.length() > 0) append("\n\n")
                if (heading.isNotBlank()) append("## ").append(heading.trim()).append("\n\n")
                append(bodyText.trim()).append('\n')
            }
            file.appendText(chunk, Charsets.UTF_8)
            true
        }.getOrDefault(false)
    }

    // -------------------------------------------------------------------------
    // 6. Claude Code 로컬 세션 목록 · 메시지 직접 읽기 (~/.claude/projects/*/*.jsonl)
    // -------------------------------------------------------------------------

    fun fetchLocalSessions(kind: String, home: File = homeDir()): List<ExternalSessionItem> {
        if (!kind.equals("claude", ignoreCase = true)) return emptyList()
        val projectsDir = File(home, ".claude/projects")
        if (!projectsDir.isDirectory) return emptyList()
        val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        val items = mutableListOf<ExternalSessionItem>()
        projectsDir.walkTopDown().maxDepth(3)
            .filter { it.isFile && it.name.endsWith(".jsonl") && !it.name.startsWith("agent-") }
            .sortedByDescending { it.lastModified() }
            .take(40)
            .forEach { file ->
                val sid = file.name.removeSuffix(".jsonl")
                val title = extractFirstUserPrompt(file) ?: sid.take(12)
                val ts = file.lastModified()
                items.add(
                    ExternalSessionItem(
                        id = sid,
                        title = title.take(60),
                        updatedAt = ts,
                        updatedLabel = fmt.format(Date(ts))
                    )
                )
            }
        return items
    }

    /** 대화 기록에 남은 작업 폴더. `--resume` 은 같은 폴더에서만 되므로 불러올 때 씀 */
    fun fetchLocalSessionCwd(sessionId: String, home: File = homeDir()): String {
        if (sessionId.isBlank()) return ""
        val target = File(home, ".claude/projects").listFiles()
            ?.map { File(it, "$sessionId.jsonl") }
            ?.firstOrNull { it.isFile }
            ?: return ""
        return runCatching {
            target.useLines(Charsets.UTF_8) { lines ->
                lines.mapNotNull { runCatching { JSONObject(it) }.getOrNull()?.optString("cwd") }
                    .firstOrNull { it.isNotBlank() }
            }
        }.getOrNull().orEmpty()
    }

    /** CLI 가 사용자 글 자리에 끼워 넣는 것 (명령·출력·알림) */
    private val injectedUserText = Regex("^<(command-|local-command-|bash-|task-notification|system-reminder|user-memory)")

    /** 기록 한 줄에서 화면에 보일 글. CLI 내부 글이면 빈 문자열 */
    private fun visibleText(obj: JSONObject): String {
        if (obj.optBoolean("isMeta") || obj.optBoolean("isSidechain")) return ""
        val text = extractContentText(obj.optJSONObject("message")?.opt("content")).trim()
        val injected = obj.optString("type") == "user" &&
            (text.startsWith("[Request interrupted by user") || injectedUserText.containsMatchIn(text))
        return if (injected) "" else text
    }

    /** 이 CLI 대화의 기록 파일. 없으면 null */
    fun transcriptFile(kind: String, sessionId: String, home: File = homeDir()): File? {
        if (sessionId.isBlank()) return null
        if (kind.equals("agy", ignoreCase = true)) {
            val logsDir = File(home, ".gemini/antigravity-cli/brain/$sessionId/.system_generated/logs")
            return File(logsDir, "transcript_full.jsonl").takeIf { it.isFile }
                ?: File(logsDir, "transcript.jsonl").takeIf { it.isFile }
        }
        if (!kind.equals("claude", ignoreCase = true)) return null
        val projectsDir = File(home, ".claude/projects")
        if (!projectsDir.isDirectory) return null
        // 기록은 보통 projects/<폴더>/<id>.jsonl 이라 그 자리부터 보고, 없을 때만 모든 파일을 훑음
        return projectsDir.listFiles()?.map { File(it, "$sessionId.jsonl") }?.firstOrNull { it.isFile }
            ?: projectsDir.walkTopDown().maxDepth(3).firstOrNull { it.isFile && it.name == "$sessionId.jsonl" }
    }

    fun fetchLocalSessionMessages(kind: String, sessionId: String, agentName: String, home: File = homeDir()): LocalSessionHistory {
        if (sessionId.isBlank()) {
            return LocalSessionHistory(emptyList())
        }
        if (kind.equals("agy", ignoreCase = true)) {
            val file = transcriptFile(kind, sessionId, home) ?: return LocalSessionHistory(emptyList())
            val parsed = runCatching {
                file.useLines(Charsets.UTF_8) { seq -> AgyStreamParser.parseTranscriptMessages(seq, agentName) }
            }
            val messages = parsed.getOrDefault(emptyList())
            CliPtyBridge.updateBackgroundTaskState(
                sessionId,
                com.mbta.app.model.isBackgroundProgressMessage(messages.lastOrNull())
            )
            return LocalSessionHistory(messages = messages, cliSessionId = sessionId, complete = parsed.isSuccess)
        }
        if (!kind.equals("claude", ignoreCase = true)) {
            return LocalSessionHistory(emptyList())
        }
        val target = transcriptFile(kind, sessionId, home) ?: return LocalSessionHistory(emptyList())
        val messages = mutableListOf<ChatMessage>()
        val pendingTools = mutableListOf<String>()
        var skipOrchTurn = false
        val parsed = runCatching {
            target.useLines(Charsets.UTF_8) { lines ->
                lines.forEach { line ->
                    val trimmed = line.trim()
                    if (!trimmed.startsWith("{")) return@forEach
                    val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return@forEach
                    val type = obj.optString("type")
                    if (type != "user" && type != "assistant") return@forEach
                    val text = visibleText(obj)
                    if (type == "user") {
                        pendingTools.clear()
                        if (text.isBlank()) return@forEach
                        // 오케 v2 내부 플래너 턴은 JSON 원문이므로 일반 채팅 로그 복원에서 제외
                        if (text.startsWith("너는 폴더 메인(오케 v2 플래너)이다.")) {
                            skipOrchTurn = true
                            return@forEach
                        }
                        skipOrchTurn = false
                        if (text.startsWith("[위키 조회 결과")) return@forEach
                        messages.add(
                            ChatMessage(
                                id = "${com.mbta.app.model.FROM_LOG_ID_PREFIX}${UUID.randomUUID()}",
                                role = MessageRole.USER,
                                content = text,
                                agentName = ""
                            )
                        )
                        return@forEach
                    }
                    if (skipOrchTurn) return@forEach
                    var hasToolUse = false
                    val contentArr = obj.optJSONObject("message")?.optJSONArray("content")
                    if (contentArr != null) {
                        for (i in 0 until contentArr.length()) {
                            val blk = contentArr.optJSONObject(i) ?: continue
                            if (blk.optString("type") == "tool_use") {
                                hasToolUse = true
                                val toolName = blk.optString("name")
                                if (toolName.isNotBlank()) pendingTools.add(toolName)
                            }
                        }
                    }
                    if (text.isBlank()) return@forEach
                    if (!hasToolUse) pendingTools.clear()
                    // 도구 사이에 나뉜 한 턴의 답은 말풍선 하나로 합침
                    val last = messages.lastOrNull()
                    if (last?.role == MessageRole.ASSISTANT) {
                        messages[messages.lastIndex] = last.copy(content = last.content + "\n\n" + text)
                        return@forEach
                    }
                    messages.add(
                        ChatMessage(
                            id = "${com.mbta.app.model.FROM_LOG_ID_PREFIX}${UUID.randomUUID()}",
                            role = MessageRole.ASSISTANT,
                            content = text,
                            agentName = agentName
                        )
                    )
                }
            }
        }
        if (pendingTools.isNotEmpty()) {
            messages.add(
                ChatMessage(
                    id = "${com.mbta.app.model.FROM_LOG_ID_PREFIX}${UUID.randomUUID()}",
                    role = MessageRole.ASSISTANT,
                    content = com.mbta.app.model.progressContent(pendingTools),
                    agentName = agentName
                )
            )
        }
        return LocalSessionHistory(messages = messages, cliSessionId = sessionId, complete = parsed.isSuccess)
    }

    private fun extractFirstUserPrompt(file: File): String? {
        return runCatching {
            file.useLines(Charsets.UTF_8) { lines ->
                for (line in lines.take(200)) {
                    val trimmed = line.trim()
                    if (!trimmed.startsWith("{")) continue
                    val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: continue
                    if (obj.optString("type") == "user") {
                        val text = visibleText(obj)
                        if (text.isNotBlank()) return@useLines text.lines().first().trim()
                    }
                }
                null
            }
        }.getOrNull()
    }

    private fun extractContentText(content: Any?): String = when (content) {
        is String -> content
        is JSONArray -> buildString {
            for (i in 0 until content.length()) {
                val block = content.optJSONObject(i) ?: continue
                if (block.optString("type") == "text") {
                    val t = block.optString("text")
                    if (t.isNotBlank()) {
                        if (isNotEmpty()) append('\n')
                        append(t)
                    }
                }
            }
        }
        else -> ""
    }
}
