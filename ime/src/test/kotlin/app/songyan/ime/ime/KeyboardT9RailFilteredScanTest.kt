package app.songyan.ime.ime

import app.songyan.ime.keyboard.engine.Candidate
import app.songyan.ime.keyboard.engine.CandidateReadingFilter
import app.songyan.ime.keyboard.engine.EngineBackend
import app.songyan.ime.keyboard.engine.EngineBackendKind
import app.songyan.ime.keyboard.engine.EngineSnapshot
import app.songyan.ime.keyboard.engine.FilteredReadingScan
import app.songyan.ime.keyboard.engine.KeyboardSchemaDescriptor
import app.songyan.ime.keyboard.engine.ReadingCandidate
import app.songyan.ime.keyboard.layout.KeyAction
import app.songyan.ime.keyboard.layout.KeyboardLayoutKind
import app.songyan.ime.keyboard.session.InputSession
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardT9RailFilteredScanTest {
    private class CountingFilteredScanBackend(
        private val corpus: List<ReadingCandidate>,
        private val onBeforeScan: (() -> Unit)? = null,
    ) : EngineBackend {
        override val kind: EngineBackendKind = EngineBackendKind.RIME
        override val inputUnavailableReason: String? = null
        override val availableSchemas: List<KeyboardSchemaDescriptor> = emptyList()
        override val statusSummary: String = "counting"
        override var spellingDemand: (() -> Boolean)? = null

        var readCandidatesWithReadingsCalls = 0
        var scanFilteredReadingsCalls = 0
        val scanRequests = mutableListOf<ScanRequest>()

        private var snapshot = EngineSnapshot()

        data class ScanRequest(
            val fromIndex: Int,
            val maxScan: Int,
            val targetMatches: Int,
            val prefix: List<String>,
            val prefixEndsTyped: Boolean,
        )

        override suspend fun setup(
            sharedDirectory: String,
            userDirectory: String,
        ) = Unit

        override suspend fun selectSchema(schemaID: String) = Unit

        override suspend fun processKey(keyValue: String): EngineSnapshot {
            snapshot =
                EngineSnapshot(
                    schemaID = "custom_t9",
                    rawInput = snapshot.rawInput + keyValue,
                    preedit = snapshot.rawInput + keyValue,
                    isComposing = true,
                    candidates = listOf(Candidate(0, corpus.firstOrNull()?.text ?: "甲")),
                )
            return snapshot
        }

        override suspend fun selectCandidate(index: Int): EngineSnapshot = snapshot

        override suspend fun nextPage(): EngineSnapshot = snapshot

        override suspend fun previousPage(): EngineSnapshot = snapshot

        override fun currentSnapshot(): EngineSnapshot = snapshot

        override suspend fun shutdown() = Unit

        override suspend fun readCandidatesWithReadings(
            fromIndex: Int,
            count: Int,
        ): List<ReadingCandidate> {
            readCandidatesWithReadingsCalls += 1
            return corpus.drop(fromIndex).take(count)
        }

        override suspend fun scanFilteredReadings(
            fromIndex: Int,
            maxScan: Int,
            targetMatches: Int,
            prefix: List<String>,
            prefixEndsTyped: Boolean,
        ): FilteredReadingScan {
            scanFilteredReadingsCalls += 1
            scanRequests += ScanRequest(fromIndex, maxScan, targetMatches, prefix, prefixEndsTyped)
            onBeforeScan?.invoke()
            val scanned = mutableListOf<ReadingCandidate>()
            var matched = 0
            var exhausted = false
            var offset = 0
            while (offset < maxScan && matched < targetMatches) {
                val candidate = corpus.getOrNull(fromIndex + offset)
                if (candidate == null) {
                    exhausted = true
                    break
                }
                scanned += candidate
                val isMatch =
                    prefix.isEmpty() ||
                        (
                            candidate.readingsComplete &&
                                candidate.readingPaths.orEmpty().any { path ->
                                    CandidateReadingFilter.continues(path, prefix, prefixEndsTyped)
                                }
                        )
                if (isMatch) {
                    matched += 1
                }
                offset += 1
            }
            return FilteredReadingScan(entries = scanned, hasMore = !exhausted)
        }
    }

    private fun candidate(
        index: Int,
        text: String,
        vararg paths: List<String>,
        complete: Boolean = true,
    ) = ReadingCandidate.of(
        index = index,
        text = text,
        readingPaths = if (paths.isEmpty() || !complete) null else paths.toList(),
        readingsComplete = complete,
    )

    @Test
    fun rareReading192CandidateScanIssuesSingleEngineCallInsteadOf24Hops() =
        runTest {
            val corpus =
                (0 until 240).map { index ->
                    when {
                        index == 0 -> candidate(index, "罕首", listOf("han"))
                        index in 180..191 -> candidate(index, "罕$index", listOf("han"))
                        else -> candidate(index, "常$index", listOf("chang"))
                    }
                }
            val backend = CountingFilteredScanBackend(corpus)
            val session = InputSession(backend, KeyboardLayoutKind.PHONE9)
            session.compactSpellingLayout = true
            session.tap(KeyAction.Code("4"))
            val revision = session.compositionRevision

            val filter = CandidateReadingFilter()
            filter.reset(revision)
            // Initial prefetch populates indices 0..15 with 1 match ("han") so "han" is selectable.
            filter.append(corpus.subList(0, 16), requested = 16, revision = revision)
            filter.select("han")
            assertEquals(1, filter.matches.size)

            loadReadingsForFilter(session, filter, revision)

            assertEquals("must issue exactly 1 filtered scan call", 1, backend.scanFilteredReadingsCalls)
            assertEquals(
                "must not revert to 8-item readCandidatesWithReadings hops",
                0,
                backend.readCandidatesWithReadingsCalls,
            )
            assertEquals(16, backend.scanRequests.single().fromIndex)
            assertEquals(176, backend.scanRequests.single().maxScan)
            assertEquals(15, backend.scanRequests.single().targetMatches)
            assertEquals(listOf("han"), backend.scanRequests.single().prefix)
            assertFalse(backend.scanRequests.single().prefixEndsTyped)

            // All 192 contiguous candidates are retained so undo restores immediately without re-querying.
            assertEquals(192, filter.nextIndex)
            assertEquals(192, filter.entries.size)
            assertEquals(13, filter.matches.size)
            assertTrue(filter.hasMore)

            filter.undoSelection()
            assertEquals(192, filter.matches.size)
            assertEquals(1, backend.scanFilteredReadingsCalls)
        }

    @Test
    fun loadMoreFilteredReadingsScansNextBurstInOneCallAndStopsEarly() =
        runTest {
            val corpus =
                (0 until 400).map { index ->
                    when {
                        index == 0 -> candidate(index, "罕首", listOf("han"))
                        index in 192 until 208 -> candidate(index, "罕$index", listOf("han"))
                        else -> candidate(index, "常$index", listOf("chang"))
                    }
                }
            val backend = CountingFilteredScanBackend(corpus)
            val session = InputSession(backend, KeyboardLayoutKind.PHONE9)
            session.compactSpellingLayout = true
            session.tap(KeyAction.Code("4"))
            val revision = session.compositionRevision

            val filter = CandidateReadingFilter()
            filter.reset(revision)
            filter.append(corpus.subList(0, 192), hasMore = true, revision = revision)
            filter.select("han")

            val appended = loadMoreFilteredReadingsForFilter(session, filter, revision)

            assertEquals(1, backend.scanFilteredReadingsCalls)
            assertEquals(0, backend.readCandidatesWithReadingsCalls)
            assertEquals(192, backend.scanRequests.single().fromIndex)
            assertEquals(192, backend.scanRequests.single().maxScan)
            assertEquals(16, backend.scanRequests.single().targetMatches)
            assertEquals(16, appended.size)
            assertEquals(208, filter.nextIndex)
            assertEquals(17, filter.matches.size)
            assertTrue(filter.hasMore)
        }

    @Test
    fun staleFilteredScanIsDroppedWhenCompositionRevisionChanges() =
        runTest {
            val corpus = (0 until 64).map { index -> candidate(index, "罕$index", listOf("han")) }
            lateinit var session: InputSession
            var bumpRevision = false
            val backend =
                CountingFilteredScanBackend(corpus) {
                    if (bumpRevision) {
                        kotlinx.coroutines.runBlocking {
                            session.tap(KeyAction.Code("2"))
                        }
                    }
                }
            session = InputSession(backend, KeyboardLayoutKind.PHONE9)
            session.compactSpellingLayout = true
            session.tap(KeyAction.Code("4"))
            val revision = session.compositionRevision

            val filter = CandidateReadingFilter()
            filter.reset(revision)
            filter.append(corpus.subList(0, 1), requested = 1, revision = revision)
            filter.select("han")

            bumpRevision = true
            val appended = loadMoreFilteredReadingsForFilter(session, filter, revision)
            assertTrue(appended.isEmpty())
            assertEquals("stale scan entries must not be appended", 1, filter.nextIndex)
        }
}
