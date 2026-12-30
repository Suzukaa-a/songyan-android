package app.songyan.ime.settings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import app.songyan.ime.layout.BuiltinLayouts
import app.songyan.ime.layout.LayoutActionKind
import app.songyan.ime.layout.LayoutAuxiliaryArea
import app.songyan.ime.layout.LayoutRegistry
import app.songyan.ime.layout.PhoneKeypadRailPolicy
import app.songyan.ime.settings.state.InMemoryLayoutLibrarySource
import app.songyan.ime.settings.ui.LayoutEditorViewModel
import app.songyan.ime.settings.ui.LocalLayoutPreview
import app.songyan.ime.settings.ui.screens.LayoutEditorScreen
import app.songyan.ime.settings.ui.theme.SongyanTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** The layout editor changes a layout key by key and refuses a layout the keyboard could not draw. */
class LayoutEditorScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val source = InMemoryLayoutLibrarySource(LayoutRegistry.create())
    private var closed = false
    private var used = false

    private fun show(layoutId: String = "qwerty26") {
        compose.setContent {
            SongyanTheme(dynamicColor = false) {
                CompositionLocalProvider(LocalLayoutPreview provides FakeLayoutPreview) {
                    LayoutEditorScreen(
                        layoutId = layoutId,
                        onClose = { closed = true },
                        onUse = { used = true },
                        viewModel =
                            viewModel(
                                factory =
                                    object : ViewModelProvider.Factory {
                                        @Suppress("UNCHECKED_CAST")
                                        override fun <T : ViewModel> create(
                                            modelClass: Class<T>,
                                            extras: CreationExtras,
                                        ): T = LayoutEditorViewModel(source, layoutId, newId = { "copy-id" }) as T
                                    },
                            ),
                    )
                }
            }
        }
    }

    private fun keyNode(
        row: Int,
        key: Int,
        label: String,
    ) = compose.onNodeWithContentDescription(str(R.string.layout_editor_key_description, row, key, label))

    @Test
    fun theGridShowsTheWholeKeyboardWithItsBottomRowAndCornerMarks() {
        show()
        keyNode(1, 1, "q").assertIsDisplayed()
        keyNode(1, 2, "w").assertIsDisplayed()
        // The bottom row is the fourth row of the grid, not a section further down: the row the
        // keyboard draws, `123 中/英 ， 空格 。 回车`.
        keyNode(4, 4, "空格").assertIsDisplayed()
        compose.onAllNodesWithText(str(R.string.layout_editor_bottom_section)).assertCountEquals(0)
    }

    @Test
    fun aMergedKeysCodesAreEditedApartFromItsTitle() {
        show("merged14")
        keyNode(1, 2, "ER").performClick()
        compose
            .onNode(hasSetTextAction() and hasText(str(R.string.layout_editor_key_codes)))
            .performTextReplacement("wr")
        // e is on no key and w on two: the layout says which and is not saved.
        val missing = str(R.string.layout_editor_codes_missing, "E")
        compose.waitUntil(
            5_000,
        ) { compose.onAllNodesWithText(missing, substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(str(R.string.layout_editor_save)).assertIsNotEnabled()

        keyNode(1, 1, "QW").performScrollTo().performClick().assertIsSelected()
        compose
            .onNode(hasSetTextAction() and hasText(str(R.string.layout_editor_key_codes)))
            .performTextReplacement("qe")
        compose.waitUntil(
            5_000,
        ) { compose.onAllNodesWithText(missing, substring = true).fetchSemanticsNodes().isEmpty() }
        // librime takes printable ASCII only: a stroke drawn as 一 is named and keeps the layout unsaved.
        val codes = compose.onNode(hasSetTextAction() and hasText(str(R.string.layout_editor_key_codes)))
        codes.performTextReplacement("qe一")
        val unusable = str(R.string.layout_editor_codes_unusable, "一")
        compose.waitUntil(5_000) { compose.onAllNodesWithText(unusable).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(str(R.string.layout_editor_save)).assertIsNotEnabled()
        codes.performTextReplacement("qe")
        val save = str(R.string.layout_editor_save)
        compose.waitUntil(5_000) {
            compose
                .onAllNodes(
                    hasText(save) and
                        androidx.compose.ui.test
                            .isEnabled(),
                ).fetchSemanticsNodes()
                .isNotEmpty()
        }
        compose.onNodeWithText(str(R.string.layout_editor_save)).assertIsEnabled().performClick()
        compose.waitForIdle()
        val keys =
            source.registry.value!!
                .layout("merged14")!!
                .rows[0]
                .keys
        // The titles are untouched; the codes are written, and ER, whose e left its codes, sends w.
        assertEquals(listOf("QW", "ER"), keys.take(2).map { it.label })
        assertEquals(listOf("qe", "wr"), keys.take(2).map { it.codes })
        assertEquals(listOf("q", "w"), keys.take(2).map { it.action.value })
        // The other keys got their codes written out, so their grouping stays.
        assertEquals("ty", keys[2].codes)
    }

    @Test
    fun aBottomRowKeyIsSelectedInTheGridAndEditedByTheSelectedKeyFields() {
        show()
        keyNode(4, 4, "空格").performClick()
        compose.onNodeWithText(str(R.string.layout_editor_selected_section, "空格")).assertIsDisplayed()
    }

    @Test
    fun aSpaceBarShowsItsHeldCursorAndKeepsItWhenAnOptionIsAdded() {
        show()
        keyNode(4, 4, "空格").performScrollTo().performClick()
        val cursor = compose.onNode(hasSetTextAction().not() and hasText(str(R.string.layout_action_move_cursor)))
        cursor.performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription(str(R.string.layout_editor_long_press_remove)).assertIsNotEnabled()

        compose.onNodeWithText(str(R.string.layout_editor_long_press_add)).performScrollTo().performClick()
        compose.onNodeWithText(str(R.string.layout_editor_long_press_cursor)).assertExists()
        // The new option takes any action a tap can have.
        compose
            .onNode(
                hasText(str(R.string.layout_editor_long_press_action)) and hasText(str(R.string.layout_action_literal)),
            ).performScrollTo()
            .performClick()
        compose.onNodeWithText(str(R.string.layout_action_clear)).assertExists()
        compose.onNodeWithText(str(R.string.layout_action_voice)).performScrollTo().performClick()
        compose.onNodeWithText(str(R.string.layout_editor_save)).performClick()
        compose.waitForIdle()
        val space =
            source.registry.value!!
                .layout("qwerty26")!!
                .rows
                .last()
                .keys[3]
        assertEquals(
            listOf(LayoutActionKind.MOVE_CURSOR, LayoutActionKind.VOICE),
            space.longPress!!.map { it.action.type },
        )
        assertEquals("语音", space.longPress!!.last().label)
    }

    @Test
    fun anEditedBottomKeyIsSavedAndTheEditorStaysOpen() {
        show()
        keyNode(4, 4, "空格").performScrollTo().performClick()
        compose
            .onAllNodes(
                hasSetTextAction() and
                    androidx.compose.ui.test
                        .hasText("空格"),
            ).onFirst()
            .performTextReplacement("空格键")
        compose.onNodeWithText(str(R.string.layout_editor_save)).performClick()
        compose.waitForIdle()
        assertEquals(
            "空格键",
            source.registry.value!!
                .layout("qwerty26")!!
                .rows
                .last()
                .keys[3]
                .label,
        )
        assertEquals(false, closed)
    }

    @Test
    fun anEditedTitleIsSavedIntoTheCatalogAndTheEditorStaysOpen() {
        show()
        keyNode(1, 1, "q").performClick()
        compose
            .onAllNodes(
                hasSetTextAction() and
                    androidx.compose.ui.test
                        .hasText("q"),
            ).onFirst()
            .performTextClearance()
        compose
            .onAllNodes(
                hasSetTextAction() and
                    androidx.compose.ui.test
                        .hasText(""),
            ).onFirst()
            .performTextInput("qq")
        compose.onNodeWithText(str(R.string.layout_editor_save)).performClick()
        compose.waitForIdle()
        assertEquals(
            "qq",
            source.registry.value!!
                .layout("qwerty26")!!
                .rows[0]
                .keys[0]
                .label,
        )
        assertEquals(false, closed)
        compose.onNode(hasSetTextAction() and hasText("qq")).performTextReplacement("qqq")
        compose
            .onNode(
                hasText(str(R.string.layouts_action_use)) and hasAnyAncestor(hasTestTag("editor_snackbar")),
            ).performClick()
        compose.onNodeWithText(str(R.string.layout_editor_discard_title)).assertIsDisplayed()
        assertEquals(false, used)
        compose.onNodeWithText(str(R.string.layout_editor_keep_editing)).performClick()
        compose.onNode(hasSetTextAction() and hasText("qqq")).assertExists()
        assertEquals(false, used)
        assertEquals(
            "qq",
            source.registry.value!!
                .layout("qwerty26")!!
                .rows[0]
                .keys[0]
                .label,
        )
    }

    @Test
    fun aKeyWithoutATitleIsRefusedWithTheReasonAndNothingIsStored() {
        show()
        keyNode(1, 1, "q").performClick()
        compose
            .onAllNodes(
                hasSetTextAction() and
                    androidx.compose.ui.test
                        .hasText("q"),
            ).onFirst()
            .performTextClearance()
        compose.onNodeWithText(str(R.string.layout_editor_save)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(str(R.string.layout_error_key_label_width)).assertIsDisplayed()
        assertEquals(BuiltinLayouts.qwerty26, source.registry.value!!.layout("qwerty26"))
        assertEquals(false, closed)
    }

    @Test
    fun saveAsCopyLeavesTheOriginalAndAddsALayout() {
        show()
        compose.onNodeWithText(str(R.string.layout_editor_save_copy)).performScrollTo().performClick()
        compose.waitForIdle()
        val registry = source.registry.value!!
        assertEquals(BuiltinLayouts.qwerty26, registry.layout("qwerty26"))
        assertEquals(BuiltinLayouts.qwerty26.name + str(R.string.layout_copy_suffix), registry.layout("copy-id")!!.name)
    }

    @Test
    fun addingAKeyPutsItAfterTheSelectedOneInTheGrid() {
        show()
        keyNode(1, 1, "q").performClick()
        compose.onAllNodesWithContentDescription(str(R.string.layout_editor_add_key)).onFirst().performClick()
        compose.waitForIdle()
        // The new key sits second in the first row, and the old second key moved to third.
        keyNode(1, 2, "·").assertIsDisplayed()
        keyNode(1, 3, "w").assertIsDisplayed()
    }

    @Test
    fun theSplitSettingsOfALayoutAppearOnlyWhenSplittingIsOn() {
        show()
        compose.onAllNodesWithText(str(R.string.layout_editor_split_gap_automatic)).assertCountEquals(0)
        compose.onNodeWithText(str(R.string.layout_editor_split_always)).performScrollTo().performClick()
        compose.onNodeWithText(str(R.string.layout_editor_arrangement_split)).performScrollTo().performClick()
        compose.onNodeWithText(str(R.string.layout_editor_split_gap_automatic)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(str(R.string.layout_editor_split_row, 1, 5)).performScrollTo().assertIsDisplayed()
    }

    // The nine-key layout.

    private fun railNode(
        column: Int,
        index: Int,
        label: String,
    ) = compose.onNodeWithContentDescription(
        str(R.string.layout_editor_rail_key_description, str(column), index, label),
    )

    @Test
    fun theNineKeyGridIsFixedAndItsBottomRowCanAddKeys() {
        show("phone9")
        keyNode(1, 2, "ABC").assertIsDisplayed()
        keyNode(3, 3, "WXYZ").assertIsDisplayed()
        // Only the 3x3 grid is shown: the declared control row (布局, 空格, 🌐) is not a row of it.
        compose
            .onAllNodesWithContentDescription(
                str(R.string.layout_editor_key_description, 4, 1, "布局"),
            ).assertCountEquals(0)
        // The 3x3 grid cannot gain keys or rows or split; the bottom row, selected in the grid, can.
        compose.onAllNodesWithContentDescription(str(R.string.layout_editor_add_key)).assertCountEquals(0)
        keyNode(4, 1, "123").performClick()
        compose.onAllNodesWithContentDescription(str(R.string.layout_editor_add_key)).assertCountEquals(1)
        compose.onAllNodesWithText(str(R.string.layout_editor_add_row)).assertCountEquals(0)
        compose.onAllNodesWithText(str(R.string.layout_editor_split_section)).assertCountEquals(0)
    }

    @Test
    fun aNineKeyKeyIsEditedAndTheControlRowComesBackUnchanged() {
        show("phone9")
        keyNode(2, 2, "JKL").performClick()
        compose
            // The key's own title; its long-press option below has one too.
            .onAllNodes(hasSetTextAction() and hasText(str(R.string.layout_editor_key_label)))
            .onFirst()
            .performTextReplacement("我的")
        compose.onNodeWithText(str(R.string.layout_editor_save)).performClick()
        compose.waitForIdle()
        val stored = source.registry.value!!.layout("phone9")!!
        assertEquals("我的", stored.rows[1].keys[1].label)
        assertEquals(BuiltinLayouts.phone9.rows.last(), stored.rows.last())
        assertEquals(BuiltinLayouts.phone9.auxiliaryAreas, stored.auxiliaryAreas)
    }

    @Test
    fun theSideColumnsAreTheKeyboardsOwnUntilTheUserDeclaresThemAndThenEveryKeyEdits() {
        show("phone9")
        compose.onNodeWithText(str(R.string.layout_editor_rails_bundled_body)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(str(R.string.layout_editor_rails_customize)).performScrollTo().performClick()
        railNode(R.string.layout_editor_rail_leading, 1, "，").performScrollTo().assertIsDisplayed()
        railNode(R.string.layout_editor_rail_trailing, 2, "重输").performScrollTo().assertIsDisplayed()
        // The default column is full. Replace the last symbol through the editor.
        val add = compose.onNodeWithContentDescription(str(R.string.layout_editor_rail_add_leading))
        add.performScrollTo().assertIsNotEnabled()
        railNode(R.string.layout_editor_rail_leading, 4, "！").performScrollTo().performClick()
        compose.onNodeWithContentDescription(str(R.string.layout_editor_rail_remove)).performScrollTo().performClick()
        add.performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithText(str(R.string.layout_editor_save)).performClick()
        compose.waitForIdle()
        val stored = source.registry.value!!.layout("phone9")!!
        val leading =
            stored.auxiliaryAreas!!
                .filter { it.position == LayoutAuxiliaryArea.Position.LEADING && it.keys.isNotEmpty() }
                .flatMap { it.keys }
        assertEquals(listOf("，", "。", "？", "·"), leading.map { it.label })
        assertEquals(false, closed)
    }

    @Test
    fun aNineKeyLayoutSavesAsACopyWithItsDeclaredSideColumns() {
        show("phone9")
        compose.onNodeWithText(str(R.string.layout_editor_rails_customize)).performScrollTo().performClick()
        compose.onNodeWithText(str(R.string.layout_editor_save_copy)).performScrollTo().performClick()
        compose.waitForIdle()
        val registry = source.registry.value!!
        assertEquals(BuiltinLayouts.phone9, registry.layout("phone9") ?: BuiltinLayouts.phone9)
        val copy = registry.layout("copy-id")!!
        assertEquals(false, PhoneKeypadRailPolicy.usesBundledRails(copy))
        assertEquals(BuiltinLayouts.phone9.rows, copy.rows)
    }
}
