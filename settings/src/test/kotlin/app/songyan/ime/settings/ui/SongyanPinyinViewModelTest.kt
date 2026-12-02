package app.songyan.ime.settings.ui

import app.songyan.ime.packages.SongyanPinyinSettings
import app.songyan.ime.packages.SongyanPinyinSettings.FeatureGroup
import app.songyan.ime.packages.SongyanPinyinSettings.PairedPunctuationStyle
import app.songyan.ime.packages.SongyanPinyinSettings.PunctuationMode
import app.songyan.ime.packages.SongyanPinyinSettings.ScriptMode
import app.songyan.ime.settings.state.FeatureChangeResult
import app.songyan.ime.settings.state.SongyanPinyinGateway
import app.songyan.ime.settings.state.SongyanPinyinSnapshot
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
    ) : SongyanPinyinGateway {
        override val available: Boolean = true
        val saved = mutableListOf<Pair<String, SongyanPinyinSettings>>()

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

            vm.toggleFuzzyPair("uan-uang")
            vm.toggleFuzzyPair("z-zh")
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
            assertEquals(listOf("z-zh", "uan-uang"), persisted.fuzzyPairs)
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
    fun commonFuzzyPresetAndClearUpdateDraftCleanly() =
        runTest(dispatcher) {
            val vm = SongyanPinyinViewModel(FakeGateway())
            vm.load("songyan-pinyin", listOf("songyan_pinyin"))
            advanceUntilIdle()

            vm.applyCommonFuzzyPreset()
            assertEquals(
                listOf("z-zh", "c-ch", "s-sh", "an-ang", "en-eng", "in-ing"),
                vm.uiState.value.draft.fuzzyPairs,
            )

            vm.clearFuzzyPairs()
            assertTrue(
                vm.uiState.value.draft.fuzzyPairs
                    .isEmpty(),
            )
            assertFalse(vm.uiState.value.hasUnsavedChanges)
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
            val custom = SongyanPinyinSettings(fuzzyPairs = listOf("r-l"), englishMixed = false)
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
}
