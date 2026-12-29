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
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.util.function.BooleanSupplier
import java.util.function.IntPredicate

/** Typed ASR runtime error codes matching native SYM_* status values. */
enum class AsrErrorCode(
    val code: Int,
) {
    SYM_INVALID(-1),
    SYM_IO(-2),
    SYM_FORMAT(-3),
    SYM_LIMIT(-4),
    SYM_NO_AUDIO(-5),
    SYM_MEMORY(-6),
    SYM_CANCELLED(-7),
    ;

    companion object {
        fun fromCode(code: Int): AsrErrorCode = entries.firstOrNull { it.code == code } ?: SYM_INVALID
    }
}

/** Raised when on-device speech recognition fails with a native SYM_* status code. */
class VoiceRecognitionException(
    val error: AsrErrorCode,
    message: String? = null,
) : IOException(message ?: error.name)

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
        val status = IntArray(1)
        val handle = VoiceNative.open(folder.path, model.hasPolish, spaced = false, status = status)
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
            val openStatus = IntArray(1)
            val (folder, handle) =
                access.withLock {
                    val folder = models.current() ?: throw VoiceRecognitionException(AsrErrorCode.SYM_IO)
                    val installed = models.describe(folder)
                    val usePolish = choice.polish && installed.hasPolish
                    folder to
                        VoiceNative.open(
                            folder.path,
                            usePolish,
                            choice.spaced,
                            onAlternatives != null,
                            openStatus,
                        )
                }
            if (handle == 0L) throw VoiceRecognitionException(AsrErrorCode.fromCode(openStatus[0]))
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
                    val appendStatus = VoiceNative.append(handle, packet, cancelled)
                    if (appendStatus != 0) {
                        ensureActive()
                        throw VoiceRecognitionException(AsrErrorCode.fromCode(appendStatus))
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
                val finishStatus = IntArray(1)
                val result = VoiceNative.finish(handle, cancelled, finishStatus)
                ensureActive()
                if (result == null) {
                    throw VoiceRecognitionException(AsrErrorCode.fromCode(finishStatus[0]))
                }
                if (access.withLock { models.current() != folder }) {
                    throw VoiceRecognitionException(AsrErrorCode.SYM_IO)
                }
                val text = result.decodeToString(throwOnInvalidSequence = true).trim()
                if (onAlternatives != null && text.isNotEmpty()) {
                    // Native ranges must refer to the final visible string, including number formatting.
                    VoiceNative.review(handle, text.encodeToByteArray())?.let {
                        onAlternatives(present(it.decodeToString(), text, choice.spaced))
                    }
                }
                text
            } finally {
                VoiceNative.close(handle)
            }
        }

    /** The recognizer offers words as it heard them. Show each one as it would read in this sentence. */
    private fun present(
        alternatives: String,
        text: String,
        spaced: Boolean,
    ): String {
        val entries = JSONArray(alternatives)
        for (index in 0 until entries.length()) {
            val entry = entries.getJSONObject(index)
            val shown =
                replacementInSentence(
                    text,
                    entry.getInt("start"),
                    entry.getInt("end"),
                    entry.getString("replacement"),
                ) {
                    VoiceNative.format(it.encodeToByteArray(), spaced)?.decodeToString() ?: it
                }
            entry.put("replacement", shown)
        }
        return entries.toString()
    }
}

internal fun replacementInSentence(
    text: String,
    start: Int,
    end: Int,
    replacement: String,
    format: (String) -> String,
): String {
    if (replacement.none { it.code < 0x80 } || start !in 0 until end || end > text.length) return replacement
    val before = text.substring(0, start)
    val after = text.substring(end)
    val shown = format(before + replacement + after)
    if (shown.length <= before.length + after.length || !shown.startsWith(before) || !shown.endsWith(after)) {
        return replacement
    }
    return shown.substring(before.length, shown.length - after.length).trim().ifEmpty { replacement }
}

internal object VoiceNative {
    init {
        System.loadLibrary("songyan_voice")
    }

    external fun open(
        folder: String,
        polish: Boolean,
        spaced: Boolean,
        review: Boolean = false,
        status: IntArray? = null,
    ): Long

    /** The display form used for drafts and final text, for wording that comes from elsewhere. */
    external fun format(
        text: ByteArray,
        spaced: Boolean,
    ): ByteArray?

    external fun review(
        handle: Long,
        text: ByteArray,
    ): ByteArray?

    external fun close(handle: Long)

    external fun append(
        handle: Long,
        packet: ByteArray,
        cancelled: BooleanSupplier,
    ): Int

    external fun preview(
        handle: Long,
        stopped: IntPredicate,
    ): ByteArray?

    external fun finish(
        handle: Long,
        cancelled: BooleanSupplier,
        status: IntArray? = null,
    ): ByteArray?
}
