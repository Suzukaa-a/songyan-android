package app.songyan.ime.ime

import app.songyan.ime.keyboard.support.EnglishNextWordModel

/**
 * The English word a glide just wrote, kept until the next input decides what happens to it.
 *
 * - A single Backspace deletes [inserted] whole and the word is forgotten, never learned.
 * - Tapping one of [alternates] swaps it in place; the alternate becomes [word].
 * - Any other next input confirms [word]: it is learned, with the pair ([previousWord], [word]).
 *
 * Until then the word is followed by a pending space: a letter or digit typed next gets that space
 * first ([startsNewWord]), so "hello" then "w" reads "hello w". Punctuation attaches to the word.
 */
internal data class LastGlideEnglishCommit(
    /** Exact text written into the editor (including any automatic leading space). */
    val inserted: String,
    /** Whether [inserted] started with an automatic leading space. */
    val hadLeadingSpace: Boolean,
    /** Alternate decoded words offered in the suggestion bar for one-tap replacement. */
    val alternates: List<String>,
    /** The word as written, learned once confirmed. */
    val word: String,
    /** The finished word before it, for the learned pair; null when unknown. */
    val previousWord: String?,
    /** Learning was allowed in the field the word was written in. */
    val learns: Boolean,
) {
    /** The record after [chosen] replaced the word in the editor. */
    fun replacedBy(chosen: String): LastGlideEnglishCommit =
        copy(inserted = if (hadLeadingSpace) " $chosen" else chosen, word = chosen)

    /** Learns the confirmed word and its pair with the word before it. */
    fun learnInto(model: EnglishNextWordModel) {
        if (!learns) return
        model.learnWord(word)
        previousWord?.let { model.learn(it, word) }
    }

    companion object {
        /** Whether typing [text] right after a glided word starts a new word, which needs the pending space. */
        fun startsNewWord(text: String): Boolean = text.firstOrNull()?.isLetterOrDigit() == true
    }
}
