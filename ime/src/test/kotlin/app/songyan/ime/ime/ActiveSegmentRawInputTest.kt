package app.songyan.ime.ime

import app.songyan.ime.keyboard.engine.AmbiguityLockMode
import app.songyan.ime.keyboard.engine.AmbiguitySpellingsReport
import app.songyan.ime.keyboard.engine.EngineSnapshot
import org.junit.Assert.assertEquals
import org.junit.Test

class ActiveSegmentRawInputTest {
    @Test
    fun slicesFromReportSegmentStartAfterPartialConfirm() {
        val snapshot = EngineSnapshot(rawInput = "744264", preedit = "思4264", preeditSelStart = 3)
        val report =
            AmbiguitySpellingsReport(
                revisionInput = "744264",
                segment = 2 until 6,
                options = listOf("gang", "hang"),
                allSpellings = listOf("gang", "hang"),
                lockMode = AmbiguityLockMode.NONE,
                isComplete = true,
            )
        assertEquals("4264", activeSegmentRawInput(snapshot, report))
    }

    @Test
    fun fallsBackToPreeditAsciiTailWhenReportIsAbsentOrStale() {
        val snapshot = EngineSnapshot(rawInput = "744264", preedit = "思4264", preeditSelStart = 3)
        val stale =
            AmbiguitySpellingsReport(
                revisionInput = "74426",
                segment = 0 until 5,
                options = emptyList(),
                allSpellings = emptyList(),
                lockMode = AmbiguityLockMode.NONE,
                isComplete = true,
            )
        assertEquals("4264", activeSegmentRawInput(snapshot, stale))
        assertEquals("4264", activeSegmentRawInput(snapshot, null))
    }

    @Test
    fun returnsFullRawInputWhenNoPartialPrefixExists() {
        val snapshot = EngineSnapshot(rawInput = "744264", preedit = "qi'hang", preeditSelStart = 0)
        assertEquals("744264", activeSegmentRawInput(snapshot, null))
    }
}
