package app.songyan.ime.packages

import app.songyan.ime.keyboard.layout.CompactFold
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SongyanPinyinSettingsTest {
    @Test
    fun detectionGateMatchesOnlySongyanPinyinAndCanonicalSchemasIncludingJyutping() {
        assertEquals(
            listOf(
                "songyan_pinyin",
                "songyan_flypy",
                "songyan_double_pinyin",
                "songyan_mspy",
                "songyan_jyutping",
            ),
            SongyanPinyinScheme.ALL_SCHEMA_IDS,
        )
        assertTrue(SongyanPinyinScheme.isKnownSchema("songyan_jyutping"))
        assertTrue(SongyanPinyinScheme.supportsTypoRepair("songyan_jyutping"))
        assertTrue(SongyanPinyinScheme.isSongyanPinyin(listOf("songyan_pinyin")))
        assertTrue(
            SongyanPinyinScheme.isSongyanPinyin(
                listOf("songyan_pinyin", "songyan_flypy", "songyan_double_pinyin", "songyan_mspy", "songyan_jyutping"),
            ),
        )
        assertEquals(
            listOf("songyan_pinyin", "songyan_flypy", "songyan_jyutping"),
            SongyanPinyinScheme.targetSchemaIds(
                listOf("songyan_pinyin", "songyan_flypy", "songyan_jyutping", "songyan_t9"),
            ),
        )

        // Built-in basic pinyin and third-party schemes must never trigger dedicated UI or settings.
        assertFalse(SongyanPinyinScheme.isSongyanPinyin(listOf("songyan_quanpin")))
        assertFalse(SongyanPinyinScheme.isSongyanPinyin(listOf("rime_ice", "double_pinyin_flypy")))
        assertFalse(SongyanPinyinScheme.isSongyanPinyin(listOf("rime_frost")))
        assertFalse(SongyanPinyinScheme.isSongyanPinyin(listOf("wanxiang")))
        assertFalse(SongyanPinyinScheme.isSongyanPinyin(listOf("luna_pinyin")))
        assertFalse(SongyanPinyinScheme.isSongyanPinyin(emptyList()))
        assertFalse(SongyanPinyinScheme.isSongyanPinyin(listOf("songyan_flypy")))
        assertFalse(SongyanPinyinScheme.isKnownSchema("songyan_t9"))
        assertFalse(SongyanPinyinScheme.isKnownSchema("songyan_sogou"))
        assertFalse(SongyanPinyinScheme.isKnownSchema("songyan_abc"))
        assertFalse(SongyanPinyinScheme.isKnownSchema("songyan_ziguang"))
    }

    @Test
    fun sourceDetectionRequiresExactSchemaIdAndValidManifestWhenPresent() {
        val validSchema = "schema:\n  schema_id: songyan_pinyin\n".toByteArray()
        val validManifest = "id: songyan-pinyin\nschemaSettingsContractVersion: 1\n".toByteArray()
        val wrongManifest = "id: other-pinyin\nschemaSettingsContractVersion: 1\n".toByteArray()
        val spoofedSchema = "schema:\n  schema_id: rime_ice\n".toByteArray()

        assertTrue(SongyanPinyinScheme.isSongyanPinyinSource(mapOf("songyan_pinyin.schema.yaml" to validSchema)))
        assertTrue(
            SongyanPinyinScheme.isSongyanPinyinSource(
                mapOf("songyan_pinyin.schema.yaml" to validSchema, "manifest.yaml" to validManifest),
            ),
        )
        assertFalse(
            SongyanPinyinScheme.isSongyanPinyinSource(
                mapOf("songyan_pinyin.schema.yaml" to validSchema, "manifest.yaml" to wrongManifest),
            ),
        )
        assertFalse(SongyanPinyinScheme.isSongyanPinyinSource(mapOf("songyan_pinyin.schema.yaml" to spoofedSchema)))
        assertFalse(SongyanPinyinScheme.isSongyanPinyinSource(emptyMap()))
    }

    @Test
    fun renderedYamlMatchesFrozenContractV1AndRoundTripsCleanly() {
        val defaultsYaml = SongyanPinyinPatch.renderSettingsYaml(SongyanPinyinSettings.DEFAULT)
        assertTrue(defaultsYaml, defaultsYaml.contains("schema_settings_version: 1\n"))
        assertTrue(defaultsYaml, defaultsYaml.contains("script_reset: 0\n"))
        assertTrue(defaultsYaml, defaultsYaml.contains("zh_tw_opencc_config: s2tw.json\n"))
        assertTrue(defaultsYaml, defaultsYaml.contains("full_shape_reset: 0\n"))
        assertTrue(defaultsYaml, defaultsYaml.contains("ascii_punct_reset: 0\n"))
        assertTrue(
            defaultsYaml,
            defaultsYaml.contains("punct_half_shape:\n  __include: songyan_symbols:/half_shape_paired\n"),
        )
        assertTrue(defaultsYaml, defaultsYaml.contains("emoji_reset: 0\n"))
        assertTrue(defaultsYaml, defaultsYaml.contains("en_tag: abc\n"))
        assertTrue(defaultsYaml, defaultsYaml.contains("en_initial_quality: 1.2\n"))
        assertTrue(defaultsYaml, defaultsYaml.contains("date_enabled: true\n"))
        assertTrue(
            defaultsYaml,
            defaultsYaml.contains("fuzzy_algebra:\n  __include: songyan_algebra:/fuzzy_empty\n  __patch: []\n"),
        )
        assertTrue(
            defaultsYaml,
            defaultsYaml.contains(
                "songyan_grammar:\n  edge_penalty: -8.0\n  no_model_edge_penalty: -5.0\n  max_homophones: 8\n",
            ),
        )
        assertTrue(defaultsYaml, defaultsYaml.contains("songyan_lm:\n  sentence_prior_weight: 0.25\n"))
        assertEquals(SongyanPinyinSettings.DEFAULT, SongyanPinyinPatch.parseSettingsYaml(defaultsYaml))

        val custom =
            SongyanPinyinSettings(
                scriptMode = SongyanPinyinSettings.ScriptMode.TRADITIONAL_TW,
                taiwanPhrases = true,
                fullShape = true,
                englishMixed = false,
                emojiEnabled = true,
                punctuationMode = SongyanPinyinSettings.PunctuationMode.ENGLISH_HALF,
                pairedPunctuationStyle = SongyanPinyinSettings.PairedPunctuationStyle.CORNER,
                quickDateTime = false,
                cantoneseLexicon = true,
            )
        val customYaml = SongyanPinyinPatch.renderSettingsYaml(custom)
        assertTrue(customYaml, customYaml.contains("translator_patch:\n  dictionary: songyan_pinyin_yue\n"))
        assertTrue(customYaml, customYaml.contains("script_reset: 2\n"))
        assertTrue(customYaml, customYaml.contains("zh_tw_opencc_config: s2twp.json\n"))
        assertTrue(customYaml, customYaml.contains("full_shape_reset: 1\n"))
        assertTrue(customYaml, customYaml.contains("ascii_punct_reset: 1\n"))
        assertTrue(customYaml, customYaml.contains("  __include: songyan_symbols:/half_shape_corner\n"))
        assertTrue(customYaml, customYaml.contains("emoji_reset: 1\n"))
        assertTrue(customYaml, customYaml.contains("en_tag: songyan_en_disabled\n"))
        assertTrue(customYaml, customYaml.contains("date_enabled: false\n"))
        assertTrue(
            customYaml,
            customYaml.contains("fuzzy_algebra:\n  __include: songyan_algebra:/fuzzy_empty\n  __patch: []\n"),
        )
        assertEquals(custom.normalized(), SongyanPinyinPatch.parseSettingsYaml(customYaml))

        // Verify HK script_reset == 3 and Traditional == 1 per Contract v1.
        assertEquals(1, SongyanPinyinSettings.ScriptMode.TRADITIONAL.resetValue)
        assertEquals(2, SongyanPinyinSettings.ScriptMode.TRADITIONAL_TW.resetValue)
        assertEquals(3, SongyanPinyinSettings.ScriptMode.TRADITIONAL_HK.resetValue)
    }

    @Test
    fun applyToFilesWritesOnlyAppSettingsYamlAndNeverModifiesCustomYaml() {
        val userMain = "# Hand-written user rules\npatch:\n  menu/page_size: 9\n  date_enabled: true\n"
        val userFlypy = "# Flypy user rules\npatch:\n  menu/page_size: 7\n"
        val existing =
            mapOf(
                "songyan_pinyin.custom.yaml" to userMain.toByteArray(),
                "songyan_flypy.custom.yaml" to userFlypy.toByteArray(),
            )
        val settings =
            SongyanPinyinSettings(
                scriptMode = SongyanPinyinSettings.ScriptMode.TRADITIONAL_HK,
                englishMixed = false,
                emojiEnabled = true,
            )

        val out =
            SongyanPinyinPatch.applyToFiles(
                existingFiles = existing,
                settings = settings,
                schemaIds = listOf("songyan_pinyin", "songyan_flypy"),
            )

        // User .custom.yaml files are NEVER modified byte-for-byte.
        assertEquals(userMain, out.getValue("songyan_pinyin.custom.yaml").toString(Charsets.UTF_8))
        assertEquals(userFlypy, out.getValue("songyan_flypy.custom.yaml").toString(Charsets.UTF_8))
        // Only songyan_app_settings.yaml is written.
        val artifact = out.getValue(SongyanPinyinScheme.SETTINGS_FILE_NAME).toString(Charsets.UTF_8)
        assertEquals(settings.normalized(), SongyanPinyinPatch.parseSettingsYaml(artifact))
        assertTrue(artifact, artifact.contains("script_reset: 3\n"))

        // Non-songyan-pinyin packages stay completely untouched.
        val nonSongyan = mapOf("rime_ice.custom.yaml" to userMain.toByteArray())
        val untouched = SongyanPinyinPatch.applyToFiles(nonSongyan, settings, listOf("rime_ice"))
        assertEquals(nonSongyan.keys, untouched.keys)
        assertEquals(userMain, untouched.getValue("rime_ice.custom.yaml").toString(Charsets.UTF_8))
    }

    @Test
    fun readOnlyUserOwnedDetectionIdentifiesCustomYamlOverrides() {
        val userCustom =
            """
            patch:
              speller/algebra/+:
                - derive/^z/zh/
              zh_tw/opencc_config: custom.json
              songyan_en/initial_quality: 0.5
              emoji/opencc_config: my_emoji.json
              punctuator/half_shape: {}
              songyan_date/enabled: false
              translator/dictionary: custom_dict
              menu/page_size: 8
            """.trimIndent() + "\n"

        val owned = SongyanPinyinPatch.userOwnedFeatures(userCustom.toByteArray())
        assertEquals(SongyanPinyinSettings.FeatureGroup.entries.toSet(), owned)

        // Unrelated keys like menu/page_size must not mark any feature group as user-owned.
        val unrelated = "patch:\n  menu/page_size: 9\n  songyan_grammar/edge_penalty: -3.5\n"
        assertTrue(SongyanPinyinPatch.userOwnedFeatures(unrelated.toByteArray()).isEmpty())
    }

    @Test
    fun compactSchemaAdapterAcceptsSongyanPinyinForPhone9AndMerged14() {
        // Compiled form matching Track 2's songyan_pinyin.schema.yaml + songyan_base.yaml
        // (script_translator primary + table_translator@songyan_en + lua_translator@*songyan_date).
        val compiled =
            """
            schema:
              schema_id: songyan_pinyin
              name: 松烟拼音
              dependencies:
                - songyan_en
            engine:
              processors:
                - ascii_composer
                - recognizer
                - key_binder
                - speller
                - punctuator
                - selector
                - navigator
                - express_editor
              segmentors:
                - ascii_segmentor
                - matcher
                - abc_segmentor
                - punct_segmentor
                - fallback_segmentor
              translators:
                - punct_translator
                - script_translator
                - table_translator@songyan_en
                - lua_translator@*songyan_date
              filters:
                - simplifier@zht
                - simplifier@zh_tw
                - simplifier@zh_hk
                - simplifier@emoji
                - uniquifier
            speller:
              alphabet: zyxwvutsrqponmlkjihgfedcba
              delimiter: " '"
              algebra:
                - abbrev/^([a-z]).+$/$1/
            translator:
              dictionary: songyan_pinyin
              prism: songyan_pinyin
              user_dict: songyan_pinyin
            songyan_en:
              dictionary: songyan_en
              tag: abc
            keyboard_adapter_source: canonical_pinyin
            """.trimIndent().toByteArray(Charsets.UTF_8)

        assertEquals(
            CompactSchemaAdapter.Adaptability.Adaptable,
            CompactSchemaAdapter.adaptability(compiled, "songyan_pinyin"),
        )
        val projection =
            CompactSchemaAdapter.SourceProjection(
                sourceSchema = "songyan_pinyin",
                translatorNamespace = "translator",
                dictionary = "songyan_pinyin",
                alphabet = "zyxwvutsrqponmlkjihgfedcba",
                algebra = listOf("abbrev/^([a-z]).+$/$1/"),
                separator = " ",
                declaration = "canonical_pinyin",
                producerClass = "script_translator",
                syllables =
                    listOf("a", "ai", "an", "ba", "ni", "hao", "zhong", "guo", "song", "yan").map { token ->
                        CompactSchemaAdapter.ProjectedSyllable(
                            token = token,
                            spellings =
                                listOf(
                                    CompactSchemaAdapter.ProjectedSpelling(
                                        text = token,
                                        isNormal = true,
                                        isCorrection = false,
                                    ),
                                ),
                        )
                    },
            )
        val plan = CompactSchemaAdapter.CompanionPlan(compiled, "songyan_pinyin", projection, " '")
        val generated = plan.companions(listOf(CompactFold.PHONE9, CompactFold.MERGED14))
        val phone9Id = CompactSchemaAdapter.identifier("songyan_pinyin", CompactFold.PHONE9)
        val merged14Id = CompactSchemaAdapter.identifier("songyan_pinyin", CompactFold.MERGED14)
        assertNotNull(generated["$phone9Id.schema.yaml"])
        assertNotNull(generated["$merged14Id.schema.yaml"])
    }

    @Test
    fun optionBPackagedArchiveEnablesOnlyFullPinyinWhileKeepingAllFourSchemasDiscoverable() {
        val manifestYaml =
            """
            formatVersion: 1
            id: songyan-pinyin
            version: 1.0.0
            kind: schema
            name: 松烟拼音
            schemaSettingsContractVersion: 1
            settingsFile: songyan_app_settings.yaml
            entrypoints:
              primarySchema: songyan_pinyin
              schemas:
                - songyan_pinyin
                - songyan_flypy
                - songyan_double_pinyin
                - songyan_mspy
            """.trimIndent() + "\n"
        val defaultYaml =
            """
            config_version: "1.0"
            schema_list:
              - schema: songyan_pinyin
            """.trimIndent() + "\n"
        val dictYaml = "---\nname: songyan_pinyin\nversion: '1'\n...\n松\tsong\n烟\tyan\n"
        val entries =
            linkedMapOf(
                "songyan-pinyin/manifest.yaml" to manifestYaml,
                "songyan-pinyin/default.yaml" to defaultYaml,
                "songyan-pinyin/songyan_app_settings.yaml" to
                    SongyanPinyinPatch.renderSettingsYaml(SongyanPinyinSettings.DEFAULT),
                "songyan-pinyin/songyan_algebra.yaml" to "fuzzy_empty: []\n",
                "songyan-pinyin/songyan_symbols.yaml" to "half_shape_paired: {}\n",
                "songyan-pinyin/songyan_pinyin.dict.yaml" to dictYaml,
                "songyan-pinyin/songyan_pinyin.schema.yaml" to
                    minimalSchema("songyan_pinyin", "松烟拼音", "songyan_pinyin"),
                "songyan-pinyin/songyan_flypy.schema.yaml" to
                    minimalSchema("songyan_flypy", "松烟小鹤双拼", "songyan_pinyin"),
                "songyan-pinyin/songyan_double_pinyin.schema.yaml" to
                    minimalSchema("songyan_double_pinyin", "松烟自然码双拼", "songyan_pinyin"),
                "songyan-pinyin/songyan_mspy.schema.yaml" to
                    minimalSchema("songyan_mspy", "松烟微软双拼", "songyan_pinyin"),
            )

        val scratch = Files.createTempDirectory("songyan-option-b").toFile()
        try {
            val archive = File(scratch, "songyan-pinyin.zip")
            archive.writeBytes(buildZip(entries))
            val prepared = SchemePackageImportBuilder.prepare(archive, File(scratch, "out"))

            // Option B: default.yaml enables ONLY songyan_pinyin so first deploy compiles a single prism.
            assertEquals(listOf("songyan_pinyin"), prepared.schemaIds)
            assertTrue(SongyanPinyinScheme.isSongyanPinyin(prepared.schemaIds))

            val rootFiles =
                prepared.root
                    .listFiles()
                    .orEmpty()
                    .filter { it.isFile }
                    .associate { it.name to it.readBytes() }
            assertTrue(SongyanPinyinScheme.isSongyanPinyinSource(rootFiles))

            // All 4 canonical input methods remain staged and discoverable in the package root.
            val discoveredSchemas =
                rootFiles.keys
                    .filter { it.endsWith(".schema.yaml") }
                    .map { it.removeSuffix(".schema.yaml") }
            assertEquals(
                listOf("songyan_pinyin", "songyan_flypy", "songyan_double_pinyin", "songyan_mspy"),
                SongyanPinyinScheme.targetSchemaIds(discoveredSchemas),
            )
        } finally {
            scratch.deleteRecursively()
        }
    }

    @Test
    fun legacyJsonWithFuzzyPairsDecodesCleanly() {
        val legacyJson = """{"fuzzyPairs":["z-zh","uan-uang"],"englishMixed":false}"""
        val decoded = SongyanPinyinSettings.decode(legacyJson)
        assertFalse(decoded.englishMixed)
    }

    @Test
    fun performanceTiersDefineExactModelFilesUrlsAndTier3Flags() {
        assertTrue(
            SongyanPinyinSettings.PerformanceTier.OFF
                .requiredFiles()
                .isEmpty(),
        )
        assertFalse(SongyanPinyinSettings.PerformanceTier.OFF.tier3Enabled)
        assertFalse(SongyanPinyinSettings.PerformanceTier.OFF.tier3OnDemand)

        val light = SongyanPinyinSettings.PerformanceTier.LIGHT
        assertEquals(
            listOf("songyan_gram_12m.sygr", "songyan_lm_18m_q4.sylm"),
            light.requiredFiles().map { it.fileName },
        )
        assertTrue(light.tier3Enabled)
        assertFalse(light.tier3OnDemand)

        val balance = SongyanPinyinSettings.PerformanceTier.BALANCE
        assertEquals(
            listOf("songyan_gram_12m.sygr", "songyan_lm_30m_q4.sylm"),
            balance.requiredFiles().map { it.fileName },
        )
        assertTrue(balance.tier3Enabled)
        assertFalse(balance.tier3OnDemand)

        val aggressive = SongyanPinyinSettings.PerformanceTier.AGGRESSIVE
        assertEquals(
            listOf("songyan_gram_12m.sygr", "songyan_lm_50m_q4.sylm"),
            aggressive.requiredFiles().map { it.fileName },
        )
        assertTrue(aggressive.tier3Enabled)
        assertFalse(aggressive.tier3OnDemand)
        assertTrue(
            aggressive.requiredFiles().all {
                it.url.startsWith("https://huggingface.co/Suzukaa-a/songyan-lm/resolve/main/models/")
            },
        )

        // Shared 12M grammar model is reused when already installed locally.
        assertEquals(
            listOf("songyan_lm_30m_q4.sylm"),
            balance.missingFiles(setOf("songyan_gram_12m.sygr"), emptySet()).map { it.fileName },
        )
        assertTrue(
            balance.missingFiles(setOf("songyan_gram_12m.sygr"), setOf("songyan_lm_30m_q4.sylm")).isEmpty(),
        )

        val balanceYaml =
            SongyanPinyinPatch.renderSettingsYaml(
                SongyanPinyinSettings(performanceTier = SongyanPinyinSettings.PerformanceTier.BALANCE),
            )
        assertTrue(balanceYaml, balanceYaml.contains("  tier3: true\n"))
        assertTrue(balanceYaml, balanceYaml.contains("  tier3_on_demand: false\n"))

        val lightYaml =
            SongyanPinyinPatch.renderSettingsYaml(
                SongyanPinyinSettings(performanceTier = SongyanPinyinSettings.PerformanceTier.LIGHT),
            )
        assertTrue(lightYaml, lightYaml.contains("  tier3: true\n"))
        assertTrue(lightYaml, lightYaml.contains("  tier3_on_demand: false\n"))
    }

    @Test
    fun managedModelRecognitionAndUpgradePendingDetectionHandleLegacyV9AndV10Specs() {
        assertTrue(SongyanPinyinPatchContract.isManagedGrammarFileName("songyan_gram_12m.sygr"))
        assertTrue(SongyanPinyinPatchContract.isManagedGrammarFileName("SONGYAN_GRAM_12M.SYGR"))
        assertFalse(SongyanPinyinPatchContract.isManagedGrammarFileName("wanxiang-lts-zh-hans.gram"))

        assertTrue(SongyanPinyinPatchContract.isManagedNeuralFileName("songyan_lm_18m_q4.sylm"))
        assertTrue(SongyanPinyinPatchContract.isManagedNeuralFileName("songyan_lm_30m_q4.sylm"))
        assertTrue(SongyanPinyinPatchContract.isManagedNeuralFileName("songyan_lm_50m_q4.sylm"))
        assertTrue(SongyanPinyinPatchContract.isLegacyV9NeuralFileName("songyan_lm_30m_q4.sylm"))
        assertFalse(SongyanPinyinPatchContract.isManagedNeuralFileName("my_custom_model.sybase"))
        assertFalse(SongyanPinyinPatchContract.isLegacyV9NeuralFileName("my_custom_model.sybase"))

        val lightSpecs = SongyanPinyinSettings.PerformanceTier.LIGHT.requiredFiles()
        assertEquals(
            listOf(
                SongyanPinyinSettings.ModelFileKind.GRAMMAR,
                SongyanPinyinSettings.ModelFileKind.LANGUAGE_MODEL,
            ),
            lightSpecs.map { it.kind },
        )

        // OFF never reports a pending managed upgrade.
        assertFalse(
            SongyanPinyinSettings.PerformanceTier.OFF.hasManagedUpgradePending(
                activeNeuralFileName = "songyan_lm_30m_q4.sylm",
                installedGrammarNames = emptySet(),
                installedNeuralNames = emptySet(),
            ),
        )

        // Current v9 BALANCE tier with both files installed has no pending upgrade.
        assertFalse(
            SongyanPinyinSettings.PerformanceTier.BALANCE.hasManagedUpgradePending(
                activeNeuralFileName = "songyan_lm_30m_q4.sylm",
                installedGrammarNames = setOf("songyan_gram_12m.sygr"),
                installedNeuralNames = setOf("songyan_lm_30m_q4.sylm"),
            ),
        )

        // Simulated v10 tier spec (.sybase + .sypack): user still on legacy v9 .sylm triggers pending upgrade.
        val v10TargetFiles =
            listOf(
                SongyanPinyinSettings.ModelFileSpec(
                    fileName = "songyan_omni_v10_s.sybase",
                    url = SongyanPinyinPatchContract.MODEL_BASE_URL + "songyan_omni_v10_s.sybase",
                    approxBytes = 24_000_000L,
                    kind = SongyanPinyinSettings.ModelFileKind.LANGUAGE_MODEL,
                ),
                SongyanPinyinSettings.ModelFileSpec(
                    fileName = "songyan_pack_yue.sypack",
                    url = SongyanPinyinPatchContract.MODEL_BASE_URL + "songyan_pack_yue.sypack",
                    approxBytes = 3_000_000L,
                    kind = SongyanPinyinSettings.ModelFileKind.LANGUAGE_PACK,
                ),
            )
        assertTrue(
            SongyanPinyinSettings.PerformanceTier.BALANCE.hasManagedUpgradePending(
                activeNeuralFileName = "songyan_lm_30m_q4.sylm",
                installedGrammarNames = setOf("songyan_gram_12m.sygr"),
                installedNeuralNames = setOf("songyan_lm_30m_q4.sylm"),
                installedPackNames = emptySet(),
                targetFiles = v10TargetFiles,
            ),
        )
        // Missing pack alone also flags pending upgrade even when base model is already installed.
        assertTrue(
            SongyanPinyinSettings.PerformanceTier.BALANCE.hasManagedUpgradePending(
                activeNeuralFileName = "songyan_omni_v10_s.sybase",
                installedGrammarNames = emptySet(),
                installedNeuralNames = setOf("songyan_omni_v10_s.sybase"),
                installedPackNames = emptySet(),
                targetFiles = v10TargetFiles,
            ),
        )
        // Once both .sybase and .sypack are present, upgrade is no longer pending.
        assertFalse(
            SongyanPinyinSettings.PerformanceTier.BALANCE.hasManagedUpgradePending(
                activeNeuralFileName = "songyan_omni_v10_s.sybase",
                installedGrammarNames = emptySet(),
                installedNeuralNames = setOf("songyan_omni_v10_s.sybase"),
                installedPackNames = setOf("songyan_pack_yue.sypack"),
                targetFiles = v10TargetFiles,
            ),
        )
    }

    @Test
    fun manifestVersionParsingAndUpdateComparison() {
        assertEquals(
            "1.0.6",
            SongyanPinyinScheme.parseManifestVersion("id: songyan-pinyin\nversion: 1.0.6\n"),
        )
        assertEquals(
            "1.0.5",
            SongyanPinyinScheme.parseManifestVersion("version: \"v1.0.5\"\n"),
        )
        assertEquals(null, SongyanPinyinScheme.parseManifestVersion("id: songyan-pinyin\n"))
        assertEquals(null, SongyanPinyinScheme.parseManifestVersion("not: [valid"))

        // Older or missing installed versions prompt for update; equal or newer versions do not.
        assertTrue(SongyanPinyinScheme.isUpdateAvailable(null, "1.0.6"))
        assertTrue(SongyanPinyinScheme.isUpdateAvailable("", "1.0.6"))
        assertTrue(SongyanPinyinScheme.isUpdateAvailable("1.0.5", "1.0.6"))
        assertTrue(SongyanPinyinScheme.isUpdateAvailable("v1.0.5", "1.0.6"))
        assertTrue(SongyanPinyinScheme.isUpdateAvailable("1.0", "1.0.6"))
        assertFalse(SongyanPinyinScheme.isUpdateAvailable("1.0.6", "1.0.6"))
        assertFalse(SongyanPinyinScheme.isUpdateAvailable("v1.0.6", "1.0.6"))
        assertFalse(SongyanPinyinScheme.isUpdateAvailable("1.0.7", "1.0.6"))
        assertFalse(SongyanPinyinScheme.isUpdateAvailable("1.0.10", "1.0.6"))
        assertFalse(SongyanPinyinScheme.isUpdateAvailable("1.1.0", "1.0.6"))
        assertFalse(SongyanPinyinScheme.isUpdateAvailable("2.0.0", "1.0.6"))
    }

    private fun minimalSchema(
        schemaId: String,
        name: String,
        dictionary: String,
    ): String =
        """
        schema:
          schema_id: $schemaId
          name: $name
        engine:
          translators:
            - script_translator
        translator:
          dictionary: $dictionary
        """.trimIndent() + "\n"

    private fun buildZip(entries: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((path, content) in entries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
