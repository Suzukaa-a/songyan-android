package app.songyan.ime.content

import app.songyan.ime.keyboard.support.EnglishNextWordModel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Local JSON persistence for [EnglishNextWordModel]: learned English words and next-word bigrams.
 *
 * Always invoked on an IO dispatcher; corrupt or unreadable files fail closed to an empty snapshot
 * so the keyboard never stalls or crashes on bad learning data.
 */
class EnglishMemoryStore(
    directory: Path,
) {
    val file: Path = directory.resolve(FILE_NAME)

    fun read(): EnglishNextWordModel.Snapshot =
        LOCK.withLock {
            if (!Files.exists(file)) return EnglishNextWordModel.Snapshot()
            try {
                if (Files.size(file) > MAX_FILE_BYTES) return EnglishNextWordModel.Snapshot()
                val text = String(Files.readAllBytes(file), Charsets.UTF_8)
                val root = JSON.parseToJsonElement(text) as? JsonObject ?: return EnglishNextWordModel.Snapshot()
                val version = root["version"]?.jsonPrimitive?.intOrNull ?: return EnglishNextWordModel.Snapshot()
                if (version != 1) return EnglishNextWordModel.Snapshot()
                val words =
                    root["words"]?.jsonArray?.mapNotNull { elem ->
                        val obj = elem as? JsonObject ?: return@mapNotNull null
                        val display = obj["w"]?.jsonPrimitive?.content ?: return@mapNotNull null
                        val count = obj["c"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
                        EnglishNextWordModel.LearnedWord(display, count)
                    } ?: emptyList()
                val bigrams = LinkedHashMap<String, Map<String, Int>>()
                root["bigrams"]?.jsonObject?.forEach { (prev, value) ->
                    val map = LinkedHashMap<String, Int>()
                    (value as? JsonObject)?.forEach { (next, countElem) ->
                        val count = countElem.jsonPrimitive.intOrNull
                        if (count != null && count > 0) map[next] = count
                    }
                    if (map.isNotEmpty()) bigrams[prev] = map
                }
                EnglishNextWordModel.Snapshot(words = words, bigrams = bigrams)
            } catch (_: Exception) {
                EnglishNextWordModel.Snapshot()
            }
        }

    fun write(snapshot: EnglishNextWordModel.Snapshot) {
        LOCK.withLock {
            try {
                val parent = file.parent
                Files.createDirectories(parent)
                val payload =
                    buildJsonObject {
                        put("version", 1)
                        put(
                            "words",
                            buildJsonArray {
                                for (entry in snapshot.words) {
                                    add(
                                        buildJsonObject {
                                            put("w", entry.display)
                                            put("c", entry.count)
                                        },
                                    )
                                }
                            },
                        )
                        put(
                            "bigrams",
                            buildJsonObject {
                                for ((prev, nexts) in snapshot.bigrams) {
                                    put(
                                        prev,
                                        buildJsonObject {
                                            for ((next, count) in nexts) {
                                                put(next, JsonPrimitive(count))
                                            }
                                        },
                                    )
                                }
                            },
                        )
                    }
                val bytes = JSON.encodeToString(JsonElement.serializer(), payload).toByteArray(Charsets.UTF_8)
                if (bytes.size > MAX_FILE_BYTES) return
                val temp = Files.createTempFile(parent, FILE_NAME, ".tmp")
                try {
                    Files.write(temp, bytes)
                    try {
                        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                    } catch (_: IOException) {
                        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
                    }
                    try {
                        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"))
                    } catch (_: UnsupportedOperationException) {
                    } catch (_: IOException) {
                    }
                } finally {
                    Files.deleteIfExists(temp)
                }
            } catch (_: Exception) {
                // Persistence is best-effort: never fail typing on a storage glitch.
            }
        }
    }

    companion object {
        const val FILE_NAME: String = "english_memory.json"
        const val MAX_FILE_BYTES: Int = 512 * 1024
        private val JSON = Json { prettyPrint = true }
        private val LOCK = ReentrantLock()
    }
}
