package app.songyan.ime.candidate

import org.junit.Test

/** Reading row eligibility, grant arbitration and the cold-start hint. */
class CandidateReadingRowTest {
    @Test
    fun readingRowHeightDependsOnTheGrantAndTheSizeClass() {
        assertEquals(0.0, CandidateReadingRowPolicy.height(reserved = false), 0.001)
        assertEquals(32.0, CandidateReadingRowPolicy.height(reserved = true), 0.001)
        assertEquals(28.0, CandidateReadingRowPolicy.height(reserved = true, compact = true), 0.001)
        assertEquals(0.0, CandidateReadingRowPolicy.height(reserved = false, compact = true), 0.001)
    }

    @Test
    fun textTopPaddingNeverClipsASqueezedRow() {
        assertEquals(8.0, CandidateReadingRowPolicy.textTopPadding(rowHeight = 32.0), 0.001)
        assertEquals(4.0, CandidateReadingRowPolicy.textTopPadding(rowHeight = 28.0), 0.001)
        assertEquals(0.0, CandidateReadingRowPolicy.textTopPadding(rowHeight = 24.0), 0.001)
        assertEquals(0.0, CandidateReadingRowPolicy.textTopPadding(rowHeight = 10.0), 0.001)
    }

    @Test
    fun grantRequiresASettledSourceAgreeingWithTheReport() {
        val fromRegistry = CandidateReadingRowReport(eligible = true, resolvedFromRegistry = true)
        val fromBuiltIn = CandidateReadingRowReport(eligible = true, resolvedFromRegistry = false)
        assertTrue(CandidateReadingRowGrant.accepts(fromRegistry, layoutSourceSettled = true, registryAvailable = true))
        assertFalse(CandidateReadingRowGrant.accepts(fromBuiltIn, layoutSourceSettled = true, registryAvailable = true))
        assertFalse(
            CandidateReadingRowGrant.accepts(fromRegistry, layoutSourceSettled = false, registryAvailable = true),
        )
        assertTrue(CandidateReadingRowGrant.accepts(fromBuiltIn, layoutSourceSettled = true, registryAvailable = false))
        assertFalse(
            CandidateReadingRowGrant.accepts(fromRegistry, layoutSourceSettled = true, registryAvailable = false),
        )
    }

    @Test
    fun hintAppliesOnlyToTheSameLayoutSelection() {
        val hint = CandidateReadingRowHint(selection = "merged14|bamboo", eligible = true)
        assertTrue(hint.resolve(currentSelection = "merged14|bamboo"))
        assertFalse(hint.resolve(currentSelection = "merged14|other"))
        assertFalse(hint.resolve(currentSelection = null))
        assertFalse(CandidateReadingRowHint(selection = "x", eligible = false).resolve(currentSelection = "x"))
        assertEquals("a|b", CandidateReadingRowHint.selectionKey("a", "b"))
        assertEquals("|", CandidateReadingRowHint.selectionKey(null, null))
    }

    @Test
    fun anUnknownLayoutKeepsTheCandidateAreaUntilResolved() {
        val hint =
            CandidateReadingRowHint(selection = "merged14|bamboo", eligible = true, candidateAreaRequired = false)
        assertFalse(hint.resolveCandidateArea(currentSelection = "merged14|bamboo"))
        assertTrue(
            hint.resolveCandidateArea(currentSelection = "phone9|other"),
            "a changed layout retains the candidate area until its definition is resolved",
        )
        assertTrue(CandidateReadingRowHint.resolveCandidateArea(hint = null, currentSelection = "x"))
        assertFalse(CandidateReadingRowHint.resolve(hint = null, currentSelection = "x"))
    }
}
