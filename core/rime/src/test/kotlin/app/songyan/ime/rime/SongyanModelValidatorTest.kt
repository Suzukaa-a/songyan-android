package app.songyan.ime.rime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SongyanModelValidatorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun sylmV1AndV2Accepted() {
        val v1 = writeFile("legacy-v1.sylm", makeSylm(version = 1, flags = 0))
        val v2 = writeFile("legacy-v2.sylm", makeSylm(version = 2, flags = 1 shl 3))

        assertTrue(SongyanModelValidator.isValidModelFile(v1))
        assertTrue(SongyanModelValidator.isValidModelFile(v2))
    }

    @Test
    fun sylmRejectsBadVersionShortFileAndBadMagic() {
        val badVer = writeFile("bad-ver.sylm", makeSylm(version = 3))
        val shortFile = writeFile("short.sylm", makeSylm(version = 2, totalSize = 64))
        val junk = writeFile("junk.sylm", ByteArray(256) { 0x41 })
        assertFalse(SongyanModelValidator.isValidModelFile(badVer))
        assertFalse(SongyanModelValidator.isValidModelFile(shortFile))
        assertFalse(SongyanModelValidator.isValidModelFile(junk))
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

    private fun writeFile(
        name: String,
        bytes: ByteArray,
    ): File = tempFolder.newFile(name).apply { writeBytes(bytes) }

    private fun makeSylm(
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
}
