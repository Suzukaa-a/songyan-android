package app.songyan.ime.content

import app.songyan.ime.packages.EngineFeatureSettings
import app.songyan.ime.packages.EngineFeatureSettings.GrammarChoice
import app.songyan.ime.packages.EngineFeatureSettings.NeuralChoice
import app.songyan.ime.packages.EngineFeatureSettings.StoredFile
import app.songyan.ime.packages.SongyanPinyinScheme
import app.songyan.ime.packages.SongyanPinyinSettings
import app.songyan.ime.packages.SongyanPinyinSettings.PerformanceTier
import app.songyan.ime.storage.AppStorage
import app.songyan.ime.storage.EngineFeatureStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SongyanPinyinManagedModelsTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun setupStore(): Pair<AppStorage, EngineFeatureStore> {
        val storage = AppStorage(tempFolder.newFolder("managed-models"))
        storage.grammarModelsDir.mkdirs()
        storage.neuralModelsDir.mkdirs()
        return storage to EngineFeatureStore(storage)
    }

    private fun writeStored(
        dir: File,
        storedName: String,
        displayName: String,
        size: Int,
        shaSeed: String,
    ): Pair<StoredFile, File> {
        val file = File(dir, storedName).apply { writeBytes(ByteArray(size) { 0x42 }) }
        val stored = StoredFile(storedName, size.toLong(), shaSeed.padEnd(64, '0'), displayName)
        return stored to file
    }

    @Test
    fun tierSwitchReclaimsSupersededManagedSylmAndPreservesCustomModels() {
        val (storage, store) = setupStore()
        val (gram12m, gram12mFile) =
            writeStored(storage.grammarModelsDir, "songyan-gram-12m.sygr", "songyan_gram_12m.sygr", 256, "1")
        val (customGram, customGramFile) =
            writeStored(storage.grammarModelsDir, "songyan-model-custom.gram", "wanxiang.gram", 128, "2")
        val (lm18m, lm18mFile) =
            writeStored(storage.neuralModelsDir, "songyan-lm-18m.sylm", "songyan_lm_18m_q4.sylm", 512, "3")
        val (lm30m, lm30mFile) =
            writeStored(storage.neuralModelsDir, "songyan-lm-30m.sylm", "songyan_lm_30m_q4.sylm", 1024, "4")
        val (customLm, customLmFile) =
            writeStored(storage.neuralModelsDir, "songyan-lm-custom.sylm", "my_custom.sylm", 2048, "5")

        val previous =
            EngineFeatureSettings(
                grammarModels = listOf(gram12m, customGram),
                grammar =
                    SongyanPinyinScheme.ALL_SCHEMA_IDS.associateWith { GrammarChoice(gram12m.name) },
                neuralModels = listOf(lm18m, lm30m, customLm),
                neural =
                    SongyanPinyinScheme.ALL_SCHEMA_IDS.associateWith { NeuralChoice(lm18m.name, true) },
                songyanPinyin = SongyanPinyinSettings(performanceTier = PerformanceTier.LIGHT),
            )

        val next =
            SongyanPinyinGatewayImpl.transitionTierSettings(
                previous = previous,
                tier = PerformanceTier.BALANCE,
                grammarStored = gram12m,
                neuralStored = lm30m,
            )
        store.lock {
            store.write(next)
            store.deleteUnnamed(next)
        }

        // All canonical Songyan Pinyin schemas including songyan_jyutping now bind 30M + 12M grammar.
        for (schemaId in SongyanPinyinScheme.ALL_SCHEMA_IDS) {
            assertEquals(gram12m.name, next.grammar[schemaId]?.model)
            assertEquals(lm30m.name, next.neural[schemaId]?.model)
        }
        assertTrue("songyan_jyutping must be bound", next.neural.containsKey("songyan_jyutping"))

        // Superseded managed 18M .sylm is removed from settings and deleted on disk.
        assertFalse(next.neuralModels.any { it.name == lm18m.name })
        assertFalse("18M .sylm must be reclaimed from disk", lm18mFile.exists())

        // Shared 12M grammar, active 30M .sylm, and all custom user-imported models stay intact.
        assertTrue(gram12mFile.isFile)
        assertTrue(lm30mFile.isFile)
        assertTrue(customGramFile.isFile)
        assertTrue(customLmFile.isFile)
        assertTrue(next.grammarModels.any { it.name == customGram.name })
        assertTrue(next.neuralModels.any { it.name == customLm.name })
        assertEquals(256L + 1024L, SongyanPinyinGatewayImpl.downloadedManagedBytes(next, store))
    }

    @Test
    fun switchingTierOffReclaimsUnusedManagedModelsWhileKeepingThirdPartyRefsAndCustomModels() {
        val (storage, store) = setupStore()
        val (gram12m, gram12mFile) =
            writeStored(storage.grammarModelsDir, "songyan-gram-12m.sygr", "songyan_gram_12m.sygr", 300, "1")
        val (lm30m, lm30mFile) =
            writeStored(storage.neuralModelsDir, "songyan-lm-30m.sylm", "songyan_lm_30m_q4.sylm", 900, "2")
        val (customLm, customLmFile) =
            writeStored(storage.neuralModelsDir, "songyan-lm-custom.sylm", "custom_user.sylm", 700, "3")

        // Third-party scheme rime_ice explicitly binds gram12m; only songyan-pinyin uses lm30m.
        val previous =
            EngineFeatureSettings(
                grammarModels = listOf(gram12m),
                grammar =
                    SongyanPinyinScheme.ALL_SCHEMA_IDS.associateWith { GrammarChoice(gram12m.name) } +
                        ("rime_ice" to GrammarChoice(gram12m.name)),
                neuralModels = listOf(lm30m, customLm),
                neural = SongyanPinyinScheme.ALL_SCHEMA_IDS.associateWith { NeuralChoice(lm30m.name, true) },
                songyanPinyin = SongyanPinyinSettings(performanceTier = PerformanceTier.BALANCE),
            )

        val next =
            SongyanPinyinGatewayImpl.transitionTierSettings(
                previous = previous,
                tier = PerformanceTier.OFF,
                grammarStored = null,
                neuralStored = null,
            )
        store.lock {
            store.write(next)
            store.deleteUnnamed(next)
        }

        assertEquals(PerformanceTier.OFF, next.songyanPinyin.performanceTier)
        for (schemaId in SongyanPinyinScheme.ALL_SCHEMA_IDS) {
            assertNull(next.grammar[schemaId])
            assertNull(next.neural[schemaId])
        }
        // Unused managed lm30m is deleted from disk.
        assertFalse(lm30mFile.exists())
        // Managed gram12m is preserved because rime_ice still references it.
        assertTrue(gram12mFile.isFile)
        assertEquals(gram12m.name, next.grammar["rime_ice"]?.model)
        // Custom user model is preserved untouched.
        assertTrue(customLmFile.isFile)
        assertTrue(next.neuralModels.any { it.name == customLm.name })
    }

    @Test
    fun clearManagedModelSettingsFreesAllManagedFilesAndPreservesCustomUserModels() {
        val (storage, store) = setupStore()
        val (gram12m, gram12mFile) =
            writeStored(storage.grammarModelsDir, "songyan-gram-12m.sygr", "songyan_gram_12m.sygr", 500, "1")
        val (lm18m, lm18mFile) =
            writeStored(storage.neuralModelsDir, "songyan-lm-18m.sylm", "songyan_lm_18m_q4.sylm", 600, "2")
        val (customLm, customLmFile) =
            writeStored(storage.neuralModelsDir, "songyan-lm-custom.sylm", "my_custom.sylm", 1200, "3")

        val previous =
            EngineFeatureSettings(
                grammarModels = listOf(gram12m),
                grammar = SongyanPinyinScheme.ALL_SCHEMA_IDS.associateWith { GrammarChoice(gram12m.name) },
                neuralModels = listOf(lm18m, customLm),
                neural = SongyanPinyinScheme.ALL_SCHEMA_IDS.associateWith { NeuralChoice(lm18m.name, true) },
                songyanPinyin = SongyanPinyinSettings(performanceTier = PerformanceTier.LIGHT),
            )
        assertEquals(500L + 600L, SongyanPinyinGatewayImpl.downloadedManagedBytes(previous, store))

        val cleared = SongyanPinyinGatewayImpl.clearManagedModelSettings(previous)
        store.lock {
            store.write(cleared)
            store.deleteUnnamed(cleared)
        }

        assertEquals(PerformanceTier.OFF, cleared.songyanPinyin.performanceTier)
        assertFalse(gram12mFile.exists())
        assertFalse(lm18mFile.exists())
        assertTrue(customLmFile.isFile)
        assertEquals(0L, SongyanPinyinGatewayImpl.downloadedManagedBytes(cleared, store))
    }
}
