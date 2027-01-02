package app.songyan.ime.settings

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.songyan.ime.layout.ShuangpinHintPreset
import app.songyan.ime.settings.ui.screens.ShuangpinHintScreen
import app.songyan.ime.settings.ui.theme.SongyanTheme
import org.junit.Rule
import org.junit.Test

/** Accessibility tests for the 26 per-letter hint fields in [ShuangpinHintScreen]. */
class ShuangpinHintScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun allTwentySixLetterFieldsExposeDistinctLocalizedLabelsWithoutDuplicateLetterText() {
        compose.setContent {
            SongyanTheme(dynamicColor = false) {
                ShuangpinHintScreen(onBack = {})
            }
        }
        compose.onNodeWithText(str(R.string.shuangpin_new)).performScrollTo().performClick()
        compose.waitForIdle()

        for (row in ShuangpinHintPreset.LETTER_ROWS) {
            for (letter in row) {
                val upper = letter.uppercase()
                val expectedLabel = str(R.string.shuangpin_editor_letter_hint, upper)
                compose
                    .onNode(
                        hasAnyAncestor(isDialog()) and
                            hasSetTextAction() and
                            hasContentDescription(expectedLabel),
                    ).assertExists()
                compose
                    .onNode(hasAnyAncestor(isDialog()) and hasText(upper, substring = false))
                    .assertDoesNotExist()
            }
        }
    }
}
