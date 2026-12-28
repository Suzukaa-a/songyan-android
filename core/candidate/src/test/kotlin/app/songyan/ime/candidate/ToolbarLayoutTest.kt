package app.songyan.ime.candidate

import org.junit.Test

/** The idle toolbar's stored choice and the width it has to fit. */
class ToolbarLayoutTest {
    private fun order(layout: ToolbarLayout) = layout.entries.map { it.item }

    @Test
    fun theDefaultIsTodaysOrder() {
        // Holding 中/英 opens the keyboard menu, so its button starts off but keeps its place.
        assertEquals(
            listOf(
                ToolbarItem.VOICE_INPUT,
                ToolbarItem.CLIPBOARD,
                ToolbarItem.EMOJI,
                ToolbarItem.EDIT,
                ToolbarItem.ONE_HAND,
                ToolbarItem.SETTINGS,
            ),
            ToolbarLayout.DEFAULT.shown,
        )
        assertEquals(ToolbarItem.INPUT_METHODS, ToolbarLayout.DEFAULT.entries[2].item)
        assertTrue(ToolbarLayout.DEFAULT.isDefault)
    }

    @Test
    fun olderLayoutsKeepTheirOrderAfterTheMicrophoneAndHideItWhenVoiceIsOff() {
        val old = ToolbarLayout.parse("edit,-input_methods,emoji,clipboard,-one_hand,-settings")
        val choice = listOf(ToolbarItem.EDIT, ToolbarItem.EMOJI, ToolbarItem.CLIPBOARD)
        assertEquals(choice, old.shownFor(voiceInputEnabled = false))
        assertEquals(listOf(ToolbarItem.VOICE_INPUT) + choice, old.shownFor(voiceInputEnabled = true))
        val moved = old.moveLater(ToolbarItem.VOICE_INPUT)
        assertEquals(choice, moved.shownFor(voiceInputEnabled = false))
        assertEquals(ToolbarItem.VOICE_INPUT, ToolbarLayout.parse(moved.toWire()).shownFor(true)[1])
        val hidden = moved.withShown(ToolbarItem.VOICE_INPUT, false)
        assertEquals(choice, ToolbarLayout.parse(hidden.toWire()).shownFor(true))
    }

    @Test
    fun nothingStoredAndDamagedValuesGiveTheDefault() {
        assertEquals(ToolbarLayout.DEFAULT, ToolbarLayout.parse(null))
        assertEquals(ToolbarLayout.DEFAULT, ToolbarLayout.parse(""))
        assertEquals(ToolbarLayout.DEFAULT, ToolbarLayout.parse("   "))
        assertEquals(ToolbarLayout.DEFAULT, ToolbarLayout.parse("nonsense,,-also"))
    }

    @Test
    fun aChoiceSurvivesTheWireForm() {
        val chosen =
            ToolbarLayout.DEFAULT
                .withShown(ToolbarItem.EMOJI, false)
                .moveEarlier(ToolbarItem.SETTINGS)
                .moveLater(ToolbarItem.CLIPBOARD)
        assertEquals(chosen, ToolbarLayout.parse(chosen.toWire()))
        assertEquals(false, ToolbarLayout.parse(chosen.toWire()).shown.contains(ToolbarItem.EMOJI))
    }

    @Test
    fun everythingTurnedOffStaysOffAndIsNotTheDefault() {
        val none = ToolbarItem.entries.fold(ToolbarLayout.DEFAULT) { layout, item -> layout.withShown(item, false) }
        assertEquals(emptyList<ToolbarItem>(), none.shown)
        assertEquals(none, ToolbarLayout.parse(none.toWire()))
        assertFalse(none.isDefault)
    }

    @Test
    fun unknownRepeatedAndMissingNamesAreRepaired() {
        val parsed = ToolbarLayout.parse("settings,bogus,-edit,settings,clipboard")
        assertEquals(ToolbarItem.entries.size, parsed.entries.size)
        assertEquals(
            listOf(ToolbarItem.SETTINGS, ToolbarItem.EDIT, ToolbarItem.CLIPBOARD),
            order(parsed).drop(1).take(3),
        )
        assertFalse(ToolbarItem.EDIT in parsed.shown)
        // Items the value never mentioned come back on, so an old value cannot hide a new button.
        assertTrue(ToolbarItem.ONE_HAND in parsed.shown)
    }

    @Test
    fun aStoredToolsEntryFromAnEarlierBuildIsDropped() {
        val parsed = ToolbarLayout.parse("edit,tools,-tools,emoji")
        assertEquals(ToolbarItem.entries.size, parsed.entries.size)
        assertEquals(listOf(ToolbarItem.EDIT, ToolbarItem.EMOJI), order(parsed).drop(1).take(2))
    }

    @Test
    fun movingStopsAtTheEnds() {
        val first = ToolbarLayout.DEFAULT
        assertFalse(first.canMoveEarlier(ToolbarItem.VOICE_INPUT))
        assertEquals(first, first.moveEarlier(ToolbarItem.VOICE_INPUT))
        assertFalse(first.canMoveLater(ToolbarItem.SETTINGS))
        assertEquals(first, first.moveLater(ToolbarItem.SETTINGS))
        assertEquals(ToolbarItem.CLIPBOARD, first.moveEarlier(ToolbarItem.CLIPBOARD).entries[0].item)
    }

    @Test
    fun theLimitIsTheNumberOfMinimumSlotsLessTheHideButton() {
        assertEquals(7, ToolbarCapacity.limit(360f))
        assertEquals(8, ToolbarCapacity.limit(411f))
        assertEquals(5, ToolbarCapacity.limit(300f))
        assertEquals(17, ToolbarCapacity.limit(800f))
        assertEquals(0, ToolbarCapacity.limit(20f))
        assertEquals(0, ToolbarCapacity.limit(0f))
    }

    private val icon = ToolbarCapacity.Slot(ToolbarCapacity.MIN_ICON_SLOT_DP, droppable = true)
    private val fixed = ToolbarCapacity.Slot(ToolbarCapacity.MIN_ICON_SLOT_DP, droppable = false)

    @Test
    fun overflowIsDroppedFromTheEndAndFixedEntriesStay() {
        // Room for four slots: three chosen entries and the fixed hide button.
        val slots = listOf(icon, icon, icon, icon, icon, fixed)
        val keep = ToolbarCapacity.keep(4 * ToolbarCapacity.MIN_ICON_SLOT_DP, slots)
        assertEquals(listOf(true, true, true, false, false, true), keep)
    }

    @Test
    fun aPinnedToolCountsTheRoomItNeeds() {
        val tool = ToolbarCapacity.Slot(80f, droppable = true)
        // 44 + 80 + 44 + 44 = 212 does not fit 180: the last chosen entry goes, the tool stays.
        assertEquals(
            listOf(true, true, false, true),
            ToolbarCapacity.keep(180f, listOf(icon, tool, icon, fixed)),
        )
        // At 100 the later entries go first, then the tool.
        assertEquals(
            listOf(true, false, false, true),
            ToolbarCapacity.keep(100f, listOf(icon, tool, icon, fixed)),
        )
    }

    @Test
    fun anUnknownWidthDropsNothing() {
        assertEquals(listOf(true, true), ToolbarCapacity.keep(0f, listOf(icon, icon)))
    }
}
