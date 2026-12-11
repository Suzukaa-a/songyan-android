package app.songyan.ime.ime

import app.songyan.ime.keyboard.engine.SpellingRailChoices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class T9RailItemsTest {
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
