package app.songyan.ime.ime.voice

import java.text.BreakIterator
import java.util.Locale

/** Model choices refer to UTF-16 offsets in the unedited transcript. Edits keep each word's identity. */
internal class VoiceReview(
    text: String,
    choices: List<Choice>,
    /** Whether English inside Chinese text has a space on each side. */
    private val spaced: Boolean = false,
) {
    private enum class Script { HAN, LETTER, DIGIT }

    data class Choice(
        val start: Int,
        val end: Int,
        val replacement: String,
        val secondary: Boolean = false,
    )

    data class Word(
        val ids: IntRange,
        val original: String,
        private val choices: List<Choice>,
        val leading: String,
        private val uncertain: Boolean,
        val text: String = original,
    ) {
        val alternatives: List<String> = buildAlternatives()
        val deleted: Boolean get() = text.isEmpty()
        val modified: Boolean get() = ids.first != ids.last || text != original
        val highlighted: Boolean get() = uncertain && !modified

        private fun buildAlternatives(): List<String> {
            if (choices.isEmpty()) return emptyList()
            var boundaries: BooleanArray? = null
            return choices
                .mapNotNull { (start, end, replacement) ->
                    if (start == 0 && end == original.length) return@mapNotNull replacement
                    if (text == original) return@mapNotNull text.replaceRange(start, end, replacement)
                    val from = editedOffset(start, end) ?: return@mapNotNull null
                    val to = from + (end - start)
                    val boundary = boundaries ?: graphemeBoundaries(text).also { boundaries = it }
                    if (!boundary[from] || !boundary[to]) return@mapNotNull null
                    text.replaceRange(from, to, replacement)
                }.distinct()
        }

        // A partial match needs an intact side and a unique target in both versions.
        private fun editedOffset(
            start: Int,
            end: Int,
        ): Int? {
            val shifted = text.length - (original.length - start)
            val offset =
                when {
                    text.regionMatches(0, original, 0, end) -> start
                    shifted >= 0 && text.regionMatches(shifted, original, start, original.length - start) -> shifted
                    else -> return null
                }
            val target = original.substring(start, end)
            if (original.indexOf(target) != original.lastIndexOf(target)) return null
            if (text.indexOf(target) != text.lastIndexOf(target)) return null
            return offset
        }
    }

    data class Phrase(
        val ids: IntRange,
        val original: String,
        val replacement: String,
        val label: String? = null,
    )

    private data class Edit(
        val range: IntRange,
        val previous: List<Word>,
        val selection: Int,
    )

    private val draft = mutableListOf<Word>()
    private val originals: List<Word>
    private val phrases = mutableListOf<Phrase>()
    private val trailing: String
    private val history = ArrayDeque<Edit>()
    private var pendingLookup: VoiceReviewWindow? = null

    val words: List<Word> get() = draft
    val canUndo: Boolean get() = history.isNotEmpty()
    var keyboardChoices: List<Phrase> = emptyList()
        private set

    var selectedIndex: Int? = null
        private set

    init {
        var cursor = 0
        for (span in spans(text, choices)) {
            // Keep ranges local to this word so edits to earlier words cannot move them.
            val options =
                span.choices.map { choice ->
                    choice.copy(start = choice.start - span.start, end = choice.end - span.start)
                }
            draft +=
                Word(
                    draft.size..draft.size,
                    text.substring(span.start, span.end),
                    options,
                    text.substring(cursor, span.start),
                    uncertain = span.choices.any { !it.secondary },
                )
            cursor = span.end
        }
        originals = draft.toList()
        trailing = text.substring(cursor)
    }

    val text: String
        get() =
            buildString {
                for ((index, word) in draft.withIndex()) {
                    // A single inter-word separator follows its word. Keep indentation, newlines and tabs verbatim.
                    if (word.leading != " " ||
                        !(word.deleted || (index > 0 && isEmpty()))
                    ) {
                        append(separator(index, this))
                    }
                    append(word.text)
                }
                append(trailing)
            }

    /** An edit can put English where Chinese was, or join two words that Chinese kept apart. */
    private fun separator(
        index: Int,
        before: CharSequence,
    ): String {
        val word = draft[index]
        if (index == 0 || (word.leading.isNotEmpty() && word.leading != " ")) return word.leading
        val left = lastScript(before) ?: return word.leading
        val right = firstScript(word.text) ?: return word.leading
        if (left == lastScript(draft[index - 1].original) && right == firstScript(word.original)) return word.leading
        return when {
            left != Script.HAN && right != Script.HAN -> " "
            spaced && (left == Script.LETTER || right == Script.LETTER) -> " "
            else -> ""
        }
    }

    private fun firstScript(text: CharSequence): Script? =
        if (text.isEmpty()) null else scriptOf(Character.codePointAt(text, 0))

    private fun lastScript(text: CharSequence): Script? =
        if (text.isEmpty()) null else scriptOf(Character.codePointBefore(text, text.length))

    private fun scriptOf(codePoint: Int): Script? =
        when {
            Character.isIdeographic(codePoint) -> Script.HAN
            codePoint >= 0x80 -> null
            Character.isLetter(codePoint) -> Script.LETTER
            Character.isDigit(codePoint) -> Script.DIGIT
            else -> null
        }

    fun select(index: Int?) {
        clearKeyboardChoices()
        selectedIndex = index
    }

    fun beginLookup(): VoiceReviewWindow? {
        val index = selectedIndex ?: return null
        val window = VoiceReviewWindow.around(draft, index, selectedPhrases)
        pendingLookup = window
        return window
    }

    // Undo can restore the same word object, and a second tap can select the same index.
    fun accepts(window: VoiceReviewWindow): Boolean = pendingLookup === window

    fun finishLookup(
        window: VoiceReviewWindow,
        choices: List<Phrase>,
    ): Boolean {
        if (!accepts(window)) return false
        pendingLookup = null
        keyboardChoices = choices
        return choices.isNotEmpty()
    }

    fun clearKeyboardChoices() {
        pendingLookup = null
        keyboardChoices = emptyList()
    }

    fun applyKeyboardChoice(choice: Phrase) {
        if (keyboardChoices.none { it === choice }) return
        val index = selectedIndex ?: return
        if (choice.ids == draft[index].ids) replaceSelected(choice.replacement) else applyPhrase(choice)
    }

    // The original offsets never follow a different word after an earlier edit.
    private fun rangeOf(phrase: Phrase): IntRange? {
        val first = draft.indexOfFirst { it.ids.first == phrase.ids.first }
        val last = draft.indexOfFirst { it.ids.first == phrase.ids.last }
        if (first < 0 || last < 0 || (first..last).any { draft[it].modified }) return null
        return first..last
    }

    val selectedPhrases: List<Phrase>
        get() {
            val id = selectedIndex?.let { draft[it].ids.first } ?: return emptyList()
            return phrases.filter { id in it.ids && rangeOf(it) != null }
        }

    private fun edit(
        range: IntRange,
        replacements: List<Word>,
    ) {
        val selected = selectedIndex ?: return
        clearKeyboardChoices()
        val previous = draft.subList(range.first, range.last + 1)
        history.addLast(Edit(range.first until range.first + replacements.size, previous.toList(), selected))
        previous.clear()
        draft.addAll(range.first, replacements)
        selectedIndex = range.first
    }

    fun applyPhrase(phrase: Phrase) {
        val selected = selectedIndex ?: return
        if (draft[selected].ids.first !in phrase.ids) return
        val range = rangeOf(phrase) ?: return
        val joined =
            Word(
                phrase.ids,
                phrase.original,
                emptyList(),
                draft[range.first].leading,
                uncertain = false,
                text = phrase.replacement,
            )
        edit(range, listOf(joined))
    }

    fun replaceSelected(text: String) {
        val index = selectedIndex ?: return
        val word = draft[index]
        if (word.text == text) return
        edit(index..index, listOf(word.copy(text = text)))
    }

    fun deleteSelected() = replaceSelected("")

    fun restoreSelected() {
        val index = selectedIndex ?: return
        if (draft[index].modified) edit(index..index, originals.slice(draft[index].ids))
    }

    fun undo() {
        val edit = history.removeLastOrNull() ?: return
        clearKeyboardChoices()
        draft.subList(edit.range.first, edit.range.last + 1).clear()
        draft.addAll(edit.range.first, edit.previous)
        selectedIndex = edit.selection
    }

    private class Span(
        val start: Int,
        var end: Int,
        val choices: MutableList<Choice> = mutableListOf(),
    )

    private fun spans(
        text: String,
        choices: List<Choice>,
    ): List<Span> {
        // The word iterator can split joined emoji. Only accept boundaries between complete graphemes.
        val boundary = graphemeBoundaries(text)
        val spans = mutableListOf<Span>()
        val words = BreakIterator.getWordInstance(Locale.CHINESE)
        words.setText(text)
        var start = words.first()
        var end = words.next()
        while (end != BreakIterator.DONE) {
            if (boundary[end]) {
                if ((start until end).any { text[it].isLetterOrDigit() }) {
                    spans += Span(start, end)
                } else {
                    // Keep punctuation and emoji selectable even when a tokenizer groups them into one gap.
                    for (next in start + 1..end) {
                        if (!boundary[next]) continue
                        if (!text[start].isWhitespace()) spans += Span(start, next)
                        start = next
                    }
                }
                start = end
            }
            end = words.next()
        }

        val secondary = mutableListOf<Choice>()
        for (choice in choices) {
            val (from, to, replacement) = choice
            if (from < 0 || from >= to || to > text.length || !boundary[from] || !boundary[to]) continue
            if (replacement.isEmpty() || replacement == text.substring(from, to)) continue
            if (choice.secondary) {
                secondary += choice
            } else {
                spans += Span(from, to, mutableListOf(choice))
            }
        }

        // A candidate can cover a phrase or only part of a word. Merge overlaps, never adjacent words.
        val merged = mutableListOf<Span>()
        for (span in spans.sortedBy { it.start }) {
            val previous = merged.lastOrNull()
            if (previous != null && previous.end > span.start) {
                previous.end = maxOf(previous.end, span.end)
                previous.choices += span.choices
            } else {
                merged += span
            }
        }
        // Only join adjacent buttons when the user explicitly chooses a whole phrase.
        for (choice in secondary) {
            val first = merged.indexOfFirst { choice.start in it.start until it.end }
            if (first < 0) continue
            if (merged[first].end >= choice.end) {
                merged[first].choices += choice
                continue
            }
            val last = merged.indexOfLast { choice.end - 1 in it.start until it.end }
            if (last < 0) continue
            val original = text.substring(merged[first].start, merged[last].end)
            val replacement =
                text.substring(merged[first].start, choice.start) +
                    choice.replacement +
                    text.substring(choice.end, merged[last].end)
            val phrase = Phrase(first..last, original, replacement)
            if (phrase !in phrases) phrases += phrase
        }
        return merged
    }
}

internal fun graphemeBoundaries(text: String): BooleanArray {
    val graphemes = BreakIterator.getCharacterInstance(Locale.ROOT)
    graphemes.setText(text)
    val boundary = BooleanArray(text.length + 1)
    var position = graphemes.first()
    while (position != BreakIterator.DONE) {
        boundary[position] = true
        position = graphemes.next()
    }
    return boundary
}
