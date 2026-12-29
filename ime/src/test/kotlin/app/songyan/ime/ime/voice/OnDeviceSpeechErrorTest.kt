package app.songyan.ime.ime.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OnDeviceSpeechErrorTest {
    @Test
    fun definesAllSevenTypedErrorCauses() {
        assertEquals(
            setOf(
                OnDeviceSpeechError.INVALID,
                OnDeviceSpeechError.IO,
                OnDeviceSpeechError.FORMAT,
                OnDeviceSpeechError.LIMIT,
                OnDeviceSpeechError.NO_AUDIO,
                OnDeviceSpeechError.MEMORY,
                OnDeviceSpeechError.CANCELLED,
            ),
            OnDeviceSpeechError.entries.toSet(),
        )
    }

    @Test
    fun recoveryRetainsCauseAndOptionalDraft() {
        val withDraft = VoiceInputController.Recovery(message = "Not enough memory.", draft = "hello world")
        assertEquals("Not enough memory.", withDraft.message)
        assertEquals("hello world", withDraft.draft)

        val withoutDraft = VoiceInputController.Recovery(message = "No speech detected.", draft = null)
        assertNull(withoutDraft.draft)
    }
}
