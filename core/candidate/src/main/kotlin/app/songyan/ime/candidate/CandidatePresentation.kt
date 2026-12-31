package app.songyan.ime.candidate

import app.songyan.ime.keyboard.engine.Candidate
import app.songyan.ime.keyboard.engine.EngineSnapshot

/**
 * Renderer-agnostic candidate area state derived from an engine snapshot.
 *
 * It deliberately drops engine internals (raw schema JSON, key handling rules): renderers only
 * read this and can never write it back. [revision] is the host's monotonic counter of real
 * engine states, so the cross-page [CandidateBrowser] can tell a genuine recomputation from a
 * display-only refresh.
 */
data class CandidatePresentationState(
    val revision: Int = 0,
    /** Current engine schema id; part of the composition generation. */
    val schemaID: String = "",
    /** Current physical layout identity; part of the composition generation. */
    val layout: String = "",
    /** Preedit text as shown; empty when not composing. */
    val preedit: String = "",
    /** The user's raw input while composing. */
    val rawInput: String = "",
    /** Real candidates of the current page, in engine order. */
    val candidates: List<Candidate> = emptyList(),
    /** In-page index of the highlighted candidate; -1 = none. */
    val highlightedIndex: Int = -1,
    val pageIndex: Int = 0,
    /** Candidates per page; 0 = the engine does not page. */
    val pageSize: Int = 0,
    val canPageBackward: Boolean = false,
    val canPageForward: Boolean = false,
    val isComposing: Boolean = false,
    /** A post-commit menu stays browsable without becoming marked composition. */
    val isPrediction: Boolean = false,
    /** English direct input hides the candidate area entirely. */
    val isEnglishMode: Boolean = false,
) {
    val hasCandidateMenu: Boolean get() = isComposing || isPrediction

    /**
     * Predictions have a candidate menu but no composition; English direct input supplies no menu,
     * while engine-backed English needs actual candidates.
     */
    val showsCandidateBar: Boolean get() = hasCandidateMenu && (!isEnglishMode || candidates.isNotEmpty())

    val showsExpandedArea: Boolean get() = showsCandidateBar && candidates.isNotEmpty()

    /** Whether the composition row is visible under [bar]'s rule (hidden without input by default). */
    fun showsCompositionRow(bar: CandidateBarDefinition): Boolean =
        when (bar.compositionRow.visible) {
            CandidateBarDefinition.CompositionRow.Visibility.HIDDEN -> false
            CandidateBarDefinition.CompositionRow.Visibility.COMPOSING_ONLY -> isComposing && !isEnglishMode
            CandidateBarDefinition.CompositionRow.Visibility.COMPOSING_WITH_IDLE_RAW -> !isEnglishMode
        }

    companion object {
        /** Builds the state from an engine snapshot, optionally overriding the preedit shown. */
        fun of(
            snapshot: EngineSnapshot,
            isEnglishMode: Boolean,
            preeditOverride: String? = null,
            layout: String = "",
            revision: Int = 0,
        ): CandidatePresentationState =
            CandidatePresentationState(
                revision = revision,
                schemaID = snapshot.schemaID,
                layout = layout,
                preedit = preeditOverride ?: snapshot.preedit,
                rawInput = snapshot.rawInput,
                candidates = snapshot.candidates,
                highlightedIndex = snapshot.highlightedIndex,
                pageIndex = snapshot.pageIndex,
                pageSize = snapshot.pageSize,
                canPageBackward = snapshot.canPageBackward,
                canPageForward = snapshot.canPageForward,
                isComposing = snapshot.isComposing,
                isPrediction = snapshot.isPrediction,
                isEnglishMode = isEnglishMode,
            )
    }
}

/** Typography injected by the skin; only plain values so the dependency direction stays one-way. */
data class CandidateTypography(
    val candidateSize: Double,
    val secondarySize: Double,
) {
    companion object {
        val STANDARD = CandidateTypography(candidateSize = 20.0, secondarySize = 10.0)
    }
}
