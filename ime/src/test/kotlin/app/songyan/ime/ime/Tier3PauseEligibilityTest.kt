package app.songyan.ime.ime

import app.songyan.ime.candidate.AmbiguitySpellingPicker
import app.songyan.ime.keyboard.engine.AmbiguityLeadingOption
import app.songyan.ime.keyboard.engine.AmbiguityLockMode
import app.songyan.ime.keyboard.engine.AmbiguitySpellingsReport
import app.songyan.ime.keyboard.session.InputMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Tier3PauseEligibilityTest {
    @Test
    fun nativeImeBlocksTier3PauseTriggerEvenAfterBackspace() {
        assertFalse(
            shouldScheduleTier3PauseTrigger(
                afterBackspace = true,
                privateInput = false,
                suppressesLearning = false,
                asciiEditor = false,
                mode = InputMode.CHINESE,
                isAsciiMode = false,
                isComposing = true,
                rawInput = "niha",
                isNativeImeActive = true,
                supportsOnDemandTier3 = false,
            ),
        )
        assertFalse(
            shouldScheduleTier3PauseTrigger(
                afterBackspace = false,
                privateInput = false,
                suppressesLearning = false,
                asciiEditor = false,
                mode = InputMode.CHINESE,
                isAsciiMode = false,
                isComposing = true,
                rawInput = "nihao",
                isNativeImeActive = true,
                supportsOnDemandTier3 = true,
            ),
        )
    }

    @Test
    fun librimeAllowsTier3PauseTriggerOnComposingAndBackspace() {
        assertTrue(
            shouldScheduleTier3PauseTrigger(
                afterBackspace = false,
                privateInput = false,
                suppressesLearning = false,
                asciiEditor = false,
                mode = InputMode.CHINESE,
                isAsciiMode = false,
                isComposing = true,
                rawInput = "nihao",
                isNativeImeActive = false,
                supportsOnDemandTier3 = true,
            ),
        )
        assertTrue(
            shouldScheduleTier3PauseTrigger(
                afterBackspace = true,
                privateInput = false,
                suppressesLearning = false,
                asciiEditor = false,
                mode = InputMode.CHINESE,
                isAsciiMode = false,
                isComposing = true,
                rawInput = "niha",
                isNativeImeActive = false,
                supportsOnDemandTier3 = false,
            ),
        )
        assertFalse(
            shouldScheduleTier3PauseTrigger(
                afterBackspace = false,
                privateInput = false,
                suppressesLearning = false,
                asciiEditor = false,
                mode = InputMode.CHINESE,
                isAsciiMode = false,
                isComposing = true,
                rawInput = "nihao",
                isNativeImeActive = false,
                supportsOnDemandTier3 = false,
            ),
        )
    }

    @Test
    fun privateOrIdleOrEnglishSuppressesTier3Trigger() {
        assertFalse(
            shouldScheduleTier3PauseTrigger(
                afterBackspace = true,
                privateInput = true,
                suppressesLearning = false,
                asciiEditor = false,
                mode = InputMode.CHINESE,
                isAsciiMode = false,
                isComposing = true,
                rawInput = "niha",
                isNativeImeActive = false,
                supportsOnDemandTier3 = true,
            ),
        )
        assertFalse(
            shouldScheduleTier3PauseTrigger(
                afterBackspace = true,
                privateInput = false,
                suppressesLearning = true,
                asciiEditor = false,
                mode = InputMode.CHINESE,
                isAsciiMode = false,
                isComposing = true,
                rawInput = "niha",
                isNativeImeActive = false,
                supportsOnDemandTier3 = true,
            ),
        )
        assertFalse(
            shouldScheduleTier3PauseTrigger(
                afterBackspace = true,
                privateInput = false,
                suppressesLearning = false,
                asciiEditor = false,
                mode = InputMode.ENGLISH,
                isAsciiMode = false,
                isComposing = true,
                rawInput = "niha",
                isNativeImeActive = false,
                supportsOnDemandTier3 = true,
            ),
        )
        assertFalse(
            shouldScheduleTier3PauseTrigger(
                afterBackspace = true,
                privateInput = false,
                suppressesLearning = false,
                asciiEditor = false,
                mode = InputMode.CHINESE,
                isAsciiMode = false,
                isComposing = false,
                rawInput = "",
                isNativeImeActive = false,
                supportsOnDemandTier3 = true,
            ),
        )
    }

    @Test
    fun singleOptionNativeReportDoesNotEnterAvailablePhase() {
        val picker = AmbiguitySpellingPicker()
        val single =
            AmbiguitySpellingsReport(
                revisionInput = "748264",
                segment = 0 until 6,
                options = listOf("shuang"),
                allSpellings = listOf("shuang"),
                lockMode = AmbiguityLockMode.DIRECT_TOKEN,
                isComplete = true,
            )
        picker.update(single, revision = 1, isEligible = true)
        assertEquals(AmbiguitySpellingPicker.Phase.IDLE, picker.phase)
        assertFalse(picker.accepts("shuang", revision = 1, input = "748264"))

        val multi =
            AmbiguitySpellingsReport(
                revisionInput = "64426",
                segment = 0 until 5,
                options = emptyList(),
                allSpellings = listOf("ni", "mi"),
                lockMode = AmbiguityLockMode.DIRECT_TOKEN,
                isComplete = true,
                leadingOptions =
                    listOf(
                        AmbiguityLeadingOption("ni", spanEnd = 2),
                        AmbiguityLeadingOption("mi", spanEnd = 2),
                    ),
            )
        picker.update(multi, revision = 2, isEligible = true)
        assertEquals(AmbiguitySpellingPicker.Phase.AVAILABLE, picker.phase)
        assertTrue(picker.accepts("ni", revision = 2, input = "64426"))
    }
}
