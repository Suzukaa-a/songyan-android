package app.songyan.ime.storage

import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Persistent preferences and verified payload state for Songyan Pinyin's community hotwords
 * dictionary. Shared across the settings process and the `:deploy` process via atomic file writes.
 */
data class HotwordsState(
    val enabled: Boolean = true,
    val autoSyncEnabled: Boolean = false,
    val wifiOnly: Boolean = true,
    val updatedAt: String? = null,
    val entryCount: Int = 0,
    val dictSha256: String? = null,
    val enDictSha256: String? = null,
    val etag: String? = null,
    val lastCheckedAtMs: Long = 0L,
)

class HotwordsStore(
    private val storage: AppStorage,
) {
    private inline fun <T> withCrossProcessLock(block: () -> T): T =
        // FileChannel.lock() is JVM-wide and throws OverlappingFileLockException on concurrent
        // same-process calls, so serialize in-process callers before acquiring the OS file lock.
        synchronized(inProcessLock) {
            storage.hotwordsDir.mkdirs()
            val lockFile = File(storage.hotwordsDir, ".state.lock")
            RandomAccessFile(lockFile, "rw").use { raf ->
                raf.channel.lock().use { block() }
            }
        }

    companion object {
        private val inProcessLock = Any()
    }

    fun read(): HotwordsState =
        withCrossProcessLock {
            val file = storage.hotwordsStateFile
            if (!file.isFile) return@withCrossProcessLock HotwordsState()
            runCatching {
                val obj = JSONObject(file.readText(Charsets.UTF_8))
                HotwordsState(
                    enabled = obj.optBoolean("enabled", true),
                    autoSyncEnabled = obj.optBoolean("autoSyncEnabled", false),
                    wifiOnly = obj.optBoolean("wifiOnly", true),
                    updatedAt = obj.optString("updatedAt", "").ifBlank { null },
                    entryCount = obj.optInt("entryCount", 0),
                    dictSha256 = obj.optString("dictSha256", "").ifBlank { null },
                    enDictSha256 = obj.optString("enDictSha256", "").ifBlank { null },
                    etag = obj.optString("etag", "").ifBlank { null },
                    lastCheckedAtMs = obj.optLong("lastCheckedAtMs", 0L),
                )
            }.getOrDefault(HotwordsState())
        }

    fun write(state: HotwordsState) {
        withCrossProcessLock {
            writeUnlocked(state)
        }
    }

    private fun writeUnlocked(state: HotwordsState) {
        storage.hotwordsDir.mkdirs()
        val obj =
            JSONObject()
                .put("enabled", state.enabled)
                .put("autoSyncEnabled", state.autoSyncEnabled)
                .put("wifiOnly", state.wifiOnly)
                .put("updatedAt", state.updatedAt.orEmpty())
                .put("entryCount", state.entryCount)
                .put("dictSha256", state.dictSha256.orEmpty())
                .put("enDictSha256", state.enDictSha256.orEmpty())
                .put("etag", state.etag.orEmpty())
                .put("lastCheckedAtMs", state.lastCheckedAtMs)
        writeAtomic(storage.hotwordsStateFile, obj.toString().toByteArray(Charsets.UTF_8))
    }

    fun writeSyncedDict(
        dictBytes: ByteArray,
        state: HotwordsState,
        enDictBytes: ByteArray? = null,
    ) {
        withCrossProcessLock {
            storage.hotwordsDir.mkdirs()
            writeAtomic(storage.hotwordsDictFile, dictBytes)
            if (enDictBytes != null) {
                writeAtomic(storage.hotwordsEnDictFile, enDictBytes)
            } else if (storage.hotwordsEnDictFile.exists()) {
                storage.hotwordsEnDictFile.delete()
            }
            writeUnlocked(state)
        }
    }

    fun syncedDictFileOrNull(): File? = storage.hotwordsDictFile.takeIf { it.isFile && it.length() > 0L }

    fun syncedEnDictFileOrNull(): File? = storage.hotwordsEnDictFile.takeIf { it.isFile && it.length() > 0L }

    /** Compact revision tag folded into [app.songyan.ime.deploy.DeployOverlay.digest]. */
    fun overlayDigestTag(): String {
        val s = read()
        return when {
            !s.enabled -> "disabled"
            storage.hotwordsDictFile.isFile -> {
                val enLen = if (storage.hotwordsEnDictFile.isFile) storage.hotwordsEnDictFile.length() else 0L
                "synced:${s.dictSha256.orEmpty()}:${storage.hotwordsDictFile.length()}:${s.enDictSha256.orEmpty()}:$enLen"
            }
            else -> "bundled"
        }
    }

    private fun writeAtomic(
        target: File,
        bytes: ByteArray,
    ) {
        val tmp = File(target.parentFile, ".${target.name}.tmp-${System.nanoTime()}")
        try {
            tmp.writeBytes(bytes)
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: Exception) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }
}
