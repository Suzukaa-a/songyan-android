package app.songyan.ime.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import app.songyan.ime.settings.state.InMemorySettingsPreferences
import app.songyan.ime.settings.ui.ShuangpinHintViewModel
import app.songyan.ime.settings.ui.screens.ShuangpinHintScreen
import app.songyan.ime.settings.ui.theme.SongyanTheme
import org.junit.Rule
import org.junit.Test

class ShuangpinHintScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun openEditorDraftHintsAndDiscardPromptSurviveRecreation() {
        val preferences = InMemorySettingsPreferences()
        val model = ShuangpinHintViewModel(preferences)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            SongyanTheme(dynamicColor = false) {
                ShuangpinHintScreen(onBack = null, viewModel = model)
            }
        }

        val nameField = hasSetTextAction() and hasText(str(R.string.shuangpin_editor_name))

        compose.onNodeWithText(str(R.string.shuangpin_new)).performScrollTo().performClick()
        compose.onNode(nameField).assertIsDisplayed()

        // Field 0 is the preset name; fields 1 and 2 are letters Q and W in row 1.
        compose.onAllNodes(hasSetTextAction())[1].performTextInput("iu")
        compose.onAllNodes(hasSetTextAction())[2].performTextInput("abcdefghijklmnopq")

        compose.onNodeWithContentDescription(str(R.string.action_back)).performClick()
        compose.onNodeWithText(str(R.string.shuangpin_editor_discard_title)).assertIsDisplayed()

        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()

        compose.onNodeWithText(str(R.string.shuangpin_editor_discard_title)).assertIsDisplayed()
        compose.onNodeWithText(str(R.string.shuangpin_cancel)).performClick()
        compose.waitForIdle()

        compose.onNode(nameField).assertIsDisplayed()
        compose.onNode(hasSetTextAction() and hasText("iu")).assertExists()
        compose.onNode(hasSetTextAction() and hasText("abcdefghijklmnopq")).assertExists()
    }
}
