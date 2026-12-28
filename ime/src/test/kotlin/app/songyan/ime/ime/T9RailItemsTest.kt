package app.songyan.ime.ime

import app.songyan.ime.keyboard.engine.EngineSnapshot
import app.songyan.ime.keyboard.engine.SpellingRailChoices
import app.songyan.ime.keyboard.layout.CompactFold
import app.songyan.ime.keyboard.layout.KeyboardLayoutKind
import app.songyan.ime.layout.LayoutAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class T9RailItemsTest {
    private fun composing(raw: String) =
        EngineSnapshot(rawInput = raw, preedit = raw, preeditCaretByte = raw.length, isComposing = true)

    @Test
    fun microsoftIngCompletesTheInitialOnEachCompactBoard() {
        val starts =
            mapOf(
                KeyboardLayoutKind.MERGED14 to "t",
                KeyboardLayoutKind.MERGED18 to "r",
                KeyboardLayoutKind.PHONE9 to "8",
            )
        for ((layout, raw) in starts) {
            val ing = requireNotNull(MicrosoftIng.forLayout("songyan_mspy", "abcdefghijklmnopqrstuvwxyz;", layout))
            val board = layout.wire
            assertTrue(board, ing.canAppend(composing(raw), board))
            assertTrue(board, ing.canAppend(composing("$raw;$raw"), board))
            assertFalse(board, ing.canAppend(composing("$raw;"), board))
            assertFalse(board, ing.canAppend(composing(raw), "custom"))
            assertFalse(board, ing.canAppend(composing(raw).copy(isAsciiMode = true), board))
            assertFalse(board, ing.canAppend(composing(raw).copy(preeditCaretByte = 0), board))
            assertEquals(null, MicrosoftIng.forLayout("songyan_flypy", "t;", layout))
            assertEquals(null, MicrosoftIng.forLayout("songyan_mspy", "t", layout))
        }
        assertEquals(null, MicrosoftIng.forLayout("songyan_mspy", "t;", KeyboardLayoutKind.QWERTY26))
    }

    @Test
    fun exactLettersAndLockedReadingsKeepTheirOwnMeaning() {
        val layout = KeyboardLayoutKind.MERGED18
        val ing = requireNotNull(MicrosoftIng.forLayout("songyan_mspy", "rt;", layout))
        val exactR =
            CompactFold.MERGED18.exactTokens
                .getValue('r')
                .toString()
        assertFalse(ing.canAppend(composing(exactR), layout.wire))
        assertTrue(ing.canAppend(composing("t"), layout.wire))
        val phone = KeyboardLayoutKind.PHONE9
        val numeric = requireNotNull(MicrosoftIng.forLayout("songyan_mspy", "23456789;", phone))
        assertFalse(numeric.canAppend(composing("4"), phone.wire))
        assertFalse(numeric.canAppend(composing("90008"), phone.wire))
        assertTrue(numeric.canAppend(composing("90008'8"), phone.wire))
    }

    @Test
    fun microsoftIngAddsACodeWithoutDisplacingTheFirstReading() {
        assertEquals(LayoutAction.code(";"), MicrosoftIng.code)
        val choices = SpellingRailChoices(lockOptions = listOf("t", "y"), readings = listOf("ta"))
        val items = T9RailPolicy.items(choices, "ing")
        assertEquals(listOf("t", "ing", "y", "ta"), items.map { it.label })
        assertFalse(items[1].selected)
        assertEquals(listOf("ing"), T9RailPolicy.items(SpellingRailChoices(), "ing").map { it.label })
    }

    @Test
    fun anEmptyChoiceSetHasNoItems() {
        assertTrue(T9RailPolicy.items(SpellingRailChoices()).isEmpty())
    }

    @Test
    fun locksComeBeforeReadingsAndAreTappable() {
        val items = T9RailPolicy.items(SpellingRailChoices(lockOptions = listOf("mi", "ni"), readings = listOf("ni2")))
        assertEquals(
            listOf("mi" to RailKind.LOCK, "ni" to RailKind.LOCK, "ni2" to RailKind.READING),
            items.map {
                it.label to
                    it.kind
            },
        )
        assertTrue(items.none { it.selected })
    }

    @Test
    fun anAppliedLockHidesTheOptionsAndShowsItselfFirst() {
        val items =
            T9RailPolicy.items(
                SpellingRailChoices(
                    canUndoLock = true,
                    lockedOption = "ni",
                    lockOptions = listOf("mi", "ni"),
                    readings = listOf("hao"),
                ),
            )
        assertEquals(listOf(RailKind.LOCKED, RailKind.READING), items.map { it.kind })
        val again =
            T9RailPolicy.items(
                SpellingRailChoices(canUndoLock = true, lockedOption = "xi", readings = listOf("xi")),
            )
        assertEquals(listOf(RailKind.LOCKED), again.map { it.kind })
        assertTrue(items[0].selected)
        assertFalse(items[1].selected)
    }

    @Test
    fun theChosenReadingsShowAsOneSelectedItem() {
        val items =
            T9RailPolicy.items(
                SpellingRailChoices(isFiltering = true, readingPrefix = listOf("ni", "hao"), readings = listOf("ma")),
            )
        assertEquals(listOf("ni hao" to RailKind.PREFIX, "ma" to RailKind.READING), items.map { it.label to it.kind })
    }

    @Test
    fun theColumnScrollsThroughEveryReadingByPixel() {
        // A 400 px column shows four 100 px readings of six.
        assertEquals(100f, RailColumn.pitch(400f))
        assertEquals(200f, RailColumn.maxOffset(6, 400f))
        assertEquals(0f, RailColumn.maxOffset(3, 400f))
        // Unscrolled, a touch reads the reading under it; scrolled 150 px, the list moved by 1.5 readings.
        assertEquals(0, RailColumn.itemAt(1050f, 0f, 6, 1000f, 400f))
        assertEquals(3, RailColumn.itemAt(1350f, 0f, 6, 1000f, 400f))
        assertEquals(1, RailColumn.itemAt(1000f, 150f, 6, 1000f, 400f))
        assertEquals(3, RailColumn.itemAt(1220f, 150f, 6, 1000f, 400f))
        // Below the last reading is nothing.
        assertEquals(-1, RailColumn.itemAt(1350f, 0f, 2, 1000f, 400f))
        // A slot is named after the reading at its centre.
        assertEquals(listOf(2, 3, 4, 5), (0..3).map { RailColumn.itemAtSlot(it, 200f, 6, 400f) })
        assertEquals(listOf(1, 2, 3, 4), (0..3).map { RailColumn.itemAtSlot(it, 120f, 6, 400f) })
    }
}
