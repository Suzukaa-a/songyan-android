package app.songyan.ime.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ported from LayoutKitTests/PhoneKeypadMetricsTests: pure geometry facts of the phone shell. */
class PhoneKeypadMetricsTest {
    private data class Device(
        val name: String,
        val screen: Double,
        val content: Double,
    )

    /** Screen width and the content width after the panel 4 dp insets on each side. */
    private val devices =
        listOf(
            Device("320", 320.0, 312.0),
            Device("375", 375.0, 367.0),
            Device("393", 393.0, 385.0),
            Device("390", 390.0, 382.0),
            Device("402", 402.0, 394.0),
            Device("420", 420.0, 412.0),
            Device("430", 430.0, 422.0),
            Device("440", 440.0, 432.0),
        )

    @Test
    fun contentWidthIsExactlyRailsPlusGapsPlusDigits() {
        for (device in devices) {
            val m = PhoneKeypadMetrics.resolve(device.content)
            assertEquals(device.name, m.contentWidth, m.computedContentWidth, 0.0001)
            assertEquals(device.name, m.contentWidth, m.railWidth * 2 + m.mainWidth + m.spacing * 2, 0.0001)
            assertEquals(device.name, m.digitWidth * 3 + m.spacing * 2, m.mainWidth, 0.0001)
            assertEquals(device.name, device.content, m.contentWidth + m.outerInset * 2, 0.0001)
        }
    }

    @Test
    fun bottomControlRowSharesTheGridContentWidth() {
        for (device in devices) {
            val m = PhoneKeypadMetrics.resolve(device.content)
            val control = m.controlRowRect()
            assertEquals(device.name, m.contentWidth, control.width, 0.0001)
            assertEquals(device.name, m.columnRect(PhoneKeypadMetrics.Column.LeadingRail).minX, control.minX, 0.0001)
            assertEquals(
                device.name,
                m.columnRect(PhoneKeypadMetrics.Column.TrailingRail).maxX,
                control.maxX,
                0.0001,
            )
            // No centring inset may be inserted between the grid and the control row.
            assertEquals(device.name, 0.0, m.outerInset, 0.0001)
        }
    }

    @Test
    fun everySlotIsAtLeast44dpOnSupportedPhones() {
        for (device in devices) {
            val m = PhoneKeypadMetrics.resolve(device.content)
            assertTrue(device.name, m.railWidth >= 44.0 - 0.0001)
            assertTrue(device.name, m.digitWidth >= 44.0 - 0.0001)
            assertTrue(device.name, m.rowHeight >= 44.0 - 0.0001)
        }
    }

    @Test
    fun railsNeverOutScaleTheDigits() {
        for (device in devices) {
            val m = PhoneKeypadMetrics.resolve(device.content)
            assertTrue(device.name, m.railWidth <= m.digitWidth + 0.0001)
        }
    }

    @Test
    fun railsAreMirrorSymmetricAboutTheCentreline() {
        for (device in devices) {
            val m = PhoneKeypadMetrics.resolve(device.content)
            assertTrue(device.name, m.railsAreSymmetric())
            val left = m.columnRect(PhoneKeypadMetrics.Column.LeadingRail)
            val right = m.columnRect(PhoneKeypadMetrics.Column.TrailingRail)
            assertEquals(device.name, left.width, right.width, 0.0001)
            assertEquals(device.name, m.contentWidth, left.midX + right.midX, 0.0001)
        }
    }

    @Test
    fun digitColumnsAreEvenlyPitchedAndSymmetric() {
        for (device in devices) {
            val m = PhoneKeypadMetrics.resolve(device.content)
            val d0 = m.columnRect(PhoneKeypadMetrics.Column.Digit(0))
            val d1 = m.columnRect(PhoneKeypadMetrics.Column.Digit(1))
            val d2 = m.columnRect(PhoneKeypadMetrics.Column.Digit(2))
            assertEquals(device.name, m.centerlineX, d1.midX, 0.0001)
            assertEquals(device.name, d0.width, d1.width, 0.0001)
            assertEquals(device.name, d1.width, d2.width, 0.0001)
            assertEquals(device.name, d1.minX - d0.minX, d2.minX - d1.minX, 0.0001)
            assertEquals(device.name, m.contentWidth, d0.minX + d2.maxX, 0.0001)
        }
    }

    @Test
    fun horizontalGapsAreAllExactlyTheSharedSpacing() {
        for (device in devices) {
            val m = PhoneKeypadMetrics.resolve(device.content)
            assertEquals(device.name, PhoneKeypadMetrics.SPACING, m.spacing, 0.0001)
            val d0 = m.columnRect(PhoneKeypadMetrics.Column.Digit(0))
            val d1 = m.columnRect(PhoneKeypadMetrics.Column.Digit(1))
            val d2 = m.columnRect(PhoneKeypadMetrics.Column.Digit(2))
            assertEquals(device.name, m.spacing, d1.minX - d0.maxX, 0.0001)
            assertEquals(device.name, m.spacing, d2.minX - d1.maxX, 0.0001)
            assertEquals(
                device.name,
                m.spacing,
                d0.minX - m.columnRect(PhoneKeypadMetrics.Column.LeadingRail).maxX,
                0.0001,
            )
            assertEquals(
                device.name,
                m.spacing,
                m.columnRect(PhoneKeypadMetrics.Column.TrailingRail).minX - d2.maxX,
                0.0001,
            )
        }
    }

    @Test
    fun railSlotsShareTheDigitRowBaselines() {
        for (device in devices) {
            val m = PhoneKeypadMetrics.resolve(device.content)
            val leading = m.railSlots(PhoneKeypadMetrics.Rail.LEADING, listOf(1, 1, 1))
            assertEquals(3, leading.size)
            for (row in 0 until 3) {
                assertEquals(device.name, m.rowY(row), leading[row].minY, 0.0001)
                assertEquals(device.name, m.rowHeight, leading[row].height, 0.0001)
            }
            val trailing = m.railSlots(PhoneKeypadMetrics.Rail.TRAILING, listOf(2, 1))
            assertEquals(2, trailing.size)
            assertEquals(device.name, m.rowY(0), trailing[0].minY, 0.0001)
            assertEquals(device.name, m.rowY(1) + m.rowHeight, trailing[0].maxY, 0.0001)
            assertEquals(device.name, m.rowY(2), trailing[1].minY, 0.0001)
            assertEquals(device.name, m.mainHeight, trailing[1].maxY, 0.0001)
        }
    }

    @Test
    fun rowPitchIsUniformAndMatchesSpacing() {
        for (device in devices) {
            val m = PhoneKeypadMetrics.resolve(device.content)
            assertEquals(device.name, m.spacing, m.rowY(1) - (m.rowY(0) + m.rowHeight), 0.0001)
            assertEquals(device.name, m.spacing, m.rowY(2) - (m.rowY(1) + m.rowHeight), 0.0001)
            assertEquals(device.name, m.rowHeight * 3 + m.spacing * 2, m.mainHeight, 0.0001)
        }
    }

    @Test
    fun doubleHeightAndSingleRowRailVisualTopsMatchTheirDigitRows() {
        for (device in devices) {
            val m = PhoneKeypadMetrics.resolve(device.content, rowHeight = 54.0)
            val insetX = 2.0
            val insetY = 2.0
            val slots = m.railSlots(PhoneKeypadMetrics.Rail.TRAILING, listOf(2, 1))
            val row0 = m.digitCellRect(row = 0, column = 0).visualRect(insetX, insetY)
            val row2 = m.digitCellRect(row = 2, column = 0).visualRect(insetX, insetY)
            assertEquals(device.name, row0.minY, slots[0].visualRect(insetX, insetY).minY, 0.0001)
            assertEquals(device.name, row2.minY, slots[1].visualRect(insetX, insetY).minY, 0.0001)
            val leading = m.railSlots(PhoneKeypadMetrics.Rail.LEADING, listOf(1, 1, 1))
            for (row in 0 until 3) {
                val railVisual = leading[row].visualRect(insetX, insetY)
                val digitVisual = m.digitCellRect(row = row, column = 0).visualRect(insetX, insetY)
                assertEquals(device.name, digitVisual.minY, railVisual.minY, 0.0001)
                assertEquals(device.name, digitVisual.maxY, railVisual.maxY, 0.0001)
            }
        }
    }

    @Test
    fun bottomControlRowIsOutsideTheThreeRowGrid() {
        for (device in devices) {
            val m = PhoneKeypadMetrics.resolve(device.content)
            assertEquals(device.name, m.mainHeight + m.spacing, m.controlRowRect().minY, 0.0001)
            assertEquals(device.name, m.mainHeight + m.spacing + m.rowHeight, m.totalHeight, 0.0001)
            for (row in 0 until 3) assertTrue(device.name, m.mainRowRect(row).maxY <= m.controlRowY + 0.0001)
        }
    }

    @Test
    fun railSlotsAreDeterministicRegardlessOfTheOtherRail() {
        assertEquals(listOf(3), PhoneKeypadMetrics.slotSpans(1))
        assertEquals(listOf(2, 1), PhoneKeypadMetrics.slotSpans(2))
        assertEquals(listOf(1, 1, 1), PhoneKeypadMetrics.slotSpans(3))
        assertEquals(listOf(1, 1, 1, 1), PhoneKeypadMetrics.slotSpans(4))
        assertTrue(PhoneKeypadMetrics.slotSpans(0).isEmpty())

        val m = PhoneKeypadMetrics.resolve(412.0)
        val oneKey = m.railSlotsForKeyCount(PhoneKeypadMetrics.Rail.TRAILING, 1)
        val twoKeys = m.railSlotsForKeyCount(PhoneKeypadMetrics.Rail.TRAILING, 2)
        assertEquals(1, oneKey.size)
        assertEquals(2, twoKeys.size)
        assertEquals(m.mainHeight, oneKey[0].height, 0.0001)
        assertEquals(oneKey[0].minY, twoKeys[0].minY, 0.0001)
        assertEquals(m.rowY(2), twoKeys[1].minY, 0.0001)
        assertEquals(m.mainHeight, twoKeys[1].maxY, 0.0001)
    }

    @Test
    fun visualInsetNeverChangesTheLayoutFrameOrHitRegion() {
        for (device in devices) {
            val m = PhoneKeypadMetrics.resolve(device.content)
            for (
            column in
            listOf(
                PhoneKeypadMetrics.Column.LeadingRail,
                PhoneKeypadMetrics.Column.Digit(0),
                PhoneKeypadMetrics.Column.Digit(2),
                PhoneKeypadMetrics.Column.TrailingRail,
            )
            ) {
                val slot = m.columnRect(column)
                for (inset in listOf(0.0, 2.0, 4.0)) {
                    val visual = slot.visualRect(inset, inset)
                    assertEquals(device.name, slot.minX + inset, visual.minX, 0.0001)
                    assertEquals(device.name, maxOf(0.0, slot.width - inset * 2), visual.width, 0.0001)
                    assertEquals(device.name, slot.minY + inset, visual.minY, 0.0001)
                    assertEquals(device.name, maxOf(0.0, slot.height - inset * 2), visual.height, 0.0001)
                }
            }
        }
    }

    @Test
    fun compactAndPortraitRowHeightsKeepTheSameHorizontalGeometry() {
        val portrait = PhoneKeypadMetrics.resolve(412.0, rowHeight = 54.0)
        val landscape = PhoneKeypadMetrics.resolve(812.0, rowHeight = 44.0)
        assertEquals(54.0 * 3 + 4 * 2, portrait.mainHeight, 0.0001)
        assertEquals(44.0 * 3 + 4 * 2, landscape.mainHeight, 0.0001)
        val other = PhoneKeypadMetrics.resolve(412.0, rowHeight = 44.0)
        assertEquals(portrait.railWidth, other.railWidth, 0.0001)
        assertEquals(portrait.digitWidth, other.digitWidth, 0.0001)
    }

    @Test
    fun geometryIsInvariantAcrossSupportedRowHeights() {
        val reference = PhoneKeypadMetrics.resolve(412.0, rowHeight = 54.0)
        var rowHeight = 44.0
        while (rowHeight <= 60.0) {
            val m = PhoneKeypadMetrics.resolve(412.0, rowHeight = rowHeight)
            assertEquals(rowHeight.toString(), reference.railWidth, m.railWidth, 0.0001)
            assertEquals(rowHeight.toString(), reference.digitWidth, m.digitWidth, 0.0001)
            assertEquals(rowHeight.toString(), rowHeight * 3 + 8, m.mainHeight, 0.0001)
            assertEquals(rowHeight.toString(), (rowHeight + 4) * 2, m.rowY(2), 0.0001)
            rowHeight += 1.0
        }
    }

    @Test
    fun tinierOrInvalidWidthsAreFiniteAndNeverOverflow() {
        for (width in listOf(0.0, 44.0, 100.0, 180.0, 250.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            val m = PhoneKeypadMetrics.resolve(width)
            assertTrue(m.spacing.isFinite() && m.spacing >= 0.0)
            assertTrue(width.toString(), m.railWidth.isFinite() && m.railWidth >= 0.0)
            assertTrue(m.digitWidth.isFinite() && m.digitWidth >= 0.0)
            assertTrue(m.outerInset.isFinite() && m.outerInset >= 0.0)
            assertTrue(m.railWidth <= m.digitWidth + 0.0001)
            val expected = if (width.isFinite()) maxOf(0.0, width) else 0.0
            assertTrue(width.toString(), m.contentWidth <= expected + 0.0001)
        }
        for (rowHeight in listOf(-1.0, Double.NaN, Double.POSITIVE_INFINITY, 0.0)) {
            val m = PhoneKeypadMetrics.resolve(412.0, rowHeight = rowHeight)
            assertTrue(m.rowHeight.isFinite() && m.rowHeight >= 0.0)
            assertTrue(m.mainHeight.isFinite() && m.mainHeight >= 0.0)
        }
    }

    @Test
    fun veryNarrowPreviewsScaleAsOneUnitAndStillFillTheWidth() {
        val minimumContent = 44.0 * 5 + 4 * 4
        for (width in listOf(44.0, 100.0, 180.0, minimumContent - 1)) {
            val m = PhoneKeypadMetrics.resolve(width)
            assertEquals(width.toString(), width, m.contentWidth, 0.0001)
            assertEquals(width.toString(), m.digitWidth, m.railWidth, 0.0001)
            assertEquals(width.toString(), width, m.contentWidth + m.outerInset * 2, 0.0001)
        }
        val justAbove = PhoneKeypadMetrics.resolve(minimumContent + 1)
        assertTrue(justAbove.railWidth >= 44.0 - 0.0001)
        assertTrue(justAbove.digitWidth >= 44.0 - 0.0001)
        assertEquals(minimumContent + 1, justAbove.contentWidth, 0.0001)
    }

    @Test
    fun contentWidthIsMonotonicAcrossWidths() {
        var previous = 0.0
        var width = 0.0
        while (width <= 1200.0) {
            val m = PhoneKeypadMetrics.resolve(width)
            assertTrue(width.toString(), m.contentWidth >= previous - 0.0001)
            assertTrue(width.toString(), m.contentWidth <= maxOf(0.0, width) + 0.0001)
            previous = m.controlRowRect().maxX
            width += 7.0
        }
    }

    @Test
    fun airWidthFillsTheControlRowInsteadOfLeavingSideSlack() {
        val m = PhoneKeypadMetrics.resolve(412.0, rowHeight = 54.0)
        assertEquals(412.0, m.contentWidth, 0.0001)
        assertEquals(PhoneKeypadMetrics.PREFERRED_DIGIT_WIDTH, m.digitWidth, 0.0001)
        // Rails absorb the surplus: (412 - 252 - 16) / 2 = 72.
        assertEquals(72.0, m.railWidth, 0.0001)
        assertEquals(0.0, m.outerInset, 0.0001)
        assertEquals(0.0, m.columnRect(PhoneKeypadMetrics.Column.LeadingRail).minX, 0.0001)
        assertEquals(72.0, m.columnRect(PhoneKeypadMetrics.Column.LeadingRail).maxX, 0.0001)
        assertEquals(76.0, m.columnRect(PhoneKeypadMetrics.Column.Digit(0)).minX, 0.0001)
        assertEquals(160.0, m.columnRect(PhoneKeypadMetrics.Column.Digit(0)).maxX, 0.0001)
        assertEquals(164.0, m.columnRect(PhoneKeypadMetrics.Column.Digit(1)).minX, 0.0001)
        assertEquals(336.0, m.columnRect(PhoneKeypadMetrics.Column.Digit(2)).maxX, 0.0001)
        assertEquals(340.0, m.columnRect(PhoneKeypadMetrics.Column.TrailingRail).minX, 0.0001)
        assertEquals(412.0, m.columnRect(PhoneKeypadMetrics.Column.TrailingRail).maxX, 0.0001)
        assertEquals(206.0, m.centerlineX, 0.0001)
    }

    /** A shell narrower than a phone shrinks the digits with the rails instead of squeezing the rails to the touch minimum. */
    @Test
    fun aNarrowShellKeepsTheRailsInProportion() {
        val m = PhoneKeypadMetrics.resolve(336.0)
        assertEquals(m.digitWidth * PhoneKeypadMetrics.MINIMUM_RAIL_SHARE, m.railWidth, 1e-6)
        assertTrue(m.railWidth > 50.0)
    }
}
