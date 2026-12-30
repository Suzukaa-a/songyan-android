package app.songyan.ime.engine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.songyan.ime.SongyanApplication
import app.songyan.ime.content.EngineFeaturesGatewayImpl
import app.songyan.ime.content.SongyanPinyinGatewayImpl
import app.songyan.ime.deploy.BuildStamps
import app.songyan.ime.deploy.BuiltSource
import app.songyan.ime.deploy.DeployStatusStore
import app.songyan.ime.deploy.DeploymentCoordinator
import app.songyan.ime.keyboard.engine.EngineBackend
import app.songyan.ime.packages.EngineFeatureSettings
import app.songyan.ime.packages.ModelFailureEntry
import app.songyan.ime.packages.ModelLoadFailure
import app.songyan.ime.rime.AndroidAssetTree
import app.songyan.ime.rime.RimeBindings
import app.songyan.ime.settings.state.DegradedModelNotice
import app.songyan.ime.settings.ui.SongyanPinyinViewModel
import app.songyan.ime.storage.AppStorage
import app.songyan.ime.storage.EngineFeatureStore
import app.songyan.ime.storage.GenerationPublisher
import app.songyan.ime.storage.SourceKind
import app.songyan.ime.storage.SourceManifest
import app.songyan.ime.storage.SourceScheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

/**
 * End-to-end device test with the real native librime + songyan_lm engine:
 * loads a real truncated `.sygr` grammar model, verifies the warning appears in Songyan Pinyin
 * Settings, verifies switching to a schema without models keeps the warning, and verifies
 * importing a valid `.sygr` model clears it.
 */
@RunWith(AndroidJUnit4::class)
class ModelLoadWarningDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val app get() = context.applicationContext as SongyanApplication
    private lateinit var root: File
    private lateinit var storage: AppStorage

    @Before
    fun isolate() {
        root = File(context.cacheDir, "model-load-warning").also { it.deleteRecursively() }
        storage = AppStorage(root).also { it.ensureBaseDirectories() }
    }

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    private fun coordinator() =
        DeploymentCoordinator(
            storage = storage,
            assets = AndroidAssetTree(context.assets, "rime"),
            runner = RimeBindings.deployRunner(),
            appName = RimeBindings.APP_NAME,
            stamp = BuildStamps.current(),
        )

    private class Recorder : ImeEngineRuntime.Callbacks {
        @Volatile
        var backend: EngineBackend? = null
        val ready = AtomicInteger()

        override fun onState(state: EngineRuntimeState) {
            if (state == EngineRuntimeState.READY) ready.incrementAndGet()
        }

        override fun onEngine(backend: EngineBackend) {
            this.backend = backend
        }

        override fun onEngineReleased() {
            backend = null
        }
    }

    private fun runtime(callbacks: Recorder) =
        ImeEngineRuntime(
            storage = storage,
            publisher = GenerationPublisher(storage),
            deployStatus = DeployStatusStore(storage),
            factory = RimeBindings.engineFactory(storage.optionsDir),
            appName = RimeBindings.APP_NAME,
            appVersion = "test",
            callbacks = callbacks,
            requestFirstDeploy = { },
            currentStamp = { BuildStamps.current() },
            ownership = app.engineOwnership,
            mainDispatcher = Dispatchers.Main.immediate,
        )

    @Test
    fun truncatedGrammarModelShowsSettingsWarningAndClearsAfterValidImport() =
        runBlocking {
            val sourceId = "scheme-0123456789abcdef"
            coordinator().installSource(stageSongyanAndPlainSource(sourceId)).getOrThrow()

            val store = EngineFeatureStore(storage)
            storage.grammarModelsDir.mkdirs()
            val fileName = "user_grammar.sygr"
            val grammarFile = storage.grammarModelFile(fileName)
            val truncatedBytes = makeTruncatedSygr()
            grammarFile.writeBytes(truncatedBytes)

            val initialSettings =
                EngineFeatureSettings(
                    grammarModels =
                        listOf(
                            EngineFeatureSettings.StoredFile(
                                name = fileName,
                                size = truncatedBytes.size.toLong(),
                                sha256 = "a".repeat(64),
                            ),
                        ),
                    grammar = mapOf("songyan_pinyin" to EngineFeatureSettings.GrammarChoice(fileName)),
                )
            store.lock { store.write(initialSettings) }

            val callbacks = Recorder()
            val runtime = runtime(callbacks)
            try {
                runtime.ensureStarted()
                withTimeout(30_000) { while (callbacks.ready.get() < 1) delay(20) }
                val engine = requireNotNull(callbacks.backend)

                // Wait for the async receipt persistence after native rb_lm_load_grammar returns status 2.
                withTimeout(10_000) {
                    while (store.readRuntimeReceipt()?.grammar == null) delay(20)
                }
                assertEquals(
                    ModelFailureEntry(file = fileName, outcome = ModelLoadFailure.DAMAGED),
                    store.readRuntimeReceipt()?.grammar,
                )

                // Settings surfaces the damaged user-imported model warning.
                val gateway = SongyanPinyinGatewayImpl(context, storage)
                val vm = SongyanPinyinViewModel(gateway)
                vm.load(sourceId, listOf("songyan_pinyin", "plain_demo"))
                withTimeout(10_000) { while (vm.uiState.value.loading) delay(20) }
                assertEquals(
                    DegradedModelNotice(outcome = ModelLoadFailure.DAMAGED, isUserImported = true),
                    vm.uiState.value.degradedModel,
                )

                // Switching to a schema that uses neither model must NOT clear the warning.
                engine.selectSchema("plain_demo")
                delay(200)
                assertEquals(
                    ModelFailureEntry(file = fileName, outcome = ModelLoadFailure.DAMAGED),
                    store.readRuntimeReceipt()?.grammar,
                )
                vm.refresh()
                withTimeout(10_000) { while (vm.uiState.value.loading) delay(20) }
                assertEquals(
                    DegradedModelNotice(outcome = ModelLoadFailure.DAMAGED, isUserImported = true),
                    vm.uiState.value.degradedModel,
                )

                // Importing a valid `.sygr` model replaces the file, clears the receipt, and loads cleanly.
                val validBytes = makeValidSygr()
                grammarFile.writeBytes(validBytes)
                EngineFeaturesGatewayImpl.validateGrammarFile(grammarFile)
                val repairedSettings =
                    initialSettings.copy(
                        grammarModels =
                            listOf(
                                EngineFeatureSettings.StoredFile(
                                    name = fileName,
                                    size = validBytes.size.toLong(),
                                    sha256 = "b".repeat(64),
                                ),
                            ),
                    )
                store.lock {
                    store.write(repairedSettings)
                    store.reconcileRuntimeReceipt(
                        settings = repairedSettings,
                        replacedGrammarFiles = setOf(fileName),
                    )
                }

                // Switch back to songyan_pinyin so the real native engine loads the valid grammar file.
                engine.selectSchema("songyan_pinyin")
                delay(200)
                assertNull(store.readRuntimeReceipt())

                vm.refresh()
                withTimeout(10_000) { while (vm.uiState.value.loading) delay(20) }
                assertNull(vm.uiState.value.degradedModel)
            } finally {
                runtime.close()
            }
        }

    private fun stageSongyanAndPlainSource(sourceId: String): BuiltSource {
        val dir = File(storage.importStagingDir, "model-load-warning-src").also { it.mkdirs() }
        File(dir, "default.yaml").writeText(
            """
            schema_list:
              - schema: songyan_pinyin
              - schema: plain_demo
            """.trimIndent() + "\n",
        )
        File(dir, "demo.dict.yaml").writeText(
            """
            # Rime dictionary
            ---
            name: demo
            version: "1"
            sort: by_weight
            ...
            你好	ni hao	100
            """.trimIndent() + "\n",
        )
        for ((id, name) in listOf("songyan_pinyin" to "Songyan Pinyin", "plain_demo" to "Plain Demo")) {
            File(dir, "$id.schema.yaml").writeText(
                """
                schema:
                  schema_id: $id
                  name: $name
                engine:
                  processors:
                    - speller
                    - selector
                    - navigator
                    - express_editor
                  segmentors:
                    - abc_segmentor
                  translators:
                    - script_translator
                speller:
                  alphabet: zyxwvutsrqponmlkjihgfedcba
                translator:
                  dictionary: demo
                """.trimIndent() + "\n",
            )
        }
        return BuiltSource(
            dir,
            SourceManifest(
                sourceId = sourceId,
                kind = SourceKind.SCHEME,
                displayName = "Songyan Pinyin Test",
                schemes =
                    listOf(
                        SourceScheme("songyan_pinyin", "Songyan Pinyin"),
                        SourceScheme("plain_demo", "Plain Demo"),
                    ),
                revision = "rev-1",
            ),
        )
    }

    /** Valid 104-byte SYGR v1 header with zero n-gram tables. */
    private fun makeValidSygr(): ByteArray {
        val data = ByteArray(104)
        System.arraycopy("SYGR".toByteArray(Charsets.US_ASCII), 0, data, 0, 4)
        ByteBuffer
            .wrap(data)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(4, 1) // version
            .putInt(8, 4) // max_order
            .putInt(12, 0) // flags
            .putFloat(16, -14.0f) // default_unigram_lp
            .putFloat(20, 0.0f) // rear_penalty
        return data
    }

    /** SYGR v1 header whose unigram table payload has been truncated off the end of the file. */
    private fun makeTruncatedSygr(): ByteArray {
        val data = makeValidSygr()
        ByteBuffer
            .wrap(data)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putLong(24, 1L) // unigram count = 1, but file ends at byte 104 with no payload
            .putLong(64, 104L) // unigram offset = 104
        return data
    }
}
