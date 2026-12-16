package app.songyan.ime.rime

/**
 * Direct JNI surface over the synced `rb_*` / `rls_*` C bridge.
 *
 * Every function here is a single native call that must happen on the engine's one
 * dispatcher thread; nothing in this file is safe to call from the main thread. All
 * strings cross the boundary once, and lazily allocated native memory is released
 * inside the same call, so no librime-owned pointer is retained by Kotlin.
 */
internal object RimeNative {
    private var loaded = false
    private var loadError: String? = null

    /** Name of the single native library built by native/android (all deps static). */
    private const val LIBRARY = "songyan_rime"

    @Synchronized
    fun ensureLoaded(): Boolean {
        if (loaded) return true
        loadError?.let { return false }
        try {
            System.loadLibrary(LIBRARY)
            loaded = true
            return true
        } catch (e: UnsatisfiedLinkError) {
            loadError = e.message ?: "cannot load lib$LIBRARY.so"
            return false
        }
    }

    /** Why loading failed, or null when the library is available. */
    fun loadFailure(): String? {
        ensureLoaded()
        return if (loaded) null else loadError
    }

    // ---- engine lifetime ---------------------------------------------------

    external fun nativeEngineCreate(
        sharedDataDir: String,
        userDataDir: String,
        appName: String,
        appVersion: String?,
    ): Long

    external fun nativeEngineCreatePrebuilt(
        sharedDataDir: String,
        userDataDir: String,
        appName: String,
        appVersion: String?,
        compiledDir: String,
    ): Long

    external fun nativeEngineDestroy(engine: Long)

    external fun nativeEngineReady(engine: Long): Boolean

    external fun nativeEngineLastError(engine: Long): String?

    external fun nativeEngineVersion(engine: Long): String?

    external fun nativeComponentAvailable(name: String): Boolean

    external fun nativeLastDeployState(engine: Long): Int

    // ---- sessions ----------------------------------------------------------

    external fun nativeSessionCreate(engine: Long): Long

    external fun nativeSessionDestroy(
        engine: Long,
        session: Long,
    )

    // ---- input -------------------------------------------------------------

    external fun nativeProcessKey(
        engine: Long,
        session: Long,
        keycode: Int,
        mask: Int,
    ): Boolean

    external fun nativeCommitComposition(
        engine: Long,
        session: Long,
    ): Boolean

    external fun nativeSelectCandidateOnPage(
        engine: Long,
        session: Long,
        index: Int,
    ): Boolean

    external fun nativeDeleteCandidate(
        engine: Long,
        session: Long,
        index: Int,
    ): Boolean

    external fun nativeReadCandidates(
        session: Long,
        fromIndex: Int,
        count: Int,
    ): Array<String?>?

    /** Replaces the raw input of [session] without key processing (word-completion lookups only). */
    external fun nativeSetInput(
        engine: Long,
        session: Long,
        input: String,
    ): Boolean

    external fun nativeSelectCandidate(
        engine: Long,
        session: Long,
        index: Int,
    ): Boolean

    external fun nativeChangePage(
        engine: Long,
        session: Long,
        backward: Boolean,
    ): Boolean

    external fun nativeClearComposition(
        engine: Long,
        session: Long,
    ): Boolean

    external fun nativeMoveCaret(
        engine: Long,
        session: Long,
        offset: Int,
    ): Boolean

    external fun nativeSimulateKeySequence(
        engine: Long,
        session: Long,
        sequence: String,
    ): Boolean

    external fun nativeSetOption(
        engine: Long,
        session: Long,
        option: String,
        value: Boolean,
    ): Boolean

    external fun nativeGetOption(
        engine: Long,
        session: Long,
        option: String,
    ): Boolean

    external fun nativeSetProperty(
        engine: Long,
        session: Long,
        prop: String,
        value: String,
    ): Boolean

    // ---- schema ------------------------------------------------------------

    external fun nativeSelectSchema(
        engine: Long,
        session: Long,
        schemaId: String,
    ): Boolean

    external fun nativeCurrentSchema(
        engine: Long,
        session: Long,
    ): String?

    // ---- state -------------------------------------------------------------

    /**
     * Fills [ints] (see [SNAPSHOT_INT_COUNT]) and returns the text fields, or null when the
     * state cannot be read. [withSyllables] folds the highlighted-syllables read into the same
     * call so it always describes the candidate this snapshot highlights.
     */
    external fun nativeSnapshot(
        engine: Long,
        session: Long,
        ints: IntArray,
        withSyllables: Boolean,
    ): Array<String?>?

    /** Decodes [bytes] with the bridge's strict UTF-8 reader; for tests only. */
    external fun nativeUtf8Probe(bytes: ByteArray): String?

    // ---- maintenance -------------------------------------------------------

    external fun nativeSyncUserData(engine: Long): Boolean

    external fun nativeStartMaintenance(
        engine: Long,
        full: Boolean,
    ): Boolean

    external fun nativeJoinMaintenance(engine: Long)

    // ---- schema configuration ---------------------------------------------

    external fun nativeSchemaValues(
        schemaId: String,
        keys: Array<String>,
    ): Array<String?>?

    external fun nativeSchemaStringList(
        schemaId: String,
        key: String,
    ): Array<String?>?

    external fun nativeSchemaList(): Array<String?>?

    // ---- spelling / ambiguity / grammar ------------------------------------

    external fun nativeSpellingReset()

    external fun nativeSpellingDecodeCount(): Long

    external fun nativeHighlightedSpelling(session: Long): String?

    external fun nativeHighlightedSyllablesJson(session: Long): String?

    external fun nativeDisplayContextJson(session: Long): String?

    external fun nativeRewriteVerificationJson(session: Long): String?

    external fun nativeContextMetadataJson(session: Long): String?

    external fun nativeSyllableDisplayMapJson(session: Long): String?

    external fun nativeCandidateSyllablesJson(
        session: Long,
        index: Int,
    ): String?

    external fun nativeAmbiguitySpellingsJson(
        session: Long,
        maxItems: Int,
    ): String?

    external fun nativeApplyAmbiguitySpelling(
        session: Long,
        expectedInput: String,
        segmentStart: Int,
        segmentEnd: Int,
        spelling: String,
    ): Int

    external fun nativeRestoreAmbiguitySpelling(
        session: Long,
        expectedInput: String,
        segmentStart: Int,
        segmentEnd: Int,
        expectedSpelling: String,
        reducedCode: String,
    ): Int

    external fun nativeGrammarDiagnosticsReset(enabled: Boolean)

    external fun nativeGrammarDiagnosticsJson(): String?

    external fun nativeGrammarSessionLoaded(
        session: Long,
        modelPath: String,
    ): Boolean

    // ---- levers (learning backup) ------------------------------------------

    external fun nativeLeversAvailable(): Boolean

    external fun nativeLeversPrepareInstallation(): Boolean

    external fun nativeUserDictList(): Array<String?>?

    external fun nativeBackupUserDict(name: String): Boolean

    external fun nativeRestoreUserDict(file: String): Boolean

    external fun nativeUserDataSyncDir(): String?

    external fun nativeDeploySchema(file: String): Boolean

    /**
     * Decodes the flat array produced by rime_jni.cc `nativeSchemaValues`.
     *
     * The bridge emits a `(key, value)` pair **only for keys that exist**, in request
     * order, so the array is sparse: it must be decoded by the returned key. Reading it
     * by request position would attribute a present key's value to an earlier missing
     * key. A trailing unpaired element (a truncated array) is ignored rather than read
     * as a value, and null entries are skipped.
     */
    fun decodeSchemaValues(flat: Array<String?>): Map<String, String> {
        val values = LinkedHashMap<String, String>()
        var index = 0
        while (index + 1 < flat.size) {
            val key = flat[index]
            val value = flat[index + 1]
            if (key != null && value != null) values[key] = value
            index += 2
        }
        return values
    }

    /** Length of the primitive array [nativeSnapshot] fills. */
    const val SNAPSHOT_INT_COUNT = 13

    private const val STRING_HEADER = 7

    /**
     * Decodes the arrays produced by rime_jni.cc `SnapshotToArray`.
     *
     * [ints]: isComposing, isAsciiMode, isFullShape, isAsciiPunct, preeditCursor,
     * preeditSelStart, preeditSelEnd, pageNo, pageSize, isLastPage, highlightedIndex,
     * labelCount, candidateCount. [strings]: schemaId, schemaName, input, preedit,
     * commitText, selectKeys, highlighted-syllables JSON, the labels, then `(text, comment)` per
     * candidate. Undeclared select keys/labels stay null so the front end never fabricates
     * the default 1..9 keys. A string array shorter than the declared counts is a bridge bug:
     * the missing candidates are dropped, never invented.
     */
    fun decodeSnapshot(
        ints: IntArray,
        strings: Array<String?>,
    ): RimeSnapshot {
        val labelCount = ints[11].coerceIn(0, maxOf(0, strings.size - STRING_HEADER))
        val candidatesIndex = STRING_HEADER + labelCount
        val candidateCount = ints[12].coerceIn(0, maxOf(0, (strings.size - candidatesIndex) / 2))
        val selectKeys = strings.getOrNull(5)?.map { it.toString() }.orEmpty()
        val selectLabels = ArrayList<String>(labelCount)
        for (i in 0 until labelCount) {
            selectLabels.add(strings[STRING_HEADER + i].orEmpty())
        }
        val candidates = ArrayList<RimeCandidate>(candidateCount)
        for (i in 0 until candidateCount) {
            candidates.add(
                RimeCandidate(
                    text = strings[candidatesIndex + i * 2].orEmpty(),
                    comment = strings[candidatesIndex + i * 2 + 1],
                    selectKey = selectKeys.getOrNull(i),
                    selectLabel = selectLabels.getOrNull(i),
                ),
            )
        }
        return RimeSnapshot(
            schemaId = strings.getOrNull(0).orEmpty(),
            schemaName = strings.getOrNull(1).orEmpty(),
            isComposing = ints[0] != 0,
            isAsciiMode = ints[1] != 0,
            isFullShape = ints[2] != 0,
            isAsciiPunct = ints[3] != 0,
            input = strings.getOrNull(2).orEmpty(),
            preedit = strings.getOrNull(3).orEmpty(),
            preeditCursor = ints[4],
            preeditSelStart = ints[5],
            preeditSelEnd = ints[6],
            pageIndex = ints[7],
            pageSize = ints[8],
            isLastPage = ints[9] != 0,
            highlightedIndex = ints[10],
            candidates = candidates,
            commitText = strings.getOrNull(4).orEmpty(),
            highlightedSyllables = strings.getOrNull(6)?.let { RimeHighlightedSyllables.fromJson(it) },
        )
    }

    // ---- SongyanLM (.sylm) neural rerank & prediction ----------------------

    external fun nativeLmLoadModel(path: String): Boolean

    external fun nativeLmUnloadModel()

    external fun nativeLmIsLoaded(): Boolean

    external fun nativeLmLoadGrammar(path: String): Boolean

    external fun nativeLmUnloadGrammar()

    external fun nativeLmSetEnabled(enabled: Boolean)

    external fun nativeLmSetPendingKeys(pending: Int)

    external fun nativeLmSetContext(text: String)

    external fun nativeLmTrimMemory()

    external fun nativeLmPredictNext(
        beamWidth: Int,
        maxSteps: Int,
        topK: Int,
    ): Array<String?>?

    external fun nativeLmMountPack(path: String): Boolean

    external fun nativeLmUnmountPack(packName: String): Boolean

    external fun nativeLmSetAllowedPacks(packNames: Array<String>?): Boolean

    external fun nativeLmInspectFile(
        path: String,
        longs: LongArray,
    ): Array<String?>?

    const val LM_INSPECT_LONG_COUNT = 11

    fun decodeModelInspect(
        longs: LongArray,
        strings: Array<String?>,
    ): SongyanModelHeaderInfo? {
        if (longs.size < LM_INSPECT_LONG_COUNT || strings.size < 3) return null
        val kind = SongyanModelKind.fromMagic(strings[0].orEmpty()) ?: return null
        val tierOrPack = strings[1].orEmpty().ifEmpty { null }
        val archHashHex = strings[2].orEmpty().ifEmpty { null }
        return SongyanModelHeaderInfo(
            kind = kind,
            formatVersion = longs[0].toInt(),
            fileSize = longs[2],
            declaredFileSize = longs[2],
            vocabSize = longs[4].toInt(),
            dModel = longs[5].toInt(),
            nLayers = longs[6].toInt(),
            qatBits = longs[9].toInt(),
            tier = if (kind == SongyanModelKind.V10_PACK) null else tierOrPack,
            packName = if (kind == SongyanModelKind.V10_PACK) tierOrPack else null,
            embeddedPacks = emptyList(),
            archHashHex = archHashHex,
            capabilities = longs[1].toInt(),
            estActiveRamBytes = longs[3],
        )
    }

    // ---- SongyanIME (native C++20 two-stage decoder middleware) ------------

    external fun nativeImeBindSession(
        session: Long,
        isT9Layout: Boolean,
    ): Boolean

    external fun nativeImeRefreshOptions(session: Long): Boolean

    external fun nativeImeIsActive(session: Long): Boolean

    /** Thread-safe atomic read callable from the main thread without blocking on the engine thread. */
    external fun nativeImeCurrentGeneration(session: Long): Long

    /** Thread-safe atomic bump callable from the main thread on keydown to cancel in-flight Stage 2. */
    external fun nativeImeBumpGenerationHint(session: Long): Long

    external fun nativeImeProcessKey(
        session: Long,
        ch: Byte,
        dx: Float,
        dy: Float,
    ): Boolean

    external fun nativeImeBackspace(session: Long): Boolean

    external fun nativeImeClear(session: Long)

    external fun nativeImeMoveCursor(
        session: Long,
        pos: Int,
    ): Boolean

    external fun nativeImeLockSyllable(
        session: Long,
        spelling: String,
        spanStart: Int,
        spanEnd: Int,
    ): Boolean

    external fun nativeImeUnlockLast(session: Long): Boolean

    external fun nativeImeSelectCandidate(
        session: Long,
        candidateIndex: Int,
    ): Boolean

    external fun nativeImeDeleteCandidate(
        session: Long,
        candidateIndex: Int,
    ): Boolean

    external fun nativeImeSetPrivacy(
        session: Long,
        enabled: Boolean,
    )

    external fun nativeImeSetContextLeft(
        session: Long,
        contextLeft: String,
    )

    external fun nativeImeGetSnapshotFast(
        session: Long,
        offset: Int,
        limit: Int,
        outHeader: LongArray,
        outCandInts: IntArray,
        outRailInts: IntArray,
    ): Array<String?>?

    external fun nativeImeRescoreIfCurrent(
        session: Long,
        expectedGeneration: Long,
        offset: Int,
        limit: Int,
        outHeader: LongArray,
        outCandInts: IntArray,
        outRailInts: IntArray,
    ): Array<String?>?

    external fun nativeImePredictNext(
        session: Long,
        maxResults: Int,
    ): String?

    const val NATIVE_IME_HEADER_COUNT = 9
    const val NATIVE_IME_CAND_STRIDE = 4
    const val NATIVE_IME_RAIL_STRIDE = 4
    const val NATIVE_IME_MAX_RAIL_ITEMS = 64

    fun decodeNativeImeSnapshot(
        header: LongArray,
        candInts: IntArray,
        railInts: IntArray,
        strings: Array<String?>,
    ): NativeImeSnapshot? {
        if (header.size < NATIVE_IME_HEADER_COUNT || strings.size < 4) return null
        val candCount =
            header[6]
                .toInt()
                .coerceIn(0, minOf(candInts.size / NATIVE_IME_CAND_STRIDE, maxOf(0, (strings.size - 4) / 2)))
        val railBaseStrings = 4 + candCount * 2
        val maxRailFromStrings = maxOf(0, strings.size - railBaseStrings)
        val maxRailFromInts = railInts.size / NATIVE_IME_RAIL_STRIDE
        val maxTotalRail = minOf(maxRailFromStrings, maxRailFromInts)
        val lockedCount = header[7].toInt().coerceIn(0, maxTotalRail)
        val optionCount = header[8].toInt().coerceIn(0, maxOf(0, maxTotalRail - lockedCount))

        val candidates = ArrayList<NativeImeCandidate>(candCount)
        for (i in 0 until candCount) {
            val base = i * NATIVE_IME_CAND_STRIDE
            val flags = candInts[base + 2]
            candidates.add(
                NativeImeCandidate(
                    text = strings[4 + i * 2].orEmpty(),
                    canonicalSyllables = strings[4 + i * 2 + 1].orEmpty(),
                    spanStart = candInts[base],
                    spanEnd = candInts[base + 1],
                    score = Float.fromBits(candInts[base + 3]),
                    isSentence = (flags and (1 shl 0)) != 0,
                    isEnglish = (flags and (1 shl 1)) != 0,
                    isCodeSwitched = (flags and (1 shl 2)) != 0,
                    isUserWord = (flags and (1 shl 3)) != 0,
                    isTypoRepaired = (flags and (1 shl 4)) != 0,
                ),
            )
        }

        val railLocked = ArrayList<NativeImeRailItem>(lockedCount)
        for (i in 0 until lockedCount) {
            val base = i * NATIVE_IME_RAIL_STRIDE
            val flags = railInts[base + 3]
            railLocked.add(
                NativeImeRailItem(
                    spelling = strings[railBaseStrings + i].orEmpty(),
                    syllableId = railInts[base],
                    spanStart = railInts[base + 1],
                    spanEnd = railInts[base + 2],
                    isExact = (flags and 1) != 0,
                    isFuzzy = (flags and 2) != 0,
                ),
            )
        }

        val railOptions = ArrayList<NativeImeRailItem>(optionCount)
        for (i in 0 until optionCount) {
            val railIdx = lockedCount + i
            val base = railIdx * NATIVE_IME_RAIL_STRIDE
            val flags = railInts[base + 3]
            railOptions.add(
                NativeImeRailItem(
                    spelling = strings[railBaseStrings + railIdx].orEmpty(),
                    syllableId = railInts[base],
                    spanStart = railInts[base + 1],
                    spanEnd = railInts[base + 2],
                    isExact = (flags and 1) != 0,
                    isFuzzy = (flags and 2) != 0,
                ),
            )
        }

        return NativeImeSnapshot(
            generation = header[0],
            lmRescored = header[1] != 0L,
            preedit = strings[0].orEmpty(),
            committedPrefix = strings[1].orEmpty(),
            rawInput = strings[2].orEmpty(),
            commitText = strings[3].orEmpty(),
            cursorPos = header[2].toInt(),
            allowedPacksMask = header[3].toInt(),
            hasMore = header[4] != 0L,
            totalLoaded = header[5].toInt(),
            candidates = candidates,
            railLocked = railLocked,
            railOptions = railOptions,
        )
    }
}
