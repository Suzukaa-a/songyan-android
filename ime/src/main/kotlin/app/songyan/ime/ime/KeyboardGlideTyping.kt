package app.songyan.ime.ime

import app.songyan.ime.keyboard.glide.EnglishGlideDecoder
import app.songyan.ime.keyboard.glide.GlideKeyCenter
import app.songyan.ime.keyboard.glide.GlidePoint
import app.songyan.ime.keyboard.glide.PinyinGlideDecoder
import app.songyan.ime.keyboard.glide.SongyanGlideProfile
import app.songyan.ime.keyboard.session.InputMode
import app.songyan.ime.keyboard.session.InputSession
import app.songyan.ime.keyboard.support.EnglishSuggestionShaping
import app.songyan.ime.keyboard.support.ShiftState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Returns whether [policy] is a normal text field where glide typing makes sense.
 * Passwords (never echo path or use word dictionaries), URL/email fields, and numeric pads opt out.
 */
internal fun isGlideFieldAllowed(policy: EditorPolicy): Boolean =
    !policy.numeric &&
        policy.fieldKind == FieldKind.TEXT &&
        !policy.keyEvents

/**
 * Glide typing is exclusive to the dedicated `songyan-pinyin` scheme package (covering Full Pinyin,
 * Xiaohe / Ziranma / Microsoft double-pinyin, and English mode under Songyan Pinyin) so third-party
 * schemes with arbitrary custom speller algebras are never coupled or misdecoded.
 */
internal fun isSongyanPinyinSession(active: InputSession?): Boolean {
    if (active == null) return false
    return SongyanGlideProfile.isSongyanPinyinPackage(active.engine.availableSchemas.map { it.id })
}

/** Keeps [KeyboardView.glideTypingEnabled] gated on user preference, editor type, and Songyan Pinyin. */
internal fun KeyboardController.syncGlideAvailability() {
    val active = session.takeIf { ready }
    val allowed =
        glideTypingPref &&
            isGlideFieldAllowed(policy) &&
            isSongyanPinyinSession(active) &&
            (englishInput || active?.selectedSchemaID?.let(SongyanGlideProfile::fromSchemaId) != null)
    keyboard.glideTypingEnabled = allowed
}

/**
 * Last English glide commit, so a single Backspace tap deletes the entire swiped word (+ auto-space)
 * and tapping an alternate suggestion swaps it in place.
 */
internal data class LastGlideEnglishCommit(
    /** Exact text written into the editor (including any automatic leading space). */
    val inserted: String,
    /** Whether [inserted] started with an automatic leading space. */
    val hadLeadingSpace: Boolean,
    /** Alternate decoded words offered in the suggestion bar for one-tap replacement. */
    val alternates: List<String>,
)

/** Lazily loaded off the main thread so StrictMode stays clean and startup pays zero cost when off. */
internal object GlideDecoders {
    @Volatile
    private var english: EnglishGlideDecoder? = null

    private val pinyinByProfile = ConcurrentHashMap<SongyanGlideProfile, PinyinGlideDecoder>()

    suspend fun english(): EnglishGlideDecoder =
        english ?: withContext(Dispatchers.Default) {
            english ?: EnglishGlideDecoder().also { english = it }
        }

    suspend fun pinyin(profile: SongyanGlideProfile): PinyinGlideDecoder =
        pinyinByProfile[profile] ?: withContext(Dispatchers.Default) {
            pinyinByProfile.computeIfAbsent(profile) { PinyinGlideDecoder(it) }
        }
}

/**
 * Handles a completed glide gesture from [KeyboardView]: routes to English or the active Songyan
 * Pinyin profile (Full Pinyin / Xiaohe / Ziranma / Microsoft double-pinyin).
 */
internal fun KeyboardController.handleGlideFinish(
    points: List<GlidePoint>,
    keyCenters: List<GlideKeyCenter>,
) {
    if (points.size < 2 || keyCenters.isEmpty()) return
    val expectedGeneration = generation
    scope.launch {
        val active = session.takeIf { ready } ?: return@launch
        if (!isGlideFieldAllowed(policy) || !isSongyanPinyinSession(active)) return@launch
        val isEnglish = active.mode == InputMode.ENGLISH || active.snapshot.isAsciiMode
        if (isEnglish) {
            // Snapshot mutable UI-owned learning state on the main thread before worker decode.
            val suppress = policy.suppressesPrediction
            val learnedWords = if (suppress) emptyList() else englishNextWords.snapshot().words
            val bigramBoosts =
                if (suppress) {
                    emptySet()
                } else {
                    englishWords.previous?.let { prev ->
                        englishNextWords.predictions(prev, limit = 5).mapTo(HashSet()) { it.lowercase() }
                    } ?: emptySet()
                }
            val decoder = GlideDecoders.english()
            val cands =
                withContext(Dispatchers.Default) {
                    decoder.decode(
                        points = points,
                        keyCenters = keyCenters,
                        learnedWords = learnedWords,
                        bigramBoosts = bigramBoosts,
                        limit = EnglishSuggestionShaping.LIMIT + 1,
                    )
                }
            if (retired || generation != expectedGeneration || cands.isEmpty()) return@launch
            enqueue {
                val current = session.takeIf { ready } ?: return@enqueue
                applyEnglishGlideResult(current, cands.map { it.text })
            }
        } else {
            val profile = SongyanGlideProfile.fromSchemaId(active.selectedSchemaID) ?: return@launch
            val decoder = GlideDecoders.pinyin(profile)
            val cands =
                withContext(Dispatchers.Default) {
                    decoder.decode(points = points, keyCenters = keyCenters, limit = 3)
                }
            if (retired || generation != expectedGeneration || cands.isEmpty()) return@launch
            val top = cands.first()
            enqueue {
                val current = session.takeIf { ready } ?: return@enqueue
                val encoded =
                    if (current.layout != app.songyan.ime.keyboard.layout.KeyboardLayoutKind.QWERTY26) {
                        val transportByLetter = keyCenters.associate { it.ch.lowercaseChar() to it.transport }
                        buildString(top.text.length) {
                            for (ch in top.text) append(transportByLetter[ch.lowercaseChar()] ?: ch)
                        }
                    } else {
                        top.text
                    }
                applyPinyinGlideResult(current, encoded)
            }
        }
    }
}

private suspend fun KeyboardController.applyEnglishGlideResult(
    active: InputSession,
    rawWords: List<String>,
) {
    if (rawWords.isEmpty()) return
    val shift = active.shiftState
    val shapedWords =
        rawWords.map { word ->
            when {
                shift == ShiftState.LOCKED -> word.uppercase()
                shift.isActive -> EnglishSuggestionShaping.capitalizeFirst(word)
                else -> word
            }
        }
    val top = shapedWords.first()
    val before = callbacks.contextBeforeCursor(1)
    val needsLeadingSpace = before != null && before.isNotEmpty() && shouldAutoSpaceBeforeGlide(before.last())
    val inserted = if (needsLeadingSpace) " $top" else top

    // Commit as a single literal edit; then replace the word-tracker state with the completed word
    // and cancel any completion query that noteCommitForEnglishWord just scheduled so our glide
    // alternates stay visible instead of being overwritten 30 ms later.
    active.insertLiteral(inserted)
    active.consumeOneShotShift()
    val previousWord = englishWords.previous
    englishQueryJob?.cancel()
    englishQueryJob = null
    englishDocumentGeneration++
    englishWords.reset()
    englishWords.note("$top ", learn = false)
    if (!policy.suppressesLearning && !privateDirectInput) {
        englishNextWords.learnWord(top)
        previousWord?.let { englishNextWords.learn(it, top) }
    }
    val alternates = shapedWords.drop(1).distinct().take(EnglishSuggestionShaping.LIMIT)
    lastGlideEnglishCommit =
        LastGlideEnglishCommit(
            inserted = inserted,
            hadLeadingSpace = needsLeadingSpace,
            alternates = alternates,
        )
    lastGlideStrokeLengths.clear()
    if (alternates.isNotEmpty() && !policy.suppressesPrediction) {
        englishSuggestions = alternates
        render()
    } else {
        scheduleEnglishSuggestions()
    }
}

private suspend fun KeyboardController.applyPinyinGlideResult(
    active: InputSession,
    pinyin: String,
) {
    if (pinyin.isEmpty()) return
    // Always append into the open composition without auto-committing previous words, so the user
    // controls when candidates commit and the engine can rank multi-word glided sentences.
    if (!active.snapshot.isComposing) {
        lastGlideStrokeLengths.clear()
    }
    lastGlideEnglishCommit = null
    active.appendRawInput(pinyin)
    if (active.snapshot.isComposing) {
        lastGlideStrokeLengths.addLast(pinyin.length)
    } else {
        lastGlideStrokeLengths.clear()
    }
    render()
}

/**
 * Single-tap Backspace undo for glide typing:
 * - If a glided Chinese stroke is at the tail of the composition, deletes that stroke at once.
 * - If an English word was just glided, deletes the whole word (plus its automatic leading space).
 */
internal suspend fun KeyboardController.tryUndoGlideOnBackspace(active: InputSession?): Boolean {
    if (active != null && active.snapshot.isComposing && lastGlideStrokeLengths.isNotEmpty()) {
        val count = lastGlideStrokeLengths.removeLast()
        active.trimRawInput(count)
        if (!active.snapshot.isComposing) {
            lastGlideStrokeLengths.clear()
        }
        render()
        return true
    }
    val lastEn = lastGlideEnglishCommit ?: return false
    lastGlideEnglishCommit = null
    val context = callbacks.contextBeforeCursor(lastEn.inserted.length + 1)
    if (context == null || !context.endsWith(lastEn.inserted)) return false
    callbacks.deleteBefore(lastEn.inserted.length)
    resetEnglishWord()
    return true
}

/**
 * Replaces the just-glided English word when the user taps one of its alternates in the suggestion
 * bar, keeping any automatic leading space intact.
 */
internal suspend fun KeyboardController.tryReplaceGlideAlternate(
    active: InputSession,
    chosen: String,
): Boolean {
    val lastEn = lastGlideEnglishCommit ?: return false
    if (chosen !in lastEn.alternates) return false
    val replacement = if (lastEn.hadLeadingSpace) " $chosen" else chosen
    if (!callbacks.replaceBeforeCursor(lastEn.inserted, replacement)) {
        lastGlideEnglishCommit = null
        return false
    }
    lastGlideEnglishCommit = lastEn.copy(inserted = replacement)
    if (!policy.suppressesLearning && !privateDirectInput) {
        englishNextWords.learnWord(chosen)
    }
    englishWords.reset()
    englishWords.note("$chosen ", learn = false)
    englishSuggestions = emptyList()
    render()
    return true
}

internal fun shouldAutoSpaceBeforeGlide(previousChar: Char): Boolean =
    previousChar.isLetterOrDigit() || previousChar in ".,!?;:)]}\"'"
