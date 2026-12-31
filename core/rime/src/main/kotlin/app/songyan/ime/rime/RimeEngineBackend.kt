package app.songyan.ime.rime

import app.songyan.ime.keyboard.display.CompositionDisplayPolicy
import app.songyan.ime.keyboard.display.SchemaDisplayCapability
import app.songyan.ime.keyboard.engine.AmbiguityApplyOutcome
import app.songyan.ime.keyboard.engine.AmbiguityLeadingOption
import app.songyan.ime.keyboard.engine.AmbiguityLockMode
import app.songyan.ime.keyboard.engine.AmbiguitySpellingsReport
import app.songyan.ime.keyboard.engine.Candidate
import app.songyan.ime.keyboard.engine.CompositionDisplayMode
import app.songyan.ime.keyboard.engine.EncodingAdapterRegistry
import app.songyan.ime.keyboard.engine.EngineBackend
import app.songyan.ime.keyboard.engine.EngineBackendError
import app.songyan.ime.keyboard.engine.EngineBackendKind
import app.songyan.ime.keyboard.engine.EngineOptionDescriptor
import app.songyan.ime.keyboard.engine.EngineOptionState
import app.songyan.ime.keyboard.engine.EngineSnapshot
import app.songyan.ime.keyboard.engine.FilteredReadingScan
import app.songyan.ime.keyboard.engine.InputLayoutPolicy
import app.songyan.ime.keyboard.engine.InputSchemeFamily
import app.songyan.ime.keyboard.engine.KeyboardResourceSet
import app.songyan.ime.keyboard.engine.KeyboardSchemaDescriptor
import app.songyan.ime.keyboard.engine.NativeRailChip
import app.songyan.ime.keyboard.engine.NativeRailSnapshot
import app.songyan.ime.keyboard.engine.RawKeyResult
import app.songyan.ime.keyboard.engine.ReadingCandidate
import app.songyan.ime.keyboard.engine.ReadingRailRead
import app.songyan.ime.keyboard.engine.ReadingRailRequest
import app.songyan.ime.keyboard.engine.SchemaKeyProfile
import app.songyan.ime.keyboard.engine.TextSelection
import app.songyan.ime.keyboard.engine.VoiceReplacement
import app.songyan.ime.keyboard.layout.KeyboardLayoutKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Adapts [RimeEngine] to the keyboard's consumer contract.
 *
 * The backend translates the front end's logical keys into librime keysyms, keeps
 * the last trusted snapshot for non-suspending readers, and maps engine failures
 * onto [EngineBackendError] so callers never confuse "unavailable" with an empty
 * engine answer.
 */
class RimeEngineBackend internal constructor(
    private val engine: RimeEnginePort,
    private val optionSupport: OptionSupport? = null,
    predictionDispatcher: CoroutineDispatcher = Dispatchers.Main,
) : EngineBackend {
    constructor(
        engine: RimeEngine,
        optionSupport: OptionSupport? = null,
    ) : this(RimeEnginePortAdapter(engine), optionSupport)

    /** Where the schema switches are read from and the user's choices are kept. */
    class OptionSupport(
        /** Scopes the saved choices to the installed scheme source. */
        val resourceID: String,
        val sharedDataDir: java.io.File,
        val compiledDir: java.io.File,
        val preferences: EngineOptionPreferences,
    )

    private val optionDescriptors = java.util.concurrent.ConcurrentHashMap<String, List<EngineOptionDescriptor>>()

    private val mutableSnapshot = MutableStateFlow(EngineSnapshot())
    private var schemas: List<KeyboardSchemaDescriptor> = emptyList()

    override val kind: EngineBackendKind = EngineBackendKind.RIME

    override val inputUnavailableReason: String?
        get() = (engine.status.value as? RimeStatus.Failed)?.reason

    override var spellingDemand: (() -> Boolean)? = null
        set(value) {
            field = value
            engine.spellingDemand = value
        }

    override suspend fun setup(
        sharedDirectory: String,
        userDirectory: String,
    ) {
        // The process-wide filter also corrects spelling without a neural model.
        // A private editor in the previous session may have left it disabled.
        engine.setNeuralEnabled(!neuralSuppressed)
        engine.setNeuralPendingKeys(lastPendingKeyCount)
        refreshSchemas()
        val snap = readEngineSnapshot()
        mutableSnapshot.value = snap
        refreshTier3OnDemand(snap.schemaID)
    }

    override suspend fun selectSchema(schemaID: String) {
        if (!engine.selectSchema(schemaID)) {
            throw EngineBackendError.UnsupportedSchema(schemaID)
        }
        refreshSchemas()
        val snap = readEngineSnapshot()
        val resolved = snap.schemaID.ifEmpty { schemaID }
        refreshTier3OnDemand(resolved)
        syncNativeImeBindingForActiveSchema(resolved)
        onSchemaSelected?.invoke(resolved)
    }

    /** Optional hook invoked after a schema switch so host runtime can swap per-schema resources. */
    var onSchemaSelected: (suspend (String) -> Unit)? = null

    override var encodingAdapters: List<KeyboardResourceSet.EncodingAdapter> = emptyList()
        private set

    /** Set by the owner that reads the build's key profiles (the rime module cannot parse schemas). */
    override var keyProfiles: Map<String, SchemaKeyProfile> = emptyMap()

    override suspend fun validateSchema(schemaID: String) {
        if (schemas.none { it.id == schemaID } && encodingAdapters.none { it.schemaID == schemaID }) {
            throw EngineBackendError.UnsupportedSchema(schemaID)
        }
    }

    override val availableSchemas: List<KeyboardSchemaDescriptor>
        get() = schemas

    private val alphabetCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * The schema's own `speller/alphabet`, read from the deployed config. A generated compact
     * companion is not in the schema list, so the listed descriptors cannot answer for it; the
     * keyboard only sends a merged key's exact token when this alphabet declares it.
     */
    override suspend fun spellerAlphabet(schemaID: String): String? {
        if (schemaID.isEmpty()) return null
        // A schema without an alphabet is remembered too (as ""), so the list refresh does not reopen
        // its config every time; a failed read is not, so the next refresh tries again.
        alphabetCache[schemaID]?.let { return it.ifEmpty { null } }
        val value =
            catchingNonCancellation { engine.schemaValue(schemaID, "speller/alphabet") }
                .getOrElse { return null }
                .orEmpty()
        alphabetCache[schemaID] = value
        return value.ifEmpty { null }
    }

    override suspend fun processKey(keyValue: String): EngineSnapshot {
        if (isNativeImeHandlingComposition && !mutableSnapshot.value.isAsciiMode) {
            processNativeImeKeyValue(keyValue)?.let { return it }
        }
        val key =
            RimeKey.fromKeyValue(keyValue)
                ?: throw EngineBackendError.OperationFailed("not an engine key: $keyValue")
        if (key != RimeKey.ESCAPE && engine.snapshot.value.hasPredictionComposition) dismissPrediction()
        val touchProp = consumeTouchOffsetProperty(keyValue)
        val result =
            try {
                if (touchProp != null) {
                    engine.setProperty(TOUCH_OFFSET_PROPERTY, touchProp)
                }
                engine.processKey(key)
            } catch (e: RimeException) {
                throw e.asBackendError()
            }
        val next =
            if (keyValue == EngineBackend.SPACE_KEY) commitFullyConfirmedZhuyin(result.snapshot) else result.snapshot
        val snapshot = publish(next)
        if (result.consumed || next.isComposing) return snapshot
        if (snapshot.committed.isNotEmpty()) {
            // A capital the speller refused: the editor confirmed the composition and handed the
            // letter back, so it is typed right after what was confirmed.
            return if (keyValue.length == 1 && keyValue[0] in 'A'..'Z') {
                snapshot.copy(committed = snapshot.committed + keyValue)
            } else {
                snapshot
            }
        }
        // librime left the key to the keyboard (a space or return with nothing composed, a key the
        // schema does not read): it is typed as itself, exactly once.
        val literal = literalForUnconsumed(keyValue) ?: return snapshot
        return snapshot.copy(committed = literal)
    }

    /**
     * Moves the composition caret with librime's own Left / Right keysyms.
     *
     * The key is built here instead of going through [RimeKey.fromKeyValue], so no front-end string
     * ever turns into a text key: a backend that cannot move the caret keeps the interface's null
     * default and the caller leaves the composition untouched.
     */
    override suspend fun moveCompositionCaret(offset: Int): EngineSnapshot? {
        if (offset == 0) return currentSnapshot()
        if (isNativeImeHandlingComposition) {
            val native = nativeImeLastSnapshot
            if (!native.isComposing) return null
            val rawBytes = native.rawInput.toByteArray(Charsets.UTF_8).size
            val target = (native.cursorPos + offset).coerceIn(0, rawBytes)
            if (target == native.cursorPos) return currentSnapshot()
            val ok = catchingNonCancellation { engine.nativeImeMoveCursor(target) }.getOrDefault(false)
            if (!ok) return null
            nativeImeHighlight = 0
            val snap =
                catchingNonCancellation {
                    engine.nativeImeSnapshotFast(nativeImePageIndex * NATIVE_IME_PAGE_SIZE, NATIVE_IME_PAGE_SIZE)
                }.getOrNull() ?: return null
            return publishNativeSnapshot(snap)
        }
        val current = currentSnapshot()
        if (!current.isComposing) return null
        val family = InputLayoutPolicy.familyOf(current.schemaID, alphabetCache[current.schemaID].orEmpty())
        if (family == InputSchemeFamily.JAPANESE) return publish(moveCaretWithKeys(offset) ?: return null)
        // Elsewhere the caret is set directly: librime's Left / Right keys jump by syllable and
        // wrap from one end to the other, so a drag would bounce between the ends of the spelling.
        val result =
            try {
                engine.moveCaret(offset)
            } catch (e: RimeException) {
                throw e.asBackendError()
            }
        return publish(result.snapshot)
    }

    /** A kana composition keeps librime's own caret keys: its input is romaji, the caret a kana. */
    private suspend fun moveCaretWithKeys(offset: Int): RimeSnapshot? {
        val key = RimeKey(if (offset < 0) RimeKeyCode.LEFT else RimeKeyCode.RIGHT)
        var latest: RimeSnapshot? = null
        repeat(if (offset < 0) -offset else offset) {
            latest =
                try {
                    engine.processKey(key).snapshot
                } catch (e: RimeException) {
                    throw e.asBackendError()
                }
        }
        return latest
    }

    /** What an unconsumed key types; control keys other than Return type nothing. */
    private fun literalForUnconsumed(keyValue: String): String? =
        when {
            keyValue == EngineBackend.SPACE_KEY || keyValue == EngineBackend.RETURN_KEY -> keyValue
            keyValue.length == 1 && keyValue[0].code >= 0x20 && keyValue[0].code != 0x7F -> keyValue
            else -> null
        }

    private suspend fun commitFullyConfirmedZhuyin(snapshot: RimeSnapshot): RimeSnapshot {
        if (snapshot.isAsciiMode ||
            snapshot.commitText.isNotEmpty() ||
            InputLayoutPolicy.familyOf(snapshot.schemaId, alphabetCache[snapshot.schemaId].orEmpty()) !=
            InputSchemeFamily.ZHUYIN ||
            !snapshot.mapped(spelling = "", hidesNumericTransportCode = false).isFullyConfirmedComposition
        ) {
            return snapshot
        }
        // Another Space reopens a confirmed selection in fluency_editor.
        return try {
            engine.commitComposition().snapshot
        } catch (error: RimeException) {
            throw error.asBackendError()
        }
    }

    override suspend fun cancelComposition(): EngineSnapshot {
        if (isNativeImeHandlingComposition) {
            nativeImeClear()
            return publishNativeSnapshot(NativeImeSnapshot.EMPTY)
        }
        // Clearing a prediction directly lets the predictor recreate it from commit history.
        if (inputUnavailableReason == null && engine.snapshot.value.hasPredictionComposition) {
            return dismissPrediction()
        }
        return try {
            publish(engine.cancelComposition())
        } catch (e: RimeException) {
            throw e.asBackendError()
        }
    }

    override suspend fun processRawKey(
        keycode: Int,
        modifiers: Int,
    ): RawKeyResult {
        val isModifier = keycode in 0xFFE1..0xFFEE
        val isPress = modifiers and RimeModifier.RELEASE == 0
        val hasControlMod = (modifiers and (RimeModifier.CONTROL or RimeModifier.ALT or RimeModifier.SUPER)) != 0
        if (isNativeImeHandlingComposition && !mutableSnapshot.value.isAsciiMode) {
            if (!isPress || isModifier || hasControlMod) return processNativeSideKey(keycode, modifiers)
            if (nativeImeLastSnapshot.isComposing) {
                processNativeMenuKey(keycode)?.let { return RawKeyResult(consumed = true, snapshot = it) }
            }
            val mappedKey =
                when (keycode) {
                    RimeKeyCode.BACKSPACE -> EngineBackend.BACKSPACE_KEY
                    RimeKeyCode.RETURN -> EngineBackend.RETURN_KEY
                    RimeKeyCode.ESCAPE -> EngineBackend.ESC_KEY
                    RimeKeyCode.SPACE -> EngineBackend.SPACE_KEY
                    in 0x21..0x7E -> keycode.toChar().toString()
                    else -> null
                }
            if (mappedKey != null && (nativeImeLastSnapshot.isComposing || isAcceptedNativeInputChar(mappedKey))) {
                processNativeImeKeyValue(mappedKey)?.let { snap ->
                    return RawKeyResult(consumed = true, snapshot = snap)
                }
            }
            // The app must not act on a key while a spelling is still being typed.
            if (nativeImeLastSnapshot.isComposing) {
                return RawKeyResult(consumed = true, snapshot = mutableSnapshot.value.copy(committed = ""))
            }
        }
        // A post-commit prediction is only ever chosen by a tap, never by a key.
        if (isPress && !isModifier && keycode != RimeKeyCode.ESCAPE && engine.snapshot.value.hasPredictionComposition) {
            dismissPrediction()
        }
        val result =
            try {
                engine.processKey(RimeKey(keycode, modifiers))
            } catch (e: RimeException) {
                throw e.asBackendError()
            }
        return RawKeyResult(result.consumed, publish(result.snapshot))
    }

    /**
     * Releases, modifiers and chords still go to librime for the schema's switch keys. It knows
     * nothing of a native composition, so its idle state must not replace what is on screen.
     */
    private suspend fun processNativeSideKey(
        keycode: Int,
        modifiers: Int,
    ): RawKeyResult {
        val native = nativeImeLastSnapshot
        val result =
            try {
                engine.processKey(RimeKey(keycode, modifiers))
            } catch (e: RimeException) {
                throw e.asBackendError()
            }
        val rime = result.snapshot
        if (rime.isAsciiMode) {
            // What Songyan's ascii_composer does with a spelling, by switch key.
            val left =
                when {
                    !native.isComposing || keycode == RimeKeyCode.CAPS_LOCK -> ""
                    keycode == RimeKeyCode.SHIFT_R -> commitAllNativeComposition().orEmpty()
                    else -> (native.committedPrefix + native.rawInput).also { appendNativeContextLeft(it) }
                }
            nativeImeClear()
            nativeImeLastSnapshot = NativeImeSnapshot.EMPTY
            val published = publish(rime)
            return RawKeyResult(result.consumed, published.copy(committed = left + published.committed))
        }
        if (rime.isComposing || rime.commitText.isNotEmpty()) {
            return RawKeyResult(result.consumed, publish(rime))
        }
        if (result.consumed) return RawKeyResult(true, refreshNativeOptions(rime))
        return RawKeyResult(false, mutableSnapshot.value.copy(committed = ""))
    }

    /** The keys that choose from the menu or move in the spelling, as Songyan's key bindings do. */
    private suspend fun processNativeMenuKey(keycode: Int): EngineSnapshot? {
        val menu = nativeImeLastSnapshot.candidates.size
        val rawLength = nativeImeLastSnapshot.rawInput.length
        return when (keycode) {
            in '1'.code..'9'.code -> {
                val index = keycode - '1'.code
                when {
                    nativeImeIsT9 -> null
                    index < menu ->
                        selectNativeCandidateByIndex(nativeImePageIndex * NATIVE_IME_PAGE_SIZE + index)
                    else -> currentSnapshot()
                }
            }
            RimeKeyCode.PAGE_DOWN -> turnNativePage(forward = true)
            RimeKeyCode.PAGE_UP -> turnNativePage(forward = false)
            RimeKeyCode.EQUAL, RimeKeyCode.PERIOD -> if (menu > 0) turnNativePage(forward = true) else null
            RimeKeyCode.HYPHEN, RimeKeyCode.COMMA ->
                if (nativeImePageIndex > 0) turnNativePage(forward = false) else null
            RimeKeyCode.DOWN -> {
                if (nativeImeHighlight + 1 < menu) {
                    highlightNative(nativeImeHighlight + 1)
                } else {
                    turnNativePage(forward = true)
                }
            }
            RimeKeyCode.UP -> {
                when {
                    nativeImeHighlight > 0 -> highlightNative(nativeImeHighlight - 1)
                    nativeImePageIndex > 0 -> {
                        turnNativePage(forward = false)
                        highlightNative(nativeImeLastSnapshot.candidates.lastIndex)
                    }
                    else -> currentSnapshot()
                }
            }
            RimeKeyCode.LEFT -> moveCompositionCaret(-1) ?: currentSnapshot()
            RimeKeyCode.RIGHT -> moveCompositionCaret(1) ?: currentSnapshot()
            RimeKeyCode.HOME -> moveCompositionCaret(-rawLength) ?: currentSnapshot()
            RimeKeyCode.END -> moveCompositionCaret(rawLength) ?: currentSnapshot()
            else -> null
        }
    }

    private suspend fun turnNativePage(forward: Boolean): EngineSnapshot =
        try {
            if (forward) nextPage() else previousPage()
        } catch (_: EngineBackendError.OperationFailed) {
            currentSnapshot()
        }

    private fun highlightNative(index: Int): EngineSnapshot {
        nativeImeHighlight = index.coerceAtLeast(0)
        return mutableSnapshot.value.copy(highlightedIndex = nativeImeHighlight, committed = "").also {
            mutableSnapshot.value = it
        }
    }

    override suspend fun dismissPrediction(): EngineSnapshot {
        cancelPendingPrediction()
        if (isNativeImeMiddlewareActive) {
            val current = mutableSnapshot.value
            if (!current.isPrediction) return current.copy(committed = "")
            val cleared =
                current.copy(
                    candidates = emptyList(),
                    isPrediction = false,
                    highlightedIndex = -1,
                    committed = "",
                )
            mutableSnapshot.value = cleared
            return cleared
        }
        if (!engine.snapshot.value.hasPredictionComposition) return currentSnapshot().copy(committed = "")
        return try {
            var state = engine.processKey(RimeKey.ESCAPE).snapshot
            if (state.hasPredictionComposition) state = engine.cancelComposition()
            if (state.isComposing) throw EngineBackendError.OperationFailed("prediction not dismissed")
            publish(state).copy(committed = "")
        } catch (e: RimeException) {
            throw e.asBackendError()
        }
    }

    override suspend fun selectCandidate(index: Int): EngineSnapshot {
        if (isNativeImeHandlingComposition) {
            val target =
                if (mutableSnapshot.value.isPrediction) {
                    index
                } else {
                    nativeImePageIndex * NATIVE_IME_PAGE_SIZE + index
                }
            return selectNativeCandidateByIndex(target)
        }
        val snapshot =
            try {
                engine.selectCandidate(index)
            } catch (e: RimeException) {
                throw e.asBackendError()
            } ?: throw EngineBackendError.OperationFailed("candidate refused: $index")
        return publish(commitFullyConfirmedZhuyin(snapshot))
    }

    override suspend fun selectCandidateAbsolute(index: Int): EngineSnapshot {
        if (isNativeImeHandlingComposition) {
            return selectNativeCandidateByIndex(index)
        }
        val snapshot =
            try {
                engine.selectCandidateAbsolute(index)
            } catch (e: RimeException) {
                throw e.asBackendError()
            } ?: throw EngineBackendError.OperationFailed("candidate refused: $index")
        return publish(commitFullyConfirmedZhuyin(snapshot))
    }

    override suspend fun deleteCandidate(index: Int): EngineSnapshot? {
        if (isNativeImeHandlingComposition) {
            if (!nativeImeLastSnapshot.isComposing || index < 0) return null
            val ok = catchingNonCancellation { engine.nativeImeDeleteCandidate(index) }.getOrDefault(false)
            if (!ok) return null
            val offset = nativeImePageIndex * NATIVE_IME_PAGE_SIZE
            val snap = fetchNativeSnapshot(offset, NATIVE_IME_PAGE_SIZE) ?: return null
            val published = publishNativeStage1(snap) ?: snap
            return publishNativeSnapshot(published)
        }
        val snapshot =
            try {
                engine.deleteCandidate(index)
            } catch (e: RimeException) {
                throw e.asBackendError()
            } ?: return null
        return publish(snapshot)
    }

    override suspend fun setRawInput(input: String): EngineSnapshot? {
        if (isNativeImeHandlingComposition && !mutableSnapshot.value.isAsciiMode) {
            nativeImeClear()
            if (input.isEmpty()) return publishNativeSnapshot(NativeImeSnapshot.EMPTY)
            var fedAny = false
            for (ch in input) {
                val ok =
                    catchingNonCancellation {
                        engine.nativeImeProcessKey(ch.code.toByte(), 0f, 0f)
                    }.getOrDefault(false)
                if (ok) fedAny = true
            }
            if (!fedAny) return publishNativeSnapshot(NativeImeSnapshot.EMPTY)
            val rawSnap = fetchNativeSnapshot(0, NATIVE_IME_PAGE_SIZE) ?: return null
            val published = publishNativeStage1(rawSnap) ?: rawSnap
            return publishNativeSnapshot(published)
        }
        val snapshot =
            try {
                if (engine.snapshot.value.hasPredictionComposition) dismissPrediction()
                engine.setRawInput(input)
            } catch (e: RimeException) {
                throw e.asBackendError()
            } ?: return null
        return publish(snapshot)
    }

    override suspend fun wordCompletions(
        prefix: String,
        schemaID: String,
        limit: Int,
    ): List<String>? =
        try {
            engine.wordCompletions(prefix, schemaID, limit)
        } catch (e: RimeException) {
            throw e.asBackendError()
        }

    override suspend fun wordCompletionSchemas(sourceSchemaID: String): List<String> =
        try {
            engine.wordCompletionSchemas(sourceSchemaID)
        } catch (e: RimeException) {
            throw e.asBackendError()
        }

    override fun releaseWordCompletions() {
        engine.releaseWordCompletionsAsync()
    }

    override val supportsReadOnlyBrowsing: Boolean = true

    override suspend fun readCandidates(
        fromIndex: Int,
        count: Int,
    ): List<Candidate> {
        if (isNativeImeHandlingComposition && nativeImeLastSnapshot.isComposing) {
            if (fromIndex < 0 || count <= 0) return emptyList()
            val page =
                catchingNonCancellation { engine.nativeImeSnapshotFast(fromIndex, count) }.getOrNull()
                    ?: return emptyList()
            return page.candidates.mapIndexed { i, cand ->
                Candidate(index = (fromIndex + i) % NATIVE_IME_PAGE_SIZE, text = cand.text, comment = "")
            }
        }
        val read =
            try {
                engine.readCandidates(fromIndex, count)
            } catch (e: RimeException) {
                throw e.asBackendError()
            } ?: throw EngineBackendError.OperationFailed("candidate read refused: $fromIndex")
        val size = mutableSnapshot.value.pageSize
        return read.map { it.asCandidate(size) }
    }

    override suspend fun readCandidatesWithReadings(
        fromIndex: Int,
        count: Int,
    ): List<ReadingCandidate>? {
        if (isNativeImeHandlingComposition) {
            if (!nativeImeLastSnapshot.isComposing || fromIndex < 0 || count <= 0) return emptyList()
            val page =
                catchingNonCancellation { engine.nativeImeSnapshotFast(fromIndex, count) }.getOrNull()
                    ?: return null
            return page.candidates.mapIndexed { idx, cand ->
                val syllables = cand.canonicalSyllables.split(' ').filter { it.isNotEmpty() }
                ReadingCandidate(
                    index = fromIndex + idx,
                    text = cand.text,
                    readingPaths = syllables.takeIf { it.isNotEmpty() }?.let { listOf(it) },
                    readingsComplete = syllables.isNotEmpty(),
                    comment = "",
                )
            }
        }
        val read =
            try {
                engine.readCandidates(fromIndex, count, includeReadings = true)
            } catch (e: RimeException) {
                throw e.asBackendError()
            } ?: return null
        return read.asReadingCandidates()
    }

    override suspend fun scanFilteredReadings(
        fromIndex: Int,
        maxScan: Int,
        targetMatches: Int,
        prefix: List<String>,
        prefixEndsTyped: Boolean,
    ): FilteredReadingScan? {
        if (isNativeImeHandlingComposition) {
            return super.scanFilteredReadings(fromIndex, maxScan, targetMatches, prefix, prefixEndsTyped)
        }
        val scan =
            try {
                engine.scanFilteredReadings(fromIndex, maxScan, targetMatches, prefix, prefixEndsTyped)
            } catch (e: RimeException) {
                throw e.asBackendError()
            } ?: return null
        return FilteredReadingScan(
            entries = scan.candidates.asReadingCandidates(),
            hasMore = scan.hasMore,
        )
    }

    override suspend fun readReadingRail(request: ReadingRailRequest): ReadingRailRead {
        if (isNativeImeHandlingComposition) {
            return ReadingRailRead(
                spellings = if (request.spellings) Result.success(null) else null,
                readings =
                    if (request.readCount > 0) {
                        Result.success(readCandidatesWithReadings(request.readFrom, request.readCount))
                    } else {
                        null
                    },
                page =
                    if (request.pageCount > 0) {
                        Result.success(readCandidatesWithReadings(request.pageFrom, request.pageCount))
                    } else {
                        null
                    },
            )
        }
        val read =
            try {
                engine.readingRail(
                    spellings = request.spellings,
                    readFrom = request.readFrom,
                    readCount = request.readCount,
                    pageFrom = request.pageFrom,
                    pageCount = request.pageCount,
                )
            } catch (e: RimeException) {
                throw e.asBackendError()
            }
        return ReadingRailRead(
            spellings = read.spellings?.asBackend { it?.asSpellingsReport() },
            readings = read.readings?.asBackend { it?.asReadingCandidates() },
            page = read.page?.asBackend { it?.asReadingCandidates() },
        )
    }

    private inline fun <T, R> Result<T>.asBackend(map: (T) -> R): Result<R> =
        fold(
            onSuccess = { Result.success(map(it)) },
            onFailure = { Result.failure(if (it is RimeException) it.asBackendError() else it) },
        )

    private fun List<RimeReadCandidate>.asReadingCandidates(): List<ReadingCandidate> =
        map {
            ReadingCandidate(
                index = it.absoluteIndex,
                text = it.text,
                readingPaths = it.readingPaths.takeIf { _ -> it.readingsComplete },
                readingsComplete = it.readingsComplete,
                comment = it.comment,
                selectKey = it.selectKey,
                selectLabel = it.selectLabel,
            )
        }

    /** A read candidate numbered like a snapshot candidate: its position inside its own page. */
    private fun RimeReadCandidate.asCandidate(pageSize: Int): Candidate =
        Candidate(
            index = if (pageSize > 0) absoluteIndex % pageSize else absoluteIndex,
            text = text,
            comment = comment,
            selectKey = selectKey,
            selectLabel = selectLabel,
        )

    override suspend fun nextPage(): EngineSnapshot {
        if (isNativeImeHandlingComposition) {
            if (!nativeImeLastSnapshot.isComposing || !nativeImeLastSnapshot.hasMore) {
                throw EngineBackendError.OperationFailed("page forward refused")
            }
            val nextPage = nativeImePageIndex + 1
            val snap =
                catchingNonCancellation {
                    engine.nativeImeSnapshotFast(nextPage * NATIVE_IME_PAGE_SIZE, NATIVE_IME_PAGE_SIZE)
                }.getOrNull()
            if (snap == null || snap.candidates.isEmpty()) {
                throw EngineBackendError.OperationFailed("page forward refused")
            }
            nativeImePageIndex = nextPage
            return publishNativeSnapshot(snap)
        }
        val snapshot =
            try {
                engine.pageForward()
            } catch (e: RimeException) {
                throw e.asBackendError()
            } ?: throw EngineBackendError.OperationFailed("page forward refused")
        return publish(snapshot)
    }

    override suspend fun previousPage(): EngineSnapshot {
        if (isNativeImeHandlingComposition) {
            if (!nativeImeLastSnapshot.isComposing || nativeImePageIndex <= 0) {
                throw EngineBackendError.OperationFailed("page backward refused")
            }
            val prevPage = nativeImePageIndex - 1
            val snap =
                catchingNonCancellation {
                    engine.nativeImeSnapshotFast(prevPage * NATIVE_IME_PAGE_SIZE, NATIVE_IME_PAGE_SIZE)
                }.getOrNull()
            if (snap == null || snap.candidates.isEmpty()) {
                throw EngineBackendError.OperationFailed("page backward refused")
            }
            nativeImePageIndex = prevPage
            return publishNativeSnapshot(snap)
        }
        val snapshot =
            try {
                engine.pageBackward()
            } catch (e: RimeException) {
                throw e.asBackendError()
            } ?: throw EngineBackendError.OperationFailed("page backward refused")
        return publish(snapshot)
    }

    override fun currentSnapshot(): EngineSnapshot = mutableSnapshot.value

    override suspend fun setOption(
        name: String,
        value: Boolean,
    ): EngineSnapshot {
        // A refused write is an error, never a successful snapshot of the old state: reporting
        // success would show the switch as applied while the engine still holds the old value.
        val descriptor = activeOptionDescriptors().firstOrNull { it.name == name }
        if (descriptor?.choiceGroup?.isNotEmpty() == true) {
            if (!value) throw EngineBackendError.OperationFailed("choose a group member instead of clearing it")
            applyChoice(descriptor)
        } else if (!engine.setOption(name, value)) {
            throw EngineBackendError.OperationFailed("option was refused: " + name)
        }
        val snapshot =
            if (isNativeImeHandlingComposition) {
                if (name == "ascii_mode" && value) {
                    nativeImeClear()
                    nativeImeLastSnapshot = NativeImeSnapshot.EMPTY
                    nativeImeOptionsDirty = false
                    publish(engine.readSnapshot())
                } else {
                    refreshNativeOptions(engine.readSnapshot(), rebind = name in SCRIPT_OPTION_NAMES)
                }
            } else {
                publish(engine.readSnapshot())
            }
        val support = optionSupport ?: return snapshot
        if (descriptor == null) return snapshot
        try {
            withContext(Dispatchers.IO) { support.preferences.write(descriptor, value) }
        } catch (e: java.io.IOException) {
            // The switch is live but would be lost at the next start: say so instead of pretending it was kept.
            throw EngineBackendError.OperationFailed("option applied but not saved: " + name)
        }
        return snapshot
    }

    /** Carries librime's switches into the native decoder, keeping what is being typed. */
    private suspend fun refreshNativeOptions(
        rimeState: RimeSnapshot,
        rebind: Boolean = true,
    ): EngineSnapshot {
        val refreshed = catchingNonCancellation { engine.nativeImeRefreshOptions() }.getOrDefault(false)
        val flagUpdated =
            mutableSnapshot.value.copy(
                isAsciiMode = rimeState.isAsciiMode,
                isFullShape = rimeState.isFullShape,
                isAsciiPunct = rimeState.isAsciiPunct,
                committed = "",
            )
        mutableSnapshot.value = flagUpdated
        if (refreshed && nativeImeLastSnapshot.isComposing) {
            val snap =
                fetchNativeSnapshot(nativeImePageIndex * NATIVE_IME_PAGE_SIZE, NATIVE_IME_PAGE_SIZE)
                    ?: return flagUpdated
            return publishNativeSnapshot(publishNativeStage1(snap) ?: snap)
        }
        if (!refreshed && rebind) {
            if (!nativeImeLastSnapshot.isComposing) {
                syncNativeImeBindingForActiveSchema(nativeImeSchemaID.ifEmpty { rimeState.schemaId })
            } else {
                nativeImeOptionsDirty = true
            }
        }
        return flagUpdated
    }

    /**
     * The active schema's switches with their live values. A saved choice is the source of truth: it is
     * pushed into the engine here, so every schema selection, start and settings-app change ends up
     * applied by the same call. A switch the user never chose keeps whatever the engine holds.
     */
    override suspend fun optionStates(): List<EngineOptionState> {
        val support = optionSupport ?: return emptyList()
        val descriptors = activeOptionDescriptors()
        if (descriptors.isEmpty()) return emptyList()
        val saved = withContext(Dispatchers.IO) { descriptors.map { support.preferences.read(it) } }
        for ((index, descriptor) in descriptors.withIndex()) {
            val wanted = saved[index] ?: continue
            if (descriptor.choiceGroup.isNotEmpty()) {
                if (wanted) applyChoice(descriptor)
            } else if (wanted != engine.option(descriptor.name)) {
                engine.setOption(descriptor.name, wanted)
            }
        }
        for (group in descriptors.filter { it.choiceGroup.isNotEmpty() }.distinctBy { it.choiceGroup }) {
            val selected = group.choiceGroup.firstOrNull { engine.option(it) } ?: group.choiceGroup.first()
            applyChoice(descriptors.first { it.name == selected })
        }
        return descriptors.map { EngineOptionState(it, engine.option(it.name)) }
    }

    private suspend fun applyChoice(descriptor: EngineOptionDescriptor) {
        // Match librime key_binder radio_select_option, including schema order and unchanged values.
        for (member in descriptor.choiceGroup) {
            val selected = member == descriptor.name
            if (engine.option(member) != selected && !engine.setOption(member, selected)) {
                throw EngineBackendError.OperationFailed("option was refused: " + member)
            }
        }
    }

    /** Switches of the running schema; a generated compact companion answers with its source schema's. */
    private suspend fun activeOptionDescriptors(): List<EngineOptionDescriptor> {
        val support = optionSupport ?: return emptyList()
        val running = mutableSnapshot.value.schemaID
        if (running.isEmpty()) return emptyList()
        val source = encodingAdapters.firstOrNull { it.schemaID == running }?.sourceSchemaID ?: running
        optionDescriptors[source]?.let { return it }
        val read =
            withContext(Dispatchers.IO) {
                SchemaOptionCapabilities.read(support.resourceID, source, support.compiledDir, support.sharedDataDir)
            }
        optionDescriptors[source] = read
        return read
    }

    override suspend fun shutdown() {
        synchronized(pendingKeyLock) {
            acceptsPendingKeys = false
            lastPendingKeyCount = 0
            engine.setNeuralPendingKeys(0)
        }
        nativeImeBound = false
        nativeImeIsT9 = false
        nativeImeIsDoublePinyin = false
        nativeImeSchemaID = ""
        nativeImePageIndex = 0
        nativeImeOptionsDirty = false
        nativeImeLastSnapshot = NativeImeSnapshot.EMPTY
        onNativeImeRescored = null
        onAsyncSnapshotUpdated = null
        cancelPendingPrediction()
        nativeImeScheduler.resetForNewSession()
        nativeImeScope.cancel()
        runCatching { engine.close() }
    }

    override val statusSummary: String
        get() =
            when (val status = engine.status.value) {
                is RimeStatus.Ready -> "librime ${status.engineVersion}"
                is RimeStatus.Failed -> "engine failed: ${status.reason}"
                RimeStatus.Starting -> "starting"
                RimeStatus.Stopped -> "stopped"
            }

    /**
     * librime has no switch that stops user-dictionary writes, but it never writes a commit at once:
     * `Memory::OnCommit` opens a transaction that is written by the next translation or unhandled
     * key, and dropped by an unhandled BackSpace within three seconds (`Memory::OnUnhandledKey`,
     * librime's "forget the word I just committed"). While learning is suppressed every commit is
     * followed, in the same engine turn, by such a BackSpace, so nothing reaches the user dictionary.
     * Whether the BackSpace really went unhandled is checked every time; a schema that takes it, or a
     * commit that leaves a composition behind, ends the protection instead of learning silently.
     */
    override val supportsLearningSuppression: Boolean = true

    /** The `prediction` switch this backend turned off, to restore when learning resumes. */
    private var predictionWasOn = false

    override val learningSuppressionIntact: Boolean
        get() = engine.learningSuppressionIntact

    override suspend fun setLearningSuppressed(suppressed: Boolean): Boolean {
        neuralSuppressed = suppressed
        if (suppressed) {
            cancelPendingPrediction()
            clearTouchOffsets()
            storedNativeContextLeft = ""
        }
        catchingNonCancellation { engine.setNeuralEnabled(!suppressed) }
        // Privacy guard in songyan_ime is strictly coupled to noPersonalizedLearning / password
        // suppression, never to disabling the neural LM in user settings.
        catchingNonCancellation { engine.setNativeImePrivacy(suppressed) }
        if (suppressed) {
            catchingNonCancellation { engine.setNativeImeContextLeft("") }
        }
        if (!suppressed) {
            engine.setLearningSuppressed(false)
            if (predictionWasOn) {
                predictionWasOn = false
                catchingNonCancellation { engine.setOption(PREDICTION_OPTION, true) }
            }
            return true
        }
        engine.setLearningSuppressed(false)
        // The probe below must reach an idle engine: during a composition BackSpace edits it.
        if (mutableSnapshot.value.isComposing) return false
        // librime-predict turns every commit into a prediction composition, which would take the
        // BackSpace that drops the commit's learning.
        if (!predictionWasOn && catchingNonCancellation { engine.option(PREDICTION_OPTION) }.getOrDefault(false)) {
            if (!catchingNonCancellation { engine.setOption(PREDICTION_OPTION, false) }.getOrDefault(false)) {
                return false
            }
            predictionWasOn = true
        }
        // Writes what an earlier editor committed, so the probe cannot drop that legitimate learning.
        val flush = catchingNonCancellation { engine.sendUnhandledKey(RimeKey(RimeKeyCode.VOID_SYMBOL)) }.getOrNull()
        if (flush == null || flush.consumed) {
            flush?.let { publish(it.snapshot) }
            return false
        }
        // Proof that an idle BackSpace stays unhandled in this schema, which is what drops a commit.
        val probe = catchingNonCancellation { engine.sendUnhandledKey(RimeKey.BACKSPACE) }.getOrNull()
        if (probe == null || probe.consumed) {
            probe?.let { publish(it.snapshot) }
            return false
        }
        engine.setLearningSuppressed(true)
        return true
    }

    /**
     * Read-only ambiguity report for the tail segment. The bridge returns null when it
     * cannot prove the answer; that is passed through instead of being turned into an
     * empty (and therefore "not ambiguous") report.
     */
    override suspend fun ambiguitySpellings(): AmbiguitySpellingsReport? {
        if (isNativeImeHandlingComposition) return null
        val report =
            try {
                engine.ambiguitySpellings()
            } catch (e: RimeException) {
                throw e.asBackendError()
            } ?: return null
        return report.asSpellingsReport()
    }

    private fun RimeAmbiguitySpellings.asSpellingsReport(): AmbiguitySpellingsReport {
        val report = this
        val lockMode =
            when (report.lockMode) {
                RimeLockMode.NONE -> AmbiguityLockMode.NONE
                RimeLockMode.TOKEN_ALIAS -> AmbiguityLockMode.TOKEN_ALIAS
                RimeLockMode.DIRECT_TOKEN -> AmbiguityLockMode.DIRECT_TOKEN
                RimeLockMode.PREFIX_TOKEN -> AmbiguityLockMode.PREFIX_TOKEN
            }
        return AmbiguitySpellingsReport(
            revisionInput = report.revisionInput,
            segment = report.segmentStart until report.segmentEnd,
            options = report.lockable,
            allSpellings = report.spellings,
            lockMode = lockMode,
            isComplete = report.isComplete,
            prefixOptions = report.prefixOptions,
            optionSemantics = report.optionSemantics,
            leadingOptions =
                report.leadingSpellings
                    .filter { it.lockable }
                    .map { AmbiguityLeadingOption(it.spelling, it.spanEnd) },
            continuationDelimiter = report.continuationDelimiter,
        )
    }

    override suspend fun applyAmbiguitySpelling(
        expectedInput: String,
        segment: IntRange,
        option: String,
    ): AmbiguityApplyOutcome {
        if (isNativeImeHandlingComposition) {
            val current = nativeImeLastSnapshot
            val matched = current.railOptions.firstOrNull { it.spelling == option }
            val start = matched?.spanStart ?: segment.first
            val end = matched?.spanEnd ?: (segment.last + 1)
            val snap = nativeImeLockSyllable(option, start, end) ?: return AmbiguityApplyOutcome.FAILED
            publishNativeSnapshot(snap)
            return AmbiguityApplyOutcome.APPLIED
        }
        return try {
            engine
                .applyAmbiguitySpelling(expectedInput, segment.first, segment.last + 1, option)
                .toOutcome()
                .also { republishAfterRewrite(it) }
        } catch (e: RimeException) {
            throw e.asBackendError()
        }
    }

    override suspend fun restoreAmbiguitySpelling(
        expectedInput: String,
        segment: IntRange,
        expectedOption: String,
        reducedCode: String,
    ): AmbiguityApplyOutcome {
        if (isNativeImeHandlingComposition) {
            val snap = nativeImeUnlockLast() ?: return AmbiguityApplyOutcome.FAILED
            publishNativeSnapshot(snap)
            return AmbiguityApplyOutcome.APPLIED
        }
        return try {
            engine
                .restoreAmbiguitySpelling(expectedInput, segment.first, segment.last + 1, expectedOption, reducedCode)
                .toOutcome()
                .also { republishAfterRewrite(it) }
        } catch (e: RimeException) {
            throw e.asBackendError()
        }
    }

    /**
     * A rewrite changes the composition inside the engine, and the session reads its post-state from
     * [currentSnapshot]: without a fresh read it would keep showing (and committing against) the
     * input from before the rewrite. A refused rewrite left the engine as it was, so nothing is read.
     */
    private suspend fun republishAfterRewrite(outcome: AmbiguityApplyOutcome) {
        if (outcome == AmbiguityApplyOutcome.APPLIED || outcome == AmbiguityApplyOutcome.FAILED_ROLLBACK_UNVERIFIED) {
            readEngineSnapshot()
        }
    }

    private fun RimeAmbiguityApplyResult.toOutcome(): AmbiguityApplyOutcome =
        when (this) {
            RimeAmbiguityApplyResult.APPLIED -> AmbiguityApplyOutcome.APPLIED
            RimeAmbiguityApplyResult.STALE -> AmbiguityApplyOutcome.STALE
            RimeAmbiguityApplyResult.UNSUPPORTED -> AmbiguityApplyOutcome.UNSUPPORTED
            RimeAmbiguityApplyResult.INVALID -> AmbiguityApplyOutcome.INVALID
            RimeAmbiguityApplyResult.FAILED -> AmbiguityApplyOutcome.FAILED
            RimeAmbiguityApplyResult.FAILED_ROLLBACK_UNVERIFIED -> AmbiguityApplyOutcome.FAILED_ROLLBACK_UNVERIFIED
        }

    private suspend fun refreshSchemas() {
        // The declared alphabet is part of what the list must carry: layout availability reads it to
        // place an id the language table cannot name. [spellerAlphabet] caches each value, and this
        // runs at setup and on a schema switch only, so the key path never asks for it.
        schemas =
            SchemaDescriptors.withDeclaredAlphabets(
                engine.schemas().map { schema -> KeyboardSchemaDescriptor(id = schema.id, name = schema.name) },
            ) { schemaID -> spellerAlphabet(schemaID) }
    }

    private suspend fun readEngineSnapshot(): EngineSnapshot = publish(engine.readSnapshot())

    override suspend fun setProperty(
        name: String,
        value: String,
    ): EngineSnapshot? {
        if (isNativeImeHandlingComposition) {
            return mutableSnapshot.value.copy(committed = "")
        }
        val ok =
            try {
                engine.setProperty(name, value)
            } catch (e: RimeException) {
                throw e.asBackendError()
            }
        if (!ok) return null
        return publish(engine.readSnapshot())
    }

    private data class TouchOffsetEntry(
        val seq: Long,
        val letter: Char,
        val dxPct: Int,
        val dyPct: Int,
        val uptimeMs: Long,
    )

    private val touchOffsetLock = Any()
    private val touchOffsetQueue = ArrayDeque<TouchOffsetEntry>()
    private var touchOffsetSeq: Long = 0L

    override fun recordTouchOffset(
        letter: Char,
        dxPct: Int,
        dyPct: Int,
    ) {
        if (letter !in 'a'..'z') return
        val nowMs = System.nanoTime() / 1_000_000L
        synchronized(touchOffsetLock) {
            val seq = ++touchOffsetSeq
            if (touchOffsetQueue.size >= 32) {
                repeat(16) { touchOffsetQueue.removeFirstOrNull() }
            }
            touchOffsetQueue.addLast(TouchOffsetEntry(seq, letter, dxPct, dyPct, nowMs))
        }
    }

    override fun clearTouchOffsets() {
        synchronized(touchOffsetLock) {
            touchOffsetQueue.clear()
        }
    }

    private fun consumeTouchOffsetEntry(keyValue: String): TouchOffsetEntry? {
        if (keyValue.length != 1) return null
        val ch = keyValue[0]
        if (ch !in 'a'..'z') return null
        val cutoffMs = System.nanoTime() / 1_000_000L - 500L
        synchronized(touchOffsetLock) {
            while (touchOffsetQueue.isNotEmpty() && touchOffsetQueue.first().uptimeMs < cutoffMs) {
                touchOffsetQueue.removeFirst()
            }
            var scanned = 0
            while (touchOffsetQueue.isNotEmpty() && scanned < 4) {
                val head = touchOffsetQueue.removeFirst()
                scanned++
                if (head.letter == ch) {
                    return head
                }
            }
        }
        return null
    }

    private fun consumeTouchOffsetProperty(keyValue: String): String? {
        val head = consumeTouchOffsetEntry(keyValue) ?: return null
        return "${head.seq}:${head.letter}:${head.dxPct},${head.dyPct}"
    }

    private val tier3OnDemandCache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    @Volatile
    private var activeTier3OnDemand = false

    @Volatile
    private var neuralModelLoaded = false
    private var loadedNeuralModelPath: String? = null

    @Volatile
    private var neuralSuppressed = false

    private val pendingKeyLock = Any()
    private var acceptsPendingKeys = true

    @Volatile
    private var lastPendingKeyCount = 0

    @Volatile
    private var neuralPredictionEnabled = true

    override val supportsOnDemandTier3: Boolean
        get() = !isNativeImeMiddlewareActive && neuralModelLoaded && !neuralSuppressed && activeTier3OnDemand

    fun setNeuralPredictionEnabled(enabled: Boolean) {
        neuralPredictionEnabled = enabled
        if (!enabled) cancelPendingPrediction()
    }

    override fun setPendingKeyCount(count: Int) {
        val clamped = count.coerceAtLeast(0)
        // Late key completions from a retired keyboard must not silence its successor.
        synchronized(pendingKeyLock) {
            if (!acceptsPendingKeys || lastPendingKeyCount == clamped) return
            lastPendingKeyCount = clamped
            engine.setNeuralPendingKeys(clamped)
        }
    }

    private suspend fun refreshTier3OnDemand(schemaID: String) {
        if (schemaID.isEmpty()) {
            activeTier3OnDemand = false
            return
        }
        tier3OnDemandCache[schemaID]?.let {
            activeTier3OnDemand = it
            return
        }
        val values =
            catchingNonCancellation {
                engine.schemaValues(schemaID, listOf(KEY_TIER3, KEY_TIER3_ON_DEMAND))
            }.getOrNull()
        if (values == null) {
            activeTier3OnDemand = false
            return
        }
        val enabled = isYamlTrue(values[KEY_TIER3]) && isYamlTrue(values[KEY_TIER3_ON_DEMAND])
        tier3OnDemandCache[schemaID] = enabled
        activeTier3OnDemand = enabled
    }

    suspend fun loadNeuralModel(path: java.io.File): Boolean = loadNeuralModelWithStatus(path) == 0

    suspend fun loadNeuralModelWithStatus(path: java.io.File): Int? {
        val targetPath = path.absolutePath
        if (neuralModelLoaded && loadedNeuralModelPath == targetPath) return 0
        val status = catchingNonCancellation { engine.loadNeuralModelWithStatus(path) }.getOrNull()
        if (status == null) {
            neuralModelLoaded = false
            loadedNeuralModelPath = null
            return null
        }
        val ok = status == 0
        neuralModelLoaded = ok
        loadedNeuralModelPath = if (ok) targetPath else null
        if (ok) {
            catchingNonCancellation { engine.setNeuralEnabled(!neuralSuppressed) }
        }
        return status
    }

    // The native model is process-wide and outlives this backend: a backend over a new generation
    // starts with the flag clear while the previous one's model is still loaded, so always unload.
    suspend fun unloadNeuralModel() {
        cancelPendingPrediction()
        catchingNonCancellation { engine.unloadNeuralModel() }
        neuralModelLoaded = false
        loadedNeuralModelPath = null
    }

    private var songyanGrammarLoaded = false
    private var loadedSongyanGrammarPath: String? = null

    suspend fun loadSongyanGrammar(path: java.io.File): Boolean = loadSongyanGrammarWithStatus(path) == 0

    suspend fun loadSongyanGrammarWithStatus(path: java.io.File): Int? {
        val targetPath = path.absolutePath
        if (songyanGrammarLoaded && loadedSongyanGrammarPath == targetPath) return 0
        val status = catchingNonCancellation { engine.loadSongyanGrammarWithStatus(path) }.getOrNull()
        if (status == null) {
            songyanGrammarLoaded = false
            loadedSongyanGrammarPath = null
            return null
        }
        val ok = status == 0
        songyanGrammarLoaded = ok
        loadedSongyanGrammarPath = if (ok) targetPath else null
        return status
    }

    // Process-wide like the neural model; see [unloadNeuralModel].
    suspend fun unloadSongyanGrammar() {
        catchingNonCancellation { engine.unloadSongyanGrammar() }
        songyanGrammarLoaded = false
        loadedSongyanGrammarPath = null
    }

    override suspend fun appendEditorText(text: String) {
        if (!neuralModelLoaded && !isNativeImeMiddlewareActive) return
        setNeuralContext(storedNativeContextLeft + text)
    }

    override suspend fun setNeuralContext(textBeforeCursor: String) {
        if (neuralSuppressed) return
        val tail = textBeforeCursor.takeLast(MAX_NEURAL_CONTEXT_CHARS)
        if (tail != storedNativeContextLeft) cancelPendingPrediction()
        storedNativeContextLeft = tail
        if (neuralModelLoaded) {
            catchingNonCancellation { engine.setNeuralContext(tail) }
        } else if (isNativeImeMiddlewareActive) {
            catchingNonCancellation { engine.setNativeImeContextLeft(tail) }
        }
    }

    suspend fun trimNeuralMemory() {
        catchingNonCancellation { engine.trimNeuralMemory() }
    }

    // ---- SongyanIME native two-stage middleware ----------------------------

    private val nativeImeScope = CoroutineScope(SupervisorJob() + predictionDispatcher)
    private val nativeImeScheduler = NativeImeTwoStageScheduler()
    private val pendingPrediction = AtomicReference<Job?>(null)
    private val lastStage1KeystrokeMs = AtomicLong(0L)

    private fun cancelPendingPrediction() {
        pendingPrediction.getAndSet(null)?.cancel()
    }

    @Volatile
    private var nativeImeEnabled = true

    @Volatile
    private var nativeImeBound = false

    @Volatile
    private var nativeImeIsT9 = false

    @Volatile
    private var nativeImeIsDoublePinyin = false

    @Volatile
    private var nativeImeSchemaID = ""

    @Volatile
    private var storedNativeContextLeft = ""

    /** The highlighted candidate inside the native page; hardware arrows move it, a new page resets it. */
    @Volatile
    private var nativeImeHighlight = 0

    @Volatile
    private var nativeImePageIndex = 0
        set(value) {
            field = value
            nativeImeHighlight = 0
        }

    private val highlightedNativeIndex: Int
        get() = nativeImePageIndex * NATIVE_IME_PAGE_SIZE + nativeImeHighlight

    @Volatile
    private var nativeImeOptionsDirty = false

    @Volatile
    private var nativeImeLastSnapshot: NativeImeSnapshot = NativeImeSnapshot.EMPTY

    /**
     * Feature gate for routing Songyan schemas through the native C++20 two-stage middleware.
     * Enabled by default for Songyan 26-key and standard 9-key schemas; non-Songyan, built-in
     * basic, 14/18-key, and custom-folded schemas fail closed to librime.
     */
    var useNativeImeMiddleware: Boolean
        get() = nativeImeEnabled
        set(value) {
            nativeImeEnabled = value
            if (!value) {
                nativeImeBound = false
                nativeImeIsT9 = false
                nativeImeIsDoublePinyin = false
                nativeImeSchemaID = ""
                nativeImePageIndex = 0
                nativeImeOptionsDirty = false
                nativeImeLastSnapshot = NativeImeSnapshot.EMPTY
                cancelPendingPrediction()
                lastStage1KeystrokeMs.set(0L)
                nativeImeScheduler.resetForNewSession()
            }
        }

    /** True only when the feature flag is on and the live session is bound to a Songyan schema. */
    val isNativeImeMiddlewareActive: Boolean
        get() = nativeImeEnabled && nativeImeBound

    /**
     * True when librime owns an active punctuator or switcher sub-menu (e.g. `/` or `:`) while
     * native middleware itself is idle; every input/selection/paging call must pass through to
     * librime until that menu closes.
     */
    private val hasActiveRimeSubMenu: Boolean
        get() =
            !nativeImeLastSnapshot.isComposing &&
                engine.snapshot.value.isComposing &&
                !engine.snapshot.value.hasPredictionComposition

    private val isNativeImeHandlingComposition: Boolean
        get() = isNativeImeMiddlewareActive && !hasActiveRimeSubMenu

    override val isNativeImeActive: Boolean
        get() = isNativeImeMiddlewareActive

    override suspend fun voiceChoices(
        text: String,
        start: Int,
        end: Int,
    ): List<VoiceReplacement> {
        // A compact layout may type through librime while sharing the same Songyan dictionary.
        if (neuralSuppressed || mutableSnapshot.value.isComposing || hasActiveRimeSubMenu) return emptyList()
        return catchingNonCancellation { engine.nativeImeVoiceChoices(text, start, end) }.getOrDefault(emptyList())
    }

    override val nativeRailSnapshot: NativeRailSnapshot?
        get() {
            if (!isNativeImeMiddlewareActive) return null
            val snap = nativeImeLastSnapshot
            val lockedEnd = snap.railLocked.maxOfOrNull { it.spanEnd } ?: 0
            return NativeRailSnapshot(
                rawInput = snap.rawInput,
                lockedEndByte = lockedEnd,
                lockedSpellings = snap.railLocked.map { it.spelling },
                options = snap.railOptions.map { NativeRailChip(it.spelling, it.spanStart, it.spanEnd) },
                isComposing = snap.isComposing,
            )
        }

    /**
     * Main-thread callback invoked when a coalesced Stage 2 neural rescore completes while still
     * matching the generation displayed on screen.
     */
    @Volatile
    var onNativeImeRescored: ((NativeImeSnapshot) -> Unit)? = null

    @Volatile
    override var onAsyncSnapshotUpdated: ((EngineSnapshot) -> Unit)? = null

    /**
     * Lock-free main-thread generation bump on keydown. Never blocks on the engine dispatcher and
     * immediately invalidates any queued or in-flight Stage 2 rescore.
     */
    override fun bumpNativeImeGenerationHint(): Long {
        cancelPendingPrediction()
        val nativeGen = engine.bumpNativeImeGenerationHint()
        return nativeImeScheduler.bumpGenerationFromMainThread(nativeGen)
    }

    /** Re-evaluates native `songyan_ime` binding for the currently active schema/layout. */
    suspend fun refreshNativeImeBinding(): Boolean = syncNativeImeBindingForActiveSchema(mutableSnapshot.value.schemaID)

    private suspend fun resetNativeImeBinding(clearEngine: Boolean) {
        cancelPendingPrediction()
        lastStage1KeystrokeMs.set(0L)
        if (clearEngine) {
            nativeImeClear()
        } else {
            nativeImeScheduler.resetForNewSession()
        }
        nativeImeBound = false
        nativeImeIsT9 = false
        nativeImeIsDoublePinyin = false
        nativeImeSchemaID = ""
        nativeImePageIndex = 0
        nativeImeOptionsDirty = false
        nativeImeLastSnapshot = NativeImeSnapshot.EMPTY
    }

    private suspend fun syncNativeImeBindingForActiveSchema(schemaID: String): Boolean {
        val wasBound = nativeImeBound
        if (!nativeImeEnabled || schemaID.isEmpty()) {
            resetNativeImeBinding(clearEngine = wasBound)
            return false
        }
        val adapter = encodingAdapters.firstOrNull { it.schemaID == schemaID }
        val sourceSchemaID = adapter?.sourceSchemaID ?: schemaID
        val dictionary =
            catchingNonCancellation {
                engine.schemaValues(sourceSchemaID, listOf(KEY_TRANSLATOR_DICTIONARY))
            }.getOrNull()?.get(KEY_TRANSLATOR_DICTIONARY)
        if (dictionary == BUILTIN_BASIC_DICTIONARY) {
            // Built-in minimal offline fallback schemas (`songyan_basic`) have no songyan_en /
            // neural metadata and fail closed to librime alongside built-in songyan_quanpin.
            resetNativeImeBinding(clearEngine = wasBound)
            return false
        }
        if (wasBound && nativeImeLastSnapshot.isComposing) {
            nativeImeClear()
        }
        val bound =
            when {
                adapter == null -> {
                    val ok = bindNativeImeMiddleware(isT9Layout = false)
                    nativeImeIsT9 = false
                    ok
                }
                adapter.layout == KeyboardLayoutKind.PHONE9 && adapter.fold == null -> {
                    // Generated 9-key companion schemas (`keyboard_<hash>_9`) declare
                    // `keyboard_adapter/source_schema`, which songyan_ime routes natively in T9 mode.
                    val ok = bindNativeImeMiddleware(isT9Layout = true)
                    nativeImeIsT9 = ok
                    ok
                }
                else -> {
                    // 14-key / 18-key / custom user-folded 9-key layouts fail closed to librime.
                    resetNativeImeBinding(clearEngine = wasBound)
                    return false
                }
            }
        nativeImeIsDoublePinyin = bound && !nativeImeIsT9 && sourceSchemaID in DOUBLE_PINYIN_SCHEMA_IDS
        nativeImeSchemaID = if (bound) schemaID else ""
        nativeImePageIndex = 0
        nativeImeOptionsDirty = false
        nativeImeLastSnapshot = NativeImeSnapshot.EMPTY
        return bound
    }

    private fun isAcceptedNativeInputChar(keyValue: String): Boolean {
        if (keyValue.length != 1) return false
        val ch = keyValue[0]
        if (ch == '\'') return nativeImeLastSnapshot.isComposing
        if (nativeImeIsT9) return ch in '2'..'9'
        if (ch in 'a'..'z' || ch in 'A'..'Z') return true
        val sourceSchema =
            encodingAdapters.firstOrNull { it.schemaID == nativeImeSchemaID }?.sourceSchemaID ?: nativeImeSchemaID
        if (ch == ';' && (sourceSchema == "songyan_mspy" || sourceSchema == "songyan_sogou")) return true
        return false
    }

    private suspend fun processNativeImeKeyValue(keyValue: String): EngineSnapshot? {
        if (mutableSnapshot.value.isPrediction && keyValue != EngineBackend.ESC_KEY) {
            mutableSnapshot.value =
                mutableSnapshot.value.copy(candidates = emptyList(), isPrediction = false, highlightedIndex = -1)
        }
        return when {
            keyValue == EngineBackend.BACKSPACE_KEY -> {
                if (nativeImeLastSnapshot.isComposing) {
                    val snap = nativeImeBackspace(NATIVE_IME_PAGE_SIZE) ?: NativeImeSnapshot.EMPTY
                    publishNativeSnapshot(snap)
                } else {
                    mutableSnapshot.value.copy(committed = "")
                }
            }
            keyValue == EngineBackend.ESC_KEY -> {
                nativeImeClear()
                publishNativeSnapshot(NativeImeSnapshot.EMPTY)
            }
            keyValue == EngineBackend.HOME_KEY -> mutableSnapshot.value.copy(committed = "")
            keyValue == EngineBackend.SPACE_KEY -> {
                if (nativeImeLastSnapshot.isComposing) {
                    confirmTopNativeCandidate()
                } else {
                    appendNativeContextLeft(" ")
                    mutableSnapshot.value.copy(committed = " ")
                }
            }
            keyValue == EngineBackend.RETURN_KEY -> {
                if (nativeImeLastSnapshot.isComposing) {
                    val rawCommit =
                        if (nativeImeIsT9) {
                            sanitizeT9Preedit(nativeImeLastSnapshot)
                                .filterNot { it == ' ' || it == '\'' }
                                .ifEmpty { nativeImeLastSnapshot.committedPrefix + nativeImeLastSnapshot.rawInput }
                        } else {
                            nativeImeLastSnapshot.committedPrefix + nativeImeLastSnapshot.rawInput
                        }
                    nativeImeClear()
                    appendNativeContextLeft(rawCommit)
                    publishNativeSnapshot(NativeImeSnapshot.EMPTY).copy(committed = rawCommit)
                } else {
                    appendNativeContextLeft("\n")
                    mutableSnapshot.value.copy(committed = "\n")
                }
            }
            isAcceptedNativeInputChar(keyValue) -> {
                val touch = consumeTouchOffsetEntry(keyValue)
                val dx = (touch?.dxPct ?: 0) / 100f
                val dy = (touch?.dyPct ?: 0) / 100f
                val snap = processNativeImeKey(keyValue[0].code.toByte(), dx, dy, NATIVE_IME_PAGE_SIZE) ?: return null
                publishNativeSnapshot(snap)
            }
            else -> {
                // Non-composition key (punctuation, digits on 26-key, etc.): confirm any active
                // native composition first, then let librime's punctuator handle the symbol.
                val prefixCommit =
                    if (nativeImeLastSnapshot.isComposing) {
                        commitAllNativeComposition() ?: return publishNativeSnapshot(nativeImeLastSnapshot)
                    } else {
                        ""
                    }
                val key = RimeKey.fromKeyValue(keyValue) ?: return null
                val result =
                    try {
                        engine.processKey(key)
                    } catch (e: RimeException) {
                        throw e.asBackendError()
                    }
                val rimeSnap = publish(result.snapshot)
                val punctCommit =
                    when {
                        rimeSnap.committed.isNotEmpty() -> rimeSnap.committed
                        result.consumed || rimeSnap.isComposing -> ""
                        else -> literalForUnconsumed(keyValue).orEmpty()
                    }
                if (punctCommit.isNotEmpty()) {
                    appendNativeContextLeft(punctCommit)
                }
                if (prefixCommit.isEmpty() && punctCommit == rimeSnap.committed) {
                    rimeSnap
                } else {
                    rimeSnap.copy(committed = prefixCommit + punctCommit)
                }
            }
        }
    }

    private suspend fun appendNativeContextLeft(text: String) {
        if (text.isEmpty() || neuralSuppressed) return
        val updated = (storedNativeContextLeft + text).takeLast(MAX_NEURAL_CONTEXT_CHARS)
        storedNativeContextLeft = updated
        catchingNonCancellation { engine.setNativeImeContextLeft(updated) }
    }

    private suspend fun confirmTopNativeCandidate(): EngineSnapshot {
        val current = nativeImeLastSnapshot
        if (current.candidates.isNotEmpty()) {
            val snap =
                nativeImeSelectCandidate(highlightedNativeIndex, limit = NATIVE_IME_PAGE_SIZE)
                    ?: return currentSnapshot().copy(committed = "")
            return publishNativeSnapshot(snap, allowPostCommitPrediction = true)
        }
        if (nativeImeIsT9) return currentSnapshot().copy(committed = "")
        val rawCommit = current.committedPrefix + current.rawInput
        nativeImeClear()
        appendNativeContextLeft(rawCommit)
        return publishNativeSnapshot(NativeImeSnapshot.EMPTY).copy(committed = rawCommit)
    }

    private suspend fun commitAllNativeComposition(): String? {
        // A partial choice consumes keys without committing its prefix. Only the final
        // choice delivers the whole text. Keep a stalled composition editable.
        while (true) {
            val current = nativeImeLastSnapshot
            if (current.candidates.isEmpty()) {
                if (nativeImeIsT9) return null
                val raw = current.committedPrefix + current.rawInput
                nativeImeClear()
                nativeImeLastSnapshot = NativeImeSnapshot.EMPTY
                appendNativeContextLeft(raw)
                return raw
            }
            val snap = nativeImeSelectCandidate(highlightedNativeIndex, limit = NATIVE_IME_PAGE_SIZE) ?: return null
            nativeImeLastSnapshot = snap
            if (!snap.isComposing) {
                if (!neuralSuppressed) {
                    storedNativeContextLeft =
                        (storedNativeContextLeft + snap.commitText).takeLast(MAX_NEURAL_CONTEXT_CHARS)
                }
                nativeImeLastSnapshot = NativeImeSnapshot.EMPTY
                return snap.commitText
            }
            if (snap.rawInput.length >= current.rawInput.length) return null
        }
    }

    private suspend fun selectNativeCandidateByIndex(index: Int): EngineSnapshot {
        val current = mutableSnapshot.value
        if (current.isPrediction) {
            val chosen =
                current.candidates.getOrNull(index)?.text
                    ?: throw EngineBackendError.OperationFailed("prediction refused: $index")
            if (!neuralSuppressed) {
                val updated = (storedNativeContextLeft + chosen).takeLast(MAX_NEURAL_CONTEXT_CHARS)
                storedNativeContextLeft = updated
                catchingNonCancellation { engine.setNativeImeContextLeft(updated) }
            }
            val empty =
                publishNativeSnapshot(
                    NativeImeSnapshot.EMPTY,
                    allowPostCommitPrediction = true,
                    forcePostCommitPrediction = true,
                )
            return empty.copy(committed = chosen)
        }
        val snap =
            nativeImeSelectCandidate(index, limit = NATIVE_IME_PAGE_SIZE)
                ?: throw EngineBackendError.OperationFailed("candidate refused: $index")
        return publishNativeSnapshot(snap, allowPostCommitPrediction = true)
    }

    private suspend fun publishNativeSnapshot(
        native: NativeImeSnapshot,
        allowPostCommitPrediction: Boolean = false,
        forcePostCommitPrediction: Boolean = false,
    ): EngineSnapshot {
        nativeImeLastSnapshot = native
        if (!native.isComposing) {
            nativeImePageIndex = 0
        }
        if (native.commitText.isNotEmpty() && !neuralSuppressed) {
            storedNativeContextLeft = (storedNativeContextLeft + native.commitText).takeLast(MAX_NEURAL_CONTEXT_CHARS)
        }
        if (!native.isComposing && nativeImeOptionsDirty && isNativeImeMiddlewareActive) {
            nativeImeOptionsDirty = false
            val rebound = catchingNonCancellation { engine.bindNativeImeSession(nativeImeIsT9) }.getOrDefault(false)
            if (rebound) {
                nativeImeScheduler.resetForNewSession(engine.nativeImeCurrentGeneration())
                if (neuralSuppressed) {
                    catchingNonCancellation { engine.setNativeImePrivacy(true) }
                } else if (storedNativeContextLeft.isNotEmpty()) {
                    catchingNonCancellation { engine.setNativeImeContextLeft(storedNativeContextLeft) }
                }
            }
        }
        val schema = nativeImeSchemaID.ifEmpty { mutableSnapshot.value.schemaID }
        val mapped = toEngineSnapshot(native, schema)
        cancelPendingPrediction()
        mutableSnapshot.value = mapped.copy(committed = "")
        if ((allowPostCommitPrediction && native.commitText.isNotEmpty()) || forcePostCommitPrediction) {
            scheduleNativePrediction()
        }
        return mapped
    }

    // Refresh the shared prefix after dispatching the commit. A context window
    // rollover needs a full prefill even when the next key cancels prediction.
    private fun scheduleNativePrediction() {
        val idle = mutableSnapshot.value
        val context = storedNativeContextLeft
        val epoch = nativeImeScheduler.sessionEpoch
        val hint = nativeImeScheduler.latestGenerationHint

        fun stillIdle(): Boolean =
            isNativeImeHandlingComposition &&
                neuralModelLoaded &&
                neuralPredictionEnabled &&
                !neuralSuppressed &&
                !idle.isComposing &&
                !idle.isAsciiMode &&
                context.isNotEmpty() &&
                context == storedNativeContextLeft &&
                epoch == nativeImeScheduler.sessionEpoch &&
                hint == nativeImeScheduler.latestGenerationHint &&
                mutableSnapshot.value === idle &&
                lastPendingKeyCount == 0

        if (onAsyncSnapshotUpdated == null || !stillIdle()) return
        val job =
            nativeImeScope.launch {
                if (!stillIdle()) return@launch
                val start = System.nanoTime()
                catchingNonCancellation { engine.setNeuralContext(context) }
                val elapsedMs = (System.nanoTime() - start) / 1_000_000L
                if (elapsedMs < PREDICTION_IDLE_MS) delay(PREDICTION_IDLE_MS - elapsedMs)
                if (!stillIdle()) return@launch
                val words = catchingNonCancellation { engine.nativeImePredictNext(8) }.getOrNull()
                if (words.isNullOrEmpty() || !stillIdle()) return@launch
                val deliver = onAsyncSnapshotUpdated ?: return@launch
                val prediction =
                    idle.copy(
                        candidates = words.mapIndexed { i, word -> Candidate(index = i, text = word, comment = "") },
                        highlightedIndex = 0,
                        isPrediction = true,
                        pageIndex = 0,
                        pageSize = words.size,
                        isLastPage = true,
                    )
                mutableSnapshot.value = prediction
                deliver(prediction)
            }
        pendingPrediction.getAndSet(job)?.cancel()
    }

    /**
     * Binds a user action (candidate tap, Space, Backspace, syllable lock) deterministically to
     * the exact generation currently displayed on screen and cancels any in-flight Stage 2.
     */
    fun bindUserActionToDisplayedNativeGeneration(): Long {
        cancelPendingPrediction()
        val nativeGen = engine.bumpNativeImeGenerationHint()
        return nativeImeScheduler.bindUserActionToDisplayedGeneration(nativeGen)
    }

    suspend fun bindNativeImeMiddleware(isT9Layout: Boolean): Boolean {
        cancelPendingPrediction()
        lastStage1KeystrokeMs.set(0L)
        if (!nativeImeEnabled) {
            nativeImeBound = false
            nativeImeScheduler.resetForNewSession()
            return false
        }
        val bound = catchingNonCancellation { engine.bindNativeImeSession(isT9Layout) }.getOrDefault(false)
        val initialGen = if (bound) engine.nativeImeCurrentGeneration() else 0L
        nativeImeScheduler.resetForNewSession(initialGen)
        nativeImeBound = bound
        if (bound && neuralSuppressed) {
            catchingNonCancellation { engine.setNativeImePrivacy(true) }
        }
        return bound
    }

    /**
     * Fetches the current native snapshot, synchronously running neural rescoring for Page 1
     * when no newer keystroke is queued (`lastPendingKeyCount == 0`). This prevents first-row
     * candidate jitter from delayed/gated post-render rewrites while still skipping neural work
     * during rapid queued bursts.
     */
    private suspend fun fetchNativeSnapshot(
        offset: Int,
        limit: Int,
    ): NativeImeSnapshot? {
        val fast = catchingNonCancellation { engine.nativeImeSnapshotFast(offset, limit) }.getOrNull() ?: return null
        if (offset != 0 ||
            !neuralModelLoaded ||
            neuralSuppressed ||
            lastPendingKeyCount > 0 ||
            !fast.isComposing ||
            fast.lmRescored ||
            (fast.candidates.size <= 1 && fast.rawInput.length < LONG_INPUT_CHARS)
        ) {
            return fast
        }
        val rescored =
            catchingNonCancellation {
                engine.nativeImeRescoreIfCurrent(
                    expectedGeneration = fast.generation,
                    offset = 0,
                    limit = limit,
                )
            }.getOrNull()
        return rescored ?: fast
    }

    suspend fun processNativeImeKey(
        asciiByte: Byte,
        dx: Float = 0f,
        dy: Float = 0f,
        limit: Int = 24,
    ): NativeImeSnapshot? {
        if (!isNativeImeMiddlewareActive) return null
        val ok = catchingNonCancellation { engine.nativeImeProcessKey(asciiByte, dx, dy) }.getOrDefault(false)
        if (!ok) return null
        nativeImePageIndex = 0
        val snap = fetchNativeSnapshot(0, limit) ?: return null
        return publishNativeStage1(snap)
    }

    suspend fun nativeImeBackspace(limit: Int = 24): NativeImeSnapshot? {
        if (!isNativeImeMiddlewareActive) return null
        val ok = catchingNonCancellation { engine.nativeImeBackspace() }.getOrDefault(false)
        if (!ok) return null
        nativeImePageIndex = 0
        val snap = fetchNativeSnapshot(0, limit) ?: return null
        return publishNativeStage1(snap)
    }

    suspend fun nativeImeClear() {
        cancelPendingPrediction()
        lastStage1KeystrokeMs.set(0L)
        nativeImePageIndex = 0
        catchingNonCancellation { engine.nativeImeClear() }
        nativeImeScheduler.resetForNewSession(engine.nativeImeCurrentGeneration())
    }

    suspend fun nativeImeLockSyllable(
        spelling: String,
        spanStart: Int,
        spanEnd: Int,
        limit: Int = 24,
    ): NativeImeSnapshot? {
        if (!isNativeImeMiddlewareActive) return null
        val ok =
            catchingNonCancellation { engine.nativeImeLockSyllable(spelling, spanStart, spanEnd) }.getOrDefault(false)
        if (!ok) return null
        nativeImePageIndex = 0
        val snap = fetchNativeSnapshot(0, limit) ?: return null
        return publishNativeStage1(snap)
    }

    suspend fun nativeImeUnlockLast(limit: Int = 24): NativeImeSnapshot? {
        if (!isNativeImeMiddlewareActive) return null
        val ok = catchingNonCancellation { engine.nativeImeUnlockLast() }.getOrDefault(false)
        if (!ok) return null
        nativeImePageIndex = 0
        val snap = fetchNativeSnapshot(0, limit) ?: return null
        return publishNativeStage1(snap)
    }

    suspend fun nativeImeSelectCandidate(
        index: Int,
        expectedGeneration: Long? = null,
        limit: Int = 24,
    ): NativeImeSnapshot? {
        if (!isNativeImeMiddlewareActive) return null
        if (expectedGeneration != null && nativeImeScheduler.displayedGeneration != expectedGeneration) {
            return null
        }
        val ok = catchingNonCancellation { engine.nativeImeSelectCandidate(index) }.getOrDefault(false)
        if (!ok) return null
        nativeImePageIndex = 0
        val snap = fetchNativeSnapshot(0, limit) ?: return null
        return publishNativeStage1(snap)
    }

    suspend fun setNativeImePrivacy(enabled: Boolean) {
        if (enabled) cancelPendingPrediction()
        catchingNonCancellation { engine.setNativeImePrivacy(enabled) }
    }

    suspend fun setNativeImeContextLeft(textBeforeCursor: String) {
        if (neuralSuppressed) return
        val tail = textBeforeCursor.takeLast(MAX_NEURAL_CONTEXT_CHARS)
        storedNativeContextLeft = tail
        catchingNonCancellation {
            engine.setNativeImeContextLeft(tail)
        }
    }

    fun toEngineSnapshot(
        native: NativeImeSnapshot,
        schemaID: String,
    ): EngineSnapshot {
        val prev = mutableSnapshot.value
        val preedit: String
        val caretByte: Int
        if (nativeImeIsDoublePinyin) {
            val formatted = formatDoublePinyinPreedit(native)
            preedit = formatted.first
            caretByte = formatted.second
        } else {
            preedit =
                when {
                    nativeImeIsT9 -> sanitizeT9Preedit(native)
                    native.rawInput.contains('\'') -> native.committedPrefix + native.rawInput
                    else -> sanitizeFullPinyinPreedit(native)
                }
            val preeditBytes = preedit.toByteArray(Charsets.UTF_8).size
            val rawBytes = native.rawInput.toByteArray(Charsets.UTF_8).size
            caretByte =
                if (native.cursorPos >= rawBytes) {
                    preeditBytes
                } else {
                    val prefixBytes = native.committedPrefix.toByteArray(Charsets.UTF_8).size
                    (prefixBytes + native.cursorPos).coerceIn(0, preeditBytes)
                }
        }
        return EngineSnapshot(
            schemaID = schemaID,
            isAsciiMode = prev.isAsciiMode,
            isFullShape = prev.isFullShape,
            isAsciiPunct = prev.isAsciiPunct,
            committed = native.commitText,
            candidates =
                native.candidates.mapIndexed { index, cand ->
                    Candidate(index = index, text = cand.text, comment = "")
                },
            preedit = preedit,
            rawInput = native.rawInput,
            isComposing = native.isComposing,
            highlightedIndex = nativeImeHighlight.coerceAtMost(native.candidates.lastIndex),
            pageIndex = if (native.isComposing) nativeImePageIndex else 0,
            pageSize = NATIVE_IME_PAGE_SIZE,
            isLastPage = !native.hasMore,
            preeditCaretByte = caretByte,
        )
    }

    /**
     * Formats 26-key double-pinyin preedit with `'` syllable separators between typed pairs
     * (e.g. `nihc` -> `ni'hc`, `nihcg` -> `ni'hc'g`) while keeping English/CSW tokens intact
     * (e.g. `nihcyoutube` -> `ni'hc'youtube`) and preserving user-typed apostrophes and caret.
     */
    private fun formatDoublePinyinPreedit(native: NativeImeSnapshot): Pair<String, Int> {
        val raw = native.rawInput
        val prefix = native.committedPrefix
        val prefixBytes = prefix.toByteArray(Charsets.UTF_8).size
        if (raw.isEmpty()) return prefix to prefixBytes

        val engineTokens =
            native.preedit
                .removePrefix(prefix)
                .trim()
                .split(' ')
                .filter { it.isNotEmpty() }

        val out = StringBuilder(prefix.length + raw.length + raw.length / 2)
        out.append(prefix)
        val rawLen = raw.length
        val targetRawPos = native.cursorPos.coerceIn(0, rawLen)
        var mappedCaretByte = -1
        var rawPos = 0
        var tokIdx = 0
        var emittedSegment = false

        while (rawPos < rawLen) {
            if (rawPos == targetRawPos && mappedCaretByte < 0) {
                mappedCaretByte = out.toString().toByteArray(Charsets.UTF_8).size
            }
            val ch = raw[rawPos]
            if (ch == '\'') {
                out.append('\'')
                rawPos++
                emittedSegment = false
                continue
            }
            if (emittedSegment) {
                out.append('\'')
            }
            val tok = engineTokens.getOrNull(tokIdx)
            val isLongExactToken =
                tok != null &&
                    tok.length > 2 &&
                    rawPos + tok.length <= rawLen &&
                    raw.regionMatches(rawPos, tok, 0, tok.length, ignoreCase = true)
            val segLen =
                if (isLongExactToken) {
                    tok.length
                } else {
                    var n = 0
                    while (n < 2 && rawPos + n < rawLen && raw[rawPos + n] != '\'') {
                        n++
                    }
                    n
                }
            for (k in 0 until segLen) {
                if (rawPos == targetRawPos && mappedCaretByte < 0) {
                    mappedCaretByte = out.toString().toByteArray(Charsets.UTF_8).size
                }
                out.append(raw[rawPos])
                rawPos++
            }
            emittedSegment = true
            if (tok != null) tokIdx++
        }
        val finalText = out.toString()
        val finalBytes = finalText.toByteArray(Charsets.UTF_8).size
        val caret = if (mappedCaretByte >= 0) mappedCaretByte else finalBytes
        return finalText to caret.coerceIn(0, finalBytes)
    }

    /**
     * Defense-in-depth for 26-key full pinyin: the displayed preedit after [committedPrefix] may
     * insert spaces between typed syllables, never hallucinate untyped letters (e.g. `g` -> `gen`).
     */
    private fun sanitizeFullPinyinPreedit(native: NativeImeSnapshot): String {
        val fallback = native.committedPrefix + native.rawInput
        val candidate = native.preedit
        if (candidate.isEmpty() || !candidate.startsWith(native.committedPrefix)) return fallback
        val tail = candidate.removePrefix(native.committedPrefix)
        val compact = tail.filterNot { it == ' ' }
        return if (compact.equals(native.rawInput, ignoreCase = true)) candidate else fallback
    }

    /**
     * Defense-in-depth for 9-key T9: displayed letters after [committedPrefix] must never exceed
     * the number of non-separator digits typed so far (e.g. `4` -> `h`, never `he`).
     */
    private fun sanitizeT9Preedit(native: NativeImeSnapshot): String {
        val candidate = native.preedit
        if (candidate.isEmpty()) return native.committedPrefix + native.rawInput
        if (!candidate.startsWith(native.committedPrefix)) return candidate
        val tail = candidate.removePrefix(native.committedPrefix)
        val maxLetters = native.rawInput.count { it != '\'' }
        val tailLetters = tail.count { it != ' ' && it != '\'' }
        if (tailLetters <= maxLetters) return candidate
        val trimmed = StringBuilder(tail.length)
        var kept = 0
        for (ch in tail) {
            if (ch == ' ' || ch == '\'') {
                if (kept > 0 && kept < maxLetters) trimmed.append(ch)
            } else if (kept < maxLetters) {
                trimmed.append(ch)
                kept++
            }
        }
        val sep = if (native.committedPrefix.isNotEmpty() && trimmed.isNotEmpty()) " " else ""
        return native.committedPrefix + sep + trimmed.toString().trim()
    }

    private fun publishNativeStage1(snapshot: NativeImeSnapshot): NativeImeSnapshot? {
        val epoch = nativeImeScheduler.sessionEpoch
        // Never schedule delayed post-render Stage-2 rewrites for Page-1 candidates:
        // synchronous rescoring in [fetchNativeSnapshot] (when pending keys == 0) keeps
        // the visible candidate strip jitter-free.
        cancelPendingPrediction()
        val decision =
            nativeImeScheduler.acceptStage1(
                snapshot = snapshot,
                epoch = epoch,
                allowStage2 = false,
            )
        if (!decision.shouldPublish) return null
        if (!snapshot.isComposing) {
            lastStage1KeystrokeMs.set(0L)
        }
        return snapshot
    }

    private suspend fun publish(snapshot: RimeSnapshot): EngineSnapshot {
        val mapped = snapshot.toEngineSnapshot(engine)
        mutableSnapshot.value = mapped
        return mapped
    }

    private fun RimeException.asBackendError(): EngineBackendError =
        when (kind) {
            RimeException.Kind.NOT_STARTED,
            RimeException.Kind.NO_SESSION,
            -> EngineBackendError.NotReady()

            RimeException.Kind.INITIALIZATION_FAILED,
            RimeException.Kind.SNAPSHOT_UNAVAILABLE,
            -> EngineBackendError.SetupFailed(message ?: "engine unavailable")

            RimeException.Kind.OPERATION_FAILED ->
                EngineBackendError.OperationFailed(
                    message ?: "engine operation failed",
                )
        }

    /**
     * The active schema's display context, read once per schema: the bridge opens the schema's
     * dictionary to answer, which is far too slow for every key.
     */
    private suspend fun displayContext(schemaID: String): RimeDisplayContext? {
        if (displayContextSchema == schemaID) return displayContextValue
        val context =
            catchingNonCancellation { engine.displayContextJson() }
                .getOrNull()
                ?.let { RimeDisplayContext.fromJson(it) }
        displayContextSchema = schemaID
        displayContextValue = context
        return context
    }

    private var displayContextSchema: String? = null
    private var displayContextValue: RimeDisplayContext? = null

    /**
     * Maps a bridge snapshot, resolving the composition display in the same engine turn as the
     * candidate page so the two always describe one state.
     *
     * A schema that declares a `keyboard_adapter` block is marked even without a display request,
     * so a declared 9-key `canonical` transport code is never echoed. The capability is consulted for
     * a decode only when the front end asked for spelling (a compact layout) and the context
     * authorizes it; a compact layout that gets no display value instead receives the highlighted
     * candidate's proven reading, never a guess.
     */
    private suspend fun RimeSnapshot.toEngineSnapshot(backend: RimeEnginePort): EngineSnapshot {
        var syllables = emptyList<String>()
        var spelling = ""
        var capability: SchemaDisplayCapability? = null
        var capabilityPresent = false
        var declaredMode = CompositionDisplayMode.NATIVE
        // The scheme menu has no spelling to display.
        val composing = isComposing && !hasPredictionComposition && !isSchemeMenu
        val demanded = composing && spellingDemand?.invoke() == true
        if (composing) {
            val context = displayContext(schemaId)
            capabilityPresent = context?.capabilityPresent ?: false
            declaredMode = context?.capability?.mode ?: CompositionDisplayMode.NATIVE
            if (demanded && context?.authorizedMode() != null) {
                capability = context.capability
                // Read by the engine in the same call as this snapshot (RimeEngine.spellingDemand).
                highlightedSyllables?.let {
                    syllables = it.syllables
                    spelling = it.syllables.joinToString(it.separator)
                }
            }
        }
        val base = mapped(spelling, declaredMode == CompositionDisplayMode.CANONICAL)
        val resolved = CompositionDisplayPolicy.applied(base, syllables, capability, capabilityPresent).first
        if (!demanded || resolved.highlightedDisplay.isNotEmpty()) return resolved
        val reading = verifiedReading(backend, resolved)
        return if (reading == null) resolved else resolved.copy(highlightedReading = reading)
    }

    /**
     * The highlighted candidate's reading when the engine proves both where it sits in the preedit
     * (the highlighted syllables) and that it has exactly that one complete pronunciation.
     */
    private suspend fun verifiedReading(
        backend: RimeEnginePort,
        snapshot: EngineSnapshot,
    ): String? {
        val local = snapshot.highlightedIndex
        if (local !in snapshot.candidates.indices) return null
        val absolute = if (snapshot.pageSize > 0) snapshot.pageIndex * snapshot.pageSize + local else local
        val highlight = catchingNonCancellation { backend.highlightedSyllables() }.getOrNull() ?: return null
        val readings = catchingNonCancellation { backend.candidateSyllables(absolute) }.getOrNull() ?: return null
        if (!readings.isComplete || readings.paths.size != 1 || readings.paths[0] != highlight.syllables) return null
        return highlight.syllables.joinToString(highlight.separator)
    }

    override suspend fun verifiedHighlightedReading(
        absoluteIndex: Int,
        expectedText: String,
        physicalLayoutEligible: Boolean,
    ): String? {
        if (isNativeImeHandlingComposition) return null
        if (!physicalLayoutEligible || expectedText.isEmpty() || absoluteIndex < 0) return null
        val current = mutableSnapshot.value
        val local = if (current.pageSize > 0) absoluteIndex - current.pageIndex * current.pageSize else absoluteIndex
        if (current.highlightedIndex != local || current.candidates.getOrNull(local)?.text != expectedText) return null
        return verifiedReading(engine, current)
    }

    // librime represents post-commit suggestions as a zero-length placeholder composition. The
    // scheme menu (librime's switcher, opened by `switcher/hotkeys`) is empty-input too, but it is
    // a menu of its own engine, whose schema is librime's unnamed `.default`: it is a composition
    // that takes keys, never a prediction to dismiss.
    private val RimeSnapshot.hasPredictionComposition: Boolean
        get() = isComposing && input.isEmpty() && !isSchemeMenu

    private val RimeSnapshot.isSchemeMenu: Boolean
        get() = schemaId == SCHEME_MENU_SCHEMA_ID

    private fun RimeSnapshot.mapped(
        spelling: String,
        hidesNumericTransportCode: Boolean,
    ): EngineSnapshot =
        EngineSnapshot(
            // The menu's own `.default` is not a scheme the keyboard could select: the scheme in
            // use stays the one the menu was opened over until the menu switches it.
            schemaID = if (isSchemeMenu) mutableSnapshot.value.schemaID else schemaId,
            // The bridge exposes the consumed commit text, not librime's pending commit
            // preview, so the preview stays empty instead of duplicating `committed`
            // under a second name.
            isAsciiMode = isAsciiMode,
            isFullShape = isFullShape,
            isAsciiPunct = isAsciiPunct,
            preeditSelection = selectionIn(preedit, preeditSelStart, preeditSelEnd),
            committed = commitText,
            candidates =
                candidates.mapIndexed { index, candidate ->
                    Candidate(
                        index = index,
                        text = candidate.text,
                        comment = candidate.comment.orEmpty(),
                        selectKey = candidate.selectKey,
                        selectLabel = candidate.selectLabel,
                    )
                },
            preedit = if (hasPredictionComposition) "" else preedit,
            rawInput = input,
            isComposing = isComposing && !hasPredictionComposition,
            highlightedIndex = if (candidates.isEmpty()) -1 else highlightedIndex,
            pageIndex = pageIndex,
            pageSize = pageSize,
            isLastPage = isLastPage,
            preeditSelStart = preeditSelStart,
            preeditSelEnd = preeditSelEnd,
            preeditCaretByte = preeditCursor,
            highlightedSpelling = spelling,
            hidesNumericTransportCode = hidesNumericTransportCode,
            isPrediction = hasPredictionComposition && candidates.isNotEmpty(),
        )

    private fun selectionIn(
        text: String,
        startByte: Int,
        endByte: Int,
    ): TextSelection {
        val start = utf8ByteOffsetToUtf16(text, startByte)
        val end = utf8ByteOffsetToUtf16(text, endByte)
        return TextSelection(start = start, length = (end - start).coerceAtLeast(0))
    }

    /** Converts a byte offset in [text]'s UTF-8 encoding to a UTF-16 index. */
    private fun utf8ByteOffsetToUtf16(
        text: String,
        byteOffset: Int,
    ): Int {
        if (byteOffset <= 0) return 0
        var bytes = 0
        var utf16 = 0
        while (utf16 < text.length && bytes < byteOffset) {
            val codePoint = text.codePointAt(utf16)
            val byteLength =
                when {
                    codePoint < 0x80 -> 1
                    codePoint < 0x800 -> 2
                    codePoint < 0x10000 -> 3
                    else -> 4
                }
            bytes += byteLength
            utf16 += Character.charCount(codePoint)
        }
        return utf16.coerceAtMost(text.length)
    }

    companion object {
        private const val PREDICTION_IDLE_MS = 32L

        /** The schema id librime's switcher reports while its menu is open (rime/schema.cc). */
        private const val SCHEME_MENU_SCHEMA_ID = ".default"
        private const val TOUCH_OFFSET_PROPERTY = "songyan_lm.touch"

        /** Convenience factory used by the app's published-engine factory. */
        suspend fun create(
            sharedDataDir: java.io.File,
            userDataDir: java.io.File,
            compiledDir: java.io.File,
            appName: String,
            appVersion: String,
            /** Keeps the user's schema switch choices; null means switches are neither shown nor kept. */
            optionPreferences: EngineOptionPreferences? = null,
            /** Scopes the saved switch choices to the installed scheme source. */
            optionResourceID: String = "",
        ): RimeEngineBackend {
            val engine =
                RimeEngine.createPrebuilt(
                    sharedDataDir = sharedDataDir,
                    userDataDir = userDataDir,
                    appName = appName,
                    appVersion = appVersion,
                    compiledDir = compiledDir,
                )
            val support =
                optionPreferences?.takeIf { optionResourceID.isNotEmpty() }?.let {
                    OptionSupport(optionResourceID, sharedDataDir, compiledDir, it)
                }
            val backend = RimeEngineBackend(engine, support)
            engine.createSession()
            backend.setup(sharedDataDir.absolutePath, userDataDir.absolutePath)
            backend.encodingAdapters =
                withContext(Dispatchers.IO) {
                    EncodingAdapterRegistry.read(compiledDir, backend.availableSchemas.map { it.id }.toSet())
                }
            backend.refreshNativeImeBinding()
            return backend
        }
    }
}

/** The `librime-predict` switch; off while learning is suppressed. */
private const val PREDICTION_OPTION = "prediction"
private const val MAX_NEURAL_CONTEXT_CHARS = 96
private const val NATIVE_IME_PAGE_SIZE = 24
private const val KEY_TIER3 = "songyan_lm/tier3"
private const val KEY_TIER3_ON_DEMAND = "songyan_lm/tier3_on_demand"
private const val KEY_TRANSLATOR_DICTIONARY = "translator/dictionary"
private const val BUILTIN_BASIC_DICTIONARY = "songyan_basic"
private val DOUBLE_PINYIN_SCHEMA_IDS =
    setOf(
        "songyan_flypy",
        "songyan_double_pinyin",
        "songyan_mspy",
        "songyan_abc",
        "songyan_sogou",
        "songyan_ziguang",
    )
private val SCRIPT_OPTION_NAMES = setOf("zht", "zh_tw", "zh_hk", "simplification", "traditionalization")

private fun isYamlTrue(value: String?): Boolean =
    value != null &&
        (
            value.equals("true", ignoreCase = true) ||
                value == "1" ||
                value.equals("yes", ignoreCase = true) ||
                value.equals("on", ignoreCase = true)
        )

/** [runCatching] that lets coroutine cancellation through. */
private inline fun <T> catchingNonCancellation(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Result.failure(error)
    }
