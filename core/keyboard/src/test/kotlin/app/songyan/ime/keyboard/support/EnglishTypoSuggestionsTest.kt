package app.songyan.ime.keyboard.support

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class EnglishTypoSuggestionsTest {
    @Test
    fun eligibilityChecksLengthAndAsciiLetters() {
        assertFalse(EnglishTypoSuggestions.isEligible(""))
        assertFalse(EnglishTypoSuggestions.isEligible("ab"))
        assertTrue(EnglishTypoSuggestions.isEligible("teh"))
        assertTrue(EnglishTypoSuggestions.isEligible("Becuase"))
        assertFalse(EnglishTypoSuggestions.isEligible("don't"))
        assertFalse(EnglishTypoSuggestions.isEligible("abc1"))
        assertFalse(EnglishTypoSuggestions.isEligible("a".repeat(21)))
    }

    @Test
    fun editTierPrioritizesTranspositionAndQwertyNeighbors() {
        assertEquals(0, EnglishTypoSuggestions.editTier("becuase", "because"))
        assertEquals(1, EnglishTypoSuggestions.editTier("wprld", "world"))
        assertEquals(2, EnglishTypoSuggestions.editTier("helo", "hello"))
        assertEquals(2, EnglishTypoSuggestions.editTier("helllo", "hello"))
        assertEquals(3, EnglishTypoSuggestions.editTier("heqlo", "hello"))
        assertNull(EnglishTypoSuggestions.editTier("hello", "hello"))
        assertNull(EnglishTypoSuggestions.editTier("hexxo", "hello"))
    }

    @Test
    fun rankPrefixBucketPrefersBestEditTierAndDictionaryOrder() {
        val bucket = listOf("hezo", "hello", "healed", "hell")
        assertEquals(
            listOf("hell", "hello", "hezo"),
            EnglishTypoSuggestions.rankPrefixBucket("helo", bucket, limit = 3),
        )

        val subBucket = listOf("wzrld", "world", "would")
        assertEquals(listOf("world", "wzrld"), EnglishTypoSuggestions.rankPrefixBucket("wprld", subBucket, limit = 2))

        val transBucket = listOf("because", "becames", "became")
        assertEquals(listOf("because"), EnglishTypoSuggestions.rankPrefixBucket("becuase", transBucket, limit = 2))
    }

    @Test
    fun exactEditProbesCoverTranspositionsDeletionsAndNeighbors() {
        assertTrue(EnglishTypoSuggestions.exactEditProbes("becuase").contains("because"))
        assertTrue(EnglishTypoSuggestions.exactEditProbes("recieve").contains("receive"))
        assertTrue(EnglishTypoSuggestions.exactEditProbes("teh").contains("the"))
        assertEquals("the", EnglishTypoSuggestions.exactEditProbes("hte").firstOrNull())
        assertTrue(EnglishTypoSuggestions.exactEditProbes("wprld").contains("world"))
        assertTrue(EnglishTypoSuggestions.exactEditProbes("tthe").contains("the"))
        assertTrue(EnglishTypoSuggestions.exactEditProbes("helllo").contains("hello"))
        assertEquals("bec", EnglishTypoSuggestions.bucketPrefix("becuase"))
        assertEquals("ht", EnglishTypoSuggestions.bucketPrefix("hte"))
    }

    @Test
    fun cooperativeProbeBatchBoundsHopSizeAndStopsAtTwoRepairs() =
        runTest {
            // 1. Unrecognized 8-letter word splits all 28 probes into <= 2-probe hops plus 1 bucket hop
            // (<= 16 total dispatches including the initial completion query).
            val missWord = "zxqvwkmn"
            val expectedProbes = EnglishTypoSuggestions.exactEditProbes(missWord)
            assertEquals(EnglishTypoSuggestions.MAX_EXACT_PROBES, expectedProbes.size)

            val hop2Sizes = ArrayList<Int>()
            var hop2BucketCalls = 0
            val hop2Repairs =
                EnglishTypoProbeBatch.resolveRepairs(
                    word = missWord,
                    hopSize = 2,
                    isCurrent = { true },
                    probeChunk = { chunk, _ ->
                        hop2Sizes.add(chunk.size)
                        emptyList()
                    },
                    fetchBucket = { prefix, limit ->
                        hop2BucketCalls++
                        assertEquals(EnglishTypoSuggestions.bucketPrefix(missWord), prefix)
                        assertEquals(EnglishTypoSuggestions.PREFIX_BUCKET_LIMIT, limit)
                        emptyList()
                    },
                )
            assertTrue(hop2Repairs.isEmpty())
            assertEquals(1, hop2BucketCalls)
            assertTrue(hop2Sizes.all { it in 1..2 })
            assertEquals(expectedProbes.size, hop2Sizes.sum())
            assertTrue("Expected <= 16 total dispatches at hopSize=2", 1 + hop2Sizes.size + hop2BucketCalls <= 16)

            // 1b. hopSize = 4 splits 28 probes into 7 hops + 1 bucket (<= 9 total with initial).
            val hop4Sizes = ArrayList<Int>()
            var hop4BucketCalls = 0
            EnglishTypoProbeBatch.resolveRepairs(
                word = missWord,
                hopSize = 4,
                isCurrent = { true },
                probeChunk = { chunk, _ ->
                    hop4Sizes.add(chunk.size)
                    emptyList()
                },
                fetchBucket = { _, _ ->
                    hop4BucketCalls++
                    emptyList()
                },
            )
            assertTrue(hop4Sizes.all { it in 1..4 })
            assertEquals(expectedProbes.size, hop4Sizes.sum())
            assertTrue("Expected <= 9 total dispatches at hopSize=4", 1 + hop4Sizes.size + hop4BucketCalls <= 9)

            // 2. Stops as soon as two unique repairs match and skips remaining probes and bucket lookup.
            val probes = EnglishTypoSuggestions.exactEditProbes("becuase")
            val targetFirst = probes[0]
            val targetSecond = probes[2]
            val known = setOf(targetFirst, targetSecond)
            var earlyChunkCalls = 0
            var earlyBucketCalls = 0
            val earlyRepairs =
                EnglishTypoProbeBatch.resolveRepairs(
                    word = "becuase",
                    isCurrent = { true },
                    probeChunk = { chunk, remaining ->
                        earlyChunkCalls++
                        chunk.filter { it in known }.take(remaining)
                    },
                    fetchBucket = { _, _ ->
                        earlyBucketCalls++
                        emptyList()
                    },
                )
            assertEquals(listOf(targetFirst, targetSecond), earlyRepairs)
            assertEquals(2, earlyChunkCalls)
            assertEquals(0, earlyBucketCalls)

            // 3. Bucket fallback fills the second slot and deduplicates case-insensitively against probe repairs.
            val combined =
                EnglishTypoProbeBatch.resolveRepairs(
                    word = "helo",
                    isCurrent = { true },
                    probeChunk = { chunk, _ ->
                        chunk.filter { it == "help" }.map { "Help" }
                    },
                    fetchBucket = { _, _ ->
                        listOf("hezo", "help", "hello", "healed")
                    },
                )
            assertEquals(listOf("Help", "hello"), combined)

            // 4. Invalid hop sizes and repair limits fail closed before invoking callbacks.
            for (invalidHop in listOf(-1, 0, 5)) {
                try {
                    EnglishTypoProbeBatch.resolveRepairs(
                        word = "becuase",
                        hopSize = invalidHop,
                        isCurrent = { true },
                        probeChunk = { _, _ ->
                            fail("Invalid hop size $invalidHop must not invoke probeChunk")
                            emptyList()
                        },
                        fetchBucket = { _, _ ->
                            fail("Invalid hop size $invalidHop must not invoke fetchBucket")
                            emptyList()
                        },
                    )
                    fail("Invalid hop size $invalidHop should throw IllegalArgumentException")
                } catch (_: IllegalArgumentException) {
                    // Expected
                }
            }
            try {
                EnglishTypoProbeBatch.resolveRepairs(
                    word = "becuase",
                    repairLimit = 0,
                    isCurrent = { true },
                    probeChunk = { _, _ ->
                        fail("Invalid repairLimit must not invoke probeChunk")
                        emptyList()
                    },
                    fetchBucket = { _, _ ->
                        fail("Invalid repairLimit must not invoke fetchBucket")
                        emptyList()
                    },
                )
                fail("Invalid repairLimit should throw IllegalArgumentException")
            } catch (_: IllegalArgumentException) {
                // Expected
            }
        }

    @Test
    fun cooperativeProbeBatchCancelsMidBatch() =
        runTest {
            var current = true
            var chunkCalls = 0
            var bucketCalls = 0
            try {
                EnglishTypoProbeBatch.resolveRepairs(
                    word = "zxqvwkmn",
                    isCurrent = { current },
                    probeChunk = { _, _ ->
                        chunkCalls++
                        current = false
                        emptyList()
                    },
                    fetchBucket = { _, _ ->
                        bucketCalls++
                        emptyList()
                    },
                )
                fail("Stale typo batch must throw CancellationException")
            } catch (_: CancellationException) {
                // Expected
            }
            assertEquals(1, chunkCalls)
            assertEquals(0, bucketCalls)
        }

    @Test
    fun cooperativeProbeBatchInterleavesInteractiveDispatcherWorkAndCutsWaitLatency() =
        runBlocking {
            val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "test-rime-engine") }
            val engineDispatcher = executor.asCoroutineDispatcher()
            val perQueryDelayMs = 2L
            try {
                // Baseline: monolithic 30-query block holding the single engine thread under NonCancellable.
                val baselineStarted = CountDownLatch(1)
                val baselineJob =
                    async(Dispatchers.Default) {
                        withContext(NonCancellable + engineDispatcher) {
                            baselineStarted.countDown()
                            repeat(30) {
                                Thread.sleep(perQueryDelayMs)
                            }
                        }
                    }
                assertTrue("Baseline block did not start", baselineStarted.await(5, TimeUnit.SECONDS))
                val baselineWaitStartNs = System.nanoTime()
                val baselineWaitNs =
                    withContext(NonCancellable + engineDispatcher) {
                        System.nanoTime() - baselineWaitStartNs
                    }
                baselineJob.await()

                // Cooperative: 2-probe hops yield the engine thread between hops so an interactive
                // task queued mid-fallback interleaves after at most 2 probes.
                val completedProbes = AtomicInteger(0)
                val pausedFirstProbe = AtomicBoolean(false)
                val firstProbePausedLatch = CountDownLatch(1)
                val firstProbeReleaseLatch = CountDownLatch(1)

                val cooperativeJob =
                    async(Dispatchers.Default) {
                        EnglishTypoProbeBatch.resolveRepairs(
                            word = "zxqvwkmn",
                            hopSize = 2,
                            isCurrent = { true },
                            probeChunk = { chunk, _ ->
                                withContext(NonCancellable + engineDispatcher) {
                                    for (probe in chunk) {
                                        check(probe.isNotEmpty())
                                        if (pausedFirstProbe.compareAndSet(false, true)) {
                                            firstProbePausedLatch.countDown()
                                            assertTrue(
                                                "Timed out waiting for release gate",
                                                firstProbeReleaseLatch.await(5, TimeUnit.SECONDS),
                                            )
                                        }
                                        Thread.sleep(perQueryDelayMs)
                                        completedProbes.incrementAndGet()
                                    }
                                    emptyList()
                                }
                            },
                            fetchBucket = { _, _ ->
                                withContext(NonCancellable + engineDispatcher) {
                                    Thread.sleep(perQueryDelayMs)
                                    completedProbes.incrementAndGet()
                                    emptyList()
                                }
                            },
                        )
                    }

                assertTrue(
                    "First cooperative probe hop never started",
                    firstProbePausedLatch.await(5, TimeUnit.SECONDS),
                )
                val cooperativeWaitStartNs = System.nanoTime()
                val interactiveTask =
                    async(Dispatchers.Default) {
                        withContext(NonCancellable + engineDispatcher) {
                            Pair(completedProbes.get(), System.nanoTime() - cooperativeWaitStartNs)
                        }
                    }
                // Release the first probe after queuing the interactive task on the single engine thread.
                Thread.sleep(2)
                firstProbeReleaseLatch.countDown()

                val (probesAtInteractive, cooperativeWaitNs) = interactiveTask.await()
                cooperativeJob.await()

                assertTrue(
                    "Interactive task waited behind $probesAtInteractive probes instead of <= 2",
                    probesAtInteractive <= 2,
                )
                assertTrue(
                    "Cooperative wait (${cooperativeWaitNs / 1_000_000.0} ms) was not strictly lower than " +
                        "baseline (${baselineWaitNs / 1_000_000.0} ms)",
                    cooperativeWaitNs < baselineWaitNs,
                )
            } finally {
                engineDispatcher.close()
                executor.shutdownNow()
            }
        }
}
