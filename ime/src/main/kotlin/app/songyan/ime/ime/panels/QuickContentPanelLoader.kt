package app.songyan.ime.ime.panels

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates panel-scoped quick-content reads, writes, and cached slices under one mutex.
 *
 * Symbol panels only refresh symbol data and phrase/clipboard panels only refresh phrase-clipboard
 * data, while [content] assembles both slices on demand for in-keyboard search.
 */
internal class QuickContentPanelLoader(
    private val dataSource: QuickContentPanelDataSource,
) {
    private var symbolContent: QuickContentSymbolContent? = null
    private var phraseClipboardContent: QuickContentPhraseClipboardContent? = null

    /**
     * Puts content reads, clipboard mutations, and recent-list writes in one order.
     *
     * A read that started before an insertion or edit could otherwise finish after it and push its
     * older snapshot over the newer state, and two taps in a row could show their lists swapped.
     */
    private val contentMutex = Mutex()

    fun cachedSymbols(): QuickContentSymbolContent? = symbolContent

    fun cachedPhrasesAndClipboard(): QuickContentPhraseClipboardContent? = phraseClipboardContent

    suspend fun refreshSymbols(
        isVisible: () -> Boolean,
        apply: (QuickContentSymbolContent) -> Unit,
    ) = contentMutex.withLock {
        val loaded = dataSource.loadSymbols()
        // Closed while loading: the panel is gone, so neither it nor the owner keeps the result.
        if (!isVisible()) return@withLock
        symbolContent = loaded
        apply(loaded)
    }

    suspend fun refreshPhrasesAndClipboard(
        isVisible: () -> Boolean,
        apply: (QuickContentPhraseClipboardContent) -> Unit,
    ) = contentMutex.withLock {
        refreshPhrasesAndClipboardLocked(isVisible, apply)
    }

    suspend fun deleteClipboardEntry(
        text: String,
        isVisible: () -> Boolean,
        apply: (QuickContentPhraseClipboardContent) -> Unit,
    ) = contentMutex.withLock {
        dataSource.deleteClipboardEntry(text)
        refreshPhrasesAndClipboardLocked(isVisible, apply)
    }

    suspend fun restoreClipboardEntry(
        text: String,
        newerEntries: List<String>,
        olderEntries: List<String>,
        isVisible: () -> Boolean,
        apply: (QuickContentPhraseClipboardContent) -> Unit,
    ) = contentMutex.withLock {
        dataSource.restoreClipboardEntry(text, newerEntries, olderEntries)
        refreshPhrasesAndClipboardLocked(isVisible, apply)
    }

    suspend fun enableClipboard(
        isVisible: () -> Boolean,
        apply: (QuickContentPhraseClipboardContent) -> Unit,
    ) = contentMutex.withLock {
        dataSource.setClipboardEnabled(true)
        refreshPhrasesAndClipboardLocked(isVisible, apply)
    }

    suspend fun recordRecentSymbol(
        text: String,
        isVisible: () -> Boolean,
        apply: (List<String>) -> Unit,
    ) = contentMutex.withLock {
        val recents = dataSource.recordRecentSymbol(text)
        // Closed or trimmed meanwhile: the next opening loads everything, so nothing comes back here.
        if (!isVisible()) return@withLock
        symbolContent = symbolContent?.copy(recentSymbols = recents)
        apply(recents)
    }

    /** The symbols and phrases for the keyboard's own search: what the panels hold, or a fresh read. */
    suspend fun content(): QuickContentPanelContent =
        contentMutex.withLock {
            val symbols = symbolContent ?: dataSource.loadSymbols()
            val phrases = phraseClipboardContent ?: dataSource.loadPhrasesAndClipboard()
            QuickContentPanelContent(
                catalog = symbols.catalog,
                recentSymbols = symbols.recentSymbols,
                phrases = phrases.phrases,
                clipboard = phrases.clipboard,
                clipboardEnabled = phrases.clipboardEnabled,
                builtinCatalog = symbols.builtinCatalog,
            )
        }

    fun trimMemory() {
        symbolContent = null
        phraseClipboardContent = null
    }

    private suspend fun refreshPhrasesAndClipboardLocked(
        isVisible: () -> Boolean,
        apply: (QuickContentPhraseClipboardContent) -> Unit,
    ) {
        val loaded = dataSource.loadPhrasesAndClipboard()
        // Closed while loading: the panel is gone, so neither it nor the owner keeps the result.
        if (!isVisible()) return
        phraseClipboardContent = loaded
        apply(loaded)
    }
}
