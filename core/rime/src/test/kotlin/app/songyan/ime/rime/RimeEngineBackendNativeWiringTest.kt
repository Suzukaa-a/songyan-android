package app.songyan.ime.rime

import app.songyan.ime.keyboard.engine.AmbiguityApplyOutcome
import app.songyan.ime.keyboard.engine.EngineBackend
import app.songyan.ime.keyboard.engine.EngineBackendError
import app.songyan.ime.keyboard.engine.KeyboardResourceSet
import app.songyan.ime.keyboard.engine.ReadingRailRequest
import app.songyan.ime.keyboard.engine.VoiceReplacement
import app.songyan.ime.keyboard.layout.KeyboardLayoutKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class RimeEngineBackendNativeWiringTest {
    private class FakeRimeEnginePort(
        initialSchema: String = "songyan_pinyin",
        private val dictionaryBySchema: Map<String, String> = mapOf("songyan_pinyin" to "songyan_pinyin"),
    ) : RimeEnginePort {
        override val status: StateFlow<RimeStatus> = MutableStateFlow(RimeStatus.Ready("1.16.1"))
        val rimeSnapshotFlow =
            MutableStateFlow(
                RimeSnapshot(
                    schemaId = initialSchema,
                    schemaName = initialSchema,
                ),
            )
        override val snapshot: StateFlow<RimeSnapshot> get() = rimeSnapshotFlow
        override val learningSuppressionIntact: Boolean = true
        override var spellingDemand: (() -> Boolean)? = null

        var activeSchema: String = initialSchema
        val options =
            linkedMapOf(
                "ascii_mode" to false,
                "full_shape" to false,
                "ascii_punct" to false,
                "simplification" to false,
            )
        var rimeSubMenuOpen: Boolean = false
        var rimeSubMenuPage: Int = 0
        val rimeSubMenuCandidates: List<RimeCandidate> =
            listOf(
                RimeCandidate(text = "\uFF0F", comment = null),
                RimeCandidate(text = "/", comment = null),
                RimeCandidate(text = "\u00F7", comment = null),
            )

        // Call counters for librime methods that must NOT be called while native IME handles composition.
        var librimeReadSnapshotCalls = 0
        var librimePageForwardCalls = 0
        var librimePageBackwardCalls = 0
        var librimeMoveCaretCalls = 0
        var librimeDeleteCandidateCalls = 0
        var librimeSetPropertyCalls = 0
        var librimeReadCandidatesCalls = 0
        var librimeScanFilteredReadingsCalls = 0
        var librimeScanFilteredReadingsResult: RimeFilteredReadingScan? =
            RimeFilteredReadingScan(candidates = emptyList(), hasMore = false)
        var librimeReadingRailCalls = 0
        var librimeAmbiguitySpellingsCalls = 0
        var librimeSelectCandidateCalls = 0
        var librimeCancelCompositionCalls = 0

        // Native IME state & call counters.
        var nativeBindCalls = 0
        var nativeRefreshOptionsCalls = 0
        var nativeRefreshOptionsResult = true
        var nativeClearCalls = 0
        var nativeMoveCursorPositions = mutableListOf<Int>()
        var nativeDeletedIndices = mutableListOf<Int>()
        var nativeBoundIsT9: Boolean? = null
        var nativeGeneration: Long = 1L
        var nativeRawInput: String = ""
        var nativeCursorPos: Int = 0
        var nativeCommittedPrefix: String = ""
        var nativeLocked: MutableList<NativeImeRailItem> = mutableListOf()
        var nativeAllCandidates: MutableList<NativeImeCandidate> = mutableListOf()
        var nativeLastCommitText: String = ""
        var nativeSelectedAbsoluteIndices = mutableListOf<Int>()
        var nativeContextHistory = mutableListOf<String>()
        var nativePrivacyEnabled: Boolean = false
        var nativePartialCommitCount: Int = 0
        val nativeRescoreCalls = AtomicInteger(0)
        var allowNeuralLoad: Boolean = false
        var nativeRescoreReorder: Boolean = false
        var nativeRescoreLatch: CountDownLatch? = null
        var customPreedit: String? = null

        private fun rebuildDefaultCandidates() {
            if (nativeRawInput.isEmpty()) {
                nativeAllCandidates = mutableListOf()
                return
            }
            val tag = if (options["simplification"] == true) "T" else "C"
            nativeAllCandidates =
                (0 until 35)
                    .map { idx ->
                        NativeImeCandidate(
                            text = "${tag}${idx}_$nativeRawInput",
                            canonicalSyllables = "ni hao",
                            spanStart = 0,
                            spanEnd = nativeRawInput.length,
                            score = -idx.toFloat(),
                        )
                    }.toMutableList()
        }

        private fun currentRimeSnapshot(commitText: String = ""): RimeSnapshot =
            RimeSnapshot(
                schemaId = activeSchema,
                schemaName = activeSchema,
                isAsciiMode = options["ascii_mode"] == true,
                isFullShape = options["full_shape"] == true,
                isAsciiPunct = options["ascii_punct"] == true,
                isComposing = rimeSubMenuOpen,
                input = if (rimeSubMenuOpen) "/" else "",
                preedit = if (rimeSubMenuOpen) "/" else "",
                commitText = commitText,
                candidates = if (rimeSubMenuOpen) rimeSubMenuCandidates else emptyList(),
                highlightedIndex = if (rimeSubMenuOpen) 0 else -1,
                pageIndex = rimeSubMenuPage,
                pageSize = 3,
                isLastPage = !rimeSubMenuOpen || rimeSubMenuPage >= 1,
            )

        override suspend fun schemas(): List<RimeSchema> =
            dictionaryBySchema.keys.map { RimeSchema(id = it, name = it) }

        override suspend fun readSnapshot(): RimeSnapshot {
            librimeReadSnapshotCalls++
            val snap = currentRimeSnapshot()
            rimeSnapshotFlow.value = snap
            return snap
        }

        override suspend fun selectSchema(schemaId: String): Boolean {
            if (schemaId !in dictionaryBySchema) return false
            activeSchema = schemaId
            rimeSubMenuOpen = false
            rimeSnapshotFlow.value = currentRimeSnapshot()
            return true
        }

        override suspend fun schemaValue(
            schemaId: String,
            key: String,
        ): String? = null

        override suspend fun schemaValues(
            schemaId: String,
            keys: List<String>,
        ): Map<String, String>? {
            val out = linkedMapOf<String, String>()
            if ("translator/dictionary" in keys) {
                dictionaryBySchema[schemaId]?.let { out["translator/dictionary"] = it }
            }
            return out
        }

        override suspend fun processKey(key: RimeKey): RimeActionResult {
            if (key.modifiers and RimeModifier.RELEASE != 0 && key.keycode in SHIFT_KEYS) options["ascii_mode"] = true
            if (key.keycode == '4'.code && key.modifiers and RimeModifier.CONTROL != 0) {
                options["simplification"] = options["simplification"] != true
                return RimeActionResult(consumed = true, snapshot = currentRimeSnapshot())
            }
            if (key.keycode == '/'.code && !rimeSubMenuOpen) {
                rimeSubMenuOpen = true
                rimeSubMenuPage = 0
                val snap = currentRimeSnapshot()
                rimeSnapshotFlow.value = snap
                return RimeActionResult(consumed = true, snapshot = snap)
            }
            if (key.keycode == ','.code && !rimeSubMenuOpen) {
                val snap = currentRimeSnapshot(commitText = "\uFF0C")
                rimeSnapshotFlow.value = snap.copy(commitText = "")
                return RimeActionResult(consumed = true, snapshot = snap)
            }
            if (rimeSubMenuOpen && key.keycode == RimeKeyCode.ESCAPE) {
                rimeSubMenuOpen = false
                val snap = currentRimeSnapshot()
                rimeSnapshotFlow.value = snap
                return RimeActionResult(consumed = true, snapshot = snap)
            }
            val snap = currentRimeSnapshot()
            rimeSnapshotFlow.value = snap
            return RimeActionResult(consumed = false, snapshot = snap)
        }

        override suspend fun sendUnhandledKey(key: RimeKey): RimeActionResult? =
            RimeActionResult(consumed = false, snapshot = currentRimeSnapshot())

        override suspend fun setRawInput(input: String): RimeSnapshot? = currentRimeSnapshot()

        override suspend fun moveCaret(offset: Int): RimeActionResult {
            librimeMoveCaretCalls++
            return RimeActionResult(consumed = true, snapshot = currentRimeSnapshot())
        }

        override suspend fun commitComposition(): RimeActionResult =
            RimeActionResult(consumed = true, snapshot = currentRimeSnapshot())

        override suspend fun cancelComposition(): RimeSnapshot {
            librimeCancelCompositionCalls++
            rimeSubMenuOpen = false
            val snap = currentRimeSnapshot()
            rimeSnapshotFlow.value = snap
            return snap
        }

        override suspend fun selectCandidate(index: Int): RimeSnapshot? {
            librimeSelectCandidateCalls++
            if (!rimeSubMenuOpen) return null
            val chosen = rimeSubMenuCandidates.getOrNull(index)?.text ?: return null
            rimeSubMenuOpen = false
            val snap = currentRimeSnapshot(commitText = chosen)
            rimeSnapshotFlow.value = snap.copy(commitText = "")
            return snap
        }

        override suspend fun selectCandidateAbsolute(index: Int): RimeSnapshot? = selectCandidate(index)

        override suspend fun deleteCandidate(index: Int): RimeSnapshot? {
            librimeDeleteCandidateCalls++
            return currentRimeSnapshot()
        }

        override suspend fun pageForward(): RimeSnapshot? {
            librimePageForwardCalls++
            if (!rimeSubMenuOpen) return null
            rimeSubMenuPage++
            val snap = currentRimeSnapshot()
            rimeSnapshotFlow.value = snap
            return snap
        }

        override suspend fun pageBackward(): RimeSnapshot? {
            librimePageBackwardCalls++
            if (!rimeSubMenuOpen || rimeSubMenuPage <= 0) return null
            rimeSubMenuPage--
            val snap = currentRimeSnapshot()
            rimeSnapshotFlow.value = snap
            return snap
        }

        override suspend fun setOption(
            name: String,
            value: Boolean,
        ): Boolean {
            options[name] = value
            rimeSnapshotFlow.value = currentRimeSnapshot()
            return true
        }

        override suspend fun option(name: String): Boolean = options[name] == true

        override suspend fun setProperty(
            name: String,
            value: String,
        ): Boolean {
            librimeSetPropertyCalls++
            return true
        }

        override suspend fun wordCompletions(
            prefix: String,
            schemaId: String,
            limit: Int,
        ): List<String>? = emptyList()

        override suspend fun wordCompletionSchemas(sourceSchemaId: String): List<String> = emptyList()

        override fun releaseWordCompletionsAsync() = Unit

        override suspend fun readCandidates(
            fromIndex: Int,
            count: Int,
            includeReadings: Boolean,
        ): List<RimeReadCandidate>? {
            librimeReadCandidatesCalls++
            return emptyList()
        }

        override suspend fun scanFilteredReadings(
            fromIndex: Int,
            maxScan: Int,
            targetMatches: Int,
            prefix: List<String>,
            prefixEndsTyped: Boolean,
        ): RimeFilteredReadingScan? {
            librimeScanFilteredReadingsCalls++
            return librimeScanFilteredReadingsResult
        }

        override suspend fun readingRail(
            spellings: Boolean,
            readFrom: Int,
            readCount: Int,
            pageFrom: Int,
            pageCount: Int,
        ): RimeReadingRail {
            librimeReadingRailCalls++
            return RimeReadingRail(null, null, null)
        }

        override suspend fun ambiguitySpellings(maxItems: Int): RimeAmbiguitySpellings? {
            librimeAmbiguitySpellingsCalls++
            return null
        }

        override suspend fun applyAmbiguitySpelling(
            expectedInput: String,
            segmentStart: Int,
            segmentEnd: Int,
            spelling: String,
        ): RimeAmbiguityApplyResult = RimeAmbiguityApplyResult.UNSUPPORTED

        override suspend fun restoreAmbiguitySpelling(
            expectedInput: String,
            segmentStart: Int,
            segmentEnd: Int,
            expectedSpelling: String,
            reducedCode: String,
        ): RimeAmbiguityApplyResult = RimeAmbiguityApplyResult.UNSUPPORTED

        override suspend fun displayContextJson(): String? = null

        override suspend fun highlightedSyllables(): RimeHighlightedSyllables? = null

        override suspend fun candidateSyllables(index: Int): RimeCandidateSyllables? = null

        override suspend fun setLearningSuppressed(suppressed: Boolean) = Unit

        var neuralLoadAction: (suspend (File) -> Int)? = null
        var grammarLoadAction: (suspend (File) -> Int)? = null

        override suspend fun loadNeuralModel(path: File): Boolean = allowNeuralLoad

        override suspend fun loadNeuralModelWithStatus(path: File): Int =
            neuralLoadAction?.invoke(path) ?: if (loadNeuralModel(path)) 0 else 1

        override suspend fun unloadNeuralModel() = Unit

        override suspend fun loadSongyanGrammar(path: File): Boolean = false

        override suspend fun loadSongyanGrammarWithStatus(path: File): Int =
            grammarLoadAction?.invoke(path) ?: if (loadSongyanGrammar(path)) 0 else 1

        override suspend fun unloadSongyanGrammar() = Unit

        override suspend fun setNeuralEnabled(enabled: Boolean) = Unit

        override fun setNeuralPendingKeys(count: Int) = Unit

        override suspend fun setNeuralContext(textBeforeCursor: String) = Unit

        override suspend fun trimNeuralMemory() = Unit

        override fun nativeImeCurrentGeneration(): Long = nativeGeneration

        override fun bumpNativeImeGenerationHint(): Long = ++nativeGeneration

        override suspend fun bindNativeImeSession(isT9Layout: Boolean): Boolean {
            nativeBindCalls++
            nativeBoundIsT9 = isT9Layout
            nativeRawInput = ""
            nativeCursorPos = 0
            nativeCommittedPrefix = ""
            nativeLocked.clear()
            nativeAllCandidates = mutableListOf()
            nativeLastCommitText = ""
            nativeGeneration++
            return true
        }

        override suspend fun nativeImeRefreshOptions(): Boolean {
            nativeRefreshOptionsCalls++
            if (!nativeRefreshOptionsResult) return false
            nativeGeneration++
            rebuildDefaultCandidates()
            return true
        }

        override suspend fun nativeImeProcessKey(
            asciiByte: Byte,
            dx: Float,
            dy: Float,
        ): Boolean {
            nativeRawInput += asciiByte.toInt().toChar()
            nativeCursorPos = nativeRawInput.length
            nativeLastCommitText = ""
            nativeGeneration++
            rebuildDefaultCandidates()
            return true
        }

        override suspend fun nativeImeBackspace(): Boolean {
            if (nativeRawInput.isEmpty()) return false
            nativeRawInput = nativeRawInput.dropLast(1)
            nativeCursorPos = nativeRawInput.length
            nativeLastCommitText = ""
            nativeGeneration++
            rebuildDefaultCandidates()
            return true
        }

        override suspend fun nativeImeClear() {
            nativeClearCalls++
            nativeRawInput = ""
            nativeCursorPos = 0
            nativeCommittedPrefix = ""
            nativeLocked.clear()
            nativeAllCandidates = mutableListOf()
            nativeLastCommitText = ""
            nativeGeneration++
        }

        override suspend fun nativeImeMoveCursor(pos: Int): Boolean {
            if (pos < 0 || pos > nativeRawInput.length) return false
            nativeCursorPos = pos
            nativeMoveCursorPositions += pos
            nativeGeneration++
            return true
        }

        override suspend fun nativeImeLockSyllable(
            spelling: String,
            spanStart: Int,
            spanEnd: Int,
        ): Boolean {
            nativeLocked.add(NativeImeRailItem(spelling, syllableId = 1, spanStart = spanStart, spanEnd = spanEnd))
            nativeGeneration++
            return true
        }

        override suspend fun nativeImeUnlockLast(): Boolean {
            if (nativeLocked.isEmpty()) return false
            nativeLocked.removeAt(nativeLocked.lastIndex)
            nativeGeneration++
            return true
        }

        override suspend fun nativeImeSelectCandidate(index: Int): Boolean {
            val cand = nativeAllCandidates.getOrNull(index) ?: return false
            nativeSelectedAbsoluteIndices += index
            nativeGeneration++
            if (nativePartialCommitCount > 0) {
                nativePartialCommitCount--
                nativeCommittedPrefix += cand.text
                nativeRawInput = nativeRawInput.drop(1).ifEmpty { "x" }
                nativeCursorPos = nativeRawInput.length
                nativeLastCommitText = ""
                rebuildDefaultCandidates()
                return true
            }
            nativeLastCommitText = nativeCommittedPrefix + cand.text
            nativeCommittedPrefix = ""
            nativeRawInput = ""
            nativeCursorPos = 0
            nativeLocked.clear()
            nativeAllCandidates = mutableListOf()
            return true
        }

        override suspend fun nativeImeDeleteCandidate(index: Int): Boolean {
            if (index !in nativeAllCandidates.indices) return false
            nativeDeletedIndices += index
            nativeAllCandidates.removeAt(index)
            nativeGeneration++
            return true
        }

        override suspend fun setNativeImePrivacy(enabled: Boolean) {
            nativePrivacyEnabled = enabled
        }

        override suspend fun setNativeImeContextLeft(contextLeft: String) {
            nativeContextHistory += contextLeft
        }

        override suspend fun nativeImeSnapshotFast(
            offset: Int,
            limit: Int,
        ): NativeImeSnapshot {
            val slice =
                if (offset < nativeAllCandidates.size) {
                    nativeAllCandidates.subList(offset, minOf(offset + limit, nativeAllCandidates.size))
                } else {
                    emptyList()
                }
            val commit = nativeLastCommitText
            nativeLastCommitText = ""
            return NativeImeSnapshot(
                generation = nativeGeneration,
                lmRescored = false,
                preedit = customPreedit ?: (nativeCommittedPrefix + nativeRawInput),
                committedPrefix = nativeCommittedPrefix,
                rawInput = nativeRawInput,
                commitText = commit,
                cursorPos = nativeCursorPos,
                allowedPacksMask = 0x03,
                hasMore = offset + slice.size < nativeAllCandidates.size,
                totalLoaded = nativeAllCandidates.size,
                candidates = slice,
                railLocked = nativeLocked.toList(),
                railOptions =
                    if (nativeRawInput.isNotEmpty()) {
                        listOf(
                            NativeImeRailItem("ni", 1, 0, minOf(2, nativeRawInput.length)),
                            NativeImeRailItem("mi", 2, 0, minOf(2, nativeRawInput.length)),
                        )
                    } else {
                        emptyList()
                    },
            )
        }

        override suspend fun nativeImeRescoreIfCurrent(
            expectedGeneration: Long,
            offset: Int,
            limit: Int,
        ): NativeImeSnapshot? {
            nativeRescoreCalls.incrementAndGet()
            if (expectedGeneration != nativeGeneration) {
                nativeRescoreLatch?.countDown()
                return null
            }
            val fast = nativeImeSnapshotFast(offset, limit)
            val reordered =
                if (nativeRescoreReorder && fast.candidates.size >= 2) {
                    listOf(fast.candidates[1], fast.candidates[0]) + fast.candidates.drop(2)
                } else {
                    fast.candidates
                }
            val out = fast.copy(lmRescored = true, candidates = reordered)
            nativeRescoreLatch?.countDown()
            return out
        }

        var nextWords: List<String> = emptyList()

        override suspend fun nativeImePredictNext(maxResults: Int): List<String> = nextWords.take(maxResults)

        var voiceReply = "[]"

        override suspend fun nativeImeVoiceChoices(
            text: String,
            start: Int,
            end: Int,
        ): List<VoiceReplacement> = parseVoiceChoices(voiceReply)

        override fun close() = Unit
    }

    private suspend fun createBoundBackend(
        port: FakeRimeEnginePort = FakeRimeEnginePort(),
    ): Pair<RimeEngineBackend, FakeRimeEnginePort> {
        val backend = RimeEngineBackend(port)
        backend.setup("", "")
        backend.useNativeImeMiddleware = true
        assertTrue(backend.refreshNativeImeBinding())
        assertTrue(backend.isNativeImeActive)
        return backend to port
    }

    @Test
    fun dictationChoicesAreReadOnlyAndUnavailableInPrivateOrBusySessions() =
        runTest {
            val (backend, port) = createBoundBackend()
            port.voiceReply =
                """[{"start":3,"end":4,"replacement":"铭","label":"李铭"},{"start":2,"end":4,"replacement":"黎明"}]"""
            val options = listOf(VoiceReplacement(3, 4, "铭", "李铭"), VoiceReplacement(2, 4, "黎明"))
            val before = backend.currentSnapshot()
            assertEquals(options, backend.voiceChoices("🙂李明", 2, 4))
            assertEquals(before, backend.currentSnapshot())
            backend.setLearningSuppressed(true)
            assertTrue(backend.voiceChoices("🙂李明", 2, 4).isEmpty())
            backend.setLearningSuppressed(false)
            assertEquals(options, backend.voiceChoices("🙂李明", 2, 4))
            backend.processKey("n")
            val composing = backend.currentSnapshot()
            assertTrue(backend.voiceChoices("🙂李明", 2, 4).isEmpty())
            assertEquals(composing, backend.currentSnapshot())
            backend.cancelComposition()
            backend.useNativeImeMiddleware = false
            assertEquals(options, backend.voiceChoices("🙂李明", 2, 4))
        }

    @Test
    fun commitArrivesBeforePredictionAndNewInputCancelsPendingWords() =
        runTest {
            val port =
                FakeRimeEnginePort().apply {
                    allowNeuralLoad = true
                    nextWords = listOf("今天", "明天")
                }
            val backend = RimeEngineBackend(port, predictionDispatcher = StandardTestDispatcher(testScheduler))
            backend.setup("", "")
            assertTrue(backend.refreshNativeImeBinding())
            assertTrue(backend.loadNeuralModel(File("fake.sylm")))
            val delivered = mutableListOf<String>()
            backend.onAsyncSnapshotUpdated = { state ->
                assertEquals("", state.committed)
                assertTrue(state.isPrediction)
                delivered.addAll(state.candidates.map { it.text })
            }
            backend.processKey("n")
            val first = backend.selectCandidate(0)
            assertTrue(first.committed.isNotEmpty())
            assertFalse(first.isPrediction)
            assertTrue(delivered.isEmpty())
            testScheduler.advanceUntilIdle()
            assertEquals(port.nextWords, delivered)
            assertEquals("今天", backend.selectCandidate(0).committed)
            backend.bumpNativeImeGenerationHint()
            backend.processKey("w")
            testScheduler.advanceUntilIdle()
            assertEquals("w", backend.currentSnapshot().rawInput)
            assertFalse(backend.currentSnapshot().isPrediction)
            assertEquals(port.nextWords, delivered)
            backend.selectCandidate(0)
            backend.setLearningSuppressed(true)
            testScheduler.advanceUntilIdle()
            assertFalse(backend.currentSnapshot().isPrediction)
            backend.shutdown()
        }

    @Test
    fun defaultNativeMiddlewareFlagIsEnabledByDefault() =
        runTest {
            val port = FakeRimeEnginePort()
            val backend = RimeEngineBackend(port)
            backend.setup("", "")
            assertTrue(backend.useNativeImeMiddleware)
            assertTrue(backend.refreshNativeImeBinding())
            assertTrue(backend.isNativeImeActive)
            assertEquals(1, port.nativeBindCalls)
        }

    @Test
    fun paginationRoutesThroughNativeAndPageRelativeSelectUsesAbsoluteOffset() =
        runTest {
            val (backend, port) = createBoundBackend()
            val afterKeys = backend.processKey("n").let { backend.processKey("i") }
            assertTrue(afterKeys.isComposing)
            assertEquals(0, afterKeys.pageIndex)
            assertEquals(24, afterKeys.candidates.size)
            assertFalse(afterKeys.isLastPage)
            assertEquals("C0_ni", afterKeys.candidates[0].text)

            // Cannot go before page 0.
            try {
                backend.previousPage()
                fail("expected previousPage at page 0 to throw")
            } catch (_: EngineBackendError.OperationFailed) {
                // expected
            }

            // Page forward -> page 1 (candidates 24..34).
            val page1 = backend.nextPage()
            assertEquals(1, page1.pageIndex)
            assertEquals(11, page1.candidates.size)
            assertTrue(page1.isLastPage)
            assertEquals("C24_ni", page1.candidates[0].text)

            // Cannot go past last page.
            try {
                backend.nextPage()
                fail("expected nextPage past last page to throw")
            } catch (_: EngineBackendError.OperationFailed) {
                // expected
            }

            // Page backward -> back to page 0.
            val backTo0 = backend.previousPage()
            assertEquals(0, backTo0.pageIndex)
            assertEquals("C0_ni", backTo0.candidates[0].text)

            // Move to page 1 again and call page-relative selectCandidate(2) -> absolute index 24 + 2 = 26.
            backend.nextPage()
            val committed = backend.selectCandidate(2)
            assertFalse(committed.isComposing)
            assertEquals("C26_ni", committed.committed)
            assertEquals(listOf(26), port.nativeSelectedAbsoluteIndices)

            // Now verify selectCandidateAbsolute(30) ignores pageIndex.
            backend.processKey("h")
            backend.nextPage()
            val absCommitted = backend.selectCandidateAbsolute(30)
            assertEquals("C30_h", absCommitted.committed)
            assertEquals(listOf(26, 30), port.nativeSelectedAbsoluteIndices)

            // Librime pagination/selection was never touched.
            assertEquals(0, port.librimePageForwardCalls)
            assertEquals(0, port.librimePageBackwardCalls)
            assertEquals(0, port.librimeSelectCandidateCalls)
        }

    @Test
    fun aKeyReleaseOrChordKeepsTheNativeComposition() =
        runTest {
            val (backend, _) = createBoundBackend()
            for (char in "ni") {
                assertTrue(backend.processRawKey(char.code, RimeModifier.NONE).consumed)
                val shown = backend.currentSnapshot()
                val release = backend.processRawKey(char.code, RimeModifier.RELEASE)
                assertFalse(release.consumed)
                assertEquals(shown, release.snapshot)
            }
            val shown = backend.currentSnapshot()
            assertEquals("ni", shown.rawInput)
            assertEquals(shown, backend.processRawKey('a'.code, RimeModifier.CONTROL).snapshot)
            assertEquals(shown, backend.processRawKey(RimeKeyCode.DELETE, RimeModifier.NONE).snapshot)
            assertEquals(shown, backend.currentSnapshot())
        }

    @Test
    fun hardwareKeysChooseFromTheNativeMenu() =
        runTest {
            val (backend, port) = createBoundBackend()

            suspend fun press(keycode: Int) =
                backend.processRawKey(keycode, RimeModifier.NONE).also { assertTrue(it.consumed) }.snapshot

            press('n'.code)
            assertEquals("C2_n", press('3'.code).committed)

            press('n'.code)
            assertEquals(1, press(RimeKeyCode.DOWN).highlightedIndex)
            assertEquals("C1_n", press(RimeKeyCode.SPACE).committed)

            press('n'.code)
            assertEquals(1, press(RimeKeyCode.EQUAL).pageIndex)
            assertEquals(1, press(RimeKeyCode.PAGE_DOWN).pageIndex)
            val back = press(RimeKeyCode.UP)
            assertEquals(0 to 23, back.pageIndex to back.highlightedIndex)
            press(RimeKeyCode.DOWN)
            assertEquals("the page's own first word", "C24_n", press(RimeKeyCode.SPACE).committed)

            press('n'.code)
            press('i'.code)
            press(RimeKeyCode.LEFT)
            press(RimeKeyCode.HOME)
            press(RimeKeyCode.END)
            assertEquals(listOf(1, 0, 2), port.nativeMoveCursorPositions)
        }

    @Test
    fun aSchemaSwitchKeyLeavesNothingBehindInTheNativeDecoder() =
        runTest {
            val (backend, port) = createBoundBackend()
            backend.processRawKey('n'.code, RimeModifier.NONE)
            backend.processRawKey('4'.code, RimeModifier.CONTROL or RimeModifier.SHIFT)
            assertEquals(1, port.nativeRefreshOptionsCalls)
            assertEquals("n", backend.currentSnapshot().rawInput)

            val ascii = backend.processRawKey(SHIFT_KEYS.first(), RimeModifier.RELEASE).snapshot
            assertEquals("n", ascii.committed)
            assertTrue(ascii.isAsciiMode)
            assertFalse(ascii.isComposing)
            assertEquals("", port.nativeRawInput)
        }

    @Test
    fun moveCompositionCaretAndDeleteCandidateRouteThroughNativeWithoutLibrime() =
        runTest {
            val (backend, port) = createBoundBackend()
            backend.processKey("n")
            backend.processKey("i")
            backend.processKey("h")
            assertEquals(3, backend.currentSnapshot().preeditCaretByte)

            // Move caret left by 1 -> pos 2, without touching librime.
            val movedLeft = backend.moveCompositionCaret(-1)
            assertNotNull(movedLeft)
            assertEquals(2, movedLeft!!.preeditCaretByte)
            assertEquals(listOf(2), port.nativeMoveCursorPositions)

            // Delete candidate 0 -> C0_nih removed, C1_nih becomes top candidate, composition stays alive.
            val afterDelete = backend.deleteCandidate(0)
            assertNotNull(afterDelete)
            assertTrue(afterDelete!!.isComposing)
            assertEquals("C1_nih", afterDelete.candidates[0].text)
            assertEquals(listOf(0), port.nativeDeletedIndices)

            // Out-of-range delete fails closed without touching librime.
            assertNull(backend.deleteCandidate(999))
            assertEquals(0, port.librimeMoveCaretCalls)
            assertEquals(0, port.librimeDeleteCandidateCalls)
        }

    @Test
    fun setPropertyNeverClobbersActiveNativeComposition() =
        runTest {
            val (backend, port) = createBoundBackend()
            backend.processKey("n")
            backend.processKey("i")
            val before = backend.currentSnapshot()

            val after = backend.setProperty("songyan_lm.tier3_trigger", "1")
            assertNotNull(after)
            assertTrue(after!!.isComposing)
            assertEquals("ni", after.rawInput)
            assertEquals(before.candidates, after.candidates)
            assertEquals(0, port.librimeSetPropertyCalls)
        }

    @Test
    fun setOptionRefreshesNativeLiveWithoutWipingCompositionAndClearsOnAsciiMode() =
        runTest {
            val (backend, port) = createBoundBackend()
            val bindsBefore = port.nativeBindCalls
            backend.processKey("n")
            backend.processKey("i")

            // Toggling full_shape mid-composition updates the flag without wiping candidates.
            val afterFullShape = backend.setOption("full_shape", true)
            assertTrue(afterFullShape.isComposing)
            assertEquals("ni", afterFullShape.rawInput)
            assertTrue(afterFullShape.isFullShape)
            assertEquals(0, port.nativeClearCalls)

            // Toggling simplification mid-composition refreshes live candidates via rb_ime_refresh_options
            // without clearing composition or calling bind_session.
            val afterSimplification = backend.setOption("simplification", true)
            assertTrue(afterSimplification.isComposing)
            assertEquals("ni", afterSimplification.rawInput)
            assertEquals("T0_ni", afterSimplification.candidates[0].text)
            assertTrue(port.nativeRefreshOptionsCalls >= 2)
            assertEquals(bindsBefore, port.nativeBindCalls)
            assertEquals(0, port.nativeClearCalls)

            // Turning ascii_mode ON clears any active native composition cleanly.
            val afterAscii = backend.setOption("ascii_mode", true)
            assertTrue(afterAscii.isAsciiMode)
            assertFalse(afterAscii.isComposing)
            assertEquals(1, port.nativeClearCalls)
        }

    @Test
    fun readCandidatesWithReadingsAndReadReadingRailUseNativeWithoutLibrime() =
        runTest {
            val (backend, port) = createBoundBackend()
            backend.processKey("n")
            backend.processKey("i")

            val readings = backend.readCandidatesWithReadings(0, 3)
            assertNotNull(readings)
            assertEquals(3, readings!!.size)
            assertEquals(listOf(listOf("ni", "hao")), readings[0].readingPaths)
            assertTrue(readings[0].readingsComplete)

            val rail =
                backend.readReadingRail(
                    ReadingRailRequest(spellings = true, readFrom = 0, readCount = 2, pageFrom = 0, pageCount = 2),
                )
            assertNull(rail.spellings?.getOrNull())
            assertEquals(2, rail.readings?.getOrNull()?.size)
            assertEquals(2, rail.page?.getOrNull()?.size)
            assertNull(backend.ambiguitySpellings())

            val scan =
                backend.scanFilteredReadings(
                    fromIndex = 0,
                    maxScan = 192,
                    targetMatches = 2,
                    prefix = listOf("ni"),
                    prefixEndsTyped = false,
                )
            assertNotNull(scan)
            assertEquals(2, scan!!.entries.size)
            assertTrue(scan.hasMore)

            assertEquals(0, port.librimeReadCandidatesCalls)
            assertEquals(0, port.librimeScanFilteredReadingsCalls)
            assertEquals(0, port.librimeReadingRailCalls)
            assertEquals(0, port.librimeAmbiguitySpellingsCalls)
        }

    @Test
    fun scanFilteredReadingsUsesSingleLibrimeCallForNonNativeSchema() =
        runTest {
            val port =
                FakeRimeEnginePort(
                    initialSchema = "custom_third_party",
                    dictionaryBySchema = mapOf("custom_third_party" to "custom_dict"),
                )
            port.librimeScanFilteredReadingsResult =
                RimeFilteredReadingScan(
                    candidates =
                        (0 until 192).map { index ->
                            RimeReadCandidate(
                                absoluteIndex = index,
                                text = if (index >= 180) "罕$index" else "常$index",
                                comment = "",
                                readingPaths =
                                    if (index >= 180) {
                                        listOf(listOf("han"))
                                    } else {
                                        listOf(listOf("chang"))
                                    },
                                readingsComplete = true,
                            )
                        },
                    hasMore = true,
                )
            val backend = RimeEngineBackend(port)
            backend.setup("", "")
            backend.useNativeImeMiddleware = false
            backend.selectSchema("custom_third_party")
            assertFalse(backend.isNativeImeActive)

            val scan =
                backend.scanFilteredReadings(
                    fromIndex = 0,
                    maxScan = 192,
                    targetMatches = 16,
                    prefix = listOf("han"),
                    prefixEndsTyped = false,
                )
            assertNotNull(scan)
            assertEquals(192, scan!!.entries.size)
            assertTrue(scan.hasMore)
            assertEquals(1, port.librimeScanFilteredReadingsCalls)
            assertEquals(0, port.librimeReadCandidatesCalls)
        }

    @Test
    fun rimePunctuatorSubMenuBypassesNativeMiddlewareUntilClosed() =
        runTest {
            val (backend, port) = createBoundBackend()
            backend.processKey("n")
            backend.processKey("i")
            backend.nextPage()
            assertEquals(1, backend.currentSnapshot().pageIndex)

            // Typing `/` mid-composition commits the highlighted word ("C24_ni") and opens librime's `/` menu.
            val menuSnap = backend.processKey("/")
            assertEquals("C24_ni", menuSnap.committed)
            assertTrue(menuSnap.isComposing)
            assertEquals("\uFF0F", menuSnap.candidates[0].text)

            // Paging and candidate selection MUST hit librime while the `/` menu is open.
            val paged = backend.nextPage()
            assertEquals(1, paged.pageIndex)
            assertEquals(1, port.librimePageForwardCalls)

            val picked = backend.selectCandidate(1)
            assertFalse(picked.isComposing)
            assertEquals("/", picked.committed)
            assertEquals(1, port.librimeSelectCandidateCalls)

            // After the menu closes, native middleware seamlessly resumes on page 0.
            val resumed = backend.processKey("h")
            assertTrue(resumed.isComposing)
            assertEquals(0, resumed.pageIndex)
            assertEquals("C0_h", resumed.candidates[0].text)
        }

    @Test
    fun midCompositionPunctuationUpdatesContextLeftAndResetsPage() =
        runTest {
            val (backend, port) = createBoundBackend()
            backend.processKey("n")
            backend.processKey("i")
            backend.nextPage()

            val afterComma = backend.processKey(",")
            assertFalse(afterComma.isComposing)
            assertEquals("C24_ni\uFF0C", afterComma.committed)
            assertTrue(port.nativeContextHistory.last().endsWith("C24_ni\uFF0C"))
        }

    @Test
    fun switchingAwayFromNativeSchemaClearsNativeBufferAndResetsPage() =
        runTest {
            val port =
                FakeRimeEnginePort(
                    initialSchema = "songyan_pinyin",
                    dictionaryBySchema =
                        mapOf(
                            "songyan_pinyin" to "songyan_pinyin",
                            "songyan_basic_fallback" to "songyan_basic",
                        ),
                )
            val (backend, _) = createBoundBackend(port)
            backend.processKey("n")
            backend.nextPage()
            assertEquals(1, backend.currentSnapshot().pageIndex)

            backend.selectSchema("songyan_basic_fallback")
            assertFalse(backend.isNativeImeActive)
            assertTrue(port.nativeClearCalls >= 1)
            assertEquals("", port.nativeRawInput)
        }

    @Test
    fun backspaceCancelLockUnlockAndSetRawInputResetPageCleanly() =
        runTest {
            val (backend, port) = createBoundBackend()
            backend.processKey("n")
            backend.processKey("i")
            backend.nextPage()
            assertEquals(1, backend.currentSnapshot().pageIndex)

            // Backspace drops one char and resets page to 0.
            val afterBs = backend.processKey(EngineBackend.BACKSPACE_KEY)
            assertTrue(afterBs.isComposing)
            assertEquals("n", afterBs.rawInput)
            assertEquals(0, afterBs.pageIndex)

            // Lock + unlock reset page cleanly.
            backend.nextPage()
            assertEquals(
                AmbiguityApplyOutcome.APPLIED,
                backend.applyAmbiguitySpelling("n", 0..0, "ni"),
            )
            assertEquals(0, backend.currentSnapshot().pageIndex)
            assertEquals(listOf("ni"), backend.nativeRailSnapshot?.lockedSpellings)

            assertEquals(
                AmbiguityApplyOutcome.APPLIED,
                backend.restoreAmbiguitySpelling("n", 0..0, "ni", "n"),
            )
            assertTrue(
                backend.nativeRailSnapshot
                    ?.lockedSpellings
                    .orEmpty()
                    .isEmpty(),
            )

            // Backspace to empty leaves clean idle state.
            val emptyAfterBs = backend.processKey(EngineBackend.BACKSPACE_KEY)
            assertFalse(emptyAfterBs.isComposing)
            assertEquals("", emptyAfterBs.rawInput)

            // setRawInput + cancelComposition both leave clean state.
            val fromRaw = backend.setRawInput("hao")
            assertNotNull(fromRaw)
            assertTrue(fromRaw!!.isComposing)
            assertEquals("hao", fromRaw.rawInput)
            val cancelled = backend.cancelComposition()
            assertFalse(cancelled.isComposing)
            assertEquals("", port.nativeRawInput)
            assertEquals(0, port.librimeCancelCompositionCalls)
        }

    @Test
    fun encodingAdapter14KeyFailsClosedToLibrime() =
        runTest {
            val port =
                FakeRimeEnginePort(
                    initialSchema = "songyan_pinyin",
                    dictionaryBySchema =
                        mapOf(
                            "songyan_pinyin" to "songyan_pinyin",
                            "keyboard_abc_14" to "songyan_pinyin",
                        ),
                )
            val backend = RimeEngineBackend(port)
            backend.setup("", "")
            // Inject adapter via reflection or test PHONE9 vs MERGED14 via selectSchema on basic.
            val field = RimeEngineBackend::class.java.getDeclaredField("encodingAdapters")
            field.isAccessible = true
            field.set(
                backend,
                listOf(
                    KeyboardResourceSet.EncodingAdapter(
                        schemaID = "keyboard_abc_14",
                        sourceSchemaID = "songyan_pinyin",
                        layout = KeyboardLayoutKind.MERGED14,
                    ),
                ),
            )
            backend.useNativeImeMiddleware = true
            assertTrue(backend.refreshNativeImeBinding())
            backend.processKey("n")

            backend.selectSchema("keyboard_abc_14")
            assertFalse(backend.isNativeImeActive)
            assertTrue(port.nativeClearCalls >= 1)
        }

    @Test
    fun toEngineSnapshotGuards26KeyPreeditAgainstHallucinatedLetters() =
        runTest {
            val (backend, _) = createBoundBackend()
            // Valid segmented preedit is preserved verbatim.
            val segmented =
                NativeImeSnapshot(
                    generation = 2L,
                    lmRescored = false,
                    preedit = "ni ye yong claude ma",
                    committedPrefix = "",
                    rawInput = "niyeyongclaudema",
                    commitText = "",
                    cursorPos = 16,
                    allowedPacksMask = 0x03,
                    hasMore = false,
                    totalLoaded = 1,
                    candidates = emptyList(),
                    railLocked = emptyList(),
                    railOptions = emptyList(),
                )
            assertEquals("ni ye yong claude ma", backend.toEngineSnapshot(segmented, "songyan_pinyin").preedit)

            // Any hallucinated expansion (e.g. `g` -> `gen` or `bia` -> `bian`) falls back to rawInput.
            val hallucinatedSingle = segmented.copy(preedit = "gen", rawInput = "g", cursorPos = 1)
            assertEquals("g", backend.toEngineSnapshot(hallucinatedSingle, "songyan_pinyin").preedit)

            val hallucinatedPrefix =
                segmented.copy(
                    committedPrefix = "\u4F60",
                    preedit = "\u4F60 bian",
                    rawInput = "bia",
                    cursorPos = 3,
                )
            assertEquals("\u4F60bia", backend.toEngineSnapshot(hallucinatedPrefix, "songyan_pinyin").preedit)
        }

    @Test
    fun toEngineSnapshotGuardsT9PreeditLetterCountAgainstDigitCount() =
        runTest {
            val port =
                FakeRimeEnginePort(
                    initialSchema = "keyboard_abc_9",
                    dictionaryBySchema =
                        mapOf(
                            "songyan_pinyin" to "songyan_pinyin",
                            "keyboard_abc_9" to "songyan_pinyin",
                        ),
                )
            val backend = RimeEngineBackend(port)
            backend.setup("", "")
            val field = RimeEngineBackend::class.java.getDeclaredField("encodingAdapters")
            field.isAccessible = true
            field.set(
                backend,
                listOf(
                    KeyboardResourceSet.EncodingAdapter(
                        schemaID = "keyboard_abc_9",
                        sourceSchemaID = "songyan_pinyin",
                        layout = KeyboardLayoutKind.PHONE9,
                    ),
                ),
            )
            assertTrue(backend.refreshNativeImeBinding())
            assertEquals(true, port.nativeBoundIsT9)

            // Valid T9 preedit matching digit count stays untouched.
            val valid =
                NativeImeSnapshot(
                    generation = 3L,
                    lmRescored = false,
                    preedit = "ni ha",
                    committedPrefix = "",
                    rawInput = "6442",
                    commitText = "",
                    cursorPos = 4,
                    allowedPacksMask = 0x03,
                    hasMore = false,
                    totalLoaded = 1,
                    candidates = emptyList(),
                    railLocked = emptyList(),
                    railOptions = emptyList(),
                )
            assertEquals("ni ha", backend.toEngineSnapshot(valid, "keyboard_abc_9").preedit)

            // Explicit T9 syllable separator (`'`) is preserved in preedit (including trailing `'`).
            val separated = valid.copy(preedit = "yao sha'ni hao", rawInput = "926742'64426", cursorPos = 12)
            assertEquals("yao sha'ni hao", backend.toEngineSnapshot(separated, "keyboard_abc_9").preedit)
            val trailingSep = valid.copy(preedit = "yao'", rawInput = "926'", cursorPos = 4)
            assertEquals("yao'", backend.toEngineSnapshot(trailingSep, "keyboard_abc_9").preedit)

            // Over-expanded T9 preedit (`4` -> `he`, `6442` -> `ni hao`) is clamped to digit count.
            val overSingle = valid.copy(preedit = "he", rawInput = "4", cursorPos = 1)
            assertEquals("h", backend.toEngineSnapshot(overSingle, "keyboard_abc_9").preedit)

            val overMulti = valid.copy(preedit = "ni hao", rawInput = "6442", cursorPos = 4)
            assertEquals("ni ha", backend.toEngineSnapshot(overMulti, "keyboard_abc_9").preedit)

            val overPartial =
                valid.copy(
                    committedPrefix = "\u4F60",
                    preedit = "\u4F60 hao",
                    rawInput = "42",
                    cursorPos = 2,
                )
            assertEquals("\u4F60 ha", backend.toEngineSnapshot(overPartial, "keyboard_abc_9").preedit)
        }

    @Test
    fun page1RescoresSynchronouslyWhenIdleWithoutPostRenderJitter() =
        runBlocking {
            val port =
                FakeRimeEnginePort().apply {
                    allowNeuralLoad = true
                    nativeRescoreReorder = true
                }
            val (backend, _) = createBoundBackend(port)
            assertTrue(backend.loadNeuralModel(File("fake.sylm")))

            val asyncDeliveries = AtomicInteger(0)
            val rescoredCallbacks = AtomicInteger(0)
            backend.onAsyncSnapshotUpdated = { asyncDeliveries.incrementAndGet() }
            backend.onNativeImeRescored = { rescoredCallbacks.incrementAndGet() }

            // With no pending keys queued, Page 1 arrives already neural-rescored in one shot
            // and never fires delayed post-render candidate reorders.
            val snap = backend.processKey("n")
            Thread.sleep(150L)

            assertEquals(1, port.nativeRescoreCalls.get())
            assertEquals("C1_n", snap.candidates[0].text)
            assertEquals("C1_n", backend.currentSnapshot().candidates[0].text)
            assertEquals(0, asyncDeliveries.get())
            assertEquals(0, rescoredCallbacks.get())
            backend.shutdown()
        }

    @Test
    fun pendingKeyBurstSkipsMidBurstNeuralAndRescoresFinalKeySynchronously() =
        runBlocking {
            val port =
                FakeRimeEnginePort().apply {
                    allowNeuralLoad = true
                    nativeRescoreReorder = true
                }
            val (backend, _) = createBoundBackend(port)
            assertTrue(backend.loadNeuralModel(File("fake.sylm")))

            val asyncDeliveries = AtomicInteger(0)
            backend.onAsyncSnapshotUpdated = { asyncDeliveries.incrementAndGet() }

            // Mid-burst queued keys (`pendingKeyCount > 0`) skip neural rescoring completely.
            backend.setPendingKeyCount(2)
            for (ch in "niha") {
                val mid = backend.processKey(ch.toString())
                assertEquals("C0_${mid.rawInput}", mid.candidates[0].text)
            }
            assertEquals(0, port.nativeRescoreCalls.get())
            assertEquals(0, asyncDeliveries.get())

            // Final key (`pendingKeyCount == 0`) runs synchronous Page-1 rescore in one frame.
            backend.setPendingKeyCount(0)
            val finalSnap = backend.processKey("o")
            Thread.sleep(150L)
            assertEquals(1, port.nativeRescoreCalls.get())
            assertEquals("C1_nihao", finalSnap.candidates[0].text)
            assertEquals(0, asyncDeliveries.get())
            backend.shutdown()
        }

    @Test
    fun returnKeyCommitsRawInputAndClearsCompositionOnQwerty() =
        runBlocking {
            val port = FakeRimeEnginePort()
            val (backend, _) = createBoundBackend(port)

            for (ch in "nihao") {
                backend.processKey(ch.toString())
            }
            assertTrue(backend.currentSnapshot().isComposing)
            assertEquals("nihao", backend.currentSnapshot().rawInput)

            val enterSnap = backend.processKey(EngineBackend.RETURN_KEY)
            assertEquals("nihao", enterSnap.committed)
            assertFalse(enterSnap.isComposing)
            assertFalse(backend.currentSnapshot().isComposing)
            backend.shutdown()
        }

    @Test
    fun returnKeyCommitsSpelledLettersOnT9() =
        runBlocking {
            val port =
                FakeRimeEnginePort(
                    initialSchema = "keyboard_abc_9",
                    dictionaryBySchema = mapOf("songyan_pinyin" to "songyan_pinyin"),
                )
            val backend = RimeEngineBackend(port)
            backend.setup("", "")
            val field = RimeEngineBackend::class.java.getDeclaredField("encodingAdapters")
            field.isAccessible = true
            field.set(
                backend,
                listOf(
                    KeyboardResourceSet.EncodingAdapter(
                        schemaID = "keyboard_abc_9",
                        sourceSchemaID = "songyan_pinyin",
                        layout = KeyboardLayoutKind.PHONE9,
                    ),
                ),
            )
            backend.useNativeImeMiddleware = true
            assertTrue(backend.refreshNativeImeBinding())

            port.customPreedit = "wo"
            backend.processKey("9")
            backend.processKey("6")
            assertTrue(backend.currentSnapshot().isComposing)

            val enterWo = backend.processKey(EngineBackend.RETURN_KEY)
            assertEquals("wo", enterWo.committed)
            assertFalse(enterWo.isComposing)

            port.customPreedit = "zao shang hao"
            for (ch in "92674264426") {
                backend.processKey(ch.toString())
            }
            val enterPhrase = backend.processKey(EngineBackend.RETURN_KEY)
            assertEquals("zaoshanghao", enterPhrase.committed)
            assertFalse(enterPhrase.isComposing)
            backend.shutdown()
        }

    @Test
    fun toEngineSnapshotSeparatesDoublePinyinSyllablesWithApostrophe() =
        runTest {
            val port =
                FakeRimeEnginePort(
                    initialSchema = "songyan_double_pinyin",
                    dictionaryBySchema = mapOf("songyan_double_pinyin" to "songyan_pinyin"),
                )
            val backend = RimeEngineBackend(port)
            backend.setup("", "")
            assertTrue(backend.refreshNativeImeBinding())

            val base =
                NativeImeSnapshot(
                    generation = 4L,
                    lmRescored = false,
                    preedit = "ni hao",
                    committedPrefix = "",
                    rawInput = "nihc",
                    commitText = "",
                    cursorPos = 4,
                    allowedPacksMask = 0x03,
                    hasMore = false,
                    totalLoaded = 1,
                    candidates = emptyList(),
                    railLocked = emptyList(),
                    railOptions = emptyList(),
                )
            val twoSyl = backend.toEngineSnapshot(base, "songyan_double_pinyin")
            assertEquals("ni'hc", twoSyl.preedit)
            assertEquals(5, twoSyl.preeditCaretByte)

            // Trailing odd key gets separated without hallucinating a second letter.
            val oddTail = base.copy(preedit = "ni hao g", rawInput = "nihcg", cursorPos = 5)
            assertEquals("ni'hc'g", backend.toEngineSnapshot(oddTail, "songyan_double_pinyin").preedit)

            // User-typed apostrophe is preserved without duplicating.
            val explicitSep = base.copy(preedit = "ni hao", rawInput = "ni'hc", cursorPos = 5)
            assertEquals("ni'hc", backend.toEngineSnapshot(explicitSep, "songyan_double_pinyin").preedit)

            // CSW English tokens stay intact rather than being split every 2 characters.
            val csw = base.copy(preedit = "ni hao youtube", rawInput = "nihcyoutube", cursorPos = 11)
            assertEquals("ni'hc'youtube", backend.toEngineSnapshot(csw, "songyan_double_pinyin").preedit)

            // Mid-preedit caret maps accurately across inserted apostrophes.
            val midCaret = base.copy(cursorPos = 2)
            assertEquals(2, backend.toEngineSnapshot(midCaret, "songyan_double_pinyin").preeditCaretByte)
        }

    @Test
    fun interruptedModelLoadReturnsNullAndPropagatesCancellation() =
        runTest {
            val port = FakeRimeEnginePort()
            val backend = RimeEngineBackend(port)

            // Engine throwing a non-cancellation exception (e.g., closed/replaced) yields null, not status 1.
            port.neuralLoadAction = { throw IllegalStateException("engine closed") }
            port.grammarLoadAction = { throw IllegalStateException("engine closed") }
            assertNull(backend.loadNeuralModelWithStatus(File("healthy.sylm")))
            assertNull(backend.loadSongyanGrammarWithStatus(File("healthy.sygr")))

            // CancellationException must propagate instead of being turned into a load failure.
            port.neuralLoadAction = { throw CancellationException("cancelled") }
            port.grammarLoadAction = { throw CancellationException("cancelled") }
            val neuralCancelled =
                try {
                    backend.loadNeuralModelWithStatus(File("healthy.sylm"))
                    false
                } catch (_: CancellationException) {
                    true
                }
            val grammarCancelled =
                try {
                    backend.loadSongyanGrammarWithStatus(File("healthy.sygr"))
                    false
                } catch (_: CancellationException) {
                    true
                }
            assertTrue(neuralCancelled)
            assertTrue(grammarCancelled)

            // When the engine returns a status code, it is forwarded unchanged.
            port.neuralLoadAction = { 2 }
            port.grammarLoadAction = { 3 }
            assertEquals(2, backend.loadNeuralModelWithStatus(File("damaged.sylm")))
            assertEquals(3, backend.loadSongyanGrammarWithStatus(File("oom.sygr")))
        }
}

private val SHIFT_KEYS = 0xFFE1..RimeKeyCode.SHIFT_R
