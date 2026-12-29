package app.songyan.ime.settings

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import app.songyan.ime.settings.state.StoredSourceInfo
import app.songyan.ime.settings.state.StoredSourceKind
import app.songyan.ime.settings.ui.DictionaryImportUiState
import app.songyan.ime.settings.ui.HotwordsUiState
import app.songyan.ime.settings.ui.SchemeImportUiState
import app.songyan.ime.settings.ui.screens.DictionariesScreenContent
import app.songyan.ime.settings.ui.theme.SongyanTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Choosing the scheme an imported dictionary belongs to. */
class DictionariesScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val imports = mutableListOf<Pair<String, String?>>()
    private val first = StoredSourceInfo("first", "First package", StoredSourceKind.SCHEME, inUse = false)
    private val second = StoredSourceInfo("second", "Second package", StoredSourceKind.SCHEME, inUse = false)
    private val builtin = StoredSourceInfo("songyan-builtin", "Built in", StoredSourceKind.BUILTIN, inUse = false)

    private fun openTargets(vararg sources: StoredSourceInfo) {
        compose.setContent {
            SongyanTheme(dynamicColor = false) {
                DictionariesScreenContent(
                    hasSongyanPinyin = false,
                    hotwords = HotwordsUiState(),
                    sources = sources.toList(),
                    importedDictionary = null,
                    stackedDictionaries = emptyList(),
                    dictionaryImport = DictionaryImportUiState.Idle,
                    schemeImport = SchemeImportUiState.Idle,
                    dictionaryImportAvailable = true,
                    onSyncHotwords = {},
                    onSetHotwordsEnabled = {},
                    onSetHotwordsAutoSync = { _, _ -> },
                    onConsumeHotwordsNotice = {},
                    onImportDictionaryFile = { _, _ -> },
                    onImportDictionaryFromUrl = { url, target -> imports += url to target },
                    onRemoveImportedDictionary = {},
                    onDismissDictionaryImport = {},
                    onCancelImport = {},
                    onRetryImport = {},
                    onBack = null,
                )
            }
        }
        val fromUrl = str(R.string.schemes_dictionary_import_url)
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(fromUrl))
        compose.onNodeWithText(fromUrl).performClick()
    }

    private fun assertChosen(name: String) = compose.onNode(hasText(name) and isSelectable()).assertIsSelected()

    @Test
    fun hiddenBuiltinIsNotOfferedAndAPackageStartsSelected() {
        openTargets(first, second)
        compose.onAllNodesWithText(builtin.name).assertCountEquals(0)
        assertChosen(first.name)
        compose.onNodeWithText(str(R.string.schemes_dictionary_target_continue)).performClick()
        compose.onNode(hasSetTextAction()).performTextInput(URL)
        compose.onNodeWithText(str(R.string.schemes_dictionary_url_confirm)).performClick()
        assertEquals(listOf(URL to first.id), imports.toList())
    }

    @Test
    fun visibleBuiltinStartsSelectedWhenNoPackageIsInUse() {
        openTargets(builtin, first)
        assertChosen(builtin.name)
    }

    @Test
    fun packageInUseStartsSelected() {
        openTargets(builtin, first, second.copy(inUse = true))
        assertChosen(second.name)
    }

    private companion object {
        const val URL = "https://example.com/words.txt"
    }
}
