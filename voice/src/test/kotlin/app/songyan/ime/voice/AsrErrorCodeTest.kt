package app.songyan.ime.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class AsrErrorCodeTest {
    @Test
    fun mapsAllSevenNativeSymErrorCodes() {
        val expected =
            mapOf(
                -1 to AsrErrorCode.SYM_INVALID,
                -2 to AsrErrorCode.SYM_IO,
                -3 to AsrErrorCode.SYM_FORMAT,
                -4 to AsrErrorCode.SYM_LIMIT,
                -5 to AsrErrorCode.SYM_NO_AUDIO,
                -6 to AsrErrorCode.SYM_MEMORY,
                -7 to AsrErrorCode.SYM_CANCELLED,
            )
        assertEquals(7, AsrErrorCode.entries.size)
        for ((code, value) in expected) {
            assertEquals(value, AsrErrorCode.fromCode(code))
            assertEquals(code, value.code)
        }
    }

    @Test
    fun unknownStatusFallsBackToInvalid() {
        assertEquals(AsrErrorCode.SYM_INVALID, AsrErrorCode.fromCode(-99))
        assertEquals(AsrErrorCode.SYM_INVALID, AsrErrorCode.fromCode(0))
    }

    @Test
    fun exceptionPreservesTypedErrorCode() {
        val error = VoiceRecognitionException(AsrErrorCode.SYM_MEMORY)
        assertEquals(AsrErrorCode.SYM_MEMORY, error.error)
    }
}
