package app.songyan.ime.content

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime

/** Ported from QuickContentKitTests: the catalog store keeps the old file on a failed import. */
class SymbolCatalogStoreTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val root: Path get() = temporary.root.toPath()

    private val firstCatalog =
        "{\"version\":1,\"categories\":[{\"id\":\"c\",\"name\":\"测试\",\"order\":1}]," +
            "\"items\":[{\"id\":\"a\",\"text\":\"→\",\"name\":\"右箭头\",\"aliases\":[\"jiantou\"]," +
            "\"category\":\"c\"}]}"

    @Test
    fun importFailureKeepsOldCatalog() {
        val store = SymbolCatalogStore(root.resolve("store"))
        store.importCatalog(firstCatalog.toByteArray())
        assertEquals(
            "→",
            store
                .loadActive()
                .items
                .first()
                .text,
        )
        assertTrue(store.hasCustomCatalog)
        // A corrupt or unknown-field import throws and keeps the old catalog.
        assertThrows(ContentException::class.java) { store.importCatalog("not json".toByteArray()) }
        assertThrows(ContentException::class.java) {
            store.importCatalog(
                (
                    "{\"version\":1,\"items\":[{\"id\":\"a\",\"text\":\"?\",\"name\":\"x\"," +
                        "\"aliases\":[],\"category\":\"c\"}],\"oops\":0}"
                ).toByteArray(),
            )
        }
        assertEquals(1, store.loadActive().items.size)
        assertEquals(
            "→",
            store
                .loadActive()
                .items
                .first()
                .text,
        )
        // An export can be re-imported.
        store.importCatalog(store.exportActive())
        // Deleting the custom catalog brings the bundled default back.
        store.removeCustomCatalog()
        assertFalse(store.hasCustomCatalog)
        assertTrue(store.loadActive().items.size >= 80)
    }

    @Test
    fun catalogFileImportBudgetPreservesActiveOnOversize() {
        val source = root.resolve("input.json")
        val store = SymbolCatalogStore(root.resolve("store"))
        val json =
            (
                "{\"version\":1,\"items\":[{\"id\":\"x\",\"text\":\"→\",\"name\":\"箭头\"," +
                    "\"aliases\":[],\"category\":\"arrows\"}]}"
            ).toByteArray()
        val exact = json + ByteArray(SymbolCatalog.MAX_JSON_BYTES - json.size) { 0x20 }
        Files.write(source, exact)
        assertEquals(
            "→",
            store
                .importCatalogFile(source)
                .items
                .first()
                .text,
        )
        val active = store.activeFile
        val before = Files.readAllBytes(active)
        Files.write(source, exact + byteArrayOf(0x20))
        val error = assertThrows(ContentException::class.java) { store.importCatalogFile(source) }
        assertEquals(ContentErrorCode.OVERSIZE, error.code)
        assertTrue(before.contentEquals(Files.readAllBytes(active)))
        assertEquals(
            "→",
            store
                .loadActive()
                .items
                .first()
                .text,
        )
    }

    @Test
    fun catalogRejectsFifoAndDirectoryImportsWithoutChangingActive() {
        val store = SymbolCatalogStore(root.resolve("store"))
        store.importCatalog(firstCatalog.toByteArray())
        val before = Files.readAllBytes(store.activeFile)
        val pipe = TestFiles.fifo(root, "pipe.json", firstCatalog.toByteArray())
        for (source in listOf(pipe, root)) {
            assertThrows(ContentException::class.java) { store.importCatalogFile(source) }
            assertTrue(before.contentEquals(Files.readAllBytes(store.activeFile)))
            assertEquals(
                "→",
                store
                    .loadActive()
                    .items
                    .first()
                    .text,
            )
        }
    }

    @Test
    fun corruptCatalogExportReportsFailureInsteadOfFallback() {
        val directory = temporary.newFolder("custom").toPath()
        val active = directory.resolve(SymbolCatalogStore.ACTIVE_FILE_NAME)
        val damaged = "broken".toByteArray()
        Files.write(active, damaged)
        val store = SymbolCatalogStore(directory)
        assertTrue(store.loadActive().items.size >= 80)
        val error = assertThrows(ContentException::class.java) { store.exportActive() }
        assertEquals(ContentErrorCode.MALFORMED_JSON, error.code)
        assertTrue(damaged.contentEquals(Files.readAllBytes(active)))
    }

    @Test
    fun theBundledCatalogIsReportedAsBundled() {
        val store = SymbolCatalogStore(root.resolve("store"))
        val loaded = store.loadActiveWithSource()
        assertEquals(SymbolCatalogSource.BUNDLED, loaded.source)
        assertTrue(loaded.catalog.items.size >= 80)
        // The plain accessor still returns the same catalog.
        assertEquals(loaded.catalog, store.loadActive())
    }

    @Test
    fun anImportedCatalogIsReportedAsCustom() {
        val store = SymbolCatalogStore(root.resolve("store"))
        store.importCatalog(firstCatalog.toByteArray())
        val loaded = store.loadActiveWithSource()
        assertEquals(SymbolCatalogSource.CUSTOM, loaded.source)
        assertEquals(1, loaded.catalog.items.size)
    }

    @Test
    fun aCorruptCustomCatalogFallsBackToBundledAndSaysSo() {
        val directory = temporary.newFolder("custom").toPath()
        Files.write(directory.resolve(SymbolCatalogStore.ACTIVE_FILE_NAME), "broken".toByteArray())
        val reported = ArrayList<ContentException>()
        val loaded =
            SymbolCatalogStore(directory).loadActiveWithSource { reported += it }
        // The file exists but its content is unusable, so the shown catalog is the bundled one.
        assertEquals(SymbolCatalogSource.BUNDLED, loaded.source)
        assertEquals(1, reported.size)
        assertTrue(loaded.catalog.items.size >= 80)
    }

    @Test
    fun corruptCustomFallsBackToBundled() {
        val directory = temporary.newFolder("custom").toPath()
        Files.write(directory.resolve(SymbolCatalogStore.ACTIVE_FILE_NAME), "broken".toByteArray())
        val reported = ArrayList<ContentException>()
        val catalog = SymbolCatalogStore(directory).loadActive { reported.add(it) }
        assertEquals(1, reported.size)
        assertTrue(catalog.items.size >= 80)
    }

    @Test
    fun unchangedCustomCatalogHitsCacheAndUpdatesOnImport() {
        val store = SymbolCatalogStore(root.resolve("cached-store"))
        val imported = store.importCatalog(firstCatalog.toByteArray())
        val firstLoad = store.loadActiveWithSource()
        val secondLoad = store.loadActiveWithSource()
        assertEquals(SymbolCatalogSource.CUSTOM, firstLoad.source)
        assertSame(imported, firstLoad.catalog)
        assertSame(firstLoad.catalog, secondLoad.catalog)

        // A fresh store instance reading the same unchanged file also caches after its first decode.
        val reader = SymbolCatalogStore(root.resolve("cached-store"))
        val decodedFirst = reader.loadActiveWithSource()
        val decodedSecond = reader.loadActiveWithSource()
        assertSame(decodedFirst.catalog, decodedSecond.catalog)
    }

    @Test
    fun modifiedOrDeletedCustomCatalogInvalidatesCache() {
        val store = SymbolCatalogStore(root.resolve("invalidation-store"))
        val first = store.importCatalog(firstCatalog.toByteArray())
        assertSame(first, store.loadActiveWithSource().catalog)

        // Same-size external modification with a newer mtime invalidates the cache.
        val updatedSameSize =
            "{\"version\":1,\"categories\":[{\"id\":\"c\",\"name\":\"测试\",\"order\":1}]," +
                "\"items\":[{\"id\":\"a\",\"text\":\"←\",\"name\":\"左箭头\",\"aliases\":[\"jiantou\"]," +
                "\"category\":\"c\"}]}"
        val beforeMtime = Files.getLastModifiedTime(store.activeFile)
        Files.write(store.activeFile, updatedSameSize.toByteArray())
        Files.setLastModifiedTime(store.activeFile, FileTime.fromMillis(beforeMtime.toMillis() + 5_000))
        val reloaded = store.loadActiveWithSource()
        assertEquals(SymbolCatalogSource.CUSTOM, reloaded.source)
        assertNotSame(first, reloaded.catalog)
        assertEquals(
            "←",
            reloaded.catalog.items
                .single()
                .text,
        )

        // External deletion invalidates the cache and falls back to the cached bundled default.
        Files.delete(store.activeFile)
        val afterDelete = store.loadActiveWithSource()
        assertEquals(SymbolCatalogSource.BUNDLED, afterDelete.source)
        assertSame(SymbolCatalog.bundledDefault(), afterDelete.catalog)

        // importCatalogFile() updates the cache and removeCustomCatalog() clears it.
        val sourceFile = root.resolve("file-import.json")
        Files.write(sourceFile, firstCatalog.toByteArray())
        val fromFile = store.importCatalogFile(sourceFile)
        assertSame(fromFile, store.loadActiveWithSource().catalog)
        store.removeCustomCatalog()
        val afterRemove = store.loadActiveWithSource()
        assertEquals(SymbolCatalogSource.BUNDLED, afterRemove.source)
        assertSame(SymbolCatalog.bundledDefault(), afterRemove.catalog)
    }

    @Test
    fun corruptCustomCatalogReportsOnErrorOnEveryCallAndReturnsCachedBundledDefault() {
        val directory = temporary.newFolder("corrupt-repeat").toPath()
        Files.write(directory.resolve(SymbolCatalogStore.ACTIVE_FILE_NAME), "broken".toByteArray())
        val store = SymbolCatalogStore(directory)
        val reported = ArrayList<ContentException>()

        val first = store.loadActiveWithSource { reported += it }
        val second = store.loadActiveWithSource { reported += it }

        assertEquals(SymbolCatalogSource.BUNDLED, first.source)
        assertEquals(SymbolCatalogSource.BUNDLED, second.source)
        assertSame(SymbolCatalog.bundledDefault(), first.catalog)
        assertSame(SymbolCatalog.bundledDefault(), second.catalog)
        assertEquals(2, reported.size)
    }
}
