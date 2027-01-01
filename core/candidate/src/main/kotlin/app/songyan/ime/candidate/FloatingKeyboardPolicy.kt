package app.songyan.ime.candidate

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Saved floating keyboard position and width (dp). Height uses the shared key-height setting. */
data class FloatingGeometry(
    val xDp: Float,
    val yDp: Float,
    val widthDp: Float,
)

/** Saved floating geometries for portrait and landscape orientations. */
data class FloatingPositions(
    val portrait: FloatingGeometry? = null,
    val landscape: FloatingGeometry? = null,
) {
    fun get(landscape: Boolean): FloatingGeometry? = if (landscape) this.landscape else portrait

    fun with(
        landscape: Boolean,
        geometry: FloatingGeometry,
    ): FloatingPositions = if (landscape) copy(landscape = geometry) else copy(portrait = geometry)
}

/** Safe inset margins inside the IME window (dp), accounting for system bars and display cutouts. */
data class FloatingSafeArea(
    val leftDp: Float = 0f,
    val topDp: Float = 0f,
    val rightDp: Float = 0f,
    val bottomDp: Float = 0f,
)

/** Pure layout, clamping, width-resize, snap-to-dock, and serialization rules for the floating keyboard. */
object FloatingKeyboardPolicy {
    const val MIN_WIDTH_DP = 280f
    const val MAX_WIDTH_FRACTION = 0.90f
    const val SNAP_DOCK_ZONE_DP = 20f

    fun clampWidthDp(
        widthDp: Float,
        displayWidthDp: Float,
    ): Float {
        if (displayWidthDp <= 0f) return MIN_WIDTH_DP
        val minW = min(MIN_WIDTH_DP, displayWidthDp)
        return widthDp.coerceIn(minW, max(minW, displayWidthDp * MAX_WIDTH_FRACTION))
    }

    fun defaultGeometry(
        displayWidthDp: Float,
        displayHeightDp: Float,
        cardHeightDp: Float,
        safeArea: FloatingSafeArea = FloatingSafeArea(),
    ): FloatingGeometry {
        val wide = displayWidthDp >= 840f
        val widthDp =
            clampWidthDp(
                if (wide) min(560f, displayWidthDp * 0.50f) else min(420f, displayWidthDp * 0.85f),
                displayWidthDp,
            )
        val availRight = (displayWidthDp - safeArea.rightDp).coerceAtLeast(safeArea.leftDp)
        val xDp =
            if (wide) {
                availRight - widthDp - 24f
            } else {
                safeArea.leftDp +
                    (availRight - safeArea.leftDp - widthDp) / 2f
            }
        val yDp = displayHeightDp - safeArea.bottomDp - cardHeightDp - 32f
        return clampGeometry(
            FloatingGeometry(xDp, yDp, widthDp),
            displayWidthDp,
            displayHeightDp,
            cardHeightDp,
            safeArea,
        )
    }

    fun clampGeometry(
        geometry: FloatingGeometry,
        displayWidthDp: Float,
        displayHeightDp: Float,
        cardHeightDp: Float,
        safeArea: FloatingSafeArea = FloatingSafeArea(),
    ): FloatingGeometry {
        val safeW = (displayWidthDp - safeArea.leftDp - safeArea.rightDp).coerceAtLeast(0f)
        val w = clampWidthDp(geometry.widthDp, displayWidthDp).let { if (safeW > 0f) min(it, safeW) else it }
        val maxX = (displayWidthDp - safeArea.rightDp - w).coerceAtLeast(safeArea.leftDp)
        val maxY = (displayHeightDp - safeArea.bottomDp - cardHeightDp).coerceAtLeast(safeArea.topDp)
        return FloatingGeometry(
            geometry.xDp.coerceIn(safeArea.leftDp, maxX),
            geometry.yDp.coerceIn(safeArea.topDp, maxY),
            w,
        )
    }

    fun resizeGeometry(
        start: FloatingGeometry,
        deltaXDp: Float,
        isRtl: Boolean,
        displayWidthDp: Float,
        displayHeightDp: Float,
        cardHeightDp: Float,
        safeArea: FloatingSafeArea = FloatingSafeArea(),
    ): FloatingGeometry {
        val safeW = (displayWidthDp - safeArea.leftDp - safeArea.rightDp).coerceAtLeast(0f)
        val requestedWidthDp = if (isRtl) start.widthDp - deltaXDp else start.widthDp + deltaXDp
        val clampedWidthDp =
            clampWidthDp(requestedWidthDp, displayWidthDp).let { if (safeW > 0f) min(it, safeW) else it }
        val xDp = if (isRtl) start.xDp + (start.widthDp - clampedWidthDp) else start.xDp
        return clampGeometry(
            start.copy(xDp = xDp, widthDp = clampedWidthDp),
            displayWidthDp,
            displayHeightDp,
            cardHeightDp,
            safeArea,
        )
    }

    fun shouldDock(
        unclampedBottomDp: Float,
        displayHeightDp: Float,
        bottomInsetDp: Float,
    ): Boolean = unclampedBottomDp >= displayHeightDp - bottomInsetDp - SNAP_DOCK_ZONE_DP

    fun encode(positions: FloatingPositions): String =
        buildList {
            positions.portrait?.let { add("p:${fmt(it.xDp)},${fmt(it.yDp)},${fmt(it.widthDp)}") }
            positions.landscape?.let { add("l:${fmt(it.xDp)},${fmt(it.yDp)},${fmt(it.widthDp)}") }
        }.joinToString(";")

    fun decode(wire: String?): FloatingPositions {
        if (wire.isNullOrBlank()) return FloatingPositions()
        var portrait: FloatingGeometry? = null
        var landscape: FloatingGeometry? = null
        for (entry in wire.split(';')) {
            val t = entry.trim()
            val key = t.substringBefore(':', "")
            if (key != "p" && key != "l") continue
            val f = t.substringAfter(':', "").split(',')
            if (f.size != 3) continue
            val x = f[0].toFloatOrNull()?.takeIf(Float::isFinite) ?: continue
            val y = f[1].toFloatOrNull()?.takeIf(Float::isFinite) ?: continue
            val w = f[2].toFloatOrNull()?.takeIf { it.isFinite() && it > 0f } ?: continue
            if (key == "p") portrait = FloatingGeometry(x, y, w) else landscape = FloatingGeometry(x, y, w)
        }
        return FloatingPositions(portrait, landscape)
    }

    private fun fmt(v: Float): String {
        val r = (v * 10f).roundToInt() / 10f
        return if (abs(r - r.toInt()) < 0.05f) r.toInt().toString() else r.toString()
    }
}
