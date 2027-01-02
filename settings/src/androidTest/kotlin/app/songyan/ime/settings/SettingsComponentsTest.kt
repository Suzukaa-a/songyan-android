package app.songyan.ime.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.songyan.ime.settings.ui.components.RadioRow
import app.songyan.ime.settings.ui.components.SectionHeader
import app.songyan.ime.settings.ui.components.SettingsRow
import app.songyan.ime.settings.ui.components.SteppedSlider
import app.songyan.ime.settings.ui.components.SwitchRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import android.graphics.Color as AndroidColor

/** Material list rows, headings for groups, and touch targets of at least 48 dp. */
class SettingsComponentsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aSectionHeaderIsAnnouncedAsAHeading() {
        compose.setContent { MaterialTheme { SectionHeader("键盘") } }
        compose.onNodeWithText("键盘").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun everyKindOfClickableRowIsAtLeast48DpTall() {
        compose.setContent {
            MaterialTheme {
                Column {
                    SettingsRow(title = "navigate", subtitle = null, onClick = {})
                    RadioRow(title = "radio", selected = false, onClick = {})
                    SwitchRow(title = "switch", subtitle = null, checked = false, onCheckedChange = {})
                }
            }
        }
        for (title in listOf("navigate", "radio", "switch")) {
            compose.onNode(hasClickAction() and hasText(title)).assertHeightIsAtLeast(48.dp)
        }
    }

    @Test
    fun aDisabledSettingsRowIsNotEnabledBlocksClicksAndDimsText() {
        var clicks = 0
        val colors =
            lightColorScheme(
                surface = Color.White,
                onSurface = Color.Black,
                onSurfaceVariant = Color.Black,
            )
        compose.setContent {
            MaterialTheme(colorScheme = colors) {
                Column {
                    SettingsRow(
                        title = "MMMMMM",
                        subtitle = "MMMMMM",
                        enabled = true,
                        onClick = {},
                        modifier = Modifier.testTag("enabled_row"),
                    )
                    SettingsRow(
                        title = "MMMMMM",
                        subtitle = "MMMMMM",
                        enabled = false,
                        onClick = { clicks++ },
                        modifier = Modifier.testTag("disabled_row"),
                    )
                }
            }
        }

        val disabledNode = compose.onNodeWithTag("disabled_row")
        disabledNode.assertIsNotEnabled()
        disabledNode.performClick()
        assertEquals(0, clicks)

        val enabledBitmap = compose.onNodeWithTag("enabled_row").captureToImage().asAndroidBitmap()
        val disabledBitmap = disabledNode.captureToImage().asAndroidBitmap()

        // Headline occupies the upper half and supporting text occupies the lower half.
        // Black (0) at 0.38f alpha over white (255) blends to ~158 (255 * 0.62).
        val enabledHeadlineMin = minRedInVerticalRange(enabledBitmap, 0, enabledBitmap.height / 2)
        val enabledSubtitleMin = minRedInVerticalRange(enabledBitmap, enabledBitmap.height / 2, enabledBitmap.height)
        val disabledHeadlineMin = minRedInVerticalRange(disabledBitmap, 0, disabledBitmap.height / 2)
        val disabledSubtitleMin =
            minRedInVerticalRange(disabledBitmap, disabledBitmap.height / 2, disabledBitmap.height)

        assertTrue("expected dark enabled headline, got $enabledHeadlineMin", enabledHeadlineMin < 40)
        assertTrue("expected dark enabled subtitle, got $enabledSubtitleMin", enabledSubtitleMin < 40)
        assertTrue("expected 0.38f dimmed headline (~158), got $disabledHeadlineMin", disabledHeadlineMin in 145..185)
        assertTrue("expected 0.38f dimmed subtitle (~158), got $disabledSubtitleMin", disabledSubtitleMin in 145..185)
    }

    private fun minRedInVerticalRange(
        bitmap: android.graphics.Bitmap,
        startY: Int,
        endY: Int,
    ): Int {
        var minRed = 255
        for (y in startY until endY) {
            for (x in 0 until bitmap.width) {
                val red = AndroidColor.red(bitmap.getPixel(x, y))
                if (red < minRed) minRed = red
            }
        }
        return minRed
    }

    @Test
    fun aSwitchRowFlipsFromAnywhereOnTheRow() {
        var checked = false
        compose.setContent {
            MaterialTheme {
                SwitchRow(title = "开关", subtitle = "说明", checked = checked, onCheckedChange = { checked = it })
            }
        }
        compose.onNodeWithText("说明").performClick()
        assertTrue(checked)
    }

    @Test
    fun aRadioRowReportsItsSelectionOnce() {
        compose.setContent {
            MaterialTheme {
                Column {
                    RadioRow(title = "一", selected = true, onClick = {})
                    RadioRow(title = "二", selected = false, onClick = {})
                }
            }
        }
        compose.onNode(hasClickAction() and hasText("一")).assertIsSelected()
        val selected =
            compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)).fetchSemanticsNodes()
        assertEquals(1, selected.size)
    }

    @Test
    fun steppedSliderExposesLabelAndDomainState() {
        compose.setContent {
            MaterialTheme {
                SteppedSlider(
                    value = 400,
                    range = 200..600,
                    step = 50,
                    contentDescription = "Long-press delay",
                    stateDescription = "400 ms",
                    onChange = {},
                )
            }
        }
        compose
            .onNode(hasContentDescription("Long-press delay") and hasStateDescription("400 ms"))
            .assertExists()
    }
}
