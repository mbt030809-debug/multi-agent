package com.mbta.app.network

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalFileRulesTest {

    @Test
    fun resolve_allowsOutputsAndBlocksHiddenFiles() {
        val home = Files.createTempDirectory("home").toFile()
        val brain = ".gemini/antigravity-cli/brain/c1"
        val expected = linkedMapOf(
            "work/out.png" to true,
            "$brain/chart.png" to true,
            "$brain/.user_uploaded/photo.jpg" to true,
            "$brain/.system_generated/logs/media/a.png" to true,
            "$brain/.system_generated/logs/steps.json" to false,
            ".gemini/antigravity-cli/history.json" to false,
            ".claude/secret.json" to false,
            ".ssh/key.txt" to false,
            "work/run.sh" to false
        )
        try {
            expected.keys.forEach { File(home, it).apply { parentFile!!.mkdirs(); writeText("x") } }
            val actual = expected.keys.associateWith { LocalFileRules.resolve("~/$it", home, emptyList()) != null }
            assertEquals(expected.toMap(), actual)
            assertEquals(null, LocalFileRules.resolve("/etc/hosts", home, emptyList()))
        } finally {
            home.deleteRecursively()
        }
    }
}
