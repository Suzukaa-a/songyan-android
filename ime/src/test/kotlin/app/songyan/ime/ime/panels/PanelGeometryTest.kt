package app.songyan.ime.ime.panels

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelGeometryTest {
    @Test
    fun columnsFitTheMinimumWidthAndNeverDropToZero() {
        assertEquals(4, PanelGeometry.columnCount(contentWidthDp = 280.0, minColumnWidthDp = 64.0))
        assertEquals(1, PanelGeometry.columnCount(contentWidthDp = 30.0, minColumnWidthDp = 64.0))
        assertEquals(1, PanelGeometry.columnCount(contentWidthDp = 0.0, minColumnWidthDp = 64.0))
        assertEquals(1, PanelGeometry.columnCount(contentWidthDp = 200.0, minColumnWidthDp = 0.0))
    }

    @Test
    fun visibleRowsNeverDropToZero() {
        assertEquals(3, PanelGeometry.visibleRowCount(contentHeightDp = 180.0, cellHeightDp = 56.0))
        assertEquals(1, PanelGeometry.visibleRowCount(contentHeightDp = 10.0, cellHeightDp = 56.0))
        assertEquals(1, PanelGeometry.visibleRowCount(contentHeightDp = 0.0, cellHeightDp = 56.0))
    }

    @Test
    fun scrollRangeIsZeroWhenEverythingFits() {
        val range =
            PanelGeometry.contentScrollRange(
                itemCount = 8,
                columns = 4,
                cellHeightDp = 56.0,
                contentHeightDp = 120.0,
            )
        assertEquals(0.0, range, 0.001)
    }

    @Test
    fun scrollRangeCountsWholeRows() {
        // 10 symbols in 4 columns = 3 rows = 168 dp of content, 120 dp visible.
        val range =
            PanelGeometry.contentScrollRange(
                itemCount = 10,
                columns = 4,
                cellHeightDp = 56.0,
                contentHeightDp = 120.0,
            )
        assertEquals(48.0, range, 0.001)
    }

    @Test
    fun gridTilesLeftToRightThenDown() {
        val cells =
            PanelGeometry.gridCells(
                itemCount = 5,
                columns = 3,
                contentWidthDp = 300.0,
                topDp = 40.0,
                cellHeightDp = 50.0,
            )
        assertEquals(5, cells.size)
        assertEquals(0.0, cells[0].left, 0.001)
        assertEquals(100.0, cells[1].left, 0.001)
        assertEquals(200.0, cells[2].left, 0.001)
        assertEquals(0.0, cells[3].left, 0.001)
        assertEquals(40.0, cells[0].top, 0.001)
        assertEquals(40.0, cells[2].top, 0.001)
        assertEquals(90.0, cells[3].top, 0.001)
        assertEquals(100.0, cells[0].width, 0.001)
        assertEquals(50.0, cells[0].height, 0.001)
    }

    @Test
    fun aSectionStartsItsOwnRowBelowItsHeading() {
        val cells =
            PanelGeometry.gridCells(
                itemCount = 5,
                columns = 3,
                contentWidthDp = 300.0,
                topDp = 40.0,
                cellHeightDp = 50.0,
                sectionStart = 4,
                sectionTitleDp = 28.0,
            )
        // Cell 3 fills the second row; the section begins a third row, under the heading.
        assertEquals(90.0, cells[3].top, 0.001)
        assertEquals(0.0, cells[4].left, 0.001)
        assertEquals(168.0, cells[4].top, 0.001)
        assertEquals(3, PanelGeometry.gridRows(5, 3, sectionStart = 4))
        assertEquals(
            3 * 50.0 + 28.0 - 100.0,
            PanelGeometry.contentScrollRange(5, 3, 50.0, 100.0, sectionStart = 4, sectionTitleDp = 28.0),
            0.001,
        )
        // No section where it would start the grid or lie past it.
        assertEquals(
            40.0,
            PanelGeometry.gridCells(2, 3, 300.0, 40.0, 50.0, sectionStart = 0, sectionTitleDp = 28.0)[0].top,
            0.001,
        )
    }

    @Test
    fun cellsStartBesideTheRail() {
        val cells =
            PanelGeometry.gridCells(
                itemCount = 5,
                columns = 2,
                contentWidthDp = 200.0,
                topDp = 40.0,
                cellHeightDp = 50.0,
                leftDp = 60.0,
            )
        assertEquals(60.0, cells[0].left, 0.001)
        assertEquals(160.0, cells[0].right, 0.001)
        assertEquals(160.0, cells[1].left, 0.001)
        assertEquals(260.0, cells[1].right, 0.001)
        assertEquals(60.0, cells[2].left, 0.001)
    }

    @Test
    fun scrollMovesCellsUpwards() {
        val cells =
            PanelGeometry.gridCells(
                itemCount = 4,
                columns = 2,
                contentWidthDp = 200.0,
                topDp = 40.0,
                cellHeightDp = 50.0,
                scrollDp = 30.0,
            )
        assertEquals(10.0, cells[0].top, 0.001)
        assertEquals(60.0, cells[2].top, 0.001)
    }

    @Test
    fun railSlotsStackAndScroll() {
        val slots = PanelGeometry.railSlots(slotCount = 4, topDp = 44.0, slotHeightDp = 40.0, scrollDp = 20.0)
        assertEquals(4, slots.size)
        assertEquals(24.0, slots[0].top, 0.001)
        assertEquals(64.0, slots[1].top, 0.001)
        assertEquals(40.0, slots[0].height, 0.001)
    }

    @Test
    fun wholeRowsDivideTheViewportWithoutASlice() {
        // 275 dp of content at the symbol grid's 56 dp minimum: five rows of 55 dp, not four rows
        // plus a sliced fifth.
        val height = PanelGeometry.wholeRowHeight(contentHeightDp = 275.0, minCellHeightDp = 56.0)
        assertEquals(55.0, height, 0.001)
        assertEquals(0.0, 275.0 % height, 0.001)
    }

    @Test
    fun wholeRowsNeverDropBelowTheTouchTarget() {
        val height = PanelGeometry.wholeRowHeight(contentHeightDp = 275.0, minCellHeightDp = 48.0)
        assertTrue(height >= 48.0)
        assertEquals(0.0, 275.0 % height, 0.001)
    }

    @Test
    fun aShortPanelStillGetsOneWholeRow() {
        val height = PanelGeometry.wholeRowHeight(contentHeightDp = 40.0, minCellHeightDp = 56.0)
        assertEquals(40.0, height, 0.001)
    }

    @Test
    fun hitTestUsesTheBoxContainingThePoint() {
        val boxes =
            PanelGeometry.gridCells(
                itemCount = 4,
                columns = 2,
                contentWidthDp = 200.0,
                topDp = 0.0,
                cellHeightDp = 50.0,
            )
        assertEquals(0, PanelGeometry.hitIndex(boxes, 10.0, 10.0))
        assertEquals(1, PanelGeometry.hitIndex(boxes, 150.0, 10.0))
        assertEquals(2, PanelGeometry.hitIndex(boxes, 10.0, 60.0))
        assertEquals(3, PanelGeometry.hitIndex(boxes, 150.0, 60.0))
        assertEquals(-1, PanelGeometry.hitIndex(boxes, 10.0, 200.0))
        assertEquals(-1, PanelGeometry.hitIndex(boxes, -5.0, 10.0))
    }

    @Test
    fun boxContainsItsTopLeftButNotItsBottomRight() {
        val box = PanelBox(left = 10.0, top = 20.0, right = 50.0, bottom = 70.0)
        assertTrue(box.contains(10.0, 20.0))
        assertTrue(box.contains(49.9, 69.9))
        assertFalse(box.contains(50.0, 69.9))
        assertFalse(box.contains(49.9, 70.0))
        assertEquals(30.0, box.centerX, 0.001)
        assertEquals(45.0, box.centerY, 0.001)
    }

    @Test
    fun aPhoneKeepsTheAuthoredColumnsAndAWideSurfaceAddsColumnsAtTheSameCellWidth() {
        val rail = 68.0
        val narrow = PanelGeometry.symbolPageColumns(6, 360.0 - rail, rail, 44.0)
        assertEquals(6, narrow)
        val wide = PanelGeometry.symbolPageColumns(6, 900.0 - rail, rail, 44.0)
        assertTrue("wide=$wide", wide > narrow)
        val phoneCell = (360.0 - rail) / narrow
        val wideCell = (900.0 - rail) / wide
        assertTrue("wide cell $wideCell vs phone $phoneCell", wideCell in phoneCell..phoneCell * 1.2)
    }

    @Test
    fun wideCellsStayNearThePhoneWidthAcrossSurfaceWidths() {
        val rail = 68.0
        for (authored in listOf(3, 4, 6, 8)) {
            val phoneColumns = PanelGeometry.symbolPageColumns(authored, 360.0 - rail, rail, 44.0)
            val phoneCell = (360.0 - rail) / phoneColumns
            for (surface in listOf(600.0, 720.0, 840.0, 900.0, 1024.0)) {
                val columns = PanelGeometry.symbolPageColumns(authored, surface - rail, rail, 44.0)
                assertTrue(columns in phoneColumns..PanelGeometry.MAX_SYMBOL_COLUMNS)
                val cell = (surface - rail) / columns
                if (columns < PanelGeometry.MAX_SYMBOL_COLUMNS) {
                    assertTrue("authored=$authored surface=$surface cell=$cell", cell <= phoneCell * 1.35)
                }
            }
        }
    }

    @Test
    fun aNarrowerThanPhoneWindowBehavesAsBefore() {
        assertEquals(4, PanelGeometry.symbolPageColumns(8, 200.0, 68.0, 44.0))
        assertEquals(1, PanelGeometry.symbolPageColumns(5, 30.0, 68.0, 44.0))
    }

    @Test
    fun theRailScrollsTheOpenSlotIntoView() {
        assertEquals(0.0, PanelGeometry.railScrollRevealing(1, 48.0, 0.0, 150.0), 0.001)
        assertEquals(48.0, PanelGeometry.railScrollRevealing(4, 48.0, 0.0, 192.0), 0.001)
        assertEquals(144.0, PanelGeometry.railScrollRevealing(3, 48.0, 200.0, 100.0), 0.001)
        assertEquals(30.0, PanelGeometry.railScrollRevealing(1, 48.0, 30.0, 96.0), 0.001)
    }

    @Test
    fun scrollStepAdvancesAndClampsWithinScrollRange() {
        // 100 dp viewport * 0.8 = 80 dp step, maxScroll = 150 dp.
        assertEquals(80.0, PanelGeometry.scrollStep(0.0, 100.0, 150.0, forward = true), 0.001)
        assertEquals(150.0, PanelGeometry.scrollStep(80.0, 100.0, 150.0, forward = true), 0.001)
        assertEquals(70.0, PanelGeometry.scrollStep(150.0, 100.0, 150.0, forward = false), 0.001)
        assertEquals(0.0, PanelGeometry.scrollStep(70.0, 100.0, 150.0, forward = false), 0.001)
        assertEquals(0.0, PanelGeometry.scrollStep(0.0, 100.0, 0.0, forward = true), 0.001)
        assertEquals(40.0, PanelGeometry.scrollStep(40.0, 0.0, 150.0, forward = true), 0.001)
    }

    @Test
    fun contentScrollRevealsOffScreenCellsAndRespectsSections() {
        // 12 cells in 3 columns = 4 rows * 50 dp = 200 dp, viewport = 100 dp, maxScroll = 100 dp.
        assertEquals(0.0, PanelGeometry.contentScrollRevealing(0, 12, 3, 50.0, 0.0, 100.0), 0.001)
        assertEquals(0.0, PanelGeometry.contentScrollRevealing(5, 12, 3, 50.0, 0.0, 100.0), 0.001)
        // Row 2 (indices 6..8) is [100, 150]: scrolling down reveals it at scroll = 50.
        assertEquals(50.0, PanelGeometry.contentScrollRevealing(6, 12, 3, 50.0, 0.0, 100.0), 0.001)
        // Row 3 (indices 9..11) is [150, 200]: scrolling down reveals it at scroll = 100.
        assertEquals(100.0, PanelGeometry.contentScrollRevealing(11, 12, 3, 50.0, 0.0, 100.0), 0.001)
        // Scrolling back up to row 0 (indices 0..2) from scroll = 100 returns 0.
        assertEquals(0.0, PanelGeometry.contentScrollRevealing(1, 12, 3, 50.0, 100.0, 100.0), 0.001)
        // Already visible row 2 at scroll = 100 stays at 100.
        assertEquals(100.0, PanelGeometry.contentScrollRevealing(7, 12, 3, 50.0, 100.0, 100.0), 0.001)
        // Out-of-range index leaves scroll unchanged.
        assertEquals(50.0, PanelGeometry.contentScrollRevealing(-1, 12, 3, 50.0, 50.0, 100.0), 0.001)
        assertEquals(50.0, PanelGeometry.contentScrollRevealing(12, 12, 3, 50.0, 50.0, 100.0), 0.001)

        // Section starting at cell 4 adds a new row + 28 dp heading: cell 4 sits at [128, 178].
        // Viewport = 100 dp -> scroll needed to reveal cell 4 is 78 dp.
        assertEquals(
            78.0,
            PanelGeometry.contentScrollRevealing(
                index = 4,
                itemCount = 5,
                columns = 3,
                cellHeightDp = 50.0,
                scrollDp = 0.0,
                viewportDp = 100.0,
                sectionStart = 4,
                sectionTitleDp = 28.0,
            ),
            0.001,
        )

        // Cell taller than a short viewport aligns to its top instead of oscillating.
        assertEquals(
            72.0,
            PanelGeometry.contentScrollRevealing(
                index = 2,
                itemCount = 4,
                columns = 2,
                cellHeightDp = 72.0,
                scrollDp = 0.0,
                viewportDp = 40.0,
            ),
            0.001,
        )
    }

    @Test
    fun aSectionHeadingIsDrawnOnlyWhileItsFirstCellShows() {
        assertTrue(PanelGeometry.sectionTitleVisible(firstCellTopDp = 120.0, contentBottomDp = 200.0))
        // The first cell starts at the bottom edge: only the gap above it is in view.
        assertFalse(PanelGeometry.sectionTitleVisible(firstCellTopDp = 200.0, contentBottomDp = 200.0))
        assertFalse(PanelGeometry.sectionTitleVisible(firstCellTopDp = 260.0, contentBottomDp = 200.0))
    }

    @Test
    fun emptyStateCentersTextAndActionAboveBottomBarWithConsistentGap() {
        // Portrait panel: contentTop = 44dp, contentBottom = 224dp (48dp bottom bar excluded).
        val contentTop = 44f
        val contentBottom = 224f
        val lineHeight = 20f
        val gap = 16f
        val buttonHeight = 44f
        val layout =
            PanelGeometry.emptyStateLayout(
                contentLeftPx = 80f,
                contentTopPx = contentTop,
                contentRightPx = 360f,
                contentBottomPx = contentBottom,
                lines = listOf("The symbol library", "is empty."),
                lineHeightPx = lineHeight,
                hasAction = true,
                actionWantedWidthPx = 180f,
                actionHeightPx = buttonHeight,
                actionHorizontalInsetPx = 16f,
                actionGapPx = gap,
            )
        assertEquals(2, layout.lines.size)
        val button = layout.actionBox!!
        val textTop = layout.lineTopsPx.first()
        val textBottom = layout.lineTopsPx.last() + lineHeight
        // Button sits directly below the last wrapped line by the configured gap.
        assertEquals(textBottom + gap, button.topPx, 0.001f)
        assertEquals(buttonHeight, button.heightPx, 0.001f)
        // Entire block is centered vertically in [contentTop, contentBottom].
        val topSpace = textTop - contentTop
        val bottomSpace = contentBottom - button.bottomPx
        assertEquals(topSpace, bottomSpace, 0.001f)
        // Strictly within safe horizontal and vertical bounds.
        assertTrue(textTop >= contentTop)
        assertTrue(button.bottomPx <= contentBottom)
        assertEquals(220f, (button.leftPx + button.rightPx) / 2f, 0.001f)
    }

    @Test
    fun emptyStateClampsStrictlyInsideShortLandscapeHeightAtMaxFontScale() {
        // Short landscape content area (90px) with 3 wrapped lines at max 1.3x font scale + 44px button.
        val contentTop = 40f
        val contentBottom = 130f
        val lineHeight = 25f
        val layout =
            PanelGeometry.emptyStateLayout(
                contentLeftPx = 72f,
                contentTopPx = contentTop,
                contentRightPx = 320f,
                contentBottomPx = contentBottom,
                lines = listOf("Clipboard history", "is turned off", "right now."),
                lineHeightPx = lineHeight,
                hasAction = true,
                actionWantedWidthPx = 220f,
                actionHeightPx = 44f,
                actionHorizontalInsetPx = 16f,
                actionGapPx = 16f,
                ellipsizeLine = { "$it…" },
            )
        val button = layout.actionBox!!
        assertTrue("button stays below top", button.topPx >= contentTop)
        assertTrue("button stays above bottom bar", button.bottomPx <= contentBottom)
        assertTrue("at least one line remains visible", layout.lines.isNotEmpty())
        val textTop = layout.lineTopsPx.first()
        val textBottom = layout.lineTopsPx.last() + lineHeight
        assertTrue("text stays below top", textTop >= contentTop)
        assertTrue("text never overlaps action button", textBottom <= button.topPx)
    }

    @Test
    fun emptyStateWithoutActionCentersMessageInsideSafeRegion() {
        val contentTop = 44f
        val contentBottom = 196f
        val lineHeight = 24f
        val layout =
            PanelGeometry.emptyStateLayout(
                contentLeftPx = 72f,
                contentTopPx = contentTop,
                contentRightPx = 360f,
                contentBottomPx = contentBottom,
                lines = listOf("No recent symbols yet."),
                lineHeightPx = lineHeight,
                hasAction = false,
                actionWantedWidthPx = 0f,
                actionHeightPx = 44f,
                actionHorizontalInsetPx = 16f,
                actionGapPx = 16f,
            )
        assertEquals(null, layout.actionBox)
        assertEquals(1, layout.lines.size)
        val expectedTop = contentTop + (contentBottom - contentTop - lineHeight) / 2f
        assertEquals(expectedTop, layout.lineTopsPx.single(), 0.001f)
    }

    @Test
    fun emptyStateKeepsAllLinesWhenHeightMatchesLineCountDespiteFloatRounding() {
        // 3 * 20.1f = 60.3f; with buttonHeight = 44f and contentHeight = 114f, maxTextAndGapHeight = 70f.
        // Subtracting the shrunk gap (70f - 60.3f = 9.7f) back from 70f can yield 60.299995f,
        // whose division by 20.1f is 2.9999998f. Counting lines directly keeps all 3 lines.
        val lineHeight = 20.1f
        val layout =
            PanelGeometry.emptyStateLayout(
                contentLeftPx = 0f,
                contentTopPx = 0f,
                contentRightPx = 300f,
                contentBottomPx = 114f,
                lines = listOf("Line one", "Line two", "Line three"),
                lineHeightPx = lineHeight,
                hasAction = true,
                actionWantedWidthPx = 140f,
                actionHeightPx = 44f,
                actionHorizontalInsetPx = 16f,
                actionGapPx = 16f,
            )
        assertEquals(listOf("Line one", "Line two", "Line three"), layout.lines)
    }

    @Test
    fun emptyStateTruncationEndsTheLastVisibleLineWithAnEllipsis() {
        val layout =
            PanelGeometry.emptyStateLayout(
                contentLeftPx = 0f,
                contentTopPx = 0f,
                contentRightPx = 300f,
                contentBottomPx = 90f,
                lines = listOf("剪贴板历史已关闭，", "请在设置中", "开启。"),
                lineHeightPx = 22f,
                hasAction = true,
                actionWantedWidthPx = 140f,
                actionHeightPx = 44f,
                actionHorizontalInsetPx = 16f,
                actionGapPx = 16f,
            )
        assertEquals(listOf("剪贴板历史已关闭，", "请在设置中…"), layout.lines)
    }

    @Test
    fun clipboardRowBoxesSeparatePasteCardFrom48dpDeleteButton() {
        val row = PanelBox(left = 72.0, top = 48.0, right = 360.0, bottom = 96.0)
        val boxes = PanelGeometry.clipboardRowBoxes(row, deleteWidthDp = 48.0, gapDp = 8.0)
        assertEquals(48.0, boxes.delete.width, 0.001)
        assertEquals(48.0, boxes.delete.height, 0.001)
        assertEquals(360.0, boxes.delete.right, 0.001)
        assertEquals(312.0, boxes.delete.left, 0.001)
        assertEquals(72.0, boxes.paste.left, 0.001)
        assertEquals(304.0, boxes.paste.right, 0.001)
        // Tapping near the right edge of the paste card stays inside paste and outside delete.
        assertTrue(boxes.paste.contains(303.5, 72.0))
        assertFalse(boxes.delete.contains(303.5, 72.0))
        // Tapping the visible gap between paste card and delete button hits neither target.
        assertFalse(boxes.paste.contains(308.0, 72.0))
        assertFalse(boxes.delete.contains(308.0, 72.0))
        // Tapping inside the 48dp delete container hits delete and never paste.
        assertTrue(boxes.delete.contains(312.5, 72.0))
        assertFalse(boxes.paste.contains(312.5, 72.0))
    }
}
