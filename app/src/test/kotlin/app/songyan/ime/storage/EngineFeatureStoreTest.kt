package app.songyan.ime.storage

import app.songyan.ime.content.EngineFeaturesGatewayImpl
import app.songyan.ime.packages.EngineFeatureSettings
import app.songyan.ime.packages.ModelFailureEntry
import app.songyan.ime.packages.ModelLoadFailure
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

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
                neural = ModelFailureEntry(file = "lm.sylm", outcome = ModelLoadFailure.DAMAGED),
                grammar = ModelFailureEntry(file = "gram.sygr", outcome = ModelLoadFailure.RETRYABLE),
            )
        store.writeRuntimeReceipt(failed)
        assertEquals(failed, store.readRuntimeReceipt())

        store.lock {
            store.deleteUnnamed(EngineFeatureSettings())
        }
        assertEquals(failed, store.readRuntimeReceipt())

        val recovered = failed.copy(neural = null)
        store.writeRuntimeReceipt(recovered)
        assertEquals(recovered, store.readRuntimeReceipt())

        store.clearRuntimeReceipt()
        assertNull(store.readRuntimeReceipt())
    }

    @Test
    fun reconcileRuntimeReceiptClearsOnlyReplacedOrRemovedSlots() {
        val storage = AppStorage(tempFolder.newFolder())
        val store = EngineFeatureStore(storage)
        storage.neuralModelsDir.mkdirs()
        storage.grammarModelsDir.mkdirs()
        val lm = storage.neuralModelFile("lm.sylm").apply { writeBytes(makeSylm()) }
        val gram = storage.grammarModelFile("gram.sygr").apply { writeBytes(ByteArray(104)) }
        val settings =
            EngineFeatureSettings(
                neuralModels = listOf(EngineFeatureSettings.StoredFile(lm.name, lm.length(), "a".repeat(64))),
                grammarModels = listOf(EngineFeatureSettings.StoredFile(gram.name, gram.length(), "b".repeat(64))),
                neural = mapOf("songyan_pinyin" to EngineFeatureSettings.NeuralChoice(lm.name)),
                grammar = mapOf("songyan_pinyin" to EngineFeatureSettings.GrammarChoice(gram.name)),
            )
        val initial =
            ModelRuntimeReceipt(
                neural = ModelFailureEntry(file = lm.name, outcome = ModelLoadFailure.DAMAGED),
                grammar = ModelFailureEntry(file = gram.name, outcome = ModelLoadFailure.DAMAGED),
            )
        store.writeRuntimeReceipt(initial)

        // When both files remain bound and untouched, reconcile keeps both slots.
        store.reconcileRuntimeReceipt(settings)
        assertEquals(initial, store.readRuntimeReceipt())

        // Replacing neural clears ONLY the neural slot; grammar stays.
        store.reconcileRuntimeReceipt(settings, replacedNeuralFiles = setOf(lm.name))
        assertEquals(
            ModelRuntimeReceipt(grammar = initial.grammar),
            store.readRuntimeReceipt(),
        )

        // Removing grammar from settings clears the remaining slot and deletes the receipt file.
        val withoutGrammar = settings.copy(grammar = emptyMap(), grammarModels = emptyList())
        store.reconcileRuntimeReceipt(withoutGrammar)
        assertNull(store.readRuntimeReceipt())
    }

    @Test
    fun updateRuntimeReceiptUpdatesOnlyChangedSlotAndPreservesSettingsClears() {
        val storage = AppStorage(tempFolder.newFolder())
        val store = EngineFeatureStore(storage)
        val initial =
            ModelRuntimeReceipt(
                neural = ModelFailureEntry(file = "lm.sylm", outcome = ModelLoadFailure.DAMAGED),
                grammar = ModelFailureEntry(file = "gram.sygr", outcome = ModelLoadFailure.DAMAGED),
            )
        store.writeRuntimeReceipt(initial)

        // Settings clears the neural slot on disk.
        store.lock {
            store.updateRuntimeReceipt { it.copy(neural = null) }
        }
        assertEquals(ModelRuntimeReceipt(grammar = initial.grammar), store.readRuntimeReceipt())

        // IME updates only the grammar slot; cleared neural slot must stay null.
        store.lock {
            store.updateRuntimeReceipt { latest ->
                latest.copy(grammar = ModelFailureEntry(file = "gram2.sygr", outcome = ModelLoadFailure.RETRYABLE))
            }
        }
        assertEquals(
            ModelRuntimeReceipt(
                neural = null,
                grammar = ModelFailureEntry(file = "gram2.sygr", outcome = ModelLoadFailure.RETRYABLE),
            ),
            store.readRuntimeReceipt(),
        )

        // Later failure on the same neural file is written again because disk is read instead of stale cache.
        store.lock {
            store.updateRuntimeReceipt { latest ->
                latest.copy(neural = ModelFailureEntry(file = "lm.sylm", outcome = ModelLoadFailure.DAMAGED))
            }
        }
        assertEquals(
            ModelRuntimeReceipt(
                neural = ModelFailureEntry(file = "lm.sylm", outcome = ModelLoadFailure.DAMAGED),
                grammar = ModelFailureEntry(file = "gram2.sygr", outcome = ModelLoadFailure.RETRYABLE),
            ),
            store.readRuntimeReceipt(),
        )
    }

    @Test
    fun concurrentLocksAcrossInstancesWaitAndPreserveBothUpdates() {
        val storage = AppStorage(tempFolder.newFolder())
        val storeA = EngineFeatureStore(storage)
        val storeB = EngineFeatureStore(storage)
        val neuralEntry = ModelFailureEntry(file = "lm.sylm", outcome = ModelLoadFailure.DAMAGED)
        val grammarEntry = ModelFailureEntry(file = "gram.sygr", outcome = ModelLoadFailure.RETRYABLE)

        val firstInsideLock = CountDownLatch(1)
        val secondReady = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()

        lateinit var threadB: Thread
        val threadA =
            Thread {
                try {
                    storeA.lock {
                        firstInsideLock.countDown()
                        assertTrue(secondReady.await(5, TimeUnit.SECONDS))
                        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
                        while (
                            threadB.state != Thread.State.BLOCKED &&
                            threadB.isAlive &&
                            System.nanoTime() < deadline
                        ) {
                            Thread.yield()
                        }
                        storeA.updateRuntimeReceipt { it.copy(neural = neuralEntry) }
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                }
            }
        threadB =
            Thread {
                try {
                    assertTrue(firstInsideLock.await(5, TimeUnit.SECONDS))
                    secondReady.countDown()
                    storeB.lock {
                        storeB.updateRuntimeReceipt { it.copy(grammar = grammarEntry) }
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                }
            }

        threadA.start()
        threadB.start()
        threadA.join(10_000)
        threadB.join(10_000)

        assertFalse("threadA did not finish", threadA.isAlive)
        assertFalse("threadB did not finish", threadB.isAlive)
        failure.get()?.let { throw AssertionError("Concurrent lock threw", it) }
        assertEquals(
            ModelRuntimeReceipt(neural = neuralEntry, grammar = grammarEntry),
            storeA.readRuntimeReceipt(),
        )
    }

    private fun makeSylm(): ByteArray {
        val data = ByteArray(256)
        System.arraycopy("SYLM".toByteArray(Charsets.US_ASCII), 0, data, 0, 4)
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).putInt(4, 2)
        return data
    }
}
