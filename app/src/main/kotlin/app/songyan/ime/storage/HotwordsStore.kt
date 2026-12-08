package app.songyan.ime.storage

import app.songyan.ime.packages.HotwordsContract
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.AtomicMoveNotSupportedException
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
) {
    /** This state with [serverUpdatedAt] as its date when that is newer; never lowers the rollback floor. */
    fun raisingUpdatedAt(serverUpdatedAt: String?): HotwordsState {
        val server = serverUpdatedAt?.let(HotwordsContract::parseUpdatedAt) ?: return this
        val stored = updatedAt?.let(HotwordsContract::parseUpdatedAt)
        return if (stored == null || server.isAfter(stored)) copy(updatedAt = serverUpdatedAt) else this
    }

    /** This state's preferences with [other]'s synced payload metadata. */
    fun withPayloadOf(other: HotwordsState): HotwordsState =
        copy(
            updatedAt = other.updatedAt,
            entryCount = other.entryCount,
            dictSha256 = other.dictSha256,
            enDictSha256 = other.enDictSha256,
            etag = other.etag,
            lastCheckedAtMs = other.lastCheckedAtMs,
        )
}

/** A consistent copy of [HotwordsStore]'s state and synced dictionaries, for rolling back. */
class HotwordsBackup(
    val state: HotwordsState,
    val dictBytes: ByteArray?,
    val enDictBytes: ByteArray?,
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

    fun read(): HotwordsState = withCrossProcessLock { readUnlocked() }

    /**
     * Read-modify-write under the lock, so the settings process (preferences) and the `:deploy`
     * process (payload metadata) never overwrite each other's fields. Returns the written state.
     */
    fun update(transform: (HotwordsState) -> HotwordsState): HotwordsState =
        withCrossProcessLock { transform(readUnlocked()).also(::writeUnlocked) }

    /** Replaces the synced dictionaries and applies [transform] to the state in one locked step. */
    fun writeSyncedDict(
        dictBytes: ByteArray,
        enDictBytes: ByteArray?,
        transform: (HotwordsState) -> HotwordsState,
    ): HotwordsState =
        withCrossProcessLock {
            writeAtomic(storage.hotwordsDictFile, dictBytes)
            if (enDictBytes != null) {
                writeAtomic(storage.hotwordsEnDictFile, enDictBytes)
            } else if (storage.hotwordsEnDictFile.exists()) {
                storage.hotwordsEnDictFile.delete()
            }
            transform(readUnlocked()).also(::writeUnlocked)
        }

    /** Removes the synced dictionaries and applies [transform] to the state in one locked step. */
    fun clearSyncedDict(transform: (HotwordsState) -> HotwordsState): HotwordsState =
        withCrossProcessLock {
            storage.hotwordsDictFile.delete()
            storage.hotwordsEnDictFile.delete()
            transform(readUnlocked()).also(::writeUnlocked)
        }

    /** The state and the synced dictionary bytes it describes, read together under the lock. */
    fun snapshot(): HotwordsBackup =
        withCrossProcessLock {
            HotwordsBackup(
                state = readUnlocked(),
                dictBytes = syncedDictFileOrNull()?.readBytes(),
                enDictBytes = syncedEnDictFileOrNull()?.readBytes(),
            )
        }

    private fun readUnlocked(): HotwordsState {
        val file = storage.hotwordsStateFile
        if (!file.isFile) return HotwordsState()
        val obj =
            runCatching { Json.parseToJsonElement(file.readText(Charsets.UTF_8)) as? JsonObject }.getOrNull()
                ?: return HotwordsState()

        fun field(key: String) = obj[key] as? JsonPrimitive

        fun text(key: String) = field(key)?.takeIf { it.isString }?.content?.ifBlank { null }
        return HotwordsState(
            enabled = field("enabled")?.booleanOrNull ?: true,
            autoSyncEnabled = field("autoSyncEnabled")?.booleanOrNull ?: false,
            wifiOnly = field("wifiOnly")?.booleanOrNull ?: true,
            updatedAt = text("updatedAt"),
            entryCount = field("entryCount")?.intOrNull ?: 0,
            dictSha256 = text("dictSha256"),
            enDictSha256 = text("enDictSha256"),
            etag = text("etag"),
            lastCheckedAtMs = field("lastCheckedAtMs")?.longOrNull ?: 0L,
        )
    }

    private fun writeUnlocked(state: HotwordsState) {
        val obj =
            buildJsonObject {
                put("enabled", state.enabled)
                put("autoSyncEnabled", state.autoSyncEnabled)
                put("wifiOnly", state.wifiOnly)
                put("updatedAt", state.updatedAt.orEmpty())
                put("entryCount", state.entryCount)
                put("dictSha256", state.dictSha256.orEmpty())
                put("enDictSha256", state.enDictSha256.orEmpty())
                put("etag", state.etag.orEmpty())
                put("lastCheckedAtMs", state.lastCheckedAtMs)
            }
        writeAtomic(storage.hotwordsStateFile, obj.toString().toByteArray(Charsets.UTF_8))
    }

    fun syncedDictFileOrNull(): File? = storage.hotwordsDictFile.takeIf { it.isFile && it.length() > 0L }

    fun syncedEnDictFileOrNull(): File? = storage.hotwordsEnDictFile.takeIf { it.isFile && it.length() > 0L }

    /** Compact revision tag folded into [app.songyan.ime.deploy.DeployOverlay.digest]. */
    fun overlayDigestTag(s: HotwordsState = read()): String =
        when {
            !s.enabled -> "disabled"
            storage.hotwordsDictFile.isFile -> {
                val enLen = if (storage.hotwordsEnDictFile.isFile) storage.hotwordsEnDictFile.length() else 0L
                "synced:${s.dictSha256.orEmpty()}:${storage.hotwordsDictFile.length()}:${s.enDictSha256.orEmpty()}:$enLen"
            }
            else -> "bundled"
        }

    private fun writeAtomic(
        target: File,
        bytes: ByteArray,
    ) {
        val tmp = File(target.parentFile, ".${target.name}.tmp-${System.nanoTime()}")
        try {
            // A short or failed write must never reach the target: any exception here propagates.
            FileOutputStream(tmp).use {
                it.write(bytes)
                it.fd.sync()
            }
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }
}
