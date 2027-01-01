package app.songyan.ime.candidate

import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Strict JSON discipline shared by the candidate-area, skin and appearance documents.
 *
 * Error text for the user is assembled by the UI layer from [CandidateBarError.reason] and
 * [CandidateBarError.path]; models carry no user-facing copy.
 */
object StrictJson {
    /** Decoding refuses unknown keys, coercion and explicit nulls (the shape of Swift's encodeIfPresent). */
    val decoder: Json =
        Json {
            ignoreUnknownKeys = false
            coerceInputValues = false
            isLenient = false
            explicitNulls = false
            encodeDefaults = true
        }

    /** Encoding writes every default (Swift Codable always encodes stored properties) so exports stay field-complete. */
    val encoder: Json =
        Json {
            explicitNulls = false
            encodeDefaults = true
            prettyPrint = true
        }

    /**
     * Rejects every key that [allowed] does not list for [path], descending into nested objects.
     * [path] uses the dollar-prefixed notation of the file format ("\$", "\$.collapsed", ...).
     */
    fun rejectUnknownFields(
        node: JsonObject,
        path: String,
        allowed: (String) -> Set<String>,
        onUnknown: (String) -> Nothing,
    ) {
        val permitted = allowed(path)
        for ((key, value) in node) {
            if (key !in permitted) onUnknown(path + "." + key)
            if (value is JsonObject) rejectUnknownFields(value, path + "." + key, allowed, onUnknown)
        }
    }

    /** The wire form of a struct-default document, minus [excludedKeys] that a document must supply. */
    fun <T> defaultWireForm(
        serializer: SerializationStrategy<T>,
        defaultValue: T,
        excludedKeys: Set<String> = setOf("id", "name"),
    ): JsonObject {
        val full = encoder.encodeToJsonElement(serializer, defaultValue).jsonObject
        return buildJsonObject {
            for ((key, value) in full) {
                if (key in excludedKeys) continue
                put(key, value)
            }
        }
    }

    /** Input overrides defaults field by field; nested objects merge recursively, exactly as the iOS reader does. */
    fun mergeIntoDefaults(
        input: JsonObject,
        base: JsonObject,
    ): JsonObject =
        buildJsonObject {
            for ((key, value) in base) put(key, input[key] ?: value)
            for ((key, value) in input) {
                val baseValue = base[key]
                if (value is JsonObject && baseValue is JsonObject) {
                    put(key, mergeIntoDefaults(value, baseValue))
                } else {
                    put(key, value)
                }
            }
        }
}
