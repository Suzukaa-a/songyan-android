package app.songyan.ime.settings.ui

import android.app.Application
import androidx.lifecycle.viewModelScope
import app.songyan.ime.content.CommonPhrase
import app.songyan.ime.content.LocalQuickContentStore
import app.songyan.ime.content.RecentSymbolStore
import app.songyan.ime.content.SymbolCatalog
import app.songyan.ime.content.SymbolCatalogStore
import app.songyan.ime.content.SymbolCategory
import app.songyan.ime.content.SymbolItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

class QuickContentViewModelTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var main: ExecutorCoroutineDispatcher

    @Before fun setUp() {
        main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
    }

    @After fun tearDown() {
        Dispatchers.resetMain()
        main.close()
    }

    private class FakeApplication(
        private val directory: File,
    ) : Application() {
        override fun getFilesDir(): File = directory
    }

    /** Keeps a load busy after it has read the phrases, which is when a change can overtake it. */
    private fun installLargeSymbolCatalog(content: File) {
        val items =
            (0 until 1_000).map {
                SymbolItem(id = "s$it", text = "s$it", name = "n$it", aliases = listOf("a$it", "b$it"), category = "c")
            }
        SymbolCatalogStore(File(content, SymbolCatalogStore.DIRECTORY_NAME).toPath())
            .importCatalog(SymbolCatalog(items = items, categories = listOf(SymbolCategory("c", "c", 0))).encode())
    }

    @Test fun aDeletedPhraseDoesNotReturnWhenALoadWasAlreadyRunning() =
        runBlocking {
            val content = File(folder.root, LocalQuickContentStore.DIRECTORY_NAME)
            installLargeSymbolCatalog(content)
            val store = LocalQuickContentStore(content.toPath())
            val model = QuickContentViewModel(FakeApplication(folder.root))
            val running = model.viewModelScope.coroutineContext.job
            repeat(20) { round ->
                val phrase = CommonPhrase(text = "phrase $round", shortcut = "", id = UUID.randomUUID().toString())
                store.savePhrase(phrase)
                // Each load takes a different time, so some have read the phrase and not finished yet.
                repeat(40) { model.refresh() }
                model.deletePhrase(phrase.id) {}
                running.children.forEach { it.join() }
                assertEquals("round $round", emptyList<CommonPhrase>(), model.uiState.value.phrases)
            }
        }

    @Test fun clearRecentSymbolsCapturesSnapshotAndRestoreWritesItBack() =
        runBlocking {
            val content = File(folder.root, LocalQuickContentStore.DIRECTORY_NAME)
            val recents = RecentSymbolStore(File(content, SymbolCatalogStore.DIRECTORY_NAME).toPath())
            recents.record("★")
            recents.record("→")
            recents.record("※")
            val expected = listOf("※", "→", "★")

            val model = QuickContentViewModel(FakeApplication(folder.root))
            val running = model.viewModelScope.coroutineContext.job
            running.children.forEach { it.join() }
            assertEquals(3, model.uiState.value.recentSymbolCount)

            var captured: List<String>? = null
            model.clearRecentSymbols { captured = it }
            running.children.forEach { it.join() }

            assertEquals(expected, captured)
            assertEquals(0, model.uiState.value.recentSymbolCount)
            assertEquals(emptyList<String>(), recents.read())

            model.restoreRecentSymbols(captured!!)
            running.children.forEach { it.join() }

            assertEquals(3, model.uiState.value.recentSymbolCount)
            assertEquals(expected, recents.read())
        }

    @Test fun clearRecentSymbolsSkipsCallbackWhenStoreIsEmpty() =
        runBlocking {
            val model = QuickContentViewModel(FakeApplication(folder.root))
            val running = model.viewModelScope.coroutineContext.job
            running.children.forEach { it.join() }

            var called = false
            model.clearRecentSymbols { called = true }
            running.children.forEach { it.join() }

            assertFalse(called)
        }

    @Test fun restoredRecentSymbolsSurviveConcurrentRefreshes() =
        runBlocking {
            val content = File(folder.root, LocalQuickContentStore.DIRECTORY_NAME)
            installLargeSymbolCatalog(content)
            val recents = RecentSymbolStore(File(content, SymbolCatalogStore.DIRECTORY_NAME).toPath())
            val model = QuickContentViewModel(FakeApplication(folder.root))
            val running = model.viewModelScope.coroutineContext.job
            running.children.forEach { it.join() }

            repeat(10) { round ->
                val expected = listOf("※$round", "→$round")
                recents.clear()
                repeat(20) { model.refresh() }
                model.restoreRecentSymbols(expected)
                running.children.forEach { it.join() }
                assertEquals("round $round", expected.size, model.uiState.value.recentSymbolCount)
                assertEquals("round $round", expected, recents.read())
            }
        }
}
