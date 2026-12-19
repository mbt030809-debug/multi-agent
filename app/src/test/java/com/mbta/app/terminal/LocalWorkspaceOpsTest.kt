package com.mbta.app.terminal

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
}
