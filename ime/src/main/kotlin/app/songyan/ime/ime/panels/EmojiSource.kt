package app.songyan.ime.ime.panels

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Paint
import androidx.core.graphics.PaintCompat
import androidx.emoji2.text.DefaultEmojiCompatConfig
import androidx.emoji2.text.EmojiCompat
import app.songyan.ime.content.EmojiCatalog
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The emoji the keyboard offers: the bundled catalog limited to what this device can draw and, when
 * the editor says which emoji metadata version it can render, to what that editor supports.
 *
 * The base catalog is read and filtered once per process on an IO thread, and editor-specific
 * filtered catalogs are cached in a bounded LRU map keyed by metadata version. Concurrent callers
 * share a single load/filter computation. See
 * https://developer.android.com/develop/ui/views/text-and-emoji/emoji2 for the metadata version.
 */
class EmojiSource internal constructor(
    private val loadBase: () -> EmojiCatalog,
    private val compatFilter: (Int) -> ((String) -> Boolean)?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    constructor(context: Context) : this(
        loadBase = { loadDrawable(context) },
        compatFilter = { metadataVersion ->
            ensureCompat(context)
            val compat = readyCompat()
            if (compat == null) {
                null
            } else {
                { emoji -> compat.getEmojiMatch(emoji, metadataVersion) != EmojiCompat.EMOJI_UNSUPPORTED }
            }
        },
    )

    private val stateLock = Any()
    private val computeMutex = Mutex()
    private var generation = 0
    private var drawable: EmojiCatalog? = null
    private val versionCache = LinkedHashMap<Int, EmojiCatalog>(MAX_VERSION_CACHE_SIZE + 1, 0.75f, true)

    /**
     * The catalog for an editor whose renderer understands emoji up to [metadataVersion] (0 when the
     * editor does not say). EmojiCompat is started on first use, never at process start.
     */
    suspend fun catalog(metadataVersion: Int = 0): EmojiCatalog {
        cachedCatalog(metadataVersion)?.let { return it }
        return withContext(ioDispatcher) {
            computeMutex.withLock {
                cachedCatalog(metadataVersion)?.let { return@withLock it }
                val gen = synchronized(stateLock) { generation }
                val base =
                    synchronized(stateLock) { drawable }
                        ?: loadBase().also { loaded ->
                            synchronized(stateLock) {
                                if (generation == gen) drawable = loaded
                            }
                        }
                if (metadataVersion <= 0) return@withLock base
                // Only cache when EmojiCompat is loaded so an unloaded fallback never poisons the cache.
                val keep = compatFilter(metadataVersion) ?: return@withLock base
                val filtered = base.filtered(keep)
                synchronized(stateLock) {
                    if (generation == gen) {
                        versionCache[metadataVersion] = filtered
                        while (versionCache.size > MAX_VERSION_CACHE_SIZE) {
                            val eldest = versionCache.entries.iterator()
                            if (eldest.hasNext()) {
                                eldest.next()
                                eldest.remove()
                            }
                        }
                    }
                }
                filtered
            }
        }
    }

    /**
     * Applies tiered memory trimming: [ComponentCallbacks2.TRIM_MEMORY_BACKGROUND] and higher call
     * [release] to clear both the base catalog and all per-version caches, while lower levels such
     * as [ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN] call [trimToMostRecent] to retain the base
     * catalog and the most recently used version entry.
     */
    fun trimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            release()
        } else {
            trimToMostRecent()
        }
    }

    /**
     * Keeps the parsed base catalog and at most the most recently used version entry, releasing
     * older per-version catalogs on routine UI-hidden trims.
     */
    fun trimToMostRecent() {
        synchronized(stateLock) {
            while (versionCache.size > 1) {
                val eldest = versionCache.entries.iterator()
                if (eldest.hasNext()) {
                    eldest.next()
                    eldest.remove()
                }
            }
        }
    }

    /** Forgets the parsed base catalog and all cached per-version catalogs. */
    fun release() {
        synchronized(stateLock) {
            generation++
            drawable = null
            versionCache.clear()
        }
    }

    private fun cachedCatalog(metadataVersion: Int): EmojiCatalog? =
        synchronized(stateLock) {
            val base = drawable ?: return@synchronized null
            if (metadataVersion <= 0) base else versionCache[metadataVersion]
        }

    internal companion object {
        const val MAX_VERSION_CACHE_SIZE = 4
        private const val ASSET = "emoji/emoji-data.tsv"

        private fun loadDrawable(context: Context): EmojiCatalog {
            val parsed =
                context.assets
                    .open(ASSET)
                    .bufferedReader()
                    .use { EmojiCatalog.parse(it.lineSequence().toList().asSequence()) }
            // The platform font decides: an emoji it cannot draw would show as a box, newer than the OS.
            val paint = Paint()
            return parsed.filtered { PaintCompat.hasGlyph(paint, it) }
        }

        private fun readyCompat(): EmojiCompat? =
            if (EmojiCompat.isConfigured() &&
                EmojiCompat.get().loadState == EmojiCompat.LOAD_STATE_SUCCEEDED
            ) {
                EmojiCompat.get()
            } else {
                // Not loaded (yet): the editor's version cannot be checked, so the device's own font decides.
                null
            }

        @Synchronized
        private fun ensureCompat(context: Context) {
            if (EmojiCompat.isConfigured()) return
            DefaultEmojiCompatConfig.create(context.applicationContext)?.let { EmojiCompat.init(it) }
        }
    }
}
