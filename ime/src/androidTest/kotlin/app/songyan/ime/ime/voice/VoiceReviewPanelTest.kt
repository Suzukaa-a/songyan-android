package app.songyan.ime.ime.voice

import android.content.res.Configuration
import android.graphics.Rect
import android.view.View.MeasureSpec
import android.widget.Button
import android.widget.ImageButton
import androidx.core.view.descendants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.songyan.ime.ime.KeyboardPalette
import app.songyan.ime.ime.R
import app.songyan.ime.keyboard.engine.VoiceReplacement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class VoiceReviewPanelTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun VoiceReviewPanel.fit(
        widthDp: Int,
        heightDp: Int = 190,
    ) {
        val density = resources.displayMetrics.density
        val width = (widthDp * density).roundToInt()
        val height = (heightDp * density).roundToInt()
        measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
        )
        layout(0, 0, width, height)
    }

    private fun VoiceReviewPanel.button(label: String): Button =
        descendants.filterIsInstance<Button>().single { it.text.toString() == label }

    private fun VoiceReviewPanel.icon(label: Int): ImageButton =
        descendants.filterIsInstance<ImageButton>().single { it.contentDescription == resources.getString(label) }

    @Test
    fun narrowReviewKeepsLongActionLabelsReadableAtLargeFontSizes() {
        instrumentation.runOnMainSync {
            val config =
                Configuration(context.resources.configuration).apply {
                    setLocale(Locale.JAPANESE)
                    fontScale = 1.55f
                }
            val large = context.createConfigurationContext(config)
            val panel = VoiceReviewPanel(large, onInsert = {}, onCancel = {})
            panel.bind(VoiceReview("松煙", emptyList()), KeyboardPalette.resolve(large, dark = true))
            val actions =
                listOf(
                    R.string.ime_tool_panel_cancel,
                    R.string.ime_voice_review_insert,
                )
            for (width in listOf(282, 224, 360)) {
                panel.fit(width)
                for (label in actions) {
                    val button = panel.button(large.getString(label))
                    val room = button.width - button.totalPaddingLeft - button.totalPaddingRight
                    assertTrue("${button.text} at $width dp", button.paint.measureText(button.text.toString()) <= room)
                    assertEquals(1, button.lineCount)
                    val shown = button.layout.getLineLeft(0)
                    assertTrue("${button.text} starts at $shown", shown >= 0 && shown < button.width)
                    val edge = Rect(0, 0, button.width, button.height)
                    panel.offsetDescendantRectToMyCoords(button, edge)
                    assertTrue("${button.text} ends at ${edge.right} of ${panel.width}", edge.right <= panel.width)
                }
            }
        }
    }

    @Test
    fun theActionsAndTheChoicesStayAboveTheWordsOnAShortKeyboard() {
        instrumentation.runOnMainSync {
            val config = Configuration(context.resources.configuration).apply { fontScale = 2f }
            val large = context.createConfigurationContext(config)
            val panel = VoiceReviewPanel(large, onInsert = {}, onCancel = {})
            val draft = VoiceReview("查 李 明。", listOf(VoiceReview.Choice(4, 5, "茗")))
            panel.bind(draft, KeyboardPalette.resolve(large, dark = false))

            fun bounds(label: String): Rect {
                val button = panel.button(label)
                return Rect(0, 0, button.width, button.height).also { panel.offsetDescendantRectToMyCoords(button, it) }
            }

            panel.fit(720, 177)
            val before = bounds("明")
            panel.button("明").performClick()
            panel.fit(720, 177)
            assertEquals("choosing a word must not move it", before, bounds("明"))
            for ((width, height) in listOf(720 to 177, 216 to 177, 360 to 188, 360 to 284, 720 to 177)) {
                panel.fit(width, height)
                val word = bounds("明")
                val option = bounds("茗")
                val insert = bounds(large.getString(R.string.ime_voice_review_insert))
                assertTrue("insert=$insert choice=$option", insert.top >= 0 && insert.bottom <= option.top)
                assertTrue("word=$word choice=$option", option.bottom <= word.top && word.bottom <= panel.height)
            }
            panel.button("茗").performClick()
            assertEquals("查 李 茗。", draft.text)
            panel.icon(R.string.ime_tool_panel_undo).performClick()
            assertEquals("查 李 明。", draft.text)
        }
    }

    @Test
    fun aMissingWordIsOfferedOnlyOnTapAndCanBeUndone() {
        instrumentation.runOnMainSync {
            val panel = VoiceReviewPanel(context, onInsert = {}, onCancel = {})
            val palette = KeyboardPalette.resolve(context, dark = false)

            fun checkChoice(
                text: String,
                choice: VoiceReview.Choice,
                expected: String,
            ) {
                val draft = VoiceReview(text, listOf(choice))
                panel.bind(draft, palette)
                panel.fit(280)
                val part = text.substring(choice.start, choice.end)
                // Different system dictionaries may keep the following syllable in the same chip.
                val chip = draft.words.single { part in it.text }.text
                val suggestion = chip.replace(part, choice.replacement)
                assertTrue(draft.words.none { it.highlighted })
                assertTrue(panel.descendants.filterIsInstance<Button>().none { it.text == suggestion })
                panel.button(chip).performClick()
                assertEquals(text, draft.text)
                panel.button(suggestion).performClick()
                assertEquals(expected, draft.text)
                panel.icon(R.string.ime_tool_panel_undo).performClick()
                assertEquals(text, draft.text)
                assertTrue(panel.button(chip).isSelected)
            }

            checkChoice("我同意", VoiceReview.Choice(1, 2, "不同", secondary = true), "我不同意")
            checkChoice(
                "We use GitHub now.",
                VoiceReview.Choice(7, 13, "private GitHub", secondary = true),
                "We use private GitHub now.",
            )
        }
    }

    @Test
    fun aWholeWordLabelReplacesOnlyTheSelectedCharacter() {
        instrumentation.runOnMainSync {
            // Re-recording a chip keeps the original split regardless of the system word dictionary.
            val draft = VoiceReview("🙂深。", emptyList())
            draft.select(draft.words.lastIndex)
            draft.replaceSelected("真")
            draft.select(null)
            val palette = KeyboardPalette.resolve(context, dark = false)
            lateinit var query: VoiceReviewWindow
            val panel =
                VoiceReviewPanel(
                    context,
                    onInsert = {},
                    onCancel = {},
                    onWordTapped = { query = requireNotNull(draft.beginLookup()) },
                )
            panel.bind(draft, palette)
            panel.fit(280)
            panel.button("真").performClick()
            val choices = query.choices(listOf(VoiceReplacement(3, 4, "圳", "深圳")))
            assertTrue(draft.finishLookup(query, choices))
            panel.bind(draft, palette)
            panel.button("深圳").performClick()
            assertEquals("🙂深圳", draft.text)
            assertTrue(panel.button("圳").isSelected)
            panel.icon(R.string.ime_tool_panel_undo).performClick()
            assertEquals("🙂深真", draft.text)
            assertTrue(panel.button("真").isSelected)
        }
    }

    @Test
    fun aLateKeyboardChoiceIsTappableAfterTheModelChoicesAndCanBeUndone() {
        instrumentation.runOnMainSync {
            val draft = VoiceReview("查 李明。", listOf(VoiceReview.Choice(2, 4, "黎明")))
            val palette = KeyboardPalette.resolve(context, dark = false)
            var query: VoiceReviewWindow? = null
            val panel =
                VoiceReviewPanel(
                    context,
                    onInsert = {},
                    onCancel = {},
                    onWordTapped = { query = draft.beginLookup() },
                )
            panel.bind(draft, palette)
            panel.fit(280)
            assertEquals(null, query)
            panel.button("李明").performClick()
            val pending = requireNotNull(query)
            assertTrue(panel.button("黎明").isEnabled)
            val choices = pending.choices(listOf(VoiceReplacement(2, 4, "李铭")))
            draft.finishLookup(pending, choices)
            panel.bind(draft, palette)
            val labels =
                panel.descendants
                    .filterIsInstance<Button>()
                    .map { it.text.toString() }
                    .toList()
            assertTrue(labels.indexOf("黎明") < labels.indexOf("李铭"))
            panel.button("李铭").performClick()
            assertEquals("查 李铭。", draft.text)
            panel.icon(R.string.ime_tool_panel_undo).performClick()
            assertEquals("查 李明。", draft.text)
            assertTrue(panel.button("黎明").isEnabled)
            assertTrue(panel.descendants.filterIsInstance<Button>().none { it.text == "李铭" })
            panel.button("李明").performClick()
            panel.button("李明").performClick()
            val retake = requireNotNull(query)
            panel.bind(draft, palette, recording = true)
            panel.bind(draft, palette)
            assertFalse(draft.finishLookup(retake, choices))
        }
    }

    @Test
    fun aCrossWordChoiceIsUndoableAndCannotOverwriteAnEditedNeighbour() {
        instrumentation.runOnMainSync {
            val draft = VoiceReview("查 李 明。", listOf(VoiceReview.Choice(4, 5, "茗")))
            val palette = KeyboardPalette.resolve(context, dark = false)
            lateinit var query: VoiceReviewWindow
            val panel =
                VoiceReviewPanel(
                    context,
                    onInsert = {},
                    onCancel = {},
                    onWordTapped = { query = requireNotNull(draft.beginLookup()) },
                )
            panel.bind(draft, palette)
            panel.fit(280)

            fun lookup() {
                panel.button("李").performClick()
                val reply = query.choices(listOf(VoiceReplacement(2, 5, "里 鸣")))
                draft.finishLookup(query, reply)
                panel.bind(draft, palette)
            }
            lookup()
            val phrase = context.getString(R.string.ime_voice_review_phrase, "李 明", "里 鸣")
            val originalButton = panel.button(phrase)
            originalButton.performClick()
            assertEquals("查 里 鸣。", draft.text)
            panel.icon(R.string.ime_tool_panel_undo).performClick()
            assertEquals("查 李 明。", draft.text)
            panel.button("明").performClick()
            panel.button("茗").performClick()
            lookup()
            assertTrue(panel.descendants.filterIsInstance<Button>().none { it.text.contains("里 鸣") })
            originalButton.performClick()
            assertEquals("查 李 茗。", draft.text)
        }
    }

    @Test
    fun aLateSpellingCannotEditTheNextWord() {
        instrumentation.runOnMainSync {
            val text = "GPU 23 👩‍💻 DJI"
            val draft = VoiceReview(text, listOf(VoiceReview.Choice(0, 3, "CPU")))
            val panel = VoiceReviewPanel(context, onInsert = {}, onCancel = {})
            panel.bind(draft, KeyboardPalette.resolve(context, dark = false))
            panel.fit(280)
            panel.button("GPU").performClick()
            val spelling = panel.button("CPU")
            panel.button("DJI").performClick()
            spelling.performClick()
            assertEquals(text, draft.text)
            assertFalse(draft.canUndo)
            panel.icon(R.string.ime_delete).performClick()
            assertEquals("GPU 23 👩‍💻", draft.text)
        }
    }

    @Test
    fun aSecondarySpellingIsAvailableOnlyWhenTheWordIsSelected() {
        instrumentation.runOnMainSync {
            val draft = VoiceReview("用 GitHub。", listOf(VoiceReview.Choice(2, 8, "GitLab", secondary = true)))
            val panel = VoiceReviewPanel(context, onInsert = {}, onCancel = {})
            panel.bind(draft, KeyboardPalette.resolve(context, dark = false))
            panel.fit(280)
            val word = panel.button("GitHub")
            assertEquals(null, word.stateDescription)
            word.performClick()
            assertEquals(context.getString(R.string.ime_voice_review_has_choices), word.stateDescription)
            panel.button("GitLab").performClick()
            assertEquals("用 GitLab。", draft.text)
            panel.icon(R.string.ime_tool_panel_undo).performClick()
            assertEquals("用 GitHub。", draft.text)
        }
    }

    @Test
    fun aWordOffersModelChoicesAndCanBeDeletedRestoredOrReplacedBeforeInsert() {
        instrumentation.runOnMainSync {
            val draft = VoiceReview("换 GPU。", listOf(VoiceReview.Choice(2, 5, "CPU")))
            val palette = KeyboardPalette.resolve(context, dark = false)
            var inserted: String? = null
            var selection: Int? = null
            val panel =
                VoiceReviewPanel(
                    context,
                    onInsert = { inserted = draft.text },
                    onCancel = {},
                    onSelectionChanged = { selection = draft.selectedIndex },
                )
            panel.bind(draft, palette)
            panel.fit(280)
            val word = panel.button("GPU")
            assertEquals(context.getString(R.string.ime_voice_review_has_choices), word.stateDescription)
            word.performClick()
            assertTrue(word.isSelected)
            assertEquals(draft.words.indexOfFirst { it.original == "GPU" }, selection)
            panel.button("CPU").performClick()
            assertEquals("换 CPU。", draft.text)
            panel.icon(R.string.ime_delete).performClick()
            assertEquals("换。", draft.text)
            assertEquals(context.getString(R.string.ime_voice_review_deleted), panel.button("GPU").stateDescription)
            panel.button(context.getString(R.string.ime_voice_review_restore, "GPU")).performClick()
            assertEquals("换 GPU。", draft.text)
            panel.button("GPU").performClick()
            assertEquals(null, selection)
            panel.icon(R.string.ime_tool_panel_undo).performClick()
            assertTrue(panel.button("GPU").isSelected)
            assertEquals(draft.selectedIndex, selection)
            draft.replaceSelected("RTX 4080")
            panel.bind(draft, palette)
            assertTrue(panel.button("RTX 4080").isSelected)
            assertEquals(null, inserted)
            panel.button(context.getString(R.string.ime_voice_review_insert)).performClick()
            assertEquals("换 RTX 4080。", inserted)
        }
    }

    @Test
    fun aNarrowKeyboardWrapsLongWordsAndKeepsTheReplacementTargetWhileRecording() {
        instrumentation.runOnMainSync {
            val long = "supercalifragilisticexpialidocious"
            val draft = VoiceReview("去上海，$long", emptyList())
            val palette = KeyboardPalette.resolve(context, dark = true)
            var cancelled = false
            val panel = VoiceReviewPanel(context, onInsert = {}, onCancel = { cancelled = true })
            panel.bind(draft, palette)
            panel.fit(188)
            val token = panel.button(long)
            assertTrue(token.width in 1..panel.width)
            assertTrue(token.lineCount > 1)
            panel.button("上海").performClick()
            panel.bind(draft, palette, recording = true)
            panel.fit(188)
            assertFalse(token.isEnabled)
            assertTrue(panel.button("上海").isSelected)
            assertFalse(panel.button(context.getString(R.string.ime_voice_review_insert)).isEnabled)
            panel.button(context.getString(R.string.ime_tool_panel_cancel)).performClick()
            assertTrue(cancelled)
        }
    }

    @Test
    fun deletingTheWholeDraftDisablesInsertionUntilUndo() {
        instrumentation.runOnMainSync {
            val draft = VoiceReview("hello", emptyList())
            val panel = VoiceReviewPanel(context, onInsert = {}, onCancel = {})
            panel.bind(draft, KeyboardPalette.resolve(context, dark = false))
            panel.fit(240)
            panel.button("hello").performClick()
            panel.icon(R.string.ime_delete).performClick()
            assertFalse(panel.button(context.getString(R.string.ime_voice_review_insert)).isEnabled)
            panel.icon(R.string.ime_tool_panel_undo).performClick()
            assertTrue(panel.button(context.getString(R.string.ime_voice_review_insert)).isEnabled)
        }
    }
}
