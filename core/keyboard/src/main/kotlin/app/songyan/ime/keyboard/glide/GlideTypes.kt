package app.songyan.ime.keyboard.glide

/** One sampled touch point along a glide gesture in keyboard view pixel coordinates. */
data class GlidePoint(
    val x: Float,
    val y: Float,
    val timeMs: Long,
)

/** Center and dimensions of one ASCII letter key on the active letter surface. */
data class GlideKeyCenter(
    val ch: Char,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    /** Code sent to the active Rime adapter when tapping this key (equals [ch] on 26-key). */
    val transport: Char = ch,
)

/** One decoded glide candidate, higher [score] is better. */
data class GlideCandidate(
    val text: String,
    val score: Float,
    /** Number of syllables represented by [text] (used for smart continuous Chinese gliding). */
    val syllableCount: Int = 1,
)

/**
 * Decoding scheme for glide typing.
 *
 * [SHUANGPIN] is reserved as a first-class scheme so double-pinyin key-pair tables can plug into
 * the same path resampler and beam architecture without changing the touch or rendering layers.
 */
enum class GlideScheme {
    ENGLISH,
    FULL_PINYIN,
    SHUANGPIN,
}
