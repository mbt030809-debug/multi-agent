package com.mbta.app.webview

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiTaskModeTest {
    @Test
    fun newChatStartScreensAreRecognized() {
        assertTrue(GeminiTaskMode.isNewChatUrl("https://gemini.google.com"))
        assertTrue(GeminiTaskMode.isNewChatUrl("https://gemini.google.com/"))
        assertTrue(GeminiTaskMode.isNewChatUrl("https://gemini.google.com/app"))
        assertTrue(GeminiTaskMode.isNewChatUrl("https://gemini.google.com/app?hl=ko"))
        assertTrue(GeminiTaskMode.isNewChatUrl("https://gemini.google.com/u/1/app"))
    }

    @Test
    fun existingConversationsAndOtherPagesAreLeftAlone() {
        assertFalse(GeminiTaskMode.isNewChatUrl("https://gemini.google.com/app/1a2b3c4d5e"))
        assertFalse(GeminiTaskMode.isNewChatUrl("https://gemini.google.com/usage"))
        assertFalse(GeminiTaskMode.isNewChatUrl("https://claude.ai/new"))
        assertFalse(GeminiTaskMode.isNewChatUrl(null))
    }

    @Test
    fun scriptLooksForTheTaskToggleByNameOnly() {
        val js = GeminiTaskMode.clickScript("/*deep*/")
        assertTrue(js.contains("'태스크'"))
        assertTrue(js.contains("/*deep*/"))
    }
}
