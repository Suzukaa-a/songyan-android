package app.songyan.ime.audio

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Keep one bounded take in memory. Scripts and the offline recognizer share its WAV bytes. */
object WavFile {
    /** Bytes the header takes before the first PCM byte. */
    const val HEADER_BYTES = 44

    private const val TAG_RIFF = "RIFF"
    private const val TAG_WAVE = "WAVE"
    private const val TAG_FMT = "fmt "
    private const val TAG_DATA = "data"
    private const val FORMAT_PCM = 1
    private const val FMT_CHUNK_BYTES = 16
    private const val RIFF_CHUNK_OVERHEAD = 36

    fun header(
        format: WavFormat,
        dataBytes: Int = 0,
    ): ByteArray {
        val bytes = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        bytes.put(TAG_RIFF.toByteArray(Charsets.US_ASCII))
        bytes.putInt(RIFF_CHUNK_OVERHEAD + dataBytes)
        bytes.put(TAG_WAVE.toByteArray(Charsets.US_ASCII))
        bytes.put(TAG_FMT.toByteArray(Charsets.US_ASCII))
        bytes.putInt(FMT_CHUNK_BYTES)
        bytes.putShort(FORMAT_PCM.toShort())
        bytes.putShort(format.channels.toShort())
        bytes.putInt(format.sampleRateHz)
        bytes.putInt(format.byteRate)
        bytes.putShort(format.blockAlign.toShort())
        bytes.putShort(format.bitsPerSample.toShort())
        bytes.put(TAG_DATA.toByteArray(Charsets.US_ASCII))
        bytes.putInt(dataBytes)
        return bytes.array()
    }

    internal class Take(
        private val format: WavFormat,
    ) {
        private val data =
            ByteArrayOutputStream(
                format.byteRate + HEADER_BYTES,
            ).apply { write(ByteArray(HEADER_BYTES)) }

        fun append(
            bytes: ByteArray,
            count: Int,
        ) {
            data.write(bytes, 0, count)
        }

        fun finish(): ByteArray = data.toByteArray().also { header(format, it.size - HEADER_BYTES).copyInto(it) }
    }
}
