package app.songyan.ime.keyboard.display

import app.songyan.ime.keyboard.engine.EngineSnapshot
import app.songyan.ime.keyboard.engine.TextSelection

/**
 * Shows the readings chosen on a 9-key keyboard. Choosing one makes the engine input carry a private
 * digit code in place of the keys (`90134'68426` for `ji` and four more keys), which means nothing to
 * the reader. Display only: the engine input itself keeps the code.
 */
object ChosenReadings {
    /**
     * [snapshot] with every code of [readings] (code -> reading) written as its reading, in the input
     * and in the preedit, with the preedit's offsets moved along. A code is recognised by its digits
     * alone: it holds a `0`, which no letter key types.
     */
    fun shown(
        snapshot: EngineSnapshot,
        readings: Map<String, String>,
    ): EngineSnapshot {
        val present =
            readings.filterKeys { code -> code.isNotEmpty() && code.all(Char::isDigit) && code in snapshot.rawInput }
        if (present.isEmpty()) return snapshot
        val bytes = snapshot.preedit.toByteArray(Charsets.UTF_8)

        fun moved(offset: Int): Int {
            if (offset < 0 || offset > bytes.size) return offset
            return spelled(String(bytes, 0, offset, Charsets.UTF_8), present).toByteArray(Charsets.UTF_8).size
        }
        val preedit = spelled(snapshot.preedit, present)
        val start = moved(snapshot.preeditSelStart)
        val end = moved(snapshot.preeditSelEnd)
        val from = SpellingDisplay.utf16IndexAtByteOffset(preedit, start) ?: return snapshot
        val until = SpellingDisplay.utf16IndexAtByteOffset(preedit, end) ?: return snapshot
        return snapshot.copy(
            rawInput = spelled(snapshot.rawInput, present),
            preedit = preedit,
            preeditSelStart = start,
            preeditSelEnd = end,
            preeditCaretByte = moved(snapshot.preeditCaretByte),
            preeditSelection = TextSelection(start = from, length = until - from),
        )
    }

    private fun spelled(
        text: String,
        readings: Map<String, String>,
    ): String = readings.entries.fold(text) { result, (code, reading) -> result.replace(code, reading) }
}
