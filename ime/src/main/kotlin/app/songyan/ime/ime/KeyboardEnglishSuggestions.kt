package app.songyan.ime.ime

import app.songyan.ime.keyboard.engine.Candidate
import app.songyan.ime.keyboard.engine.EngineBackend
import app.songyan.ime.keyboard.engine.EngineSnapshot
import app.songyan.ime.keyboard.session.InputMode
import app.songyan.ime.keyboard.session.InputSession
import app.songyan.ime.keyboard.support.ABCSuggestionSlots
import app.songyan.ime.keyboard.support.EnglishSuggestionShaping
import app.songyan.ime.keyboard.support.EnglishTypoProbeBatch
import app.songyan.ime.keyboard.support.EnglishTypoSuggestions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ABC page word guessing: completions of the word being typed come from the current input scheme's
// own English translator (a read-only second engine session), next-word guesses from the built-in
// table. Chinese input never pays for any of it: the probe and the queries only run in English mode.

/** Typing pauses this long before a completion is asked for, so fast typing never queues engine work. */
internal const val COMPLETION_DEBOUNCE_MS = 30L

/** Advances the lock-free English query generation so any in-flight typo hop stops before its next probe. */
internal fun KeyboardController.advanceEnglishQueryGeneration(): Long = englishQueryGeneration.incrementAndGet()

/** A prefix every English dictionary answers; used to see whether the scheme mounts one at all. */
private const val PROBE_PREFIX = "th"

/**
 * Read-only English dictionary completions are active in English mode (both front-end English and
 * Rime `ascii_mode`), except in truly private fields (passwords and
 * `IME_FLAG_NO_PERSONALIZED_LEARNING`). Fields that only pass `TYPE_TEXT_FLAG_NO_SUGGESTIONS`
 * (common in chat and search boxes to hide spellcheck underlines) still get static dictionary
 * completions, while learning and personalized predictions stay suppressed.
 */
internal fun englishSuggestionsAllowed(
    mode: InputMode,
    isAsciiMode: Boolean,
    policy: EditorPolicy,
    privateDirectInput: Boolean,
    panelSearching: Boolean,
): Boolean =
    (mode == InputMode.ENGLISH || isAsciiMode) &&
        !policy.privateInput &&
        !privateDirectInput &&
        !panelSearching

internal fun KeyboardController.englishSuggestionsActive(active: InputSession?): Boolean =
    active != null &&
        englishSuggestionsAllowed(
            mode = active.mode,
            isAsciiMode = active.snapshot.isAsciiMode,
            policy = policy,
            privateDirectInput = privateDirectInput,
            panelSearching = panelSearch != null,
        )

/**
 * What the suggestion row shows for [snapshot]: the engine's own predictions right after an engine
 * commit (the most recent context), otherwise the completions or next-word guesses. Null when the
 * row stays the toolbar. [EnglishSuggestionRow.fromEngine] rows keep the engine's candidate indices.
 */
internal fun KeyboardController.englishSuggestionRow(
    active: InputSession?,
    snapshot: EngineSnapshot,
): EnglishSuggestionRow? {
    if (!englishSuggestionsActive(active) || snapshot.isComposing) return null
    val slots =
        if (policy.suppressesPrediction || liveGlideEnglishActive) {
            emptyList()
        } else {
            ABCSuggestionSlots.enginePredictions(snapshot, EnglishSuggestionShaping.LIMIT)
        }
    if (slots.isNotEmpty()) {
        val cands = slots.map { (index, text) -> Candidate(index = index, text = text) }
        return EnglishSuggestionRow(snapshot.copy(candidates = cands), fromEngine = true)
    }
    if (englishSuggestions.isEmpty()) return null
    val cands = englishSuggestions.mapIndexed { index, text -> Candidate(index = index, text = text) }
    val row =
        EngineSnapshot(
            isPrediction = true,
            candidates = cands,
            pageSize = cands.size,
            isLastPage = true,
        )
    return EnglishSuggestionRow(row, fromEngine = false)
}

internal class EnglishSuggestionRow(
    val snapshot: EngineSnapshot,
    val fromEngine: Boolean,
)

/**
 * Asks the engine which schema (if any) offers English completions for the current source scheme.
 * Probed on English entry only: the probe opens a second engine session that Chinese-only use of the
 * keyboard should never pay for. A failed probe is not evidence of "unsupported": the next entry asks
 * again.
 */
internal fun KeyboardController.probeEnglishSuggestions(active: InputSession) {
    val source = active.selectedSchemaID
    if (source.isEmpty() || englishProbeSource == source) return
    englishProbeSource = source
    val backend = active.engine
    scope.launch {
        val chosen =
            try {
                backend.wordCompletionSchemas(source).firstOrNull { schema ->
                    val words = backend.wordCompletions(PROBE_PREFIX, schema, EnglishSuggestionShaping.SCAN)
                    EnglishSuggestionShaping.englishWords(words.orEmpty()).size >= 2
                }
            } catch (error: CancellationException) {
                if (englishProbeSource == source) englishProbeSource = null
                throw error
            } catch (error: Exception) {
                if (englishProbeSource == source) englishProbeSource = null
                return@launch
            }
        // Apply directly on the controller's main-thread scope instead of the generation-gated
        // operation queue: an editor restart while the probe is in flight must not drop the
        // completion result and leave englishProbeSource wedged with a null englishWordSchemaId.
        if (retired || session?.engine !== backend || session?.selectedSchemaID != source) {
            if (englishProbeSource == source) englishProbeSource = null
            return@launch
        }
        englishWordSchemaId = chosen
        scheduleEnglishSuggestions()
    }
}

/** A commit reached the editor: the word being typed or the finished word changes. */
internal fun KeyboardController.noteCommitForEnglishWord(
    text: String,
    explicitCandidate: Boolean = false,
) {
    val active = session
    if (!englishSuggestionsActive(active)) {
        // Guarded mixed-English learning in Chinese mode: remember a pure English word only when the
        // user chose it, by picking it as a candidate or by Enter committing the typed letters as-is.
        if (explicitCandidate && !policy.suppressesLearning && !privateDirectInput) {
            englishNextWords.learnWord(text)
        }
        resetEnglishWord()
        return
    }
    englishWords.note(text, learn = !policy.suppressesLearning)
    scheduleEnglishSuggestions()
}

/**
 * The caret moved, the document changed or the editor restarted: forget the word and its context.
 * Runs on the engine queue as well as the UI thread, so it never touches a live glide: that belongs
 * to a stroke the user may have started after this work was queued.
 */
internal fun KeyboardController.resetEnglishWord() {
    doubleSpaceArmedAt = DoubleSpacePeriod.NOT_ARMED
    settleGlideEnglishCommit()
    lastGlideStrokeLengths.clear()
    englishDocumentGeneration++
    englishWords.reset()
    englishQueryJob?.cancel()
    englishQueryJob = null
    advanceEnglishQueryGeneration()
    if (englishSuggestions.isNotEmpty()) {
        englishSuggestions = emptyList()
        render()
    }
}

/** One character was deleted before the caret. */
internal fun KeyboardController.noteBackspaceForEnglishWord() {
    if (!englishSuggestionsActive(session)) return
    englishWords.backspace()
    scheduleEnglishSuggestions()
}

/** Next-word guesses, capitalized when the host armed a capital for the position (sentence start). */
private fun KeyboardController.nextWordSuggestions(active: InputSession): List<String> {
    if (policy.suppressesPrediction) return emptyList()
    val previous = englishWords.previous ?: return emptyList()
    val capital = active.shiftState.isActive
    return englishNextWords.predictions(previous, EnglishSuggestionShaping.LIMIT).map {
        if (capital) EnglishSuggestionShaping.capitalizeFirst(it) else it
    }
}

/** Recomputes what the row offers after the word or its context changed. */
internal fun KeyboardController.scheduleEnglishSuggestions() {
    englishQueryJob?.cancel()
    englishQueryJob = null
    val queryId = advanceEnglishQueryGeneration()
    val active = session.takeIf { ready }
    if (!englishSuggestionsActive(active) || active == null) {
        setEnglishSuggestions(emptyList())
        return
    }
    val word = englishWords.word
    if (word.isEmpty()) {
        setEnglishSuggestions(nextWordSuggestions(active))
        return
    }
    val learnedMatches =
        if (policy.suppressesPrediction) {
            emptyList()
        } else {
            englishNextWords.wordMatches(word, EnglishSuggestionShaping.LIMIT)
        }
    val schema = englishWordSchemaId
    if (schema == null) {
        setEnglishSuggestions(EnglishSuggestionShaping.shape(learnedMatches, word))
        return
    }
    val backend = active.engine
    val generation = englishDocumentGeneration
    val isEngineCurrent: () -> Boolean = { englishQueryGeneration.get() == queryId }
    val isMainCurrent: () -> Boolean = {
        !retired &&
            session?.engine === backend &&
            englishDocumentGeneration == generation &&
            englishWords.word == word &&
            englishQueryGeneration.get() == queryId
    }
    // The previous row stays until the new one is ready: one swap, never a blank in between.
    englishQueryJob =
        scope.launch {
            delay(COMPLETION_DEBOUNCE_MS)
            val shaped =
                resolveEnglishSuggestions(
                    word = word,
                    learnedMatches = learnedMatches,
                    schema = schema,
                    backend = backend,
                    isMainCurrent = isMainCurrent,
                    isEngineCurrent = isEngineCurrent,
                ) ?: return@launch
            setEnglishSuggestions(shaped)
        }
}

/**
 * Queries exact completions and, when empty, runs cooperative typo probe hops and an optional
 * prefix-bucket fallback, returning the final shaped suggestion list (or null if superseded).
 */
internal suspend fun resolveEnglishSuggestions(
    word: String,
    learnedMatches: List<String>,
    schema: String,
    backend: EngineBackend,
    hopSize: Int = EnglishTypoProbeBatch.DEFAULT_HOP_SIZE,
    isMainCurrent: () -> Boolean,
    isEngineCurrent: () -> Boolean,
): List<String>? {
    if (!isMainCurrent()) return null
    val lower = word.lowercase()
    val words =
        try {
            backend.wordCompletions(lower, schema, EnglishSuggestionShaping.SCAN)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            null
        }
    if (!isMainCurrent()) return null
    val exact = EnglishSuggestionShaping.englishWords(words.orEmpty())
    val repairs =
        if (learnedMatches.isEmpty() && exact.isEmpty() && EnglishTypoSuggestions.isEligible(word)) {
            try {
                EnglishTypoProbeBatch.resolveRepairs(
                    word = word,
                    hopSize = hopSize,
                    isCurrent = isMainCurrent,
                    probeChunk = { chunk, remaining ->
                        backend
                            .wordCompletionProbes(
                                probes = chunk,
                                schemaID = schema,
                                perProbeLimit = EnglishTypoProbeBatch.PER_PROBE_LIMIT,
                                maxMatches = remaining,
                                isCurrent = isEngineCurrent,
                            ).orEmpty()
                    },
                    fetchBucket = { prefix, limit ->
                        val bucket = backend.wordCompletions(prefix, schema, limit)
                        EnglishSuggestionShaping.englishWords(bucket.orEmpty())
                    },
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                emptyList()
            }
        } else {
            emptyList()
        }
    if (!isMainCurrent()) return null
    val combined = learnedMatches + exact
    val source = if (combined.isEmpty() && repairs.isNotEmpty()) listOf(word) + repairs else combined
    return EnglishSuggestionShaping.shape(source, word)
}

private fun KeyboardController.setEnglishSuggestions(value: List<String>) {
    if (value == englishSuggestions) return
    englishSuggestions = value
    render()
}

/**
 * Takes the suggestion the user tapped. A completion replaces the word being typed (and adds a space);
 * a next-word guess is inserted as is. Engine predictions never come here: they go through the
 * candidate path, which selects them in the engine.
 */
internal suspend fun KeyboardController.selectEnglishSuggestion(text: String) {
    val active = session.takeIf { ready } ?: return
    if (text !in englishSuggestions || !englishSuggestionsActive(active)) return
    if (tryReplaceGlideAlternate(text)) return
    // A next-word guess after a glided word is a new word: the glide's pending space goes first.
    typePendingGlideSpace(active, text)
    val typed = englishWords.word
    if (typed.isEmpty()) {
        active.insertLiteral("$text ")
        return
    }
    val context = callbacks.contextBeforeCursor(typed.length + 1)
    if (context == null || !context.endsWith(typed)) {
        resetEnglishWord()
        return
    }
    callbacks.deleteBefore(typed.length)
    englishWords.reset()
    active.insertLiteral("$text ")
}
