package app.songyan.ime.ime

import app.songyan.ime.candidate.AmbiguitySpellingPicker
import app.songyan.ime.keyboard.display.ReadingInputCoverage
import app.songyan.ime.keyboard.engine.AmbiguityLeadingOption
import app.songyan.ime.keyboard.engine.AmbiguityLockMode
import app.songyan.ime.keyboard.engine.AmbiguitySpellingsReport
import app.songyan.ime.keyboard.engine.CandidateReadingFilter
import app.songyan.ime.keyboard.engine.EngineSnapshot
import app.songyan.ime.keyboard.engine.ReadingCandidate
import app.songyan.ime.keyboard.engine.ReadingRailRequest
import app.songyan.ime.keyboard.engine.SpellingRailChoices
import app.songyan.ime.keyboard.layout.KeyAction
import app.songyan.ime.keyboard.session.InputMode
import app.songyan.ime.keyboard.session.InputSession
import app.songyan.ime.keyboard.support.T9PunctuationCycle
import app.songyan.ime.layout.CompactSpellingLayout
import kotlinx.coroutines.CancellationException

/**
 * An idle tap on the 9-key first key. The leading rail types the first three quick symbols, so
 * this key cycles the rest: a repeat inside [T9PunctuationCycle.INTERVAL] replaces the symbol the
 * previous tap typed (never appends), and the engine/editor context decides whether that write
 * actually landed.
 */
internal suspend fun KeyboardController.handleT9FirstKey() {
    val active = session
    val revision = active?.compositionRevision ?: 0
    val marksAscii = asciiMarksNow
    val context = callbacks.contextBeforeCursor(T9PunctuationCycle.CONTEXT_LIMIT)
    // The shared cycle is expressed in seconds; uptimeMillis is milliseconds.
    val now = uptimeSeconds()
    val symbols = mainDefinition()?.effectiveT9QuickSymbols(t9QuickSymbols) ?: t9QuickSymbols
    val decision = t9FirstKey.tap(false, symbols, marksAscii, context, now, revision)
    if (decision !is T9FirstKeyState.Decision.Cycle) return
    val edit = decision.edit
    if (edit.replacing != null) callbacks.delete()
    callbacks.commit(edit.text, false)
    // The commit was dispatched: some InputConnection implementations (Compose text fields)
    // return false while still accepting the text, so the attempt is the write proof here. The
    // tap-side document check still refuses to replace a symbol that is not at the cursor.
    t9FirstKey.recordAccepted(edit.text, true, uptimeSeconds(), revision)
}

/** Seconds since boot: the unit the punctuation cycle's 0.8 s interval is expressed in. */
internal fun KeyboardController.uptimeSeconds(): Double = android.os.SystemClock.uptimeMillis() / 1000.0

internal fun KeyboardController.rememberReadings(entries: List<ReadingCandidate>) {
    for (entry in entries) {
        if (!entry.readingsComplete) continue
        for (path in entry.readingPaths.orEmpty()) {
            if (path.size != entry.text.length) continue
            entry.text.forEachIndexed { index, character ->
                val known = knownReadings.getOrPut(character) { ArrayList() }
                if (path[index] !in known) known += path[index]
            }
        }
    }
    // Bounded: the map only has to help the next few compositions.
    if (knownReadings.size > MAX_KNOWN_READINGS) knownReadings.clear()
}

/**
 * Whether the readings and spelling choices have anything to say right now: a Chinese composition on
 * the letters page of the nine-key layout (its rail) or of a 14 / 18-key layout (the reading row, or
 * the inline readings of the candidate row).
 */
internal fun KeyboardController.railEligible(active: InputSession?): Boolean =
    active != null &&
        layoutKind.showsReadings &&
        page == null &&
        active.compactSpellingLayout &&
        active.mode == InputMode.CHINESE &&
        active.snapshot.isComposing &&
        !active.snapshot.isAsciiMode

/** The items in display order; the nine-key rail, the row and the inline readings all show every one. */
internal fun KeyboardController.railItems(): List<RailItem> = T9RailPolicy.items(railChoices, microsoftIngLabel())

private fun KeyboardController.microsoftIngLabel(): String? {
    val active = session ?: return null
    val swipe = mergedSwipe ?: return null
    val ing = MicrosoftIng.forLayout(active.selectedSchemaID, swipe.alphabet, active.layout) ?: return null
    if (!ing.canAppend(active.snapshot, mainDefinition().id)) return null
    return microsoftIngHint
}

internal fun KeyboardController.clearRail() {
    if (!railChoices.isEmpty ||
        readingFilter.revision != -1 ||
        ambiguityPicker.phase != AmbiguitySpellingPicker.Phase.IDLE
    ) {
        railChoices = SpellingRailChoices()
        readingFilter.reset(-1)
        ambiguityPicker.clear()
    }
    railRevision = -1
    railEpoch += 1
    candidatesFiltered = false
    pageReadings = emptyList()
}

/**
 * The unconfirmed tail of [snapshot.rawInput] that the active candidate list spells.
 * After a partial selection on 9-key (e.g. confirming `思` from `744264`), `rawInput` still holds
 * all 6 digits while candidate readings only spell the remaining `4264` segment.
 */
internal fun activeSegmentRawInput(
    snapshot: EngineSnapshot,
    report: AmbiguitySpellingsReport?,
): String {
    val raw = snapshot.rawInput
    if (raw.isEmpty()) return raw
    if (report != null && report.revisionInput == raw && report.segment.first in 0 until raw.length) {
        return raw.substring(report.segment.first)
    }
    if (snapshot.preeditSelStart > 0 && snapshot.preedit.isNotEmpty()) {
        val bytes = snapshot.preedit.toByteArray(Charsets.UTF_8)
        if (snapshot.preeditSelStart < bytes.size) {
            val tail =
                String(bytes, snapshot.preeditSelStart, bytes.size - snapshot.preeditSelStart, Charsets.UTF_8)
                    .filterNot { it == ' ' || it == '\'' }
            if (tail.isNotEmpty() && tail.all { it.code < 0x80 } && raw.endsWith(tail)) {
                return tail
            }
        }
    }
    return raw
}

/** What the typed 9-key input can be read as: the keys each letter is on, for [input]. */
internal fun KeyboardController.readingCoverage(input: String): ReadingInputCoverage? {
    val keys = readingKeyMaps.getOrPut(layoutKind) { CompactSpellingLayout.readingKeyMap(mainDefinition()) }
    return ReadingInputCoverage.of(input, keys, exactTokenLetters())
}

/** Exact-pick token to letter for the running merged-key layout; empty on the phone keypad. */
internal fun KeyboardController.exactTokenLetters(): Map<Char, Char> =
    mergedSwipe
        ?.takeIf { it.useExactTokens }
        ?.fold
        ?.exactTokens
        ?.entries
        ?.associate { (letter, token) -> token to letter }
        .orEmpty()

/** Re-queries the engine-backed rail once per composition revision, never per frame. */
internal fun KeyboardController.scheduleReadingRail(
    active: InputSession?,
    snapshot: EngineSnapshot,
) {
    if (page != null || active == null || !snapshot.isComposing) {
        clearRail()
        return
    }
    if (!railEligible(active)) return
    if (active.engine.isNativeImeActive) {
        if (railRevision == active.compositionRevision) return
        val nativeRail = active.engine.nativeRailSnapshot
        applyNativeImeRailIfActive(
            active = active,
            rawInput = nativeRail?.rawInput ?: snapshot.rawInput,
            lockedEndByte = nativeRail?.lockedEndByte ?: 0,
            options =
                nativeRail?.options.orEmpty().map {
                    NativeRailOption(it.spelling, it.spanStart, it.spanEnd)
                },
            isComposing = nativeRail?.isComposing ?: snapshot.isComposing,
            nativeMiddlewareActive = true,
            lockedSpellings = nativeRail?.lockedSpellings.orEmpty(),
            repaint = true,
        )
        return
    }
    if (railRevision == active.compositionRevision) return
    // The rail renders again for the key that changed the composition; the key's latency ends there.
    val perfToken = ImePerf.keyFollowUpQueued()
    enqueue {
        try {
            refreshReadingRail(active)
        } finally {
            ImePerf.keyFollowUpDone(perfToken)
        }
    }
}

/** How many readings the first read takes, and the bounded step each engine hop reads. */
private const val READING_PREFETCH = 16
private const val READING_QUANTUM = 8

/** A filtered read keeps scanning until this many matches exist, but never past [READING_SCAN_LIMIT]. */
private const val FILTERED_ROW_TARGET = 16
private const val READING_SCAN_LIMIT = 192

internal suspend fun KeyboardController.refreshReadingRail(active: InputSession) {
    if (!railEligible(active)) return
    val revision = active.compositionRevision
    if (railRevision == revision) return
    // A press already waiting changes the composition again: reading for this one would only delay
    // it. The refresh goes behind the press, which then finds the rail current or schedules anew.
    if (queuedPresses > 0) {
        enqueue { refreshReadingRail(active) }
        return
    }
    railRevision = revision
    val snapshot = active.snapshot
    if (readingFilter.revision != revision) {
        readingFilter.reset(revision)
    }
    readingFilter.setCoverage(readingCoverage(activeSegmentRawInput(snapshot, ambiguityPicker.report)))
    val lock = ambiguityPicker.lock
    // A lock in force keeps its restore token while the input matches; continued typing releases
    // the active overlay (keeping locked prefix history for Backspace) so the new tail queries fresh.
    var locked = ambiguityPicker.phase == AmbiguitySpellingPicker.Phase.LOCKED && lock != null
    if (locked && lock!!.rewrittenInput != snapshot.rawInput) {
        ambiguityPicker.releaseActiveLockForContinuedInput()
        locked = false
    }
    // The unfiltered prefetch and the highlighted candidate's own page are known before reading, so
    // they share the spelling report's engine turn.
    val from = readingFilter.nextIndex
    val prefetch =
        if (!readingFilter.isFiltering &&
            readingFilter.hasMore &&
            !readingFilter.readFailed &&
            from < READING_PREFETCH
        ) {
            READING_PREFETCH - from
        } else {
            0
        }
    // The highlighted candidate may sit past the loaded readings: read its own page too, so its
    // reading (not the commonest syllable of its keys) spells the field.
    val pageStart = if (snapshot.pageSize > 0) snapshot.pageIndex * snapshot.pageSize else 0
    val pageAhead = snapshot.pageSize > 0 && pageStart >= from + prefetch
    val read =
        active.readReadingRail(
            ReadingRailRequest(
                spellings = !locked,
                readFrom = from,
                readCount = prefetch,
                pageFrom = pageStart,
                pageCount = if (pageAhead) snapshot.pageSize else 0,
            ),
        )
    if (active.compositionRevision != revision) return
    if (!locked) {
        ambiguityPicker.update(read.spellings?.getOrThrow(), revision, isEligible = true)
        readingFilter.setCoverage(readingCoverage(activeSegmentRawInput(snapshot, ambiguityPicker.report)))
    }
    read.readings?.let { appendReadings(it, revision, prefetch) }
    loadReadings(active, revision)
    val pageReads =
        when {
            pageAhead -> read.page?.getOrThrow().orEmpty()
            // A short prefetch ended the list before the page; it is read as before (past the end).
            snapshot.pageSize > 0 && pageStart >= readingFilter.nextIndex ->
                active.readCandidatesWithReadings(pageStart, snapshot.pageSize).orEmpty()
            else -> emptyList()
        }
    if (active.compositionRevision != revision) return
    rememberReadings(readingFilter.entries + pageReads)
    pageReadings = readingFilter.entries + pageReads
    // A press that arrived during the read renders next and draws this rail anyway.
    publishRail(active, revision, repaint = queuedPresses == 0)
}

/** Appends a prefetch in [READING_QUANTUM] steps, so a short step still marks the real end. */
private fun KeyboardController.appendReadings(
    result: Result<List<ReadingCandidate>?>,
    revision: Int,
    requested: Int,
) {
    val entries =
        result.getOrElse {
            readingFilter.failed()
            return
        } ?: run {
            // The engine cannot prove readings: there is nothing more to ask for.
            readingFilter.append(emptyList(), READING_QUANTUM, revision)
            return
        }
    var offset = 0
    while (offset < requested) {
        val step = entries.subList(minOf(offset, entries.size), minOf(offset + READING_QUANTUM, entries.size))
        readingFilter.append(step, READING_QUANTUM, revision)
        if (!readingFilter.hasMore) return
        offset += READING_QUANTUM
    }
}

/**
 * Reads real candidates with their proven readings. While nothing is chosen the first few are
 * enough to offer readings; a chosen reading runs one bounded single-pass scan up to
 * [READING_SCAN_LIMIT] until [FILTERED_ROW_TARGET] matches exist or the list ends.
 */
private suspend fun KeyboardController.loadReadings(
    active: InputSession,
    revision: Int,
) {
    loadReadingsForFilter(active, readingFilter, revision)
}

internal suspend fun loadReadingsForFilter(
    active: InputSession,
    readingFilter: CandidateReadingFilter,
    revision: Int,
) {
    if (readingFilter.isFiltering) {
        if (!readingFilter.hasMore || readingFilter.readFailed) return
        val from = readingFilter.nextIndex
        val neededMatches = FILTERED_ROW_TARGET - readingFilter.matches.size
        val remainingScan = READING_SCAN_LIMIT - from
        if (neededMatches <= 0 || remainingScan <= 0 || active.compositionRevision != revision) return
        val scan =
            try {
                active.scanFilteredReadings(
                    fromIndex = from,
                    maxScan = remainingScan,
                    targetMatches = neededMatches,
                    prefix = readingFilter.prefix,
                    prefixEndsTyped = readingFilter.prefixEndsTyped,
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                readingFilter.failed()
                return
            } ?: run {
                // The engine cannot prove readings: there is nothing more to ask for.
                readingFilter.append(emptyList(), hasMore = false, revision = revision)
                return
            }
        if (active.compositionRevision != revision) return
        readingFilter.append(scan.entries, hasMore = scan.hasMore, revision = revision)
        return
    }
    while (readingFilter.hasMore && !readingFilter.readFailed) {
        val from = readingFilter.nextIndex
        if (from >= READING_PREFETCH || active.compositionRevision != revision) return
        val page =
            try {
                active.readCandidatesWithReadings(from, READING_QUANTUM)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                readingFilter.failed()
                return
            } ?: run {
                // The engine cannot prove readings: there is nothing more to ask for.
                readingFilter.append(emptyList(), READING_QUANTUM, revision)
                return
            }
        if (active.compositionRevision != revision) return
        readingFilter.append(page, READING_QUANTUM, revision)
    }
}

/**
 * Scans further engine candidates for an active reading filter when the user expands or scrolls
 * past the initial row of matches, in one bounded pass per burst so rare readings stay responsive.
 */
internal suspend fun KeyboardController.loadMoreFilteredReadings(
    active: InputSession,
    revision: Int,
) {
    val appended = loadMoreFilteredReadingsForFilter(active, readingFilter, revision)
    if (appended.isNotEmpty() && active.compositionRevision == revision) {
        rememberReadings(appended)
        pageReadings = readingFilter.entries
    }
}

internal suspend fun loadMoreFilteredReadingsForFilter(
    active: InputSession,
    readingFilter: CandidateReadingFilter,
    revision: Int,
): List<ReadingCandidate> {
    if (!readingFilter.isFiltering || readingFilter.revision != revision) return emptyList()
    if (!readingFilter.hasMore || readingFilter.readFailed) return emptyList()
    if (active.compositionRevision != revision) return emptyList()
    val from = readingFilter.nextIndex
    val scan =
        try {
            active.scanFilteredReadings(
                fromIndex = from,
                maxScan = READING_SCAN_LIMIT,
                targetMatches = FILTERED_ROW_TARGET,
                prefix = readingFilter.prefix,
                prefixEndsTyped = readingFilter.prefixEndsTyped,
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            readingFilter.failed()
            return emptyList()
        } ?: run {
            readingFilter.append(emptyList(), hasMore = false, revision = revision)
            return emptyList()
        }
    if (active.compositionRevision != revision) return emptyList()
    readingFilter.append(scan.entries, hasMore = scan.hasMore, revision = revision)
    return scan.entries
}

/**
 * Resolves the rail against the same evidence taps are validated against, and repaints on a change.
 * True when it rendered.
 */
internal fun KeyboardController.publishRail(
    active: InputSession,
    revision: Int,
    repaint: Boolean = true,
): Boolean {
    val snapshot = active.snapshot
    val resolved =
        SpellingRailChoices.resolve(
            eligible = railEligible(active),
            input = snapshot.rawInput,
            revision = revision,
            report = ambiguityPicker.report,
            reportRevision = ambiguityPicker.revision,
            lockedOption = ambiguityPicker.lock?.takeIf { ambiguityPicker.canUndoLock }?.chosenOption,
            lockedInput = ambiguityPicker.lock?.rewrittenInput,
            readings = readingFilter,
        )
    val marked = compositionText(active, snapshot)
    if (resolved != railChoices || marked != lastMarked || candidatesFiltered != readingFilterShowing(active)) {
        railChoices = resolved
        if (repaint) {
            render()
            return true
        }
    }
    return false
}

/** The candidates the reading filter leaves, while a reading is chosen for the live composition. */
internal fun KeyboardController.readingFilterShowing(active: InputSession?): Boolean =
    active != null &&
        railEligible(active) &&
        readingFilter.isFiltering &&
        readingFilter.revision == active.compositionRevision

/**
 * What a rail tap does, bound to the evidence the item was drawn from: a spelling must still be one
 * the live report offers, a reading must still extend the chosen readings. Anything stale is dropped.
 */
internal suspend fun KeyboardController.applyRailChoice(
    position: Int,
    label: String,
) {
    val active = session.takeIf { ready } ?: return
    if (!railEligible(active)) return
    val item = railItems().getOrNull(position)
    if (item == null || item.label != label || item.selected) return
    val revision = active.compositionRevision
    when (item.kind) {
        RailKind.ING -> dispatch(MicrosoftIng.code)
        RailKind.LOCK -> selectAmbiguityOption(active, item.label)
        RailKind.READING -> {
            if (readingFilter.revision != revision || item.label !in readingFilter.options) return
            readingFilter.select(item.label)
            railEpoch += 1
            loadReadings(active, revision)
            if (!publishRail(active, revision)) render()
        }
        else -> Unit
    }
}

/** Applies a spelling option the engine proved; the lock is recorded so Delete can restore the original input. */
private suspend fun KeyboardController.selectAmbiguityOption(
    active: InputSession,
    option: String,
) {
    val report = ambiguityPicker.report
    val segment = report?.segmentFor(option)
    if (report == null ||
        segment == null ||
        ambiguityPicker.phase != AmbiguitySpellingPicker.Phase.AVAILABLE ||
        !ambiguityPicker.accepts(option, active.compositionRevision, active.snapshot.rawInput)
    ) {
        ambiguityPicker.fail(AmbiguitySpellingPicker.Problem.STALE)
        flashProblem()
        railRevision = -1
        render()
        return
    }
    val originalInput = report.revisionInput
    // The input holds a private code for the reading until the lock below records which one it is, so
    // the field must not be drawn from it in between; every path below draws.
    applyingReading = !active.engine.isNativeImeActive
    val outcome =
        try {
            active.applyAmbiguityOption(option, originalInput, segment)
        } finally {
            applyingReading = false
        }
    if (outcome.isSuccess) {
        if (active.engine.isNativeImeActive) {
            // Native songyan_ime owns chained prefix locks and Backspace unlock natively.
            // applyAmbiguityOption already triggered onUpdate -> scheduleReadingRail for the new
            // revision; only force a refresh when the rail has not yet caught up.
            if (railRevision != active.compositionRevision) {
                railRevision = -1
                render()
            }
            return
        }
        val rewritten = active.snapshot.rawInput
        val suffix = originalInput.toByteArray(Charsets.UTF_8).size - (segment.last + 1)
        val end = maxOf(segment.first, rewritten.toByteArray(Charsets.UTF_8).size - suffix)
        ambiguityPicker.markLocked(
            option = option,
            originalInput = originalInput,
            originalSegment = segment,
            rewrittenInput = rewritten,
            rewrittenSegment = segment.first until end,
            lockMode = report.lockMode,
            continuationDelimiter = report.continuationDelimiter,
        )
    } else {
        ambiguityPicker.fail(AmbiguitySpellingPicker.problemOf(outcome) ?: AmbiguitySpellingPicker.Problem.FAILED)
        flashProblem()
    }
    railRevision = -1
    render()
}

/**
 * Undoes the lock: the locked segment goes back to the code that was typed. A failure keeps the
 * lock and says so, so the next key never lands after an alias and produces a mixed code.
 */
internal suspend fun KeyboardController.undoAmbiguityLock(active: InputSession): Boolean {
    val lock = ambiguityPicker.lock
    if (lock == null || !railEligible(active)) {
        ambiguityPicker.clear()
        return false
    }
    val original = lock.originalInput.toByteArray(Charsets.UTF_8)
    val reduced =
        String(
            original,
            lock.originalSegment.first,
            lock.originalSegment.last + 1 - lock.originalSegment.first,
            Charsets.UTF_8,
        )
    val outcome = active.restoreAmbiguity(lock.rewrittenInput, lock.rewrittenSegment, lock.chosenOption, reduced)
    railRevision = -1
    if (outcome.isSuccess) {
        ambiguityPicker.markUnlocked()
        render()
        return true
    }
    ambiguityPicker.markRestoreFailed(AmbiguitySpellingPicker.Problem.RESTORE_FAILED)
    flashProblem()
    render()
    return false
}

/** Delete while a rail choice is in force undoes the newest one first. True when it did. */
internal suspend fun KeyboardController.undoRailChoice(active: InputSession): Boolean {
    if (!railEligible(active)) return false
    // Native songyan_ime handles Backspace unlock -> delete -> unconfirm atomically in C++.
    if (active.engine.isNativeImeActive) return false
    if (readingFilter.isFiltering && readingFilter.revision == active.compositionRevision) {
        readingFilter.undoSelection()
        railEpoch += 1
        if (!publishRail(active, active.compositionRevision)) render()
        return true
    }
    if (ambiguityPicker.phase == AmbiguitySpellingPicker.Phase.LOCKED) {
        undoAmbiguityLock(active)
        return true
    }
    return undoTrailingLockedPrefixIfNeeded(active)
}

/**
 * Keeps a locked syllable in place when the user continues typing digits or the syllable separator
 * `'`. For an alias lock sitting at the end of raw input, inserts the schema's non-space delimiter
 * before a new digit so librime keeps the locked alias separated from the next syllable while
 * retaining the lock in [AmbiguitySpellingPicker.lockedPrefixes] for Backspace restoration.
 */
internal suspend fun KeyboardController.prepareLockForContinuedCode(
    active: InputSession,
    code: String,
) {
    if (active.engine.isNativeImeActive) return
    if (ambiguityPicker.phase != AmbiguitySpellingPicker.Phase.LOCKED) return
    val lock = ambiguityPicker.lock
    if (lock == null || !railEligible(active)) {
        ambiguityPicker.clear()
        return
    }
    val raw = active.snapshot.rawInput
    val rawByteCount = raw.toByteArray(Charsets.UTF_8).size
    val needsDelimiter =
        lock.lockMode == AmbiguityLockMode.TOKEN_ALIAS &&
            lock.rewrittenSegment.last + 1 == rawByteCount
    val delimiter = lock.continuationDelimiter
    ambiguityPicker.releaseActiveLockForContinuedInput()
    if (needsDelimiter && !delimiter.isNullOrEmpty() && code != delimiter && !raw.endsWith(delimiter)) {
        active.tap(KeyAction.Code(delimiter))
    }
}

/**
 * When Backspace reaches the trailing boundary of a persisted locked alias (`90xxx` or `90xxx'`),
 * restores its original reduced digits rather than letting librime slice one byte off the alias.
 */
private suspend fun KeyboardController.undoTrailingLockedPrefixIfNeeded(active: InputSession): Boolean {
    if (!railEligible(active)) return false
    val raw = active.snapshot.rawInput
    val match = ambiguityPicker.matchingTrailingPrefixLock(raw) ?: return false
    val original = match.lock.originalInput.toByteArray(Charsets.UTF_8)
    val start = match.lock.originalSegment.first
    val length = match.lock.originalSegment.last + 1 - start
    if (start < 0 || length <= 0 || start + length > original.size) {
        ambiguityPicker.popTrailingPrefixLock()
        return false
    }
    val reduced = String(original, start, length, Charsets.UTF_8)
    val outcome = active.restoreAmbiguity(raw, match.segment, match.lock.chosenOption, reduced)
    if (outcome.isSuccess) {
        ambiguityPicker.popTrailingPrefixLock()
        railRevision = -1
        render()
        return true
    }
    return false
}

/** Before another code key: a lock in force is restored first, and the key is typed only on success. */
internal suspend fun KeyboardController.restoreLockBeforeInput(active: InputSession): Boolean {
    if (ambiguityPicker.phase != AmbiguitySpellingPicker.Phase.LOCKED) return true
    if (!railEligible(active)) {
        ambiguityPicker.clear()
        return true
    }
    return undoAmbiguityLock(active)
}

private fun KeyboardController.flashProblem() {
    val text =
        when (ambiguityPicker.problem) {
            AmbiguitySpellingPicker.Problem.STALE -> R.string.ime_ambiguity_stale
            AmbiguitySpellingPicker.Problem.UNSUPPORTED -> R.string.ime_ambiguity_unsupported
            AmbiguitySpellingPicker.Problem.INVALID -> R.string.ime_ambiguity_invalid
            AmbiguitySpellingPicker.Problem.ROLLBACK_UNVERIFIED -> R.string.ime_ambiguity_rollback
            AmbiguitySpellingPicker.Problem.RESTORE_FAILED -> R.string.ime_ambiguity_restore_failed
            AmbiguitySpellingPicker.Problem.FAILED, AmbiguitySpellingPicker.Problem.TRUNCATED, null ->
                R.string.ime_ambiguity_failed
        }
    candidates.flash(context.getString(text))
}

/** One selectable syllable chip delivered by the native `songyan_ime` middleware. */
internal data class NativeRailOption(
    val spelling: String,
    val spanStart: Int,
    val spanEnd: Int,
)

/**
 * Populates the 9-key disambiguation rail directly from native `songyan_ime` rail items, bypassing
 * the 192-candidate [loadReadings] scan when native middleware is active. Returns false when
 * inactive so the existing librime path stays untouched.
 */
internal fun KeyboardController.applyNativeImeRailIfActive(
    active: InputSession?,
    rawInput: String,
    lockedEndByte: Int,
    options: List<NativeRailOption>,
    isComposing: Boolean,
    nativeMiddlewareActive: Boolean,
    lockedSpellings: List<String> = emptyList(),
    repaint: Boolean = true,
): Boolean {
    if (!nativeMiddlewareActive) return false
    if (page != null || active == null || !isComposing || !railEligible(active)) {
        clearRail()
        return true
    }
    val revision = active.compositionRevision
    val rawByteCount = rawInput.toByteArray(Charsets.UTF_8).size
    val clampedStart = lockedEndByte.coerceIn(0, rawByteCount)
    val fullOptions = ArrayList<String>(options.size)
    val leadingOptions = ArrayList<AmbiguityLeadingOption>()
    val allSpellings = ArrayList<String>(options.size)
    val seen = HashSet<String>(options.size)
    for (item in options) {
        if (item.spelling.isEmpty() || !seen.add(item.spelling)) continue
        allSpellings.add(item.spelling)
        val itemEnd = item.spanEnd.coerceIn(clampedStart, rawByteCount)
        if (itemEnd >= rawByteCount) {
            fullOptions.add(item.spelling)
        } else if (itemEnd > clampedStart) {
            leadingOptions.add(AmbiguityLeadingOption(spelling = item.spelling, spanEnd = itemEnd))
        }
    }
    railRevision = revision
    readingFilter.reset(revision)
    val lockedLabel = lockedSpellings.joinToString(" ").takeIf { it.isNotEmpty() }
    if (fullOptions.isEmpty() && leadingOptions.isEmpty()) {
        ambiguityPicker.clear()
        val nextChoices = SpellingRailChoices(lockedOption = lockedLabel, canUndoLock = false)
        if (nextChoices != railChoices) {
            railChoices = nextChoices
            if (repaint) render()
        }
        return true
    }
    val report =
        AmbiguitySpellingsReport(
            revisionInput = rawInput,
            segment = clampedStart until rawByteCount,
            options = fullOptions,
            allSpellings = allSpellings,
            lockMode = AmbiguityLockMode.DIRECT_TOKEN,
            isComplete = true,
            leadingOptions = leadingOptions,
        )
    ambiguityPicker.update(report, revision, isEligible = true, allowSingleOption = true)
    val lockOptions =
        if (ambiguityPicker.phase == AmbiguitySpellingPicker.Phase.AVAILABLE) {
            report.allLockableOptions
        } else {
            emptyList()
        }
    val resolved =
        SpellingRailChoices(
            lockedOption = lockedLabel,
            canUndoLock = false,
            lockOptions = lockOptions,
        )
    if (resolved != railChoices) {
        railChoices = resolved
        if (repaint) render()
    }
    return true
}

/** The candidate a confirming key commits while a reading is chosen: the first match, else nothing. */
internal fun KeyboardController.confirmationTargetOf(active: InputSession): Int? {
    if (!readingFilterShowing(active)) return null
    return readingFilter.matches.firstOrNull()?.index ?: InputSession.NO_TARGET
}
