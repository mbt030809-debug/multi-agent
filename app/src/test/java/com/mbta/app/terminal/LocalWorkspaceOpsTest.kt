package com.mbta.app.terminal

import com.mbta.app.model.NotGitRepositoryException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalWorkspaceOpsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun listDirsAndCreateDirWorkLocally() {
        val home = tmp.root
        val created = LocalWorkspaceOps.createDir("~", "my-project", home = home)
        assertTrue(created.isSuccess)
        File(home, ".hidden").mkdirs()

        val normal = LocalWorkspaceOps.listDirs("~", showHidden = false, home = home)
        assertNull(normal.error)
        assertEquals(listOf("my-project"), normal.dirs)

        val withHidden = LocalWorkspaceOps.listDirs("~", showHidden = true, home = home)
        assertTrue(withHidden.dirs.contains(".hidden"))
        assertTrue(withHidden.dirs.contains("my-project"))
    }

    @Test
    fun globalRulesSyncToClaudeAndGeminiFiles() {
        val home = tmp.root
        assertTrue(LocalWorkspaceOps.saveGlobalRules("Always use Kotlin", home = home))
        assertEquals("Always use Kotlin", LocalWorkspaceOps.fetchGlobalRules(home = home))
        assertTrue(File(home, ".claude/CLAUDE.md").isFile)
        assertTrue(File(home, ".gemini/GEMINI.md").isFile)
    }

    @Test
    fun globalSkillsCrudAndFrontmatterParsingWork() {
        val home = tmp.root
        assertTrue(LocalWorkspaceOps.saveGlobalSkill("deploy", "Deploy helper", "Run tests first.", home = home))
        val skills = LocalWorkspaceOps.fetchGlobalSkills(home = home)
        assertEquals(1, skills.size)
        assertEquals("deploy", skills[0].name)
        assertEquals("Deploy helper", skills[0].description)
        assertEquals("Run tests first.", skills[0].content)

        val single = LocalWorkspaceOps.fetchGlobalSkill("/deploy", home = home)
        assertNotNull(single)
        assertEquals("deploy", single?.name)

        assertTrue(LocalWorkspaceOps.deleteGlobalSkill("deploy", home = home))
        assertTrue(LocalWorkspaceOps.fetchGlobalSkills(home = home).isEmpty())
    }

    @Test
    fun planFileWriteAndAppendWork() {
        val home = tmp.root
        val workDir = File(home, "repo").apply { mkdirs() }.absolutePath
        val path = LocalWorkspaceOps.writePlanFile(workDir, "plan-1", "# Plan", home = home)
        assertNotNull(path)
        assertTrue(LocalWorkspaceOps.appendPlanFile(workDir, "plan-1", "Result", "All passed", home = home))
        val content = File(path!!).readText(Charsets.UTF_8)
        assertTrue(content.contains("# Plan"))
        assertTrue(content.contains("## Result"))
        assertTrue(content.contains("All passed"))
    }

    @Test
    fun fetchCommandsScansGlobalProjectPluginSkillsAndCommands() {
        val home = tmp.root
        val proj = File(home, "proj").apply { mkdirs() }
        File(home, ".claude/commands").apply { mkdirs() }
            .let { File(it, "ship.md").writeText("Ship release") }
        File(proj, ".claude/skills/my-skill").apply { mkdirs() }
            .let { File(it, "SKILL.md").writeText("---\nname: my-skill\ndescription: Project skill\n---\nBody") }
        File(home, ".claude/plugins/cache/demo/skills/plug-skill").apply { mkdirs() }
            .let { File(it, "SKILL.md").writeText("---\nname: plug-skill\ndescription: Plugin skill\n---\nBody") }

        val cmds = LocalWorkspaceOps.fetchCommands(cwd = proj.absolutePath, home = home)
        val names = cmds.map { it.command }.toSet()
        assertTrue(names.contains("/ship"))
        assertTrue(names.contains("/my-skill"))
        assertTrue(names.contains("/plug-skill"))
        assertTrue(names.contains("/model"))
    }

    private fun git(dir: File, vararg args: String) {
        val p = ProcessBuilder(listOf("git") + args).directory(dir).redirectErrorStream(true).start()
        p.inputStream.readBytes()
        assertEquals(0, p.waitFor())
    }

    @Test
    fun diffNamesReportsNonGitFolderSeparately() {
        val result = LocalWorkspaceOps.fetchGitDiffNames(tmp.newFolder("plain").absolutePath)
        assertTrue(result.exceptionOrNull() is NotGitRepositoryException)
    }

    @Test
    fun brokenRepositoryIsNotTreatedAsNonGitFolder() {
        val repo = tmp.newFolder("broken")
        File(repo, ".git").writeText("gitdir: /nonexistent\n")
        val error = LocalWorkspaceOps.fetchGitDiffNames(repo.absolutePath).exceptionOrNull()
        assertNotNull(error)
        assertTrue(error !is NotGitRepositoryException)
    }

    @Test
    fun diffNamesAndHashesWorkBeforeFirstCommit() {
        val repo = tmp.newFolder("repo")
        git(repo, "init", "-q")
        File(repo, "staged.txt").writeText("a")
        File(repo, "새 파일.txt").writeText("b")
        git(repo, "add", "staged.txt")
        val names = LocalWorkspaceOps.fetchGitDiffNames(repo.absolutePath).getOrThrow()
        assertEquals(setOf("staged.txt", "새 파일.txt"), names.toSet())

        val before = LocalWorkspaceOps.fetchGitFileHashes(repo.absolutePath, names)
        File(repo, "staged.txt").writeText("changed")
        val after = LocalWorkspaceOps.fetchGitFileHashes(repo.absolutePath, names)
        assertTrue(before["staged.txt"] != after["staged.txt"])
        assertEquals(before["새 파일.txt"], after["새 파일.txt"])
    }

    private fun transcript(home: File, vararg lines: String) =
        File(home, ".claude/projects/-p/s1.jsonl").apply { parentFile!!.mkdirs(); writeText(lines.joinToString("\n") + "\n") }

    @Test
    fun importedSessionReportsRecordedWorkDir() {
        val home = tmp.newFolder("home-cwd")
        transcript(home, """{"type":"mode"}""", """{"type":"user","cwd":"/w/app","message":{"content":"안녕"}}""")
        assertEquals("/w/app", LocalWorkspaceOps.fetchLocalSessionCwd("s1", home))
        assertEquals("", LocalWorkspaceOps.fetchLocalSessionCwd("none", home))
    }

    @Test
    fun importedMessagesSkipCliInternalsAndMergeOneTurn() {
        val home = tmp.newFolder("home-msg")
        transcript(
            home,
            """{"type":"user","isMeta":true,"message":{"content":"Caveat"}}""",
            """{"type":"user","message":{"content":"<command-name>/model</command-name>"}}""",
            """{"type":"user","message":{"content":"<local-command-stdout>ok</local-command-stdout>"}}""",
            """{"type":"user","message":{"content":"<b> 태그가 뭐야"}}""",
            """{"type":"assistant","message":{"content":[{"type":"text","text":"찾아볼게요"}]}}""",
            """{"type":"user","message":{"content":[{"type":"tool_result","content":"x"}]}}""",
            """{"type":"assistant","isSidechain":true,"message":{"content":[{"type":"text","text":"서브"}]}}""",
            """{"type":"assistant","message":{"content":[{"type":"text","text":"굵게 표시"}]}}""",
            """{"type":"user","message":{"content":[{"type":"text","text":"[Request interrupted by user]"}]}}"""
        )
        val messages = LocalWorkspaceOps.fetchLocalSessionMessages("claude", "s1", "Claude", home).messages
        assertEquals(listOf("<b> 태그가 뭐야", "찾아볼게요\n\n굵게 표시"), messages.map { it.content })
        assertEquals("<b> 태그가 뭐야", LocalWorkspaceOps.fetchLocalSessions("claude", home).single().title)
    }

    @Test
    fun claudeHistorySkipsOrchV2PlannerTurns() {
        val home = tmp.newFolder("home-orch-skip")
        transcript(
            home,
            """{"type":"user","message":{"content":"일반 질문"}}""",
            """{"type":"assistant","message":{"content":[{"type":"text","text":"일반 답변"}]}}""",
            """{"type":"user","message":{"content":"너는 폴더 메인(오케 v2 플래너)이다. 사용자에게 말하는 주체는 너 하나다.\n\n[사용자] 버그 고쳐줘"}}""",
            """{"type":"assistant","message":{"content":[{"type":"text","text":"{\"say\":\"진행하겠습니다\",\"actions\":[{\"action\":\"start_task\"}]}"}]}}""",
            """{"type":"user","message":{"content":"후속 질문"}}""",
            """{"type":"assistant","message":{"content":[{"type":"text","text":"후속 답변"}]}}"""
        )
        val messages = LocalWorkspaceOps.fetchLocalSessionMessages("claude", "s1", "Claude", home).messages
        assertEquals(listOf("일반 질문", "일반 답변", "후속 질문", "후속 답변"), messages.map { it.content })
    }
}
