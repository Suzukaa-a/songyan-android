package app.songyan.ime.storage

import app.songyan.ime.content.EngineFeaturesGatewayImpl
import app.songyan.ime.packages.EngineFeatureSettings
import app.songyan.ime.packages.ModelLoadStatus
import app.songyan.ime.packages.ModelRuntimeReceipt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class EngineFeatureStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun acceptsTypingModelsAndRejectsOtherHeaders() {
        val file = tempFolder.newFile("typing.sylm")
        file.writeBytes(makeSylm())
        EngineFeaturesGatewayImpl.validateNeuralFile(file)
        file.writeBytes(ByteArray(256))
        val failure = runCatching { EngineFeaturesGatewayImpl.validateNeuralFile(file) }.exceptionOrNull()
        assertTrue(failure is IOException)
    }

    @Test
    fun changingFeaturesPreservesUnsupportedImportsWithoutActivatingThem() {
        val storage = AppStorage(tempFolder.newFolder())
        val store = EngineFeatureStore(storage)
        storage.neuralModelsDir.mkdirs()
        val supported = storage.neuralModelFile("mine.sylm").apply { writeBytes(makeSylm()) }
        val previous = storage.neuralModelFile("previous.bin").apply { writeBytes(ByteArray(256)) }
        val orphan = storage.neuralModelFile("orphan.sylm").apply { writeBytes(makeSylm()) }
        val settings =
            EngineFeatureSettings(
                neuralModels =
                    listOf(supported, previous).map {
                        EngineFeatureSettings.StoredFile(it.name, it.length(), "a".repeat(64))
                    },
                neural =
                    mapOf(
                        "a" to EngineFeatureSettings.NeuralChoice(supported.name),
                        "b" to EngineFeatureSettings.NeuralChoice(previous.name),
                    ),
            )
        store.lock {
            store.write(settings)
            val restored = store.read()
            assertEquals(supported, store.neuralModel(restored, supported.name))
            assertEquals(supported.name, restored.neural["a"]?.model)
            assertFalse(restored.neural.containsKey("b"))
            assertEquals(listOf(supported.name), restored.neuralModels.map { it.name })
            store.deleteUnnamed(restored)
        }
        assertTrue(previous.exists())
        assertTrue(supported.exists())
        assertFalse(orphan.exists())
    }

    @Test
    fun runtimeReceiptPersistsAtomicallyAndSurvivesDeleteUnnamed() {
        val storage = AppStorage(tempFolder.newFolder())
        val store = EngineFeatureStore(storage)
        assertNull(store.readRuntimeReceipt())

        val failed =
            ModelRuntimeReceipt(
                schemaId = "songyan_pinyin",
                neuralModelName = "lm.sylm",
                neuralStatusCode = ModelLoadStatus.INVALID_HEADER_OR_CORRUPT.code,
                grammarModelName = "gram.sygr",
                grammarStatusCode = ModelLoadStatus.OK.code,
                updatedAtEpochMs = 42L,
            )
        store.writeRuntimeReceipt(failed)
        assertEquals(failed, store.readRuntimeReceipt())

        store.lock {
            store.deleteUnnamed(EngineFeatureSettings())
        }
        assertEquals(failed, store.readRuntimeReceipt())

        val recovered = failed.copy(neuralStatusCode = ModelLoadStatus.OK.code, updatedAtEpochMs = 84L)
        store.writeRuntimeReceipt(recovered)
        assertEquals(recovered, store.readRuntimeReceipt())

        store.clearRuntimeReceipt()
        assertNull(store.readRuntimeReceipt())
    }

    private fun makeSylm(): ByteArray {
        val data = ByteArray(256)
        System.arraycopy("SYLM".toByteArray(Charsets.US_ASCII), 0, data, 0, 4)
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).putInt(4, 2)
        return data
    }
}
