package app.songyan.ime.settings.ui

import androidx.lifecycle.ViewModelStore
import app.songyan.ime.packages.SongyanPinyinPatchContract
import app.songyan.ime.packages.SongyanPinyinSettings
import app.songyan.ime.packages.SongyanPinyinSettings.FeatureGroup
import app.songyan.ime.packages.SongyanPinyinSettings.PairedPunctuationStyle
import app.songyan.ime.packages.SongyanPinyinSettings.PerformanceTier
import app.songyan.ime.packages.SongyanPinyinSettings.PunctuationMode
import app.songyan.ime.packages.SongyanPinyinSettings.ScriptMode
import app.songyan.ime.settings.state.FeatureChangeResult
import app.songyan.ime.settings.state.SongyanPinyinGateway
import app.songyan.ime.settings.state.SongyanPinyinSnapshot
import app.songyan.ime.settings.state.TransferProgress
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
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
        val neuralPredictionCalls = mutableListOf<Pair<String, Boolean>>()
        val clearCalls = mutableListOf<String>()
        val callOrder = mutableListOf<String>()
        var clearResult: FeatureChangeResult = FeatureChangeResult.Success
        var neuralResult: FeatureChangeResult = FeatureChangeResult.Success
        var cancelCalls = 0
        var activeOperations = 0
        var maxConcurrentOperations = 0
        var saveGate: CompletableDeferred<Unit>? = null
        var onSaveEntered: (() -> Unit)? = null

        override suspend fun load(
            sourceId: String,
            schemaIds: List<String>,
        ): SongyanPinyinSnapshot? = if ("songyan_pinyin" in schemaIds) snapshot else null

        override suspend fun save(
            sourceId: String,
            settings: SongyanPinyinSettings,
        ): FeatureChangeResult {
            activeOperations++
            maxConcurrentOperations = maxOf(maxConcurrentOperations, activeOperations)
            callOrder += "save"
            onSaveEntered?.invoke()
            try {
                saveGate?.await()
                saved += sourceId to settings
                if (saveResult is FeatureChangeResult.Success) {
                    snapshot = (snapshot ?: SongyanPinyinSnapshot()).copy(settings = settings)
                }
                return saveResult
            } finally {
                activeOperations--
            }
        }

        override suspend fun applyPerformanceTier(
            sourceId: String,
            tier: PerformanceTier,
            progress: (TransferProgress) -> Unit,
        ): FeatureChangeResult {
            activeOperations++
            maxConcurrentOperations = maxOf(maxConcurrentOperations, activeOperations)
            callOrder += "tier:$tier"
            try {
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
                        )
                }
                return tierResult
            } finally {
                activeOperations--
            }
        }

        override suspend fun setNeuralPrediction(
            sourceId: String,
            enabled: Boolean,
        ): FeatureChangeResult {
            activeOperations++
            maxConcurrentOperations = maxOf(maxConcurrentOperations, activeOperations)
            callOrder += "neural:$enabled"
            try {
                neuralPredictionCalls += sourceId to enabled
                if (neuralResult is FeatureChangeResult.Success) {
                    val prev = snapshot ?: SongyanPinyinSnapshot()
                    snapshot = prev.copy(settings = prev.settings.copy(neuralPrediction = enabled))
                }
                return neuralResult
            } finally {
                activeOperations--
            }
        }

        override suspend fun clearManagedModels(sourceId: String): FeatureChangeResult {
            activeOperations++
            maxConcurrentOperations = maxOf(maxConcurrentOperations, activeOperations)
            callOrder += "clear"
            try {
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
            } finally {
                activeOperations--
            }
        }

        override fun cancelDownload() {
            cancelCalls++
        }
    }

    private fun createViewModel(
        gateway: SongyanPinyinGateway,
        flushScope: CoroutineScope = CoroutineScope(SupervisorJob() + dispatcher),
    ): SongyanPinyinViewModel =
        SongyanPinyinViewModel(
            gateway = gateway,
            flushScope = flushScope,
        )

    @Test
    fun nonSongyanSchemeStaysUnavailable() =
        runTest(dispatcher) {
            val vm = createViewModel(FakeGateway())
            vm.load("rime-ice", listOf("rime_ice", "double_pinyin_flypy"))
            advanceUntilIdle()

            assertFalse(vm.uiState.value.loading)
            assertFalse(vm.uiState.value.available)
        }

    @Test
    fun rapidEditsCoalesceIntoOneDebouncedSaveAndPersistNormalizedContractV1Settings() =
        runTest(dispatcher) {
            val gateway =
                FakeGateway(
                    snapshot =
                        SongyanPinyinSnapshot(
                            settings = SongyanPinyinSettings.DEFAULT,
                            userOwned = setOf(FeatureGroup.QUICK_TRIGGERS),
                        ),
                )
            val vm = createViewModel(gateway)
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
            advanceTimeBy(100)
            vm.setTaiwanPhrases(true)
            vm.setFullShape(true)
            advanceTimeBy(100)
            vm.setEnglishMixed(false)
            vm.setEmojiEnabled(true)
            advanceTimeBy(100)
            vm.setPunctuationMode(PunctuationMode.ENGLISH_HALF)
            vm.setPairedPunctuationStyle(PairedPunctuationStyle.CORNER)
            runCurrent()

            // Still inside the 600 ms debounce window after the last edit: optimistic UI updated, zero saves yet.
            assertTrue(vm.uiState.value.hasUnsavedChanges)
            assertTrue(gateway.saved.isEmpty())

            advanceTimeBy(599)
            runCurrent()
            assertTrue(gateway.saved.isEmpty())

            advanceTimeBy(1)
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
    fun togglingBackToSavedWithinDebounceWindowSkipsSave() =
        runTest(dispatcher) {
            val gateway = FakeGateway()
            val vm = createViewModel(gateway)
            vm.load("songyan-pinyin", listOf("songyan_pinyin"))
            advanceUntilIdle()

            vm.setEmojiEnabled(true)
            advanceTimeBy(200)
            vm.setEmojiEnabled(false)
            advanceUntilIdle()

            assertTrue(gateway.saved.isEmpty())
            assertFalse(vm.uiState.value.hasUnsavedChanges)
        }

    @Test
    fun failedDebouncedSaveRollsBackDraftAndSupportsRetry() =
        runTest(dispatcher) {
            val gateway = FakeGateway(saveResult = FeatureChangeResult.Failure("save failed"))
            val vm = createViewModel(gateway)
            vm.load("songyan-pinyin", listOf("songyan_pinyin"))
            advanceUntilIdle()

            vm.setEnglishMixed(false)
            assertFalse(vm.uiState.value.draft.englishMixed)
            advanceTimeBy(SongyanPinyinViewModel.DEFAULT_DEBOUNCE_MS)
            advanceUntilIdle()

            assertEquals(1, gateway.saved.size)
            assertEquals("save failed", vm.uiState.value.failure)
            assertTrue(vm.uiState.value.failureRetryable)
            assertFalse(vm.uiState.value.savedNotice)
            // Displayed draft rolled back to the last persisted state.
            assertTrue(vm.uiState.value.draft.englishMixed)
            assertTrue(vm.uiState.value.saved.englishMixed)
            assertFalse(vm.uiState.value.hasUnsavedChanges)

            // Retry re-applies and persists the failed change.
            gateway.saveResult = FeatureChangeResult.Success
            vm.retryFailure()
            advanceUntilIdle()

            assertEquals(2, gateway.saved.size)
            assertFalse(vm.uiState.value.saved.englishMixed)
            assertFalse(vm.uiState.value.draft.englishMixed)
            assertNull(vm.uiState.value.failure)
            assertFalse(vm.uiState.value.failureRetryable)
            assertTrue(vm.uiState.value.savedNotice)
        }

    @Test
    fun flushPendingSaveOnExitPersistsEvenWhenViewModelIsCleared() =
        runTest(dispatcher) {
            val gateway = FakeGateway()
            val appFlushScope = CoroutineScope(SupervisorJob() + dispatcher)
            val store = ViewModelStore()
            val vm = createViewModel(gateway, flushScope = appFlushScope)
            // Attach to a ViewModelStore so clearing it triggers onCleared() and cancels viewModelScope.
            val provider =
                androidx.lifecycle.ViewModelProvider(
                    store,
                    object : androidx.lifecycle.ViewModelProvider.Factory {
                        @Suppress("UNCHECKED_CAST")
                        override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T = vm as T
                    },
                )
            provider[SongyanPinyinViewModel::class.java]

            vm.load("songyan-pinyin", listOf("songyan_pinyin"))
            advanceUntilIdle()

            vm.setEmojiEnabled(true)
            vm.setFullShape(true)
            runCurrent()
            assertTrue(gateway.saved.isEmpty())

            // Simulate leaving the screen immediately before 600 ms elapses.
            vm.flushPendingSave()
            store.clear()
            advanceUntilIdle()

            // Exactly one flushed write completed on the non-cancellable scope.
            assertEquals(1, gateway.saved.size)
            val (_, persisted) = gateway.saved.single()
            assertTrue(persisted.emojiEnabled)
            assertTrue(persisted.fullShape)
            assertTrue(gateway.snapshot!!.settings.emojiEnabled)
            assertTrue(gateway.snapshot!!.settings.fullShape)
        }

    @Test
    fun debouncedSaveSerializesWithPerformanceTierSwitch() =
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
            val vm = createViewModel(gateway)
            vm.load("songyan-pinyin", listOf("songyan_pinyin"))
            advanceUntilIdle()

            // Start a debounced edit, let it enter gateway.save and park on saveGate.
            val saveEntered = CompletableDeferred<Unit>()
            val saveGate = CompletableDeferred<Unit>()
            gateway.onSaveEntered = { saveEntered.complete(Unit) }
            gateway.saveGate = saveGate

            vm.setEmojiEnabled(true)
            advanceTimeBy(SongyanPinyinViewModel.DEFAULT_DEBOUNCE_MS)
            runCurrent()
            saveEntered.await()

            // Trigger a tier switch while the debounced save is in flight.
            vm.selectPerformanceTier(PerformanceTier.LIGHT)
            runCurrent()

            // Tier switch must wait for save to finish; never concurrent.
            assertTrue(gateway.appliedTiers.isEmpty())
            assertEquals(1, gateway.maxConcurrentOperations)

            saveGate.complete(Unit)
            advanceUntilIdle()

            assertEquals(1, gateway.maxConcurrentOperations)
            assertEquals(listOf("save", "tier:LIGHT"), gateway.callOrder)
            assertTrue(vm.uiState.value.saved.emojiEnabled)
            assertEquals(PerformanceTier.LIGHT, vm.uiState.value.activeTier)
        }

    @Test
    fun pendingDebouncedEditFlushesBeforePerformanceTierSwitch() =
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
            val vm = createViewModel(gateway)
            vm.load("songyan-pinyin", listOf("songyan_pinyin"))
            advanceUntilIdle()

            vm.setEmojiEnabled(true)
            advanceTimeBy(100)
            // Switch tier before 600 ms debounce fires.
            vm.selectPerformanceTier(PerformanceTier.LIGHT)
            advanceUntilIdle()

            assertEquals(1, gateway.maxConcurrentOperations)
            assertEquals(listOf("save", "tier:LIGHT"), gateway.callOrder)
            assertTrue(vm.uiState.value.saved.emojiEnabled)
            assertEquals(PerformanceTier.LIGHT, vm.uiState.value.activeTier)
        }

    @Test
    fun resetToDefaultsPersistsImmediatelyWhilePreservingTierAndPrediction() =
        runTest(dispatcher) {
            val custom =
                SongyanPinyinSettings(
                    englishMixed = false,
                    emojiEnabled = true,
                    performanceTier = PerformanceTier.BALANCE,
                    neuralPrediction = false,
                )
            val gateway = FakeGateway(snapshot = SongyanPinyinSnapshot(settings = custom))
            val vm = createViewModel(gateway)
            vm.load("songyan-pinyin", listOf("songyan_pinyin"))
            advanceUntilIdle()

            assertTrue(vm.uiState.value.canReset)
            vm.resetToDefaults()
            // Persists immediately without waiting for the 600 ms debounce timer.
            runCurrent()

            assertEquals(1, gateway.saved.size)
            val expected =
                SongyanPinyinSettings.DEFAULT.copy(
                    performanceTier = PerformanceTier.BALANCE,
                    neuralPrediction = false,
                )
            assertEquals(expected, vm.uiState.value.saved)
            assertEquals(expected, vm.uiState.value.draft)
            assertFalse(vm.uiState.value.canReset)
            assertTrue(vm.uiState.value.savedNotice)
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
}
