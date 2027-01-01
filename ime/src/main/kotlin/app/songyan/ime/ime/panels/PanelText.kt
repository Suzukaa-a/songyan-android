package app.songyan.ime.ime.panels

/**
 * Text fitting of the quick-content panels.
 *
 * Rail labels and symbol cells have to hold one, two or three characters in a fixed slot: a
 * category name must not overflow its 60 dp rail and a kaomoji must not spill out of its cell.
 * Both rules are plain arithmetic, so they are unit-tested off-device with a fake measurer
 * instead of being tuned by eye against one screen size.
 */
internal object PanelText {
    /** Smallest size a fitted label may be drawn at; below this a label is ellipsized instead. */
    const val MIN_FIT_SIZE_SP: Float = 10f

    /**
     * The largest size in [minSp]..[naturalSp] at which [measure] reports [text] fits
     * [availablePx]. Text that never fits keeps the minimum size; the caller ellipsizes it.
     */
    fun fitSize(
        naturalSp: Float,
        minSp: Float,
        availablePx: Float,
        measure: (Float) -> Float,
    ): Float {
        if (availablePx <= 0f) return minSp
        var size = naturalSp
        while (size > minSp && measure(size) > availablePx) size -= 0.5f
        return maxOf(minSp, size)
    }

    /**
     * [text] cut to [availablePx] with a trailing ellipsis. The cut keeps at least one character,
     * so a label never becomes a bare "…" on a very narrow slot.
     *
     * The cut is searched from the front: a clipboard entry can hold thousands of characters, and this
     * runs while drawing, so the cost has to follow the slot's width instead of the text's length.
     */
    fun ellipsize(
        text: String,
        availablePx: Float,
        measure: (String) -> Float,
    ): String {
        if (text.length < 2 || availablePx <= 0f) return text
        var tooLong = minOf(FIRST_PROBE_CHARS, text.length)
        while (measure(text.substring(0, tooLong)) <= availablePx) {
            if (tooLong == text.length) return text
            tooLong = minOf(tooLong * 2, text.length)
        }
        var end = 1
        while (tooLong - end > 1) {
            val middle = (end + tooLong) / 2
            if (measure(text.substring(0, middle) + ELLIPSIS) <= availablePx) end = middle else tooLong = middle
        }
        // Never half an emoji.
        if (Character.isHighSurrogate(text[end - 1])) end += if (end > 1) -1 else 1
        return text.substring(0, end) + ELLIPSIS
    }

    /**
     * [text] in one line when it fits [availablePx], else in two lines broken where they come out most
     * even: between words when the text has spaces, otherwise (CJK) anywhere but inside a katakana word or
     * before a mark that must not start a line. When no break fits both halves, the second line is ellipsized.
     */
    fun twoLines(
        text: String,
        availablePx: Float,
        measure: (String) -> Float,
    ): List<String> {
        if (measure(text) <= availablePx || text.length < 2) return listOf(text)
        val breaks =
            if (text.contains(' ')) {
                text.indices.filter { text[it] == ' ' }.map { it + 1 }
            } else {
                // A katakana run is one word (プレビュー), so it stays whole.
                (1 until text.length).filter {
                    text[it] !in NO_LINE_START &&
                        !(isKatakana(text[it - 1]) && isKatakana(text[it]))
                }
            }
        val best =
            breaks
                .map { text.substring(0, it).trim() to text.substring(it).trim() }
                .filter { (first, rest) -> first.isNotEmpty() && rest.isNotEmpty() }
                .map { (first, rest) -> Triple(first, rest, maxOf(measure(first), measure(rest))) }
                .filter { it.third <= availablePx }
                .minByOrNull { it.third }
        if (best != null) return listOf(best.first, best.second)
        var split = text.length
        while (split > 1 && measure(text.substring(0, split)) > availablePx) split--
        if (text.contains(' ')) text.lastIndexOf(' ', split).takeIf { it > 0 }?.let { split = it + 1 }
        return listOf(text.substring(0, split).trim(), ellipsize(text.substring(split).trim(), availablePx, measure))
    }

    /**
     * Wraps [text] into lines that fit [maxWidthPx].
     *
     * Spaced scripts (English and other Latin-script copy) break on word boundaries so words are
     * never split mid-word when they fit on a line; unspaced runs (CJK sentences or a single token
     * wider than [maxWidthPx]) break by code point within [maxWidthPx].
     */
    fun wrapLines(
        text: String,
        maxWidthPx: Float,
        measure: (String) -> Float,
    ): List<String> {
        if (text.isBlank()) return emptyList()
        if (maxWidthPx <= 0f) return listOf(text.trim())
        val lines = mutableListOf<String>()
        for (rawParagraph in text.split('\n')) {
            val paragraph = rawParagraph.trim()
            if (paragraph.isEmpty()) continue
            val words = paragraph.split(WHITESPACE).filter { it.isNotEmpty() }
            var current = ""
            for (word in words) {
                val candidate = if (current.isEmpty()) word else "$current $word"
                if (measure(candidate) <= maxWidthPx) {
                    current = candidate
                    continue
                }
                if (current.isNotEmpty()) {
                    lines += current
                    current = ""
                }
                if (measure(word) <= maxWidthPx) {
                    current = word
                } else {
                    val chunks = wrapTokenByCodePoint(word, maxWidthPx, measure)
                    for (index in 0 until chunks.lastIndex) {
                        lines += chunks[index]
                    }
                    current = chunks.last()
                }
            }
            if (current.isNotEmpty()) lines += current
        }
        return lines
    }

    private fun wrapTokenByCodePoint(
        token: String,
        maxWidthPx: Float,
        measure: (String) -> Float,
    ): List<String> {
        val lines = mutableListOf<String>()
        val line = StringBuilder()
        var offset = 0
        while (offset < token.length) {
            val codePoint = token.codePointAt(offset)
            val charCount = Character.charCount(codePoint)
            val next = token.substring(offset, offset + charCount)
            val startLen = line.length
            line.append(next)
            if (startLen > 0 && measure(line.toString()) > maxWidthPx) {
                line.setLength(startLen)
                // Avoid opening the next line with a kinsoku mark when pulling one char fits.
                if (charCount == 1 && next[0] in NO_LINE_START) {
                    val prevStart = line.offsetByCodePoints(line.length, -1)
                    if (prevStart > 0) {
                        val carried = line.substring(prevStart) + next
                        if (measure(carried) <= maxWidthPx) {
                            lines += line.substring(0, prevStart)
                            line.setLength(0)
                            line.append(carried)
                            offset += charCount
                            continue
                        }
                    }
                }
                lines += line.toString()
                line.setLength(0)
                line.append(next)
            }
            offset += charCount
        }
        if (line.isNotEmpty()) lines += line.toString()
        return lines
    }

    private val WHITESPACE = Regex("\\s+")

    private const val ELLIPSIS = "\u2026"

    private const val FIRST_PROBE_CHARS = 32

    private fun isKatakana(c: Char): Boolean = c in '\u30A0'..'\u30FF'

    /** Marks a line may not open with (JIS X 4051 / CSS line-break: strict). */
    private const val NO_LINE_START = "ー・、。，．）」』】〉》！？：；ぁぃぅぇぉっゃゅょゎァィゥェォッャュョヮヵヶ"
}
