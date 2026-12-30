package app.songyan.ime.engine

import app.songyan.ime.content.SongyanPinyinGatewayImpl
import app.songyan.ime.packages.EngineFeatureSettings
import app.songyan.ime.packages.ModelFailureEntry
import app.songyan.ime.packages.ModelLoadFailure
import app.songyan.ime.packages.ModelRuntimeReceipt
import app.songyan.ime.packages.SongyanPinyinPatchContract
import app.songyan.ime.packages.SongyanPinyinSettings
import app.songyan.ime.packages.SongyanPinyinSettings.PerformanceTier
import app.songyan.ime.settings.state.DegradedModelNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelRuntimeReceiptUpdateTest {
    @Test
    fun switchingToSchemaWithoutModelsPreservesBothFailureSlots() {
        val initial =
            ModelRuntimeReceipt(
                neural = ModelFailureEntry(file = "lm.sylm", outcome = ModelLoadFailure.DAMAGED),
                grammar = ModelFailureEntry(file = "gram.sygr", outcome = ModelLoadFailure.RETRYABLE),
            )

        // Switching to a schema that uses neither model must not clear either warning.
        val afterPlainSchema =
            ImeEngineRuntime.nextRuntimeReceipt(
                current = initial,
                neuralFile = null,
                neuralFailure = null,
                grammarFile = null,
                grammarFailure = null,
            )
        assertEquals(initial, afterPlainSchema)

        // Loading a different neural file successfully must not clear the failing file's slot.
        val afterDifferentNeural =
            ImeEngineRuntime.nextRuntimeReceipt(
                current = afterPlainSchema,
                neuralFile = "other.sylm",
                neuralFailure = null,
                grammarFile = null,
                grammarFailure = null,
            )
        assertEquals(initial, afterDifferentNeural)

        // Loading the failing neural file successfully clears ONLY the neural slot.
        val afterNeuralRecovered =
            ImeEngineRuntime.nextRuntimeReceipt(
                current = afterDifferentNeural,
                neuralFile = "lm.sylm",
                neuralFailure = null,
                grammarFile = null,
                grammarFailure = null,
            )
        assertNull(afterNeuralRecovered.neural)
        assertEquals(initial.grammar, afterNeuralRecovered.grammar)

        // Loading the failing grammar file successfully clears the grammar slot too.
        val afterBothRecovered =
            ImeEngineRuntime.nextRuntimeReceipt(
                current = afterNeuralRecovered,
                neuralFile = null,
                neuralFailure = null,
                grammarFile = "gram.sygr",
                grammarFailure = null,
            )
        assertTrue(afterBothRecovered.isEmpty)
    }

    @Test
    fun resolveDegradedModelNoticeDistinguishesManagedAndUserImported() {
        val managedLm =
            EngineFeatureSettings.StoredFile(
                name = SongyanPinyinPatchContract.SONGYAN_LM_30M_FILE,
                size = 100L,
                sha256 = "a".repeat(64),
            )
        val userGram =
            EngineFeatureSettings.StoredFile(
                name = "custom_gram.sygr",
                size = 50L,
                sha256 = "b".repeat(64),
            )
        val settings =
            EngineFeatureSettings(
                neuralModels = listOf(managedLm),
                grammarModels = listOf(userGram),
                neural = mapOf("songyan_pinyin" to EngineFeatureSettings.NeuralChoice(managedLm.name)),
                grammar = mapOf("songyan_pinyin" to EngineFeatureSettings.GrammarChoice(userGram.name)),
                songyanPinyin = SongyanPinyinSettings(performanceTier = PerformanceTier.OFF),
            )

        // Managed neural failure -> isUserImported = false.
        val managedNotice =
            SongyanPinyinGatewayImpl.resolveDegradedModelNotice(
                settings = settings,
                receipt =
                    ModelRuntimeReceipt(
                        neural = ModelFailureEntry(managedLm.name, ModelLoadFailure.DAMAGED),
                    ),
            )
        assertEquals(
            DegradedModelNotice(outcome = ModelLoadFailure.DAMAGED, isUserImported = false),
            managedNotice,
        )

        // User-imported grammar failure -> isUserImported = true even when performanceTier is OFF.
        val userNotice =
            SongyanPinyinGatewayImpl.resolveDegradedModelNotice(
                settings = settings,
                receipt =
                    ModelRuntimeReceipt(
                        grammar = ModelFailureEntry(userGram.name, ModelLoadFailure.DAMAGED),
                    ),
            )
        assertEquals(
            DegradedModelNotice(outcome = ModelLoadFailure.DAMAGED, isUserImported = true),
            userNotice,
        )

        // Failure on a model not bound to any songyan-pinyin schema is ignored in Songyan Pinyin Settings.
        val unrelatedNotice =
            SongyanPinyinGatewayImpl.resolveDegradedModelNotice(
                settings =
                    settings.copy(
                        neural = mapOf("rime_ice" to EngineFeatureSettings.NeuralChoice(managedLm.name)),
                        grammar = emptyMap(),
                    ),
                receipt =
                    ModelRuntimeReceipt(
                        neural = ModelFailureEntry(managedLm.name, ModelLoadFailure.DAMAGED),
                    ),
            )
        assertNull(unrelatedNotice)
    }

    @Test
    fun repairDamagedManagedModelsOnlyTargetsDamagedManagedFileAndPreservesSelections() {
        val managedLm =
            EngineFeatureSettings.StoredFile(
                name = SongyanPinyinPatchContract.SONGYAN_LM_30M_FILE,
                size = 100L,
                sha256 = "a".repeat(64),
            )
        val userGram =
            EngineFeatureSettings.StoredFile(
                name = "my_custom.sygr",
                size = 50L,
                sha256 = "b".repeat(64),
            )
        val settings =
            EngineFeatureSettings(
                neuralModels = listOf(managedLm),
                grammarModels = listOf(userGram),
                neural =
                    mapOf(
                        "songyan_pinyin" to EngineFeatureSettings.NeuralChoice(managedLm.name, prediction = false),
                    ),
                grammar =
                    mapOf(
                        "songyan_pinyin" to EngineFeatureSettings.GrammarChoice(userGram.name),
                    ),
                songyanPinyin = SongyanPinyinSettings(performanceTier = PerformanceTier.BALANCE),
            )

        // Both damaged: only the managed neural file is a repair target; user-imported grammar is untouched.
        val receipt =
            ModelRuntimeReceipt(
                neural = ModelFailureEntry(managedLm.name, ModelLoadFailure.DAMAGED),
                grammar = ModelFailureEntry(userGram.name, ModelLoadFailure.DAMAGED),
            )
        val targets = SongyanPinyinGatewayImpl.damagedManagedTargets(settings, receipt)
        assertEquals(1, targets.size)
        assertEquals(managedLm.name, targets.single().oldStoredName)

        // If replacement keeps the same filename, bindings and user-imported grammar stay identical.
        val sameNameResult =
            SongyanPinyinGatewayImpl.replaceDamagedManagedBindings(
                previous = settings,
                replacements = mapOf(targets.single() to managedLm.copy(sha256 = "c".repeat(64))),
            )
        assertEquals(settings.neural, sameNameResult.neural)
        assertEquals(settings.grammar, sameNameResult.grammar)
        assertEquals(PerformanceTier.BALANCE, sameNameResult.songyanPinyin.performanceTier)
    }
}
