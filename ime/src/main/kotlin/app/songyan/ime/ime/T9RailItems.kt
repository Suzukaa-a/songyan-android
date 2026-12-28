package app.songyan.ime.ime

import app.songyan.ime.keyboard.engine.EngineSnapshot
import app.songyan.ime.keyboard.engine.SpellingRailChoices
import app.songyan.ime.keyboard.layout.KeyboardLayoutKind
import app.songyan.ime.layout.GeneratedLayouts
import app.songyan.ime.layout.LayoutAction

/** Microsoft double pinyin writes the final of ting, ming, etc. with an extra alphabet key. */
internal class MicrosoftIng private constructor(
    private val layout: KeyboardLayoutKind,
    private val initials: Set<Char>,
) {
    fun canAppend(
        snapshot: EngineSnapshot,
        board: String,
    ): Boolean {
        // Authored boards keep their own actions.
        if (board != layout.wire || !snapshot.isComposing || snapshot.isAsciiMode) return false
        val raw = snapshot.rawInput
        if (raw.lastOrNull() !in initials) return false
        val start = maxOf(raw.lastIndexOf('\''), raw.lastIndexOf(' ')) + 1
        if ((raw.length - start) % 2 == 0) return false
        // A locked reading uses a numeric token instead of a pair of letter keys.
        if (raw.startsWith("90", start)) return false
        return snapshot.preeditCaretByte == snapshot.preedit.toByteArray(Charsets.UTF_8).size &&
            !snapshot.isFullyConfirmedComposition
    }

    companion object {
        val code = LayoutAction.code(";")

        private val folded =
            KeyboardLayoutKind.entries.associateWith { layout ->
                val fold = layout.compactFold ?: return@associateWith null
                val mapped = fold.map
                val initials =
                    buildSet {
                        for (letter in "bpmdtnljqxy") {
                            add(mapped.getValue(letter))
                            if (!fold.isPhoneDigits) {
                                add(letter)
                                fold.exactTokens[letter]?.let { add(it) }
                            }
                        }
                    }
                MicrosoftIng(layout, initials)
            }

        fun forLayout(
            source: String,
            alphabet: String,
            layout: KeyboardLayoutKind,
        ): MicrosoftIng? = if (GeneratedLayouts.usesMicrosoftIng(source, alphabet)) folded[layout] else null
    }
}

/** What one slot of the nine-key leading rail holds while a composition runs. */
internal enum class RailKind {
    /** The spelling already applied to the composition; not tappable, Delete undoes it. */
    LOCKED,

    /** The readings already chosen to narrow the candidates; not tappable, Delete undoes them. */
    PREFIX,

    /** A spelling the engine accepts for the tail segment. */
    LOCK,

    /** A proven reading of a loaded candidate. */
    READING,

    /** A final that appends a code instead of choosing a reading of the existing keys. */
    ING,

    /** The emoji search's query with the spelling in progress; shown like a chosen reading, not tappable. */
    ECHO,
}

internal data class RailItem(
    val label: String,
    val kind: RailKind,
) {
    val selected: Boolean get() = kind == RailKind.LOCKED || kind == RailKind.PREFIX || kind == RailKind.ECHO
}

/**
 * The nine-key leading rail: four slots that replace the quick symbols while composing. Spellings
 * and readings come from [SpellingRailChoices]. A missing alphabet key can share the rail.
 */
internal object T9RailPolicy {
    const val VISIBLE_SLOTS = 4

    /** Every item in display order: what is chosen first, then spelling locks, then readings. */
    fun items(
        choices: SpellingRailChoices,
        ing: String? = null,
    ): List<RailItem> =
        buildList {
            choices.lockedOption?.let { add(RailItem(it, RailKind.LOCKED)) }
            if (choices.isFiltering) add(RailItem(choices.readingPrefix.joinToString(" "), RailKind.PREFIX))
            // A lock in force replaces the spelling options: Delete undoes it first.
            if (!choices.canUndoLock) choices.lockOptions.forEach { add(RailItem(it, RailKind.LOCK)) }
            // The applied spelling is also a reading of the words it left; showing it twice adds nothing.
            choices.readings.filter { it != choices.lockedOption }.forEach { add(RailItem(it, RailKind.READING)) }
            if (ing != null) {
                val first = indexOfFirst { !it.selected }
                add(if (first == -1) size else first + 1, RailItem(ing, RailKind.ING))
            }
        }
}
