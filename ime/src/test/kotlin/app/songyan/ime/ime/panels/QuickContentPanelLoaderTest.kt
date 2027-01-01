package app.songyan.ime.ime.panels

import app.songyan.ime.content.CommonPhrase
import app.songyan.ime.content.SymbolCatalog
import app.songyan.ime.content.SymbolCategory
import app.songyan.ime.content.SymbolItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickContentPanelLoaderTest {
    private val sampleCatalog =
        SymbolCatalog(
            categories = listOf(SymbolCategory(id = "arrow", name = "箭头", order = 0)),
            items =
                listOf(
                    SymbolItem(
                        id = "right",
                        text = "→",
                        name = "右箭头",
                        aliases = listOf("jt"),
                        category = "arrow",
                    ),
                ),
        )

    @Test
    fun symbolRefreshLoadsOnlySymbols() =
        runTest {
            val source = RecordingDataSource(sampleCatalog)
            val loader = QuickContentPanelLoader(source)
            var applied: QuickContentSymbolContent? = null

            loader.refreshSymbols(isVisible = { true }) { applied = it }

            assertEquals(1, source.loadSymbolsCalls)
            assertEquals(0, source.loadPhrasesAndClipboardCalls)
            assertEquals(0, source.loadContentCalls)
            assertEquals(sampleCatalog, applied?.catalog)
            assertEquals(sampleCatalog, loader.cachedSymbols()?.catalog)
            assertNull(loader.cachedPhrasesAndClipboard())
        }

    @Test
    fun phraseClipboardRefreshAndEditsLoadOnlyPhrasesAndClipboard() =
        runTest {
            val source = RecordingDataSource(sampleCatalog)
            val loader = QuickContentPanelLoader(source)
            val applied = mutableListOf<QuickContentPhraseClipboardContent>()

            loader.refreshPhrasesAndClipboard(isVisible = { true }) { applied += it }
            loader.deleteClipboardEntry("old", isVisible = { true }) { applied += it }
            loader.restoreClipboardEntry("old", emptyList(), emptyList(), isVisible = { true }) { applied += it }
            loader.enableClipboard(isVisible = { true }) { applied += it }

            assertEquals(0, source.loadSymbolsCalls)
            assertEquals(0, source.loadContentCalls)
            assertEquals(4, source.loadPhrasesAndClipboardCalls)
            assertEquals(4, applied.size)
            assertTrue(loader.cachedPhrasesAndClipboard()?.clipboardEnabled == true)
            assertNull(loader.cachedSymbols())
        }

    @Test
    fun recordRecentSymbolUpdatesCachedSymbolsWithoutReloadingOtherSlices() =
        runTest {
            val source = RecordingDataSource(sampleCatalog)
            val loader = QuickContentPanelLoader(source)
            loader.refreshSymbols(isVisible = { true }) {}

            var pushedRecents: List<String>? = null
            loader.recordRecentSymbol("→", isVisible = { true }) { pushedRecents = it }

            assertEquals(listOf("→"), pushedRecents)
            assertEquals(listOf("→"), loader.cachedSymbols()?.recentSymbols)
            assertEquals(1, source.loadSymbolsCalls)
            assertEquals(0, source.loadPhrasesAndClipboardCalls)
            assertEquals(0, source.loadContentCalls)
        }

    @Test
    fun trimMemoryClearsBothSlicesAndContentLoadsMissingSlicesOnDemand() =
        runTest {
            val source = RecordingDataSource(sampleCatalog)
            val loader = QuickContentPanelLoader(source)

            // Cache only symbols first, then ask for content() (e.g. from KeyboardPanelSearch).
            loader.refreshSymbols(isVisible = { true }) {}
            val assembled = loader.content()
            assertEquals(sampleCatalog, assembled.catalog)
            assertEquals(listOf("收到"), assembled.phrases.map { it.text })
            assertEquals(1, source.loadSymbolsCalls)
            assertEquals(1, source.loadPhrasesAndClipboardCalls)
            assertEquals(0, source.loadContentCalls)

            // Cache phrases/clipboard as well, then content() needs zero new loads.
            loader.refreshPhrasesAndClipboard(isVisible = { true }) {}
            loader.content()
            assertEquals(1, source.loadSymbolsCalls)
            assertEquals(2, source.loadPhrasesAndClipboardCalls)

            // trimMemory() clears both cached slices; next content() loads both slices on demand.
            loader.trimMemory()
            assertNull(loader.cachedSymbols())
            assertNull(loader.cachedPhrasesAndClipboard())
            loader.content()
            assertEquals(2, source.loadSymbolsCalls)
            assertEquals(3, source.loadPhrasesAndClipboardCalls)
        }

    @Test
    fun hiddenPanelDropsInFlightRefreshResults() =
        runTest {
            val source = RecordingDataSource(sampleCatalog)
            val loader = QuickContentPanelLoader(source)
            var appliedSymbols = false
            var appliedPhrases = false

            loader.refreshSymbols(isVisible = { false }) { appliedSymbols = true }
            loader.refreshPhrasesAndClipboard(isVisible = { false }) { appliedPhrases = true }

            assertEquals(false, appliedSymbols)
            assertEquals(false, appliedPhrases)
            assertNull(loader.cachedSymbols())
            assertNull(loader.cachedPhrasesAndClipboard())
        }

    private class RecordingDataSource(
        private val catalog: SymbolCatalog,
    ) : QuickContentPanelDataSource {
        var loadContentCalls = 0
        var loadSymbolsCalls = 0
        var loadPhrasesAndClipboardCalls = 0
        private val recents = mutableListOf<String>()
        private val clipboard = mutableListOf("old")
        private var clipboardEnabled = false
        private val phrases = listOf(CommonPhrase(text = "收到", shortcut = "sd"))

        override suspend fun loadContent(): QuickContentPanelContent {
            loadContentCalls++
            error("scoped loader must not call monolithic loadContent()")
        }

        override suspend fun loadSymbols(): QuickContentSymbolContent {
            loadSymbolsCalls++
            return QuickContentSymbolContent(
                catalog = catalog,
                recentSymbols = recents.toList(),
                builtinCatalog = true,
            )
        }

        override suspend fun loadPhrasesAndClipboard(): QuickContentPhraseClipboardContent {
            loadPhrasesAndClipboardCalls++
            return QuickContentPhraseClipboardContent(
                phrases = phrases,
                clipboard = clipboard.toList(),
                clipboardEnabled = clipboardEnabled,
            )
        }

        override suspend fun recordRecentSymbol(text: String): List<String> {
            recents.remove(text)
            recents.add(0, text)
            return recents.toList()
        }

        override suspend fun deleteClipboardEntry(text: String) {
            clipboard.remove(text)
        }

        override suspend fun restoreClipboardEntry(
            text: String,
            newerEntries: List<String>,
            olderEntries: List<String>,
        ) {
            clipboard.add(0, text)
        }

        override suspend fun setClipboardEnabled(enabled: Boolean) {
            clipboardEnabled = enabled
        }

        override suspend fun clearRecentSymbols() {
            recents.clear()
        }
    }
}
