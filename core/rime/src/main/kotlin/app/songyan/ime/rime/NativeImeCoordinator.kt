package app.songyan.ime.rime

/** Long enough that the language model can still add a sentence to a single candidate. */
internal const val LONG_INPUT_CHARS = 7

/** One candidate produced by the native `songyan_ime` C++20 decoder middleware. */
data class NativeImeCandidate(
    val text: String,
    val canonicalSyllables: String = "",
    val spanStart: Int = 0,
    val spanEnd: Int = 0,
    val score: Float = 0f,
    val isSentence: Boolean = false,
    val isEnglish: Boolean = false,
    val isCodeSwitched: Boolean = false,
    val isUserWord: Boolean = false,
    val isTypoRepaired: Boolean = false,
)

/** One syllable chip on the T9 disambiguation rail (locked prefix or selectable option). */
data class NativeImeRailItem(
    val spelling: String,
    val syllableId: Int = 0,
    val spanStart: Int = 0,
    val spanEnd: Int = 0,
    val isExact: Boolean = true,
    val isFuzzy: Boolean = false,
)

/** Immutable snapshot produced by either Stage 1 (fast lattice/lexicon) or Stage 2 (neural rescore). */
data class NativeImeSnapshot(
    val generation: Long,
    val lmRescored: Boolean,
    val preedit: String,
    val committedPrefix: String,
    val rawInput: String,
    val commitText: String,
    val cursorPos: Int,
    val allowedPacksMask: Int,
    val hasMore: Boolean,
    val totalLoaded: Int,
    val candidates: List<NativeImeCandidate>,
    val railLocked: List<NativeImeRailItem>,
    val railOptions: List<NativeImeRailItem>,
) {
    val isComposing: Boolean
        get() = rawInput.isNotEmpty() || preedit.isNotEmpty() || committedPrefix.isNotEmpty()

    companion object {
        val EMPTY =
            NativeImeSnapshot(
                generation = 0L,
                lmRescored = false,
                preedit = "",
                committedPrefix = "",
                rawInput = "",
                commitText = "",
                cursorPos = 0,
                allowedPacksMask = 0,
                hasMore = false,
                totalLoaded = 0,
                candidates = emptyList(),
                railLocked = emptyList(),
                railOptions = emptyList(),
            )
    }
}

/**
 * Coordinates the non-blocking two-stage native IME pipeline:
 * - Main thread calls [bumpGenerationFromMainThread] on keydown without waiting for the engine
 *   dispatcher, immediately invalidating any queued or in-flight Stage 2 neural rescore.
 * - Stage 1 ([acceptStage1]) publishes fast lattice/lexicon/rail results immediately and requests
 *   at most one coalesced Stage 2 rescore for the latest generation.
 * - Stage 2 ([beginPendingStage2] / [acceptStage2] / [isStillValidForMainThreadDelivery]) runs
 *   latest-wins and silently drops stale results on both the engine dispatcher and main-thread
 *   delivery so candidates never jump under the user's thumb.
 * - User actions ([bindUserActionToDisplayedGeneration]) bind deterministically to the exact
 *   generation currently displayed on screen and invalidate any in-flight Stage 2 for it.
 */
class NativeImeTwoStageScheduler {
    data class Stage1Decision(
        val shouldPublish: Boolean,
        val rescoreGeneration: Long?,
    )

    private val lock = Any()
    private var latestHintGeneration: Long = 0L
    private var displayedGenerationValue: Long = 0L
    private var displayedLmRescored: Boolean = false
    private var pendingRescoreGeneration: Long? = null
    private var inFlightRescoreGeneration: Long? = null
    private var sessionEpochValue: Long = 0L

    val displayedGeneration: Long
        get() = synchronized(lock) { displayedGenerationValue }

    val latestGenerationHint: Long
        get() = synchronized(lock) { latestHintGeneration }

    val sessionEpoch: Long
        get() = synchronized(lock) { sessionEpochValue }

    /**
     * Called directly on the main thread on keydown (before enqueueing engine work) to cancel
     * any queued or in-flight Stage 2 neural rescore for previous keystrokes.
     */
    fun bumpGenerationFromMainThread(nativeGeneration: Long = 0L): Long =
        synchronized(lock) {
            val next = maxOf(latestHintGeneration + 1L, nativeGeneration)
            latestHintGeneration = next
            pendingRescoreGeneration = null
            next
        }

    /**
     * Evaluates a Stage 1 fast snapshot from the engine dispatcher.
     * Returns whether the UI should publish this snapshot and, if eligible, the generation to
     * schedule for a coalesced Stage 2 neural rescore.
     */
    fun acceptStage1(
        snapshot: NativeImeSnapshot,
        epoch: Long? = null,
        allowStage2: Boolean = true,
    ): Stage1Decision =
        synchronized(lock) {
            if (epoch != null && epoch != sessionEpochValue) {
                return Stage1Decision(shouldPublish = false, rescoreGeneration = null)
            }
            if (snapshot.generation < displayedGenerationValue) {
                return Stage1Decision(shouldPublish = false, rescoreGeneration = null)
            }
            if (snapshot.generation == displayedGenerationValue && displayedLmRescored && !snapshot.lmRescored) {
                return Stage1Decision(shouldPublish = false, rescoreGeneration = null)
            }
            displayedGenerationValue = snapshot.generation
            displayedLmRescored = snapshot.lmRescored
            if (snapshot.generation > latestHintGeneration) {
                latestHintGeneration = snapshot.generation
            }

            val eligibleForStage2 =
                allowStage2 &&
                    !snapshot.lmRescored &&
                    snapshot.isComposing &&
                    (snapshot.candidates.isNotEmpty() || snapshot.rawInput.length >= LONG_INPUT_CHARS) &&
                    snapshot.generation == latestHintGeneration

            if (eligibleForStage2) {
                if (inFlightRescoreGeneration == snapshot.generation) {
                    pendingRescoreGeneration = null
                    Stage1Decision(shouldPublish = true, rescoreGeneration = null)
                } else {
                    val shouldDispatch = pendingRescoreGeneration != snapshot.generation
                    pendingRescoreGeneration = snapshot.generation
                    Stage1Decision(
                        shouldPublish = true,
                        rescoreGeneration = if (shouldDispatch) snapshot.generation else null,
                    )
                }
            } else {
                pendingRescoreGeneration = null
                Stage1Decision(shouldPublish = true, rescoreGeneration = null)
            }
        }

    /**
     * Claims the latest coalesced Stage 2 job right before invoking native rescoring on the
     * engine dispatcher. Returns null if a newer keystroke already superseded it.
     */
    fun beginPendingStage2(expectedEpoch: Long? = null): Long? =
        synchronized(lock) {
            if (expectedEpoch != null && expectedEpoch != sessionEpochValue) {
                return null
            }
            val gen = pendingRescoreGeneration ?: return null
            pendingRescoreGeneration = null
            if (gen != latestHintGeneration ||
                gen != displayedGenerationValue ||
                displayedLmRescored ||
                inFlightRescoreGeneration == gen
            ) {
                return null
            }
            inFlightRescoreGeneration = gen
            gen
        }

    /** True while [generation] is still the active, un-rescored generation displayed on screen. */
    fun isStage2Current(
        generation: Long,
        epoch: Long? = null,
    ): Boolean =
        synchronized(lock) {
            if (epoch != null && epoch != sessionEpochValue) {
                return false
            }
            generation == latestHintGeneration &&
                generation == displayedGenerationValue &&
                !displayedLmRescored
        }

    /**
     * Validates a completed Stage 2 rescored snapshot on the engine dispatcher. Returns true
     * only if [snapshot.generation] still matches both the displayed generation and the latest
     * main-thread hint; otherwise drops it silently.
     */
    fun acceptStage2(
        snapshot: NativeImeSnapshot,
        epoch: Long? = null,
    ): Boolean =
        synchronized(lock) {
            if (epoch != null && epoch != sessionEpochValue) {
                return false
            }
            if (inFlightRescoreGeneration == snapshot.generation) {
                inFlightRescoreGeneration = null
            }
            if (snapshot.generation != displayedGenerationValue ||
                snapshot.generation != latestHintGeneration ||
                displayedLmRescored
            ) {
                return false
            }
            displayedLmRescored = true
            true
        }

    /**
     * Re-checks on the main thread right before publishing a completed Stage 2 snapshot to the UI
     * that no main-thread keydown or session reset raced between [acceptStage2] and main delivery.
     */
    fun isStillValidForMainThreadDelivery(
        generation: Long,
        epoch: Long? = null,
    ): Boolean =
        synchronized(lock) {
            if (epoch != null && epoch != sessionEpochValue) {
                return false
            }
            generation == displayedGenerationValue &&
                generation == latestHintGeneration &&
                displayedLmRescored
        }

    /** Releases the in-flight marker when native `rb_ime_rescore_if_current` aborted early. */
    fun finishStage2Dropped(
        generation: Long,
        epoch: Long? = null,
    ) {
        synchronized(lock) {
            if (epoch != null && epoch != sessionEpochValue) return
            if (inFlightRescoreGeneration == generation) {
                inFlightRescoreGeneration = null
            }
        }
    }

    /**
     * Binds a user action (candidate tap, Space, Backspace, syllable lock) deterministically to
     * the exact generation displayed on screen while bumping the hint to cancel in-flight Stage 2.
     */
    fun bindUserActionToDisplayedGeneration(nativeGeneration: Long = 0L): Long =
        synchronized(lock) {
            val bound = displayedGenerationValue
            latestHintGeneration = maxOf(latestHintGeneration + 1L, nativeGeneration)
            pendingRescoreGeneration = null
            bound
        }

    /**
     * Resets scheduler state when binding a fresh native session or shutting down. Increments
     * [sessionEpoch] so in-flight callbacks from the previous session are rejected.
     */
    fun resetForNewSession(initialGeneration: Long = 0L): Long =
        synchronized(lock) {
            sessionEpochValue += 1L
            latestHintGeneration = initialGeneration
            displayedGenerationValue = initialGeneration
            displayedLmRescored = false
            pendingRescoreGeneration = null
            inFlightRescoreGeneration = null
            sessionEpochValue
        }
}
