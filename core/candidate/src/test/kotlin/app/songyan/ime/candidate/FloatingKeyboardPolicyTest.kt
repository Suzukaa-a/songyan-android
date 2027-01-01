package app.songyan.ime.candidate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingKeyboardPolicyTest {
    @Test
    fun `width clamping enforces 280dp minimum and 90 percent maximum`() {
        assertEquals(280f, FloatingKeyboardPolicy.clampWidthDp(180f, 411f), 0.01f)
        assertEquals(411f * 0.90f, FloatingKeyboardPolicy.clampWidthDp(500f, 411f), 0.01f)
        assertEquals(340f, FloatingKeyboardPolicy.clampWidthDp(340f, 411f), 0.01f)
        assertEquals(240f, FloatingKeyboardPolicy.clampWidthDp(300f, 240f), 0.01f)
    }

    @Test
    fun `default geometry centers on phones and places lower right on wide tablets`() {
        val safe = FloatingSafeArea(leftDp = 0f, topDp = 24f, rightDp = 0f, bottomDp = 16f)
        val phone = FloatingKeyboardPolicy.defaultGeometry(411f, 891f, 300f, safe)
        assertEquals(411f * 0.85f, phone.widthDp, 0.5f)
        assertEquals((411f - phone.widthDp) / 2f, phone.xDp, 0.5f)
        assertEquals(891f - 16f - 300f - 32f, phone.yDp, 0.5f)

        val tablet = FloatingKeyboardPolicy.defaultGeometry(1280f, 800f, 320f, safe)
        assertEquals(560f, tablet.widthDp, 0.5f)
        assertEquals(1280f - 560f - 24f, tablet.xDp, 0.5f)
        assertEquals(800f - 16f - 320f - 32f, tablet.yDp, 0.5f)
    }

    @Test
    fun `clamp geometry keeps card inside display and cutout safe area`() {
        val safe = FloatingSafeArea(leftDp = 32f, topDp = 40f, rightDp = 16f, bottomDp = 48f)
        val clampedTopLeft =
            FloatingKeyboardPolicy.clampGeometry(
                FloatingGeometry(xDp = -50f, yDp = -20f, widthDp = 320f),
                displayWidthDp = 411f,
                displayHeightDp = 891f,
                cardHeightDp = 300f,
                safeArea = safe,
            )
        assertEquals(32f, clampedTopLeft.xDp, 0.01f)
        assertEquals(40f, clampedTopLeft.yDp, 0.01f)

        val clampedBottomRight =
            FloatingKeyboardPolicy.clampGeometry(
                FloatingGeometry(xDp = 999f, yDp = 999f, widthDp = 320f),
                displayWidthDp = 411f,
                displayHeightDp = 891f,
                cardHeightDp = 300f,
                safeArea = safe,
            )
        assertEquals(411f - 16f - 320f, clampedBottomRight.xDp, 0.01f)
        assertEquals(891f - 48f - 300f, clampedBottomRight.yDp, 0.01f)
    }

    @Test
    fun `resize width anchors left edge in LTR and right edge in RTL while clamping to bounds`() {
        val start = FloatingGeometry(xDp = 40f, yDp = 300f, widthDp = 320f)
        val ltrWider =
            FloatingKeyboardPolicy.resizeGeometry(
                start = start,
                deltaXDp = 60f,
                isRtl = false,
                displayWidthDp = 800f,
                displayHeightDp = 1200f,
                cardHeightDp = 300f,
            )
        assertEquals(40f, ltrWider.xDp, 0.01f)
        assertEquals(380f, ltrWider.widthDp, 0.01f)

        val ltrNarrower =
            FloatingKeyboardPolicy.resizeGeometry(
                start = start,
                deltaXDp = -100f,
                isRtl = false,
                displayWidthDp = 800f,
                displayHeightDp = 1200f,
                cardHeightDp = 300f,
            )
        assertEquals(40f, ltrNarrower.xDp, 0.01f)
        assertEquals(FloatingKeyboardPolicy.MIN_WIDTH_DP, ltrNarrower.widthDp, 0.01f)

        // In RTL, dragging the bottom-left handle outward (negative dx) widens and keeps right edge fixed.
        val rtlStart = FloatingGeometry(xDp = 200f, yDp = 300f, widthDp = 320f)
        val rtlRightEdge = rtlStart.xDp + rtlStart.widthDp
        val rtlWider =
            FloatingKeyboardPolicy.resizeGeometry(
                start = rtlStart,
                deltaXDp = -60f,
                isRtl = true,
                displayWidthDp = 800f,
                displayHeightDp = 1200f,
                cardHeightDp = 300f,
            )
        assertEquals(380f, rtlWider.widthDp, 0.01f)
        assertEquals(140f, rtlWider.xDp, 0.01f)
        assertEquals(rtlRightEdge, rtlWider.xDp + rtlWider.widthDp, 0.01f)

        // In RTL, dragging inward past MIN_WIDTH_DP clamps width and keeps right edge anchored.
        val rtlNarrower =
            FloatingKeyboardPolicy.resizeGeometry(
                start = rtlStart,
                deltaXDp = 100f,
                isRtl = true,
                displayWidthDp = 800f,
                displayHeightDp = 1200f,
                cardHeightDp = 300f,
            )
        assertEquals(FloatingKeyboardPolicy.MIN_WIDTH_DP, rtlNarrower.widthDp, 0.01f)
        assertEquals(rtlRightEdge - FloatingKeyboardPolicy.MIN_WIDTH_DP, rtlNarrower.xDp, 0.01f)
        assertEquals(rtlRightEdge, rtlNarrower.xDp + rtlNarrower.widthDp, 0.01f)

        // RTL resize stays inside safe horizontal insets even when dragged far left.
        val safe = FloatingSafeArea(leftDp = 24f, topDp = 32f, rightDp = 16f, bottomDp = 48f)
        val rtlClamped =
            FloatingKeyboardPolicy.resizeGeometry(
                start = FloatingGeometry(xDp = 50f, yDp = 300f, widthDp = 300f),
                deltaXDp = -200f,
                isRtl = true,
                displayWidthDp = 411f,
                displayHeightDp = 891f,
                cardHeightDp = 300f,
                safeArea = safe,
            )
        assertTrue(rtlClamped.xDp >= safe.leftDp - 0.01f)
        assertTrue(rtlClamped.xDp + rtlClamped.widthDp <= 411f - safe.rightDp + 0.01f)
    }

    @Test
    fun `shouldDock activates inside proximity band above bottom inset without docking at default position`() {
        val displayH = 891f
        val bottomInset = 48f
        val lowestBottom = displayH - bottomInset
        val dockThreshold = lowestBottom - FloatingKeyboardPolicy.SNAP_DOCK_ZONE_DP
        // Default position (32dp above lowest) and just above the proximity band do not dock.
        assertFalse(FloatingKeyboardPolicy.shouldDock(lowestBottom - 32f, displayH, bottomInset))
        assertFalse(FloatingKeyboardPolicy.shouldDock(dockThreshold - 1f, displayH, bottomInset))
        // Entering the proximity band above bottomInsetDp or reaching lowestBottom docks.
        assertTrue(FloatingKeyboardPolicy.shouldDock(dockThreshold, displayH, bottomInset))
        assertTrue(FloatingKeyboardPolicy.shouldDock(lowestBottom - 4f, displayH, bottomInset))
        assertTrue(FloatingKeyboardPolicy.shouldDock(lowestBottom, displayH, bottomInset))
        assertTrue(FloatingKeyboardPolicy.shouldDock(lowestBottom + 10f, displayH, bottomInset))
    }

    @Test
    fun `wire codec round-trips portrait and landscape positions and ignores malformed records`() {
        val positions =
            FloatingPositions(
                portrait = FloatingGeometry(xDp = 24.5f, yDp = 410f, widthDp = 340f),
                landscape = FloatingGeometry(xDp = 300f, yDp = 120.2f, widthDp = 460f),
            )
        val wire = FloatingKeyboardPolicy.encode(positions)
        assertEquals("p:24.5,410,340;l:300,120.2,460", wire)

        val decoded = FloatingKeyboardPolicy.decode(wire)
        assertEquals(positions, decoded)

        val partial = FloatingKeyboardPolicy.decode("garbage;p:10,20,300;x:1,2,3;l:bad,1,300")
        assertEquals(FloatingGeometry(10f, 20f, 300f), partial.portrait)
        assertNull(partial.landscape)
        assertEquals(FloatingPositions(), FloatingKeyboardPolicy.decode(""))
        assertEquals(FloatingPositions(), FloatingKeyboardPolicy.decode(null))
    }
}
