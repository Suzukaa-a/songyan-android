package app.songyan.ime.ime.panels

import android.content.ComponentCallbacks2
import app.songyan.ime.content.EmojiCatalog
import app.songyan.ime.content.EmojiCategory
import app.songyan.ime.content.EmojiEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class EmojiSourceTest {
    private val sampleBase =
        EmojiCatalog(
            listOf(
                EmojiCategory(
                    "Smileys",
                    listOf(
                        EmojiEntry("😀", enKeywords = listOf("smile")),
                        EmojiEntry("😭", enKeywords = listOf("cry")),
                        EmojiEntry("👋", enKeywords = listOf("wave"), variants = listOf("👋🏻", "👋🏿")),
                    ),
                ),
            ),
        )

    @Test
    fun repeatedCatalogCallsForSameVersionInvokeFilterPredicateOnce() =
        runBlocking {
            val baseLoads = AtomicInteger(0)
            val filterLookups = AtomicInteger(0)
            val predicateCalls = AtomicInteger(0)
            val source =
                EmojiSource(
                    loadBase = {
                        baseLoads.incrementAndGet()
                        sampleBase
                    },
                    compatFilter = { version ->
                        filterLookups.incrementAndGet()
                        val predicate: (String) -> Boolean = { emoji ->
                            predicateCalls.incrementAndGet()
                            version >= 2 || emoji != "😭"
                        }
                        predicate
                    },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            val first = source.catalog(metadataVersion = 1)
            val second = source.catalog(metadataVersion = 1)
            val third = source.catalog(metadataVersion = 1)

            assertSame(first, second)
            assertSame(first, third)
            assertEquals(1, baseLoads.get())
            assertEquals(1, filterLookups.get())
            // 3 base emoji + 2 variants = 5 predicate evaluations, executed once.
            assertEquals(5, predicateCalls.get())
            assertEquals(
                listOf("😀", "👋"),
                first.categories
                    .single()
                    .emojis
                    .map { it.emoji },
            )
        }

    @Test
    fun unloadedEmojiCompatFallbackIsNotCached() =
        runBlocking {
            var compatReady = false
            val filterLookups = AtomicInteger(0)
            val source =
                EmojiSource(
                    loadBase = { sampleBase },
                    compatFilter = { _ ->
                        filterLookups.incrementAndGet()
                        if (!compatReady) {
                            null
                        } else {
                            { emoji -> emoji != "😭" }
                        }
                    },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            val fallback1 = source.catalog(metadataVersion = 7)
            val fallback2 = source.catalog(metadataVersion = 7)
            assertSame(sampleBase, fallback1)
            assertSame(sampleBase, fallback2)
            assertEquals(2, filterLookups.get())

            compatReady = true
            val filtered1 = source.catalog(metadataVersion = 7)
            val filtered2 = source.catalog(metadataVersion = 7)
            assertNotSame(sampleBase, filtered1)
            assertSame(filtered1, filtered2)
            assertEquals(3, filterLookups.get())
            assertEquals(
                listOf("😀", "👋"),
                filtered1.categories
                    .single()
                    .emojis
                    .map { it.emoji },
            )
        }

    @Test
    fun versionCacheIsBoundedLruEvictingLeastRecentlyUsed() =
        runBlocking {
            val filterLookups = mutableListOf<Int>()
            val source =
                EmojiSource(
                    loadBase = { sampleBase },
                    compatFilter = { version ->
                        filterLookups += version
                        { true }
                    },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            val v1 = source.catalog(1)
            val v2 = source.catalog(2)
            val v3 = source.catalog(3)
            val v4 = source.catalog(4)
            // Touch v1 so v2 becomes the least recently used entry.
            assertSame(v1, source.catalog(1))
            // Adding v5 evicts v2 while keeping v1, v3, v4, v5.
            val v5 = source.catalog(5)

            assertSame(v1, source.catalog(1))
            assertSame(v3, source.catalog(3))
            assertSame(v4, source.catalog(4))
            assertSame(v5, source.catalog(5))
            assertEquals(listOf(1, 2, 3, 4, 5), filterLookups)

            // v2 was evicted, so requesting it recomputes.
            val v2Reloaded = source.catalog(2)
            assertNotSame(v2, v2Reloaded)
            assertEquals(listOf(1, 2, 3, 4, 5, 2), filterLookups)
        }

    @Test
    fun trimToMostRecentRetainsBaseAndLatestVersionWhileReleaseClearsAll() =
        runBlocking {
            val baseLoads = AtomicInteger(0)
            val filterLookups = mutableListOf<Int>()
            val source =
                EmojiSource(
                    loadBase = {
                        baseLoads.incrementAndGet()
                        sampleBase
                    },
                    compatFilter = { version ->
                        filterLookups += version
                        { true }
                    },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            val v1 = source.catalog(1)
            val v2 = source.catalog(2)
            assertEquals(1, baseLoads.get())
            assertEquals(listOf(1, 2), filterLookups)

            // UI_HIDDEN trim keeps base and most recent version (v2), evicts older version (v1).
            source.trimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            assertSame(sampleBase, source.catalog(0))
            assertSame(v2, source.catalog(2))
            assertEquals(1, baseLoads.get())
            assertEquals(listOf(1, 2), filterLookups)

            val v1Reloaded = source.catalog(1)
            assertNotSame(v1, v1Reloaded)
            assertEquals(1, baseLoads.get())
            assertEquals(listOf(1, 2, 1), filterLookups)

            // BACKGROUND trim calls release(), clearing both base and all per-version entries.
            source.trimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
            val v1AfterRelease = source.catalog(1)
            assertNotSame(v1Reloaded, v1AfterRelease)
            assertEquals(2, baseLoads.get())
            assertEquals(listOf(1, 2, 1, 1), filterLookups)
        }

    @Test
    fun concurrentCatalogCallsShareOneBaseLoadAndFilterPass() =
        runBlocking {
            val baseLoads = AtomicInteger(0)
            val filterLookups = AtomicInteger(0)
            val enteredLoad = CountDownLatch(1)
            val releaseLoad = CountDownLatch(1)

            val source =
                EmojiSource(
                    loadBase = {
                        baseLoads.incrementAndGet()
                        enteredLoad.countDown()
                        releaseLoad.await(5, TimeUnit.SECONDS)
                        sampleBase
                    },
                    compatFilter = { _ ->
                        filterLookups.incrementAndGet()
                        val predicate: (String) -> Boolean = { emoji -> emoji != "😭" }
                        predicate
                    },
                    ioDispatcher = Dispatchers.IO,
                )

            val first = async(Dispatchers.Default) { source.catalog(metadataVersion = 9) }
            enteredLoad.await(5, TimeUnit.SECONDS)
            val second = async(Dispatchers.Default) { source.catalog(metadataVersion = 9) }
            releaseLoad.countDown()

            val results = awaitAll(first, second)
            assertSame(results[0], results[1])
            assertEquals(1, baseLoads.get())
            assertEquals(1, filterLookups.get())
        }
}
