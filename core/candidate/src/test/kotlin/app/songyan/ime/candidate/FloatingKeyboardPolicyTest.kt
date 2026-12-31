package app.songyan.ime.candidate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingKeyboardPolicyTest {
    @Test
    fun widthClampsBetweenMinimumAndNinetyPercentOfDisplay() {
        assertEquals(280f, FloatingKeyboardPolicy.clampWidthDp(180f, 411f), 0.01f)
        assertEquals(369.9f, FloatingKeyboardPolicy.clampWidthDp(410f, 411f), 0.01f)
        assertEquals(1152f, FloatingKeyboardPolicy.clampWidthDp(1280f, 1280f), 0.01f)
        // Very narrow split-screen pane never throws or exceeds display width.
        assertEquals(240f, FloatingKeyboardPolicy.clampWidthDp(300f, 240f), 0.01f)
    }

    @Test
    fun heightPercentClampsToFiftyThroughOneHundredFifty() {
        assertEquals(50, FloatingKeyboardPolicy.clampHeightPercent(20))
        assertEquals(100, FloatingKeyboardPolicy.clampHeightPercent(100))
        assertEquals(150, FloatingKeyboardPolicy.clampHeightPercent(210))
    }

    @Test
    fun clampGeometryKeepsCardWithinDisplayAndCutoutSafeArea() {
        val safe = FloatingSafeArea(leftDp = 32f, topDp = 24f, rightDp = 16f, bottomDp = 48f)
        val offTopLeft =
            FloatingKeyboardPolicy.clampGeometry(
                FloatingGeometry(xDp = -50f, yDp = -20f, widthDp = 400f, heightPercent = 100),
                displayWidthDp = 1280f,
                displayHeightDp = 800f,
                cardHeightDp = 300f,
                safeArea = safe,
            )
        assertEquals(32f, offTopLeft.xDp, 0.01f)
        assertEquals(24f, offTopLeft.yDp, 0.01f)

        val offBottomRight =
            FloatingKeyboardPolicy.clampGeometry(
                FloatingGeometry(xDp = 1200f, yDp = 700f, widthDp = 400f, heightPercent = 100),
                displayWidthDp = 1280f,
                displayHeightDp = 800f,
                cardHeightDp = 300f,
                safeArea = safe,
            )
        assertEquals(1280f - 16f - 400f, offBottomRight.xDp, 0.01f)
        assertEquals(800f - 48f - 300f, offBottomRight.yDp, 0.01f)
    }

    @Test
    fun cornerResizeAnchorsOppositeEdgeAndUpdatesHeightPercent() {
        val start = FloatingGeometry(xDp = 300f, yDp = 200f, widthDp = 400f, heightPercent = 100)
        // Bottom-right drag right (+60 dp) and down (+24 dp => +10%).
        val rightResized =
            FloatingKeyboardPolicy.applyCornerResize(
                start = start,
                deltaXDp = 60f,
                deltaYDp = 24f,
                fromLeft = false,
                displayWidthDp = 1280f,
                displayHeightDp = 800f,
                cardHeightDp = 300f,
            )
        assertEquals(300f, rightResized.xDp, 0.01f)
        assertEquals(460f, rightResized.widthDp, 0.01f)
        assertEquals(110, rightResized.heightPercent)

        // Bottom-left drag left (-60 dp) keeps right edge at 700 dp, shifts x left to 240 dp, and drags up (-24 dp => -10%).
        val leftResized =
            FloatingKeyboardPolicy.applyCornerResize(
                start = start,
                deltaXDp = -60f,
                deltaYDp = -24f,
                fromLeft = true,
                displayWidthDp = 1280f,
                displayHeightDp = 800f,
                cardHeightDp = 300f,
            )
        assertEquals(240f, leftResized.xDp, 0.01f)
        assertEquals(460f, leftResized.widthDp, 0.01f)
        assertEquals(700f, leftResized.xDp + leftResized.widthDp, 0.01f)
        assertEquals(90, leftResized.heightPercent)
    }

    @Test
    fun snapDockZoneDetectsPointerNearBottomAboveNavigationBar() {
        // 800 dp tall screen, 24 dp nav bar => snap zone starts at 800 - 24 - 56 = 720 dp.
        assertFalse(
            FloatingKeyboardPolicy.isInSnapDockZone(pointerYDp = 710f, displayHeightDp = 800f, bottomInsetDp = 24f),
        )
        assertTrue(
            FloatingKeyboardPolicy.isInSnapDockZone(pointerYDp = 720f, displayHeightDp = 800f, bottomInsetDp = 24f),
        )
        assertTrue(
            FloatingKeyboardPolicy.isInSnapDockZone(pointerYDp = 780f, displayHeightDp = 800f, bottomInsetDp = 24f),
        )
    }

    @Test
    fun wireCodecRoundTripsMultipleWidthBucketsAndIgnoresMalformedEntries() {
        val phoneBucket = FloatingKeyboardPolicy.widthBucketDp(411)
        val tabletBucket = FloatingKeyboardPolicy.widthBucketDp(1280)
        val original =
            mapOf(
                phoneBucket to FloatingGeometry(xDp = 20.5f, yDp = 310f, widthDp = 350f, heightPercent = 95),
                tabletBucket to FloatingGeometry(xDp = 668f, yDp = 420.5f, widthDp = 580f, heightPercent = 115),
            )
        val wire = FloatingKeyboardPolicy.encode(original)
        val decoded = FloatingKeyboardPolicy.decode(wire)
        assertEquals(original, decoded)

        // Malformed segments are skipped while valid entries survive.
        val noisy = FloatingKeyboardPolicy.decode("bad;0:1,2,3,100;$wire;900:nan,1,2,3")
        assertEquals(original, noisy)
    }

    @Test
    fun defaultGeometryFitsPhoneAndTabletScreens() {
        val tablet =
            FloatingKeyboardPolicy.defaultGeometry(
                displayWidthDp = 1280f,
                displayHeightDp = 800f,
                cardHeightDp = 300f,
                safeArea = FloatingSafeArea(bottomDp = 24f),
            )
        assertTrue(tablet.widthDp in 280f..1152f)
        assertTrue(tablet.xDp > 500f) // Lower-right on wide tablet
        assertTrue(tablet.xDp + tablet.widthDp <= 1280f)
        assertTrue(tablet.yDp + 300f <= 800f - 24f)

        val phone =
            FloatingKeyboardPolicy.defaultGeometry(
                displayWidthDp = 411f,
                displayHeightDp = 915f,
                cardHeightDp = 280f,
                safeArea = FloatingSafeArea(bottomDp = 24f),
            )
        assertTrue(phone.widthDp in 280f..(411f * 0.90f))
        assertTrue(phone.xDp >= 0f && phone.xDp + phone.widthDp <= 411f)
    }
}
