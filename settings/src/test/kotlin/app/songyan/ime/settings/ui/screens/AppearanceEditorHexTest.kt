package app.songyan.ime.settings.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppearanceEditorHexTest {
    @Test
    fun normalizesThreeSixAndEightDigitHexColors() {
        assertEquals("#AABBCC", normalizeHexInput("#abc"))
        assertEquals("#AABBCC", normalizeHexInput("abc"))
        assertEquals("#2A593F", normalizeHexInput(" 2a593f "))
        assertEquals("#2A593FCC", normalizeHexInput("#2a593fcc"))
    }

    @Test
    fun rejectsMalformedHexColors() {
        assertNull(normalizeHexInput(""))
        assertNull(normalizeHexInput("#12"))
        assertNull(normalizeHexInput("#12345"))
        assertNull(normalizeHexInput("#GGGGGG"))
    }
}
