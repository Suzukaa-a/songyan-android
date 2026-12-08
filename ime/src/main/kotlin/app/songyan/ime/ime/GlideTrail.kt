package app.songyan.ime.ime

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import app.songyan.ime.keyboard.glide.GlidePathBuffer
import app.songyan.ime.keyboard.glide.GlidePoint
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Pure arbitration rules deciding when a letter-key press enters glide typing vs stays a tap/flick.
 *
 * Keeping this pure lets JVM unit tests exercise every boundary case against vertical flicks and
 * cursor swipe mutual exclusion without an Android view hierarchy.
 */
object GlideArbitration {
    /** Travel (dp) under which a straight vertical move onto a neighbor still counts as a key flick. */
    const val START_TRAVEL_DP: Float = 26f

    /** Distance (dp) past which a vertical drag onto another letter key promotes a transient flick to glide. */
    const val FLICK_OVERRIDE_DP: Float = 50f

    /**
     * Returns true when a touch that started on an ASCII letter key should transition into glide.
     *
     * Rules:
     * - A glide needs the finger to have entered a letter key other than the starting one
     *   ([enteredDifferentLetter], sticky once met). Travel alone never starts one, so a sloppy tap
     *   that slides off its key stays a tap.
     * - Top-row upward flicks (no letter key above) stay flick because [enteredDifferentLetter] is false.
     * - Dragging opposite to `flickDirection` (`flickVoid`, no corner hint that way) never blocks glide:
     *   vertical glides like `e -> d -> i -> t` engage as soon as the finger enters `d`.
     * - When a vertical flick on a row 2/3 letter key is already armed (`flickArmed`), a short straight-up
     *   lift stays a flick, whereas continuing to a second distinct letter key (`enteredSecondLetter`),
     *   turning sideways (`|dx| >= 18 dp`), or traveling a full key row (`>= 50 dp`) onto another letter
     *   cleanly promotes the gesture into glide (so `love`, `just`, `kind`, `nihao` always glide).
     */
    fun shouldStart(
        glideEnabled: Boolean,
        startedOnLetter: Boolean,
        enteredDifferentLetter: Boolean,
        enteredSecondLetter: Boolean = false,
        flickEnabled: Boolean,
        flickArmed: Boolean,
        flickVoid: Boolean,
        dxDp: Float,
        dyDp: Float,
    ): Boolean {
        if (!glideEnabled || !startedOnLetter || !enteredDifferentLetter) return false
        val distDp = hypot(dxDp, dyDp)
        if (flickArmed) {
            // Only promote an already-armed vertical flick when the user clearly continues across
            // the keyboard rather than doing a single-key flick.
            return enteredSecondLetter || abs(dxDp) >= FLICK_OVERRIDE_SIDEWAYS_DP || distDp >= FLICK_OVERRIDE_DP
        }
        if (distDp < MIN_CROSS_KEY_DP) return false
        // If vertical flick is on and the motion is strictly vertical in the flick direction
        // (not flickVoid) within a short flick zone, let the single-key flick win first.
        return !(
            flickEnabled &&
                !flickVoid &&
                abs(dyDp) > abs(dxDp) * VERTICAL_FLICK_RATIO &&
                distDp < START_TRAVEL_DP
        )
    }

    /**
     * The first letter other than [start] the finger has entered, given the one already recorded
     * ([firstOther]) and the letter under it now ([current]). Once set it never changes, which makes
     * "entered a different letter" sticky for the rest of the press.
     */
    fun firstOtherLetter(
        firstOther: Char?,
        start: Char,
        current: Char?,
    ): Char? = firstOther ?: current?.takeIf { it != start }

    /** Whether [current] is a second distinct non-start letter after [firstOther]. */
    fun entersSecondLetter(
        firstOther: Char?,
        start: Char,
        current: Char?,
    ): Boolean = firstOther != null && current != null && current != start && current != firstOther

    private const val MIN_CROSS_KEY_DP = 14f
    private const val FLICK_OVERRIDE_SIDEWAYS_DP = 18f
    private const val VERTICAL_FLICK_RATIO = 2.2f
}

/**
 * Zero-GC glide trail buffer and tapered comet-ribbon renderer.
 *
 * Holds both:
 * 1. The full raw gesture points (for geometric decoding on finger lift), and
 * 2. A smoothed visual trail rendered with quadratic Bézier midpoints, a soft accent glow, a crisp
 *    tapered core, and smooth time-based decay after lift.
 */
internal class GlideTrail(
    private val density: Float,
) {
    private val raw = GlidePathBuffer(baseSpacing = MIN_SAMPLE_DIST_DP * density)

    private val visX = FloatArray(MAX_VISUAL_POINTS)
    private val visY = FloatArray(MAX_VISUAL_POINTS)
    private val visTime = LongArray(MAX_VISUAL_POINTS)
    private var visCount = 0

    /** Recording the press that may become a glide; nothing is drawn yet. */
    private var armed = false
    private var active = false
    private val segPath = Path()
    private val lastBounds = Rect()
    private val glowPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
    private val corePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

    /**
     * Starts recording a letter press that may turn into a glide, so the decoder later sees the
     * whole path from the press rather than only where the glide was recognised.
     */
    fun arm(
        x: Float,
        y: Float,
    ) {
        armed = true
        active = false
        raw.reset(x, y)
    }

    /** The armed press became a glide at `(x, y)`: the trail appears along the path so far. */
    fun begin(
        x: Float,
        y: Float,
        timeMs: Long,
    ) {
        if (!armed) raw.reset(x, y) else raw.add(x, y)
        armed = false
        active = true
        val points = raw.points()
        visCount = 0
        for (i in (points.size - MAX_VISUAL_POINTS).coerceAtLeast(0) until points.size) {
            visX[visCount] = points[i].x
            visY[visCount] = points[i].y
            visTime[visCount] = timeMs
            visCount++
        }
    }

    /** Non-destructive snapshot of the in-progress raw trajectory for live candidate preview. */
    fun snapshot(): List<GlidePoint> = if (raw.size < 2) emptyList() else raw.points()

    /** Records a sample of the armed or gliding press; only a glide draws it. */
    fun add(
        x: Float,
        y: Float,
        timeMs: Long,
    ) {
        if (!armed && !active) return
        if (!raw.add(x, y) || !active) return

        val sx = if (visCount > 0) visX[visCount - 1] * 0.26f + x * 0.74f else x
        val sy = if (visCount > 0) visY[visCount - 1] * 0.26f + y * 0.74f else y
        if (visCount == MAX_VISUAL_POINTS) {
            System.arraycopy(visX, 1, visX, 0, MAX_VISUAL_POINTS - 1)
            System.arraycopy(visY, 1, visY, 0, MAX_VISUAL_POINTS - 1)
            System.arraycopy(visTime, 1, visTime, 0, MAX_VISUAL_POINTS - 1)
            visCount = MAX_VISUAL_POINTS - 1
        }
        visX[visCount] = sx
        visY[visCount] = sy
        visTime[visCount] = timeMs
        visCount++
    }

    /** Ends active recording and returns the raw points for decoding; visual tail fades out smoothly. */
    fun finish(): List<GlidePoint> {
        active = false
        armed = false
        val points = snapshot()
        raw.clear()
        return points
    }

    fun cancel() {
        active = false
        armed = false
        raw.clear()
        visCount = 0
        lastBounds.setEmpty()
    }

    /**
     * Draws the tapered comet ribbon into [canvas] and unions its dirty bounds into [dirtyOut].
     * Returns true while points remain visible and another animation frame should be scheduled.
     */
    fun draw(
        canvas: Canvas,
        accentColor: Int,
        nowMs: Long,
        dirtyOut: Rect,
    ): Boolean {
        if (visCount == 0) {
            if (!lastBounds.isEmpty) {
                dirtyOut.union(lastBounds)
                lastBounds.setEmpty()
            }
            return false
        }
        // Always include the previous frame's bounds so shrinking tails never leave ghost pixels.
        if (!lastBounds.isEmpty) dirtyOut.union(lastBounds)
        // Prune expired points from the tail.
        val lifetime = if (active) TRAIL_ACTIVE_LIFETIME_MS else TRAIL_FADE_LIFETIME_MS
        var firstAlive = 0
        while (firstAlive < visCount && nowMs - visTime[firstAlive] > lifetime) {
            firstAlive++
        }
        if (firstAlive > 0) {
            val remaining = visCount - firstAlive
            if (remaining <= 0) {
                visCount = 0
                lastBounds.setEmpty()
                return false
            }
            System.arraycopy(visX, firstAlive, visX, 0, remaining)
            System.arraycopy(visY, firstAlive, visY, 0, remaining)
            System.arraycopy(visTime, firstAlive, visTime, 0, remaining)
            visCount = remaining
        }
        if (visCount < 2) return active

        val maxCorePx = CORE_MAX_WIDTH_DP * density
        val minCorePx = CORE_MIN_WIDTH_DP * density
        val rgb = accentColor and 0x00FFFFFF

        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY

        val n = visCount
        for (i in 1 until n) {
            val ageMs = (nowMs - visTime[i]).coerceAtLeast(0L)
            val timeLife = (1f - ageMs.toFloat() / lifetime).coerceIn(0f, 1f)
            val posRatio = i.toFloat() / (n - 1).coerceAtLeast(1)
            // Taper both by trail position (comet tail) and time decay.
            val t = (timeLife * (0.28f + 0.72f * posRatio)).coerceIn(0f, 1f)
            val coreWidth = minCorePx + (maxCorePx - minCorePx) * t
            val glowWidth = coreWidth * 2.15f
            val coreAlpha = (220f * t * t).toInt().coerceIn(0, 225)
            val glowAlpha = (54f * t * t).toInt().coerceIn(0, 64)
            if (coreAlpha <= 2) continue

            val p0x = if (i == 1) visX[0] else (visX[i - 2] + visX[i - 1]) * 0.5f
            val p0y = if (i == 1) visY[0] else (visY[i - 2] + visY[i - 1]) * 0.5f
            val cx = visX[i - 1]
            val cy = visY[i - 1]
            val p1x = if (i == n - 1) visX[i] else (visX[i - 1] + visX[i]) * 0.5f
            val p1y = if (i == n - 1) visY[i] else (visY[i - 1] + visY[i]) * 0.5f

            segPath.rewind()
            segPath.moveTo(p0x, p0y)
            segPath.quadTo(cx, cy, p1x, p1y)

            glowPaint.color = (glowAlpha shl 24) or rgb
            glowPaint.strokeWidth = glowWidth
            canvas.drawPath(segPath, glowPaint)

            corePaint.color = (coreAlpha shl 24) or rgb
            corePaint.strokeWidth = coreWidth
            canvas.drawPath(segPath, corePaint)

            minX = min(minX, min(p0x, min(cx, p1x)))
            minY = min(minY, min(p0y, min(cy, p1y)))
            maxX = max(maxX, max(p0x, max(cx, p1x)))
            maxY = max(maxY, max(p0y, max(cy, p1y)))
        }

        if (minX <= maxX) {
            val pad = (maxCorePx * 2.5f).toInt() + 4
            lastBounds.set(minX.toInt() - pad, minY.toInt() - pad, maxX.toInt() + pad, maxY.toInt() + pad)
            dirtyOut.union(lastBounds)
        } else {
            lastBounds.setEmpty()
        }
        return true
    }

    companion object {
        private const val MAX_VISUAL_POINTS = 48
        private const val MIN_SAMPLE_DIST_DP = 2f
        private const val TRAIL_ACTIVE_LIFETIME_MS = 230L
        private const val TRAIL_FADE_LIFETIME_MS = 175L
        private const val CORE_MIN_WIDTH_DP = 1.6f
        private const val CORE_MAX_WIDTH_DP = 6.8f
    }
}
