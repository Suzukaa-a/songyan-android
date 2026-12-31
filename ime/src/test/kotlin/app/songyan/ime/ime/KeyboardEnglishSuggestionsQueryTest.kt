package app.songyan.ime.ime

import app.songyan.ime.keyboard.engine.EngineBackend
import app.songyan.ime.keyboard.engine.EngineBackendKind
import app.songyan.ime.keyboard.engine.EngineSnapshot
import app.songyan.ime.keyboard.engine.KeyboardSchemaDescriptor
import app.songyan.ime.keyboard.session.InputMode
import app.songyan.ime.keyboard.support.EnglishSuggestionShaping
import app.songyan.ime.keyboard.support.EnglishTypoProbeBatch
import app.songyan.ime.keyboard.support.EnglishTypoSuggestions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class KeyboardEnglishSuggestionsQueryTest {
    /**
     * Single-threaded fake [EngineBackend] that mirrors [app.songyan.ime.rime.RimeEngine.wordCompletionProbes]
     * running inside a `NonCancellable` single-thread engine block with per-probe `isCurrent()` checks.
     */
    private class HopFakeEngineBackend(
        private val engineDispatcher: kotlinx.coroutines.ExecutorCoroutineDispatcher,
    ) : EngineBackend {
        override val kind: EngineBackendKind = EngineBackendKind.DEMO_SIMULATOR
        override val inputUnavailableReason: String? = null
        override val availableSchemas: List<KeyboardSchemaDescriptor> = emptyList()
        override val statusSummary: String = "test"
        override var spellingDemand: (() -> Boolean)? = null

        val exactResponses = HashMap<String, List<String>>()
        val bucketResponses = HashMap<String, List<String>>()
        val recordedPrefixes = CopyOnWriteArrayList<String>()
        val engineDispatchCount = AtomicInteger(0)

        @Volatile
        var pauseOnProbeIndex: Int? = null

        @Volatile
        var probePausedLatch: CountDownLatch? = null

        @Volatile
        var probeReleaseLatch: CountDownLatch? = null

        override suspend fun setup(
            sharedDirectory: String,
            userDirectory: String,
        ) = Unit

        override suspend fun selectSchema(schemaID: String) = Unit

        override suspend fun processKey(keyValue: String): EngineSnapshot = EngineSnapshot()

        override suspend fun selectCandidate(index: Int): EngineSnapshot = EngineSnapshot()

        override suspend fun nextPage(): EngineSnapshot = EngineSnapshot()

        override suspend fun previousPage(): EngineSnapshot = EngineSnapshot()

        override fun currentSnapshot(): EngineSnapshot = EngineSnapshot()

        override suspend fun shutdown() = Unit

        private fun lookupOnEngine(
            prefix: String,
            limit: Int,
        ): List<String> {
            recordedPrefixes.add(prefix)
            val index = recordedPrefixes.size
            if (pauseOnProbeIndex == index) {
                probePausedLatch?.countDown()
                val gate = probeReleaseLatch
                if (gate != null) {
                    assertTrue("Timed out waiting for probe release gate", gate.await(5, TimeUnit.SECONDS))
                }
            }
            return exactResponses[prefix]
                ?: if (limit == EnglishTypoSuggestions.PREFIX_BUCKET_LIMIT) {
                    bucketResponses[prefix].orEmpty()
                } else {
                    emptyList()
                }
        }

        override suspend fun wordCompletions(
            prefix: String,
            schemaID: String,
            limit: Int,
        ): List<String> =
            withContext(NonCancellable + engineDispatcher) {
                engineDispatchCount.incrementAndGet()
                lookupOnEngine(prefix, limit)
            }

        override suspend fun wordCompletionProbes(
            probes: List<String>,
            schemaID: String,
            perProbeLimit: Int,
            maxMatches: Int,
            isCurrent: () -> Boolean,
        ): List<String> =
            withContext(NonCancellable + engineDispatcher) {
                engineDispatchCount.incrementAndGet()
                if (!isCurrent()) return@withContext emptyList()
                val matches = ArrayList<String>(maxMatches)
                val seen = HashSet<String>()
                for (probe in probes) {
                    if (matches.size >= maxMatches) break
                    if (!isCurrent()) break
                    val raw = lookupOnEngine(probe, perProbeLimit)
                    val match =
                        EnglishSuggestionShaping
                            .englishWords(raw)
                            .firstOrNull { it.lowercase() == probe }
                    if (match != null && seen.add(match.lowercase())) {
                        matches.add(match)
                    }
                }
                matches
            }
    }

    /** Minimal controller-state harness mirroring [KeyboardController.scheduleEnglishSuggestions] & resets. */
    private class ControllerHarness(
        private val backend: EngineBackend,
    ) {
        val englishQueryGeneration = AtomicLong(0L)
        var englishDocumentGeneration = 0
        var mode = InputMode.ENGLISH
        var word = ""
        var queryJob: Job? = null
        val publishedUpdates = CopyOnWriteArrayList<List<String>>()

        @Volatile
        var englishSuggestions: List<String> = emptyList()

        fun launchQuery(
            scope: kotlinx.coroutines.CoroutineScope,
            hopSize: Int = EnglishTypoProbeBatch.DEFAULT_HOP_SIZE,
        ): Job {
            queryJob?.cancel()
            val queryId = englishQueryGeneration.incrementAndGet()
            val capturedWord = word
            val capturedDocGen = englishDocumentGeneration
            val isEngineCurrent: () -> Boolean = { englishQueryGeneration.get() == queryId }
            val isMainCurrent: () -> Boolean = {
                mode == InputMode.ENGLISH &&
                    englishDocumentGeneration == capturedDocGen &&
                    word == capturedWord &&
                    englishQueryGeneration.get() == queryId
            }
            val job =
                scope.launch(Dispatchers.Default) {
                    val shaped =
                        try {
                            resolveEnglishSuggestions(
                                word = capturedWord,
                                learnedMatches = emptyList(),
                                schema = "english",
                                backend = backend,
                                hopSize = hopSize,
                                isMainCurrent = isMainCurrent,
                                isEngineCurrent = isEngineCurrent,
                            )
                        } catch (_: CancellationException) {
                            null
                        } ?: return@launch
                    if (shaped != englishSuggestions) {
                        englishSuggestions = shaped
                        publishedUpdates.add(shaped)
                    }
                }
            queryJob = job
            return job
        }

        fun resetEnglishWord() {
            englishDocumentGeneration++
            word = ""
            queryJob?.cancel()
            queryJob = null
            englishQueryGeneration.incrementAndGet()
            englishSuggestions = emptyList()
        }

        fun switchToChineseMode() {
            mode = InputMode.CHINESE
            resetEnglishWord()
        }
    }

    @Test
    fun supersedingKeystrokeAbortsRemainingHopsBeforeNextProbeAndPublishesOnlyReplacement() =
        runBlocking {
            val executor = Executors.newSingleThreadExecutor()
            val dispatcher = executor.asCoroutineDispatcher()
            try {
                val backend = HopFakeEngineBackend(dispatcher)
                backend.exactResponses["zxqvwkmna"] = listOf("zxqvwkmna")
                val paused = CountDownLatch(1)
                val release = CountDownLatch(1)
                // Probe #1 is initial completion for "zxqvwkmn"; probe #2 is first exact-edit probe in hop 1.
                backend.pauseOnProbeIndex = 2
                backend.probePausedLatch = paused
                backend.probeReleaseLatch = release

                val harness = ControllerHarness(backend)
                harness.word = "zxqvwkmn"
                val firstJob = harness.launchQuery(this)

                assertTrue("First typo probe never started", paused.await(5, TimeUnit.SECONDS))

                // Superseding keystroke arrives while probe #2 (first probe of hop 1) is in flight.
                harness.word = "zxqvwkmna"
                val secondJob = harness.launchQuery(this)
                release.countDown()

                firstJob.join()
                secondJob.join()

                assertEquals(listOf("zxqvwkmna"), harness.englishSuggestions)
                assertEquals(listOf(listOf("zxqvwkmna")), harness.publishedUpdates.toList())
                assertEquals(
                    "Superseding keystroke must abort remaining probes before probe #3 of the old word runs",
                    3,
                    backend.recordedPrefixes.size,
                )
                assertEquals("zxqvwkmna", backend.recordedPrefixes.last())
            } finally {
                dispatcher.close()
                executor.shutdownNow()
            }
        }

    @Test
    fun resetEnglishWordAbortsRemainingHopsBeforeNextProbeAndPublishesNothing() =
        runBlocking {
            val executor = Executors.newSingleThreadExecutor()
            val dispatcher = executor.asCoroutineDispatcher()
            try {
                val backend = HopFakeEngineBackend(dispatcher)
                val paused = CountDownLatch(1)
                val release = CountDownLatch(1)
                backend.pauseOnProbeIndex = 2
                backend.probePausedLatch = paused
                backend.probeReleaseLatch = release

                val harness = ControllerHarness(backend)
                harness.word = "zxqvwkmn"
                val job = harness.launchQuery(this)

                assertTrue("First typo probe never started", paused.await(5, TimeUnit.SECONDS))
                harness.resetEnglishWord()
                release.countDown()
                job.join()

                assertEquals(
                    "resetEnglishWord must abort remaining probes before probe #3 runs: ${backend.recordedPrefixes}",
                    2,
                    backend.recordedPrefixes.size,
                )
                assertTrue(harness.englishSuggestions.isEmpty())
                assertTrue(harness.publishedUpdates.isEmpty())
            } finally {
                dispatcher.close()
                executor.shutdownNow()
            }
        }

    @Test
    fun modeSwitchAbortsRemainingHopsBeforeNextProbeAndPublishesNothing() =
        runBlocking {
            val executor = Executors.newSingleThreadExecutor()
            val dispatcher = executor.asCoroutineDispatcher()
            try {
                val backend = HopFakeEngineBackend(dispatcher)
                val paused = CountDownLatch(1)
                val release = CountDownLatch(1)
                backend.pauseOnProbeIndex = 2
                backend.probePausedLatch = paused
                backend.probeReleaseLatch = release

                val harness = ControllerHarness(backend)
                harness.word = "zxqvwkmn"
                val job = harness.launchQuery(this)

                assertTrue("First typo probe never started", paused.await(5, TimeUnit.SECONDS))
                harness.switchToChineseMode()
                release.countDown()
                job.join()

                assertEquals(
                    "Mode switch must abort remaining probes before probe #3 runs: ${backend.recordedPrefixes}",
                    2,
                    backend.recordedPrefixes.size,
                )
                assertTrue(harness.englishSuggestions.isEmpty())
                assertTrue(harness.publishedUpdates.isEmpty())
            } finally {
                dispatcher.close()
                executor.shutdownNow()
            }
        }

    @Test
    fun typoSuggestionsPublishInSingleUpdateWithoutPartialResultsAndCutEngineDispatches() =
        runBlocking {
            val executor = Executors.newSingleThreadExecutor()
            val dispatcher = executor.asCoroutineDispatcher()
            try {
                val backend = HopFakeEngineBackend(dispatcher)
                backend.exactResponses["because"] = listOf("because")
                backend.exactResponses["world"] = listOf("world")
                backend.bucketResponses["hel"] = listOf("hezo", "hello", "healed", "hell")

                val harness = ControllerHarness(backend)

                // 1. Pause mid-fallback on "helo" to confirm no partial intermediate suggestions publish.
                val paused = CountDownLatch(1)
                val release = CountDownLatch(1)
                backend.pauseOnProbeIndex = 2
                backend.probePausedLatch = paused
                backend.probeReleaseLatch = release

                harness.word = "helo"
                val heloJob = harness.launchQuery(this)
                assertTrue("First typo probe for helo never started", paused.await(5, TimeUnit.SECONDS))
                assertTrue("Partial intermediate typo results must not publish", harness.englishSuggestions.isEmpty())
                assertTrue(harness.publishedUpdates.isEmpty())
                release.countDown()
                heloJob.join()
                assertEquals(listOf("helo", "hell", "hello"), harness.englishSuggestions)
                assertEquals(1, harness.publishedUpdates.size)

                // 2. Transposition and capitalized neighbor repairs remain byte-for-byte identical.
                backend.pauseOnProbeIndex = null
                backend.probePausedLatch = null
                backend.probeReleaseLatch = null

                harness.resetEnglishWord()
                harness.publishedUpdates.clear()
                harness.word = "becuase"
                harness.launchQuery(this).join()
                assertEquals(listOf("becuase", "because"), harness.englishSuggestions)
                assertEquals(1, harness.publishedUpdates.size)

                harness.resetEnglishWord()
                harness.publishedUpdates.clear()
                harness.word = "Wprld"
                harness.launchQuery(this).join()
                assertEquals(listOf("Wprld", "World"), harness.englishSuggestions)
                assertEquals(1, harness.publishedUpdates.size)

                // 3. Unrecognized 8-letter English word issues <= 16 dispatches at hopSize = 2 and <= 9 at hopSize = 4.
                backend.engineDispatchCount.set(0)
                harness.resetEnglishWord()
                harness.word = "zxqvwkmn"
                harness.launchQuery(this, hopSize = 2).join()
                val hop2Dispatches = backend.engineDispatchCount.get()
                assertTrue("Expected <= 16 dispatches for hopSize=2, got $hop2Dispatches", hop2Dispatches <= 16)

                backend.engineDispatchCount.set(0)
                harness.resetEnglishWord()
                harness.word = "zxqvwkmn"
                harness.launchQuery(this, hopSize = 4).join()
                val hop4Dispatches = backend.engineDispatchCount.get()
                assertTrue("Expected <= 9 dispatches for hopSize=4, got $hop4Dispatches", hop4Dispatches <= 9)
            } finally {
                dispatcher.close()
                executor.shutdownNow()
            }
        }
}
