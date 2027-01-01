package app.songyan.ime.ime

import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.songyan.ime.keyboard.layout.BuiltinTemplateSchemas
import app.songyan.ime.layout.BuiltinLayouts
import app.songyan.ime.layout.KeyboardComposition
import app.songyan.ime.layout.KeyboardCompositionKey
import app.songyan.ime.layout.LayoutAction
import app.songyan.ime.layout.LayoutActionKind
import app.songyan.ime.layout.LayoutBottomRow
import app.songyan.ime.layout.LayoutInput
import app.songyan.ime.layout.LayoutOption
import app.songyan.ime.layout.LayoutRegistry
import app.songyan.ime.layout.LayoutRow
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/** What a held key does is what its long-press options say, on the keys with a hold of their own too. */
@RunWith(AndroidJUnit4::class)
class HoldOptionsDeviceTest {
    private val cursor = LayoutOption.of(LayoutAction(LayoutActionKind.MOVE_CURSOR))
    private val comma = LayoutOption.of(LayoutAction.literal("，"))
    private val stop = LayoutOption.of(LayoutAction.literal("。"))

    @After
    fun removeTheBoard() {
        instrumentation.runOnMainSync { KeyboardLayoutCatalog.install(LayoutRegistry.create()) }
    }

    /** A 26-key board whose keys matching [match] hold [options], over the text "abcdefghij". */
    private fun withOptions(
        options: List<LayoutOption>,
        match: (LayoutAction) -> Boolean = { it.type == LayoutActionKind.SPACE },
        block: (FeatureHost) -> Unit,
    ) {
        val rows =
            LayoutBottomRow.exportable(BuiltinLayouts.qwerty26).rows.map { row ->
                LayoutRow(row.keys.map { if (match(it.action)) it.withHoldOptions(options) else it })
            }
        val board = BuiltinLayouts.qwerty26.copyWithId("hold-options", "长按").copy(rows = rows)
        instrumentation.runOnMainSync {
            KeyboardLayoutCatalog.install(
                LayoutRegistry
                    .create()
                    .install(board.encoded())
                    .withComposition(
                        KeyboardComposition(mainLayoutID = board.id),
                        KeyboardCompositionKey(BuiltinTemplateSchemas.QUANPIN, LayoutInput.Builtin.QWERTY26).rawValue,
                    ),
            )
        }
        val host = FeatureHost(engine.backend())
        try {
            host.start(initial = TEXT)
            block(host)
        } finally {
            host.close()
            kotlinx.coroutines.runBlocking { host.backend.shutdown() }
        }
    }

    private fun FeatureHost.dp(value: Float): Float = value * main2 { field.resources.displayMetrics.density }

    private fun FeatureHost.caret(): Int = main2 { field.selectionStart }

    /** How far depends on how fast the injected moves arrive; one step alone could be a rounding slip. */
    private fun FeatureHost.assertCursorMovedLeft() = assertTrue("caret at ${caret()}", caret() in 0..TEXT.length - 2)

    private val FeatureHost.space: String get() = string(R.string.ime_space)

    @Test
    fun theCursorStillMovesOnASpaceBarWithOtherOptions() =
        withOptions(listOf(cursor, comma)) { host ->
            val open =
                host.holdAndSlide(host.space, (0..6).map { -host.dp(12f) * it to 0f }) {
                    host.controller.keyboard.popupOpen
                }
            assertTrue("the other options are on show", open.first())
            assertFalse("the slide belongs to the cursor", open.last())
            host.assertCursorMovedLeft()
            assertEquals(TEXT, host.text())
        }

    @Test
    fun risingFromASpaceBarChoosesAnOptionInsteadOfMovingTheCursor() =
        withOptions(listOf(cursor, comma, stop)) { host ->
            val up = host.dp(40f)
            host.holdAndSlide(host.space, listOf(0f to -up)) {}
            assertEquals("the option above the key", "$TEXT，", host.text())
            host.holdAndSlide(host.space, listOf(0f to -up, host.dp(60f) to -up)) {}
            assertEquals("a slide in the popup goes on to the next one", "$TEXT，。", host.text())
        }

    @Test
    fun fallingBackToTheSpaceBarHandsTheFingerToTheCursorAgain() =
        withOptions(listOf(cursor, comma)) { host ->
            host.holdAndSlide(
                host.space,
                listOf(0f to -host.dp(40f), 0f to 0f) + (1..6).map { -host.dp(12f) * it to 0f },
            ) {}
            host.assertCursorMovedLeft()
            assertEquals(TEXT, host.text())
        }

    @Test
    fun aHeldSpaceBarThatNeitherMovesNorChoosesIsStillASpace() =
        withOptions(listOf(cursor, comma)) { host ->
            host.holdAndSlide(host.space, listOf(0f to 0f)) {}
            assertEquals("$TEXT ", host.text())
        }

    @Test
    fun aSpaceBarWithoutTheCursorOptionOpensItsOptions() =
        withOptions(listOf(comma)) { host ->
            host.holdAndSlide(host.space, listOf(0f to 0f)) {}
            assertEquals("$TEXT，", host.text())
        }

    @Test
    fun pullingDownFromASpaceBarTypesNothing() {
        for (options in listOf(listOf(comma), listOf(cursor, comma), listOf(comma, cursor))) {
            withOptions(options) { host ->
                host.holdAndSlide(host.space, listOf(0f to host.dp(80f))) {}
                assertEquals(options.map { it.label }.toString(), TEXT, host.text())
            }
        }
    }

    @Test
    fun slidingOutOfASpaceBarsOptionsTypesNothing() =
        withOptions(listOf(comma)) { host ->
            host.holdAndSlide(host.space, listOf(host.dp(150f) to 0f)) {}
            assertEquals(TEXT, host.text())
        }

    @Test
    fun optionsOnTheLanguageKeyReplaceItsMenu() =
        withOptions(listOf(comma), { it.type == LayoutActionKind.LANGUAGE_SWITCH }) { host ->
            host.longPressControl(ControlKey.LANGUAGE_TOGGLE)
            assertFalse(host.main2 { host.controller.menuOpen })
            assertEquals("$TEXT，", host.text())
        }

    @Test
    fun aLetterKeyCanMoveTheCursorToo() =
        withOptions(listOf(cursor), { it.value == "l" }) { host ->
            host.holdAndSlide("l", (0..6).map { -host.dp(12f) * it to 0f }) {}
            host.assertCursorMovedLeft()
            assertEquals(TEXT, host.text())
            host.type("l")
            assertTrue("a tap still types it", host.main2 { host.editor.composing })
        }

    @Test
    fun aScreenReaderIsOfferedTheCursorAmongTheOptions() =
        withOptions(listOf(cursor, comma)) { host ->
            host.main {
                val keyboard = host.controller.keyboard
                val index = keyboard.keys.indexOfFirst { it.action.type == LayoutActionKind.SPACE }
                val provider = keyboard.accessibilityNodeProvider

                fun named() = provider.createAccessibilityNodeInfo(index)!!.actionList.filter { it.label != null }

                assertTrue(provider.performAction(index, AccessibilityNodeInfo.ACTION_LONG_CLICK, null))
                val option = named().first { it.label == cursor.label }
                assertTrue(named().any { it.label == comma.label })
                assertTrue(provider.performAction(index, option.id, null))
                val left = named().first { it.label == host.string(R.string.ime_cursor_left) }
                assertTrue(provider.performAction(index, left.id, null))
            }
            host.awaitIdle()
            assertEquals(TEXT.length - 1, host.caret())
        }

    private companion object {
        const val TEXT = "abcdefghij"
        val instrumentation = InstrumentationRegistry.getInstrumentation()!!
        lateinit var engine: DeployedEngine

        @BeforeClass
        @JvmStatic
        fun deploy() {
            engine = DeployedEngine("hold-options", english = false)
        }

        @AfterClass
        @JvmStatic
        fun remove() {
            engine.delete()
        }
    }
}
