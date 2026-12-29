package app.songyan.ime.packages

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Structured load outcome reported by the native `songyan-lm` runtime for `.sylm` language models
 * and `.sygr` grammar models. Codes match `sylm_load_status_t` in `songyan_lm.h`.
 */
enum class ModelLoadStatus(
    val code: Int,
) {
    OK(0),
    NOT_CONFIGURED(1),
    FILE_NOT_FOUND(2),
    IO_OR_MMAP_FAILED(3),
    INVALID_HEADER_OR_CORRUPT(4),
    UNSUPPORTED_VERSION(5),
    OUT_OF_MEMORY(6),
    ;

    val isFailure: Boolean
        get() = this != OK && this != NOT_CONFIGURED

    companion object {
        fun fromCode(code: Int): ModelLoadStatus = entries.firstOrNull { it.code == code } ?: IO_OR_MMAP_FAILED
    }
}

/**
 * Cross-process receipt persisted atomically by the IME process after attempting to load the
 * configured neural language model and/or Songyan grammar model, and read by Settings to surface
 * degraded runtime state and reason-specific recovery actions.
 */
@Serializable
data class ModelRuntimeReceipt(
    @SerialName("schemaId") val schemaId: String = "",
    @SerialName("neuralModelName") val neuralModelName: String? = null,
    @SerialName("neuralStatusCode") val neuralStatusCode: Int = ModelLoadStatus.NOT_CONFIGURED.code,
    @SerialName("grammarModelName") val grammarModelName: String? = null,
    @SerialName("grammarStatusCode") val grammarStatusCode: Int = ModelLoadStatus.NOT_CONFIGURED.code,
    @SerialName("updatedAtEpochMs") val updatedAtEpochMs: Long = 0L,
) {
    val neuralStatus: ModelLoadStatus
        get() = ModelLoadStatus.fromCode(neuralStatusCode)

    val grammarStatus: ModelLoadStatus
        get() = ModelLoadStatus.fromCode(grammarStatusCode)

    /** Most actionable non-OK failure across neural and grammar models, or null when healthy. */
    val primaryFailureStatus: ModelLoadStatus?
        get() =
            when {
                neuralStatus.isFailure -> neuralStatus
                grammarStatus.isFailure -> grammarStatus
                else -> null
            }

    fun encode(): String = json.encodeToString(this)

    companion object {
        private val json =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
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
