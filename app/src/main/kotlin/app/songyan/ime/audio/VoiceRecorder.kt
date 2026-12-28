package app.songyan.ime.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.coroutines.EmptyCoroutineContext

private const val TAG = "VoiceRecorder"

/** A chunk normally returns in tens of milliseconds; this only keeps a wedged device from hanging. */
private const val AWAIT_TIMEOUT_MS = 3_000L

/** One microphone per visible input method. Opening and draining it can block on audio services. */
class VoiceRecorder(
    private val context: Context,
    private val policy: VoiceRecordingPolicy = VoiceRecordingPolicy.DEFAULT,
) {
    private val lock = Any()
    private var take: Take? = null
    private var opening: Any? = null
    private var cleaned = false

    /** Whether audio is being captured right now. */
    val isRecording: Boolean
        get() = synchronized(lock) { take?.isCapturing == true }

    suspend fun start(onPcm: ((ByteArray) -> Unit)? = null): VoiceRecordingStart {
        val ticket = Any()
        synchronized(lock) {
            check(opening == null && take?.isCapturing != true) { "a voice take is already running" }
            take = null
            opening = ticket
        }
        try {
            return withContext(Dispatchers.IO) {
                if (!MicrophonePermission.isGranted(context)) {
                    return@withContext VoiceRecordingStart.Rejected(VoiceRecordingError.NO_PERMISSION)
                }
                if (!hasMicrophone()) {
                    return@withContext VoiceRecordingStart.Rejected(VoiceRecordingError.NO_MICROPHONE)
                }
                val mic =
                    openMicrophone() ?: return@withContext VoiceRecordingStart.Rejected(VoiceRecordingError.DEVICE_BUSY)
                var attached = false
                try {
                    ensureActive()
                    mic.record.startRecording()
                    if (mic.record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        synchronized(lock) {
                            ensureActive()
                            if (opening === ticket) {
                                take = Take(mic.record, mic.chunkBytes, onPcm).also { it.start() }
                                attached = true
                            }
                        }
                    }
                } catch (error: SecurityException) {
                    return@withContext VoiceRecordingStart.Rejected(VoiceRecordingError.NO_PERMISSION)
                } catch (error: IllegalStateException) {
                    ensureActive()
                    Log.w(TAG, "cannot start the microphone", error)
                } finally {
                    if (!attached) mic.record.release()
                }
                if (!attached) return@withContext VoiceRecordingStart.Rejected(VoiceRecordingError.DEVICE_BUSY)
                if (!cleaned) {
                    cleaned = true
                    VoiceTakeFiles.prune(File(context.cacheDir, VoiceTakeFiles.DIRECTORY))
                }
                VoiceRecordingStart.Started
            }
        } finally {
            synchronized(lock) { if (opening === ticket) opening = null }
        }
    }

    // Registration and failure share the same lock. A reader may fail before
    // start() returns, but no callback runs inside the recorder lock.
    internal fun monitorRecording(report: (VoiceRecordingError) -> Unit): VoiceRecordingError? =
        synchronized(lock) {
            val running = take ?: return@synchronized null
            running.onFailure = report
            running.failure
        }

    suspend fun stop(): VoiceRecordingOutcome {
        val running = synchronized(lock) { take.also { take = null } } ?: return VoiceRecordingOutcome.NotRecording
        running.requestStop()
        return withContext(Dispatchers.IO) { running.await() }
    }

    /** Never join an audio driver from a touch event. A late open belongs to the discarded ticket. */
    fun cancel() {
        val running =
            synchronized(lock) {
                opening = null
                take.also { take = null }
            }
        if (running?.isCapturing == true) running.requestStop()
    }

    /** The system's input device list; capture is refused before a device is even opened. */
    private fun hasMicrophone(): Boolean =
        runCatching {
            context.getSystemService(AudioManager::class.java)?.getDevices(AudioManager.GET_DEVICES_INPUTS)
        }.getOrNull()?.isNotEmpty() == true

    /**
     * Opens the microphone, or returns null when the system refuses it. The refusal is not
     * distinguishable from here (another capture holding the microphone looks the same), so the
     * caller reports it as [VoiceRecordingError.DEVICE_BUSY].
     *
     * The caller checks RECORD_AUDIO through [MicrophonePermission] before this runs; lint cannot
     * see through that helper, and a revocation in between arrives as a SecurityException below.
     */
    @SuppressLint("MissingPermission")
    private fun openMicrophone(): Microphone? {
        val format = policy.format
        val channelMask =
            when (format.channels) {
                1 -> AudioFormat.CHANNEL_IN_MONO
                2 -> AudioFormat.CHANNEL_IN_STEREO
                else -> return null
            }
        val minBufferBytes =
            AudioRecord.getMinBufferSize(format.sampleRateHz, channelMask, AudioFormat.ENCODING_PCM_16BIT)
        if (minBufferBytes <= 0) {
            Log.w(TAG, "the microphone cannot take ${format.sampleRateHz} Hz: $minBufferBytes")
            return null
        }
        // Keep hardware buffering independent of the frame cadence.
        val chunkBytes = format.byteRate / 50
        val record =
            try {
                AudioRecord
                    .Builder()
                    .setAudioSource(MediaRecorder.AudioSource.MIC)
                    .setAudioFormat(
                        AudioFormat
                            .Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(format.sampleRateHz)
                            .setChannelMask(channelMask)
                            .build(),
                    ).setBufferSizeInBytes(maxOf(minBufferBytes, chunkBytes * 2))
                    .build()
            } catch (error: Exception) {
                Log.w(TAG, "cannot open the microphone", error)
                return null
            }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return null
        }
        return Microphone(record, chunkBytes)
    }

    private class Microphone(
        val record: AudioRecord,
        val chunkBytes: Int,
    )

    /** Deliver audio independently of the time taken by the recognizer. */
    private inner class Take(
        private val record: AudioRecord,
        private val chunkBytes: Int,
        private val onPcm: ((ByteArray) -> Unit)?,
    ) : Thread("songyan-voice-take") {
        @Volatile
        private var stopRequested = false

        @Volatile
        private var capturing = true

        @Volatile
        private var outcome: VoiceRecordingOutcome? = null

        var onFailure: ((VoiceRecordingError) -> Unit)? = null
        val failure: VoiceRecordingError? get() = (outcome as? VoiceRecordingOutcome.Failed)?.error

        val isCapturing: Boolean get() = capturing

        /**
         * Asks the capture to end. Stopping the record is what releases the thread's blocking read;
         * the flag alone would only be seen after the next chunk.
         */
        fun requestStop() {
            stopRequested = true
            Dispatchers.IO.dispatch(EmptyCoroutineContext) { runCatching { record.stop() } }
        }

        /** Waits for the capture thread and reports what it produced. */
        fun await(): VoiceRecordingOutcome {
            join(AWAIT_TIMEOUT_MS)
            return outcome ?: VoiceRecordingOutcome.Failed(VoiceRecordingError.RECORDING_FAILED)
        }

        override fun run() {
            var dataBytes = 0L
            var end = VoiceTakeEnd.STOPPED_BY_CALLER
            try {
                val output = if (onPcm == null) WavFile.Take(policy.format) else null
                val buffer = ByteArray(chunkBytes)
                val maxDataBytes = policy.maxDataBytes
                while (!stopRequested) {
                    val remaining = maxDataBytes - dataBytes
                    if (remaining <= 0) {
                        end = VoiceTakeEnd.REACHED_LIMIT
                        break
                    }
                    val requested = minOf(buffer.size.toLong(), remaining).toInt()
                    val read = record.read(buffer, 0, requested, AudioRecord.READ_BLOCKING)
                    if (read > 0) {
                        if (output != null) {
                            output.append(buffer, read)
                        } else {
                            onPcm?.invoke(buffer.copyOf(read))
                        }
                        dataBytes += read
                    } else if (read != 0 && !stopRequested) {
                        // A record stopped by requestStop also returns an error; only one seen
                        // while the take is still meant to run is real.
                        throw IOException("reading the microphone failed: $read")
                    }
                }
                val frames = dataBytes / policy.format.blockAlign
                outcome =
                    if (output != null) {
                        VoiceRecordingOutcome.Recorded(
                            VoiceClip(
                                wav = output.finish(),
                                format = policy.format,
                                frames = frames,
                                durationMs = frames * 1_000 / policy.format.sampleRateHz,
                                end = end,
                            ),
                        )
                    } else {
                        VoiceRecordingOutcome.Streamed
                    }
            } catch (error: Throwable) {
                val reason =
                    if (error is SecurityException) {
                        VoiceRecordingError.NO_PERMISSION
                    } else {
                        VoiceRecordingError.RECORDING_FAILED
                    }
                val report =
                    synchronized(lock) {
                        outcome = VoiceRecordingOutcome.Failed(reason)
                        capturing = false
                        onFailure
                    }
                report?.invoke(reason)
                Log.w(TAG, "voice take failed", error)
            } finally {
                capturing = false
                runCatching { record.stop() }
                record.release()
            }
        }
    }
}
