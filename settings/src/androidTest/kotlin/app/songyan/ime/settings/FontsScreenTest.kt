package app.songyan.ime.settings

import android.graphics.Typeface
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import app.songyan.ime.appearance.font.FontRole
import app.songyan.ime.settings.state.FontEntry
import app.songyan.ime.settings.state.FontGateway
import app.songyan.ime.settings.state.FontImportResult
import app.songyan.ime.settings.ui.FontsViewModel
import app.songyan.ime.settings.ui.screens.FontsScreen
import app.songyan.ime.settings.ui.theme.SongyanTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test

/** Loading state of Settings → Fonts: one top bar, one back button, and one progress indicator. */
class FontsScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private class GatedFontGateway(
        private val gate: CompletableDeferred<Unit>,
    ) : FontGateway {
        override val fonts: Flow<List<FontEntry>> =
            flow {
                gate.await()
                emit(emptyList())
            }

        override fun choice(role: FontRole): Flow<String> = flowOf("")

        override suspend fun import(uris: List<Uri>) = FontImportResult()

        override suspend fun delete(file: String) = Unit

        override suspend fun choose(
            role: FontRole,
            file: String,
        ) = Unit

        override fun previewTypeface(files: List<String>): Typeface? = null
    }

    @Test
    fun loadingShowsSingleTopBarBackButtonAndProgressIndicator() {
        val gate = CompletableDeferred<Unit>()
        val viewModel = FontsViewModel(GatedFontGateway(gate))
        compose.setContent {
            SongyanTheme(dynamicColor = false) {
                FontsScreen(onBack = {}, viewModel = viewModel)
            }
        }
        compose.waitForIdle()

        compose.onAllNodes(hasText(str(R.string.fonts_title))).assertCountEquals(1)
        compose.onAllNodes(hasContentDescription(str(R.string.action_back))).assertCountEquals(1)
        val progress = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
        compose.onAllNodes(progress).assertCountEquals(1)
        compose.onNode(progress).assertIsDisplayed()
        compose.onNodeWithText(str(R.string.fonts_candidates_section)).assertDoesNotExist()

        compose.runOnIdle { gate.complete(Unit) }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(hasText(str(R.string.fonts_candidates_section))).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodes(progress).assertCountEquals(0)
        compose.onAllNodes(hasText(str(R.string.fonts_title))).assertCountEquals(1)
        compose.onAllNodes(hasContentDescription(str(R.string.action_back))).assertCountEquals(1)
    }
}
