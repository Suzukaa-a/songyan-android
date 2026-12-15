package app.songyan.ime.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import app.songyan.ime.appearance.AppearancePresets
import app.songyan.ime.appearance.SkinDefinition
import app.songyan.ime.settings.state.AppearanceOption
import app.songyan.ime.settings.state.AppearanceSettingsSource
import app.songyan.ime.settings.state.AppearanceSettingsState
import app.songyan.ime.settings.ui.AppearanceViewModel
import app.songyan.ime.settings.ui.screens.AppearanceEditorScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class AppearanceEditorScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private fun str(id: Int): String = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    private class FakeSource(
        initial: AppearanceSettingsState,
    ) : AppearanceSettingsSource {
        override val state: StateFlow<AppearanceSettingsState> = MutableStateFlow(initial)
        var savedSkin: SkinDefinition? = null
        var savedName: String? = null

        override fun refresh() = Unit

        override suspend fun select(id: String): Boolean = true

        override suspend fun setDynamicColor(enabled: Boolean): Boolean = true

        override suspend fun updateSkin(
            skin: SkinDefinition,
            nameOverride: String?,
        ): Boolean {
            savedSkin = skin
            savedName = nameOverride
            return true
        }
    }

    @Test
    fun editsGradientKeyShapeFontStyleAndSavesCleanly() {
        val source =
            FakeSource(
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
                ),
            )
        val model = AppearanceViewModel(source)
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
}
