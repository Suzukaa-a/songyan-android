package app.songyan.ime.settings.state

import app.songyan.ime.voice.VoiceModel
import java.io.IOException

/** Why a voice model could not be downloaded; [reason] is already localized by the app module. */
class VoiceDownloadException(
    val reason: String?,
    cause: Throwable? = null,
) : IOException(reason, cause)

/** Whether a running download should activate offline recognition once installed. */
data class VoiceDownloadIntent(
    val use: Boolean = false,
    val replace: Boolean = false,
)

/** Downloads the offline voice model. */
interface VoiceModelDownloadGateway {
    /** Whether a download started earlier is still running; [download] then joins it. */
    val running: Boolean get() = false

    /** The activation intent saved when the active download started, if any. */
    val pendingIntent: VoiceDownloadIntent? get() = null

    /** Whether RECORD_AUDIO is currently granted; checked when activating after a background download. */
    val hasMicrophonePermission: Boolean get() = true

    /**
     * Downloads and installs the model. The work outlives the caller: leaving the page only stops
     * listening, and [onInstalled] still runs. Throws [VoiceDownloadException] on failure and a
     * cancellation after [cancel].
     */
    suspend fun download(
        onInstalled: suspend (VoiceModel) -> Unit,
        onProgress: (TransferProgress) -> Unit,
        intent: VoiceDownloadIntent = VoiceDownloadIntent(),
    ): VoiceModel

    fun cancel() {}
}

object VoiceModelDownloadHolder {
    @Volatile
    var current: VoiceModelDownloadGateway =
        object : VoiceModelDownloadGateway {
            override suspend fun download(
                onInstalled: suspend (VoiceModel) -> Unit,
                onProgress: (TransferProgress) -> Unit,
                intent: VoiceDownloadIntent,
            ): VoiceModel = throw VoiceDownloadException(null)
        }
        private set

    fun install(gateway: VoiceModelDownloadGateway) {
        current = gateway
    }
}
