package app.songyan.ime.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CandidatePillBoundsTest {
    private data class Rect(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
    }

    private fun pill(
        boxWidthDp: Float = 80f,
        boxHeightDp: Float = 48f,
        dropDp: Float = BarContentBox.DROP_DP,
        density: Float = 3f,
        chipGapDp: Float = 8f,
        chipPaddingDp: Float = 10f,
        textSizeDp: Float = 18f,
        fontHeightDp: Float = textSizeDp * 1.18f,
    ): Rect {
        lateinit var result: Rect
        CandidatePillBounds.compute(
            boxLeft = 0f,
            boxTop = 0f,
            boxRight = boxWidthDp * density,
            boxBottom = boxHeightDp * density,
            dropPx = dropDp * density,
            density = density,
            chipGapPx = chipGapDp * density,
            chipPaddingPx = chipPaddingDp * density,
            textSizePx = textSizeDp * density,
            fontHeightPx = fontHeightDp * density,
        ) { left, top, right, bottom ->
            result = Rect(left / density, top / density, right / density, bottom / density)
        }
        return result
    }

    @Test
    fun normalTextKeepsTheClassicInsetAndPadding() {
        val r = pill(boxWidthDp = 80f, boxHeightDp = 48f, chipPaddingDp = 10f, textSizeDp = 18f)
        assertEquals(4f, r.left, 0.01f)
        assertEquals(76f, r.right, 0.01f)
        assertEquals(8f, r.top, 0.01f)
        assertEquals(46f, r.bottom, 0.01f)
        assertEquals(38f, r.height, 0.01f)
    }

    @Test
    fun extraLargeTextExpandsTheCapsuleVerticallyInsteadOfClippingBehindTheFont() {
        // 17 sp x 1.3 (extra large) x 1.3 (system font scale) = 28.73 dp on a 40 dp bar:
        // a fixed 5 dp inset only left 30 dp while font metrics are ~33.9 dp tall.
        val fontHeight = 28.73f * 1.18f
        val r = pill(boxHeightDp = 40f, chipPaddingDp = 7f, textSizeDp = 28.73f, fontHeightDp = fontHeight)
        assertTrue("capsule height ${r.height} must enclose font height $fontHeight", r.height >= fontHeight)
        assertTrue("capsule top ${r.top} stays inside box", r.top >= CandidatePillBounds.MIN_OUTER_Y_DP - 0.01f)
        assertTrue(
            "capsule bottom ${r.bottom} stays inside box",
            r.bottom <= 40f - CandidatePillBounds.MIN_OUTER_Y_DP + 0.01f,
        )
    }

    @Test
    fun toppedUpLargeFontRowStillEnclosesTheFontWithBreathingRoom() {
        // 30 sp text tops a 40 dp bar up to 41 dp (effectiveHeight); a fixed 5 dp inset gave 31 dp.
        val fontHeight = 30f * 1.18f
        val r = pill(boxHeightDp = 41f, chipPaddingDp = 10f, textSizeDp = 30f, fontHeightDp = fontHeight)
        assertTrue("capsule height ${r.height} must enclose font height $fontHeight", r.height >= fontHeight)
        assertTrue("capsule bottom ${r.bottom} must not overflow box", r.bottom <= 40f + 0.01f)
    }

    @Test
    fun extraLargeTextAndNarrowCellPaddingPreserveHorizontalBreathingRoom() {
        // Built-in skins use 7 dp cellPaddingX; a fixed 4 dp inset left only 3 dp per side.
        val textWidth = 60f
        val builtIn =
            pill(
                boxWidthDp = textWidth + 14f,
                boxHeightDp = 40f,
                chipPaddingDp = 7f,
                textSizeDp = 23.4f,
            )
        val sidePad = (builtIn.width - textWidth) / 2f
        assertTrue("horizontal padding $sidePad should stay at least 6 dp", sidePad >= 6f - 0.01f)

        // Minimum slider cellPaddingX = 4 dp must not drop to 0 dp inside the capsule.
        val narrow =
            pill(
                boxWidthDp = textWidth + 8f,
                boxHeightDp = 40f,
                chipPaddingDp = 4f,
                textSizeDp = 23.4f,
            )
        assertEquals(0f, narrow.left, 0.01f)
        assertEquals(textWidth + 8f, narrow.right, 0.01f)
    }
}
