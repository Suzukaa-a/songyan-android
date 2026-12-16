package app.songyan.ime.rime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

class SongyanModelValidatorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun legacySylmV1AndV2AcceptedAndInspected() {
        val v1 = writeFile("legacy-v1.sylm", makeLegacySylm(version = 1, flags = 0))
        val v2 = writeFile("legacy-v2.sylm", makeLegacySylm(version = 2, flags = 1 shl 3))

        val info1 = SongyanModelValidator.inspect(v1)
        assertNotNull(info1)
        assertEquals(SongyanModelKind.LEGACY_V9, info1!!.kind)
        assertEquals(1, info1.formatVersion)
        assertEquals(16_384, info1.vocabSize)
        assertEquals(512, info1.dModel)
        assertEquals(8, info1.nLayers)
        assertEquals(8, info1.qatBits)
        assertEquals("v9", info1.tier)
        assertNull(info1.archHashHex)
        assertTrue(SongyanModelValidator.isValidModelFile(v1))
        assertFalse(SongyanModelValidator.isValidBaseModelFile(v1))
        assertFalse(SongyanModelValidator.isValidPackFile(v1))
        assertFalse(SongyanModelValidator.isValidAsrFile(v1))

        val info2 = SongyanModelValidator.inspect(v2)
        assertNotNull(info2)
        assertEquals(SongyanModelKind.LEGACY_V9, info2!!.kind)
        assertEquals(2, info2.formatVersion)
        assertEquals(4, info2.qatBits)
        assertTrue(SongyanModelValidator.isValidModelFile(v2))
    }

    @Test
    fun legacySylmRejectsBadVersionShortFileAndBadMagic() {
        val badVer = writeFile("bad-ver.sylm", makeLegacySylm(version = 3))
        val shortFile = writeFile("short.sylm", makeLegacySylm(version = 2, totalSize = 64))
        val junk = writeFile("junk.sylm", ByteArray(256) { 0x41 })
        assertNull(SongyanModelValidator.inspect(badVer))
        assertFalse(SongyanModelValidator.isValidModelFile(badVer))
        assertNull(SongyanModelValidator.inspect(shortFile))
        assertNull(SongyanModelValidator.inspect(junk))
    }

    @Test
    fun sybaseV1ValidatedAndInspected() {
        val file = writeFile("songyan_v10_s.sybase", makeSybase())
        val info = SongyanModelValidator.inspect(file)
        assertNotNull(info)
        assertEquals(SongyanModelKind.V10_BASE, info!!.kind)
        assertEquals(1, info.formatVersion)
        assertEquals(24_576, info.vocabSize)
        assertEquals(512, info.dModel)
        assertEquals(12, info.nLayers)
        assertEquals(4, info.qatBits)
        assertEquals("v10_s", info.tier)
        assertEquals(listOf("cmn", "en"), info.embeddedPacks)
        assertEquals("ab".repeat(32), info.archHashHex)
        assertTrue(SongyanModelValidator.isValidModelFile(file))
        assertTrue(SongyanModelValidator.isValidBaseModelFile(file))
        assertFalse(SongyanModelValidator.isValidPackFile(file))
        assertFalse(SongyanModelValidator.isValidAsrFile(file))
    }

    @Test
    fun sybaseRejectsCorruptCrcTruncatedFileAndBadDimensions() {
        val badCrc = makeSybase()
        badCrc[232] = (badCrc[232].toInt() xor 0x01).toByte()
        val badCrcFile = writeFile("bad-crc.sybase", badCrc)
        assertNull(SongyanModelValidator.inspect(badCrcFile))
        assertFalse(SongyanModelValidator.isValidModelFile(badCrcFile))

        val truncated = makeSybase(totalSize = 2048L).copyOf(1024)
        assertNull(SongyanModelValidator.inspect(writeFile("trunc.sybase", truncated)))

        val badVocab = makeSybase()
        ByteBuffer.wrap(badVocab).order(ByteOrder.LITTLE_ENDIAN).putInt(96, 16_384)
        sealHeaderCrc(badVocab, 320)
        assertNull(SongyanModelValidator.inspect(writeFile("bad-vocab.sybase", badVocab)))

        val badDir = makeSybase()
        ByteBuffer.wrap(badDir).order(ByteOrder.LITTLE_ENDIAN).apply {
            putLong(216, 960L)
            putLong(224, 128L)
        }
        sealHeaderCrc(badDir, 320)
        assertNull(SongyanModelValidator.inspect(writeFile("bad-dir.sybase", badDir)))
    }

    @Test
    fun sypackV1ValidatedAndSeparatedFromBaseValidator() {
        val baseFile = writeFile("base.sybase", makeSybase())
        val packFile = writeFile("pack_yue.sypack", makeSypack(packName = "yue"))

        val baseInfo = SongyanModelValidator.inspect(baseFile)!!
        val packInfo = SongyanModelValidator.inspect(packFile)!!
        assertEquals(SongyanModelKind.V10_PACK, packInfo.kind)
        assertEquals("yue", packInfo.packName)
        assertEquals(512, packInfo.dModel)
        assertEquals(12, packInfo.nLayers)
        assertEquals(baseInfo.archHashHex, packInfo.archHashHex)
        assertTrue(SongyanModelValidator.isValidPackFile(packFile))
        assertFalse(SongyanModelValidator.isValidModelFile(packFile))
        assertFalse(SongyanModelValidator.isValidBaseModelFile(packFile))
        assertFalse(SongyanModelValidator.isValidAsrFile(packFile))

        assertNull(SongyanModelValidator.inspect(writeFile("empty.sypack", makeSypack(packName = ""))))

        val corrupt = makeSypack(packName = "yue")
        corrupt[96] = (corrupt[96].toInt() xor 0xFF).toByte()
        assertNull(SongyanModelValidator.inspect(writeFile("corrupt.sypack", corrupt)))
    }

    @Test
    fun syasrV1ValidatedAndSeparatedFromBaseValidator() {
        val asrFile = writeFile("speech.syasr", makeSyasr())
        val info = SongyanModelValidator.inspect(asrFile)!!
        assertEquals(SongyanModelKind.V10_ASR, info.kind)
        assertEquals("syasr", info.tier)
        assertEquals(512, info.dModel)
        assertEquals(12, info.nLayers)
        assertEquals("ab".repeat(32), info.archHashHex)
        assertTrue(SongyanModelValidator.isValidAsrFile(asrFile))
        assertFalse(SongyanModelValidator.isValidModelFile(asrFile))
        assertFalse(SongyanModelValidator.isValidBaseModelFile(asrFile))
        assertFalse(SongyanModelValidator.isValidPackFile(asrFile))

        val corrupt = makeSyasr()
        corrupt[104] = (corrupt[104].toInt() xor 0x01).toByte()
        assertNull(SongyanModelValidator.inspect(writeFile("corrupt.syasr", corrupt)))
    }

    @Test
    fun sygrV1ValidationAcceptsValidAndRejectsOutOfBounds() {
        val valid = ByteArray(104)
        System.arraycopy("SYGR".toByteArray(Charsets.US_ASCII), 0, valid, 0, 4)
        ByteBuffer.wrap(valid).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(4, 1)
            putInt(8, 4)
            putFloat(16, -12.0f)
            putFloat(20, -2.0f)
        }
        assertTrue(SongyanModelValidator.isValidSygrFile(writeFile("valid.sygr", valid)))

        val oob = valid.copyOf()
        ByteBuffer.wrap(oob).order(ByteOrder.LITTLE_ENDIAN).apply {
            putLong(24, 1L)
            putLong(64, 104L)
        }
        assertFalse(SongyanModelValidator.isValidSygrFile(writeFile("oob.sygr", oob)))
    }

    @Test
    fun decodeModelInspectHandlesSybaseAndSypackCrossings() {
        val baseLongs = longArrayOf(1, 0x35, 39_238_404L, 18_000_000L, 24_576, 384, 12, 6, 2, 4, 2)
        val baseDecoded = RimeNative.decodeModelInspect(baseLongs, arrayOf("SYBS", "v10_s", "cd".repeat(32)))
        assertNotNull(baseDecoded)
        assertEquals(SongyanModelKind.V10_BASE, baseDecoded!!.kind)
        assertEquals("v10_s", baseDecoded.tier)
        assertNull(baseDecoded.packName)
        assertEquals("cd".repeat(32), baseDecoded.archHashHex)

        val packLongs = longArrayOf(1, 0x15, 11_718_660L, 0L, 0, 384, 12, 0, 0, 4, 0)
        val packDecoded = RimeNative.decodeModelInspect(packLongs, arrayOf("SYPK", "yue", "cd".repeat(32)))
        assertNotNull(packDecoded)
        assertEquals(SongyanModelKind.V10_PACK, packDecoded!!.kind)
        assertNull(packDecoded.tier)
        assertEquals("yue", packDecoded.packName)

        assertNull(RimeNative.decodeModelInspect(LongArray(3), arrayOf("SYBS", "v10_s", "")))
        assertNull(RimeNative.decodeModelInspect(baseLongs, arrayOf("NOPE", "v10_s", "")))
    }

    @Test
    fun discoverCompatibleLanguagePacksMatchesHashAndRespectsDirectoryPriority() {
        val userDir = tempFolder.newFolder("user")
        val sharedDir = tempFolder.newFolder("shared")

        val baseFile = File(userDir, "songyan_v10_s.sybase").apply { writeBytes(makeSybase(hashByte = 0xAA)) }
        val userYue = File(userDir, "pack_yue.sypack").apply { writeBytes(makeSypack("yue", hashByte = 0xAA)) }
        File(sharedDir, "pack_yue.sypack").apply { writeBytes(makeSypack("yue", hashByte = 0xAA)) }
        val sharedJa = File(sharedDir, "pack_ja.sypack").apply { writeBytes(makeSypack("ja", hashByte = 0xAA)) }
        File(userDir, "pack_wrong.sypack").apply { writeBytes(makeSypack("yue_other", hashByte = 0xBB)) }
        val corrupt = makeSypack("bad", hashByte = 0xAA)
        corrupt[96] = (corrupt[96].toInt() xor 0xFF).toByte()
        File(userDir, "pack_corrupt.sypack").writeBytes(corrupt)
        File(userDir, "speech.syasr").writeBytes(makeSyasr())

        val found = SongyanModelValidator.discoverCompatibleLanguagePacks(baseFile, listOf(userDir, sharedDir, userDir))
        assertEquals(listOf("yue", "ja"), found.map { it.packName })
        assertEquals(userYue.canonicalPath, found[0].file.canonicalPath)
        assertEquals(sharedJa.canonicalPath, found[1].file.canonicalPath)

        val legacyFile = File(userDir, "legacy.sylm").apply { writeBytes(makeLegacySylm()) }
        val legacyFound = SongyanModelValidator.discoverCompatibleLanguagePacks(legacyFile, listOf(userDir, sharedDir))
        assertTrue(legacyFound.isEmpty())
    }

    @Test
    fun defaultAllowedPacksForSchemaIsolatesLanguages() {
        assertEquals(listOf("cmn", "en"), SongyanModelValidator.defaultAllowedPacksForSchema("songyan_quanpin"))
        assertEquals(listOf("cmn", "en"), SongyanModelValidator.defaultAllowedPacksForSchema("songyan_flypy"))
        assertEquals(listOf("cmn", "en", "yue"), SongyanModelValidator.defaultAllowedPacksForSchema("songyan_jyutping"))
        assertEquals(listOf("cmn", "en", "yue"), SongyanModelValidator.defaultAllowedPacksForSchema("cantonese_hk"))
        assertEquals(listOf("cmn", "en", "ja"), SongyanModelValidator.defaultAllowedPacksForSchema("kagiroi"))
        assertEquals(listOf("cmn", "en", "ja"), SongyanModelValidator.defaultAllowedPacksForSchema("ja_romaji"))
    }

    private fun writeFile(
        name: String,
        bytes: ByteArray,
    ): File = tempFolder.newFile(name).apply { writeBytes(bytes) }

    private fun sealHeaderCrc(
        data: ByteArray,
        headerLen: Int,
    ) {
        data[12] = 0
        data[13] = 0
        data[14] = 0
        data[15] = 0
        val crc = CRC32().apply { update(data, 0, headerLen) }.value.toInt()
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).putInt(12, crc)
    }

    private fun makeLegacySylm(
        version: Int = 2,
        flags: Int = 1 shl 3,
        totalSize: Int = 256,
    ): ByteArray {
        val data = ByteArray(totalSize)
        System.arraycopy("SYLM".toByteArray(Charsets.US_ASCII), 0, data, 0, 4)
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(4, version)
            putInt(8, 16_384)
            putInt(12, 512)
            putInt(16, 8)
            putInt(36, flags)
        }
        return data
    }

    private fun makeSybase(
        tier: String = "v10_s",
        embeddedPacks: List<String> = listOf("cmn", "en"),
        totalSize: Long = 1024L,
        hashByte: Int = 0xAB,
    ): ByteArray {
        val data = ByteArray(totalSize.toInt())
        System.arraycopy("SYBS".toByteArray(Charsets.US_ASCII), 0, data, 0, 4)
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(4, 1)
            putInt(8, 320)
            putLong(16, totalSize)
            for (i in 32 until 64) data[i] = hashByte.toByte()
            putInt(96, 24_576)
            putInt(100, 512)
            putInt(104, 12)
            putInt(108, 8)
            putInt(112, 2)
            putInt(116, 64)
            putInt(120, 1024)
            putInt(124, 512)
            putInt(128, 256)
            putInt(132, 2)
            putInt(148, 4)
            putInt(192, embeddedPacks.size)
            putLong(200, 320L)
            putLong(208, 64L)
            putLong(216, 384L)
            putLong(224, 128L)
        }
        val tierBytes = tier.toByteArray(Charsets.UTF_8)
        System.arraycopy(tierBytes, 0, data, 232, tierBytes.size.coerceAtMost(15))
        embeddedPacks.take(4).forEachIndexed { idx, name ->
            val nameBytes = name.toByteArray(Charsets.UTF_8)
            System.arraycopy(nameBytes, 0, data, 248 + idx * 12, nameBytes.size.coerceAtMost(11))
        }
        sealHeaderCrc(data, 320)
        return data
    }

    private fun makeSypack(
        packName: String = "yue",
        totalSize: Long = 512L,
        hashByte: Int = 0xAB,
    ): ByteArray {
        val data = ByteArray(totalSize.toInt())
        System.arraycopy("SYPK".toByteArray(Charsets.US_ASCII), 0, data, 0, 4)
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(4, 1)
            putInt(8, 256)
            putLong(16, totalSize)
            for (i in 32 until 64) data[i] = hashByte.toByte()
            putInt(128, 512)
            putInt(132, 12)
            putInt(136, 512)
            putInt(144, 4)
            putLong(176, 256L)
            putLong(184, 64L)
        }
        val nameBytes = packName.toByteArray(Charsets.UTF_8)
        System.arraycopy(nameBytes, 0, data, 96, nameBytes.size.coerceAtMost(31))
        sealHeaderCrc(data, 256)
        return data
    }

    private fun makeSyasr(totalSize: Long = 512L): ByteArray {
        val data = ByteArray(totalSize.toInt())
        System.arraycopy("SYAS".toByteArray(Charsets.US_ASCII), 0, data, 0, 4)
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(4, 1)
            putInt(8, 256)
            putLong(16, totalSize)
            for (i in 32 until 64) data[i] = 0xAB.toByte()
            putInt(96, 512)
            putInt(100, 12)
            putInt(104, 896)
            putInt(128, 4)
            putLong(168, 256L)
            putLong(176, 64L)
        }
        sealHeaderCrc(data, 256)
        return data
    }
}
