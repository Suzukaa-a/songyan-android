package app.songyan.ime.ime

import app.songyan.ime.candidate.KeyboardContentDock
import app.songyan.ime.keyboard.layout.KeyboardLayoutKind
import app.songyan.ime.layout.LayoutSplitConfiguration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WideSurfaceTest {
    private companion object {
        /** A layout that stops growing, such as a merged pad, on a tablet. */
        const val CAP = 600.0
    }

    @Test
    fun onlyTheNineKeyShellAndTheMergedPadsStopGrowing() {
        assertEquals(444.0, WideSurface.contentCapDp(KeyboardLayoutKind.PHONE9), 0.0)
        assertEquals(520.0, WideSurface.contentCapDp(KeyboardLayoutKind.MERGED14), 0.0)
        assertEquals(520.0, WideSurface.contentCapDp(KeyboardLayoutKind.MERGED18), 0.0)
        assertEquals(Double.POSITIVE_INFINITY, WideSurface.contentCapDp(KeyboardLayoutKind.QWERTY26), 0.0)
        // The full keyboard keeps stretching on a tablet; only the side margin narrows it.
        val full = WideSurface.plan(1024.0, null, KeyboardContentDock.CENTER, sideMarginPerMille = 75)
        assertEquals(1024.0 - 2 * 76.8, full.contentWidth, 1e-9)
    }

    @Test
    fun anUnsplitKeyboardIsCappedAndDockedOnAWideSurface() {
        val centre = WideSurface.plan(1024.0, null, KeyboardContentDock.CENTER, capDp = CAP)
        assertEquals(600.0, centre.contentWidth, 1e-9)
        assertEquals(212.0, centre.leadingInset, 1e-9)
        assertEquals(212.0, centre.trailingInset, 1e-9)
        val left = WideSurface.plan(1024.0, null, KeyboardContentDock.LEFT, capDp = CAP)
        assertEquals(0.0, left.leadingInset, 1e-9)
        assertEquals(424.0, left.trailingInset, 1e-9)
        val right = WideSurface.plan(1024.0, null, KeyboardContentDock.RIGHT, capDp = CAP)
        assertEquals(424.0, right.leadingInset, 1e-9)
        assertEquals(0.0, right.trailingInset, 1e-9)
    }

    @Test
    fun aPhoneSizedSurfaceKeepsItsFullWidth() {
        for (dock in listOf(KeyboardContentDock.LEFT, KeyboardContentDock.CENTER, KeyboardContentDock.RIGHT)) {
            val plan = WideSurface.plan(411.0, null, dock)
            assertFalse(plan.active)
            assertEquals(411.0, plan.contentWidth, 1e-9)
        }
    }

    @Test
    fun anActiveSplitTakesTheWholeSurface() {
        val split = LayoutSplitConfiguration()
        val plan = WideSurface.plan(1024.0, split, KeyboardContentDock.RIGHT)
        assertFalse(plan.active)
        assertEquals(1024.0, plan.contentWidth, 1e-9)
        // The same split on a phone-sized surface is not active, so nothing changes there.
        assertFalse(WideSurface.plan(411.0, split, KeyboardContentDock.RIGHT).active)
    }

    @Test
    fun aPhoneAtTheDefaultSplitWidthGetsNoSideMargin() {
        val phone = WideSurface.plan(411.0, null, KeyboardContentDock.CENTER)
        assertEquals(411.0, phone.contentWidth, 1e-9)
        assertEquals(0.0, phone.leadingInset, 1e-9)
        assertFalse(phone.active)
        assertEquals(0.0, WideSurface.sideMargin(600.0, 100, 600.0), 1e-9)
        assertEquals(60.1, WideSurface.sideMargin(601.0, 100, 600.0), 1e-9)
    }

    @Test
    fun aLoweredSplitWidthMakesThePhoneLargeAndGivesAShareOfItsWidthOnEachSide() {
        val lowered =
            WideSurface.plan(
                411.0,
                null,
                KeyboardContentDock.CENTER,
                automaticAboveDp = 400.0,
                sideMarginPerMille = 25,
            )
        assertEquals(10.275, lowered.leadingInset, 1e-9)
        assertEquals(10.275, lowered.trailingInset, 1e-9)
        assertEquals(411.0 - 2 * 10.275, lowered.contentWidth, 1e-9)
    }

    @Test
    fun theMarginWidthDecidesTheMarginApartFromTheSplitWidth() {
        val split = LayoutSplitConfiguration()
        // Splits above 600 but keeps its full width until the surface passes 800.
        val splitOnly =
            WideSurface.plan(
                700.0,
                split,
                KeyboardContentDock.CENTER,
                automaticAboveDp = 600.0,
                sideMarginPerMille = 50,
                marginAboveDp = 800.0,
            )
        assertEquals(700.0, splitOnly.contentWidth, 1e-9)
        assertFalse(splitOnly.active)
        // A margin from 500 on a phone-sized surface that never splits.
        val marginOnly =
            WideSurface.plan(
                550.0,
                null,
                KeyboardContentDock.CENTER,
                automaticAboveDp = 600.0,
                sideMarginPerMille = 50,
                marginAboveDp = 500.0,
            )
        assertEquals(27.5, marginOnly.leadingInset, 1e-9)
        assertEquals(550.0 - 55.0, marginOnly.contentWidth, 1e-9)
    }

    @Test
    fun aTabletTakesTheShareThenCapsAndDocksOnTheRemainder() {
        assertEquals(25.6, WideSurface.sideMargin(1024.0, 25), 1e-9)
        val tablet = WideSurface.plan(1024.0, null, KeyboardContentDock.LEFT, capDp = CAP, sideMarginPerMille = 25)
        assertEquals(600.0, tablet.contentWidth, 1e-9)
        assertEquals(25.6, tablet.leadingInset, 1e-9)
        assertEquals(1024.0 - 600.0 - 25.6, tablet.trailingInset, 1e-9)
    }

    @Test
    fun theSideMarginNeverLeavesTheKeyAreaBelow280() {
        assertEquals(65.5, WideSurface.sideMargin(411.0, 1000, 400.0), 1e-9)
        val plan =
            WideSurface.plan(
                411.0,
                null,
                KeyboardContentDock.CENTER,
                automaticAboveDp = 400.0,
                sideMarginPerMille = 1000,
            )
        assertEquals(280.0, plan.contentWidth, 1e-9)
        assertEquals(65.5, plan.leadingInset, 1e-9)
        assertEquals(0.0, WideSurface.sideMargin(1024.0, 0), 1e-9)
    }

    @Test
    fun theSplitWidthDecidesTheSplitOnTheFullSurfaceSoAMarginNeverUndoesIt() {
        val split = LayoutSplitConfiguration()
        val lowered =
            WideSurface.plan(
                500.0,
                split,
                KeyboardContentDock.CENTER,
                automaticAboveDp = 450.0,
                sideMarginPerMille = 0,
            )
        assertTrue(lowered.contentWidth == 500.0)
        assertFalse(split.isActive(580.0, 580.0))
        assertTrue(split.isActive(581.0, 580.0))
        // 700 dp is above the default 600: it splits, and the 2.5 % margin stays blank on both sides.
        val marginal = WideSurface.plan(700.0, split, KeyboardContentDock.CENTER, sideMarginPerMille = 25)
        assertEquals(700.0 - 35.0, marginal.contentWidth, 1e-9)
        assertEquals(17.5, marginal.leadingInset, 1e-9)
        val tablet = WideSurface.plan(1024.0, split, KeyboardContentDock.CENTER, sideMarginPerMille = 25)
        assertEquals(1024.0 - 51.2, tablet.contentWidth, 1e-9)
        assertEquals(25.6, tablet.leadingInset, 1e-9)
    }

    @Test
    fun aSplitThatIsOffDoesNotTakeTheSurface() {
        val off = LayoutSplitConfiguration(activation = LayoutSplitConfiguration.Activation.OFF)
        assertEquals(600.0, WideSurface.plan(1024.0, off, KeyboardContentDock.CENTER, capDp = CAP).contentWidth, 1e-9)
    }

    @Test
    fun theSplitModeOverridesTheLayoutsOwnSplit() {
        val own = LayoutSplitConfiguration.of(rowBreaks = listOf(4))
        assertEquals(own, WideSurface.effectiveSplit(own, SplitMode.LAYOUT))
        assertNull(WideSurface.effectiveSplit(null, SplitMode.LAYOUT))
        assertNull(WideSurface.effectiveSplit(own, SplitMode.OFF))
        assertEquals(own, WideSurface.effectiveSplit(own, SplitMode.ON))
        assertNotNull(WideSurface.effectiveSplit(null, SplitMode.ON))
        assertTrue(WideSurface.effectiveSplit(null, SplitMode.ON)!!.isActive(1024.0))
        // Turned on for every layout, one that stays whole by default splits at its own cuts.
        val whole =
            LayoutSplitConfiguration(activation = LayoutSplitConfiguration.Activation.OFF, rowBreaks = listOf(5))
        assertTrue(WideSurface.effectiveSplit(whole, SplitMode.ON)!!.isActive(1024.0))
        assertEquals(listOf(5), WideSurface.effectiveSplit(whole, SplitMode.ON)!!.rowBreaks)
        assertNull(WideSurface.effectiveSplit(whole, SplitMode.LAYOUT)?.takeIf { it.isActive(1024.0) })
    }

    @Test
    fun aPercentDocksTheKeyAreaThatShareOfTheFreeSpaceFromTheLeft() {
        val plan = WideSurface.plan(1000.0, null, KeyboardContentDock.of(25), capDp = CAP)
        assertEquals(100.0, plan.leadingInset, 1e-9)
        assertEquals(300.0, plan.trailingInset, 1e-9)
    }

    @Test
    fun storedValuesFallBackToTheNeutralChoice() {
        assertEquals(SplitMode.LAYOUT, SplitMode.resolve("nonsense"))
        assertEquals(SplitMode.ON, SplitMode.resolve("on"))
    }

    /** At 640 dp the default margin leaves under 600 dp; the keys must still make room for the candidates. */
    @Test
    fun nineKeySideKeypadLeavesTheCandidatesOnScreenOnASmallTablet() {
        for (side in listOf(
            app.songyan.ime.candidate.NineKeyCandidateSide.LEFT,
            app.songyan.ime.candidate.NineKeyCandidateSide.RIGHT,
        )) {
            for (surface in listOf(640.0, 660.0, 720.0, 1024.0)) {
                val margin = WideSurface.sideMargin(surface, KeyboardGeometry.SIDE_MARGIN_DEFAULT_PER_MILLE, 600.0)
                val plan =
                    app.songyan.ime.candidate.NineKeySideCandidatePolicy
                        .plan(surface - 2 * margin, 444.0, side)
                        .also { assertNotNull(it) }!!
                val (leading, keys) =
                    WideSurface.nineKeySideKeypad(surface, plan, KeyboardGeometry.SIDE_MARGIN_DEFAULT_PER_MILLE, 600.0)
                assertEquals(plan.keypadWidth, keys, 1e-9)
                val candidatesLeft =
                    if (side == app.songyan.ime.candidate.NineKeyCandidateSide.LEFT) {
                        leading - plan.stripWidth - plan.candidateWidth
                    } else {
                        leading + keys + plan.stripWidth
                    }
                assertEquals("$side at $surface", margin, minOf(candidatesLeft, leading), 1e-9)
                assertEquals(surface - margin, maxOf(candidatesLeft + plan.candidateWidth, leading + keys), 1e-9)
            }
        }
    }

    @Test
    fun outerShellMarginMatchesInnerPlanWithoutDoubleMarginOrUndoingSplit() {
        val split = LayoutSplitConfiguration()
        for (fullSurface in listOf(640.0, 700.0, 1024.0)) {
            val outerMargin = WideSurface.sideMargin(fullSurface, 75, 600.0)
            val innerSurface = fullSurface - 2 * outerMargin
            // Split activation judged on fullSurface stays active even if innerSurface < 600 dp.
            val resolvedSplit = split.resolvedForWidth(fullSurface, 600.0)
            assertNotNull("split stays active at $fullSurface", resolvedSplit)
            val splitPlan =
                WideSurface.plan(
                    innerSurface,
                    resolvedSplit,
                    KeyboardContentDock.CENTER,
                    capDp = CAP,
                    automaticAboveDp = 600.0,
                    sideMarginPerMille = 0,
                )
            assertEquals(innerSurface, splitPlan.contentWidth, 1e-9)
            assertEquals(0.0, splitPlan.leadingInset, 1e-9)

            // Unsplit capped keyboard docked at 25% produces identical window coordinates.
            val combined =
                WideSurface.plan(
                    fullSurface,
                    null,
                    KeyboardContentDock.of(25),
                    capDp = CAP,
                    sideMarginPerMille = 75,
                    marginAboveDp = 600.0,
                )
            val layered =
                WideSurface.plan(
                    innerSurface,
                    null,
                    KeyboardContentDock.of(25),
                    capDp = CAP,
                    sideMarginPerMille = 0,
                )
            assertEquals(combined.contentWidth, layered.contentWidth, 1e-9)
            assertEquals(combined.leadingInset, outerMargin + layered.leadingInset, 1e-9)
        }
    }
}
