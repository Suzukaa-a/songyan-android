package app.songyan.ime.ime

import app.songyan.ime.candidate.FloatingKeyboardPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingKeyboardHandleGeometryTest {
    @Test
    fun `handle strip reserves 48dp targets and leaves at least 184dp for drag grip at min width`() {
        val target = FloatingKeyboardContainer.HANDLE_TARGET_DP
        assertTrue(target >= 48f)
        val remaining = FloatingKeyboardPolicy.MIN_WIDTH_DP - target * 2f
        assertTrue("expected >= 184dp for dragGrip, got $remaining", remaining >= 184f)
    }

    @Test
    fun `corner bracket points to bottom-right in LTR and bottom-left in RTL`() {
        val ltr =
            FloatingKeyboardContainer.cornerBracket(
                width = 48f,
                height = 48f,
                inset = 12f,
                arm = 12f,
                radius = 4f,
                isRtl = false,
            )
        assertEquals(36f, ltr.cornerX, 0.01f)
        assertEquals(36f, ltr.cornerY, 0.01f)
        assertTrue(ltr.endX < ltr.cornerX)
        assertTrue(ltr.startY < ltr.cornerY)

        val rtl =
            FloatingKeyboardContainer.cornerBracket(
                width = 48f,
                height = 48f,
                inset = 12f,
                arm = 12f,
                radius = 4f,
                isRtl = true,
            )
        assertEquals(12f, rtl.cornerX, 0.01f)
        assertEquals(36f, rtl.cornerY, 0.01f)
        assertTrue(rtl.endX > rtl.cornerX)
        assertTrue(rtl.startY < rtl.cornerY)
    }

    @Test
    fun `drag pill stays visually centered on the handle strip in both LTR and RTL`() {
        val stripWidth = 280f
        val gripWidth = 184f
        val pillWidth = 48f

        val ltrCenter = FloatingKeyboardContainer.dragPillCenterX(stripWidth, gripLeft = 0f, gripWidth, pillWidth)
        assertEquals(stripWidth / 2f, ltrCenter, 0.01f)

        val rtlCenter = FloatingKeyboardContainer.dragPillCenterX(stripWidth, gripLeft = 96f, gripWidth, pillWidth)
        assertEquals(stripWidth / 2f, 96f + rtlCenter, 0.01f)
    }
}
