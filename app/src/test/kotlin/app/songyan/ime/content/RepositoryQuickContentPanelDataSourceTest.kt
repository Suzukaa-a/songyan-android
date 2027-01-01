package app.songyan.ime.content

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class RepositoryQuickContentPanelDataSourceTest {
    @Test
    fun contentCarriesEverythingThePanelsRender() =
        runBlocking {
            val repository = QuickContentRepository(Files.createTempDirectory("panels-src").toFile())
            val source = RepositoryQuickContentPanelDataSource(repository)
            repository.refresh()
            repository.setClipboardEnabled(true)
            repository.savePhrase(CommonPhrase(text = "辛苦", shortcut = "xk"))
            repository.recordCapturedClipboardText("copied")
            val content = source.loadContent()
            assertTrue(content.catalog.items.isNotEmpty())
            assertEquals(listOf("辛苦"), content.phrases.map { it.text })
            assertEquals(listOf("copied"), content.clipboard)
            assertTrue(content.clipboardEnabled)
        }

    @Test
    fun symbolInsertUpdatesTheRecentList() =
        runBlocking {
            val repository = QuickContentRepository(Files.createTempDirectory("panels-recent").toFile())
            val source = RepositoryQuickContentPanelDataSource(repository)
            repository.refresh()
            assertEquals(listOf("①"), source.recordRecentSymbol("①"))
            assertEquals(listOf("②", "①"), source.recordRecentSymbol("②"))
            assertEquals(listOf("②", "①"), source.loadContent().recentSymbols)
            source.clearRecentSymbols()
            assertEquals(emptyList<String>(), source.loadContent().recentSymbols)
        }

    @Test
    fun anInsertThatCannotBeSavedStillAnswersWithTheListToShow() =
        runBlocking {
            val repository = QuickContentRepository(Files.createTempDirectory("panels-oversize").toFile())
            val source = RepositoryQuickContentPanelDataSource(repository)
            repository.refresh()
            // Over the store's byte budget, so the file is refused; the use still happened.
            val oversize = "①".repeat(8 * 1024)
            assertEquals(listOf(oversize), source.recordRecentSymbol(oversize))
            assertEquals(emptyList<String>(), source.loadContent().recentSymbols)
        }

    @Test
    fun deletingAClipboardEntryDoesNotTouchPhrases() =
        runBlocking {
            val repository = QuickContentRepository(Files.createTempDirectory("panels-delete").toFile())
            val source = RepositoryQuickContentPanelDataSource(repository)
            repository.refresh()
            repository.setClipboardEnabled(true)
            repository.savePhrase(CommonPhrase(text = "收到"))
            repository.recordCapturedClipboardText("one")
            repository.recordCapturedClipboardText("two")
            source.deleteClipboardEntry("one")
            val content = source.loadContent()
            assertEquals(listOf("two"), content.clipboard)
            assertEquals(1, content.phrases.size)
            assertFalse(content.phrases.isEmpty())
            source.restoreClipboardEntry("one", newerEntries = listOf("two"), olderEntries = emptyList())
            assertEquals(listOf("two", "one"), source.loadContent().clipboard)
        }

    @Test
    fun turningClipboardHistoryOnFromThePanelStoresItAndStartsCapture() =
        runBlocking {
            val directory = Files.createTempDirectory("panels-enable").toFile()
            val repository = QuickContentRepository(directory)
            var capturing: Boolean? = null
            val source = RepositoryQuickContentPanelDataSource(repository) { capturing = it }
            repository.refresh()
            assertFalse(source.loadContent().clipboardEnabled)
            source.setClipboardEnabled(true)
            assertTrue(source.loadContent().clipboardEnabled)
            assertEquals(true, capturing)
            // A second store over the same files reads it back, as the settings screen does.
            assertTrue(QuickContentRepository(directory).refresh().clipboardEnabled)
        }

    @Test
    fun loadSymbolsDoesNotReadPhrasesOrClipboardFiles() =
        runBlocking {
            val directory = Files.createTempDirectory("panels-symbols-only")
            Files.write(directory.resolve("content.json"), "corrupt".toByteArray())
            val repository = QuickContentRepository(directory.toFile())
            val source = RepositoryQuickContentPanelDataSource(repository)

            repository.recordRecentSymbol("→")
            val symbols = source.loadSymbols()

            assertTrue(symbols.catalog.items.isNotEmpty())
            assertTrue(symbols.builtinCatalog)
            assertEquals(listOf("→"), symbols.recentSymbols)
            // Corrupt content.json was never touched by loadSymbols().
            assertEquals(null, repository.error.value)
        }

    @Test
    fun loadPhrasesAndClipboardDoesNotReadSymbolCatalogOrRecentFiles() =
        runBlocking {
            val directory = Files.createTempDirectory("panels-phrases-only")
            val symbolDir = directory.resolve(SymbolCatalogStore.DIRECTORY_NAME)
            Files.createDirectories(symbolDir)
            Files.write(symbolDir.resolve(SymbolCatalogStore.ACTIVE_FILE_NAME), "corrupt".toByteArray())
            Files.write(symbolDir.resolve("recent.json"), "corrupt".toByteArray())
            val repository = QuickContentRepository(directory.toFile())
            val source = RepositoryQuickContentPanelDataSource(repository)

            repository.setClipboardEnabled(true)
            repository.savePhrase(CommonPhrase(text = "辛苦", shortcut = "xk"))
            repository.recordCapturedClipboardText("copied")
            val loaded = source.loadPhrasesAndClipboard()

            assertEquals(listOf("辛苦"), loaded.phrases.map { it.text })
            assertEquals(listOf("copied"), loaded.clipboard)
            assertTrue(loaded.clipboardEnabled)
            // Corrupt catalog.json and recent.json were never touched by loadPhrasesAndClipboard().
            assertEquals(null, repository.error.value)
        }
}
