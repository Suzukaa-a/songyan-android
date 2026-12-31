package app.songyan.ime.ime

import android.graphics.Rect
import android.graphics.RectF
import app.songyan.ime.candidate.CandidateBarDefinition
import app.songyan.ime.ime.CandidateBarView.Control
import app.songyan.ime.ime.CandidateBarView.Entry

/**
 * The controls that currently exist: expanded, the fixed column; collapsed, the expand control, kept
 * whenever there are candidates so the strip's end never moves.
 */
internal fun CandidateBarView.controlList(): List<Control> =
    when {
        sideMode -> emptyList()
        expanded -> listOf(Control.BACK, Control.BACKSPACE, Control.RETYPE)
        else -> if (expandable) listOf(Control.EXPAND) else emptyList()
    }

/**
 * Measures entries from [startIndex] onward that are not yet measured at the current text size:
 * once when an entry joins the list, again only after the text size changes. Layout and drawing
 * read the stored widths.
 */
internal fun CandidateBarView.measureEntries(startIndex: Int = 0) {
    val textSize = metrics.candidateTextSizeSp * textScale
    val commentSize = metrics.candidateCommentTextSizeSp * textScale
    val sizeChanged = textSize != measuredTextSize || commentSize != measuredCommentSize
    if (sizeChanged) {
        measureGeneration++
        measuredTextSize = textSize
        measuredCommentSize = commentSize
    }
    val generation = measureGeneration
    val from = if (sizeChanged) 0 else startIndex.coerceIn(0, entries.size)
    for (i in from until entries.size) {
        val entry = entries[i]
        if (entry.measuredFor == generation) continue
        textPaint.textSize = textSize
        entry.textWidth = EmojiWidth.measure(textPaint, entry.text, textSize)
        if (entry.comment.isNotEmpty()) {
            textPaint.textSize = commentSize
            entry.commentWidth = textPaint.measureText(entry.comment)
        } else {
            entry.commentWidth = 0f
        }
        entry.measuredFor = generation
    }
}

/** Snapshot of the layout parameters and tail cursor used to append tail pages without rebuilding from 0. */
internal class TailLayoutState(
    val expanded: Boolean,
    val sideMode: Boolean,
    val expandable: Boolean,
    val reservesToolCell: Boolean,
    val hasUndoButton: Boolean,
    val expandedMode: CandidateBarDefinition.Expanded.Mode,
    val columns: Int,
    val width: Int,
    val height: Int,
    val showComments: Boolean,
    val collapsedComments: Boolean,
    val measureGeneration: Int,
    val measuredTextSize: Float,
    val measuredCommentSize: Float,
    val barPx: Float,
    val cellSpacingPx: Float,
    val columnGapPx: Float,
    val rowGapPx: Float,
    val stripInsetPx: Float,
    val minChipWidthPx: Float,
    val chipPaddingPx: Float,
    val chipGapPx: Float,
    val collapsedStartInset: Float = 0f,
    var collapsedNextLeft: Float = 0f,
    var adaptiveTableState: ExpandedFlowLayout.TableState? = null,
)

/** The width an entry asks for: its text, the reading comment behind it, and the cell padding. */
internal fun CandidateBarView.chipWidth(entry: Entry): Float =
    ChipWidth.of(entry.textWidth, entry.commentWidth, showsComment(entry), chipGapPx, chipPaddingPx)

/**
 * Whether [entry]'s comment is drawn and counted: never when the user turned comments off, always
 * when expanded, by the user's choice in the row.
 */
internal fun CandidateBarView.showsComment(entry: Entry): Boolean =
    entry.comment.isNotEmpty() && showComments && (expanded || collapsedComments)

/**
 * Candidate text width with each emoji counted at most one em, a Chinese character's width. An
 * emoji font's advance is about a quarter wider; counted as is, an emoji spanned two table columns
 * among single characters and its strip cell stood out wider. The cell padding takes the
 * difference. The iOS keyboard budgets an emoji the same.
 */
internal object EmojiWidth {
    fun measure(
        paint: android.graphics.Paint,
        text: String,
        em: Float,
    ): Float {
        val measured = paint.measureText(text)
        if (text.none { it.isSurrogate() || it.code in 0x2000..0x32FF || it.code == 0xFE0F }) return measured
        val graphemes =
            android.icu.text.BreakIterator
                .getCharacterInstance()
        graphemes.setText(text)
        var excess = 0f
        var start = graphemes.first()
        var end = graphemes.next()
        while (end != android.icu.text.BreakIterator.DONE) {
            val grapheme = text.substring(start, end)
            if (isEmoji(grapheme)) excess += (paint.measureText(grapheme) - em).coerceAtLeast(0f)
            start = end
            end = graphemes.next()
        }
        return measured - excess
    }

    /** A text-default symbol (©, ❤, a digit) is an emoji only with a selector or in a sequence. */
    private fun isEmoji(grapheme: String): Boolean {
        val first = grapheme.codePointAt(0)
        if (first in 0x2E81..0x1EFFF) return false
        return android.icu.lang.UCharacter
            .hasBinaryProperty(first, android.icu.lang.UProperty.EMOJI_PRESENTATION) ||
            (
                android.icu.lang.UCharacter
                    .hasBinaryProperty(first, android.icu.lang.UProperty.EMOJI) &&
                    grapheme.codePointCount(0, grapheme.length) > 1
            )
    }
}

/** The cell width rule, apart from the view so it can be tested without one. */
internal object ChipWidth {
    fun of(
        textWidth: Float,
        commentWidth: Float,
        showComment: Boolean,
        gap: Float,
        padding: Float,
    ): Float = textWidth + (if (showComment) gap / 2 + commentWidth else 0f) + padding * 2
}

/**
 * The collapsed strip: every candidate read so far at its own width, left of the expand control; a
 * chip sliding under the control is clipped, never drawn over it. Inline readings, when there are
 * any, take a section of their own at the start ([InlineStrip]); the candidates start right after
 * its hairline and scroll on their own, so readings never push them out of view.
 */
internal fun CandidateBarView.layoutCollapsed() {
    val toolCells = if (reservesToolCell) 1 else 0
    val right = (width - (controls.size + toolCells) * controlWidthPx).toInt().coerceAtLeast(0)
    val undoSplit = layoutUndoButton(right)
    val sections = layoutReadings((right - undoSplit).coerceAtLeast(0).toFloat())
    val split = undoSplit + sections.readingWidth.toInt()
    readingViewport.set(undoSplit, 0, split, height)
    readingScroll = readingScroll.coerceIn(0f, sections.readingMaxScroll)
    readingMaxScroll = sections.readingMaxScroll
    viewport.set(split, 0, right.coerceAtLeast(split), height)
    val startInset = if (split > 0) (chipPaddingPx - chipGapPx / 2).coerceAtLeast(0f) else stripInsetPx
    val layout =
        CollapsedRowLayout.append(
            startIndex = 0,
            endIndex = entries.size,
            widthAt = { chipWidth(entries[it]) },
            startLeft = startInset,
            available = viewport.width().toFloat(),
            // After the hairline, as much room as a reading's own padding leaves before it.
            start = startInset,
            end = stripInsetPx,
            gap = cellSpacingPx,
            minWidth = minChipWidthPx,
        )
    contentExtent = layout.contentWidth
    val origin = viewport.left.toFloat()
    mutableCells.clear()
    mutableCells.ensureCapacity(layout.lefts.size)
    for (i in layout.lefts.indices) {
        mutableCells.add(
            RectF(origin + layout.lefts[i], 0f, origin + layout.lefts[i] + layout.widths[i], height.toFloat()),
        )
    }
    controlCells = controlRects()
    tailLayoutState =
        captureTailLayoutState(
            collapsedStartInset = startInset,
            collapsedNextLeft = layout.nextLeft,
        )
}

/** Reserves a compact leading Undo button beside post-commit prediction candidates. */
internal fun CandidateBarView.layoutUndoButton(availableRight: Int): Int {
    if (!hasUndoButton || availableRight <= 0) {
        undoButtonRect.setEmpty()
        return 0
    }
    textPaint.textSize = metrics.candidateTextSizeSp * textScale * 0.88f
    val label = context.getString(R.string.ime_tool_panel_undo)
    val iconPx = (16f * density).toInt()
    val gapPx = (4f * density).toInt()
    val padPx = (9f * density).toInt()
    val marginLeft = (8f * density).toInt()
    val marginRight = (6f * density).toInt()
    val pillWidth = padPx + iconPx + gapPx + textPaint.measureText(label).toInt() + padPx
    val total = (marginLeft + pillWidth + marginRight).coerceAtMost((availableRight * 0.42f).toInt())
    if (total <= marginLeft + marginRight) {
        undoButtonRect.setEmpty()
        return 0
    }
    undoButtonRect.set(0, 0, total, height)
    return total
}

/**
 * Lays the inline readings out at the start of a row [available] wide and returns their section.
 * A reading cell has the same padding, minimum width and start inset as a candidate cell, so
 * readings and candidates keep one rhythm, and covers the row's whole height.
 */
internal fun CandidateBarView.layoutReadings(available: Float): InlineStrip.Sections {
    if (readings.isEmpty()) {
        readingCells = emptyList()
        return InlineStrip.sections(emptyList(), 0f, available)
    }
    textPaint.textSize = metrics.candidateTextSizeSp * textScale
    val layout =
        ReadingCells.layout(
            readings.map { textPaint.measureText(it.label) },
            stripInsetPx,
            chipPaddingPx,
            minChipWidthPx,
        )
    readingCells =
        layout.lefts.indices.map { i ->
            RectF(layout.lefts[i], 0f, layout.lefts[i] + layout.widths[i], height.toFloat())
        }
    return InlineStrip.sections(layout.widths, stripInsetPx, available)
}

/** The controls in a row at the right end of the strip, each a full touch target. */
internal fun CandidateBarView.controlRects(): List<Rect> {
    var left = viewport.right + if (reservesToolCell) controlWidthPx.toInt() else 0
    val step = controlWidthPx.toInt()
    return controls.map { Rect(left, 0, left + step, height).also { left += step } }
}

/**
 * The expanded grid: candidates in rows of one touch-target height, left of a fixed column that holds
 * Back, Backspace and Retype. The appearance chooses flowing rows, a single column or a column grid.
 */
internal fun CandidateBarView.layoutExpanded() {
    val column = if (sideMode) 0f else columnWidthPx
    undoButtonRect.setEmpty()
    readingCells = emptyList()
    readingViewport.setEmpty()
    viewport.set(0, 0, (width - column).toInt(), height)
    val gapX = style.columnGapDp * density
    val gapY = rowGapPx()
    var adaptiveState: ExpandedFlowLayout.TableState? = null
    val layoutCells: List<ExpandedFlowLayout.Cell>
    when (style.expandedMode) {
        CandidateBarDefinition.Expanded.Mode.ADAPTIVE -> {
            val result =
                ExpandedFlowLayout.tableWithState(
                    count = entries.size,
                    widthAt = { chipWidth(entries[it]) },
                    available = viewport.width().toFloat(),
                    rowHeight = barPx,
                    minWidth = minChipWidthPx,
                    start = stripInsetPx,
                    end = stripInsetPx,
                    // Row 1 is the collapsed row, so it keeps the collapsed spacing.
                    firstRowGap = cellSpacingPx,
                    stripRow = !sideMode,
                    gap = gapX,
                    rowGap = gapY,
                )
            contentExtent = result.contentHeight
            layoutCells = result.cells
            adaptiveState = result.state
        }
        CandidateBarDefinition.Expanded.Mode.LIST -> {
            val result =
                ExpandedFlowLayout.columns(entries.size, 1, viewport.width().toFloat(), gapX, barPx, gapY)
            contentExtent = result.contentHeight
            layoutCells = result.cells
        }
        CandidateBarDefinition.Expanded.Mode.GRID -> {
            val result =
                ExpandedFlowLayout.columns(
                    entries.size,
                    style.columns,
                    viewport.width().toFloat(),
                    gapX,
                    barPx,
                    gapY,
                )
            contentExtent = result.contentHeight
            layoutCells = result.cells
        }
    }
    mutableCells.clear()
    mutableCells.ensureCapacity(layoutCells.size)
    for (cell in layoutCells) {
        mutableCells.add(RectF(cell.left, cell.top, cell.right, cell.bottom))
    }
    val slot = height / controls.size.coerceAtLeast(1)
    controlCells =
        controls.indices.map { i ->
            Rect(viewport.right, i * slot, width, if (i == controls.lastIndex) height else (i + 1) * slot)
        }
    tailLayoutState = captureTailLayoutState(adaptiveTableState = adaptiveState)
}

/**
 * Incrementally measures and lays out only the newly appended entries `[startIndex, entries.size)`.
 * Returns false when a full [CandidateBarView.rebuild] is required (e.g. configuration changed,
 * text size changed, or adaptive table column sizing has not stabilized yet).
 */
internal fun CandidateBarView.appendTail(startIndex: Int): Boolean {
    if (width <= 0 || startIndex <= 0 || startIndex != mutableCells.size || entries.size <= startIndex) {
        return false
    }
    val state = tailLayoutState ?: return false
    val textSize = metrics.candidateTextSizeSp * textScale
    val commentSize = metrics.candidateCommentTextSizeSp * textScale
    if (!state.matches(this, textSize, commentSize)) return false
    if (expanded &&
        style.expandedMode == CandidateBarDefinition.Expanded.Mode.ADAPTIVE &&
        state.adaptiveTableState == null
    ) {
        return false
    }
    measureEntries(startIndex)
    if (expanded) {
        val gapX = style.columnGapDp * density
        val gapY = rowGapPx()
        when (style.expandedMode) {
            CandidateBarDefinition.Expanded.Mode.ADAPTIVE -> {
                val tableState = state.adaptiveTableState ?: return false
                val result =
                    ExpandedFlowLayout.appendTable(
                        state = tableState,
                        totalCount = entries.size,
                        widthAt = { chipWidth(entries[it]) },
                        rowHeight = barPx,
                        minWidth = minChipWidthPx,
                        gap = gapX,
                        rowGap = gapY,
                    )
                while (mutableCells.size > result.replaceFrom) {
                    mutableCells.removeAt(mutableCells.lastIndex)
                }
                mutableCells.ensureCapacity(entries.size)
                for (cell in result.cells) {
                    mutableCells.add(RectF(cell.left, cell.top, cell.right, cell.bottom))
                }
                contentExtent = result.contentHeight
                state.adaptiveTableState = result.state
            }
            CandidateBarDefinition.Expanded.Mode.LIST -> {
                val result =
                    ExpandedFlowLayout.appendColumns(
                        startIndex = startIndex,
                        totalCount = entries.size,
                        columns = 1,
                        available = viewport.width().toFloat(),
                        gap = gapX,
                        rowHeight = barPx,
                        rowGap = gapY,
                    )
                mutableCells.ensureCapacity(entries.size)
                for (cell in result.cells) {
                    mutableCells.add(RectF(cell.left, cell.top, cell.right, cell.bottom))
                }
                contentExtent = result.contentHeight
            }
            CandidateBarDefinition.Expanded.Mode.GRID -> {
                val result =
                    ExpandedFlowLayout.appendColumns(
                        startIndex = startIndex,
                        totalCount = entries.size,
                        columns = style.columns,
                        available = viewport.width().toFloat(),
                        gap = gapX,
                        rowHeight = barPx,
                        rowGap = gapY,
                    )
                mutableCells.ensureCapacity(entries.size)
                for (cell in result.cells) {
                    mutableCells.add(RectF(cell.left, cell.top, cell.right, cell.bottom))
                }
                contentExtent = result.contentHeight
            }
        }
    } else {
        val tail =
            CollapsedRowLayout.append(
                startIndex = startIndex,
                endIndex = entries.size,
                widthAt = { chipWidth(entries[it]) },
                startLeft = state.collapsedNextLeft,
                available = viewport.width().toFloat(),
                start = state.collapsedStartInset,
                end = stripInsetPx,
                gap = cellSpacingPx,
                minWidth = minChipWidthPx,
            )
        val origin = viewport.left.toFloat()
        mutableCells.ensureCapacity(entries.size)
        for (i in tail.lefts.indices) {
            mutableCells.add(
                RectF(origin + tail.lefts[i], 0f, origin + tail.lefts[i] + tail.widths[i], height.toFloat()),
            )
        }
        contentExtent = tail.contentWidth
        state.collapsedNextLeft = tail.nextLeft
    }
    scroll = scroll.coerceIn(0f, maxScroll())
    return true
}

private fun CandidateBarView.captureTailLayoutState(
    collapsedStartInset: Float = 0f,
    collapsedNextLeft: Float = 0f,
    adaptiveTableState: ExpandedFlowLayout.TableState? = null,
): TailLayoutState =
    TailLayoutState(
        expanded = expanded,
        sideMode = sideMode,
        expandable = expandable,
        reservesToolCell = reservesToolCell,
        hasUndoButton = hasUndoButton,
        expandedMode = style.expandedMode,
        columns = style.columns,
        width = width,
        height = height,
        showComments = showComments,
        collapsedComments = collapsedComments,
        measureGeneration = measureGeneration,
        measuredTextSize = measuredTextSize,
        measuredCommentSize = measuredCommentSize,
        barPx = barPx,
        cellSpacingPx = cellSpacingPx,
        columnGapPx = style.columnGapDp * density,
        rowGapPx = rowGapPx(),
        stripInsetPx = stripInsetPx,
        minChipWidthPx = minChipWidthPx,
        chipPaddingPx = chipPaddingPx,
        chipGapPx = chipGapPx,
        collapsedStartInset = collapsedStartInset,
        collapsedNextLeft = collapsedNextLeft,
        adaptiveTableState = adaptiveTableState,
    )

private fun TailLayoutState.matches(
    view: CandidateBarView,
    textSize: Float,
    commentSize: Float,
): Boolean =
    expanded == view.expanded &&
        sideMode == view.sideMode &&
        expandable == view.expandable &&
        reservesToolCell == view.reservesToolCell &&
        hasUndoButton == view.hasUndoButton &&
        expandedMode == view.style.expandedMode &&
        columns == view.style.columns &&
        width == view.width &&
        height == view.height &&
        showComments == view.showComments &&
        collapsedComments == view.collapsedComments &&
        measureGeneration == view.measureGeneration &&
        measuredTextSize == textSize &&
        measuredCommentSize == commentSize &&
        barPx == view.barPx &&
        cellSpacingPx == view.cellSpacingPx &&
        columnGapPx == view.style.columnGapDp * view.density &&
        rowGapPx == view.rowGapPx() &&
        stripInsetPx == view.stripInsetPx &&
        minChipWidthPx == view.minChipWidthPx &&
        chipPaddingPx == view.chipPaddingPx &&
        chipGapPx == view.chipGapPx

internal fun CandidateBarView.rowGapPx(): Float = style.rowGapDp * density

/** Distance from one expanded row's top to the next. */
internal fun CandidateBarView.expandedRowPitch(): Float = barPx + rowGapPx()

internal fun CandidateBarView.viewportExtent(): Float =
    if (expanded) viewport.height().toFloat() else viewport.width().toFloat()

internal fun CandidateBarView.maxScroll(): Float = (contentExtent - viewportExtent()).coerceAtLeast(0f)

/** Where cell [index] starts along the scroll axis, in content coordinates. */
internal fun CandidateBarView.cellStart(index: Int): Float = cells[index].let { if (expanded) it.top else it.left }

/**
 * The first cell whose far edge reaches past [from] along the scroll axis. Cells are in list order
 * and their far edges never decrease along it (a strip runs left to right, the grid top to bottom),
 * so a binary search finds it and drawing touches only the cells on screen.
 */
internal fun CandidateBarView.firstCellReaching(from: Float): Int {
    var low = 0
    var high = cells.size
    while (low < high) {
        val mid = (low + high) ushr 1
        val box = cells[mid]
        if ((if (expanded) box.bottom else box.right) < from) low = mid + 1 else high = mid
    }
    return low
}

/** The first cell at least partly on screen, or -1 with none. */
internal fun CandidateBarView.firstVisibleCell(): Int {
    if (cells.isEmpty()) return -1
    val origin = if (expanded) 0f else viewport.left.toFloat()
    return firstCellReaching(scroll + origin).takeIf { it < cells.size } ?: -1
}
