package app.songyan.ime.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.songyan.ime.keyboard.engine.InputSchemeFamily
import app.songyan.ime.keyboard.engine.LayoutFamilyContext
import app.songyan.ime.keyboard.engine.PublishedKeyboard
import app.songyan.ime.keyboard.layout.KeyboardLayoutKind
import app.songyan.ime.layout.BuiltinLayouts
import app.songyan.ime.layout.KeyboardComposition
import app.songyan.ime.layout.KeyboardCompositionKey
import app.songyan.ime.layout.KeyboardPagePresets
import app.songyan.ime.layout.LayoutInput
import app.songyan.ime.layout.LayoutRegistry
import app.songyan.ime.layout.compositionKey
import app.songyan.ime.settings.state.EngineStatus
import app.songyan.ime.settings.state.InMemoryLayoutLibrarySource
import app.songyan.ime.settings.state.InstalledScheme
import app.songyan.ime.settings.ui.LayoutLibraryViewModel
import app.songyan.ime.settings.ui.screens.CompositionEmptyScreen
import app.songyan.ime.settings.ui.screens.CompositionScreen
import app.songyan.ime.settings.ui.theme.SongyanTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/** 页面搭配 names the everyday marks a pairing cannot type when the symbol page is the user's own. */
class CompositionScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val key = KeyboardCompositionKey("test_ime", LayoutInput.Builtin.QWERTY26)
    private val mine = KeyboardPagePresets.symbolRowsPage(ascii = false).duplicated("my-symbols", "我的符号")

    private fun show(symbolPageId: String) {
        val registry =
            LayoutRegistry
                .create()
                .withPage(mine)
                .withComposition(
                    KeyboardComposition(
                        mainLayoutID = "qwerty26",
                        numericPageID = KeyboardPagePresets.numericKeypad.id,
                        symbolPageID = symbolPageId,
                    ),
                    key.rawValue,
                )
        val viewModel = LayoutLibraryViewModel(InMemoryLayoutLibrarySource(registry))
        compose.setContent {
            SongyanTheme(dynamicColor = false) {
                CompositionScreen(key = key, keyboardName = "全拼", onBack = null, viewModel = viewModel)
            }
        }
    }

    @Test
    fun aSavedPageIsOnlyAppliedAfterChoosingANamedKeyboardAndCanBeTried() {
        val source = InMemoryLayoutLibrarySource(LayoutRegistry.create().withPage(mine))
        val model = LayoutLibraryViewModel(source)
        var activated: PublishedKeyboard? = null
        val keyboard = PublishedKeyboard("test_ime", KeyboardLayoutKind.QWERTY26, "qwerty26")
        var tried = false
        val activation = kotlinx.coroutines.CompletableDeferred<Unit>()
        compose.setContent {
            SongyanTheme(dynamicColor = false) {
                app.songyan.ime.settings.ui.screens.UseContentScreen(
                    contentId = mine.id,
                    isPage = true,
                    schemes =
                        listOf(
                            app.songyan.ime.settings.state
                                .InstalledScheme("test_ime", "全拼"),
                        ),
                    keyboards = listOf(keyboard),
                    sourcesLoaded = true,
                    onActivate = {
                        activated = it
                        activation.await()
                    },
                    onTryOut = { tried = true },
                    onOpenSchemes = {},
                    onChooseScheme = {},
                    engine = EngineStatus.Ready,
                    onBack = {},
                    viewModel = model,
                )
            }
        }
        val target = str(R.string.keyboard_title, "全拼", str(R.string.layout_name_26))
        listOf(R.string.layout_name_14, R.string.layout_name_18, R.string.layout_name_9).forEach { layoutName ->
            compose.onNodeWithText(str(R.string.keyboard_title, "全拼", str(layoutName))).assertDoesNotExist()
        }
        assertNull(activated)
        assertEquals(
            false,
            source.registry.value!!
                .composition(key)
                .symbolPageID == mine.id,
        )
        compose.onNodeWithText(target).performClick()
        assertNull(activated)
        compose.onNodeWithText(str(R.string.content_use_on, target)).performClick()
        compose.waitForIdle()
        assertEquals(keyboard, activated)
        assertEquals(
            mine.id,
            source.registry.value!!
                .composition(keyboard.compositionKey())
                .symbolPageID,
        )
        // The page is the keyboard's own: the pairing of its shape is not written.
        assertEquals(
            setOf(keyboard.id),
            source.registry.value!!
                .compositions.keys,
        )
        compose.onNodeWithText(str(R.string.row_tryout_title)).assertDoesNotExist()
        activation.complete(Unit)
        compose.waitForIdle()
        compose.onNodeWithText(str(R.string.row_tryout_title)).performScrollTo().performClick()
        assertEquals(true, tried)
    }

    @Test
    fun thePairingNamesAPhysicalBoardInsteadOfItsShape() {
        val zhuyin = KeyboardCompositionKey("bopomofo_tw", LayoutInput.Builtin.QWERTY26)
        val registry =
            LayoutRegistry
                .create()
                .withComposition(KeyboardComposition(mainLayoutID = "zhuyin41"), zhuyin.rawValue)
        val model = LayoutLibraryViewModel(InMemoryLayoutLibrarySource(registry))
        compose.setContent {
            SongyanTheme(dynamicColor = false) {
                CompositionScreen(
                    key = zhuyin,
                    keyboardName = str(R.string.keyboard_title, "注音", str(R.string.layout_name_zhuyin41)),
                    families = LayoutFamilyContext.of("bopomofo_tw" to InputSchemeFamily.ZHUYIN),
                    onBack = null,
                    viewModel = model,
                )
            }
        }
        val name = str(R.string.keyboard_title, "注音", str(R.string.layout_name_zhuyin41))
        compose.onNodeWithText(str(R.string.composition_body, name)).assertExists()
        // The layout is the keyboard's own: the page offers no other layout to pick.
        compose.onNodeWithText(str(R.string.layout_name_zhuyin41)).assertDoesNotExist()
        compose.onNodeWithText(str(R.string.layout_name_26)).assertDoesNotExist()
        compose.onNodeWithText(BuiltinLayouts.zhuyin41.name).assertDoesNotExist()
    }

    private val keypadMisses =
        listOf(
            "-",
            "/",
            "：",
            "；",
            "（",
            "）",
            "¥",
            "@",
            "“",
            "”",
            "。",
            "、",
            "…",
            "%",
            ":",
            ";",
            "(",
            ")",
            "$",
            "&",
            "\"",
            "'",
            "#",
            "+",
        )

    @Test
    fun aUsersSymbolPagePairedWithTheKeypadNamesTheMarksItLacks() {
        show(mine.id)
        compose
            .onNodeWithText(str(R.string.composition_missing_marks, keypadMisses.joinToString(" ")))
            .performScrollTo()
            .assertExists()
    }

    @Test
    fun aBuiltInSymbolPageNamesNothing() {
        show(KeyboardPagePresets.symbolsSystem.id)
        compose.waitForIdle()
        compose
            .onNodeWithText(str(R.string.composition_missing_marks, keypadMisses.joinToString(" ")))
            .assertDoesNotExist()
    }

    @Test
    fun theEmptyPageWaitsForASchemeBeingPreparedAndNeverOffersToAddAnother() {
        var engine by mutableStateOf<EngineStatus>(EngineStatus.Preparing(40))
        var hasSchemes by mutableStateOf(false)
        var added = 0
        var chosen = 0
        compose.setContent {
            SongyanTheme(dynamicColor = false) {
                CompositionEmptyScreen(engine, hasSchemes, null, { added++ }, { chosen++ })
            }
        }
        compose.onNodeWithText(str(R.string.composition_needs_scheme)).assertDoesNotExist()
        compose.onNodeWithText(str(R.string.schemes_add_title)).assertDoesNotExist()

        // Prepared, but nothing in use: the way out is the scheme list, not another download.
        engine = EngineStatus.Ready
        hasSchemes = true
        compose.onNodeWithText(str(R.string.composition_needs_scheme)).assertDoesNotExist()
        compose.onNodeWithText(str(R.string.composition_choose_scheme)).performClick()
        assertEquals(1, chosen)

        hasSchemes = false
        compose.onNodeWithText(str(R.string.schemes_add_title)).performClick()
        assertEquals(1, added)
    }

    @Test
    fun useContentEmptyTargetsShowsRecoveryStateMessageAndNonEmptyUsesSelectableGroup() {
        val source = InMemoryLayoutLibrarySource(LayoutRegistry.create().withPage(mine))
        val model = LayoutLibraryViewModel(source)
        var chosen = 0
        var keyboards by mutableStateOf<List<PublishedKeyboard>>(emptyList())
        compose.setContent {
            SongyanTheme(dynamicColor = false) {
                app.songyan.ime.settings.ui.screens.UseContentScreen(
                    contentId = mine.id,
                    isPage = true,
                    schemes = listOf(InstalledScheme("test_ime", "全拼")),
                    keyboards = keyboards,
                    sourcesLoaded = true,
                    onActivate = {},
                    onTryOut = {},
                    onOpenSchemes = {},
                    onChooseScheme = { chosen++ },
                    engine = EngineStatus.Ready,
                    onBack = {},
                    viewModel = model,
                )
            }
        }
        compose.onNodeWithText(str(R.string.content_use_empty_title)).assertExists()
        compose.onNodeWithText(str(R.string.content_use_empty_body)).assertExists()
        compose.onNodeWithText(str(R.string.composition_choose_scheme)).performClick()
        assertEquals(1, chosen)

        keyboards = listOf(PublishedKeyboard("test_ime", KeyboardLayoutKind.QWERTY26, "qwerty26"))
        compose.waitForIdle()
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)).assertExists()
    }
}
