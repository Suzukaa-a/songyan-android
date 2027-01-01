package app.songyan.ime.ime.panels

import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.songyan.ime.content.CommonPhrase
import app.songyan.ime.content.QuickInsertDateFormat
import app.songyan.ime.content.SymbolCatalog
import app.songyan.ime.content.SymbolCategory
import app.songyan.ime.content.SymbolItem
import app.songyan.ime.ime.EditAction
import app.songyan.ime.keyboard.support.SettingsTarget
import app.songyan.ime.layout.LayoutAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies that [QuickContentPanels] opens symbol panels with only [QuickContentPanelDataSource.loadSymbols]
 * and opens phrases/clipboard panels with only [QuickContentPanelDataSource.loadPhrasesAndClipboard].
 */
@RunWith(AndroidJUnit4::class)
class QuickContentPanelsScopeDeviceTest {
    private val catalog =
        SymbolCatalog(
            categories = listOf(SymbolCategory(id = "arrow", name = "箭头", order = 0)),
            items =
                listOf(
                    SymbolItem(
                        id = "right",
                        text = "→",
                        name = "右箭头",
                        aliases = emptyList(),
                        category = "arrow",
                    ),
                ),
        )

    @Test
    fun panelOpensCallOnlyMatchingScopedLoader() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val host = FakeHost()
        val dataSource = RecordingDataSource(catalog)
        val panels = QuickContentPanels(instrumentation.targetContext, host, scope, dataSource, FakeCallbacks())
        try {
            instrumentation.runOnMainSync {
                panels.openSymbols()
                assertEquals(1, dataSource.loadSymbolsCalls)
                assertEquals(0, dataSource.loadPhrasesAndClipboardCalls)
                assertEquals(0, dataSource.loadContentCalls)

                panels.openSymbolPage(
                    QuickContentPanels.SymbolPageRequest(
                        categories = null,
                        asciiMarks = false,
                        enterLabel = "↵",
                    ),
                )
                assertEquals(2, dataSource.loadSymbolsCalls)
                assertEquals(0, dataSource.loadPhrasesAndClipboardCalls)
                assertEquals(0, dataSource.loadContentCalls)

                panels.openPhrases()
                assertEquals(2, dataSource.loadSymbolsCalls)
                assertEquals(1, dataSource.loadPhrasesAndClipboardCalls)
                assertEquals(0, dataSource.loadContentCalls)

                panels.openClipboard()
                assertEquals(2, dataSource.loadSymbolsCalls)
                assertEquals(2, dataSource.loadPhrasesAndClipboardCalls)
                assertEquals(0, dataSource.loadContentCalls)

                panels.trimMemory()
            }
            val combined = runBlocking { panels.content() }
            assertEquals(catalog, combined.catalog)
            assertEquals(listOf("收到"), combined.phrases.map { it.text })
            assertEquals(3, dataSource.loadSymbolsCalls)
            assertEquals(3, dataSource.loadPhrasesAndClipboardCalls)
            assertEquals(0, dataSource.loadContentCalls)
        } finally {
            scope.cancel()
        }
    }

    private class FakeHost : QuickContentHost {
        var current: View? = null

        override fun show(panel: View) {
            current = panel
        }

        override fun hide() {
            current = null
        }

        override fun settle() = Unit

        override val isShowing: Boolean get() = current != null
    }

    private class RecordingDataSource(
        private val catalog: SymbolCatalog,
    ) : QuickContentPanelDataSource {
        var loadContentCalls = 0
        var loadSymbolsCalls = 0
        var loadPhrasesAndClipboardCalls = 0

        override suspend fun loadContent(): QuickContentPanelContent {
            loadContentCalls++
            error("scoped panel open must not call loadContent()")
        }

        override suspend fun loadSymbols(): QuickContentSymbolContent {
            loadSymbolsCalls++
            return QuickContentSymbolContent(
                catalog = catalog,
                recentSymbols = emptyList(),
                builtinCatalog = true,
            )
        }

        override suspend fun loadPhrasesAndClipboard(): QuickContentPhraseClipboardContent {
            loadPhrasesAndClipboardCalls++
            return QuickContentPhraseClipboardContent(
                phrases = listOf(CommonPhrase(text = "收到", shortcut = "sd")),
                clipboard = listOf("copied"),
                clipboardEnabled = true,
            )
        }

        override suspend fun recordRecentSymbol(text: String): List<String> = listOf(text)

        override suspend fun deleteClipboardEntry(text: String) = Unit

        override suspend fun clearRecentSymbols() = Unit
    }

    private class FakeCallbacks : QuickContentPanels.Callbacks {
        override fun insert(text: String) = Unit

        override fun symbolPageInserted() = Unit

        override fun symbolPageAction(action: LayoutAction) = Unit

        override fun symbolPageLocked(): Boolean = false

        override fun repeatLastInput() = Unit

        override fun insertDateFormat(format: QuickInsertDateFormat) = Unit

        override fun deleteBackward() = Unit

        override fun openSettings() = Unit

        override fun openSettingsPage(target: SettingsTarget) = Unit

        override fun quickSettingsState(): QuickSettingsState = error("unused")

        override fun applyQuickSetting(change: QuickSettingChange) = Unit

        override fun openLayoutChooser() = Unit

        override fun quickInsertState(): QuickInsertState = QuickInsertState()

        override fun edit(
            action: EditAction,
            extend: Boolean,
        ) = Unit

        override fun startSearch(kind: PanelSearchKind) = Unit

        override fun emojiMetadataVersion(): Int = 0
    }
}
