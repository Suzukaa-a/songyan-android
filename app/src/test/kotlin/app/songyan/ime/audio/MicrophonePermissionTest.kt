package app.songyan.ime.audio

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The bounded wait the host implementation uses after starting the transparent activity. The answer
 * comes from [MicrophonePermission.publish] exactly as the activity delivers it; a request that never
 * gets an answer must return null instead of waiting forever (the system can refuse the activity).
 */
class MicrophonePermissionTest {
    @Test
    fun anAnsweredRequestResolvesTheWait() =
        runBlocking {
            MicrophonePermission.forgetPreviousOutcome()
            val wait = async(Dispatchers.Default) { MicrophonePermission.awaitOutcome(2_000) }
            delay(50)
            MicrophonePermission.publish(MicrophonePermission.Outcome.DENIED)
            assertEquals(MicrophonePermission.Outcome.DENIED, wait.await())
        }

    @Test
    fun aRequestWithoutAnAnswerTimesOut() =
        runBlocking {
            MicrophonePermission.forgetPreviousOutcome()
            assertNull(MicrophonePermission.awaitOutcome(100))
        }

    @Test
    fun anEarlierAnswerIsNotTakenForTheNextRequest() =
        runBlocking {
            MicrophonePermission.publish(MicrophonePermission.Outcome.GRANTED)
            MicrophonePermission.forgetPreviousOutcome()
            assertNull(MicrophonePermission.awaitOutcome(100))
        }

    @Test
    fun classifyOutcomeDistinguishesAllowRefuseBackOutEmptyAndBlocked() {
        assertEquals(
            MicrophonePermission.Outcome.GRANTED,
            MicrophonePermission.classifyOutcome(
                granted = true,
                rationaleBefore = false,
                rationaleAfter = false,
                lostWindowFocus = false,
            ),
        )
        // Interrupted or empty permission result (e.g., configuration change) must never be BLOCKED.
        assertEquals(
            MicrophonePermission.Outcome.DENIED,
            MicrophonePermission.classifyOutcome(
                granted = null,
                rationaleBefore = false,
                rationaleAfter = false,
                lostWindowFocus = false,
            ),
        )
        // First refusal sets rationale = true.
        assertEquals(
            MicrophonePermission.Outcome.DENIED,
            MicrophonePermission.classifyOutcome(
                granted = false,
                rationaleBefore = false,
                rationaleAfter = true,
                lostWindowFocus = true,
            ),
        )
        // Second refusal had rationaleBefore = true, so a dialog was shown.
        assertEquals(
            MicrophonePermission.Outcome.DENIED,
            MicrophonePermission.classifyOutcome(
                granted = false,
                rationaleBefore = true,
                rationaleAfter = false,
                lostWindowFocus = true,
            ),
        )
        // Backing out of the first dialog keeps rationale false before and after, but the dialog took focus.
        assertEquals(
            MicrophonePermission.Outcome.DENIED,
            MicrophonePermission.classifyOutcome(
                granted = false,
                rationaleBefore = false,
                rationaleAfter = false,
                lostWindowFocus = true,
            ),
        )
        // Permanently refused returns without showing a dialog, so the activity never lost window focus.
        assertEquals(
            MicrophonePermission.Outcome.BLOCKED,
            MicrophonePermission.classifyOutcome(
                granted = false,
                rationaleBefore = false,
                rationaleAfter = false,
                lostWindowFocus = false,
            ),
        )
    }
}
