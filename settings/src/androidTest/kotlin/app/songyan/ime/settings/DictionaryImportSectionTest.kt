package app.songyan.ime.settings

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import app.songyan.ime.settings.state.ImportedDictionaryInfo
import app.songyan.ime.settings.state.InstalledScheme
import app.songyan.ime.settings.state.StoredSourceInfo
import app.songyan.ime.settings.state.StoredSourceKind
import app.songyan.ime.settings.ui.DictionaryImportUiState
import app.songyan.ime.settings.ui.HotwordsUiState
import app.songyan.ime.settings.ui.SchemeImportUiState
import app.songyan.ime.settings.ui.screens.DictionariesScreenContent
import app.songyan.ime.settings.ui.screens.SchemesScreen
import app.songyan.ime.settings.ui.theme.SongyanTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * Shared custom dictionary import section and dialogs on both [SchemesScreen] and
 * [DictionariesScreenContent]: dictionary rows, remove confirmation, normalized URL submission,
 * and target selection.
 */
class DictionaryImportSectionTest {
    @get:Rule
    val compose = createComposeRule()

    private val builtinDict =
        ImportedDictionaryInfo(
            name = "custom_builtin.dict.yaml",
            entryCount = 1200,
            inUse = true,
            targetSourceId = null,
            targetName = null,
        )
    private val stackedDict =
        ImportedDictionaryInfo(
            name = "custom_rime_ice.dict.yaml",
            entryCount = 340,
            inUse = false,
            targetSourceId = "scheme-1",
            targetName = "雾凇拼音",
        )
    private val builtinSource =
        StoredSourceInfo("songyan-builtin", "松烟内置", StoredSourceKind.BUILTIN, inUse = false)
    private val rimeIceSource =
        StoredSourceInfo("scheme-1", "雾凇拼音", StoredSourceKind.SCHEME, inUse = true)
    private val wanxiangSource =
        StoredSourceInfo("scheme-2", "万象拼音", StoredSourceKind.SCHEME, inUse = false)

    private val urlImports = mutableListOf<Pair<String, String?>>()
    private val removals = mutableListOf<String?>()

    private fun showSchemesScreen(
        sources: List<StoredSourceInfo> = listOf(builtinSource),
        importedDictionary: ImportedDictionaryInfo? = null,
        stackedDictionaries: List<ImportedDictionaryInfo> = emptyList(),
        dictionaryImportAvailable: Boolean = true,
    ) {
        compose.setContent {
            SongyanTheme(dynamicColor = false) {
                SchemesScreen(
                    schemes = listOf(InstalledScheme("songyan_quanpin", "全拼")),
                    inUseSchemeId = "songyan_quanpin",
                    importedDictionary = importedDictionary,
                    dictionaryImport = DictionaryImportUiState.Idle,
                    dictionaryImportAvailable = dictionaryImportAvailable,
                    onImportDictionaryFile = { _, _ -> },
                    onImportDictionaryFromUrl = { url, target -> urlImports += url to target },
                    onRemoveImportedDictionary = { target -> removals += target },
                    onDismissDictionaryImport = {},
                    schemeImport = SchemeImportUiState.Idle,
                    onDismissSchemeImport = {},
                    onCancelImport = {},
                    onRetryImport = {},
                    onUseScheme = {},
                    onBack = null,
                    sources = sources,
                    stackedDictionaries = stackedDictionaries,
                )
            }
        }
    }

    private fun showDictionariesScreen(
        sources: List<StoredSourceInfo> = listOf(builtinSource),
        importedDictionary: ImportedDictionaryInfo? = null,
        stackedDictionaries: List<ImportedDictionaryInfo> = emptyList(),
        dictionaryImportAvailable: Boolean = true,
    ) {
        compose.setContent {
            SongyanTheme(dynamicColor = false) {
                DictionariesScreenContent(
                    hasSongyanPinyin = false,
                    hotwords = HotwordsUiState(available = false, loading = false),
                    sources = sources,
                    importedDictionary = importedDictionary,
                    stackedDictionaries = stackedDictionaries,
                    dictionaryImport = DictionaryImportUiState.Idle,
                    schemeImport = SchemeImportUiState.Idle,
                    dictionaryImportAvailable = dictionaryImportAvailable,
                    onSyncHotwords = {},
                    onSetHotwordsEnabled = {},
                    onSetHotwordsAutoSync = { _, _ -> },
                    onConsumeHotwordsNotice = {},
                    onImportDictionaryFile = { _, _ -> },
                    onImportDictionaryFromUrl = { url, target -> urlImports += url to target },
                    onRemoveImportedDictionary = { target -> removals += target },
                    onDismissDictionaryImport = {},
                    onCancelImport = {},
                    onRetryImport = {},
                    onBack = null,
                )
            }
        }
    }

    private fun scrollTo(text: String) {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(text, substring = true))
    }

    private fun inDialog(text: String) = compose.onNode(hasAnyAncestor(isDialog()) and hasText(text))

    @Test
    fun schemesScreenDisplaysImportedAndStackedDictionaryRowsAndConfirmsRemove() {
        showSchemesScreen(
            importedDictionary = builtinDict,
            stackedDictionaries = listOf(stackedDict),
        )

        scrollTo(str(R.string.schemes_dictionary_section))
        compose.onNodeWithText(str(R.string.schemes_dictionary_section)).assertExists()
        scrollTo(builtinDict.name)
        compose.onNodeWithText(builtinDict.name).assertExists()
        compose
            .onNodeWithText(str(R.string.schemes_dictionary_entry_count, builtinDict.entryCount), substring = true)
            .assertExists()
        scrollTo(stackedDict.name)
        compose.onNodeWithText(stackedDict.name).assertExists()
        compose
            .onNodeWithText(str(R.string.schemes_dictionary_stacked_on, "雾凇拼音"))
            .assertExists()

        // Cancel removal on first row does not invoke callback.
        compose.onAllNodesWithText(str(R.string.schemes_dictionary_remove))[0].performClick()
        inDialog(str(R.string.schemes_dictionary_remove_title)).assertExists()
        inDialog(str(R.string.schemes_dictionary_cancel)).performClick()
        assertEquals(emptyList<String?>(), removals)

        // Confirm removal on stacked dictionary passes its targetSourceId.
        compose.onAllNodesWithText(str(R.string.schemes_dictionary_remove))[1].performClick()
        inDialog(str(R.string.schemes_dictionary_remove)).performClick()
        assertEquals(listOf<String?>("scheme-1"), removals)
    }

    @Test
    fun dictionariesScreenDisplaysImportedAndStackedDictionaryRowsAndConfirmsRemove() {
        showDictionariesScreen(
            importedDictionary = builtinDict,
            stackedDictionaries = listOf(stackedDict),
        )

        compose.onNodeWithText(str(R.string.dictionaries_custom_section)).assertExists()
        compose.onNodeWithText(builtinDict.name).assertExists()
        compose.onNodeWithText(stackedDict.name).assertExists()
        compose
            .onNodeWithText(str(R.string.schemes_dictionary_stacked_on, "雾凇拼音"))
            .assertExists()

        compose.onAllNodesWithText(str(R.string.schemes_dictionary_remove))[0].performClick()
        inDialog(str(R.string.schemes_dictionary_remove_title)).assertExists()
        inDialog(str(R.string.schemes_dictionary_remove)).performClick()
        assertEquals(listOf<String?>(null), removals)
    }

    @Test
    fun schemesScreenSubmitsNormalizedUrlDirectlyWhenNoSchemeTargetsExist() {
        showSchemesScreen(sources = listOf(builtinSource))

        scrollTo(str(R.string.schemes_dictionary_import_url))
        compose.onNodeWithText(str(R.string.schemes_dictionary_import_url)).performClick()

        // Target dialog is skipped; URL dialog opens directly.
        compose.onAllNodesWithText(str(R.string.schemes_dictionary_target_title)).assertCountEquals(0)
        inDialog(str(R.string.schemes_dictionary_url_label)).assertExists()

        // Invalid http link shows error and keeps confirm disabled.
        compose.onNode(hasSetTextAction()).performTextInput("http://example.com/custom.dict.yaml")
        inDialog(str(R.string.schemes_dictionary_url_invalid)).assertExists()
        inDialog(str(R.string.schemes_dictionary_url_confirm)).assertIsNotEnabled()

        // Whitespace-padded https link is normalized before callback submission.
        compose.onNode(hasSetTextAction()).performTextClearance()
        compose.onNode(hasSetTextAction()).performTextInput("  https://example.com/custom.dict.yaml  ")
        inDialog(str(R.string.schemes_dictionary_url_confirm)).assertIsEnabled().performClick()

        assertEquals(listOf("https://example.com/custom.dict.yaml" to null), urlImports)
    }

    @Test
    fun dictionariesScreenSubmitsNormalizedUrlDirectlyWhenNoSchemeTargetsExist() {
        showDictionariesScreen(sources = listOf(builtinSource))

        compose.onNodeWithText(str(R.string.schemes_dictionary_import_url)).performClick()

        compose.onAllNodesWithText(str(R.string.schemes_dictionary_target_title)).assertCountEquals(0)
        compose.onNode(hasSetTextAction()).performTextInput("  https://example.com/dict.yaml  ")
        inDialog(str(R.string.schemes_dictionary_url_confirm)).assertIsEnabled().performClick()

        assertEquals(listOf("https://example.com/dict.yaml" to null), urlImports)
    }

    @Test
    fun schemesScreenTargetDialogPreselectsInUseSchemeAndUsesBuiltinFallback() {
        showSchemesScreen(sources = listOf(rimeIceSource, wanxiangSource))

        scrollTo(str(R.string.schemes_dictionary_import_url))
        compose.onNodeWithText(str(R.string.schemes_dictionary_import_url)).performClick()

        inDialog(str(R.string.schemes_dictionary_target_title)).assertExists()
        inDialog(str(R.string.schemes_dictionary_target_builtin)).assertExists()
        inDialog(rimeIceSource.name).assertIsSelected()

        inDialog(wanxiangSource.name).performClick()
        inDialog(wanxiangSource.name).assertIsSelected()
        inDialog(str(R.string.schemes_dictionary_target_continue)).performClick()

        compose.onNode(hasSetTextAction()).performTextInput("  https://example.com/wanxiang.dict.yaml  ")
        inDialog(str(R.string.schemes_dictionary_url_confirm)).assertIsEnabled().performClick()

        assertEquals(listOf("https://example.com/wanxiang.dict.yaml" to "scheme-2"), urlImports)
    }

    @Test
    fun dictionariesScreenUsesSharedTargetDialogWithPreselectionAndBuiltinFallback() {
        showDictionariesScreen(sources = listOf(rimeIceSource, wanxiangSource))

        compose.onNodeWithText(str(R.string.schemes_dictionary_import_url)).performClick()

        inDialog(str(R.string.schemes_dictionary_target_title)).assertExists()
        inDialog(str(R.string.schemes_dictionary_target_builtin)).assertExists()
        inDialog(rimeIceSource.name).assertIsSelected()

        // Selecting the fallback built-in target passes null as target.
        inDialog(str(R.string.schemes_dictionary_target_builtin)).performClick()
        inDialog(str(R.string.schemes_dictionary_target_builtin)).assertIsSelected()
        inDialog(str(R.string.schemes_dictionary_target_continue)).performClick()

        compose.onNode(hasSetTextAction()).performTextInput("  https://example.com/builtin.dict.yaml  ")
        inDialog(str(R.string.schemes_dictionary_url_confirm)).assertIsEnabled().performClick()

        assertEquals(listOf("https://example.com/builtin.dict.yaml" to null), urlImports)
    }
}
