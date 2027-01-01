package app.songyan.ime.storage

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AbandonedRequestsTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun onlyOldLeftoversAreDropped() {
        val storage = AppStorage(folder.root)
        storage.ensureBaseDirectories()
        for (id in listOf("old", "new")) {
            File(storage.incomingDir(id), "files").mkdirs()
            File(storage.incomingDir(id), "files/words.txt").writeText("x")
            storage.downloadFile(id).writeText("x")
            storage.downloadDir(id).mkdirs()
            File(storage.downloadDir(id), "model.bin").writeText("x")
        }
        File(storage.importStagingDir, "staged-old").mkdir()
        storage.importStagingDir
            .listFiles()!!
            .filter { "old" in it.name }
            .forEach { it.setLastModified(1_000L) }

        storage.purgeAbandonedRequests(60_000L)

        assertEquals(
            listOf("download-new", "download-new.bin", "incoming-new", "staged-old"),
            storage.importStagingDir.list()!!.sorted(),
        )
    }
}
