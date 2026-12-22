package com.mbta.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelWithEffortTest {
    private val agy = listOf(
        "Gemini 4 Neon (Low)", "Gemini 4 Neon (Medium)", "Gemini 4 Neon (High)",
        "Claude Sonnet 5.5 (Medium)", "Claude Opus 5.5 (Medium)"
    )

    private val agyCli = listOf(
        "gemini-4-neon-high",
        "gemini-4-neon-xhigh",
        "gemini-4-neon-medium",
        "gemini-4-neon-low",
        "gemini-4-carbon-medium",
        "gemini-4-carbon-high",
        "gemini-4-carbon-low",
        "gemini-pro-orchestrator-neon",
        "gemini-pro-orchestrator",
        "claude-opus-5-5-low",
        "claude-opus-5-5-medium",
        "claude-opus-5-5-high"
    )

    private val agyConn = AiConnection(
        id = "agy",
        name = "Antigravity",
        kind = ConnectionKind.REMOTE_CONTROL,
        endpointUrl = "http://127.0.0.1:8765/agy"
    )

    @Test
    fun appliesEffortToVariantName() {
        assertEquals("Gemini 4 Neon (High)", modelWithEffort("Gemini 4 Neon", "High", agy))
        assertEquals("Gemini 4 Neon (Low)", modelWithEffort("Gemini 4 Neon", "low", agy))
    }

    @Test
    fun keepsModelWhenAlreadyHasEffortOrNoVariant() {
        assertEquals("Gemini 4 Neon (Medium)", modelWithEffort("Gemini 4 Neon (Medium)", "High", agy))
        assertEquals("claude-opus-4-6", modelWithEffort("claude-opus-4-6", "high", listOf("sonnet", "opus")))
        assertEquals("Gemini 4 Neon", modelWithEffort("Gemini 4 Neon", "", agy))
    }

    @Test
    fun noVariantForEffortKeepsOriginal() {
        assertEquals("Claude Opus 5.5", modelWithEffort("Claude Opus 5.5", "High", agy))
    }

    @Test
    fun collapsesHyphenEffortVariantsIntoUniqueBaseModels() {
        val collapsed = collapseEffortVariantModels(agyCli)
        assertEquals(
            listOf(
                "gemini-4-neon",
                "gemini-4-carbon",
                "gemini-pro-orchestrator-neon",
                "gemini-pro-orchestrator",
                "claude-opus-5-5"
            ),
            collapsed
        )
    }

    @Test
    fun doesNotStripSingleHyphenModelWithoutVariants() {
        val list = listOf("claude-opus-5-6", "custom-model-max")
        assertEquals(list, collapseEffortVariantModels(list))
    }

    @Test
    fun availableEffortsForAntigravityCliVariants() {
        assertEquals(
            listOf("low", "medium", "high", "xhigh"),
            availableEffortsFor(agyConn, "gemini-4-neon", agyCli)
        )
        assertEquals(
            listOf("low", "medium", "high", "xhigh"),
            availableEffortsFor(agyConn, "gemini-4-neon-medium", agyCli)
        )
        assertEquals(
            listOf("low", "medium", "high"),
            availableEffortsFor(agyConn, "gemini-4-carbon", agyCli)
        )
        assertTrue(availableEffortsFor(agyConn, "gemini-pro-orchestrator-neon", agyCli).isEmpty())
    }

    @Test
    fun modelWithEffortResolvesAntigravityHyphenVariants() {
        assertEquals("gemini-4-neon-high", modelWithEffort("gemini-4-neon", "high", agyCli))
        assertEquals("gemini-4-neon-xhigh", modelWithEffort("gemini-4-neon", "xhigh", agyCli))
        assertEquals("gemini-4-neon-medium", modelWithEffort("gemini-4-neon", "", agyCli))
        assertEquals("gemini-4-neon-high", modelWithEffort("gemini-4-neon-medium", "high", agyCli))
        assertEquals("gemini-4-neon-medium", modelWithEffort("gemini-4-neon-medium", "", agyCli))
        assertEquals("gemini-4-carbon-high", modelWithEffort("gemini-4-carbon", "xhigh", agyCli))
        assertEquals("gemini-pro-orchestrator-neon", modelWithEffort("gemini-pro-orchestrator-neon", "high", agyCli))
    }
}
