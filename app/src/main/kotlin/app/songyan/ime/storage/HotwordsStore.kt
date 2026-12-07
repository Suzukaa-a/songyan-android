package app.songyan.ime.storage

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Persistent preferences and verified payload state for Songyan Pinyin's community hotwords
 * dictionary. Shared across the settings process and the `:deploy` process via atomic file writes.
 */
@Serializable
data class HotwordsState(
    val enabled: Boolean = true,
    val autoSyncEnabled: Boolean = false,
    val wifiOnly: Boolean = true,
    val updatedAt: String? = null,
    val entryCount: Int = 0,
    val dictSha256: String? = null,
    val etag: String? = null,
    val lastCheckedAtMs: Long = 0L,
)

class HotwordsStore(
    private val storage: AppStorage,
) {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    fun read(): HotwordsState {
        val file = storage.hotwordsStateFile
        if (!file.isFile) return HotwordsState()
        return runCatching {
            json.decodeFromString(HotwordsState.serializer(), file.readText(Charsets.UTF_8))
        }.getOrDefault(HotwordsState())
    }

    fun write(state: HotwordsState) {
        storage.hotwordsDir.mkdirs()
        writeAtomic(
            storage.hotwordsStateFile,
            json.encodeToString(HotwordsState.serializer(), state).toByteArray(Charsets.UTF_8),
        )
    }

    fun writeSyncedDict(
        dictBytes: ByteArray,
        state: HotwordsState,
    ) {
        storage.hotwordsDir.mkdirs()
        writeAtomic(storage.hotwordsDictFile, dictBytes)
        write(state)
    }

    fun syncedDictFileOrNull(): File? = storage.hotwordsDictFile.takeIf { it.isFile && it.length() > 0L }

    /** Compact revision tag folded into [app.songyan.ime.deploy.DeployOverlay.digest]. */
    fun overlayDigestTag(): String {
        val s = read()
        return when {
            !s.enabled -> "disabled"
            storage.hotwordsDictFile.isFile -> "synced:${s.dictSha256.orEmpty()}:${storage.hotwordsDictFile.length()}"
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
