package app.songyan.ime.settings.ui

import app.songyan.ime.appearance.AppearancePresets
import app.songyan.ime.appearance.SkinDefinition
import app.songyan.ime.settings.state.AppearanceFailure
import app.songyan.ime.settings.state.AppearanceSettingsSource
import app.songyan.ime.settings.state.AppearanceSettingsState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

class AppearanceEditorViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun initializeOnceDoesNotOverwriteUnsavedEditsAfterRefresh() =
        runTest(dispatcher) {
            val baseSkin = AppearancePresets.androidDefault.skin
            val source =
                FakeSource(
                    AppearanceSettingsState(
                        inUseId = "builtin-songyan",
                        skin = baseSkin,
                        available = true,
                    ),
                )
            val viewModel = AppearanceEditorViewModel(source)

            viewModel.initializeIfNeeded(
                themeId = "builtin-songyan",
                available = true,
                baselineName = "Songyan (custom)",
                baselineSkin = baseSkin,
            )
            assertFalse(viewModel.uiState.value.hasChanges)

            viewModel.updateName("My Midnight Theme")
            viewModel.updateSkin { it.copy(keycap = it.keycap.copy(shadow = "subtle")) }
            assertTrue(viewModel.uiState.value.hasChanges)

            // Simulate configuration change triggering refresh() and re-running initializeIfNeeded.
            viewModel.refresh()
            viewModel.initializeIfNeeded(
                themeId = "builtin-songyan",
                available = true,
                baselineName = "Songyan (custom)",
                baselineSkin = baseSkin,
            )

            assertEquals(1, source.refreshes)
            assertEquals("My Midnight Theme", viewModel.uiState.value.draftName)
            assertEquals("subtle", viewModel.uiState.value.draftSkin.keycap.shadow)
            assertTrue(viewModel.uiState.value.hasChanges)
        }

    @Test
    fun adoptsLoadedBaselineWhenSourceBecomesAvailableWhileClean() =
        runTest(dispatcher) {
            val defaultSkin = AppearancePresets.androidDefault.skin
            val loadedSkin = defaultSkin.copy(typography = defaultSkin.typography.copy(family = "serif"))
            val source = FakeSource(AppearanceSettingsState(available = false))
            val viewModel = AppearanceEditorViewModel(source)

            viewModel.initializeIfNeeded(
                themeId = null,
                available = false,
                baselineName = "Default",
                baselineSkin = defaultSkin,
            )
            viewModel.initializeIfNeeded(
                themeId = "user-1",
                available = true,
                baselineName = "My Loaded Theme",
                baselineSkin = loadedSkin,
            )

            assertEquals("My Loaded Theme", viewModel.uiState.value.initialName)
            assertEquals("My Loaded Theme", viewModel.uiState.value.draftName)
            assertEquals("serif", viewModel.uiState.value.draftSkin.typography.family)
            assertFalse(viewModel.uiState.value.hasChanges)
        }

    @Test
    fun resetAndDiscardRestoreBaselineAndClearHasChanges() =
        runTest(dispatcher) {
            val baseSkin = AppearancePresets.androidDefault.skin
            val source = FakeSource(AppearanceSettingsState(inUseId = "user-1", skin = baseSkin, available = true))
            val viewModel = AppearanceEditorViewModel(source)

            viewModel.initializeIfNeeded("user-1", true, "Original", baseSkin)
            viewModel.updateName("Edited")
            viewModel.updateColor(dark = false, key = "panel", hex = "#112233")
            assertTrue(viewModel.uiState.value.hasChanges)

            viewModel.reset()
            assertFalse(viewModel.uiState.value.hasChanges)
            assertEquals("Original", viewModel.uiState.value.draftName)
            assertEquals(baseSkin.normalized(), viewModel.uiState.value.draftSkin)

            viewModel.updateName("Edited Again")
            assertTrue(viewModel.uiState.value.hasChanges)

            viewModel.discard()
            assertFalse(viewModel.uiState.value.hasChanges)
            assertEquals("Original", viewModel.uiState.value.draftName)
        }

    @Test
    fun saveBlocksDuplicateCallsAndResetsWhileInFlight() =
        runTest(dispatcher) {
            val gate = CompletableDeferred<Boolean>()
            val baseSkin = AppearancePresets.androidDefault.skin
            val source =
                FakeSource(
                    initial = AppearanceSettingsState(inUseId = "user-1", skin = baseSkin, available = true),
                    saveGate = gate,
                )
            val viewModel = AppearanceEditorViewModel(source)

            viewModel.initializeIfNeeded("user-1", true, "Original", baseSkin)
            viewModel.updateName("  Updated  ")
            viewModel.updateSkin { it.copy(keycap = it.keycap.copy(shadow = "subtle")) }

            viewModel.save()
            assertTrue(viewModel.uiState.value.saving)

            // Duplicate save and reset while saving must be ignored.
            viewModel.save()
            viewModel.reset()
            assertEquals("  Updated  ", viewModel.uiState.value.draftName)

            gate.complete(true)
            advanceUntilIdle()

            assertEquals(1, source.saveCalls)
            assertEquals("Updated", source.lastSavedName)
            assertEquals("subtle", source.lastSavedSkin?.keycap?.shadow)
            assertFalse(viewModel.uiState.value.saving)
            assertTrue(viewModel.uiState.value.saved)
            assertFalse(viewModel.uiState.value.hasChanges)

            viewModel.consumeSaved()
            assertFalse(viewModel.uiState.value.saved)
        }

    @Test
    fun failedSaveReportsFailureAndRetainsDraft() =
        runTest(dispatcher) {
            val baseSkin = AppearancePresets.androidDefault.skin
            val source =
                FakeSource(
                    initial = AppearanceSettingsState(inUseId = "user-1", skin = baseSkin, available = true),
                    saveSucceeds = false,
                )
            val viewModel = AppearanceEditorViewModel(source)

            viewModel.initializeIfNeeded("user-1", true, "Original", baseSkin)
            viewModel.updateName("Unsaved Name")

            viewModel.save()
            advanceUntilIdle()

            assertFalse(viewModel.uiState.value.saving)
            assertFalse(viewModel.uiState.value.saved)
            assertEquals("Unsaved Name", viewModel.uiState.value.draftName)
            assertTrue(viewModel.uiState.value.hasChanges)
            assertEquals(AppearanceFailure.APPLY_FAILED, viewModel.failure.value)

            viewModel.consumeFailure()
            assertNull(viewModel.failure.value)
        }

    private class FakeSource(
        initial: AppearanceSettingsState,
        private val saveSucceeds: Boolean = true,
        private val saveGate: CompletableDeferred<Boolean>? = null,
    ) : AppearanceSettingsSource {
        private val mutable = MutableStateFlow(initial)
        override val state: StateFlow<AppearanceSettingsState> = mutable.asStateFlow()

        var refreshes: Int = 0
        var saveCalls: Int = 0
        var lastSavedSkin: SkinDefinition? = null
        var lastSavedName: String? = null

        override fun refresh() {
            refreshes++
        }

        override suspend fun select(id: String): Boolean = true

        override suspend fun setDynamicColor(enabled: Boolean): Boolean = true

        override suspend fun updateSkin(
            skin: SkinDefinition,
            nameOverride: String?,
        ): Boolean {
            saveCalls++
            lastSavedSkin = skin
            lastSavedName = nameOverride
            return saveGate?.await() ?: saveSucceeds
        }
    }
}
