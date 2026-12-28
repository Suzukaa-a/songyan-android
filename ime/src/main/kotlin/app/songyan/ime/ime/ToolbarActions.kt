package app.songyan.ime.ime

import app.songyan.ime.candidate.ToolbarItem
import app.songyan.ime.candidate.ToolbarLayout

/** Builds the toolbar's entry list from the user's choice and what the editor and window can do. */
internal object ToolbarActions {
    /**
     * The user's shown items in their order, minus what is unavailable, then the system switcher when
     * asked for, then the collapse button, which is always last. A choice can only remove entries,
     * never add one the window or field cannot offer. Width overflow is dropped later, by the view,
     * which knows its real width.
     */
    fun assemble(
        layout: ToolbarLayout,
        hidden: Boolean,
        switcher: Boolean,
        oneHandAvailable: Boolean,
        toolsAvailable: Boolean = false,
        voiceAvailable: Boolean = false,
        voiceUndoAvailable: Boolean = false,
        passwordField: Boolean = false,
    ): List<ToolbarView.Action> {
        if (hidden) return emptyList()
        val chosen =
            layout
                .shownFor((voiceAvailable || voiceUndoAvailable) && !passwordField)
                .filter { it != ToolbarItem.ONE_HAND || oneHandAvailable }
                .filterNot { passwordField && (it == ToolbarItem.EMOJI || it == ToolbarItem.CLIPBOARD) }
                .map {
                    if (it == ToolbarItem.VOICE_INPUT && voiceUndoAvailable) {
                        ToolbarView.Action.VOICE_UNDO
                    } else {
                        ToolbarView.Action.valueOf(it.name)
                    }
                }
        return buildList {
            addAll(chosen)
            if (toolsAvailable) add(ToolbarView.Action.TOOLS)
            if (switcher) add(ToolbarView.Action.SWITCH_INPUT_METHOD)
            add(ToolbarView.Action.HIDE)
        }
    }
}
