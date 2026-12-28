package app.songyan.ime.voice

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.function.BooleanSupplier
import java.util.function.IntPredicate

object DeviceSpeech {
    private val access = Mutex()

    private fun models(context: Context) = VoiceModels(context.noBackupFilesDir.resolve("voice"))

    suspend fun installed(context: Context): VoiceModel? =
        withContext(Dispatchers.IO) {
            val models = models(context)
            models.current()?.let(models::describe)
        }

    suspend fun license(context: Context): String? =
        withContext(Dispatchers.IO) {
            // A replacement can retire the model directory between the two reads.
            access.withLock { models(context).license() }
        }

    suspend fun install(
        context: Context,
        uri: Uri,
    ): VoiceModel =
        withContext(Dispatchers.IO) {
            access.withLock {
                val stream =
                    context.contentResolver.openInputStream(uri) ?: throw IOException("Cannot open voice package")
                stream.use {
                    models(context).install(it) { folder, model -> opens(folder, model).also { ensureActive() } }
                }
            }
        }

    /** Installs an already-staged directory of voice model files after native validation. */
    suspend fun installDirectory(
        context: Context,
        populate: (File) -> Unit,
    ): VoiceModel =
        withContext(Dispatchers.IO) {
            access.withLock {
                models(context).installDirectory(
                    populate = populate,
                    validate = { folder, model -> opens(folder, model).also { ensureActive() } },
                )
            }
        }

    private fun opens(
        folder: File,
        model: VoiceModel,
    ): Boolean {
        val handle = VoiceNative.open(folder.path, model.hasPolish)
        if (handle != 0L) VoiceNative.close(handle)
        return handle != 0L
    }

    suspend fun remove(context: Context) =
        withContext(Dispatchers.IO) {
            access.withLock { models(context).remove() }
        }

    suspend fun transcribe(
        context: Context,
        choice: VoiceChoice,
        audio: Flow<ByteArray>,
        previewActive: () -> Boolean = { true },
        receivedBytes: () -> Int = { 0 },
        onAlternatives: ((String) -> Unit)? = null,
        onPreview: (suspend (String) -> Unit)? = null,
    ): String? =
        withContext(Dispatchers.IO) {
            // Each press owns one mapping. Never hold the import lock
            // while the user is speaking or transfer ownership across
            // a cancellable suspension point.
            val models = models(context)
            val (folder, handle) =
                access.withLock {
                    val folder = models.current() ?: return@withContext null
                    val installed = models.describe(folder)
                    if (choice.polish && !installed.hasPolish) return@withContext null
                    folder to
                        VoiceNative.open(folder.path, choice.polish, onAlternatives != null)
                }
            if (handle == 0L) return@withContext null
            try {
                ensureActive()
                val take = coroutineContext.job
                val cancelled = BooleanSupplier { !take.isActive }
                // Only a confirmed clause may finish after release. Cancelling the take always wins.
                val skipPreview =
                    IntPredicate { minimum ->
                        !take.isActive || (!previewActive() && (minimum <= 0 || receivedBytes() < minimum * 2L))
                    }
                var consumedBytes = 0
                audio.collect { packet ->
                    ensureActive()
                    if (!VoiceNative.append(handle, packet, cancelled)) {
                        ensureActive()
                        throw IOException("Could not process recorded audio")
                    }
                    consumedBytes += packet.size
                    // Catch up after a slow phrase before starting another preview.
                    // New microphone packets must not cancel a preview already in progress.
                    if (onPreview != null && previewActive() && consumedBytes >= receivedBytes()) {
                        val draft = VoiceNative.preview(handle, skipPreview)
                        if (draft != null && !skipPreview.test(0)) onPreview(draft.decodeToString())
                    }
                }
                ensureActive()
                val result = VoiceNative.finish(handle, cancelled)
                ensureActive()
                if (result == null || access.withLock { models.current() != folder }) return@withContext null
                val text = result.decodeToString(throwOnInvalidSequence = true).trim()
                if (onAlternatives != null && text.isNotEmpty()) {
                    // Native ranges must refer to the final visible string, including number formatting.
                    VoiceNative.review(handle, text.encodeToByteArray())?.let { onAlternatives(it.decodeToString()) }
                }
                text
            } finally {
                VoiceNative.close(handle)
            }
        }
}

internal object VoiceNative {
    init {
        System.loadLibrary("songyan_voice")
    }

    external fun open(
        folder: String,
        polish: Boolean,
        review: Boolean = false,
    ): Long

    external fun review(
        handle: Long,
        text: ByteArray,
    ): ByteArray?

    external fun close(handle: Long)

    external fun append(
        handle: Long,
        packet: ByteArray,
        cancelled: BooleanSupplier,
    ): Boolean

    external fun preview(
        handle: Long,
        stopped: IntPredicate,
    ): ByteArray?

    external fun finish(
        handle: Long,
        cancelled: BooleanSupplier,
    ): ByteArray?
}
