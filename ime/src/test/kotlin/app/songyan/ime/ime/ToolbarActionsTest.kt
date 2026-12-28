package app.songyan.ime.ime

import app.songyan.ime.candidate.ToolbarItem
import app.songyan.ime.candidate.ToolbarLayout
import org.junit.Assert.assertEquals
import org.junit.Test
import app.songyan.ime.ime.ToolbarView.Action as a

class ToolbarActionsTest {
    private fun assemble(
        layout: ToolbarLayout = ToolbarLayout.DEFAULT,
        hidden: Boolean = false,
        switcher: Boolean = false,
        oneHand: Boolean = true,
    ) = ToolbarActions.assemble(layout, hidden, switcher, oneHand)

    @Test
    fun theDefaultIsTodaysToolbar() {
        assertEquals(
            listOf(a.CLIPBOARD, a.EMOJI, a.EDIT, a.ONE_HAND, a.SETTINGS, a.HIDE),
            assemble(),
        )
        assertEquals(ToolbarView.DEFAULT_ACTIONS, assemble())
    }

    @Test
    fun theUsersOrderIsRespectedAndHideIsAlwaysLast() {
        val layout =
            ToolbarLayout.DEFAULT
                .withShown(ToolbarItem.INPUT_METHODS, true)
                .withShown(ToolbarItem.CLIPBOARD, false)
                .moveEarlier(ToolbarItem.SETTINGS)
        assertEquals(
            listOf(a.INPUT_METHODS, a.EMOJI, a.EDIT, a.SETTINGS, a.ONE_HAND, a.HIDE),
            assemble(layout),
        )
        assertEquals(listOf(a.HIDE), assemble(layout.copy(entries = layout.entries.map { it.copy(shown = false) })))
    }

    @Test
    fun unavailableItemsAreLeftOutAndNeverForced() {
        assertEquals(
            listOf(a.CLIPBOARD, a.EMOJI, a.EDIT, a.SETTINGS, a.HIDE),
            assemble(oneHand = false),
        )
    }

    @Test
    fun theSystemSwitcherSitsBeforeHide() {
        val shown = assemble(ToolbarLayout.DEFAULT.withShown(ToolbarItem.EMOJI, false), switcher = true)
        assertEquals(listOf(a.SWITCH_INPUT_METHOD, a.HIDE), shown.takeLast(2))
        assertEquals(false, a.EMOJI in shown)
    }

    @Test
    fun aHiddenToolbarShowsNothing() {
        assertEquals(emptyList<ToolbarView.Action>(), assemble(hidden = true, switcher = true))
    }

    @Test
    fun theMicrophoneAppearsOnlyWhileVoiceIsOffered() {
        assertEquals(false, a.VOICE_INPUT in assemble())

        val offered =
            ToolbarActions.assemble(ToolbarLayout.DEFAULT, false, false, true, voiceAvailable = true)
        assertEquals(a.VOICE_INPUT, offered.first())
        assertEquals(a.HIDE, offered.last())

        // After a committed result the same slot offers undo instead of another take.
        val undo =
            ToolbarActions.assemble(
                ToolbarLayout.DEFAULT,
                false,
                false,
                true,
                voiceAvailable = true,
                voiceUndoAvailable = true,
            )
        assertEquals(a.VOICE_UNDO, undo.first())
        assertEquals(false, a.VOICE_INPUT in undo)
    }

    @Test
    fun movingOrHidingTheMicrophoneAlsoMovesOrHidesUndo() {
        val moved = ToolbarLayout.DEFAULT.moveLater(ToolbarItem.VOICE_INPUT).moveLater(ToolbarItem.VOICE_INPUT)
        val shown =
            ToolbarActions.assemble(
                moved,
                false,
                switcher = true,
                oneHandAvailable = true,
                voiceAvailable = true,
            )
        assertEquals(listOf(a.CLIPBOARD, a.VOICE_INPUT), shown.take(2))
        assertEquals(listOf(a.SWITCH_INPUT_METHOD, a.HIDE), shown.takeLast(2))
        assertEquals(a.VOICE_UNDO, ToolbarActions.assemble(moved, false, false, true, voiceUndoAvailable = true)[1])
        val hidden = moved.withShown(ToolbarItem.VOICE_INPUT, false)
        assertEquals(assemble(), ToolbarActions.assemble(hidden, false, false, true, voiceAvailable = true))
        assertEquals(assemble(), ToolbarActions.assemble(hidden, false, false, true, voiceUndoAvailable = true))
    }

    @Test
    fun onlyTheUsersChoicesMayBeDroppedForWidth() {
        assertEquals(true, a.CLIPBOARD.chosen)
        assertEquals(false, a.HIDE.chosen)
        assertEquals(false, a.SWITCH_INPUT_METHOD.chosen)
        assertEquals(true, a.VOICE_INPUT.chosen)
    }

    @Test
    fun passwordFieldsOmitClipboardAndEmojiFromToolbar() {
        val actions =
            ToolbarActions.assemble(
                layout = ToolbarLayout.DEFAULT,
                hidden = false,
                switcher = false,
                oneHandAvailable = true,
                passwordField = true,
            )
        assertEquals(false, a.CLIPBOARD in actions)
        assertEquals(false, a.EMOJI in actions)
        assertEquals(true, a.EDIT in actions)
        assertEquals(true, a.SETTINGS in actions)
        assertEquals(a.HIDE, actions.last())
    }
}
