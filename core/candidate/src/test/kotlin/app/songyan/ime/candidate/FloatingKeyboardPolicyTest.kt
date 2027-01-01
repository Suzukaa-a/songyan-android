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
    fun `resize width anchors left edge and clamps to bounds`() {
        val start = FloatingGeometry(xDp = 40f, yDp = 300f, widthDp = 320f)
        val wider =
            FloatingKeyboardPolicy.clampGeometry(
                start.copy(widthDp = 380f),
                displayWidthDp = 800f,
                displayHeightDp = 1200f,
                cardHeightDp = 300f,
            )
        assertEquals(40f, wider.xDp, 0.01f)
        assertEquals(380f, wider.widthDp, 0.01f)

        val narrower =
            FloatingKeyboardPolicy.clampGeometry(
                start.copy(widthDp = 220f),
                displayWidthDp = 800f,
                displayHeightDp = 1200f,
                cardHeightDp = 300f,
            )
        assertEquals(FloatingKeyboardPolicy.MIN_WIDTH_DP, narrower.widthDp, 0.01f)
    }

    @Test
    fun `shouldDock requires dragging 24dp below the card lowest clamped position`() {
        val displayH = 891f
        val bottomInset = 48f
        val lowestBottom = displayH - bottomInset
        // Default position (32dp above lowest) and lowest position itself do not dock.
        assertFalse(FloatingKeyboardPolicy.shouldDock(lowestBottom - 32f, displayH, bottomInset))
        assertFalse(FloatingKeyboardPolicy.shouldDock(lowestBottom, displayH, bottomInset))
        assertFalse(FloatingKeyboardPolicy.shouldDock(lowestBottom + 20f, displayH, bottomInset))
        assertTrue(FloatingKeyboardPolicy.shouldDock(lowestBottom + 24f, displayH, bottomInset))
        assertTrue(FloatingKeyboardPolicy.shouldDock(lowestBottom + 40f, displayH, bottomInset))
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

    @Test
    fun `bottom-anchored height resize shifts yDp to keep bottom edge fixed on grow and shrink`() {
        val safe = FloatingSafeArea(leftDp = 0f, topDp = 24f, rightDp = 0f, bottomDp = 16f)
        val start = FloatingGeometry(xDp = 30f, yDp = 400f, widthDp = 340f)
        val startHeight = 280f
        val anchorBottom = start.yDp + startHeight

        val taller =
            FloatingKeyboardPolicy.adjustGeometryForHeightResize(
                geometry = start,
                anchorBottomDp = anchorBottom,
                newCardHeightDp = 340f,
                displayWidthDp = 411f,
                displayHeightDp = 891f,
                safeArea = safe,
            )
        assertEquals(340f, taller.yDp, 0.01f)
        assertEquals(anchorBottom, taller.yDp + 340f, 0.01f)

        val shorter =
            FloatingKeyboardPolicy.adjustGeometryForHeightResize(
                geometry = taller,
                anchorBottomDp = anchorBottom,
                newCardHeightDp = 240f,
                displayWidthDp = 411f,
                displayHeightDp = 891f,
                safeArea = safe,
            )
        assertEquals(440f, shorter.yDp, 0.01f)
        assertEquals(anchorBottom, shorter.yDp + 240f, 0.01f)
    }

    @Test
    fun `bottom-anchored height resize clamps at top safe inset and recovers exact yDp on shrink`() {
        val safe = FloatingSafeArea(leftDp = 0f, topDp = 48f, rightDp = 0f, bottomDp = 16f)
        val start = FloatingGeometry(xDp = 30f, yDp = 64f, widthDp = 340f)
        val startHeight = 280f
        val anchorBottom = start.yDp + startHeight

        val clamped =
            FloatingKeyboardPolicy.adjustGeometryForHeightResize(
                geometry = start,
                anchorBottomDp = anchorBottom,
                newCardHeightDp = 340f,
                displayWidthDp = 411f,
                displayHeightDp = 891f,
                safeArea = safe,
            )
        assertEquals(safe.topDp, clamped.yDp, 0.01f)

        val restored =
            FloatingKeyboardPolicy.adjustGeometryForHeightResize(
                geometry = clamped,
                anchorBottomDp = anchorBottom,
                newCardHeightDp = startHeight,
                displayWidthDp = 411f,
                displayHeightDp = 891f,
                safeArea = safe,
            )
        assertEquals(start.yDp, restored.yDp, 0.01f)
    }
}
