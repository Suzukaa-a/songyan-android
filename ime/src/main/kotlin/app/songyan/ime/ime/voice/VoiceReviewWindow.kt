package app.songyan.ime.ime.voice

import app.songyan.ime.ime.voice.VoiceReview.Phrase
import app.songyan.ime.ime.voice.VoiceReview.Word
import app.songyan.ime.keyboard.engine.VoiceReplacement

/** Immutable, bounded excerpt of the draft. No text from the editor enters a lookup. */
internal class VoiceReviewWindow private constructor(
    private val words: List<Word>,
    private val selected: Int,
    private val modelPhrases: List<Phrase>,
) {
    private val offsets = IntArray(words.size)
    val text: String =
        buildString {
            for ((index, word) in words.withIndex()) {
                if (index > 0) append(word.leading)
                offsets[index] = length
                append(word.text)
            }
        }
    val start: Int = offsets[selected]
    val end: Int = start + words[selected].text.length

    /** Deduplicate by resulting text even when two sources describe different spans. */
    fun choices(replies: List<VoiceReplacement>): List<Phrase> {
        if (replies.isEmpty()) return emptyList()
        val boundary = graphemeBoundaries(text)
        val seen = mutableSetOf(text)
        if (words[selected].modified) seen += text.replaceRange(start, end, words[selected].original)
        for (word in words[selected].alternatives) seen += text.replaceRange(start, end, word)
        for (phrase in modelPhrases) {
            val first = words.indexOfFirst { it.ids.first == phrase.ids.first }
            if (first < 0 || phrase.ids.last > words.last().ids.last) continue
            val from = offsets[first]
            seen += text.replaceRange(from, from + phrase.original.length, phrase.replacement)
        }
        val results = mutableListOf<Phrase>()
        for ((from, to, replacement, label) in replies) {
            if (from < 0 || from >= to || to > text.length || replacement.isBlank()) continue
            if (!boundary[from] || !boundary[to] || from >= end || to <= start) continue
            // A phrase may repeat the tapped word verbatim and change only its neighbour.
            val overlap = text.substring(maxOf(start, from), minOf(end, to))
            if (to - from == replacement.length) {
                if (replacement.startsWith(overlap, maxOf(0, start - from))) continue
            } else if (overlap in replacement) {
                continue
            }
            val first = wordAt(from) ?: continue
            val last = wordAt(to - 1) ?: continue
            if (first != last && (first..last).any { words[it].modified }) continue
            if (!seen.add(text.replaceRange(from, to, replacement))) continue
            val left = offsets[first]
            val right = offsets[last] + words[last].text.length
            results +=
                Phrase(
                    words[first].ids.first..words[last].ids.last,
                    text.substring(left, right),
                    text.substring(left, from) + replacement + text.substring(to, right),
                    label,
                )
            if (results.size == 3) break
        }
        return results
    }

    private fun wordAt(offset: Int): Int? =
        words.indices.firstOrNull { offset >= offsets[it] && offset < offsets[it] + words[it].text.length }

    companion object {
        fun around(
            words: List<Word>,
            index: Int,
            modelPhrases: List<Phrase>,
        ): VoiceReviewWindow? {
            val selected = words[index].text
            if (selected.codePointCount(0, selected.length) > 24) return null
            if (selected.codePoints().noneMatch(Character::isIdeographic)) return null
            // Whole chips keep joined emoji intact. A deletion must not become an invisible bridge.
            var first = index
            var left = 24
            while (first > 0 && !words[first - 1].deleted) {
                left -= words[first - 1].text.length + words[first].leading.length
                if (left < 0) break
                first--
            }
            var last = index
            var right = 17
            while (last < words.lastIndex && !words[last + 1].deleted) {
                val next = words[last + 1]
                right -= next.leading.length + next.text.length
                if (right < 0) break
                last++
            }
            return VoiceReviewWindow(words.subList(first, last + 1).toList(), index - first, modelPhrases)
        }
    }
}
