package app.songyan.ime.packages

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Actionable failure outcome mapped from the native `rb_lm_last_model_status()` /
 * `rb_lm_last_grammar_status()` codes:
 * - `0`: loaded (no failure, represented by `null`)
 * - `2`: damaged or incompatible -> [DAMAGED] (get the model again)
 * - `1` (unreadable) and `3` (out of memory) -> [RETRYABLE] (try again)
 */
@Serializable
enum class ModelLoadFailure {
    @SerialName("damaged")
    DAMAGED,

    @SerialName("retryable")
    RETRYABLE,
    ;

    companion object {
        fun fromNativeCode(code: Int): ModelLoadFailure? =
            when (code) {
                0 -> null
                2 -> DAMAGED
                else -> RETRYABLE
            }
    }
}

/** One model load failure, bound to the stored file name it belongs to. */
@Serializable
data class ModelFailureEntry(
    @SerialName("file") val file: String,
    @SerialName("outcome") val outcome: ModelLoadFailure,
)

/**
 * Cross-process receipt persisted atomically by the IME process when a language model (`.sylm`)
 * or grammar model (`.sygr`) fails to load. Language and grammar statuses are stored separately
 * with the file they belong to so switching to a scheme that uses neither leaves the warning
 * intact, while a successful load, replacement, or removal of that file clears its slot.
 */
@Serializable
data class ModelRuntimeReceipt(
    @SerialName("neural") val neural: ModelFailureEntry? = null,
    @SerialName("grammar") val grammar: ModelFailureEntry? = null,
) {
    val isEmpty: Boolean
        get() = neural == null && grammar == null

    fun encode(): String = json.encodeToString(this)

    companion object {
        private val json =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = false
            }

        fun decode(text: String?): ModelRuntimeReceipt? {
            if (text.isNullOrBlank()) return null
            return try {
                json.decodeFromString<ModelRuntimeReceipt>(text)
            } catch (_: Exception) {
                null
            }
        }
    }
}
