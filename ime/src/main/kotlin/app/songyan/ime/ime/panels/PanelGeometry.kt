package app.songyan.ime.ime.panels

import kotlin.math.roundToInt

/** A rectangle in density-independent pixels; the panel views convert to pixels once. */
data class PanelBox(
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
) {
    val width: Double get() = right - left
    val height: Double get() = bottom - top
    val centerX: Double get() = (left + right) / 2
    val centerY: Double get() = (top + bottom) / 2

    fun contains(
        x: Double,
        y: Double,
    ): Boolean = x >= left && x < right && y >= top && y < bottom
}

/**
 * Layout math of the quick-content panels: the leading rail, the content grid and hit testing.
 *
 * Plain geometry with no Android types, so the band/cell rules stay unit-tested while the views
 * only draw and convert to pixels. Every box is in dp and already includes the scroll offset, so
 * a hit test never has to undo scrolling.
 */
object PanelGeometry {
    /** Equal grid columns that fit; always at least one, so a narrow split layout still shows a cell. */
    fun columnCount(
        contentWidthDp: Double,
        minColumnWidthDp: Double,
    ): Int {
        if (contentWidthDp <= 0.0 || minColumnWidthDp <= 0.0) return 1
        return maxOf(1, (contentWidthDp / minColumnWidthDp).toInt())
    }

    /**
     * Columns of the categorized symbol page. Up to [PHONE_REFERENCE_WIDTH_DP] the page keeps its
     * authored column count (squeezed no tighter than [minColumnWidthDp]); on a wider surface the cell
     * width stays at what that phone width gave and the extra room becomes more columns, up to
     * [MAX_SYMBOL_COLUMNS].
     */
    fun symbolPageColumns(
        authoredColumns: Int,
        contentWidthDp: Double,
        railWidthDp: Double,
        minColumnWidthDp: Double,
    ): Int {
        val phoneContent = minOf(contentWidthDp, maxOf(0.0, PHONE_REFERENCE_WIDTH_DP - railWidthDp))
        val phoneColumns = authoredColumns.coerceIn(1, columnCount(phoneContent, minColumnWidthDp))
        if (contentWidthDp <= phoneContent) return phoneColumns
        val cellWidth = phoneContent / phoneColumns
        return columnCount(contentWidthDp, cellWidth).coerceIn(phoneColumns, maxOf(phoneColumns, MAX_SYMBOL_COLUMNS))
    }

    /** Fraction of the viewport advanced by one accessibility scroll action, matching [CandidateBarView]. */
    const val ACCESSIBILITY_SCROLL_FRACTION = 0.8

    /** Scroll offset after one accessibility scroll step, clamped to `[0.0, maxScrollDp]`. */
    fun scrollStep(
        scrollDp: Double,
        viewportDp: Double,
        maxScrollDp: Double,
        forward: Boolean,
        pageFraction: Double = ACCESSIBILITY_SCROLL_FRACTION,
    ): Double {
        val ceiling = maxScrollDp.coerceAtLeast(0.0)
        if (ceiling <= 0.0 || viewportDp <= 0.0 || pageFraction <= 0.0) return scrollDp.coerceIn(0.0, ceiling)
        val step = viewportDp * pageFraction
        val target = if (forward) scrollDp + step else scrollDp - step
        return target.coerceIn(0.0, ceiling)
    }

    /** Scroll offset that keeps rail slot [index] inside the viewport, moving only when it is not. */
    fun railScrollRevealing(
        index: Int,
        slotHeightDp: Double,
        scrollDp: Double,
        viewportDp: Double,
    ): Double {
        if (index < 0 || viewportDp <= 0.0) return scrollDp
        val top = index * slotHeightDp
        val bottom = top + slotHeightDp
        return when {
            top < scrollDp -> top
            bottom > scrollDp + viewportDp -> bottom - viewportDp
            else -> scrollDp
        }
    }

    /**
     * Scroll offset that brings content cell [index] into the viewport, moving only when it is
     * clipped or off-screen, and clamped to `[0.0, contentScrollRange(...)]`.
     */
    fun contentScrollRevealing(
        index: Int,
        itemCount: Int,
        columns: Int,
        cellHeightDp: Double,
        scrollDp: Double,
        viewportDp: Double,
        sectionStart: Int = -1,
        sectionTitleDp: Double = 0.0,
    ): Double {
        if (index !in 0 until itemCount || viewportDp <= 0.0 || cellHeightDp <= 0.0) return scrollDp
        val cols = maxOf(1, columns)
        val section = sectionStart.takeIf { it in 1 until itemCount }
        val sectionRow = section?.let { gridRows(it, cols) } ?: 0
        val inSection = section != null && index >= section
        val offset = if (inSection) index - section else index
        val row = offset / cols + if (inSection) sectionRow else 0
        val top = row * cellHeightDp + if (inSection) sectionTitleDp else 0.0
        val bottom = top + cellHeightDp
        val maxScroll = contentScrollRange(itemCount, cols, cellHeightDp, viewportDp, sectionStart, sectionTitleDp)
        val target =
            when {
                top < scrollDp -> top
                bottom > scrollDp + viewportDp -> minOf(top, bottom - viewportDp)
                else -> scrollDp
            }
        return target.coerceIn(0.0, maxScroll)
    }

    /** Width of a typical phone, the size the symbol page's cells are designed for. */
    const val PHONE_REFERENCE_WIDTH_DP = 360.0

    /** Most symbols per row on a wide surface; a row longer than this is hard to scan, so past it the cells widen instead. */
    const val MAX_SYMBOL_COLUMNS = 16

    /** Rows the content area can show at [cellHeightDp]; at least one so the panel is never blank. */
    fun visibleRowCount(
        contentHeightDp: Double,
        cellHeightDp: Double,
    ): Int {
        if (contentHeightDp <= 0.0 || cellHeightDp <= 0.0) return 1
        return maxOf(1, (contentHeightDp / cellHeightDp).toInt())
    }

    /**
     * Row height that makes [contentHeightDp] hold whole rows only.
     *
     * A panel that shows a sliced row at its edge reads as clipped content, and fading the slice out
     * still cuts through readable glyphs. Sizing the rows to the viewport instead means every row is
     * fully visible; the remaining items stay one scroll away, so a scrollable grid still scrolls.
     */
    fun wholeRowHeight(
        contentHeightDp: Double,
        minCellHeightDp: Double,
    ): Double {
        val floorHeight = maxOf(1.0, minCellHeightDp)
        if (contentHeightDp <= 0.0) return floorHeight
        // Nearest row count to the design's own minimum keeps cells close to their intended size
        // instead of stretching a short grid; never so many rows that a row drops under the 48 dp
        // touch target every panel item must keep.
        val nearest = (contentHeightDp / floorHeight).roundToInt().coerceAtLeast(1)
        val maxRows = maxOf(1, (contentHeightDp / MIN_TOUCH_TARGET_DP).toInt())
        val rows = minOf(nearest, maxRows)
        return contentHeightDp / rows
    }

    /** Smallest touch target a panel row may have, in dp. */
    private const val MIN_TOUCH_TARGET_DP = 48.0

    /** How far the content may scroll; zero when everything fits. */
    fun contentScrollRange(
        itemCount: Int,
        columns: Int,
        cellHeightDp: Double,
        contentHeightDp: Double,
        sectionStart: Int = -1,
        sectionTitleDp: Double = 0.0,
    ): Double {
        if (itemCount <= 0 || columns <= 0) return 0.0
        val header = if (sectionStart in 1 until itemCount) sectionTitleDp else 0.0
        return maxOf(0.0, gridRows(itemCount, columns, sectionStart) * cellHeightDp + header - contentHeightDp)
    }

    /**
     * Whether a section's heading is drawn: only while the section's first cell shows at least in part.
     * The heading sits in the gap above that cell, so a grid scrolled or cut off above it would
     * otherwise show a heading with nothing under it.
     */
    fun sectionTitleVisible(
        firstCellTopDp: Double,
        contentBottomDp: Double,
    ): Boolean = firstCellTopDp < contentBottomDp

    /** Rows of a grid whose cells from [sectionStart] on begin a new row (no break when out of range). */
    fun gridRows(
        itemCount: Int,
        columns: Int,
        sectionStart: Int = -1,
    ): Int {
        if (itemCount <= 0) return 0
        val cols = maxOf(1, columns)
        if (sectionStart !in 1 until itemCount) return (itemCount + cols - 1) / cols
        return (sectionStart + cols - 1) / cols + (itemCount - sectionStart + cols - 1) / cols
    }

    /**
     * Cell boxes in reading order, left to right then top to bottom, offset by [scrollDp] vertically
     * and by [leftDp] horizontally (the leading rail's width). From [sectionStart] on the cells begin
     * a new row, below a [sectionTitleDp] gap for the section's heading.
     */
    fun gridCells(
        itemCount: Int,
        columns: Int,
        contentWidthDp: Double,
        topDp: Double,
        cellHeightDp: Double,
        scrollDp: Double = 0.0,
        leftDp: Double = 0.0,
        sectionStart: Int = -1,
        sectionTitleDp: Double = 0.0,
    ): List<PanelBox> {
        if (itemCount <= 0) return emptyList()
        val cols = maxOf(1, columns)
        val cellWidth = contentWidthDp / cols
        val top = topDp - scrollDp
        val section = sectionStart.takeIf { it in 1 until itemCount }
        val sectionRow = section?.let { gridRows(it, cols) } ?: 0
        return (0 until itemCount).map { index ->
            val inSection = section != null && index >= section
            val offset = if (inSection) index - section!! else index
            val column = offset % cols
            val row = offset / cols + if (inSection) sectionRow else 0
            val rowTop = top + row * cellHeightDp + if (inSection) sectionTitleDp else 0.0
            PanelBox(
                left = leftDp + column * cellWidth,
                top = rowTop,
                right = leftDp + (column + 1) * cellWidth,
                bottom = rowTop + cellHeightDp,
            )
        }
    }

    /** One box per rail slot, offset by [scrollDp]. */
    fun railSlots(
        slotCount: Int,
        topDp: Double,
        slotHeightDp: Double,
        scrollDp: Double = 0.0,
    ): List<PanelBox> {
        if (slotCount <= 0) return emptyList()
        val top = topDp - scrollDp
        return (0 until slotCount).map { index ->
            PanelBox(
                left = 0.0,
                top = top + index * slotHeightDp,
                right = 0.0,
                bottom = top + (index + 1) * slotHeightDp,
            )
        }
    }

    /** The first box containing the point, or -1. */
    fun hitIndex(
        boxes: List<PanelBox>,
        x: Double,
        y: Double,
    ): Int = boxes.indexOfFirst { it.contains(x, y) }

    /**
     * Unified empty-state layout in pixels inside `[contentLeftPx, contentRightPx]` x
     * `[contentTopPx, contentBottomPx]`.
     *
     * Computing the visible text lines and the optional action button rectangle together keeps
     * canvas drawing, touch hit-testing, pressed-state overlays, and TalkBack bounds identical
     * while guaranteeing neither element overflows into the title bar or bottom bar.
     */
    fun emptyStateLayout(
        contentLeftPx: Float,
        contentTopPx: Float,
        contentRightPx: Float,
        contentBottomPx: Float,
        lines: List<String>,
        lineHeightPx: Float,
        hasAction: Boolean,
        actionWantedWidthPx: Float,
        actionHeightPx: Float,
        actionHorizontalInsetPx: Float,
        actionGapPx: Float,
        ellipsizeLine: (String) -> String = { it },
    ): EmptyStateLayout {
        val contentWidth = contentRightPx - contentLeftPx
        val contentHeight = contentBottomPx - contentTopPx
        if (contentWidth <= 0f || contentHeight <= 0f) {
            return EmptyStateLayout(emptyList(), emptyList(), null)
        }
        val centreX = (contentLeftPx + contentRightPx) / 2f
        val safeLineHeight = lineHeightPx.coerceAtLeast(1f)
        val clampedButtonWidth =
            if (hasAction) {
                minOf(actionWantedWidthPx, (contentWidth - actionHorizontalInsetPx * 2f).coerceAtLeast(0f))
                    .coerceAtLeast(0f)
            } else {
                0f
            }
        val clampedButtonHeight =
            if (hasAction && clampedButtonWidth > 0f) {
                minOf(actionHeightPx, contentHeight).coerceAtLeast(0f)
            } else {
                0f
            }
        val showButton = hasAction && clampedButtonWidth > 0f && clampedButtonHeight > 0f
        val maxTextAndGapHeight =
            if (showButton) (contentHeight - clampedButtonHeight).coerceAtLeast(0f) else contentHeight

        // Choose how many wrapped lines fit cleanly above the action button (shrinking the gap only
        // when the safe content area is too short for the preferred gap).
        var visibleLines = lines
        var effectiveGap = if (showButton && visibleLines.isNotEmpty()) actionGapPx.coerceAtLeast(0f) else 0f
        if (visibleLines.isNotEmpty()) {
            val neededWithPreferredGap = visibleLines.size * safeLineHeight + effectiveGap
            if (neededWithPreferredGap > maxTextAndGapHeight) {
                var maxLines = visibleLines.size
                while (maxLines > 0 && maxLines * safeLineHeight > maxTextAndGapHeight) {
                    maxLines--
                }
                if (maxLines <= 0) {
                    visibleLines = emptyList()
                    effectiveGap = 0f
                } else {
                    if (maxLines < visibleLines.size) {
                        val kept = visibleLines.take(maxLines - 1)
                        val tail = ellipsizeLine(visibleLines[maxLines - 1] + "…")
                        visibleLines = kept + tail
                    }
                    // Recompute gap with the fitted line count, capped at preferred actionGapPx.
                    effectiveGap =
                        if (showButton) {
                            (maxTextAndGapHeight - visibleLines.size * safeLineHeight)
                                .coerceIn(0f, actionGapPx.coerceAtLeast(0f))
                        } else {
                            0f
                        }
                }
            }
        }

        val textBlockHeight = visibleLines.size * safeLineHeight
        val totalHeight = textBlockHeight + effectiveGap + clampedButtonHeight
        val blockTop =
            (contentTopPx + (contentHeight - totalHeight) / 2f)
                .coerceIn(contentTopPx, (contentBottomPx - totalHeight).coerceAtLeast(contentTopPx))

        val lineTops = List(visibleLines.size) { index -> blockTop + index * safeLineHeight }
        val actionBox =
            if (showButton) {
                val buttonTop =
                    (blockTop + textBlockHeight + effectiveGap)
                        .coerceIn(contentTopPx, (contentBottomPx - clampedButtonHeight).coerceAtLeast(contentTopPx))
                val buttonBottom = (buttonTop + clampedButtonHeight).coerceAtMost(contentBottomPx)
                val buttonLeft = (centreX - clampedButtonWidth / 2f).coerceAtLeast(contentLeftPx)
                val buttonRight = (centreX + clampedButtonWidth / 2f).coerceAtMost(contentRightPx)
                EmptyActionBox(
                    leftPx = buttonLeft,
                    topPx = buttonTop,
                    rightPx = buttonRight,
                    bottomPx = buttonBottom,
                )
            } else {
                null
            }
        return EmptyStateLayout(
            lines = visibleLines,
            lineTopsPx = lineTops,
            actionBox = actionBox,
        )
    }

    /**
     * Splits a clipboard row [cell] into a left paste card and a distinct right-side delete button
     * separated by [gapDp].
     */
    fun clipboardRowBoxes(
        cell: PanelBox,
        deleteWidthDp: Double,
        gapDp: Double,
    ): ClipboardRowBoxes {
        val deleteLeft = (cell.right - deleteWidthDp).coerceAtLeast(cell.left)
        val pasteRight = (deleteLeft - gapDp).coerceAtLeast(cell.left)
        return ClipboardRowBoxes(
            paste = PanelBox(left = cell.left, top = cell.top, right = pasteRight, bottom = cell.bottom),
            delete = PanelBox(left = deleteLeft, top = cell.top, right = cell.right, bottom = cell.bottom),
        )
    }
}

/** Hit and layout boxes of one clipboard row: left paste card and right delete button container. */
data class ClipboardRowBoxes(
    val paste: PanelBox,
    val delete: PanelBox,
)

/** Pixel bounds of the optional empty-state action button. */
data class EmptyActionBox(
    val leftPx: Float,
    val topPx: Float,
    val rightPx: Float,
    val bottomPx: Float,
) {
    val widthPx: Float get() = rightPx - leftPx
    val heightPx: Float get() = bottomPx - topPx
}

/** Result of a unified empty-state layout pass in pixel coordinates. */
data class EmptyStateLayout(
    val lines: List<String>,
    val lineTopsPx: List<Float>,
    val actionBox: EmptyActionBox?,
)
