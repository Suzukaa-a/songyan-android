package app.songyan.ime.settings

import android.net.Uri
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import app.songyan.ime.packages.EngineFeatureReport.Availability
import app.songyan.ime.settings.state.EngineFeaturesGateway
import app.songyan.ime.settings.state.EngineFeaturesSnapshot
import app.songyan.ime.settings.state.FeatureChangeResult
import app.songyan.ime.settings.state.GrammarSelection
import app.songyan.ime.settings.state.StoredFeatureFile
import app.songyan.ime.settings.state.TransferProgress
import app.songyan.ime.settings.ui.EngineFeaturesViewModel
import app.songyan.ime.settings.ui.screens.EngineFeaturesScreen
import app.songyan.ime.settings.ui.screens.MethodModelsScreen
import app.songyan.ime.settings.ui.theme.SongyanTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The models page of an input method turns each model off and deletes imported ones. */
class MethodModelsScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private class Gateway : EngineFeaturesGateway {
        val calls = mutableListOf<String>()
        var grammarChoice: GrammarSelection = GrammarSelection.Model(GRAMMAR)
        var neural: String? = NEURAL
        val grammarModels = mutableListOf(StoredFeatureFile(GRAMMAR, "songyan_gram_2m.sygr", 30_000_000))
        val neuralModels = mutableListOf(StoredFeatureFile(NEURAL, "songyan_lm_18m_q4.sylm", 11_000_000))
        override val available = true

        override suspend fun load(schemaId: String) =
            EngineFeaturesSnapshot(
                schemaId = schemaId,
                grammar = Availability.AVAILABLE,
                grammarModels = grammarModels.toList(),
                grammarChoice = grammarChoice,
                neuralModels = neuralModels.toList(),
                neuralModel = neural,
            )

        override suspend fun setTypoCorrection(enabled: Boolean) = FeatureChangeResult.Success

        override suspend fun setFuzzyPinyin(
            schemaId: String,
            pairs: Set<String>,
        ) = FeatureChangeResult.Success

        override suspend fun setPrediction(enabled: Boolean) = FeatureChangeResult.Success

        override suspend fun importPredictionDatabase(uri: Uri) = FeatureChangeResult.Success

        override suspend fun setLuaComponent(
            schemaId: String,
            prescription: String,
            enabled: Boolean,
        ) = FeatureChangeResult.Success

        override suspend fun importGrammarModel(uri: Uri) = FeatureChangeResult.Success

        override suspend fun importPredictionDatabaseFromUrl(
            url: String,
            progress: (TransferProgress) -> Unit,
        ) = FeatureChangeResult.Success

        override suspend fun importGrammarModelFromUrl(
            url: String,
            progress: (TransferProgress) -> Unit,
        ) = FeatureChangeResult.Success

        override suspend fun setGrammar(
            schemaId: String,
            selection: GrammarSelection,
        ): FeatureChangeResult {
            calls += "grammar $schemaId $selection"
            grammarChoice = selection
            return FeatureChangeResult.Success
        }

        override suspend fun setNeuralModel(
            schemaId: String,
            name: String?,
        ): FeatureChangeResult {
            calls += "neural $schemaId $name"
            neural = name
            return FeatureChangeResult.Success
        }

        override suspend fun deleteGrammarModel(name: String): FeatureChangeResult {
            calls += "delete grammar $name"
            grammarModels.removeAll { it.name == name }
            if (grammarChoice == GrammarSelection.Model(name)) grammarChoice = GrammarSelection.SchemeDefault
            return FeatureChangeResult.Success
        }

        override suspend fun deleteNeuralModel(name: String): FeatureChangeResult {
            calls += "delete neural $name"
            neuralModels.removeAll { it.name == name }
            if (neural == name) neural = null
            return FeatureChangeResult.Success
        }
    }

    private fun factory(gateway: Gateway) =
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(
                modelClass: Class<T>,
                extras: CreationExtras,
            ): T = EngineFeaturesViewModel(gateway) as T
        }

    private fun show(gateway: Gateway) {
        compose.setContent {
            SongyanTheme(dynamicColor = false) {
                MethodModelsScreen(
                    schemaId = "quanpin",
                    methodName = "全拼",
                    onBack = {},
                    viewModel = viewModel(factory = factory(gateway)),
                )
            }
        }
    }

    private fun tap(text: String) {
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(text) and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }
        val node = compose.onAllNodes(hasText(text) and hasClickAction())[0]
        runCatching { node.performScrollTo() }
        node.performClick()
    }

    private fun has(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun theLanguageModelTurnsOff() {
        val gateway = Gateway()
        show(gateway)
        tap(str(R.string.features_neural_off))
        compose.waitUntil(5_000) { gateway.calls.isNotEmpty() }
        assertEquals(listOf("neural quanpin null"), gateway.calls)
    }

    @Test
    fun theGrammarModelTurnsOff() {
        val gateway = Gateway()
        show(gateway)
        tap(str(R.string.features_grammar_off))
        compose.waitUntil(5_000) { gateway.calls.isNotEmpty() }
        assertEquals(listOf("grammar quanpin Off"), gateway.calls)
    }

    @Test
    fun anImportedLanguageModelIsDeletedAfterConfirming() {
        val gateway = Gateway()
        show(gateway)
        val delete = str(R.string.models_delete, "songyan_lm_18m_q4.sylm")
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription(delete)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasContentDescription(delete)).performScrollTo().performClick()
        assertTrue("nothing is deleted before confirming", gateway.calls.isEmpty())
        tap(str(R.string.models_delete_confirm))
        compose.waitUntil(5_000) { gateway.calls.isNotEmpty() }
        assertEquals(listOf("delete neural $NEURAL"), gateway.calls)
        compose.waitUntil(5_000) { has(str(R.string.features_neural_off)) }
    }

    @Test
    fun anImportedGrammarModelIsDeletedAfterConfirming() {
        val gateway = Gateway()
        show(gateway)
        val delete = str(R.string.models_delete, "songyan_gram_2m.sygr")
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription(delete)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasContentDescription(delete)).performScrollTo().performClick()
        tap(str(R.string.models_delete_confirm))
        compose.waitUntil(5_000) { gateway.calls.isNotEmpty() }
        assertEquals(listOf("delete grammar $GRAMMAR"), gateway.calls)
        compose.waitUntil(5_000) { has(str(R.string.features_grammar_default)) }
    }

    @Test
    fun theFeaturesPageNoLongerHasTheModels() {
        val gateway = Gateway()
        compose.setContent {
            SongyanTheme(dynamicColor = false) {
                EngineFeaturesScreen(
                    schemaId = "quanpin",
                    schemaName = "全拼",
                    onBack = {},
                    viewModel = viewModel(factory = factory(gateway)),
                )
            }
        }
        compose.waitUntil(5_000) { has(str(R.string.features_lua_empty)) }
        assertTrue(!has(str(R.string.features_correction_section)))
        assertTrue(!has(str(R.string.features_fuzzy_title)))
        assertTrue(!has(str(R.string.features_prediction_section)))
        assertTrue(!has(str(R.string.features_grammar_title)))
        assertTrue(!has(str(R.string.features_neural_title)))
    }

    @Test
    fun nonSongyanModelsPageHasNoOneClickSongyanDownloadsAndKeepsManualImport() {
        val gateway = Gateway()
        show(gateway)
        compose.waitUntil(5_000) { has(str(R.string.features_grammar_import)) }
        assertTrue(has(str(R.string.features_grammar_import)))
        assertTrue(has(str(R.string.features_neural_import)))
        assertTrue(has(str(R.string.features_link_import)))
        // Non-songyan-pinyin recipes must not expose one-click Songyan model download rows.
        assertTrue(compose.onAllNodes(hasText("Download Songyan", substring = true)).fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodes(hasText("下载松烟", substring = true)).fetchSemanticsNodes().isEmpty())
    }

    private companion object {
        const val GRAMMAR = "songyan-gram-0123456789abcdef.sygr"
        const val NEURAL = "songyan-lm-0123456789abcdef.sylm"
    }
}
