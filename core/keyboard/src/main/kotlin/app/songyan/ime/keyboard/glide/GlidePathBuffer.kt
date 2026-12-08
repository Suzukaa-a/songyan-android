package app.songyan.ime.keyboard.glide

/**
 * The raw touch samples of one glide, from the press to the lift, in a fixed-size buffer.
 *
 * A sample closer than the current spacing to the previous one is skipped. When the buffer is full
 * it keeps every other sample (the first one included) and doubles the spacing, so a long glide
 * keeps its whole shape at a coarser resolution rather than losing its tail.
 */
class GlidePathBuffer(
    /** Spacing between kept samples, in the caller's units, until the first thinning. */
    private val baseSpacing: Float,
    private val capacity: Int = DEFAULT_CAPACITY,
) {
    private val xs = FloatArray(capacity)
    private val ys = FloatArray(capacity)
    private var spacingSq = baseSpacing * baseSpacing

    var size = 0
        private set

    /** Starts a new path at `(x, y)`. */
    fun reset(
        x: Float,
        y: Float,
    ) {
        spacingSq = baseSpacing * baseSpacing
        xs[0] = x
        ys[0] = y
        size = 1
    }

    fun clear() {
        size = 0
    }

    /** Appends `(x, y)`; false when it was too close to the previous sample to keep. */
    fun add(
        x: Float,
        y: Float,
    ): Boolean {
        if (size == 0) {
            reset(x, y)
            return true
        }
        val dx = x - xs[size - 1]
        val dy = y - ys[size - 1]
        if (dx * dx + dy * dy < spacingSq) return false
        if (size == capacity) thin()
        xs[size] = x
        ys[size] = y
        size++
        return true
    }

    fun points(): List<GlidePoint> = List(size) { GlidePoint(xs[it], ys[it]) }

    private fun thin() {
        var kept = 0
        for (read in 0 until size step 2) {
            xs[kept] = xs[read]
            ys[kept] = ys[read]
            kept++
        }
        size = kept
        spacingSq *= 4f
    }

    companion object {
        const val DEFAULT_CAPACITY = 256
    }
}
