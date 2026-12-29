package app.songyan.ime.ime.panels

import app.songyan.ime.content.SymbolCategory
import org.junit.Assert.assertEquals
import org.junit.Test

class SymbolRailSelectionTest {
    private val math = SymbolCategory(id = "math", name = "数学", order = 1)
    private val arrows = SymbolCategory(id = "arrow", name = "箭头", order = 2)

    @Test
    fun theOpenCategoryIsFoundByIdWhenTheRecentSlotAppears() {
        // Before the first insert the rail starts with the categories themselves.
        assertEquals(0, SymbolRailSelection.reopenIndex(listOf(math, arrows), false, "math"))
        // After an insert the recent slot takes index 0, so the same category moved to 1.
        assertEquals(1, SymbolRailSelection.reopenIndex(listOf(null, math, arrows), false, "math"))
        assertEquals(2, SymbolRailSelection.reopenIndex(listOf(null, math, arrows), false, "arrow"))
    }

    @Test
    fun theRecentSlotIsAlwaysPositional() {
        assertEquals(0, SymbolRailSelection.reopenIndex(listOf(null, math, arrows), true, "arrows"))
        // An empty recent list has no slot; the first category is the honest fallback.
        assertEquals(0, SymbolRailSelection.reopenIndex(listOf(math, arrows), true, null))
    }

    @Test
    fun aRemovedCategoryFallsBackToTheFirstSlot() {
        assertEquals(0, SymbolRailSelection.reopenIndex(listOf(null, arrows), false, "math"))
        assertEquals(0, SymbolRailSelection.reopenIndex(emptyList(), false, "math"))
        assertEquals(0, SymbolRailSelection.reopenIndex(emptyList(), true, null))
    }

    @Test
    fun firstOpenWithEmptyRecentsSkipsToFirstPopulatedCategory() {
        assertEquals(
            1,
            SymbolRailSelection.reopenIndex(
                categories = listOf(null, math, arrows),
                recentsSelected = true,
                selectedCategoryId = null,
                opening = true,
                hasRecents = false,
            ),
        )
        // With an empty catalog (only the Recent slot), index 0 is the only slot.
        assertEquals(
            0,
            SymbolRailSelection.reopenIndex(
                categories = listOf(null),
                recentsSelected = true,
                selectedCategoryId = null,
                opening = true,
                hasRecents = false,
            ),
        )
    }

    @Test
    fun chosenCategorySurvivesReopenEvenWhenRecentsExist() {
        assertEquals(
            2,
            SymbolRailSelection.reopenIndex(
                categories = listOf(null, math, arrows),
                recentsSelected = false,
                selectedCategoryId = "arrow",
                opening = true,
                hasRecents = true,
            ),
        )
        assertEquals(
            2,
            SymbolRailSelection.reopenIndex(
                categories = listOf(null, math, arrows),
                recentsSelected = false,
                selectedCategoryId = "arrow",
                opening = true,
                hasRecents = false,
            ),
        )
        // Only a remembered Recent tab with items lands on Recent.
        assertEquals(
            0,
            SymbolRailSelection.reopenIndex(
                categories = listOf(null, math, arrows),
                recentsSelected = true,
                selectedCategoryId = null,
                opening = true,
                hasRecents = true,
            ),
        )
    }

    @Test
    fun liveRefreshPreservesExplicitlySelectedEmptyRecentTab() {
        assertEquals(
            0,
            SymbolRailSelection.reopenIndex(
                categories = listOf(null, math, arrows),
                recentsSelected = true,
                selectedCategoryId = null,
                opening = false,
                hasRecents = false,
            ),
        )
    }
}
