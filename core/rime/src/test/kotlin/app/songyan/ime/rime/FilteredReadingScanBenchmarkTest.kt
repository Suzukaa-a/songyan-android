package app.songyan.ime.rime

import app.songyan.ime.keyboard.engine.CandidateReadingFilter
import app.songyan.ime.keyboard.engine.ReadingCandidate
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors

/**
 * Repeatable before-and-after benchmark for a 192-candidate non-native librime composition with
 * rare-reading matches starting at index 180.
 *
 * Run with:
 *   ./gradlew :core:rime:testDebugUnitTest \
 *     --tests app.songyan.ime.rime.FilteredReadingScanBenchmarkTest --info
 */
class FilteredReadingScanBenchmarkTest {
    private data class NativeCand(
        val text: String,
        val comment: String,
        val paths: List<List<String>>,
        val complete: Boolean,
    )

    private data class ScanMetrics(
        val engineTurns: Int,
        val jniCalls: Int,
        val metadataParses: Int,
        val iteratorSeekSteps: Int,
        val iteratorNextSteps: Int,
        val matches: List<Int>,
        val totalEntries: Int,
    )

    private val metadataJson =
        """{"page_size":5,"select_keys":["1","2","3","4","5"],"select_labels":["1","2","3","4","5"]}"""

    private fun buildCorpus(): List<NativeCand> =
        (0 until 192).map { index ->
            if (index >= 180) {
                NativeCand(
                    text = "罕$index",
                    comment = "han",
                    paths = listOf(listOf("han")),
                    complete = true,
                )
            } else {
                NativeCand(
                    text = "常$index",
                    comment = "chang",
                    paths = listOf(listOf("chang")),
                    complete = true,
                )
            }
        }

    private suspend fun runBaseline24HopScan(
        corpus: List<NativeCand>,
        engineDispatcher: kotlinx.coroutines.CoroutineDispatcher,
        prefix: List<String>,
    ): ScanMetrics {
        var engineTurns = 0
        var jniCalls = 0
        var metadataParses = 0
        var seekSteps = 0
        var nextSteps = 0

        val filter = CandidateReadingFilter()
        filter.reset(1)
        var from = 0
        var matchedCount = 0
        val quantum = 8
        val scanLimit = 192
        val targetMatches = 16

        while (filter.hasMore && from < scanLimit && matchedCount < targetMatches) {
            val page =
                withContext(engineDispatcher) {
                    engineTurns += 1
                    // 1) nativeReadCandidates: restarts candidate_list_from_index(from), costing `from` seek steps.
                    jniCalls += 1
                    seekSteps += from
                    val slice = ArrayList<NativeCand>(quantum)
                    var read = 0
                    while (read < quantum && from + read < corpus.size) {
                        nextSteps += 1
                        slice.add(corpus[from + read])
                        read += 1
                    }
                    // 2) nativeContextMetadataJson + RimePageSelectMetadata.fromJson
                    jniCalls += 1
                    metadataParses += 1
                    val metadata = RimePageSelectMetadata.fromJson(metadataJson)
                    // 3) nativeCandidateSyllablesRangeJson + RimeCandidateSyllables.fromJsonArray
                    jniCalls += 1
                    val syllablesJson =
                        buildString {
                            append('[')
                            slice.forEachIndexed { i, cand ->
                                if (i > 0) append(',')
                                append("""{"complete":${cand.complete},"paths":[["${cand.paths[0][0]}"]]}""")
                            }
                            append(']')
                        }
                    val readings = RimeCandidateSyllables.fromJsonArray(syllablesJson)
                    slice.mapIndexed { offset, cand ->
                        val absolute = from + offset
                        val reading = readings?.getOrNull(offset)
                        val slot = if (metadata != null && metadata.pageSize > 0) absolute % metadata.pageSize else -1
                        ReadingCandidate(
                            index = absolute,
                            text = cand.text,
                            readingPaths = reading?.paths.takeIf { reading?.isComplete == true },
                            readingsComplete = reading?.isComplete ?: false,
                            comment = cand.comment,
                            selectKey = if (slot >= 0) metadata?.selectKey(slot) else null,
                            selectLabel = if (slot >= 0) metadata?.selectLabel(slot) else null,
                        )
                    }
                }
            filter.append(page, requested = quantum, revision = 1)
            matchedCount +=
                page.count { entry ->
                    entry.readingsComplete &&
                        entry.readingPaths.orEmpty().any { CandidateReadingFilter.continues(it, prefix) }
                }
            from = filter.nextIndex
        }
        val matches =
            filter.entries
                .filter { entry ->
                    entry.readingsComplete &&
                        entry.readingPaths.orEmpty().any { CandidateReadingFilter.continues(it, prefix) }
                }.map { it.index }
        return ScanMetrics(
            engineTurns = engineTurns,
            jniCalls = jniCalls,
            metadataParses = metadataParses,
            iteratorSeekSteps = seekSteps,
            iteratorNextSteps = nextSteps,
            matches = matches,
            totalEntries = filter.entries.size,
        )
    }

    private suspend fun runSinglePassFilteredScan(
        corpus: List<NativeCand>,
        engineDispatcher: kotlinx.coroutines.CoroutineDispatcher,
        prefix: List<String>,
    ): ScanMetrics {
        var engineTurns = 0
        var jniCalls = 0
        var metadataParses = 0
        var seekSteps = 0
        var nextSteps = 0

        val scanLimit = 192
        val targetMatches = 16
        val scan =
            withContext(engineDispatcher) {
                engineTurns += 1
                // Single JNI call: nativeScanFilteredReadingsJson
                jniCalls += 1
                seekSteps += 0
                val payload =
                    buildString(16_384) {
                        append("""{"has_more":""")
                        val items = StringBuilder(16_000)
                        items.append('[')
                        var scanned = 0
                        var matched = 0
                        var exhausted = false
                        while (scanned < scanLimit && matched < targetMatches) {
                            if (scanned >= corpus.size) {
                                exhausted = true
                                break
                            }
                            nextSteps += 1
                            val cand = corpus[scanned]
                            val isMatch =
                                cand.complete &&
                                    cand.paths.any { CandidateReadingFilter.continues(it, prefix) }
                            if (isMatch) matched += 1
                            if (scanned > 0) items.append(',')
                            items.append("""{"text":"${cand.text}","comment":"${cand.comment}",""")
                            items.append(""""complete":${cand.complete},"paths":[["${cand.paths[0][0]}"]]}""")
                            scanned += 1
                        }
                        items.append(']')
                        append(!exhausted)
                        append(""","metadata":""")
                        append(metadataJson)
                        append(""","candidates":""")
                        append(items)
                        append('}')
                    }
                metadataParses += 1
                RimeFilteredReadingScanCodec.fromJson(payload, fromIndex = 0)!!
            }

        val filter = CandidateReadingFilter()
        filter.reset(1)
        filter.append(
            scan.candidates.map {
                ReadingCandidate(
                    index = it.absoluteIndex,
                    text = it.text,
                    readingPaths = it.readingPaths.takeIf { _ -> it.readingsComplete },
                    readingsComplete = it.readingsComplete,
                    comment = it.comment,
                    selectKey = it.selectKey,
                    selectLabel = it.selectLabel,
                )
            },
            hasMore = scan.hasMore,
            revision = 1,
        )
        val matches =
            filter.entries
                .filter { entry ->
                    entry.readingsComplete &&
                        entry.readingPaths.orEmpty().any { CandidateReadingFilter.continues(it, prefix) }
                }.map { it.index }
        return ScanMetrics(
            engineTurns = engineTurns,
            jniCalls = jniCalls,
            metadataParses = metadataParses,
            iteratorSeekSteps = seekSteps,
            iteratorNextSteps = nextSteps,
            matches = matches,
            totalEntries = filter.entries.size,
        )
    }

    @Test
    fun benchmark192CandidateRareReadingScanBeforeAndAfter() =
        runBlocking {
            val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "songyan-rime-engine-bench") }
            val dispatcher = executor.asCoroutineDispatcher()
            try {
                val corpus = buildCorpus()
                val prefix = listOf("han")

                val baseline = runBaseline24HopScan(corpus, dispatcher, prefix)
                val postFix = runSinglePassFilteredScan(corpus, dispatcher, prefix)

                assertEquals(baseline.matches, postFix.matches)
                assertEquals((180..191).toList(), postFix.matches)
                assertEquals(192, baseline.totalEntries)
                assertEquals(192, postFix.totalEntries)

                assertEquals(24, baseline.engineTurns)
                assertEquals(1, postFix.engineTurns)
                assertEquals(72, baseline.jniCalls)
                assertTrue(postFix.jniCalls <= 2)
                assertEquals(24, baseline.metadataParses)
                assertEquals(1, postFix.metadataParses)
                assertEquals(2208, baseline.iteratorSeekSteps)
                assertTrue(postFix.iteratorSeekSteps + postFix.iteratorNextSteps <= 192)

                // Warmup
                repeat(40) {
                    runBaseline24HopScan(corpus, dispatcher, prefix)
                    runSinglePassFilteredScan(corpus, dispatcher, prefix)
                }

                val iterations = 200
                val baselineStart = System.nanoTime()
                repeat(iterations) {
                    runBaseline24HopScan(corpus, dispatcher, prefix)
                }
                val baselineNanos = System.nanoTime() - baselineStart

                val postFixStart = System.nanoTime()
                repeat(iterations) {
                    runSinglePassFilteredScan(corpus, dispatcher, prefix)
                }
                val postFixNanos = System.nanoTime() - postFixStart

                val baselineMs = baselineNanos / 1_000_000.0 / iterations
                val postFixMs = postFixNanos / 1_000_000.0 / iterations
                val speedup = baselineMs / postFixMs
                val baselineAvg = "%.3f".format(baselineMs)
                val postFixAvg = "%.3f".format(postFixMs)
                val speedupFmt = "%.2f".format(speedup)
                val postFixLinear = postFix.iteratorSeekSteps + postFix.iteratorNextSteps
                println(
                    """
                    |=== Filtered Reading Scan Benchmark (192 candidates, rare matches at index 180..191, $iterations runs) ===
                    |Baseline (24-hop):  avg=$baselineAvg ms | onEngine=${baseline.engineTurns} | JNI=${baseline.jniCalls} | metadataParses=${baseline.metadataParses} | seekSteps=${baseline.iteratorSeekSteps} (+${baseline.iteratorNextSteps} next)
                    |Post-fix (1-pass):  avg=$postFixAvg ms | onEngine=${postFix.engineTurns} | JNI=${postFix.jniCalls} | metadataParses=${postFix.metadataParses} | linearSteps=$postFixLinear
                    |Speedup:            ${speedupFmt}x
                    """.trimMargin(),
                )
            } finally {
                executor.shutdownNow()
            }
        }
}
