package app.songyan.ime.candidate

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Saved floating keyboard geometry for a single display width bucket, in density-independent pixels
 * (dp) and key-height percent.
 */
data class FloatingGeometry(
    val xDp: Float,
    val yDp: Float,
    val widthDp: Float,
    val heightPercent: Int = FloatingKeyboardPolicy.DEFAULT_HEIGHT_PERCENT,
)

/** Safe inset margins inside the IME window (dp), accounting for system bars and display cutouts. */
data class FloatingSafeArea(
    val leftDp: Float = 0f,
    val topDp: Float = 0f,
    val rightDp: Float = 0f,
    val bottomDp: Float = 0f,
)

/**
 * Pure layout, clamping, resize, snap-to-dock, and serialization rules for the floating keyboard.
 *
 * Kept free of Android views so every edge case (width clamping, safe-inset clamping, corner
 * resize anchoring, snap zone detection, and per-width persistence) is unit-tested off-device.
 */
object FloatingKeyboardPolicy {
    /** Narrowest usable floating keyboard width (dp), matching `WideSurface.MINIMUM_KEY_AREA_DP`. */
    const val MIN_WIDTH_DP = 280f

    /** Widest floating keyboard width as a fraction of the current display width. */
    const val MAX_WIDTH_FRACTION = 0.90f

    /** Vertical resize range in percent, matching `KeyHeight.MIN_PERCENT..MAX_PERCENT`. */
    const val MIN_HEIGHT_PERCENT = 50
    const val MAX_HEIGHT_PERCENT = 150
    const val DEFAULT_HEIGHT_PERCENT = 100

    /** Dragging vertically by this many dp changes key height by 1%, matching `KeyboardHeightResizeOverlay`. */
    const val DP_PER_HEIGHT_PERCENT = 2.4f

    /** Bottom edge band (dp) above the navigation bar where releasing a drag snaps back to docked mode. */
    const val SNAP_DOCK_ZONE_DP = 56f

    /** Width bucket granularity (dp) for persisting independent coordinates per screen width / orientation. */
    const val WIDTH_BUCKET_STEP_DP = 20

    private const val WIDE_TABLET_WIDTH_DP = 840f
    private const val DEFAULT_PHONE_WIDTH_CAP_DP = 420f
    private const val DEFAULT_TABLET_WIDTH_CAP_DP = 560f
    private const val DEFAULT_EDGE_MARGIN_DP = 24f
    private const val DEFAULT_BOTTOM_MARGIN_DP = 32f
    private const val MAX_STORED_BUCKETS = 16

    /**
     * Quantizes [displayWidthDp] into a stable width bucket so portrait, landscape, folded, and
     * unfolded configurations each retain their own saved floating coordinates.
     */
    fun widthBucketDp(displayWidthDp: Int): Int {
        val positive = max(1, displayWidthDp)
        return ((positive + WIDTH_BUCKET_STEP_DP / 2) / WIDTH_BUCKET_STEP_DP) * WIDTH_BUCKET_STEP_DP
    }

    /** Clamps [widthDp] between [MIN_WIDTH_DP] (or display width on tiny panes) and 90% of [displayWidthDp]. */
    fun clampWidthDp(
        widthDp: Float,
        displayWidthDp: Float,
    ): Float {
        if (!displayWidthDp.isFinite() || displayWidthDp <= 0f) return MIN_WIDTH_DP
        val minWidth = min(MIN_WIDTH_DP, displayWidthDp)
        val maxWidth = max(minWidth, displayWidthDp * MAX_WIDTH_FRACTION)
        val value = if (widthDp.isFinite()) widthDp else minWidth
        return value.coerceIn(minWidth, maxWidth)
    }

    /** Clamps [percent] to [MIN_HEIGHT_PERCENT]..[MAX_HEIGHT_PERCENT]. */
    fun clampHeightPercent(percent: Int): Int = percent.coerceIn(MIN_HEIGHT_PERCENT, MAX_HEIGHT_PERCENT)

    /**
     * Default floating geometry for a display bucket that has no saved entry yet.
     * On wide tablets, places the card in the lower-right area; on phones/narrower screens, centers
     * it horizontally near the bottom.
     */
    fun defaultGeometry(
        displayWidthDp: Float,
        displayHeightDp: Float,
        cardHeightDp: Float,
        safeArea: FloatingSafeArea = FloatingSafeArea(),
    ): FloatingGeometry {
        val targetWidth =
            if (displayWidthDp >= WIDE_TABLET_WIDTH_DP) {
                min(DEFAULT_TABLET_WIDTH_CAP_DP, displayWidthDp * 0.50f)
            } else {
                min(DEFAULT_PHONE_WIDTH_CAP_DP, displayWidthDp * 0.85f)
            }
        val widthDp = clampWidthDp(targetWidth, displayWidthDp)
        val availableLeft = safeArea.leftDp.coerceAtLeast(0f)
        val availableRight = (displayWidthDp - safeArea.rightDp.coerceAtLeast(0f)).coerceAtLeast(availableLeft)
        val xDp =
            if (displayWidthDp >= WIDE_TABLET_WIDTH_DP) {
                availableRight - widthDp - DEFAULT_EDGE_MARGIN_DP
            } else {
                availableLeft + (availableRight - availableLeft - widthDp) / 2f
            }
        val availableBottom = (displayHeightDp - safeArea.bottomDp.coerceAtLeast(0f)).coerceAtLeast(0f)
        val yDp = availableBottom - cardHeightDp.coerceAtLeast(0f) - DEFAULT_BOTTOM_MARGIN_DP
        return clampGeometry(
            FloatingGeometry(xDp = xDp, yDp = yDp, widthDp = widthDp, heightPercent = DEFAULT_HEIGHT_PERCENT),
            displayWidthDp = displayWidthDp,
            displayHeightDp = displayHeightDp,
            cardHeightDp = cardHeightDp,
            safeArea = safeArea,
        )
    }

    /**
     * Clamps [geometry] so the floating card stays completely inside the visible display and cutout
     * safe area.
     */
    fun clampGeometry(
        geometry: FloatingGeometry,
        displayWidthDp: Float,
        displayHeightDp: Float,
        cardHeightDp: Float,
        safeArea: FloatingSafeArea = FloatingSafeArea(),
    ): FloatingGeometry {
        val safeLeft = safeArea.leftDp.coerceAtLeast(0f)
        val safeTop = safeArea.topDp.coerceAtLeast(0f)
        val safeRight = safeArea.rightDp.coerceAtLeast(0f)
        val safeBottom = safeArea.bottomDp.coerceAtLeast(0f)
        val safeWidth = (displayWidthDp - safeLeft - safeRight).coerceAtLeast(0f)
        val widthDp =
            clampWidthDp(geometry.widthDp, displayWidthDp).let { w ->
                if (safeWidth > 0f && w > safeWidth) safeWidth else w
            }
        val maxX = (displayWidthDp - safeRight - widthDp).coerceAtLeast(safeLeft)
        val clampedX = (if (geometry.xDp.isFinite()) geometry.xDp else safeLeft).coerceIn(safeLeft, maxX)
        val effectiveHeight = cardHeightDp.coerceAtLeast(0f)
        val maxY = (displayHeightDp - safeBottom - effectiveHeight).coerceAtLeast(safeTop)
        val clampedY = (if (geometry.yDp.isFinite()) geometry.yDp else safeTop).coerceIn(safeTop, maxY)
        return FloatingGeometry(
            xDp = clampedX,
            yDp = clampedY,
            widthDp = widthDp,
            heightPercent = clampHeightPercent(geometry.heightPercent),
        )
    }

    /**
     * Computes updated geometry during a bottom corner resize drag.
     *
     * - When [fromLeft] is false (bottom-right handle): left edge (`xDp`) stays anchored and
     *   dragging right increases width.
     * - When [fromLeft] is true (bottom-left handle): right edge (`xDp + widthDp`) stays anchored
     *   and dragging left increases width.
     * - Dragging down (`deltaYDp > 0`) increases [FloatingGeometry.heightPercent]; dragging up
     *   decreases it.
     */
    fun applyCornerResize(
        start: FloatingGeometry,
        deltaXDp: Float,
        deltaYDp: Float,
        fromLeft: Boolean,
        displayWidthDp: Float,
        displayHeightDp: Float,
        cardHeightDp: Float,
        safeArea: FloatingSafeArea = FloatingSafeArea(),
    ): FloatingGeometry {
        val rawWidth = if (fromLeft) start.widthDp - deltaXDp else start.widthDp + deltaXDp
        val safeLeft = safeArea.leftDp.coerceAtLeast(0f)
        val safeRight = safeArea.rightDp.coerceAtLeast(0f)
        val safeWidth = (displayWidthDp - safeLeft - safeRight).coerceAtLeast(0f)
        val nextWidth =
            clampWidthDp(rawWidth, displayWidthDp).let { w ->
                if (safeWidth > 0f && w > safeWidth) safeWidth else w
            }
        val nextX =
            if (fromLeft) {
                val anchorRight = start.xDp + start.widthDp
                anchorRight - nextWidth
            } else {
                start.xDp
            }
        val deltaPercent = (deltaYDp / DP_PER_HEIGHT_PERCENT).roundToInt()
        val nextHeightPercent = clampHeightPercent(start.heightPercent + deltaPercent)
        return clampGeometry(
            FloatingGeometry(
                xDp = nextX,
                yDp = start.yDp,
                widthDp = nextWidth,
                heightPercent = nextHeightPercent,
            ),
            displayWidthDp = displayWidthDp,
            displayHeightDp = displayHeightDp,
            cardHeightDp = cardHeightDp,
            safeArea = safeArea,
        )
    }

    /**
     * Returns true when a drag enters the bottom-edge snap-to-dock zone (either the pointer is in
     * the bottom strip above the navigation bar or the card bottom reaches the snap threshold).
     */
    fun isInSnapDockZone(
        pointerYDp: Float,
        displayHeightDp: Float,
        bottomInsetDp: Float,
    ): Boolean {
        if (!pointerYDp.isFinite() || !displayHeightDp.isFinite() || displayHeightDp <= 0f) return false
        val thresholdY = displayHeightDp - bottomInsetDp.coerceAtLeast(0f) - SNAP_DOCK_ZONE_DP
        return pointerYDp >= thresholdY
    }

    /** Encodes a per-width-bucket geometry map into a compact wire string for DataStore persistence. */
    fun encode(entries: Map<Int, FloatingGeometry>): String =
        entries.entries
            .filter { (bucket, g) -> bucket > 0 && g.xDp.isFinite() && g.yDp.isFinite() && g.widthDp.isFinite() }
            .sortedBy { it.key }
            .takeLast(MAX_STORED_BUCKETS)
            .joinToString(";") { (bucket, g) ->
                "$bucket:${formatDp(
                    g.xDp,
                )},${formatDp(g.yDp)},${formatDp(g.widthDp)},${clampHeightPercent(g.heightPercent)}"
            }

    /** Decodes a wire string produced by [encode], skipping any malformed records safely. */
    fun decode(wire: String?): Map<Int, FloatingGeometry> {
        if (wire.isNullOrBlank()) return emptyMap()
        val result = LinkedHashMap<Int, FloatingGeometry>()
        for (entry in wire.split(';')) {
            val trimmed = entry.trim()
            if (trimmed.isEmpty()) continue
            val colon = trimmed.indexOf(':')
            if (colon <= 0 || colon == trimmed.lastIndex) continue
            val bucket = trimmed.substring(0, colon).toIntOrNull()?.takeIf { it > 0 } ?: continue
            val fields = trimmed.substring(colon + 1).split(',')
            if (fields.size != 4) continue
            val xDp = fields[0].toFloatOrNull()?.takeIf { it.isFinite() } ?: continue
            val yDp = fields[1].toFloatOrNull()?.takeIf { it.isFinite() } ?: continue
            val widthDp = fields[2].toFloatOrNull()?.takeIf { it.isFinite() && it > 0f } ?: continue
            val heightPercent = fields[3].toIntOrNull() ?: continue
            result[bucket] =
                FloatingGeometry(
                    xDp = xDp,
                    yDp = yDp,
                    widthDp = widthDp,
                    heightPercent = clampHeightPercent(heightPercent),
                )
        }
        return result
    }

    private fun formatDp(value: Float): String {
        val rounded = (value * 10f).roundToInt() / 10f
        return if (abs(rounded - rounded.toInt()) < 0.05f) {
            rounded.toInt().toString()
        } else {
            rounded.toString()
        }
    }
}
