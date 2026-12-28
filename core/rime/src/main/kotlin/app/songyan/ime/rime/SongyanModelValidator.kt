package app.songyan.ime.rime

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

object SongyanModelValidator {
    private const val SYLM_MIN_HEADER_BYTES = 128
    private const val SYGR_HEADER_BYTES = 104
    private const val MAX_SYLM_FILE_BYTES = 512L * 1024L * 1024L
    private const val MAX_SYGR_FILE_BYTES = 512L * 1024L * 1024L
    private const val MAX_SYGR_ENTRIES = 50_000_000L
    private const val SYGR_BUCKET_BYTES = 65537L * 4L

    fun isValidModelFile(file: File): Boolean {
        if (!file.isFile || file.length() !in SYLM_MIN_HEADER_BYTES.toLong()..MAX_SYLM_FILE_BYTES) return false
        val header = readPrefix(file, SYLM_MIN_HEADER_BYTES) ?: return false
        if (header.size < SYLM_MIN_HEADER_BYTES || String(header, 0, 4, Charsets.US_ASCII) != "SYLM") return false
        val version = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getInt(4)
        return version == 1 || version == 2
    }

    /** Validates the 104-byte `SYGR` v1 header and all 5 N-gram / typo table bounds. */
    fun isValidSygrFile(file: File): Boolean {
        if (!file.isFile) return false
        val fileSize = file.length()
        if (fileSize < SYGR_HEADER_BYTES || fileSize > MAX_SYGR_FILE_BYTES) return false
        val hdr = readPrefix(file, SYGR_HEADER_BYTES) ?: return false
        if (hdr.size < SYGR_HEADER_BYTES) return false
        if (String(hdr, 0, 4, Charsets.US_ASCII) != "SYGR") return false

        val buf = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
        val version = buf.getInt(4)
        val maxOrder = buf.getInt(8)
        if (version != 1 || maxOrder != 4) return false

        val defaultLp = buf.getFloat(16)
        val rearPen = buf.getFloat(20)
        if (!defaultLp.isFinite() || defaultLp > 0f || defaultLp < -50f) return false
        if (!rearPen.isFinite() || rearPen < -20f || rearPen > 20f) return false

        for (i in 0 until 5) {
            val count = buf.getLong(24 + i * 8)
            val offset = buf.getLong(64 + i * 8)
            if (count < 0L || count > MAX_SYGR_ENTRIES) return false
            if (count == 0L) continue
            val entrySize = if (i < 3) 12L else 10L
            val tableBytes = SYGR_BUCKET_BYTES + count * entrySize
            if (offset < SYGR_HEADER_BYTES.toLong() || offset > fileSize || tableBytes > fileSize - offset) {
                return false
            }
        }
        return true
    }

    private fun readPrefix(
        file: File,
        maxBytes: Int,
    ): ByteArray? =
        try {
            FileInputStream(file).use { stream ->
                val out = ByteArray(maxBytes)
                var total = 0
                while (total < maxBytes) {
                    val read = stream.read(out, total, maxBytes - total)
                    if (read <= 0) break
                    total += read
                }
                if (total == maxBytes) out else out.copyOf(total)
            }
        } catch (_: IOException) {
            null
        }
}
