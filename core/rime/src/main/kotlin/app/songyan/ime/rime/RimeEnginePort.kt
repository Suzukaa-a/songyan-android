package app.songyan.ime.rime

import app.songyan.ime.keyboard.engine.VoiceReplacement
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * Narrow internal boundary between [RimeEngineBackend] and [RimeEngine], enabling deterministic
 * JVM unit tests of backend routing without requiring native JNI libraries.
 */
internal interface RimeEnginePort {
    val status: StateFlow<RimeStatus>
    val snapshot: StateFlow<RimeSnapshot>
    val learningSuppressionIntact: Boolean
    var spellingDemand: (() -> Boolean)?

    suspend fun schemas(): List<RimeSchema>

    suspend fun readSnapshot(): RimeSnapshot

    suspend fun selectSchema(schemaId: String): Boolean

    suspend fun schemaValue(
        schemaId: String,
        key: String,
    ): String?

    suspend fun schemaValues(
        schemaId: String,
        keys: List<String>,
    ): Map<String, String>?

    suspend fun processKey(key: RimeKey): RimeActionResult

    suspend fun sendUnhandledKey(key: RimeKey): RimeActionResult?

    suspend fun setRawInput(input: String): RimeSnapshot?

    suspend fun moveCaret(offset: Int): RimeActionResult

    suspend fun commitComposition(): RimeActionResult

    suspend fun cancelComposition(): RimeSnapshot

    suspend fun selectCandidate(index: Int): RimeSnapshot?

    suspend fun selectCandidateAbsolute(index: Int): RimeSnapshot?

    suspend fun deleteCandidate(index: Int): RimeSnapshot?

    suspend fun pageForward(): RimeSnapshot?

    suspend fun pageBackward(): RimeSnapshot?

    suspend fun setOption(
        name: String,
        value: Boolean,
    ): Boolean

    suspend fun option(name: String): Boolean

    suspend fun setProperty(
        name: String,
        value: String,
    ): Boolean

    suspend fun wordCompletions(
        prefix: String,
        schemaId: String,
        limit: Int,
    ): List<String>?

    suspend fun wordCompletionSchemas(sourceSchemaId: String): List<String>

    fun releaseWordCompletionsAsync()

    suspend fun readCandidates(
        fromIndex: Int,
        count: Int,
        includeReadings: Boolean = false,
    ): List<RimeReadCandidate>?

    suspend fun scanFilteredReadings(
        fromIndex: Int,
        maxScan: Int,
        targetMatches: Int,
        prefix: List<String>,
        prefixEndsTyped: Boolean = false,
    ): RimeFilteredReadingScan?

    suspend fun readingRail(
        spellings: Boolean,
        readFrom: Int,
        readCount: Int,
        pageFrom: Int,
        pageCount: Int,
    ): RimeReadingRail

    suspend fun ambiguitySpellings(maxItems: Int = RimeAmbiguitySpellings.DEFAULT_LIMIT): RimeAmbiguitySpellings?

    suspend fun applyAmbiguitySpelling(
        expectedInput: String,
        segmentStart: Int,
        segmentEnd: Int,
        spelling: String,
    ): RimeAmbiguityApplyResult

    suspend fun restoreAmbiguitySpelling(
        expectedInput: String,
        segmentStart: Int,
        segmentEnd: Int,
        expectedSpelling: String,
        reducedCode: String,
    ): RimeAmbiguityApplyResult

    suspend fun displayContextJson(): String?

    suspend fun highlightedSyllables(): RimeHighlightedSyllables?

    suspend fun candidateSyllables(index: Int): RimeCandidateSyllables?

    suspend fun setLearningSuppressed(suppressed: Boolean)

    suspend fun loadNeuralModel(path: File): Boolean

    suspend fun loadNeuralModelWithStatus(path: File): Int = if (loadNeuralModel(path)) 0 else 1

    suspend fun unloadNeuralModel()

    suspend fun loadSongyanGrammar(path: File): Boolean

    suspend fun loadSongyanGrammarWithStatus(path: File): Int = if (loadSongyanGrammar(path)) 0 else 1

    suspend fun unloadSongyanGrammar()

    suspend fun setNeuralEnabled(enabled: Boolean)

    fun setNeuralPendingKeys(count: Int)

    suspend fun setNeuralContext(textBeforeCursor: String)

    suspend fun trimNeuralMemory()

    fun nativeImeCurrentGeneration(): Long

    fun bumpNativeImeGenerationHint(): Long

    suspend fun bindNativeImeSession(isT9Layout: Boolean): Boolean

    suspend fun nativeImeRefreshOptions(): Boolean

    suspend fun nativeImeProcessKey(
        asciiByte: Byte,
        dx: Float = 0f,
        dy: Float = 0f,
    ): Boolean

    suspend fun nativeImeBackspace(): Boolean

    suspend fun nativeImeClear()

    suspend fun nativeImeMoveCursor(pos: Int): Boolean

    suspend fun nativeImeLockSyllable(
        spelling: String,
        spanStart: Int,
        spanEnd: Int,
    ): Boolean

    suspend fun nativeImeUnlockLast(): Boolean

    suspend fun nativeImeSelectCandidate(index: Int): Boolean

    suspend fun nativeImeDeleteCandidate(index: Int): Boolean

    suspend fun setNativeImePrivacy(enabled: Boolean)

    suspend fun setNativeImeContextLeft(contextLeft: String)

    suspend fun nativeImeSnapshotFast(
        offset: Int = 0,
        limit: Int = 24,
    ): NativeImeSnapshot?

    suspend fun nativeImeRescoreIfCurrent(
        expectedGeneration: Long,
        offset: Int = 0,
        limit: Int = 24,
    ): NativeImeSnapshot?

    suspend fun nativeImePredictNext(maxResults: Int = 8): List<String>

    suspend fun nativeImeVoiceChoices(
        text: String,
        start: Int,
        end: Int,
    ): List<VoiceReplacement>

    fun close()
}

internal class RimeEnginePortAdapter(
    private val engine: RimeEngine,
) : RimeEnginePort {
    override val status: StateFlow<RimeStatus> get() = engine.status
    override val snapshot: StateFlow<RimeSnapshot> get() = engine.snapshot
    override val learningSuppressionIntact: Boolean get() = engine.learningSuppressionIntact
    override var spellingDemand: (() -> Boolean)?
        get() = engine.spellingDemand
        set(value) {
            engine.spellingDemand = value
        }

    override suspend fun schemas(): List<RimeSchema> = engine.schemas()

    override suspend fun readSnapshot(): RimeSnapshot = engine.readSnapshot()

    override suspend fun selectSchema(schemaId: String): Boolean = engine.selectSchema(schemaId)

    override suspend fun schemaValue(
        schemaId: String,
        key: String,
    ): String? = engine.schemaValue(schemaId, key)

    override suspend fun schemaValues(
        schemaId: String,
        keys: List<String>,
    ): Map<String, String>? = engine.schemaValues(schemaId, keys)

    override suspend fun processKey(key: RimeKey): RimeActionResult = engine.processKey(key)

    override suspend fun sendUnhandledKey(key: RimeKey): RimeActionResult? = engine.sendUnhandledKey(key)

    override suspend fun setRawInput(input: String): RimeSnapshot? = engine.setRawInput(input)

    override suspend fun moveCaret(offset: Int): RimeActionResult = engine.moveCaret(offset)

    override suspend fun commitComposition(): RimeActionResult = engine.commitComposition()

    override suspend fun cancelComposition(): RimeSnapshot = engine.cancelComposition()

    override suspend fun selectCandidate(index: Int): RimeSnapshot? = engine.selectCandidate(index)

    override suspend fun selectCandidateAbsolute(index: Int): RimeSnapshot? = engine.selectCandidateAbsolute(index)

    override suspend fun deleteCandidate(index: Int): RimeSnapshot? = engine.deleteCandidate(index)

    override suspend fun pageForward(): RimeSnapshot? = engine.pageForward()

    override suspend fun pageBackward(): RimeSnapshot? = engine.pageBackward()

    override suspend fun setOption(
        name: String,
        value: Boolean,
    ): Boolean = engine.setOption(name, value)

    override suspend fun option(name: String): Boolean = engine.option(name)

    override suspend fun setProperty(
        name: String,
        value: String,
    ): Boolean = engine.setProperty(name, value)

    override suspend fun wordCompletions(
        prefix: String,
        schemaId: String,
        limit: Int,
    ): List<String>? = engine.wordCompletions(prefix, schemaId, limit)

    override suspend fun wordCompletionSchemas(sourceSchemaId: String): List<String> =
        engine.wordCompletionSchemas(sourceSchemaId)

    override fun releaseWordCompletionsAsync() = engine.releaseWordCompletionsAsync()

    override suspend fun readCandidates(
        fromIndex: Int,
        count: Int,
        includeReadings: Boolean,
    ): List<RimeReadCandidate>? = engine.readCandidates(fromIndex, count, includeReadings)

    override suspend fun scanFilteredReadings(
        fromIndex: Int,
        maxScan: Int,
        targetMatches: Int,
        prefix: List<String>,
        prefixEndsTyped: Boolean,
    ): RimeFilteredReadingScan? =
        engine.scanFilteredReadings(fromIndex, maxScan, targetMatches, prefix, prefixEndsTyped)

    override suspend fun readingRail(
        spellings: Boolean,
        readFrom: Int,
        readCount: Int,
        pageFrom: Int,
        pageCount: Int,
    ): RimeReadingRail = engine.readingRail(spellings, readFrom, readCount, pageFrom, pageCount)

    override suspend fun ambiguitySpellings(maxItems: Int): RimeAmbiguitySpellings? =
        engine.ambiguitySpellings(maxItems)

    override suspend fun applyAmbiguitySpelling(
        expectedInput: String,
        segmentStart: Int,
        segmentEnd: Int,
        spelling: String,
    ): RimeAmbiguityApplyResult = engine.applyAmbiguitySpelling(expectedInput, segmentStart, segmentEnd, spelling)

    override suspend fun restoreAmbiguitySpelling(
        expectedInput: String,
        segmentStart: Int,
        segmentEnd: Int,
        expectedSpelling: String,
        reducedCode: String,
    ): RimeAmbiguityApplyResult =
        engine.restoreAmbiguitySpelling(expectedInput, segmentStart, segmentEnd, expectedSpelling, reducedCode)

    override suspend fun displayContextJson(): String? = engine.displayContextJson()

    override suspend fun highlightedSyllables(): RimeHighlightedSyllables? = engine.highlightedSyllables()

    override suspend fun candidateSyllables(index: Int): RimeCandidateSyllables? = engine.candidateSyllables(index)

    override suspend fun setLearningSuppressed(suppressed: Boolean) = engine.setLearningSuppressed(suppressed)

    override suspend fun loadNeuralModel(path: File): Boolean = engine.loadNeuralModel(path)

    override suspend fun loadNeuralModelWithStatus(path: File): Int = engine.loadNeuralModelWithStatus(path)

    override suspend fun unloadNeuralModel() = engine.unloadNeuralModel()

    override suspend fun loadSongyanGrammar(path: File): Boolean = engine.loadSongyanGrammar(path)

    override suspend fun loadSongyanGrammarWithStatus(path: File): Int = engine.loadSongyanGrammarWithStatus(path)

    override suspend fun unloadSongyanGrammar() = engine.unloadSongyanGrammar()

    override suspend fun setNeuralEnabled(enabled: Boolean) = engine.setNeuralEnabled(enabled)

    override fun setNeuralPendingKeys(count: Int) = engine.setNeuralPendingKeys(count)

    override suspend fun setNeuralContext(textBeforeCursor: String) = engine.setNeuralContext(textBeforeCursor)

    override suspend fun trimNeuralMemory() = engine.trimNeuralMemory()

    override fun nativeImeCurrentGeneration(): Long = engine.nativeImeCurrentGeneration()

    override fun bumpNativeImeGenerationHint(): Long = engine.bumpNativeImeGenerationHint()

    override suspend fun bindNativeImeSession(isT9Layout: Boolean): Boolean = engine.bindNativeImeSession(isT9Layout)

    override suspend fun nativeImeRefreshOptions(): Boolean = engine.nativeImeRefreshOptions()

    override suspend fun nativeImeProcessKey(
        asciiByte: Byte,
        dx: Float,
        dy: Float,
    ): Boolean = engine.nativeImeProcessKey(asciiByte, dx, dy)

    override suspend fun nativeImeBackspace(): Boolean = engine.nativeImeBackspace()

    override suspend fun nativeImeClear() = engine.nativeImeClear()

    override suspend fun nativeImeMoveCursor(pos: Int): Boolean = engine.nativeImeMoveCursor(pos)

    override suspend fun nativeImeLockSyllable(
        spelling: String,
        spanStart: Int,
        spanEnd: Int,
    ): Boolean = engine.nativeImeLockSyllable(spelling, spanStart, spanEnd)

    override suspend fun nativeImeUnlockLast(): Boolean = engine.nativeImeUnlockLast()

    override suspend fun nativeImeSelectCandidate(index: Int): Boolean = engine.nativeImeSelectCandidate(index)

    override suspend fun nativeImeDeleteCandidate(index: Int): Boolean = engine.nativeImeDeleteCandidate(index)

    override suspend fun setNativeImePrivacy(enabled: Boolean) = engine.setNativeImePrivacy(enabled)

    override suspend fun setNativeImeContextLeft(contextLeft: String) = engine.setNativeImeContextLeft(contextLeft)

    override suspend fun nativeImeSnapshotFast(
        offset: Int,
        limit: Int,
    ): NativeImeSnapshot? = engine.nativeImeSnapshotFast(offset, limit)

    override suspend fun nativeImeRescoreIfCurrent(
        expectedGeneration: Long,
        offset: Int,
        limit: Int,
    ): NativeImeSnapshot? = engine.nativeImeRescoreIfCurrent(expectedGeneration, offset, limit)

    override suspend fun nativeImePredictNext(maxResults: Int): List<String> = engine.nativeImePredictNext(maxResults)

    override suspend fun nativeImeVoiceChoices(
        text: String,
        start: Int,
        end: Int,
    ): List<VoiceReplacement> = engine.nativeImeVoiceChoices(text, start, end)

    override fun close() = engine.close()
}
