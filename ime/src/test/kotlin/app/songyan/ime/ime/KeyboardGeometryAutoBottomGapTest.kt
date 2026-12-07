package app.songyan.ime.ime

import org.junit.Assert.assertEquals
import org.junit.Test

class KeyboardGeometryAutoBottomGapTest {
    @Test
    fun unmeasuredInsetFailsClosedToZero() {
        assertEquals(0, KeyboardGeometry.autoBottomGapDp(systemBottomInsetDp = -1f, screenHeightDp = 840))
    }

    @Test
    fun hyperOsGesturePillGetsComfortableExtraBandInPortrait() {
        // HyperOS / ColorOS full-screen gesture mode reports ~20-24 dp instead of AOSP's ~48 dp IME bar.
        assertEquals(24, KeyboardGeometry.autoBottomGapDp(systemBottomInsetDp = 20f, screenHeightDp = 840))
        assertEquals(20, KeyboardGeometry.autoBottomGapDp(systemBottomInsetDp = 24f, screenHeightDp = 840))
        // Hidden gesture pill (0 dp inset) gets the full 44 dp chin.
        assertEquals(44, KeyboardGeometry.autoBottomGapDp(systemBottomInsetDp = 0f, screenHeightDp = 840))
    }

    @Test
    fun standardAospChinAndThreeButtonNavGetNoExtraBand() {
        assertEquals(0, KeyboardGeometry.autoBottomGapDp(systemBottomInsetDp = 48f, screenHeightDp = 840))
        assertEquals(0, KeyboardGeometry.autoBottomGapDp(systemBottomInsetDp = 36f, screenHeightDp = 840))
    }

    @Test
    fun landscapeOrShortWindowGetsNoAutomaticBottomBand() {
        assertEquals(0, KeyboardGeometry.autoBottomGapDp(systemBottomInsetDp = 0f, screenHeightDp = 390))
        assertEquals(
            0,
            KeyboardGeometry.autoBottomGapDp(
                systemBottomInsetDp = 16f,
                screenHeightDp = KeyboardGeometry.SHORT_WINDOW_DP,
            ),
        )
    }
}
