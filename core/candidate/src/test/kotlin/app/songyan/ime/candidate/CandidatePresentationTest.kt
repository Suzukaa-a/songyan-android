package app.songyan.ime.candidate

import app.songyan.ime.keyboard.engine.Candidate
import app.songyan.ime.keyboard.engine.EngineSnapshot
import org.junit.Test

/** Presentation state visibility rules and engine snapshot derivation. */
class CandidatePresentationTest {
    private fun candidate(
        index: Int,
        text: String,
        comment: String = "",
    ) = Candidate(index = index, text = text, comment = comment)

    @Test
    fun visibilityRules() {
        val composing =
            CandidatePresentationState(
                preedit = "ni hao",
                rawInput = "nihao",
                candidates = listOf(candidate(0, "你好"), candidate(1, "您好", "nin hao")),
                highlightedIndex = 0,
                pageIndex = 0,
                canPageForward = true,
                isComposing = true,
            )
        var bar = CandidateBarDefinition.systemDefault
        assertTrue(composing.showsCompositionRow(bar))
        assertTrue(composing.showsCandidateBar)
        assertTrue(composing.showsExpandedArea)
        bar =
            bar.copy(
                compositionRow =
                    CandidateBarDefinition.CompositionRow(
                        CandidateBarDefinition.CompositionRow.Visibility.HIDDEN,
                    ),
            )
        assertFalse(composing.showsCompositionRow(bar))
        assertTrue(composing.showsCandidateBar, "hiding the composition row does not affect the candidate strip")
        bar =
            bar.copy(
                compositionRow =
                    CandidateBarDefinition.CompositionRow(
                        CandidateBarDefinition.CompositionRow.Visibility.COMPOSING_WITH_IDLE_RAW,
                    ),
            )
        assertTrue(
            CandidatePresentationState().showsCompositionRow(bar),
            "advanced users can opt to show the raw-code row when empty",
        )
        assertTrue(CandidatePresentationState(isEnglishMode = true).isEnglishMode)
        assertFalse(CandidatePresentationState(isEnglishMode = true).showsCandidateBar)

        val engineEnglish =
            CandidatePresentationState(
                candidates = listOf(candidate(2, "hello")),
                pageSize = 5,
                isComposing = true,
                isEnglishMode = true,
            )
        assertTrue(engineEnglish.showsCandidateBar)
        assertTrue(engineEnglish.showsExpandedArea)

        val afterCommit =
            CandidatePresentationState(
                candidates = listOf(candidate(0, "世界")),
                pageSize = 5,
                isComposing = true,
            )
        assertTrue(
            afterCommit.showsExpandedArea,
            "a real prediction segment has no input code but still reports composing",
        )
    }

    @Test
    fun stateIsDerivedFromAnEngineSnapshotWithAnOptionalPreeditOverride() {
        val snapshot = EngineSnapshot(schemaID = "s", preedit = "ni", rawInput = "ni", isComposing = true)
        val state =
            CandidatePresentationState.of(
                snapshot,
                isEnglishMode = false,
                preeditOverride = "display",
                layout = "l",
                revision = 4,
            )
        assertEquals("display", state.preedit)
        assertEquals("ni", state.rawInput)
        assertEquals("s", state.schemaID)
        assertEquals("l", state.layout)
        assertEquals(4, state.revision)
        assertTrue(state.hasCandidateMenu)

        val plain = CandidatePresentationState.of(snapshot, isEnglishMode = true)
        assertEquals("ni", plain.preedit, "no override keeps the engine preedit")
        assertTrue(plain.isEnglishMode)
    }
}
