package app.songyan.ime.settings.state

import app.songyan.ime.voice.VoiceModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.IOException

/** Why a voice model could not be downloaded; [reason] is already localized by the app module. */
class VoiceDownloadException(
    val reason: String?,
    cause: Throwable? = null,
) : IOException(reason, cause)

/** Process-scoped state of the offline voice model download, shared across Settings screens. */
sealed interface VoiceModelDownloadState {
    data object Idle : VoiceModelDownloadState

    data class Running(
        val transfer: TransferProgress? = null,
    ) : VoiceModelDownloadState

    data class Failed(
        val reason: String? = null,
        val retryable: Boolean = true,
    ) : VoiceModelDownloadState

    data class Succeeded(
        val model: VoiceModel,
    ) : VoiceModelDownloadState
}

/** Downloads the offline voice model. */
interface VoiceModelDownloadGateway {
    /** Process-scoped download state; retains terminal failures until retried or dismissed. */
    val state: StateFlow<VoiceModelDownloadState>
        get() = MutableStateFlow(VoiceModelDownloadState.Idle)

    /** Whether a download started earlier is still running; [download] then joins it. */
    val running: Boolean get() = state.value is VoiceModelDownloadState.Running

    /**
     * Downloads and installs the model. The work outlives the caller: leaving the page only stops
     * listening, and [onInstalled] still runs. Throws [VoiceDownloadException] on failure and a
     * cancellation after [cancel].
     */
    suspend fun download(
        onInstalled: suspend (VoiceModel) -> Unit,
        onProgress: (TransferProgress) -> Unit = {},
    ): VoiceModel

    fun retry() {}

    fun dismiss() {}

    fun cancel() {}
}

object VoiceModelDownloadHolder {
    @Volatile
    var current: VoiceModelDownloadGateway =
        object : VoiceModelDownloadGateway {
            override suspend fun download(
                onInstalled: suspend (VoiceModel) -> Unit,
                onProgress: (TransferProgress) -> Unit,
            ): VoiceModel = throw VoiceDownloadException(null)
        }
        private set

    fun install(gateway: VoiceModelDownloadGateway) {
        current = gateway
    }
}
