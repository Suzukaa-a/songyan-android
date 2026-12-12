package app.songyan.ime.keyboard.support

/**
 * A short-lived offer to undo the most recent committed Chinese composition and restore its
 * original typed keys back into the engine so the user can pick another candidate.
 */
data class CommitUndoOffer(
    val committedText: String,
    val rawInput: String,
    val expiresAtMs: Long,
) {
    /** Compact label for the undo chip: trims whitespace and caps visible characters. */
    fun label(maxChars: Int = 8): String {
        val trimmed = committedText.trim()
        if (trimmed.length <= maxChars || maxChars <= 1) return trimmed
        var end = maxChars - 1
        if (end > 0 && Character.isHighSurrogate(trimmed[end - 1])) end--
        return trimmed.substring(0, end) + "…"
    }

    fun isExpired(nowMs: Long): Boolean = nowMs >= expiresAtMs
}

object CommitUndoPolicy {
    /** Window during which a post-commit undo chip stays available (ms). */
    const val TTL_MS = 8_000L
    const val MIN_COMMITTED_CHARS = 2
    const val MIN_RAW_INPUT_CHARS = 2
    const val MAX_RAW_INPUT_CHARS = 48

    /**
     * Returns a [CommitUndoOffer] when a completed Chinese composition commit is eligible for
     * safe one-tap undo, or null otherwise (private, English, partial, single-char, or non-replayable).
     */
    fun offer(
        committedText: String,
        rawInput: String,
        wasComposing: Boolean,
        nowComposing: Boolean,
        isEnglish: Boolean,
        isPrivate: Boolean,
        nowMs: Long,
    ): CommitUndoOffer? {
        if (!wasComposing || nowComposing || isEnglish || isPrivate) return null
        if (committedText.codePointCount(0, committedText.length) < MIN_COMMITTED_CHARS) return null
        if (committedText == rawInput) return null
        if (rawInput.length !in MIN_RAW_INPUT_CHARS..MAX_RAW_INPUT_CHARS) return null
        if (!rawInput.all(::isReplayableCodeChar)) return null
        return CommitUndoOffer(
            committedText = committedText,
            rawInput = rawInput,
            expiresAtMs = nowMs + TTL_MS,
        )
    }

    private fun isReplayableCodeChar(ch: Char): Boolean = ch in 'a'..'z' || ch in '0'..'9' || ch == ';' || ch == '\''
}
