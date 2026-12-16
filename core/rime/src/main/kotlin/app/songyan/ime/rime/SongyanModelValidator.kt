package app.songyan.ime.rime

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/** Binary format family of a SongyanLM neural model file. */
enum class SongyanModelKind(
    val magic: String,
) {
    LEGACY_V9("SYLM"),
    V10_BASE("SYBS"),
    V10_PACK("SYPK"),
    V10_ASR("SYAS"),
    ;

    companion object {
        fun fromMagic(magic: String): SongyanModelKind? = entries.firstOrNull { it.magic == magic }
    }
}

/** Validated header metadata read from a `.sylm`, `.sybase`, `.sypack`, or `.syasr` file. */
data class SongyanModelHeaderInfo(
    val kind: SongyanModelKind,
    val formatVersion: Int,
    val fileSize: Long,
    val declaredFileSize: Long,
    val vocabSize: Int,
    val dModel: Int,
    val nLayers: Int,
    val qatBits: Int,
    val tier: String? = null,
    val packName: String? = null,
    val embeddedPacks: List<String> = emptyList(),
    val archHashHex: String? = null,
    val capabilities: Int = 0,
    val estActiveRamBytes: Long = 0L,
)

/** A validated `.sypack` file matched by `base_arch_hash` to an active `.sybase` base model. */
data class DiscoveredLanguagePack(
    val packName: String,
    val file: File,
    val info: SongyanModelHeaderInfo,
)

/**
 * Header-only validation and inspection for SongyanLM (`SYLM` v1/v2, `SYBS`, `SYPK`, `SYAS`)
 * and Songyan Grammar (`SYGR` v1) binary files. Matches the iOS `SongyanLMRuntime` and C++20
 * `songyan_omni_v10.cpp` header CRC32 and structural bounds checks without mapping model weights.
 */
object SongyanModelValidator {
    private const val SYBASE_HEADER_BYTES = 320
    private const val SYPACK_HEADER_BYTES = 256
    private const val SYASR_HEADER_BYTES = 256
    private const val SYLM_MIN_HEADER_BYTES = 128
    private const val SYGR_HEADER_BYTES = 104
    private const val MAX_LEGACY_FILE_BYTES = 512L * 1024L * 1024L
    private const val MAX_V10_FILE_BYTES = 2L * 1024L * 1024L * 1024L
    private const val MAX_SYGR_FILE_BYTES = 512L * 1024L * 1024L
    private const val MAX_SYGR_ENTRIES = 50_000_000L
    private const val SYGR_BUCKET_BYTES = 65537L * 4L
    private const val V10_VOCAB_SIZE = 24_576

    /** Inspects the binary header of a `.sylm`, `.sybase`, `.sypack`, or `.syasr` file. */
    fun inspect(file: File): SongyanModelHeaderInfo? {
        if (!file.isFile) return null
        val fileSize = file.length()
        if (fileSize < SYLM_MIN_HEADER_BYTES || fileSize > MAX_V10_FILE_BYTES) return null
        val header = readPrefix(file, SYBASE_HEADER_BYTES) ?: return null
        if (header.size < 16) return null

        val magic = String(header, 0, 4, Charsets.US_ASCII)
        return when (magic) {
            "SYLM" -> parseLegacySylm(header, fileSize)
            "SYBS" -> parseSybase(header, fileSize)
            "SYPK" -> parseSypack(header, fileSize)
            "SYAS" -> parseSyasr(header, fileSize)
            else -> null
        }
    }

    /**
     * Validates a loadable IME base model file: accepts legacy `.sylm` (`SYLM` v1/v2) and
     * SongyanOmni v10 `.sybase` (`SYBS` v1), while rejecting `.sypack`, `.syasr`, and damaged files.
     */
    fun isValidModelFile(file: File): Boolean {
        val kind = inspect(file)?.kind ?: return false
        return kind == SongyanModelKind.LEGACY_V9 || kind == SongyanModelKind.V10_BASE
    }

    /** Validates a SongyanOmni v10 `.sybase` (`SYBS` v1) base model file. */
    fun isValidBaseModelFile(file: File): Boolean = inspect(file)?.kind == SongyanModelKind.V10_BASE

    /** Validates a SongyanOmni v10 `.sypack` (`SYPK` v1) modular language pack file. */
    fun isValidPackFile(file: File): Boolean = inspect(file)?.kind == SongyanModelKind.V10_PACK

    /** Validates a SongyanOmni v10 `.syasr` (`SYAS` v1) speech module file. */
    fun isValidAsrFile(file: File): Boolean = inspect(file)?.kind == SongyanModelKind.V10_ASR

    /** Canonical file extension for a validated model kind. */
    fun fileExtension(kind: SongyanModelKind): String =
        when (kind) {
            SongyanModelKind.LEGACY_V9 -> "sylm"
            SongyanModelKind.V10_BASE -> "sybase"
            SongyanModelKind.V10_PACK -> "sypack"
            SongyanModelKind.V10_ASR -> "syasr"
        }

    /**
     * Discovers valid `.sypack` / `.sylp` modular language packs in [directories] whose
     * `base_arch_hash` matches the v10 `.sybase` file at [baseModelFile]. Returns an empty list
     * for legacy v9 `.sylm` models or unreadable directories (fail-closed). Earlier directories win
     * when the same `packName` appears in more than one directory.
     */
    fun discoverCompatibleLanguagePacks(
        baseModelFile: File,
        directories: List<File>,
    ): List<DiscoveredLanguagePack> {
        val baseInfo = inspect(baseModelFile) ?: return emptyList()
        if (baseInfo.kind != SongyanModelKind.V10_BASE) return emptyList()
        val expectedHash = baseInfo.archHashHex?.takeIf { it.isNotEmpty() } ?: return emptyList()

        val seenDirs = HashSet<String>()
        val seenPacks = HashSet<String>()
        val discovered = ArrayList<DiscoveredLanguagePack>()

        for (dir in directories) {
            val canonicalPath =
                try {
                    dir.canonicalPath
                } catch (_: IOException) {
                    dir.absolutePath
                }
            if (!seenDirs.add(canonicalPath) || !dir.isDirectory) continue
            val entries = dir.listFiles().orEmpty().sortedBy { it.name }
            for (entry in entries) {
                if (!entry.isFile || entry.name.startsWith(".")) continue
                val ext = entry.extension.lowercase()
                if (ext != "sypack" && ext != "sylp") continue
                val packInfo = inspect(entry) ?: continue
                if (packInfo.kind != SongyanModelKind.V10_PACK) continue
                val packName = packInfo.packName?.takeIf { it.isNotEmpty() } ?: continue
                if (packInfo.archHashHex != expectedHash) continue
                if (seenPacks.add(packName)) {
                    discovered.add(DiscoveredLanguagePack(packName, entry, packInfo))
                }
            }
        }
        return discovered
    }

    /** Default schema-aware v10 MoE pack routing list, matching `songyan_lm_rime.cc`. */
    fun defaultAllowedPacksForSchema(schemaId: String): List<String> {
        val lower = schemaId.lowercase()
        if (lower.contains("jyut") || lower.contains("canto") || containsAsciiToken(lower, "yue")) {
            return listOf("cmn", "en", "yue")
        }
        if (lower.contains("kagiroi") ||
            lower.contains("japan") ||
            lower.contains("romaji") ||
            lower.contains("kana") ||
            containsAsciiToken(lower, "ja")
        ) {
            return listOf("cmn", "en", "ja")
        }
        return listOf("cmn", "en")
    }

    private fun containsAsciiToken(
        haystack: String,
        token: String,
    ): Boolean {
        if (token.isEmpty() || haystack.length < token.length) return false
        var pos = haystack.indexOf(token)
        while (pos >= 0) {
            val leftOk = pos == 0 || !haystack[pos - 1].isLetterOrDigit()
            val rightIdx = pos + token.length
            val rightOk = rightIdx == haystack.length || !haystack[rightIdx].isLetterOrDigit()
            if (leftOk && rightOk) return true
            pos = haystack.indexOf(token, pos + 1)
        }
        return false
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

    private fun parseLegacySylm(
        hdr: ByteArray,
        fileSize: Long,
    ): SongyanModelHeaderInfo? {
        if (fileSize > MAX_LEGACY_FILE_BYTES || hdr.size < SYLM_MIN_HEADER_BYTES) return null
        val buf = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
        val version = buf.getInt(4)
        if (version != 1 && version != 2) return null
        val vocabSize = buf.getInt(8)
        val dModel = buf.getInt(12)
        val nLayers = buf.getInt(16)
        val flags = buf.getInt(36)
        val qatBits = if ((flags and (1 shl 3)) != 0) 4 else 8
        return SongyanModelHeaderInfo(
            kind = SongyanModelKind.LEGACY_V9,
            formatVersion = version,
            fileSize = fileSize,
            declaredFileSize = fileSize,
            vocabSize = vocabSize,
            dModel = dModel,
            nLayers = nLayers,
            qatBits = qatBits,
            tier = "v9",
        )
    }

    private fun parseSybase(
        hdr: ByteArray,
        fileSize: Long,
    ): SongyanModelHeaderInfo? {
        if (hdr.size < SYBASE_HEADER_BYTES) return null
        val buf = ByteBuffer.wrap(hdr, 0, SYBASE_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val version = buf.getInt(4)
        val headerSize = buf.getInt(8)
        if (version != 1 || headerSize != SYBASE_HEADER_BYTES) return null
        if (!verifyHeaderCrc32(hdr, SYBASE_HEADER_BYTES)) return null

        val declaredSize = buf.getLong(16)
        if (declaredSize < SYBASE_HEADER_BYTES.toLong() || declaredSize > fileSize) return null

        val vocabSize = buf.getInt(96)
        val dModel = buf.getInt(100)
        val nLayers = buf.getInt(104)
        val nHeads = buf.getInt(108)
        val nKvHeads = buf.getInt(112)
        val headDim = buf.getInt(116)
        val sharedFfnDim = buf.getInt(120)
        val packFfnDim = buf.getInt(124)
        val maxSeqLen = buf.getInt(128)
        val mhcStreams = buf.getInt(132)
        val qatBits = buf.getInt(148)
        val numEmbeddedPacks = buf.getInt(192)
        val tokOffset = buf.getLong(200)
        val tokSize = buf.getLong(208)
        val tensorDirOffset = buf.getLong(216)
        val tensorDirBytes = buf.getLong(224)

        if (vocabSize != V10_VOCAB_SIZE ||
            dModel <= 0 ||
            nLayers <= 0 ||
            nHeads <= 0 ||
            nKvHeads <= 0 ||
            headDim <= 0 ||
            headDim % 2 != 0 ||
            nHeads.toLong() * headDim.toLong() != dModel.toLong() ||
            nHeads % nKvHeads != 0 ||
            sharedFfnDim <= 0 ||
            sharedFfnDim % 32 != 0 ||
            packFfnDim <= 0 ||
            packFfnDim % 32 != 0 ||
            maxSeqLen <= 0 ||
            mhcStreams <= 0 ||
            numEmbeddedPacks < 0 ||
            numEmbeddedPacks > 4
        ) {
            return null
        }

        if (!regionWithinBounds(tokOffset, tokSize, SYBASE_HEADER_BYTES.toLong(), declaredSize) ||
            !regionWithinBounds(tensorDirOffset, tensorDirBytes, SYBASE_HEADER_BYTES.toLong(), declaredSize)
        ) {
            return null
        }

        val tier = readCString(hdr, 232, 16).ifEmpty { null }
        val embedded =
            buildList(numEmbeddedPacks) {
                for (i in 0 until numEmbeddedPacks) {
                    val name = readCString(hdr, 248 + i * 12, 12)
                    if (name.isNotEmpty()) add(name)
                }
            }
        val archHashHex = hexString(hdr, 32, 32)
        return SongyanModelHeaderInfo(
            kind = SongyanModelKind.V10_BASE,
            formatVersion = version,
            fileSize = fileSize,
            declaredFileSize = declaredSize,
            vocabSize = vocabSize,
            dModel = dModel,
            nLayers = nLayers,
            qatBits = qatBits,
            tier = tier,
            embeddedPacks = embedded,
            archHashHex = archHashHex,
        )
    }

    private fun parseSypack(
        hdr: ByteArray,
        fileSize: Long,
    ): SongyanModelHeaderInfo? {
        if (hdr.size < SYPACK_HEADER_BYTES) return null
        val buf = ByteBuffer.wrap(hdr, 0, SYPACK_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val version = buf.getInt(4)
        val headerSize = buf.getInt(8)
        if (version != 1 || headerSize != SYPACK_HEADER_BYTES) return null
        if (!verifyHeaderCrc32(hdr, SYPACK_HEADER_BYTES)) return null

        val declaredSize = buf.getLong(16)
        if (declaredSize < SYPACK_HEADER_BYTES.toLong() || declaredSize > fileSize) return null

        val packName = readCString(hdr, 96, 32)
        val dModel = buf.getInt(128)
        val nLayers = buf.getInt(132)
        val packFfnDim = buf.getInt(136)
        val qatBits = buf.getInt(144)
        val tensorDirOffset = buf.getLong(176)
        val tensorDirBytes = buf.getLong(184)

        if (packName.isEmpty() ||
            dModel <= 0 ||
            nLayers <= 0 ||
            packFfnDim <= 0 ||
            packFfnDim % 32 != 0 ||
            !regionWithinBounds(tensorDirOffset, tensorDirBytes, SYPACK_HEADER_BYTES.toLong(), declaredSize)
        ) {
            return null
        }

        return SongyanModelHeaderInfo(
            kind = SongyanModelKind.V10_PACK,
            formatVersion = version,
            fileSize = fileSize,
            declaredFileSize = declaredSize,
            vocabSize = 0,
            dModel = dModel,
            nLayers = nLayers,
            qatBits = qatBits,
            packName = packName,
            archHashHex = hexString(hdr, 32, 32),
        )
    }

    private fun parseSyasr(
        hdr: ByteArray,
        fileSize: Long,
    ): SongyanModelHeaderInfo? {
        if (hdr.size < SYASR_HEADER_BYTES) return null
        val buf = ByteBuffer.wrap(hdr, 0, SYASR_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val version = buf.getInt(4)
        val headerSize = buf.getInt(8)
        if (version != 1 || headerSize != SYASR_HEADER_BYTES) return null
        if (!verifyHeaderCrc32(hdr, SYASR_HEADER_BYTES)) return null

        val declaredSize = buf.getLong(16)
        if (declaredSize < SYASR_HEADER_BYTES.toLong() || declaredSize > fileSize) return null

        val dModel = buf.getInt(96)
        val nLayers = buf.getInt(100)
        val audioEncoderDim = buf.getInt(104)
        val qatBits = buf.getInt(128)
        val tensorDirOffset = buf.getLong(168)
        val tensorDirBytes = buf.getLong(176)

        if (dModel <= 0 ||
            nLayers <= 0 ||
            audioEncoderDim <= 0 ||
            !regionWithinBounds(tensorDirOffset, tensorDirBytes, SYASR_HEADER_BYTES.toLong(), declaredSize)
        ) {
            return null
        }

        return SongyanModelHeaderInfo(
            kind = SongyanModelKind.V10_ASR,
            formatVersion = version,
            fileSize = fileSize,
            declaredFileSize = declaredSize,
            vocabSize = 0,
            dModel = dModel,
            nLayers = nLayers,
            qatBits = qatBits,
            tier = "syasr",
            archHashHex = hexString(hdr, 32, 32),
        )
    }

    private fun regionWithinBounds(
        offset: Long,
        length: Long,
        minOffset: Long,
        totalSize: Long,
    ): Boolean {
        if (offset < 0L || length < 0L) return false
        if (length == 0L) return offset <= totalSize
        return offset >= minOffset && offset <= totalSize && length <= totalSize - offset
    }

    private fun verifyHeaderCrc32(
        header: ByteArray,
        length: Int,
    ): Boolean {
        val expected =
            ByteBuffer
                .wrap(header, 12, 4)
                .order(ByteOrder.LITTLE_ENDIAN)
                .int
                .toLong() and 0xFFFF_FFFFL
        val copy = header.copyOf(length)
        copy[12] = 0
        copy[13] = 0
        copy[14] = 0
        copy[15] = 0
        val crc = CRC32()
        crc.update(copy, 0, length)
        return crc.value == expected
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

    private fun readCString(
        data: ByteArray,
        offset: Int,
        maxLength: Int,
    ): String {
        var end = offset
        val limit = (offset + maxLength).coerceAtMost(data.size)
        while (end < limit && data[end] != 0.toByte()) end++
        return String(data, offset, end - offset, Charsets.UTF_8)
    }

    private fun hexString(
        data: ByteArray,
        offset: Int,
        length: Int,
    ): String {
        val hex = "0123456789abcdef"
        val out = CharArray(length * 2)
        for (i in 0 until length) {
            val v = data[offset + i].toInt() and 0xFF
            out[i * 2] = hex[v ushr 4]
            out[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(out)
    }
}
