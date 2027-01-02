package app.songyan.ime.settings

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import app.songyan.ime.appearance.AppearancePresets
import app.songyan.ime.appearance.SkinDefinition
import app.songyan.ime.settings.state.AppearanceOption
import app.songyan.ime.settings.state.AppearanceSettingsSource
import app.songyan.ime.settings.state.AppearanceSettingsState
import app.songyan.ime.settings.ui.AppearanceEditorViewModel
import app.songyan.ime.settings.ui.EditorNavigationConfirmation
import app.songyan.ime.settings.ui.EditorNavigationController
import app.songyan.ime.settings.ui.LocalEditorNavigationGuard
import app.songyan.ime.settings.ui.screens.AppearanceEditorScreen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class AppearanceEditorScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun str(
        id: Int,
        vararg args: Any,
    ): String = InstrumentationRegistry.getInstrumentation().targetContext.getString(id, *args)

    private fun builtInState(): AppearanceSettingsState =
        AppearanceSettingsState(
            appearances =
                listOf(
                    AppearanceOption(
                        id = AppearancePresets.SONGYAN_ID,
                        name = null,
                        builtIn = true,
                        skin = AppearancePresets.androidDefault.skin,
                    ),
                ),
            inUseId = AppearancePresets.SONGYAN_ID,
            skin = AppearancePresets.androidDefault.skin,
            inUseName = AppearancePresets.androidDefault.name,
            available = true,
        )

    private class FakeSource(
        initial: AppearanceSettingsState,
        private val saveGate: CompletableDeferred<Boolean>? = null,
    ) : AppearanceSettingsSource {
        private val mutable = MutableStateFlow(initial)
        override val state: StateFlow<AppearanceSettingsState> = mutable
        var refreshCalls = 0
        var saveCalls = 0
        var savedSkin: SkinDefinition? = null
        var savedName: String? = null

        override fun refresh() {
            refreshCalls++
            // Emit a fresh state copy as a real repository reload after recreation would.
            mutable.value = mutable.value.copy()
        }

        override suspend fun select(id: String): Boolean = true

        override suspend fun setDynamicColor(enabled: Boolean): Boolean = true

        override suspend fun updateSkin(
            skin: SkinDefinition,
            nameOverride: String?,
        ): Boolean {
            saveCalls++
            savedSkin = skin
            savedName = nameOverride
            return saveGate?.await() ?: true
        }
    }

    @Test
    fun editsGradientKeyShapeFontStyleAndSavesCleanly() {
        val source = FakeSource(builtInState())
        val model = AppearanceEditorViewModel(source)
        var backCalls = 0
        compose.setContent {
            MaterialTheme {
                AppearanceEditorScreen(
                    onBack = { backCalls++ },
                    viewModel = model,
                )
            }
        }

        // Switch background to Gradient and verify direction + stop rows appear.
        compose.onNodeWithText(str(R.string.appearance_editor_bg_gradient)).performClick()
        compose.onNodeWithText(str(R.string.appearance_editor_bg_dir_diagonal)).performClick()

        // Switch to Key shape tab and toggle subtle shadow.
        compose.onNodeWithText(str(R.string.appearance_editor_tab_keycap)).performClick()
        compose.onNodeWithText(str(R.string.appearance_editor_shadow_subtle)).performClick()

        // Switch to Spacing & text tab and pick Serif font style.
        compose.onNodeWithText(str(R.string.appearance_editor_tab_type)).performClick()
        compose.onNodeWithText(str(R.string.appearance_editor_family_serif)).performScrollTo().performClick()

        // Reset button appears when modified.
        compose.onNodeWithText(str(R.string.appearance_editor_reset)).assertIsDisplayed()

        // Save commits the edited skin with localized copy name.
        compose.onNodeWithText(str(R.string.layout_editor_save)).performClick()
        compose.waitForIdle()

        val saved = source.savedSkin
        assertNotNull(saved)
        assertEquals("subtle", saved!!.keycap.shadow)
        assertEquals("serif", saved.typography.family)
        assertTrue(
            "expected localized built-in copy name, got ${source.savedName}",
            source.savedName?.contains(str(R.string.appearance_name_songyan)) == true,
        )
        assertEquals(1, backCalls)
    }

    @Test
    fun unsavedEditsSurviveConfigurationChangeAndRefresh() {
        val source = FakeSource(builtInState())
        val model = AppearanceEditorViewModel(source)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MaterialTheme {
                AppearanceEditorScreen(
                    onBack = {},
                    viewModel = model,
                )
            }
        }

        compose.onNode(hasSetTextAction()).performTextClearance()
        compose.onNode(hasSetTextAction()).performTextInput("Forest Dusk")
        compose.onNodeWithText(str(R.string.appearance_editor_tab_keycap)).performClick()
        compose.onNodeWithText(str(R.string.appearance_editor_shadow_subtle)).performClick()

        // Emulate configuration change (recreation) while ViewModel survives.
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()

        assertTrue("expected refresh() to run again on recreation", source.refreshCalls >= 2)
        assertEquals("Forest Dusk", model.uiState.value.draftName)
        assertEquals("subtle", model.uiState.value.draftSkin.keycap.shadow)
        compose.onNodeWithText(str(R.string.appearance_editor_reset)).assertIsDisplayed()

        // Switch back to Colors tab and confirm the edited name is still displayed.
        compose.onNodeWithText(str(R.string.appearance_editor_tab_colors)).performClick()
        compose.onNode(hasSetTextAction() and hasText("Forest Dusk")).assertIsDisplayed()
    }

    @Test
    fun twoPaneNavigationGuardPromptsBeforeDiscardingUnsavedEdits() {
        val source = FakeSource(builtInState())
        val model = AppearanceEditorViewModel(source)
        val controller = EditorNavigationController()
        var navigated = 0
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalEditorNavigationGuard provides controller) {
                    AppearanceEditorScreen(
                        onBack = {},
                        viewModel = model,
                    )
                    EditorNavigationConfirmation(controller)
                }
            }
        }

        compose.onNode(hasSetTextAction()).performTextClearance()
        compose.onNode(hasSetTextAction()).performTextInput("Unsaved Theme")
        compose.waitForIdle()

        // Simulate tapping another section in the two-pane navigation rail.
        compose.runOnIdle { controller.request { navigated++ } }
        compose.waitForIdle()

        compose.onNodeWithText(str(R.string.layout_editor_discard_title)).assertIsDisplayed()
        assertEquals(0, navigated)

        // Keeping edits dismisses the dialog and retains draft state.
        compose.onNodeWithText(str(R.string.layout_editor_keep_editing)).performClick()
        compose.waitForIdle()
        assertEquals(0, navigated)
        assertEquals("Unsaved Theme", model.uiState.value.draftName)

        // Confirming discard resets editor state and runs the pending navigation.
        compose.runOnIdle { controller.request { navigated++ } }
        compose.waitForIdle()
        compose.onNodeWithText(str(R.string.layout_editor_discard)).performClick()
        compose.waitForIdle()

        assertEquals(1, navigated)
        assertFalse(model.uiState.value.hasChanges)
    }

    @Test
    fun resetRevertsDraftImmediately() {
        val source = FakeSource(builtInState())
        val model = AppearanceEditorViewModel(source)
        compose.setContent {
            MaterialTheme {
                AppearanceEditorScreen(
                    onBack = {},
                    viewModel = model,
                )
            }
        }

        val initialName = model.uiState.value.initialName
        compose.onNode(hasSetTextAction()).performTextClearance()
        compose.onNode(hasSetTextAction()).performTextInput("Draft To Reset")
        compose.waitForIdle()
        assertTrue(model.uiState.value.hasChanges)

        // Tapping Reset immediately reverts draftName and draftSkin and hides the Reset button.
        compose.onNodeWithText(str(R.string.appearance_editor_reset)).performClick()
        compose.waitForIdle()

        assertEquals(initialName, model.uiState.value.draftName)
        assertFalse(model.uiState.value.hasChanges)
        compose.onNodeWithText(str(R.string.appearance_editor_reset)).assertDoesNotExist()
    }

    @Test
    fun savingBlocksBackNavigationAndDuplicateSaveTaps() {
        val gate = CompletableDeferred<Boolean>()
        val source = FakeSource(builtInState(), saveGate = gate)
        val model = AppearanceEditorViewModel(source)
        var backCalls = 0
        compose.setContent {
            MaterialTheme {
                AppearanceEditorScreen(
                    onBack = { backCalls++ },
                    viewModel = model,
                )
            }
        }

        compose.onNode(hasSetTextAction()).performTextClearance()
        compose.onNode(hasSetTextAction()).performTextInput("In Flight Save")
        compose.onNodeWithText(str(R.string.layout_editor_save)).performClick()
        compose.waitForIdle()

        // Save button is disabled while saving, and back navigation is blocked.
        compose.onNodeWithText(str(R.string.layout_editor_save)).assertIsNotEnabled()
        compose.onNode(hasContentDescription(str(R.string.action_back))).performClick()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()

        assertEquals(1, source.saveCalls)
        assertEquals(0, backCalls)
        compose.onNodeWithText(str(R.string.appearance_editor_discard_title)).assertDoesNotExist()

        gate.complete(true)
        compose.waitForIdle()

        assertEquals(1, backCalls)
    }

    @Test
    fun colorPickerDialogExposesAccessibleSwatchesSlidersAndRevertButton() {
        val state = builtInState()
        val source = FakeSource(state)
        val model = AppearanceEditorViewModel(source)
        compose.setContent {
            MaterialTheme {
                AppearanceEditorScreen(
                    onBack = {},
                    viewModel = model,
                )
            }
        }

        // Open ColorPickerDialog for Panel background.
        compose.onNodeWithText(str(R.string.appearance_color_panel)).performScrollTo().performClick()
        compose.waitForIdle()

        val hexField = compose.onNode(hasAnyAncestor(isDialog()) and hasSetTextAction())
        val initialPanelHex =
            hexField
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.EditableText)
                ?.text
                .orEmpty()
                .uppercase()

        // Revert button meets 48 dp height, Role.Button, and localized contentDescription.
        val revertLabel = str(R.string.appearance_color_revert, initialPanelHex)
        val revertNode = compose.onNode(hasAnyAncestor(isDialog()) and hasContentDescription(revertLabel))
        revertNode.assertHeightIsAtLeast(48.dp)
        revertNode.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))

        // Channel sliders expose localized contentDescription and non-empty stateDescription.
        for (channelRes in listOf(
            R.string.appearance_color_hue,
            R.string.appearance_color_saturation,
            R.string.appearance_color_brightness,
            R.string.appearance_color_alpha,
        )) {
            compose
                .onNode(
                    hasAnyAncestor(isDialog()) and
                        hasContentDescription(str(channelRes)) and
                        SemanticsMatcher("non-empty stateDescription") { node ->
                            node.config
                                .getOrNull(SemanticsProperties.StateDescription)
                                .orEmpty()
                                .isNotEmpty()
                        },
                ).assertExists()
        }

        // All 14 preset swatches expose Role.RadioButton and >= 48 dp touch targets.
        val radioMatcher =
            hasAnyAncestor(isDialog()) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        val swatches = compose.onAllNodes(radioMatcher)
        assertEquals(14, swatches.fetchSemanticsNodes().size)
        for (index in 0 until 14) {
            swatches[index].assertWidthIsAtLeast(48.dp)
            swatches[index].assertHeightIsAtLeast(48.dp)
        }

        // Selecting a swatch marks it selected, and tapping revert restores the original hex.
        val blackSwatch =
            str(R.string.appearance_color_swatch_description, str(R.string.appearance_swatch_black), "#000000")
        compose.onNodeWithContentDescription(blackSwatch).performScrollTo().performClick()
        compose.onNodeWithContentDescription(blackSwatch).assertIsSelected()

        revertNode.performScrollTo().performClick()
        compose.onNode(hasAnyAncestor(isDialog()) and hasSetTextAction() and hasText(initialPanelHex)).assertExists()
    }
}
