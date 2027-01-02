package app.songyan.ime.settings

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import app.songyan.ime.packages.SongyanPinyinPatchContract
import app.songyan.ime.packages.SongyanPinyinSettings
import app.songyan.ime.packages.SongyanPinyinSettings.PerformanceTier
import app.songyan.ime.settings.state.FeatureChangeResult
import app.songyan.ime.settings.state.SongyanPinyinGateway
import app.songyan.ime.settings.state.SongyanPinyinSnapshot
import app.songyan.ime.settings.state.TransferProgress
import app.songyan.ime.settings.ui.SongyanPinyinViewModel
import app.songyan.ime.settings.ui.screens.SongyanPinyinSettingsScreen
import app.songyan.ime.settings.ui.theme.SongyanTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Live Compose test for the 4-tier Material 3 performance slider on Songyan Pinyin settings. */
class SongyanPinyinSettingsScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private class Gateway(
        installedGrammar: Set<String> = emptySet(),
        installedNeural: Set<String> = emptySet(),
    ) : SongyanPinyinGateway {
        override val available: Boolean = true
        var snapshot =
            SongyanPinyinSnapshot(
                settings = SongyanPinyinSettings.DEFAULT,
                installedGrammarFiles = installedGrammar,
                installedNeuralFiles = installedNeural,
            )
        val appliedTiers = mutableListOf<PerformanceTier>()

        override suspend fun load(
            sourceId: String,
            schemaIds: List<String>,
        ): SongyanPinyinSnapshot? = if ("songyan_pinyin" in schemaIds) snapshot else null

        override suspend fun save(
            sourceId: String,
            settings: SongyanPinyinSettings,
        ): FeatureChangeResult {
            snapshot = snapshot.copy(settings = settings)
            return FeatureChangeResult.Success
        }

        override suspend fun applyPerformanceTier(
            sourceId: String,
            tier: PerformanceTier,
            progress: (TransferProgress) -> Unit,
        ): FeatureChangeResult {
            appliedTiers += tier
            snapshot =
                snapshot.copy(
                    settings = snapshot.settings.copy(performanceTier = tier),
                    installedGrammarFiles = snapshot.installedGrammarFiles + listOfNotNull(tier.grammarFileName),
                    installedNeuralFiles = snapshot.installedNeuralFiles + listOfNotNull(tier.neuralFileName),
                )
            return FeatureChangeResult.Success
        }
    }

    private fun factory(gateway: Gateway) =
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(
                modelClass: Class<T>,
                extras: CreationExtras,
            ): T = SongyanPinyinViewModel(gateway) as T
        }

    private fun show(gateway: Gateway) {
        compose.setContent {
            SongyanTheme(dynamicColor = false) {
                SongyanPinyinSettingsScreen(
                    sourceId = "songyan-pinyin",
                    schemaIds = listOf("songyan_pinyin"),
                    sourceInUse = true,
                    onBack = {},
                    viewModel = viewModel(factory = factory(gateway)),
                )
            }
        }
    }

    @Test
    fun missingFilesPromptConfirmationAndCancelRevertsWithoutDownloading() {
        val gateway = Gateway()
        show(gateway)
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(str(R.string.songyan_pinyin_perf_balance))).fetchSemanticsNodes().isNotEmpty()
        }

        // Tapping Balanced with no local models opens confirmation dialog; nothing downloaded yet.
        compose.onNode(hasText(str(R.string.songyan_pinyin_perf_balance))).performClick()
        val confirmTitle =
            str(R.string.songyan_pinyin_perf_download_title, str(R.string.songyan_pinyin_perf_balance))
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(confirmTitle)).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(gateway.appliedTiers.isEmpty())

        // Canceling dismisses the dialog without applying or downloading.
        compose.onNode(hasText(str(R.string.features_cancel))).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(confirmTitle)).fetchSemanticsNodes().isEmpty()
        }
        assertTrue(gateway.appliedTiers.isEmpty())

        // Confirming applies Balanced.
        compose.onNode(hasText(str(R.string.songyan_pinyin_perf_balance))).performClick()
        compose.waitUntil(5_000) {
            compose
                .onAllNodes(
                    hasText(str(R.string.songyan_pinyin_perf_download_confirm)),
                ).fetchSemanticsNodes()
                .isNotEmpty()
        }
        compose.onNode(hasText(str(R.string.songyan_pinyin_perf_download_confirm))).performClick()
        compose.waitUntil(5_000) { gateway.appliedTiers == listOf(PerformanceTier.BALANCE) }
    }

    @Test
    fun locallyInstalledFilesApplyTierImmediatelyWithZeroDialog() {
        val gateway =
            Gateway(
                installedGrammar = setOf(SongyanPinyinPatchContract.SONGYAN_GRAM_12M_FILE),
                installedNeural = setOf(SongyanPinyinPatchContract.SONGYAN_LM_18M_FILE),
            )
        show(gateway)
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(str(R.string.songyan_pinyin_perf_light))).fetchSemanticsNodes().isNotEmpty()
        }

        compose.onNode(hasText(str(R.string.songyan_pinyin_perf_light))).performClick()
        compose.waitUntil(5_000) { gateway.appliedTiers == listOf(PerformanceTier.LIGHT) }
        assertEquals(listOf(PerformanceTier.LIGHT), gateway.appliedTiers)
    }

    @Test
    fun performanceSliderAnnouncesSelectedTierName() {
        val gateway =
            Gateway(
                installedGrammar = setOf(SongyanPinyinPatchContract.SONGYAN_GRAM_12M_FILE),
                installedNeural = setOf(SongyanPinyinPatchContract.SONGYAN_LM_18M_FILE),
            )
        show(gateway)
        compose.waitUntil(5_000) {
            compose
                .onAllNodes(
                    hasContentDescription(str(R.string.songyan_pinyin_perf_title)) and
                        hasStateDescription(str(R.string.songyan_pinyin_perf_off)),
                ).fetchSemanticsNodes()
                .isNotEmpty()
        }

        compose.onNode(hasText(str(R.string.songyan_pinyin_perf_light))).performClick()
        compose.waitUntil(5_000) {
            compose
                .onAllNodes(
                    hasContentDescription(str(R.string.songyan_pinyin_perf_title)) and
                        hasStateDescription(str(R.string.songyan_pinyin_perf_light)),
                ).fetchSemanticsNodes()
                .isNotEmpty()
        }
    }
}
