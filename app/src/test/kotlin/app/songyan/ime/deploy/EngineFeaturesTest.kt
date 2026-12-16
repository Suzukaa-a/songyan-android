package app.songyan.ime.deploy

import app.songyan.ime.packages.EngineFeatureReport
import app.songyan.ime.packages.EngineFeatureReport.Availability
import app.songyan.ime.packages.EngineFeatureSettings
import app.songyan.ime.packages.SongyanPinyinScheme
import app.songyan.ime.packages.SongyanPinyinSettings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * A deployment patches the user's feature choices into each input method that can take
 * them, as managed blocks of a work-directory custom file over the package's own, compiles the
 * input method again and reports what each input method supports.
 */
class EngineFeaturesTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val id = "songyan_quanpin"
    private val schemaText = File("../core/rime/src/main/assets/rime/builtin/$id.schema.yaml").readText()
    private val projection =
        File("../core/packages/src/test/resources/package-fixtures/$id.projection.json").readBytes()

    private inner class FakeEngine(
        override val compiledDir: File,
    ) : DeployedEngine {
        val deployed = mutableListOf<File>()
        var compiles = true

        override suspend fun sourceProjection(schemaId: String): ByteArray? = projection

        override suspend fun schemaValue(
            schemaId: String,
            key: String,
        ): String? = null

        override suspend fun deploySchema(file: File): Boolean {
            deployed += file
            return compiles
        }

        override suspend fun composesKeys(
            schemaId: String,
            keys: String,
        ): Boolean = true
    }

    private class Dirs(
        val source: File,
        val work: File,
        val engine: DeployedEngine,
    )

    private fun setUp(
        compiled: String = schemaText,
        packageCustom: String? = null,
    ): Pair<Dirs, FakeEngine> {
        val source = temp.newFolder("source")
        val work = temp.newFolder("work")
        val build = File(work, "build").also { it.mkdirs() }
        File(source, "$id.schema.yaml").writeText(schemaText)
        packageCustom?.let { File(source, "$id.custom.yaml").writeText(it) }
        File(build, "$id.schema.yaml").writeText(compiled)
        val engine = FakeEngine(build)
        return Dirs(source, work, engine) to engine
    }

    private fun features(
        dirs: Dirs,
        settings: EngineFeatureSettings,
        database: Boolean = false,
        grammarModels: Set<String> = emptySet(),
    ) = EngineFeatures(settings, dirs.source, dirs.work, listOf(id), database, grammarModels)

    private fun report(dirs: Dirs): EngineFeatureReport.SchemaFeatures =
        requireNotNull(
            EngineFeatureReport.decode(File(dirs.engine.compiledDir, EngineFeatureReport.FILE_NAME).readText()),
        ).schemas.getValue(id)

    @Test
    fun typoCorrectionAndGenericFuzzyAreRetiredForAllSchemes() =
        runBlocking {
            // Non-Songyan scheme receives no typo, fuzzy, or legacy prediction patch.
            val (thirdPartyDirs, thirdPartyEngine) = setUp()
            val thirdPartyChanged =
                features(thirdPartyDirs, EngineFeatureSettings(fuzzyPinyin = mapOf(id to listOf("z-zh"))))
                    .apply(thirdPartyEngine)
            assertTrue(thirdPartyChanged.isEmpty())
            assertFalse(File(thirdPartyDirs.work, "$id.custom.yaml").exists())
            val thirdPartyReport = report(thirdPartyDirs)
            assertEquals(Availability.UNSUPPORTED, thirdPartyReport.typoCorrection)
            assertEquals(Availability.UNSUPPORTED, thirdPartyReport.fuzzyPinyin)
            assertEquals(Availability.UNSUPPORTED, thirdPartyReport.prediction)

            // Songyan Pinyin also never receives librime enable_correction patches.
            val spSource = temp.newFolder("sp_source")
            val spWork = temp.newFolder("sp_work")
            val spEngine = FakeEngine(spWork)
            val spId = "songyan_pinyin"
            val spSchema = schemaText.replace("schema_id: $id", "schema_id: $spId")
            File(spSource, "$spId.schema.yaml").writeText(spSchema)
            File(spEngine.compiledDir, "$spId.schema.yaml").writeText(spSchema)
            val changed =
                EngineFeatures(
                    EngineFeatureSettings(typoCorrection = true),
                    spSource,
                    spWork,
                    listOf(spId),
                    predictionDatabase = false,
                    grammarModels = emptySet(),
                ).apply(spEngine)
            assertEquals(setOf(spId), changed)
            val spCustom = File(spWork, "$spId.custom.yaml").readText()
            assertFalse(spCustom, spCustom.contains("enable_correction"))
            assertTrue(spCustom, spCustom.contains("engine/filters/@after last: songyan_lm_filter"))
            val spReport =
                requireNotNull(
                    EngineFeatureReport.decode(File(spEngine.compiledDir, EngineFeatureReport.FILE_NAME).readText()),
                ).schemas.getValue(spId)
            assertEquals(Availability.UNSUPPORTED, spReport.typoCorrection)
            assertFalse(spReport.typoCorrectionOn)
        }

    @Test
    fun nothingToChangeMeansNoCustomFileAndNoSecondCompile() =
        runBlocking {
            val (dirs, engine) = setUp()

            val changed = features(dirs, EngineFeatureSettings(typoCorrection = false)).apply(engine)

            assertTrue(changed.isEmpty())
            assertTrue(engine.deployed.isEmpty())
            assertFalse(File(dirs.work, "$id.custom.yaml").exists())
        }

    @Test
    fun thePackagesOwnCustomFileIsKeptAndWhatItSetsIsLeftToIt() =
        runBlocking {
            val own = "patch:\n  translator/enable_correction: false\n  menu/page_size: 7\n"
            val (dirs, engine) = setUp()
            val spId = "songyan_pinyin"
            val spSchema = schemaText.replace("schema_id: $id", "schema_id: $spId")
            File(dirs.source, "$spId.schema.yaml").writeText(spSchema)
            File(engine.compiledDir, "$spId.schema.yaml").writeText(spSchema)
            File(dirs.source, "$spId.custom.yaml").writeText(own)

            EngineFeatures(
                EngineFeatureSettings(typoCorrection = true),
                dirs.source,
                dirs.work,
                listOf(spId),
                predictionDatabase = false,
                grammarModels = emptySet(),
            ).apply(engine)

            val spReport =
                requireNotNull(
                    EngineFeatureReport.decode(File(dirs.engine.compiledDir, EngineFeatureReport.FILE_NAME).readText()),
                ).schemas.getValue(spId)
            assertEquals(Availability.UNSUPPORTED, spReport.typoCorrection)
            assertFalse(spReport.typoCorrectionOn)
            assertEquals(own, File(dirs.source, "$spId.custom.yaml").readText())
        }

    @Test
    fun thirdPartySchemesNeverReceiveLegacyPredictionOrFuzzyPatches() =
        runBlocking {
            val (dirs, engine) = setUp()

            features(dirs, EngineFeatureSettings(typoCorrection = true, prediction = true), database = true)
                .apply(engine)

            assertTrue(engine.deployed.isEmpty())
            assertFalse(File(dirs.work, "$id.custom.yaml").exists())
        }

    @Test
    fun turningTheGrammarModelOffStaysTheUsersChoiceOnTheNextDeployment() =
        runBlocking {
            val (dirs, engine) = setUp()
            val off =
                EngineFeatureSettings(
                    typoCorrection = false,
                    grammar = mapOf(id to EngineFeatureSettings.GrammarChoice(model = null)),
                )

            features(dirs, off).apply(engine)
            val custom = File(dirs.work, "$id.custom.yaml").readText()
            assertTrue(custom, custom.contains("grammar"))
            assertEquals(Availability.AVAILABLE, report(dirs).grammar)

            // Our own block in the work directory is not the scheme configuring a grammar model.
            features(dirs, off).apply(engine)
            assertEquals(Availability.AVAILABLE, report(dirs).grammar)
        }

    @Test
    fun aCustomFileThatSetsTheGrammarModelItselfKeepsIt() =
        runBlocking {
            val own = "patch:\n  grammar/language: zh-hans-t-essay-bgw\n"
            val (dirs, engine) = setUp(packageCustom = own)

            features(dirs, EngineFeatureSettings(fuzzyPinyin = mapOf(id to listOf("n-l")))).apply(engine)

            assertEquals(Availability.SCHEME, report(dirs).grammar)
        }

    @Test
    fun tuningTheGrammarModelsParametersLeavesTheChoiceOfModelToTheSettings() =
        runBlocking {
            val own =
                "patch:\n  grammar/collocation_penalty: -14\n  grammar:\n    rear_penalty: -18\n" +
                    "  translator/max_homophones: 8\n"
            val (dirs, engine) = setUp(packageCustom = own)

            features(dirs, EngineFeatureSettings(fuzzyPinyin = mapOf(id to listOf("n-l")))).apply(engine)

            assertEquals(Availability.AVAILABLE, report(dirs).grammar)
        }

    @Test
    fun aGrammarMapThatNamesTheModelKeepsItToTheScheme() =
        runBlocking {
            val own = "patch:\n  grammar:\n    language: wanxiang-lts-zh-hans\n    rear_penalty: -18\n"
            val (dirs, engine) = setUp(packageCustom = own)

            features(dirs, EngineFeatureSettings(fuzzyPinyin = mapOf(id to listOf("n-l")))).apply(engine)

            assertEquals(Availability.SCHEME, report(dirs).grammar)
        }

    @Test
    fun unrelatedGrammarFieldsDoNotGiveTheSchemeControlOfTheModel() =
        runBlocking {
            val own =
                "patch:\n  translator/grammar/language: translator_value\n" +
                    "  my_grammar/language: unrelated\n" +
                    "metadata:\n  grammar/language: example\n"
            val (dirs, engine) = setUp(packageCustom = own)

            features(dirs, EngineFeatureSettings()).apply(engine)

            assertEquals(Availability.AVAILABLE, report(dirs).grammar)
        }

    @Test
    fun aPatchDirectiveCanSetTheGrammarModel() =
        runBlocking {
            val own = "__patch:\n  - patch/+:\n      grammar/+:\n        language: upstream\n"
            val (dirs, engine) = setUp(packageCustom = own)

            features(dirs, EngineFeatureSettings()).apply(engine)

            assertEquals(Availability.SCHEME, report(dirs).grammar)
        }

    @Test
    fun aPathInAPatchDirectiveCanSetTheGrammarModel() =
        runBlocking {
            val own = "__patch:\n  - patch/grammar/language: upstream\n"
            val (dirs, engine) = setUp(packageCustom = own)

            features(dirs, EngineFeatureSettings()).apply(engine)

            assertEquals(Availability.SCHEME, report(dirs).grammar)
        }

    @Test
    fun removingTheUsersModelPatchLeavesTheAppsGeneratedBlocksAvailable() =
        runBlocking {
            val (dirs, engine) = setUp()
            val model = "songyan_gram_2m.sygr"
            val settings =
                EngineFeatureSettings(
                    grammar = mapOf(id to EngineFeatureSettings.GrammarChoice(model = model)),
                )
            val custom = File(dirs.work, "$id.custom.yaml")
            custom.writeText("patch:\n  grammar/language: upstream\n")
            features(dirs, settings, grammarModels = setOf(model)).apply(engine)
            assertEquals(Availability.SCHEME, report(dirs).grammar)

            custom.delete()
            features(dirs, settings, grammarModels = setOf(model)).apply(engine)
            assertEquals(Availability.AVAILABLE, report(dirs).grammar)
            assertTrue(custom.isFile)

            features(dirs, settings, grammarModels = setOf(model)).apply(engine)
            assertEquals(Availability.AVAILABLE, report(dirs).grammar)
        }

    @Test
    fun neuralModelRaisesMaxSentencesToFiveForScriptTranslator() =
        runBlocking {
            val (dirs, engine) = setUp()
            val model = EngineFeatureSettings.StoredFile(name = "songyan_lm_18m_q4.sylm", size = 1024, sha256 = "abc")
            val settings =
                EngineFeatureSettings(
                    typoCorrection = false,
                    neuralModels = listOf(model),
                    neural = mapOf(id to EngineFeatureSettings.NeuralChoice(model = model.name, prediction = true)),
                )

            features(dirs, settings).apply(engine)

            val custom = File(dirs.work, "$id.custom.yaml").readText()
            assertTrue(custom, custom.contains("engine/filters/@after last: songyan_lm_filter"))
            assertTrue(custom, custom.contains("translator/max_sentences: 5"))
        }

    @Test
    fun neuralModelKeepsExistingHigherMaxSentences() =
        runBlocking {
            val configured = schemaText.replace("translator:\n", "translator:\n  max_sentences: 8\n")
            val (dirs, engine) = setUp(compiled = configured)
            val model = EngineFeatureSettings.StoredFile(name = "songyan_lm_18m_q4.sylm", size = 1024, sha256 = "abc")
            val settings =
                EngineFeatureSettings(
                    typoCorrection = false,
                    neuralModels = listOf(model),
                    neural = mapOf(id to EngineFeatureSettings.NeuralChoice(model = model.name, prediction = false)),
                )

            features(dirs, settings).apply(engine)

            val custom = File(dirs.work, "$id.custom.yaml").readText()
            assertTrue(custom, custom.contains("engine/filters/@after last: songyan_lm_filter"))
            assertFalse(custom, custom.contains("translator/max_sentences:"))
        }

    @Test
    fun sygrGrammarInjectsMaxHomophonesWhenSchemaLeavesItUnset() =
        runBlocking {
            val (dirs, engine) = setUp()
            val model = "songyan_gram_2m.sygr"
            val settings =
                EngineFeatureSettings(
                    typoCorrection = false,
                    grammar = mapOf(id to EngineFeatureSettings.GrammarChoice(model = model)),
                )

            features(dirs, settings, grammarModels = setOf(model)).apply(engine)

            val custom = File(dirs.work, "$id.custom.yaml").readText()
            assertTrue(custom, custom.contains("songyan_grammar/model: \"$model\""))
            assertTrue(custom, custom.contains("translator/max_homophones: 8"))
        }

    @Test
    fun sygrGrammarPreservesExistingSchemaMaxHomophones() =
        runBlocking {
            val configured = schemaText.replace("translator:\n", "translator:\n  max_homophones: 4\n")
            val (dirs, engine) = setUp(compiled = configured)
            val model = "songyan_gram_2m.sygr"
            val settings =
                EngineFeatureSettings(
                    typoCorrection = false,
                    grammar = mapOf(id to EngineFeatureSettings.GrammarChoice(model = model)),
                )

            features(dirs, settings, grammarModels = setOf(model)).apply(engine)

            val custom = File(dirs.work, "$id.custom.yaml").readText()
            assertTrue(custom, custom.contains("songyan_grammar/model: \"$model\""))
            assertFalse(custom, custom.contains("translator/max_homophones:"))
        }

    @Test
    fun aPatchedInputMethodLibrimeRefusesFailsTheDeployment() {
        val (dirs, engine) = setUp()
        val model = "songyan_gram_2m.sygr"
        val settings =
            EngineFeatureSettings(
                grammar = mapOf(id to EngineFeatureSettings.GrammarChoice(model = model)),
            )
        engine.compiles = false
        val failure =
            runCatching {
                runBlocking { features(dirs, settings, grammarModels = setOf(model)).apply(engine) }
            }.exceptionOrNull()
        assertTrue(failure is DeployException)
    }

    @Test
    fun nonSongyanPackageIgnoresSongyanPinyinSettingsCompletely() =
        runBlocking {
            val (dirs, engine) = setUp()
            val settings =
                EngineFeatureSettings(
                    typoCorrection = false,
                    songyanPinyin =
                        SongyanPinyinSettings(
                            englishMixed = false,
                        ),
                )

            val changed = features(dirs, settings).apply(engine)

            assertTrue(changed.isEmpty())
            assertFalse(File(dirs.work, SongyanPinyinScheme.SETTINGS_FILE_NAME).exists())
            assertFalse(File(dirs.work, "$id.custom.yaml").exists())
        }

    @Test
    fun songyanPinyinSettingsNeverModifiesCustomYamlAndOverlayWritesContractV1Settings() =
        runBlocking {
            val storage =
                app.songyan.ime.storage
                    .AppStorage(temp.newFolder("storage"))
            val source = temp.newFolder("songyan-source")
            val work = temp.newFolder("songyan-work")
            val userConfig = temp.newFolder("songyan-user-config")
            val build = File(work, "build").also { it.mkdirs() }
            val spSchema = schemaText.replace("schema_id: $id", "schema_id: songyan_pinyin")
            val flypySchema = schemaText.replace("schema_id: $id", "schema_id: songyan_flypy")
            File(source, "songyan_pinyin.schema.yaml").writeText(spSchema)
            File(source, "songyan_flypy.schema.yaml").writeText(flypySchema)
            File(build, "songyan_pinyin.schema.yaml").writeText(spSchema)
            File(build, "songyan_flypy.schema.yaml").writeText(flypySchema)
            val userHandWritten = "# user custom\npatch:\n  menu/page_size: 9\n"
            File(userConfig, "songyan_pinyin.custom.yaml").writeText(userHandWritten)
            val settings =
                EngineFeatureSettings(
                    typoCorrection = false,
                    songyanPinyin =
                        SongyanPinyinSettings(
                            scriptMode = SongyanPinyinSettings.ScriptMode.TRADITIONAL_HK,
                            englishMixed = false,
                            emojiEnabled = true,
                        ),
                )
            val manifest =
                app.songyan.ime.storage.SourceManifest(
                    sourceId = "scheme-songyan",
                    kind = app.songyan.ime.storage.SourceKind.SCHEME,
                    displayName = "松烟拼音",
                    revision = "rev-1",
                    schemes =
                        listOf(
                            app.songyan.ime.storage
                                .SourceScheme("songyan_pinyin", "松烟拼音"),
                            app.songyan.ime.storage
                                .SourceScheme("songyan_flypy", "松烟双拼·小鹤"),
                        ),
                )

            DeployOverlay(storage).write(source, manifest, work, config = userConfig, features = settings)

            val settingsFile = File(work, SongyanPinyinScheme.SETTINGS_FILE_NAME)
            assertTrue(settingsFile.isFile)
            val rendered = settingsFile.readText()
            assertTrue(rendered, rendered.contains("schema_settings_version: 1"))
            assertTrue(rendered, rendered.contains("script_reset: 3"))
            assertTrue(rendered, rendered.contains("en_tag: songyan_en_disabled"))
            assertTrue(rendered, rendered.contains("emoji_reset: 1"))
            assertTrue(
                rendered,
                rendered.contains("fuzzy_algebra:\n  __include: songyan_algebra:/fuzzy_empty\n  __patch: []\n"),
            )
            // Hand-edited .custom.yaml is preserved byte-for-byte; no # Rx: songyan-pinyin-settings block is injected.
            assertEquals(userHandWritten, File(work, "songyan_pinyin.custom.yaml").readText())
            assertFalse(File(work, "songyan_flypy.custom.yaml").exists())

            val engine = FakeEngine(build)
            val changed =
                EngineFeatures(
                    settings = settings,
                    sourceDir = source,
                    workDir = work,
                    schemaIds = listOf("songyan_pinyin", "songyan_flypy"),
                    predictionDatabase = false,
                    grammarModels = emptySet(),
                ).apply(engine)
            // Songyan Pinyin settings never inject a songyan-pinyin-settings block; only the
            // filter-only neural_lm block is wired so broken-input typo repair works without .sylm.
            assertEquals(setOf("songyan_pinyin", "songyan_flypy"), changed)
            val spCustom = File(work, "songyan_pinyin.custom.yaml").readText()
            assertTrue(spCustom, spCustom.startsWith(userHandWritten))
            assertTrue(spCustom, spCustom.contains("engine/filters/@after last: songyan_lm_filter"))
            assertFalse(spCustom, spCustom.contains("translator/max_sentences"))
            assertFalse(spCustom, spCustom.contains("songyan_lm_predictor"))
            assertFalse(spCustom, spCustom.contains("songyan-pinyin-settings"))
            val flypyCustom = File(work, "songyan_flypy.custom.yaml").readText()
            assertTrue(flypyCustom, flypyCustom.contains("engine/filters/@after last: songyan_lm_filter"))
            assertFalse(flypyCustom, flypyCustom.contains("translator/max_sentences"))
        }

    @Test
    fun songyanPinyinWithoutNeuralModelWiresFilterOnlyForTypoRepairSchemas() =
        runBlocking {
            val (dirs, engine) = setUp()
            val spSchema = schemaText.replace("schema_id: $id", "schema_id: songyan_pinyin")
            val flypySchema = schemaText.replace("schema_id: $id", "schema_id: songyan_flypy")
            val mspySchema = schemaText.replace("schema_id: $id", "schema_id: songyan_mspy")
            File(dirs.source, "songyan_pinyin.schema.yaml").writeText(spSchema)
            File(dirs.source, "songyan_flypy.schema.yaml").writeText(flypySchema)
            File(dirs.source, "songyan_mspy.schema.yaml").writeText(mspySchema)
            File(engine.compiledDir, "songyan_pinyin.schema.yaml").writeText(spSchema)
            File(engine.compiledDir, "songyan_flypy.schema.yaml").writeText(flypySchema)
            File(engine.compiledDir, "songyan_mspy.schema.yaml").writeText(mspySchema)

            val settings = EngineFeatureSettings(typoCorrection = false)
            val changed =
                EngineFeatures(
                    settings = settings,
                    sourceDir = dirs.source,
                    workDir = dirs.work,
                    schemaIds = listOf("songyan_pinyin", "songyan_flypy", "songyan_mspy", id),
                    predictionDatabase = false,
                    grammarModels = emptySet(),
                ).apply(engine)

            assertEquals(setOf("songyan_pinyin", "songyan_flypy", "songyan_mspy"), changed)
            val spCustom = File(dirs.work, "songyan_pinyin.custom.yaml").readText()
            assertTrue(spCustom, spCustom.contains("engine/filters/@after last: songyan_lm_filter"))
            assertFalse(spCustom, spCustom.contains("translator/max_sentences"))
            assertFalse(spCustom, spCustom.contains("songyan_lm_predictor"))
            val mspyCustom = File(dirs.work, "songyan_mspy.custom.yaml").readText()
            assertTrue(mspyCustom, mspyCustom.contains("engine/filters/@after last: songyan_lm_filter"))
            assertFalse(File(dirs.work, "$id.custom.yaml").exists())
        }

    @Test
    fun songyanPinyinPerformanceTierEmitsTier3FlagsOnlyForSongyanPinyinSchemas() =
        runBlocking {
            val (dirs, engine) = setUp()
            val spSchema = schemaText.replace("schema_id: $id", "schema_id: songyan_pinyin")
            File(dirs.source, "songyan_pinyin.schema.yaml").writeText(spSchema)
            File(engine.compiledDir, "songyan_pinyin.schema.yaml").writeText(spSchema)
            val model = EngineFeatureSettings.StoredFile(name = "songyan-lm-30m.sylm", size = 1024, sha256 = "abc")
            val settings =
                EngineFeatureSettings(
                    typoCorrection = false,
                    neuralModels = listOf(model),
                    neural =
                        mapOf(
                            "songyan_pinyin" to EngineFeatureSettings.NeuralChoice(model = model.name),
                            id to EngineFeatureSettings.NeuralChoice(model = model.name),
                        ),
                    songyanPinyin =
                        SongyanPinyinSettings(
                            performanceTier = SongyanPinyinSettings.PerformanceTier.BALANCE,
                        ),
                )

            EngineFeatures(
                settings = settings,
                sourceDir = dirs.source,
                workDir = dirs.work,
                schemaIds = listOf("songyan_pinyin", id),
                predictionDatabase = false,
                grammarModels = emptySet(),
            ).apply(engine)

            val spCustom = File(dirs.work, "songyan_pinyin.custom.yaml").readText()
            assertTrue(spCustom, spCustom.contains("songyan_lm/tier3: true"))
            assertTrue(spCustom, spCustom.contains("songyan_lm/tier3_on_demand: false"))

            val otherCustom = File(dirs.work, "$id.custom.yaml").readText()
            assertFalse(otherCustom, otherCustom.contains("songyan_lm/tier3"))
        }

    @Test
    fun manualNeuralModelImportWhilePerformanceTierOffEnablesTier3() =
        runBlocking {
            val (dirs, engine) = setUp()
            val spSchema = schemaText.replace("schema_id: $id", "schema_id: songyan_pinyin")
            File(dirs.source, "songyan_pinyin.schema.yaml").writeText(spSchema)
            File(engine.compiledDir, "songyan_pinyin.schema.yaml").writeText(spSchema)
            val model = EngineFeatureSettings.StoredFile(name = "songyan-lm-v10.sybase", size = 1024, sha256 = "abc")
            val settings =
                EngineFeatureSettings(
                    typoCorrection = false,
                    neuralModels = listOf(model),
                    neural = mapOf("songyan_pinyin" to EngineFeatureSettings.NeuralChoice(model = model.name)),
                    songyanPinyin =
                        SongyanPinyinSettings(
                            performanceTier = SongyanPinyinSettings.PerformanceTier.OFF,
                        ),
                )

            EngineFeatures(
                settings = settings,
                sourceDir = dirs.source,
                workDir = dirs.work,
                schemaIds = listOf("songyan_pinyin"),
                predictionDatabase = false,
                grammarModels = emptySet(),
            ).apply(engine)

            val spCustom = File(dirs.work, "songyan_pinyin.custom.yaml").readText()
            assertTrue(spCustom, spCustom.contains("songyan_lm/tier3: true"))
            assertTrue(spCustom, spCustom.contains("songyan_lm/tier3_on_demand: false"))
        }
}
