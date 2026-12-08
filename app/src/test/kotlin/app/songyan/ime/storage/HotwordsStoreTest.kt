package app.songyan.ime.storage

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.IOException
import java.nio.file.Files

class HotwordsStoreTest {
    private val storage = AppStorage(Files.createTempDirectory("files").toFile())

    // The settings process and the :deploy process each hold their own store over the same files.
    private val settings = HotwordsStore(storage)
    private val deploy = HotwordsStore(storage)

    private val synced =
        HotwordsState(
            updatedAt = "2026-12-08T12:00:00Z",
            entryCount = 2,
            dictSha256 = "zh",
            enDictSha256 = "en",
            etag = "\"v2\"",
            lastCheckedAtMs = 42L,
        )

    @Test
    fun statePersistsEveryFieldAndReadsBlanksAsMissing() {
        val state = synced.copy(enabled = false, autoSyncEnabled = true, wifiOnly = false)
        settings.update { state }
        assertEquals(state, deploy.read())

        settings.update { HotwordsState() }
        assertEquals(HotwordsState(), deploy.read())
    }

    @Test
    fun aSyncWriteKeepsPreferencesToggledWhileItWasDownloading() {
        // The sync read the state before downloading; the user then turned hotwords off.
        val beforeDownload = deploy.read()
        settings.update { it.copy(enabled = false, wifiOnly = false) }

        val written =
            deploy.writeSyncedDict(byteArrayOf(1), byteArrayOf(2)) {
                it.withPayloadOf(synced.copy(enabled = beforeDownload.enabled))
            }

        assertFalse(written.enabled)
        assertFalse(written.wifiOnly)
        assertEquals("zh", written.dictSha256)
        assertEquals(written, settings.read())
    }

    @Test
    fun rollbackRestoresTheEarlierPayloadButNotTheEarlierPreferences() {
        deploy.writeSyncedDict(byteArrayOf(1), byteArrayOf(2)) { it.withPayloadOf(synced) }
        val previous = deploy.snapshot()
        deploy.writeSyncedDict(byteArrayOf(3), null) { it.copy(dictSha256 = "zh2", enDictSha256 = null) }
        settings.update { it.copy(autoSyncEnabled = true) }

        deploy.writeSyncedDict(previous.dictBytes!!, previous.enDictBytes) { it.withPayloadOf(previous.state) }

        val restored = settings.read()
        assertEquals(synced.copy(autoSyncEnabled = true), restored)
        assertArrayEquals(byteArrayOf(1), settings.syncedDictFileOrNull()!!.readBytes())
        assertArrayEquals(byteArrayOf(2), settings.syncedEnDictFileOrNull()!!.readBytes())
    }

    @Test
    fun clearingAFirstSyncRemovesTheFilesAndItsMetadataTogether() {
        val previous = deploy.snapshot()
        deploy.writeSyncedDict(byteArrayOf(1), byteArrayOf(2)) { it.withPayloadOf(synced) }
        settings.update { it.copy(enabled = false) }

        deploy.clearSyncedDict { it.withPayloadOf(previous.state) }

        assertNull(settings.syncedDictFileOrNull())
        assertNull(settings.syncedEnDictFileOrNull())
        assertEquals(HotwordsState(enabled = false), settings.read())
    }

    @Test
    fun aFailedWriteThrowsAndLeavesTheEarlierStateAndDictionaryIntact() {
        deploy.writeSyncedDict(byteArrayOf(1), byteArrayOf(2)) { it.withPayloadOf(synced) }
        val dir = storage.hotwordsDir
        dir.setWritable(false)
        try {
            // Root ignores directory modes, so the failure cannot be provoked there.
            assumeTrue(!dir.canWrite())
            assertThrows(IOException::class.java) {
                deploy.writeSyncedDict(byteArrayOf(9), byteArrayOf(8)) { it.copy(dictSha256 = "new") }
            }
        } finally {
            dir.setWritable(true)
        }

        val after = deploy.snapshot()
        assertEquals(synced, after.state)
        assertArrayEquals(byteArrayOf(1), after.dictBytes)
        assertArrayEquals(byteArrayOf(2), after.enDictBytes)
        assertEquals(emptyList<String>(), dir.list().orEmpty().filter { it.contains(".tmp-") })
    }
}
