package app.songyan.ime.settings.ui

import app.songyan.ime.packages.ModelLoadFailure
import app.songyan.ime.packages.SongyanPinyinPatchContract
import app.songyan.ime.packages.SongyanPinyinSettings
import app.songyan.ime.packages.SongyanPinyinSettings.FeatureGroup
import app.songyan.ime.packages.SongyanPinyinSettings.PairedPunctuationStyle
import app.songyan.ime.packages.SongyanPinyinSettings.PerformanceTier
import app.songyan.ime.packages.SongyanPinyinSettings.PunctuationMode
import app.songyan.ime.packages.SongyanPinyinSettings.ScriptMode
import app.songyan.ime.settings.state.DegradedModelNotice
import app.songyan.ime.settings.state.FeatureChangeResult
import app.songyan.ime.settings.state.SongyanPinyinGateway
import app.songyan.ime.settings.state.SongyanPinyinSnapshot
import app.songyan.ime.settings.state.TransferProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SongyanPinyinViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeGateway(
        var snapshot: SongyanPinyinSnapshot? = SongyanPinyinSnapshot(),
        var saveResult: FeatureChangeResult = FeatureChangeResult.Success,
        var tierResult: FeatureChangeResult = FeatureChangeResult.Success,
    ) : SongyanPinyinGateway {
        override val available: Boolean = true
        val saved = mutableListOf<Pair<String, SongyanPinyinSettings>>()
        val appliedTiers = mutableListOf<Pair<String, PerformanceTier>>()
        val repairCalls = mutableListOf<String>()
        val retryCalls = mutableListOf<String>()
        val clearCalls = mutableListOf<String>()
        var clearResult: FeatureChangeResult = FeatureChangeResult.Success
        var cancelCalls = 0

        override suspend fun load(
            sourceId: String,
            schemaIds: List<String>,
        ): SongyanPinyinSnapshot? = if ("songyan_pinyin" in schemaIds) snapshot else null

        override suspend fun save(
            sourceId: String,
            settings: SongyanPinyinSettings,
        ): FeatureChangeResult {
            saved += sourceId to settings
            if (saveResult is FeatureChangeResult.Success) {
                snapshot = (snapshot ?: SongyanPinyinSnapshot()).copy(settings = settings)
            }
            return saveResult
        }

        override suspend fun applyPerformanceTier(
            sourceId: String,
            tier: PerformanceTier,
            progress: (TransferProgress) -> Unit,
        ): FeatureChangeResult {
            appliedTiers += sourceId to tier
            progress(TransferProgress(100L, 100L))
            if (tierResult is FeatureChangeResult.Success) {
                val prev = snapshot ?: SongyanPinyinSnapshot()
                val nextGrammar =
                    prev.installedGrammarFiles + listOfNotNull(tier.grammarFileName)
                val nextNeural =
                    prev.installedNeuralFiles + listOfNotNull(tier.neuralFileName)
                snapshot =
                    prev.copy(
                        settings = prev.settings.copy(performanceTier = tier),
                        installedGrammarFiles = nextGrammar,
                        installedNeuralFiles = nextNeural,
                        upgradePending = false,
                        degradedModel = null,
                    )
            }
            return tierResult
        }

        override suspend fun repairDamagedManagedModels(
            sourceId: String,
            progress: (TransferProgress) -> Unit,
        ): FeatureChangeResult {
            repairCalls += sourceId
            progress(TransferProgress(100L, 100L))
            if (tierResult is FeatureChangeResult.Success) {
                val prev = snapshot ?: SongyanPinyinSnapshot()
                snapshot = prev.copy(degradedModel = null)
            }
            return tierResult
        }

        override suspend fun retryModelLoad(sourceId: String): FeatureChangeResult {
            retryCalls += sourceId
            if (tierResult is FeatureChangeResult.Success) {
                val prev = snapshot ?: SongyanPinyinSnapshot()
                snapshot = prev.copy(degradedModel = null)
            }
            return tierResult
        }

        override suspend fun clearManagedModels(sourceId: String): FeatureChangeResult {
            clearCalls += sourceId
            if (clearResult is FeatureChangeResult.Success) {
                val prev = snapshot ?: SongyanPinyinSnapshot()
                snapshot =
                    prev.copy(
                        settings = prev.settings.copy(performanceTier = PerformanceTier.OFF),
                        installedGrammarFiles = emptySet(),
                        installedNeuralFiles = emptySet(),
                        downloadedManagedBytes = 0L,
                    )
            }
            return clearResult
        }

        override fun cancelDownload() {
            cancelCalls++
        }
    }

    @Test
    fun nonSongyanSchemeStaysUnavailable() =
        runTest(dispatcher) {
            val vm = SongyanPinyinViewModel(FakeGateway())
            vm.load("rime-ice", listOf("rime_ice", "double_pinyin_flypy"))
            advanceUntilIdle()

            assertFalse(vm.uiState.value.loading)
            assertFalse(vm.uiState.value.available)
        }

    @Test
    fun editsBatchIntoOneSaveAndPersistNormalizedContractV1Settings() =
        runTest(dispatcher) {
            val gateway =
                FakeGateway(
                    snapshot =
                        SongyanPinyinSnapshot(
                            settings = SongyanPinyinSettings.DEFAULT,
                            userOwned = setOf(FeatureGroup.QUICK_TRIGGERS),
                        ),
                )
            val vm = SongyanPinyinViewModel(gateway)
            vm.load(
                "songyan-pinyin",
                listOf("songyan_pinyin", "songyan_flypy", "songyan_double_pinyin", "songyan_mspy"),
            )
            advanceUntilIdle()

            assertTrue(vm.uiState.value.available)
            assertFalse(vm.uiState.value.hasUnsavedChanges)
            assertFalse(vm.uiState.value.draft.emojiEnabled)
            assertEquals(setOf(FeatureGroup.QUICK_TRIGGERS), vm.uiState.value.userOwned)

            vm.setScriptMode(ScriptMode.TRADITIONAL_TW)
            vm.setTaiwanPhrases(true)
            vm.setFullShape(true)
            vm.setEnglishMixed(false)
            vm.setEmojiEnabled(true)
            vm.setPunctuationMode(PunctuationMode.ENGLISH_HALF)
            vm.setPairedPunctuationStyle(PairedPunctuationStyle.CORNER)
            assertTrue(vm.uiState.value.hasUnsavedChanges)
            assertTrue(gateway.saved.isEmpty())

            vm.save()
            advanceUntilIdle()

            assertEquals(1, gateway.saved.size)
            val (sourceId, persisted) = gateway.saved.single()
            assertEquals("songyan-pinyin", sourceId)
            assertEquals(ScriptMode.TRADITIONAL_TW, persisted.scriptMode)
            assertTrue(persisted.taiwanPhrases)
            assertTrue(persisted.fullShape)
            assertFalse(persisted.englishMixed)
            assertTrue(persisted.emojiEnabled)
            assertEquals(PunctuationMode.ENGLISH_HALF, persisted.punctuationMode)
            assertEquals(PairedPunctuationStyle.CORNER, persisted.pairedPunctuationStyle)
            assertFalse(vm.uiState.value.hasUnsavedChanges)
            assertTrue(vm.uiState.value.savedNotice)
            assertNull(vm.uiState.value.failure)
        }

    @Test
    fun failedSaveKeepsDraftForRetryAndReportsError() =
        runTest(dispatcher) {
            val gateway = FakeGateway(saveResult = FeatureChangeResult.Failure("save failed"))
            val vm = SongyanPinyinViewModel(gateway)
            vm.load("songyan-pinyin", listOf("songyan_pinyin"))
            advanceUntilIdle()

            vm.setEnglishMixed(false)
            vm.save()
            advanceUntilIdle()

            assertEquals("save failed", vm.uiState.value.failure)
            assertFalse(vm.uiState.value.savedNotice)
            assertFalse(vm.uiState.value.draft.englishMixed)
            assertTrue(vm.uiState.value.saved.englishMixed)
            assertTrue(vm.uiState.value.hasUnsavedChanges)
        }

    @Test
    fun resetDraftToDefaultsRestoresDefaultValuesAndCanBeSaved() =
        runTest(dispatcher) {
            val custom = SongyanPinyinSettings(englishMixed = false)
            val gateway = FakeGateway(snapshot = SongyanPinyinSnapshot(settings = custom))
            val vm = SongyanPinyinViewModel(gateway)
            vm.load("songyan-pinyin", listOf("songyan_pinyin"))
            advanceUntilIdle()

            assertTrue(vm.uiState.value.canReset)
            vm.resetDraftToDefaults()
            assertEquals(SongyanPinyinSettings.DEFAULT, vm.uiState.value.draft)
            assertTrue(vm.uiState.value.hasUnsavedChanges)

            vm.save()
            advanceUntilIdle()
            assertEquals(SongyanPinyinSettings.DEFAULT, vm.uiState.value.saved)
            assertFalse(vm.uiState.value.canReset)
        }

    @Test
    fun performanceTierPromptsConfirmationBeforeDownloadingMissingFilesAndReusesGrammar() =
        runTest(dispatcher) {
            val gateway = FakeGateway()
            val vm = SongyanPinyinViewModel(gateway)
            vm.load("songyan-pinyin", listOf("songyan_pinyin"))
            advanceUntilIdle()

            // No local models yet: choosing BALANCE must NOT auto-download; must prompt for both files.
            vm.selectPerformanceTier(PerformanceTier.BALANCE)
            advanceUntilIdle()
            assertTrue(gateway.appliedTiers.isEmpty())
            val pending = vm.uiState.value.pendingTierDownload
            assertEquals(PerformanceTier.BALANCE, pending?.tier)
            assertEquals(
                listOf(
                    SongyanPinyinPatchContract.SONGYAN_GRAM_12M_FILE,
                    SongyanPinyinPatchContract.SONGYAN_LM_30M_FILE,
                ),
                pending?.missingFiles?.map { it.fileName },
            )
            assertEquals(
                SongyanPinyinPatchContract.SONGYAN_GRAM_12M_BYTES + SongyanPinyinPatchContract.SONGYAN_LM_30M_BYTES,
                pending?.approxTotalBytes,
            )

            // Dismissing the dialog keeps the previous tier untouched.
            vm.dismissTierDownloadDialog()
            assertNull(vm.uiState.value.pendingTierDownload)
            assertEquals(PerformanceTier.OFF, vm.uiState.value.activeTier)
            assertTrue(gateway.appliedTiers.isEmpty())

            // Re-selecting and confirming downloads and applies BALANCE.
            vm.selectPerformanceTier(PerformanceTier.BALANCE)
            vm.confirmTierDownload()
            advanceUntilIdle()
            assertEquals(listOf("songyan-pinyin" to PerformanceTier.BALANCE), gateway.appliedTiers)
            assertEquals(PerformanceTier.BALANCE, vm.uiState.value.activeTier)

            // Upgrading to AGGRESSIVE reuses already-installed songyan_gram_12m.sygr and prompts ONLY for 50M.
            vm.selectPerformanceTier(PerformanceTier.AGGRESSIVE)
            advanceUntilIdle()
            val upgradePrompt = vm.uiState.value.pendingTierDownload
            assertEquals(PerformanceTier.AGGRESSIVE, upgradePrompt?.tier)
            assertEquals(
                listOf(SongyanPinyinPatchContract.SONGYAN_LM_50M_FILE),
                upgradePrompt?.missingFiles?.map { it.fileName },
            )
            assertEquals(SongyanPinyinPatchContract.SONGYAN_LM_50M_BYTES, upgradePrompt?.approxTotalBytes)

            // Switching to OFF needs no download and applies immediately.
            vm.selectPerformanceTier(PerformanceTier.OFF)
            advanceUntilIdle()
            assertNull(vm.uiState.value.pendingTierDownload)
            assertEquals(PerformanceTier.OFF, vm.uiState.value.activeTier)
        }

    @Test
    fun performanceTierAppliesImmediatelyWithZeroPromptWhenAllRequiredFilesAlreadyExist() =
        runTest(dispatcher) {
            val gateway =
                FakeGateway(
                    snapshot =
                        SongyanPinyinSnapshot(
                            settings = SongyanPinyinSettings(performanceTier = PerformanceTier.OFF),
                            installedGrammarFiles = setOf(SongyanPinyinPatchContract.SONGYAN_GRAM_12M_FILE),
                            installedNeuralFiles = setOf(SongyanPinyinPatchContract.SONGYAN_LM_18M_FILE),
                        ),
                )
            val vm = SongyanPinyinViewModel(gateway)
            vm.load("songyan-pinyin", listOf("songyan_pinyin"))
            advanceUntilIdle()

            vm.selectPerformanceTier(PerformanceTier.LIGHT)
            advanceUntilIdle()

            assertNull(vm.uiState.value.pendingTierDownload)
            assertEquals(listOf("songyan-pinyin" to PerformanceTier.LIGHT), gateway.appliedTiers)
            assertEquals(PerformanceTier.LIGHT, vm.uiState.value.activeTier)
        }

    @Test
    fun clearManagedModelsResetsTierAndReclaimsReportedStorage() =
        runTest(dispatcher) {
            val gateway =
                FakeGateway(
                    snapshot =
                        SongyanPinyinSnapshot(
                            settings = SongyanPinyinSettings(performanceTier = PerformanceTier.BALANCE),
                            installedGrammarFiles = setOf(SongyanPinyinPatchContract.SONGYAN_GRAM_12M_FILE),
                            installedNeuralFiles = setOf(SongyanPinyinPatchContract.SONGYAN_LM_30M_FILE),
                            downloadedManagedBytes = 205_000_000L,
                        ),
                )
            val vm = SongyanPinyinViewModel(gateway)
            vm.load("songyan-pinyin", listOf("songyan_pinyin"))
            advanceUntilIdle()
            assertEquals(205_000_000L, vm.uiState.value.downloadedManagedBytes)

            vm.clearManagedModels()
            advanceUntilIdle()

            assertEquals(listOf("songyan-pinyin"), gateway.clearCalls)
            assertEquals(PerformanceTier.OFF, vm.uiState.value.activeTier)
            assertEquals(0L, vm.uiState.value.downloadedManagedBytes)
            assertTrue(
                vm.uiState.value.installedGrammarFiles
                    .isEmpty(),
            )
            assertTrue(
                vm.uiState.value.installedNeuralFiles
                    .isEmpty(),
            )
            assertTrue(vm.uiState.value.savedNotice)
        }

    @Test
    fun requestUpgradeCurrentTierPromptsMissingFilesAndAppliesInPlace() =
        runTest(dispatcher) {
            val gateway =
                FakeGateway(
                    snapshot =
                        SongyanPinyinSnapshot(
                            settings = SongyanPinyinSettings(performanceTier = PerformanceTier.BALANCE),
                            installedGrammarFiles = setOf(SongyanPinyinPatchContract.SONGYAN_GRAM_12M_FILE),
                            installedNeuralFiles = emptySet(),
                            upgradePending = true,
                        ),
                )
            val vm = SongyanPinyinViewModel(gateway)
            vm.load("songyan-pinyin", listOf("songyan_pinyin"))
            advanceUntilIdle()
            assertTrue(vm.uiState.value.upgradePending)

            // Missing files open confirmation dialog for the active tier.
            vm.requestUpgradeCurrentTier()
            advanceUntilIdle()
            assertEquals(
                PerformanceTier.BALANCE,
                vm.uiState.value.pendingTierDownload
                    ?.tier,
            )
            assertTrue(gateway.appliedTiers.isEmpty())

            vm.confirmTierDownload()
            advanceUntilIdle()
            assertEquals(listOf("songyan-pinyin" to PerformanceTier.BALANCE), gateway.appliedTiers)
            assertFalse(vm.uiState.value.upgradePending)

            // When files are already installed locally (e.g. only rebind + cleanup needed), applies immediately.
            gateway.snapshot =
                gateway.snapshot!!.copy(
                    installedGrammarFiles = setOf(SongyanPinyinPatchContract.SONGYAN_GRAM_12M_FILE),
                    installedNeuralFiles = setOf(SongyanPinyinPatchContract.SONGYAN_LM_30M_FILE),
                    upgradePending = true,
                )
            vm.refresh()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.upgradePending)

            vm.requestUpgradeCurrentTier()
            advanceUntilIdle()
            assertNull(vm.uiState.value.pendingTierDownload)
            assertEquals(
                listOf("songyan-pinyin" to PerformanceTier.BALANCE, "songyan-pinyin" to PerformanceTier.BALANCE),
                gateway.appliedTiers,
            )
            assertFalse(vm.uiState.value.upgradePending)
        }

    @Test
    fun degradedModelNoticeSurfacesTwoOutcomesAndRespectsUserImportedModels() =
        runTest(dispatcher) {
            val lm30mSpec =
                PerformanceTier.BALANCE
                    .requiredFiles()
                    .first { it.fileName == SongyanPinyinPatchContract.SONGYAN_LM_30M_FILE }
            val gateway =
                FakeGateway(
                    snapshot =
                        SongyanPinyinSnapshot(
                            settings = SongyanPinyinSettings(performanceTier = PerformanceTier.BALANCE),
                            installedGrammarFiles = setOf(SongyanPinyinPatchContract.SONGYAN_GRAM_12M_FILE),
                            installedNeuralFiles = setOf(SongyanPinyinPatchContract.SONGYAN_LM_30M_FILE),
                            degradedModel =
                                DegradedModelNotice(
                                    outcome = ModelLoadFailure.DAMAGED,
                                    isUserImported = false,
                                    redownloadFiles = listOf(lm30mSpec),
                                ),
                        ),
                )
            val vm = SongyanPinyinViewModel(gateway)
            vm.load("songyan-pinyin", listOf("songyan_pinyin"))
            advanceUntilIdle()

            assertEquals(
                DegradedModelNotice(
                    outcome = ModelLoadFailure.DAMAGED,
                    isUserImported = false,
                    redownloadFiles = listOf(lm30mSpec),
                ),
                vm.uiState.value.degradedModel,
            )

            // "Download again" first shows the download size confirmation dialog.
            vm.requestReDownloadDamagedModels()
            advanceUntilIdle()
            assertTrue(gateway.repairCalls.isEmpty())
            val pendingRepair = vm.uiState.value.pendingRepairDownload
            assertEquals(listOf(lm30mSpec), pendingRepair?.files)
            assertEquals(lm30mSpec.approxBytes, pendingRepair?.approxTotalBytes)

            // Dismissing the dialog leaves the model untouched and does not start a download.
            vm.dismissRepairDownloadDialog()
            assertNull(vm.uiState.value.pendingRepairDownload)
            assertTrue(gateway.repairCalls.isEmpty())

            // Confirming repairs only the damaged managed model without switching tiers.
            vm.requestReDownloadDamagedModels()
            vm.confirmReDownloadDamagedModels()
            advanceUntilIdle()
            assertNull(vm.uiState.value.pendingRepairDownload)
            assertEquals(listOf("songyan-pinyin"), gateway.repairCalls)
            assertTrue(gateway.appliedTiers.isEmpty())
            assertNull(vm.uiState.value.degradedModel)

            // Retryable failure (unreadable / OOM) uses retry without downloading or changing selection.
            gateway.snapshot =
                gateway.snapshot!!.copy(
                    degradedModel =
                        DegradedModelNotice(
                            outcome = ModelLoadFailure.RETRYABLE,
                            isUserImported = false,
                        ),
                )
            vm.refresh()
            advanceUntilIdle()
            assertEquals(
                ModelLoadFailure.RETRYABLE,
                vm.uiState.value.degradedModel
                    ?.outcome,
            )

            vm.retryModelLoad()
            advanceUntilIdle()
            assertEquals(listOf("songyan-pinyin"), gateway.retryCalls)
            assertEquals(listOf("songyan-pinyin"), gateway.repairCalls)
            assertNull(vm.uiState.value.degradedModel)
        }

    @Test
    fun damagedUserImportedModelShowsEvenWhenTierOffAndDoesNotTriggerManagedDownload() =
        runTest(dispatcher) {
            val notice =
                DegradedModelNotice(
                    outcome = ModelLoadFailure.DAMAGED,
                    isUserImported = true,
                )
            val gateway =
                FakeGateway(
                    snapshot =
                        SongyanPinyinSnapshot(
                            settings = SongyanPinyinSettings(performanceTier = PerformanceTier.OFF),
                            degradedModel = notice,
                        ),
                )
            val vm = SongyanPinyinViewModel(gateway)
            vm.load("songyan-pinyin", listOf("songyan_pinyin"))
            advanceUntilIdle()

            assertEquals(notice, vm.uiState.value.degradedModel)

            // Managed re-download must not prompt or touch a user-imported model.
            vm.requestReDownloadDamagedModels()
            advanceUntilIdle()
            assertNull(vm.uiState.value.pendingRepairDownload)
            assertTrue(gateway.repairCalls.isEmpty())
            assertEquals(notice, vm.uiState.value.degradedModel)
        }
}
