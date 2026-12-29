package app.songyan.ime.ime

import app.songyan.ime.keyboard.glide.EnglishGlideDecoder
import app.songyan.ime.keyboard.glide.GlideKeyCenter
import app.songyan.ime.keyboard.glide.GlidePoint
import app.songyan.ime.keyboard.glide.PinyinGlideDecoder
import app.songyan.ime.keyboard.glide.SongyanGlideProfile
import app.songyan.ime.keyboard.session.InputMode
import app.songyan.ime.keyboard.session.InputSession
import app.songyan.ime.keyboard.support.EnglishNextWordModel
import app.songyan.ime.keyboard.support.EnglishSuggestionShaping
import app.songyan.ime.keyboard.support.ShiftState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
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
internal fun isSongyanPinyinSession(active: InputSession?): Boolean =
    active != null && SongyanGlideProfile.isSongyanPinyinPackage(active.engine.availableSchemas)

/**
 * Keeps [KeyboardView.glideTypingEnabled] gated on user preference, editor type, and Songyan Pinyin.
 * Runs on every render, so it only reads state; the first time glide becomes available the decoders
 * start loading in the background.
 */
internal fun KeyboardController.syncGlideAvailability() {
    val active = session.takeIf { ready }
    val profile = active?.selectedSchemaID?.let(SongyanGlideProfile::fromSchemaId)
    val allowed =
        glideTypingPref &&
            isGlideFieldAllowed(policy) &&
            isSongyanPinyinSession(active) &&
            SongyanGlideProfile.supportsLayout(layoutKind, isEnglishMode = englishInput) &&
            (englishInput || profile != null)
    if (allowed) {
        GlideDecoders.retainOnlyTemplatesFor(profile)
        GlideDecoders.prewarm(scope, profile)
    } else if (!glideTypingPref && keyboard.glideTypingEnabled) {
        GlideDecoders.trimMemory()
    }
    keyboard.glideTypingEnabled = allowed
}

/**
 * Decoders shared by every keyboard in the process. Their lexicons come from bundled resources and
 * take a moment to parse, so they are built once, off the main thread and off the engine queue.
 *
 * Cached geometric templates are released on [trimMemory] and when swipe typing is disabled, and
 * only the currently active Pinyin [SongyanGlideProfile] retains cached templates at any time.
 */
internal object GlideDecoders {
    private val english = lazy { EnglishGlideDecoder() }
    private val pinyinByProfile = ConcurrentHashMap<SongyanGlideProfile, PinyinGlideDecoder>()
    private val requested = ConcurrentHashMap.newKeySet<Any>()

    @Volatile
    private var activePinyinProfile: SongyanGlideProfile? = null

    /** Starts building the English decoder and [profile]'s, unless that was already asked for. */
    fun prewarm(
        scope: CoroutineScope,
        profile: SongyanGlideProfile?,
    ) {
        val needsEnglish = requested.add(ENGLISH)
        val pinyinProfile = profile?.takeIf { requested.add(it) }
        if (!needsEnglish && pinyinProfile == null) return
        scope.launch(Dispatchers.Default) {
            if (needsEnglish) english.value
            if (pinyinProfile != null) pinyinFor(pinyinProfile)
        }
    }

    /**
     * Keeps cached templates only for [profile], clearing template caches on any other already
     * instantiated Pinyin profile so inactive profiles do not retain multi-megabyte buffers.
     */
    fun retainOnlyTemplatesFor(profile: SongyanGlideProfile?) {
        if (activePinyinProfile == profile) return
        synchronized(this) {
            if (activePinyinProfile == profile) return
            activePinyinProfile = profile
            for ((otherProfile, decoder) in pinyinByProfile) {
                if (otherProfile != profile) {
                    decoder.clearTemplateCache()
                }
            }
        }
    }

    /**
     * Releases cached geometric templates across all initialized decoders without triggering lazy
     * initialization or discarding the parsed lexicons.
     */
    fun trimMemory() {
        if (!english.isInitialized() && pinyinByProfile.isEmpty()) return
        synchronized(this) {
            activePinyinProfile = null
            if (english.isInitialized()) english.value.clearTemplateCache()
            for (decoder in pinyinByProfile.values) {
                decoder.clearTemplateCache()
            }
        }
    }

    suspend fun english(): EnglishGlideDecoder =
        if (english.isInitialized()) english.value else withContext(Dispatchers.Default) { english.value }

    suspend fun pinyin(profile: SongyanGlideProfile): PinyinGlideDecoder {
        retainOnlyTemplatesFor(profile)
        return pinyinByProfile[profile] ?: withContext(Dispatchers.Default) { pinyinFor(profile) }
    }

    private fun pinyinFor(profile: SongyanGlideProfile): PinyinGlideDecoder =
        pinyinByProfile.computeIfAbsent(profile) { PinyinGlideDecoder(it) }

    private const val ENGLISH = "english"
}

/** What a live stroke left behind when it ended, for [restoreAfterGlide]. */
private class EndedGlide(
    val base: String?,
    val wasEnglishLive: Boolean,
)

/**
 * Ends the live stroke's state. Bumping [KeyboardController.liveGlidePreviewSeq] makes every preview
 * of the stroke that is still decoding or queued stale.
 */
private fun KeyboardController.endLiveGlide(): EndedGlide {
    val ended = EndedGlide(liveGlideBaseRawInput, liveGlideEnglishActive)
    liveGlidePreviewSeq++
    liveGlideActive = false
    liveGlideEnglishActive = false
    liveGlidePreviewJob?.cancel()
    liveGlidePreviewJob = null
    liveGlideBaseRawInput = null
    liveGlideLastEncoded = null
    return ended
}

/** Puts back what the live preview of an [ended] stroke replaced: the composition or the word row. */
private fun KeyboardController.restoreAfterGlide(ended: EndedGlide) {
    val base = ended.base
    if (base != null) {
        enqueue {
            val current = session.takeIf { ready } ?: return@enqueue
            current.replaceRawInput(base)
            render()
            scheduleTier3PauseTriggerIfEligible()
        }
    } else if (ended.wasEnglishLive) {
        scheduleEnglishSuggestions()
    } else {
        scheduleTier3PauseTriggerIfEligible()
    }
}

private fun KeyboardController.hasLiveGlide(): Boolean =
    liveGlideActive || liveGlidePreviewJob != null || liveGlideBaseRawInput != null || liveGlideEnglishActive

/**
 * Another input took over while a glide was live (UI thread only): the stroke is dropped and its
 * finish will do nothing. The composition is left as the preview made it, for callers that are about
 * to replace it anyway (a candidate pick, a hidden keyboard).
 */
internal fun KeyboardController.abandonLiveGlide() {
    if (!hasLiveGlide()) return
    if (liveGlideActive) liveGlideCancelled = true
    endLiveGlide()
}

/**
 * Like [abandonLiveGlide], and a Chinese preview's composition goes back to what it was before the
 * stroke, queued ahead of the input that took over.
 */
internal fun KeyboardController.revertLiveGlide() {
    if (!hasLiveGlide()) return
    if (liveGlideActive) liveGlideCancelled = true
    val base = endLiveGlide().base
    if (base != null && !retired) {
        enqueue {
            val current = session.takeIf { ready } ?: return@enqueue
            current.replaceRawInput(base)
            render()
        }
    }
}

/** Called once when a touch enters glide mode: starts a fresh stroke and pauses Tier-3. */
internal fun KeyboardController.handleGlideBegin() {
    endLiveGlide()
    liveGlideActive = true
    liveGlideCancelled = false
    cancelTier3PauseTrigger()
}

/** Restores pre-glide composition or English suggestions if an in-progress glide is cancelled. */
internal fun KeyboardController.handleGlideCancel() {
    liveGlideCancelled = false
    restoreAfterGlide(endLiveGlide())
}

private fun shapeGlideWord(
    word: String,
    shift: ShiftState,
): String =
    when {
        shift == ShiftState.LOCKED -> word.uppercase()
        shift.isActive && word.drop(1).none { it.isUpperCase() } -> EnglishSuggestionShaping.capitalizeFirst(word)
        else -> word
    }

/** Learned words and next-word boosts, read on the main thread for a decode on a worker. */
private class EnglishGlideContext(
    val learnedWords: List<EnglishNextWordModel.LearnedWord>,
    val bigramBoosts: Set<String>,
)

private fun KeyboardController.englishGlideContext(): EnglishGlideContext {
    if (policy.suppressesPrediction) return EnglishGlideContext(emptyList(), emptySet())
    val boosts =
        englishWords.previous?.let { prev ->
            englishNextWords.predictions(prev, limit = 5).mapTo(HashSet()) { it.lowercase() }
        } ?: emptySet()
    return EnglishGlideContext(englishNextWords.learnedWords(), boosts)
}

private suspend fun decodeEnglish(
    points: List<GlidePoint>,
    keyCenters: List<GlideKeyCenter>,
    context: EnglishGlideContext,
    limit: Int,
): List<String> {
    val decoder = GlideDecoders.english()
    return withContext(Dispatchers.Default) {
        val job = coroutineContext.job
        decoder
            .decode(points, keyCenters, context.learnedWords, context.bigramBoosts, limit) { !job.isActive }
            .map { it.text }
    }
}

private suspend fun decodePinyin(
    profile: SongyanGlideProfile,
    points: List<GlidePoint>,
    keyCenters: List<GlideKeyCenter>,
    limit: Int,
): String? {
    val decoder = GlideDecoders.pinyin(profile)
    return withContext(Dispatchers.Default) {
        val job = coroutineContext.job
        decoder.decode(points, keyCenters, limit) { !job.isActive }.firstOrNull()?.text
    }
}

/**
 * Live candidate preview while gliding: decodes the in-progress trajectory off the main thread
 * and updates English suggestions or Chinese composition candidates atomically without committing.
 * Only the newest update may touch the engine: an older one still decoding or already queued finds
 * its sequence number superseded and does nothing.
 */
internal fun KeyboardController.handleGlideUpdate(
    points: List<GlidePoint>,
    keyCenters: List<GlideKeyCenter>,
) {
    if (!liveGlideActive || glideFinishInFlight > 0 || points.size < 4 || keyCenters.isEmpty()) return
    val expectedGeneration = generation
    val seq = ++liveGlidePreviewSeq
    val current = {
        !retired &&
            liveGlideActive &&
            glideFinishInFlight == 0 &&
            generation == expectedGeneration &&
            liveGlidePreviewSeq == seq
    }
    cancelTier3PauseTrigger()
    liveGlidePreviewJob?.cancel()
    liveGlidePreviewJob =
        scope.launch {
            val active = session.takeIf { ready } ?: return@launch
            if (!isGlideFieldAllowed(policy) || !isSongyanPinyinSession(active)) return@launch
            val isEnglish = active.mode == InputMode.ENGLISH || active.snapshot.isAsciiMode
            if (!SongyanGlideProfile.supportsLayout(layoutKind, isEnglishMode = isEnglish)) return@launch
            if (isEnglish) {
                if (policy.suppressesPrediction) return@launch
                val words = decodeEnglish(points, keyCenters, englishGlideContext(), EnglishSuggestionShaping.LIMIT)
                if (!current() || words.isEmpty()) return@launch
                val shift = active.shiftState
                liveGlideEnglishActive = true
                englishSuggestions = words.map { shapeGlideWord(it, shift) }
                render()
            } else {
                val profile = SongyanGlideProfile.fromSchemaId(active.selectedSchemaID) ?: return@launch
                val top = decodePinyin(profile, points, keyCenters, limit = 1) ?: return@launch
                if (!current()) return@launch
                enqueue {
                    if (!current()) return@enqueue
                    val engineSession = session.takeIf { ready } ?: return@enqueue
                    val encoded = encodeGlideForLayout(top, keyCenters)
                    if (encoded == liveGlideLastEncoded) return@enqueue
                    if (liveGlideBaseRawInput == null) {
                        val snapshot = engineSession.snapshot
                        if (snapshot.isComposing && snapshot.preeditSelStart != 0) return@enqueue
                        if (!restoreLockBeforeInput(engineSession) || !current()) return@enqueue
                        liveGlideBaseRawInput =
                            if (engineSession.snapshot.isComposing) engineSession.snapshot.rawInput else ""
                    }
                    val base = liveGlideBaseRawInput ?: return@enqueue
                    if (engineSession.replaceRawInput(base + encoded)) {
                        if (current()) liveGlideLastEncoded = encoded
                        render()
                    }
                }
            }
        }
}

private fun encodeGlideForLayout(
    decoded: String,
    keyCenters: List<GlideKeyCenter>,
): String {
    if (keyCenters.none { it.ch != it.transport }) return decoded
    val transportByLetter = keyCenters.associate { it.ch.lowercaseChar() to it.transport }
    return buildString(decoded.length) {
        for (ch in decoded) append(transportByLetter[ch.lowercaseChar()] ?: ch)
    }
}

/**
 * Handles a completed glide gesture from [KeyboardView]: routes to English or the active Songyan
 * Pinyin profile (Full Pinyin / Xiaohe / Ziranma / Microsoft double-pinyin).
 *
 * Finishes enqueue directly onto the controller's FIFO operation queue (performing the heavy decode
 * on [Dispatchers.Default] inside that slot), so rapid consecutive glides and roll-over keys
 * (Space / Backspace / candidate taps) always observe strict input order without races.
 */
internal fun KeyboardController.handleGlideFinish(
    points: List<GlidePoint>,
    keyCenters: List<GlideKeyCenter>,
) {
    if (liveGlideCancelled) {
        liveGlideCancelled = false
        return
    }
    if (points.size < 2 || keyCenters.isEmpty()) {
        handleGlideCancel()
        return
    }
    val ended = endLiveGlide()
    val capturedBase = ended.base
    val expectedGeneration = generation
    glideFinishInFlight++
    enqueue {
        try {
            if (retired || generation != expectedGeneration) return@enqueue
            val active = session.takeIf { ready } ?: return@enqueue
            if (!isGlideFieldAllowed(policy) || !isSongyanPinyinSession(active)) return@enqueue
            val isEnglish = active.mode == InputMode.ENGLISH || active.snapshot.isAsciiMode
            if (!SongyanGlideProfile.supportsLayout(layoutKind, isEnglishMode = isEnglish)) return@enqueue
            if (isEnglish) {
                val words = decodeEnglish(points, keyCenters, englishGlideContext(), EnglishSuggestionShaping.LIMIT + 1)
                if (retired || generation != expectedGeneration) return@enqueue
                if (words.isEmpty()) {
                    if (ended.wasEnglishLive) scheduleEnglishSuggestions()
                    return@enqueue
                }
                val current = session.takeIf { ready } ?: return@enqueue
                applyEnglishGlideResult(current, words)
            } else {
                val profile = SongyanGlideProfile.fromSchemaId(active.selectedSchemaID) ?: return@enqueue
                val top = decodePinyin(profile, points, keyCenters, limit = 3)
                if (retired || generation != expectedGeneration) return@enqueue
                val current = session.takeIf { ready } ?: return@enqueue
                if (top == null) {
                    revertToBase(current, capturedBase)
                    scheduleTier3PauseTriggerIfEligible()
                    return@enqueue
                }
                val encoded = encodeGlideForLayout(top, keyCenters)
                if (!restoreLockBeforeInput(current)) {
                    revertToBase(current, capturedBase)
                    return@enqueue
                }
                settleGlideEnglishCommit()
                if (capturedBase != null) {
                    val targetRaw = capturedBase + encoded
                    val appliedLen =
                        if (current.snapshot.rawInput == targetRaw || current.replaceRawInput(targetRaw)) {
                            encoded.length
                        } else {
                            (current.snapshot.rawInput.length - capturedBase.length).coerceAtLeast(0)
                        }
                    if (current.snapshot.isComposing && appliedLen > 0) {
                        lastGlideStrokeLengths.addLast(appliedLen)
                    } else if (!current.snapshot.isComposing) {
                        lastGlideStrokeLengths.clear()
                    }
                    render()
                } else {
                    applyPinyinGlideResult(current, encoded)
                }
                scheduleTier3PauseTriggerIfEligible()
            }
        } finally {
            if (generation == expectedGeneration) {
                glideFinishInFlight = (glideFinishInFlight - 1).coerceAtLeast(0)
            }
        }
    }
}

/** A live preview replaced the composition with [base] + its guess: put [base] back. */
private suspend fun KeyboardController.revertToBase(
    active: InputSession,
    base: String?,
) {
    if (base == null) return
    active.replaceRawInput(base)
    render()
}

private suspend fun KeyboardController.applyEnglishGlideResult(
    active: InputSession,
    rawWords: List<String>,
) {
    if (rawWords.isEmpty()) return
    // A second glide confirms the first word before writing its own.
    settleGlideEnglishCommit()
    val shift = active.shiftState
    val shapedWords = rawWords.map { shapeGlideWord(it, shift) }
    val top = shapedWords.first()
    val before = callbacks.contextBeforeCursor(1)
    val needsLeadingSpace = before != null && before.isNotEmpty() && shouldAutoSpaceBeforeGlide(before.last())
    val inserted = if (needsLeadingSpace) " $top" else top
    val previousWord = englishWords.previous

    // Commit as a single literal edit; then replace the word-tracker state with the completed word
    // and cancel any completion query that noteCommitForEnglishWord just scheduled so our glide
    // alternates stay visible instead of being overwritten 30 ms later.
    active.insertLiteral(inserted)
    active.consumeOneShotShift()
    englishQueryJob?.cancel()
    englishQueryJob = null
    englishDocumentGeneration++
    // The tracker sees the word as finished: the space after it is pending (see LastGlideEnglishCommit).
    englishWords.reset()
    englishWords.note("$top ", learn = false)
    val alternates = shapedWords.drop(1).distinct().take(EnglishSuggestionShaping.LIMIT)
    lastGlideEnglishCommit =
        LastGlideEnglishCommit(
            inserted = inserted,
            hadLeadingSpace = needsLeadingSpace,
            alternates = alternates,
            word = top,
            previousWord = previousWord,
            learns = !policy.suppressesLearning && !privateDirectInput,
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
    active.appendRawInput(pinyin)
    if (active.snapshot.isComposing) {
        lastGlideStrokeLengths.addLast(pinyin.length)
    } else {
        lastGlideStrokeLengths.clear()
    }
    render()
}

/**
 * The input after an English glide arrived (or the glide's record is dropped for another reason):
 * the glided word is confirmed and learned. Only [tryUndoGlideOnBackspace] discards it unlearned.
 */
internal fun KeyboardController.settleGlideEnglishCommit() {
    val last = lastGlideEnglishCommit ?: return
    lastGlideEnglishCommit = null
    last.learnInto(englishNextWords)
}

/**
 * Called on the queue before [text] is typed: settles the glided word, and when [text] starts a new
 * word in English input it first types the space the glide left pending.
 */
internal suspend fun KeyboardController.typePendingGlideSpace(
    active: InputSession?,
    text: String,
) {
    val last = lastGlideEnglishCommit ?: return
    settleGlideEnglishCommit()
    if (active == null || !LastGlideEnglishCommit.startsNewWord(text)) return
    if (active.mode != InputMode.ENGLISH && !active.snapshot.isAsciiMode) return
    val context = callbacks.contextBeforeCursor(last.inserted.length)
    if (context == null || !context.endsWith(last.inserted)) return
    active.insertLiteral(" ")
}

/**
 * Single-tap Backspace undo for glide typing:
 * - If a glided Chinese stroke is at the tail of the composition, deletes that stroke at once.
 * - If an English word was just glided, deletes the whole word (plus its automatic leading space)
 *   and forgets it without learning it.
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
 * bar, keeping any automatic leading space intact. The alternate becomes the word that is learned
 * once confirmed.
 */
internal suspend fun KeyboardController.tryReplaceGlideAlternate(chosen: String): Boolean {
    val lastEn = lastGlideEnglishCommit ?: return false
    if (chosen !in lastEn.alternates) return false
    val replaced = lastEn.replacedBy(chosen)
    if (!callbacks.replaceBeforeCursor(lastEn.inserted, replaced.inserted)) {
        lastGlideEnglishCommit = null
        return false
    }
    lastGlideEnglishCommit = replaced
    englishWords.reset()
    englishWords.note("$chosen ", learn = false)
    englishSuggestions = emptyList()
    render()
    return true
}

internal fun shouldAutoSpaceBeforeGlide(previousChar: Char): Boolean =
    previousChar.isLetterOrDigit() || previousChar in ".,!?;:)]}\"'"
