package app.songyan.ime.keyboard.glide

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * SHARK2-style geometric path resampling and Location + Shape channel scoring.
 *
 * Every gesture and every candidate word template is resampled into [SAMPLE_COUNT] arc-length
 * equidistant points in key-width-normalized coordinates. Fusing the Location channel (absolute
 * proximity to keys) with the Shape channel (scale- and translation-normalized geometry) makes
 * decoding tolerant to both shifted thumbs and fast rounded corners.
 */
object GlideGeometry {
    const val SAMPLE_COUNT: Int = 24

    /** Number of glide-eligible keys: ASCII `a`..`z` (0..25) plus `;` (26, for MSPY `ing`). */
    const val KEY_COUNT: Int = 27

    fun keyIndex(ch: Char): Int {
        val c = ch.lowercaseChar()
        return when {
            c in 'a'..'z' -> c - 'a'
            c == ';' -> 26
            else -> -1
        }
    }

    /** Precomputed keyboard map for O(1) key lookup and unit normalization. */
    class KeyMap(
        keys: List<GlideKeyCenter>,
    ) {
        private val centers = arrayOfNulls<GlideKeyCenter>(KEY_COUNT)
        val keyWidth: Float
        val keyHeight: Float
        val allKeys: List<GlideKeyCenter>

        init {
            var sumW = 0f
            var sumH = 0f
            val list = ArrayList<GlideKeyCenter>(KEY_COUNT)
            for (k in keys) {
                val c = k.ch.lowercaseChar()
                val idx = keyIndex(c)
                if (idx >= 0) {
                    val norm = k.copy(ch = c)
                    centers[idx] = norm
                    list.add(norm)
                    sumW += k.width
                    sumH += k.height
                }
            }
            allKeys = list
            keyWidth = if (list.isNotEmpty()) (sumW / list.size).coerceAtLeast(1f) else 1f
            keyHeight = if (list.isNotEmpty()) (sumH / list.size).coerceAtLeast(1f) else 1f
        }

        operator fun get(ch: Char): GlideKeyCenter? {
            val idx = keyIndex(ch)
            return if (idx in 0 until KEY_COUNT) centers[idx] else null
        }

        internal fun centerAt(index: Int): GlideKeyCenter? = if (index in 0 until KEY_COUNT) centers[index] else null

        /**
         * Returns keys within [maxDistKeys] key-widths of `(x, y)`, closest first.
         *
         * Counts up to [limit] distinct physical key positions so multi-letter layouts (14-key,
         * 18-key, 9-key) keep all letters sharing each nearby physical key without truncating.
         */
        fun nearbyKeys(
            x: Float,
            y: Float,
            maxDistKeys: Float = 1.45f,
            limit: Int = 5,
        ): List<Pair<Char, Float>> {
            val hits = ArrayList<Pair<GlideKeyCenter, Float>>(12)
            for (k in allKeys) {
                val dx = (x - k.x) / keyWidth
                val dy = (y - k.y) / keyHeight
                val d = hypot(dx, dy)
                if (d <= maxDistKeys) hits.add(k to d)
            }
            hits.sortBy { it.second }
            val result = ArrayList<Pair<Char, Float>>(limit * 2)
            var distinctPositions = 0
            var lastX = Float.NaN
            var lastY = Float.NaN
            for ((k, d) in hits) {
                val samePos =
                    !lastX.isNaN() &&
                        kotlin.math.abs(k.x - lastX) <= keyWidth * 0.05f &&
                        kotlin.math.abs(k.y - lastY) <= keyHeight * 0.05f
                if (!samePos) {
                    if (distinctPositions >= limit) break
                    distinctPositions++
                    lastX = k.x
                    lastY = k.y
                }
                result.add(k.ch to d)
            }
            return result
        }

        /** Normalized distance in key units between point `(x, y)` and key [ch]. */
        fun keyDistance(
            x: Float,
            y: Float,
            ch: Char,
        ): Float {
            val k = get(ch) ?: return 10f
            return hypot((x - k.x) / keyWidth, (y - k.y) / keyHeight)
        }

        /**
         * Whether `(x, y)` lies inside or on the immediate border of any letter key, excluding
         * surrounding non-letter surfaces such as Space, Return, Delete, and the candidate bar.
         */
        fun isInsideLetterArea(
            x: Float,
            y: Float,
            maxDistKeys: Float = LETTER_AREA_RADIUS,
        ): Boolean {
            for (k in allKeys) {
                val w = max(k.width, keyWidth)
                val h = max(k.height, keyHeight)
                if (hypot((x - k.x) / w, (y - k.y) / h) <= maxDistKeys) return true
            }
            return false
        }
    }

    /** Resampled gesture in both Location space (key units) and Shape space (unit-scaled, centered). */
    class ResampledPath(
        val locX: FloatArray,
        val locY: FloatArray,
        val shapeX: FloatArray,
        val shapeY: FloatArray,
        val totalLengthKeys: Float,
        val rawStartX: Float,
        val rawStartY: Float,
        val rawEndX: Float,
        val rawEndY: Float,
    )

    /** Resamples raw pixel points into [SAMPLE_COUNT] equidistant points in key-unit coordinates. */
    fun resample(
        points: List<GlidePoint>,
        keyMap: KeyMap,
    ): ResampledPath? {
        if (points.size < 2 || keyMap.allKeys.isEmpty()) return null
        val n = points.size
        val xs = FloatArray(n)
        val ys = FloatArray(n)
        for (i in 0 until n) {
            xs[i] = points[i].x / keyMap.keyWidth
            ys[i] = points[i].y / keyMap.keyHeight
        }
        val locX = FloatArray(SAMPLE_COUNT)
        val locY = FloatArray(SAMPLE_COUNT)
        val totalLen = resamplePolyline(xs, ys, n, locX, locY)
        val shapeX = FloatArray(SAMPLE_COUNT)
        val shapeY = FloatArray(SAMPLE_COUNT)
        normalizeShape(locX, locY, shapeX, shapeY)
        return ResampledPath(
            locX = locX,
            locY = locY,
            shapeX = shapeX,
            shapeY = shapeY,
            totalLengthKeys = totalLen,
            rawStartX = points.first().x,
            rawStartY = points.first().y,
            rawEndX = points.last().x,
            rawEndY = points.last().y,
        )
    }

    /**
     * Collapses adjacent duplicate letters (`hello` -> `helo`) and builds the ideal resampled
     * template through key centers, reusing caller scratch arrays to keep decoding allocation-free.
     */
    fun buildWordTemplate(
        word: String,
        keyMap: KeyMap,
        tmpRawX: FloatArray,
        tmpRawY: FloatArray,
        outLocX: FloatArray,
        outLocY: FloatArray,
        outShapeX: FloatArray,
        outShapeY: FloatArray,
    ): Float {
        var count = 0
        var prev = '\u0000'
        for (i in 0 until word.length) {
            val ch = word[i].lowercaseChar()
            if (keyIndex(ch) < 0) continue
            if (ch == prev) continue
            val k = keyMap[ch] ?: return -1f
            if (count < tmpRawX.size) {
                tmpRawX[count] = k.x / keyMap.keyWidth
                tmpRawY[count] = k.y / keyMap.keyHeight
                count++
            }
            prev = ch
        }
        if (count == 0) return -1f
        val len = resamplePolyline(tmpRawX, tmpRawY, count, outLocX, outLocY)
        normalizeShape(outLocX, outLocY, outShapeX, outShapeY)
        return len
    }

    /**
     * Computes geometric cost (lower is better) between a user [path] and a candidate template.
     *
     * Combines:
     * - Weighted Location distance (with 1.8x anchor weight on start and end points),
     * - Shape distance (translation- and scale-invariant),
     * - Path-length ratio penalty (prevents short 2-key gestures matching sprawling multi-row words).
     */
    fun templateCost(
        path: ResampledPath,
        tplLocX: FloatArray,
        tplLocY: FloatArray,
        tplShapeX: FloatArray,
        tplShapeY: FloatArray,
        tplLengthKeys: Float,
    ): Float = templateCost(path, tplLocX, tplLocY, tplShapeX, tplShapeY, tplLengthKeys, offset = 0)

    /**
     * Allocation-free overload of [templateCost] reading a [SAMPLE_COUNT]-point template slice
     * starting at [offset] in flat packed template buffers.
     */
    fun templateCost(
        path: ResampledPath,
        tplLocX: FloatArray,
        tplLocY: FloatArray,
        tplShapeX: FloatArray,
        tplShapeY: FloatArray,
        tplLengthKeys: Float,
        offset: Int,
    ): Float {
        var locSum = 0f
        var locWeightSum = 0f
        var shapeSum = 0f
        for (i in 0 until SAMPLE_COUNT) {
            val idx = offset + i
            val ldx = path.locX[i] - tplLocX[idx]
            val ldy = path.locY[i] - tplLocY[idx]
            val lDist = hypot(ldx, ldy)
            val w =
                when {
                    i == 0 || i == SAMPLE_COUNT - 1 -> 1.8f
                    i == 1 || i == SAMPLE_COUNT - 2 -> 1.35f
                    else -> 1.0f
                }
            locSum += lDist * w
            locWeightSum += w

            val sdx = path.shapeX[i] - tplShapeX[idx]
            val sdy = path.shapeY[i] - tplShapeY[idx]
            shapeSum += hypot(sdx, sdy)
        }
        val meanLoc = locSum / locWeightSum
        val meanShape = shapeSum / SAMPLE_COUNT
        val lenRatio =
            if (tplLengthKeys > 0.25f && path.totalLengthKeys > 0.25f) {
                val big = max(tplLengthKeys, path.totalLengthKeys)
                val small = min(tplLengthKeys, path.totalLengthKeys)
                (big / small - 1f).coerceAtMost(4.5f)
            } else {
                0f
            }
        return meanLoc * 0.90f + meanShape * 0.85f + lenRatio * 0.22f
    }

    /** How a decoder weighs a template's end-key distance and its frequency prior. */
    class Weights(
        /** Multiplies the distance between the gesture's ends and the code's first and last keys. */
        val anchor: Float,
        /** Multiplies the code's log frequency. */
        val frequency: Float,
        /** Templates whose geometric cost (anchor included) exceeds this are rejected. */
        val maxCost: Float,
    )

    /**
     * One gesture prepared for template scoring: the resampled path, the keys near its two ends, and
     * scratch buffers reused across every candidate so the scoring loop does not allocate. Not
     * thread-safe; each decode prepares its own.
     */
    class Gesture private constructor(
        val keyMap: KeyMap,
        val path: ResampledPath,
        val startKeys: List<Pair<Char, Float>>,
        val endKeys: List<Pair<Char, Float>>,
    ) {
        private val tmpRawX = FloatArray(32)
        private val tmpRawY = FloatArray(32)
        private val tplLocX = FloatArray(SAMPLE_COUNT)
        private val tplLocY = FloatArray(SAMPLE_COUNT)
        private val tplShapeX = FloatArray(SAMPLE_COUNT)
        private val tplShapeY = FloatArray(SAMPLE_COUNT)

        /**
         * Score of [code] (higher is better), or NaN when it has no template on this keyboard or
         * costs more than [Weights.maxCost]. A single-key template only counts when
         * [allowPointTemplate] is set.
         */
        fun score(
            code: String,
            logFreq: Float,
            startDist: Float,
            endDist: Float,
            weights: Weights,
            allowPointTemplate: Boolean = false,
        ): Float {
            val tplLen = buildWordTemplate(code, keyMap, tmpRawX, tmpRawY, tplLocX, tplLocY, tplShapeX, tplShapeY)
            return scoreTemplate(
                tplLocX = tplLocX,
                tplLocY = tplLocY,
                tplShapeX = tplShapeX,
                tplShapeY = tplShapeY,
                tplLengthKeys = tplLen,
                offset = 0,
                logFreq = logFreq,
                startDist = startDist,
                endDist = endDist,
                weights = weights,
                allowPointTemplate = allowPointTemplate,
            )
        }

        /**
         * Allocation-free scoring of a precomputed template slice at [offset] in packed arrays
         * (higher is better), or NaN when the template is invalid on this keyboard or costs more
         * than [Weights.maxCost]. Preserves [allowPointTemplate], [weights], and [Weights.maxCost]
         * rules identically to [score].
         */
        fun scoreTemplate(
            tplLocX: FloatArray,
            tplLocY: FloatArray,
            tplShapeX: FloatArray,
            tplShapeY: FloatArray,
            tplLengthKeys: Float,
            offset: Int,
            logFreq: Float,
            startDist: Float,
            endDist: Float,
            weights: Weights,
            allowPointTemplate: Boolean = false,
        ): Float {
            if (tplLengthKeys < 0f || (tplLengthKeys <= 0f && !allowPointTemplate)) return Float.NaN
            val geomCost = templateCost(path, tplLocX, tplLocY, tplShapeX, tplShapeY, tplLengthKeys, offset)
            val totalGeom = geomCost + (startDist + endDist) * weights.anchor
            if (totalGeom > weights.maxCost) return Float.NaN
            return -totalGeom + logFreq * weights.frequency
        }

        companion object {
            /** Null when the gesture is too short or no key lies near either end. */
            fun prepare(
                points: List<GlidePoint>,
                keyCenters: List<GlideKeyCenter>,
            ): Gesture? {
                if (points.size < 2 || keyCenters.isEmpty()) return null
                val keyMap = KeyMap(keyCenters)
                val effectivePoints = trimTrailingOvershoot(points, keyMap)
                val trimmed = effectivePoints.size < points.size
                val path = resample(effectivePoints, keyMap) ?: return null
                val startKeys = keyMap.nearbyKeys(path.rawStartX, path.rawStartY, maxDistKeys = END_KEY_RADIUS)
                val endRadius = if (trimmed) OVERSHOOT_END_KEY_RADIUS else END_KEY_RADIUS
                val endKeys = keyMap.nearbyKeys(path.rawEndX, path.rawEndY, maxDistKeys = endRadius)
                if (startKeys.isEmpty() || endKeys.isEmpty()) return null
                return Gesture(keyMap, path, startKeys, endKeys)
            }

            private const val END_KEY_RADIUS = 1.60f
            private const val OVERSHOOT_END_KEY_RADIUS = 1.85f
        }
    }

    /**
     * Drops trailing points recorded after a fast swipe leaves the letter grid (e.g. momentum
     * carrying the thumb past `n`/`m` onto Return, Space, or the screen edge), so the overshoot
     * tail neither warps the trajectory nor pushes the release point outside [Gesture]'s end-key
     * radius. Returns [points] unchanged when the stroke already ends inside the letter area.
     */
    internal fun trimTrailingOvershoot(
        points: List<GlidePoint>,
        keyMap: KeyMap,
    ): List<GlidePoint> {
        if (points.size < 2 || keyMap.allKeys.isEmpty()) return points
        val last = points.last()
        if (keyMap.isInsideLetterArea(last.x, last.y)) return points
        var lastInside = -1
        for (i in points.lastIndex - 1 downTo 0) {
            if (keyMap.isInsideLetterArea(points[i].x, points[i].y)) {
                lastInside = i
                break
            }
        }
        if (lastInside < 0) return points
        if (lastInside >= 1) return points.subList(0, lastInside + 1)
        // A sparse two-point jump that left the letter area right after the start: keep the
        // farthest point along the exit segment still inside the letter area if any.
        val a = points[0]
        val b = points[1]
        for (step in 3 downTo 1) {
            val t = step * 0.25f
            val mx = a.x + (b.x - a.x) * t
            val my = a.y + (b.y - a.y) * t
            if (keyMap.isInsideLetterArea(mx, my)) {
                return listOf(a, GlidePoint(mx, my))
            }
        }
        return points.subList(0, 2)
    }

    /**
     * Normalized radius around any letter key considered part of the letter grid: covers the full
     * key box (`hypot(0.5, 0.5) = 0.707`) plus a small outer margin while excluding surrounding
     * function keys (`Space`, `Return`, `Delete`, candidate bar at >= 1.0).
     */
    private const val LETTER_AREA_RADIUS = 0.78f

    /** Resamples an N-point polyline into [SAMPLE_COUNT] equidistant points, returning total arc length. */
    internal fun resamplePolyline(
        xs: FloatArray,
        ys: FloatArray,
        n: Int,
        outX: FloatArray,
        outY: FloatArray,
    ): Float {
        if (n == 1) {
            for (i in 0 until SAMPLE_COUNT) {
                outX[i] = xs[0]
                outY[i] = ys[0]
            }
            return 0f
        }
        var total = 0f
        for (i in 1 until n) {
            total += hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
        }
        if (total < 1e-4f) {
            for (i in 0 until SAMPLE_COUNT) {
                outX[i] = xs[0]
                outY[i] = ys[0]
            }
            return 0f
        }
        val step = total / (SAMPLE_COUNT - 1)
        outX[0] = xs[0]
        outY[0] = ys[0]
        var outIdx = 1
        var accum = 0f
        var prevX = xs[0]
        var prevY = ys[0]
        var i = 1
        while (i < n && outIdx < SAMPLE_COUNT) {
            val curX = xs[i]
            val curY = ys[i]
            val seg = hypot(curX - prevX, curY - prevY)
            if (seg > 1e-6f && accum + seg >= step) {
                val t = (step - accum) / seg
                val nx = prevX + t * (curX - prevX)
                val ny = prevY + t * (curY - prevY)
                outX[outIdx] = nx
                outY[outIdx] = ny
                outIdx++
                prevX = nx
                prevY = ny
                accum = 0f
            } else {
                accum += seg
                prevX = curX
                prevY = curY
                i++
            }
        }
        while (outIdx < SAMPLE_COUNT) {
            outX[outIdx] = xs[n - 1]
            outY[outIdx] = ys[n - 1]
            outIdx++
        }
        return total
    }

    private fun normalizeShape(
        srcX: FloatArray,
        srcY: FloatArray,
        dstX: FloatArray,
        dstY: FloatArray,
    ) {
        var meanX = 0f
        var meanY = 0f
        for (i in 0 until SAMPLE_COUNT) {
            meanX += srcX[i]
            meanY += srcY[i]
        }
        meanX /= SAMPLE_COUNT
        meanY /= SAMPLE_COUNT
        var sumSq = 0f
        for (i in 0 until SAMPLE_COUNT) {
            val dx = srcX[i] - meanX
            val dy = srcY[i] - meanY
            sumSq += dx * dx + dy * dy
        }
        val scale = sqrt(sumSq / SAMPLE_COUNT).coerceAtLeast(0.25f)
        for (i in 0 until SAMPLE_COUNT) {
            dstX[i] = (srcX[i] - meanX) / scale
            dstY[i] = (srcY[i] - meanY) / scale
        }
    }
}
