package com.mbta.app.webview

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachResultTest {
    @Test
    fun sendingPasteDropAloneIsFailure() {
        assertFalse(attachSucceeded("paste_drop_sent", previewShown = false, chooserTookFile = false))
        assertFalse(attachSucceeded("no_target", previewShown = false, chooserTookFile = false))
        assertFalse(attachSucceeded("err:TypeError", previewShown = false, chooserTookFile = false))
    }

    @Test
    fun succeedsWhenInputFilledOrPreviewShownOrChooserTookFile() {
        assertTrue(attachSucceeded("input_ok", previewShown = false, chooserTookFile = false))
        assertTrue(attachSucceeded("paste_drop_sent", previewShown = true, chooserTookFile = false))
        assertTrue(attachSucceeded("no_target", previewShown = false, chooserTookFile = true))
    }
}
