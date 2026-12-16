package app.songyan.ime.storage

import app.songyan.ime.content.EngineFeaturesGatewayImpl
import app.songyan.ime.packages.EngineFeatureSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

class EngineFeatureStorePackTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun neuralFileValidationAndNamingHandlesSylmSybaseSypackAndRejectsSyasr() {
        val sha = "0123456789abcdef0123456789abcdef"
        val sylm = tempFolder.newFile("v9.sylm").apply { writeBytes(makeLegacySylm()) }
        val sybase = tempFolder.newFile("v10.sybase").apply { writeBytes(makeSybase()) }
        val sypack = tempFolder.newFile("yue.sypack").apply { writeBytes(makeSypack("yue")) }
        val syasr = tempFolder.newFile("asr.syasr").apply { writeBytes(makeSyasr()) }

        EngineFeaturesGatewayImpl.validateNeuralFile(sylm)
        EngineFeaturesGatewayImpl.validateNeuralFile(sybase)
        EngineFeaturesGatewayImpl.validateNeuralFile(sypack)

        assertEquals("songyan-lm-0123456789abcdef.sylm", EngineFeaturesGatewayImpl.neuralFileName(sha, sylm))
        assertEquals("songyan-lm-0123456789abcdef.sybase", EngineFeaturesGatewayImpl.neuralFileName(sha, sybase))
        assertEquals("songyan-pack-yue-0123456789abcdef.sypack", EngineFeaturesGatewayImpl.neuralFileName(sha, sypack))

        var rejectedAsr = false
        try {
            EngineFeaturesGatewayImpl.validateNeuralFile(syasr)
        } catch (_: IOException) {
            rejectedAsr = true
        }
        assertTrue("ASR module must be rejected by neural LM validator", rejectedAsr)
    }

    @Test
    fun storePreservesNamedNeuralPacksAndDeletesOrphans() {
        val root = tempFolder.newFolder("app-storage")
        val storage = AppStorage(root)
        val store = EngineFeatureStore(storage)
        storage.neuralModelsDir.mkdirs()

        val baseBytes = makeSybase()
        val packBytes = makeSypack("yue")
        val baseFile = storage.neuralModelFile("songyan-lm-base.sybase").apply { writeBytes(baseBytes) }
        val packFile = storage.neuralModelFile("songyan-pack-yue.sypack").apply { writeBytes(packBytes) }
        val orphanFile = storage.neuralModelFile("orphan.sypack").apply { writeBytes(packBytes) }

        val settings =
            EngineFeatureSettings(
                neuralModels =
                    listOf(
                        EngineFeatureSettings.StoredFile(baseFile.name, baseBytes.size.toLong(), "a".repeat(64)),
                    ),
                neuralPacks =
                    listOf(
                        EngineFeatureSettings.StoredFile(packFile.name, packBytes.size.toLong(), "b".repeat(64)),
                    ),
            )
        store.lock {
            store.write(settings)
            store.deleteUnnamed(settings)
        }

        val reloaded = store.read()
        assertNotNull(store.neuralModel(reloaded, baseFile.name))
        assertNotNull(store.neuralPack(reloaded, packFile.name))
        assertTrue(baseFile.isFile)
        assertTrue(packFile.isFile)
        assertFalse(orphanFile.exists())

        // Legacy JSON without `neuralPacks` decodes with an empty pack list.
        val legacyDecoded = EngineFeatureSettings.decode("""{"version":1,"neuralModels":[]}""")
        assertTrue(legacyDecoded.neuralPacks.isEmpty())
    }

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

    private fun makeLegacySylm(): ByteArray {
        val data = ByteArray(256)
        System.arraycopy("SYLM".toByteArray(Charsets.US_ASCII), 0, data, 0, 4)
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).putInt(4, 2)
        return data
    }

    private fun makeSybase(): ByteArray {
        val data = ByteArray(1024)
        System.arraycopy("SYBS".toByteArray(Charsets.US_ASCII), 0, data, 0, 4)
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(4, 1)
            putInt(8, 320)
            putLong(16, 1024L)
            for (i in 32 until 64) data[i] = 0xAA.toByte()
            putInt(96, 24_576)
            putInt(100, 384)
            putInt(104, 12)
            putInt(108, 6)
            putInt(112, 2)
            putInt(116, 64)
            putInt(120, 384)
            putInt(124, 896)
            putInt(128, 256)
            putInt(132, 2)
            putInt(148, 4)
            putInt(192, 2)
            putLong(200, 320L)
            putLong(208, 64L)
            putLong(216, 384L)
            putLong(224, 64L)
        }
        sealHeaderCrc(data, 320)
        return data
    }

    private fun makeSypack(packName: String): ByteArray {
        val data = ByteArray(512)
        System.arraycopy("SYPK".toByteArray(Charsets.US_ASCII), 0, data, 0, 4)
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(4, 1)
            putInt(8, 256)
            putLong(16, 512L)
            for (i in 32 until 64) data[i] = 0xAA.toByte()
            putInt(128, 384)
            putInt(132, 12)
            putInt(136, 896)
            putInt(144, 4)
            putLong(176, 256L)
            putLong(184, 64L)
        }
        val bytes = packName.toByteArray(Charsets.UTF_8)
        System.arraycopy(bytes, 0, data, 96, bytes.size.coerceAtMost(31))
        sealHeaderCrc(data, 256)
        return data
    }

    private fun makeSyasr(): ByteArray {
        val data = ByteArray(512)
        System.arraycopy("SYAS".toByteArray(Charsets.US_ASCII), 0, data, 0, 4)
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(4, 1)
            putInt(8, 256)
            putLong(16, 512L)
            for (i in 32 until 64) data[i] = 0xAA.toByte()
            putInt(96, 384)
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
