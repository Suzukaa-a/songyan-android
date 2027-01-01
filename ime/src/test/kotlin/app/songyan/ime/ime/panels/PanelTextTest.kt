package app.songyan.ime.ime.panels

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelTextTest {
    /** One fixed-width glyph per character, so the arithmetic is easy to assert. */
    private fun measure(
        text: String,
        sizePx: Float,
    ): Float = text.length * sizePx

    @Test
    fun aLabelThatAlreadyFitsKeepsItsNaturalSize() {
        val size = PanelText.fitSize(13f, 10f, 200f) { measure("数学", it) }
        assertEquals(13f, size, 0.001f)
    }

    @Test
    fun aLongLabelShrinksUntilItFits() {
        // Four characters at 13 px need 52 px; the rail offers 42 px, so 10.5 px still fits.
        val size = PanelText.fitSize(13f, 10f, 42f) { measure("图形符号", it) }
        assertEquals(10.5f, size, 0.001f)
    }

    @Test
    fun aLabelThatCannotShrinkEnoughStopsAtTheMinimum() {
        val size = PanelText.fitSize(13f, 10f, 1f) { measure("最近", it) }
        assertEquals(10f, size, 0.001f)
    }

    @Test
    fun zeroRoomFallsBackToTheMinimumSize() {
        assertEquals(10f, PanelText.fitSize(13f, 10f, 0f) { 999f }, 0.001f)
    }

    @Test
    fun shortTextIsNeverEllipsized() {
        assertEquals("符号", PanelText.ellipsize("符号", 100f) { measure(it, 13f) })
    }

    @Test
    fun longTextIsCutAtAnEllipsis() {
        val shown = PanelText.ellipsize("图形与标志", 52f) { measure(it, 13f) }
        assertTrue(shown.endsWith("\u2026"))
        assertTrue("kept text must fit", measure(shown, 13f) <= 52f)
        assertTrue("keeps some of the label", shown.length > 1)
    }

    @Test
    fun aVeryNarrowSlotKeepsOneCharacterPlusTheEllipsis() {
        val shown = PanelText.ellipsize("图形与标志", 20f) { measure(it, 13f) }
        assertEquals("图…", shown)
    }

    @Test
    fun aLongClipIsCutWithoutMeasuringAllOfIt() {
        var measuredChars = 0
        val shown =
            PanelText.ellipsize("字".repeat(4096), 260f) {
                measuredChars += it.length
                measure(it, 13f)
            }
        assertEquals("字".repeat(19) + "…", shown)
        assertTrue("measured $measuredChars characters", measuredChars < 300)
    }

    @Test
    fun theCutNeverSplitsAnEmoji() {
        assertEquals("字😀…", PanelText.ellipsize("字😀😀😀", 65f) { measure(it, 13f) })
        assertEquals("😀…", PanelText.ellipsize("😀😀😀", 20f) { measure(it, 13f) })
    }

    @Test
    fun emptyTextStaysEmpty() {
        assertEquals("", PanelText.ellipsize("", 20f) { measure(it, 13f) })
    }

    @Test
    fun aLabelThatFitsStaysOnOneLine() {
        assertEquals(listOf("Layout"), PanelText.twoLines("Layout", 100f) { measure(it, 10f) })
    }

    @Test
    fun wordsBreakWhereTheTwoLinesComeOutMostEven() {
        // "Emoji" | "candidates" is 50 | 100 px; no other break exists, and both fit 110 px.
        assertEquals(
            listOf("Emoji", "candidates"),
            PanelText.twoLines("Emoji candidates", 110f) { measure(it, 10f) },
        )
        // Of "Key" | "vibration test" and "Key vibration" | "test", the second is the more even.
        assertEquals(
            listOf("Key vibration", "test"),
            PanelText.twoLines("Key vibration test", 140f) { measure(it, 10f) },
        )
    }

    @Test
    fun cjkBreaksInTheMiddleButNeverBeforeALongVowelMark() {
        assertEquals(listOf("キーの", "プレビュー"), PanelText.twoLines("キーのプレビュー", 60f) { measure(it, 10f) })
        // An even split of 片手モード would put ー first on the second line.
        assertEquals(listOf("片手", "モード"), PanelText.twoLines("片手モード", 40f) { measure(it, 10f) })
    }

    @Test
    fun aLabelTooLongForTwoLinesEllipsizesTheSecond() {
        val lines = PanelText.twoLines("abcdefghij", 40f) { measure(it, 10f) }
        assertEquals("abcd", lines[0])
        assertTrue(lines[1].endsWith("\u2026"))
    }

    @Test
    fun wrapLinesKeepsEnglishWordsIntactAcrossMultipleLines() {
        val text = "The symbol library is empty."
        val lines = PanelText.wrapLines(text, 120f) { measure(it, 10f) }
        assertEquals(listOf("The symbol", "library is", "empty."), lines)
        for (line in lines) {
            assertTrue("line fits: $line", measure(line, 10f) <= 120f)
        }
    }

    @Test
    fun wrapLinesWrapsRealEnglishEmptyCopyWithoutMidWordBreaks() {
        val messages =
            listOf(
                "No phrases yet.",
                "Clipboard history is off.",
                "Nothing recorded yet.",
                "No recent symbols yet.",
                "The symbol library is empty.",
            )
        for (message in messages) {
            val words = message.split(' ')
            val lines = PanelText.wrapLines(message, 140f) { measure(it, 10f) }
            assertEquals("no words split or lost in '$message'", words, lines.flatMap { it.split(' ') })
            for (line in lines) {
                assertTrue("line '$line' fits", measure(line, 10f) <= 140f)
            }
        }
    }

    @Test
    fun wrapLinesWrapsCjkCleanlyWithinWidth() {
        val text = "剪贴板历史已关闭，请在设置中开启。"
        val lines = PanelText.wrapLines(text, 80f) { measure(it, 10f) }
        assertTrue("wraps into multiple lines: $lines", lines.size >= 2)
        assertEquals(text, lines.joinToString(""))
        for (line in lines) {
            assertTrue("line '$line' fits", measure(line, 10f) <= 80f)
            assertTrue("no leading kinsoku punctuation in '$line'", line.first() !in "，。")
        }
    }

    @Test
    fun wrapLinesBreaksAnOverlongSingleWordOnlyWhenItCannotFitAlone() {
        val lines = PanelText.wrapLines("supercalifragilistic", 60f) { measure(it, 10f) }
        assertEquals(listOf("superc", "alifra", "gilist", "ic"), lines)
    }

    @Test
    fun wrapLinesHandlesBlankAndZeroWidth() {
        assertEquals(emptyList<String>(), PanelText.wrapLines("   ", 100f) { measure(it, 10f) })
        assertEquals(listOf("No phrases yet."), PanelText.wrapLines("No phrases yet.", 0f) { measure(it, 10f) })
    }
}
