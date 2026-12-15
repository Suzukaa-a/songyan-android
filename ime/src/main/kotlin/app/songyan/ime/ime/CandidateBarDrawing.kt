package app.songyan.ime.ime

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.text.TextUtils
import androidx.core.content.ContextCompat
import app.songyan.ime.candidate.CandidateBarDefinition
import app.songyan.ime.ime.CandidateBarView.Companion.FADE_MS
import app.songyan.ime.ime.CandidateBarView.Control
import app.songyan.ime.ime.CandidateBarView.Entry
import kotlin.math.max
import kotlin.math.min

/** A message in an otherwise empty row (preparing, unavailable). */
internal fun CandidateBarView.drawStatus(canvas: Canvas) {
    val text = status ?: return
    if (snapshot.candidates.isNotEmpty()) return
    paint.color = palette.muted
    paint.textSize = metrics.pinyinTextSizeSp * textScale
    paint.textAlign = Paint.Align.LEFT
    canvas.drawText(text, startPaddingPx, barPx / 2 - (paint.ascent() + paint.descent()) / 2, paint)
}

internal fun CandidateBarView.drawEntries(canvas: Canvas) {
    // The strip's viewport starts at the view's left edge; the grid's at its top.
    val origin = if (expanded) 0f else viewport.left.toFloat()
    val visibleStart = scroll + origin
    val visibleEnd = visibleStart + viewportExtent()
    if (expanded && style.expandedMode == CandidateBarDefinition.Expanded.Mode.ADAPTIVE) {
        drawTableRules(canvas, visibleStart, visibleEnd)
    }
    // Only the cells on screen are visited, however many pages the list has read.
    val count = minOf(entries.size, cells.size)
    var i = firstCellReaching(visibleStart)
    while (i < count) {
        val box = cells[i]
        if ((if (expanded) box.top else box.left) > visibleEnd) break
        drawChip(canvas, i)
        i++
    }
}

/**
 * The expanded table's faint rules: one above every row under the collapsed one, across the
 * width and down to the bottom of the area even below the last candidate, and one between two
 * cells of a row, short of its top and bottom. They show where each candidate's touch ends.
 */
internal fun CandidateBarView.drawTableRules(
    canvas: Canvas,
    visibleStart: Float,
    visibleEnd: Float,
) {
    // With nothing listed there is nothing to part: the side column's base alone marks the area.
    if (cells.isEmpty()) return
    paint.color = palette.divider
    paint.strokeWidth = max(1f, density / 2)
    val right = viewport.width().toFloat()
    // Rules sit in the middle of the gaps the appearance asks for, so they part the same cells
    // whatever the spacing.
    val rowGap = rowGapPx()
    val pitch = expandedRowPitch()
    var top = pitch - rowGap / 2
    while (top < visibleEnd) {
        if (top >= visibleStart) canvas.drawLine(0f, top, right, top, paint)
        top += pitch
    }
    val inset = 12 * density
    for (i in cells.indices) {
        val cell = cells[i]
        if ((!sideMode && cell.top < barPx) || cell.bottom < visibleStart || cell.top > visibleEnd) continue
        val next = cells.getOrNull(i + 1)
        if (next == null || next.top != cell.top) continue
        val x = (cell.right + next.left) / 2
        canvas.drawLine(x, cell.top + inset, x, cell.bottom - inset, paint)
    }
}

/** Compact leading Undo pill drawn beside post-commit prediction candidates. */
internal fun CandidateBarView.drawUndoButton(canvas: Canvas) {
    if (undoButtonRect.isEmpty) return
    val drop = candidateDropDp() * density
    val marginLeft = 8f * density
    val marginRight = 6f * density
    val padX = 9f * density
    val iconSize = (16f * density).toInt()
    val gap = 4f * density
    val radius = metrics.candidateChipRadiusDp * density
    val textSize = metrics.candidateTextSizeSp * textScale * 0.88f
    paint.textSize = textSize
    val fontHeight = paint.descent() - paint.ascent()
    CandidatePillBounds.computeVertical(
        boxTop = 0f,
        boxBottom = height.toFloat(),
        dropPx = drop,
        density = density,
        fontHeightPx = fontHeight,
        defaultInsetYDp = 6f,
    ) { top, bottom ->
        chipBounds.set(
            undoButtonRect.left + marginLeft,
            top,
            (undoButtonRect.right - marginRight).coerceAtLeast(undoButtonRect.left + marginLeft),
            bottom,
        )
    }
    paint.style = Paint.Style.FILL
    paint.color = if (downUndo) palette.pressed else palette.candidateSelectedBackground
    canvas.drawRoundRect(chipBounds, radius, radius, paint)
    val centerY = chipBounds.centerY()
    val icon = icon(R.drawable.ic_edit_undo)
    if (icon != null) {
        icon.setTint(palette.candidateSelectedText)
        val half = iconSize / 2
        val cx = (chipBounds.left + padX + half).toInt()
        val cy = centerY.toInt()
        icon.setBounds(cx - half, cy - half, cx + half, cy + half)
        icon.draw(canvas)
    }
    paint.color = palette.candidateSelectedText
    paint.textSize = textSize
    paint.textAlign = Paint.Align.LEFT
    val label = context.getString(R.string.ime_tool_panel_undo)
    canvas.drawText(
        label,
        chipBounds.left + padX + iconSize + gap,
        BarContentLine.hanCentredBaseline(paint, centerY),
        paint,
    )
    val x = undoButtonRect.right.toFloat()
    paint.color = palette.divider
    paint.strokeWidth = density
    canvas.drawLine(x, 12 * density + drop, x, height - 12 * density + drop, paint)
}

/**
 * The inline readings' section: its own clip and scroll, a fade at its end while more readings
 * follow, and the hairline fixed at its end, where the candidates begin.
 */
internal fun CandidateBarView.drawReadingSection(canvas: Canvas) {
    if (readingCells.isEmpty() || readingViewport.isEmpty) return
    val section = readingViewport.width().toFloat()
    val checkpoint = canvas.save()
    canvas.clipRect(readingViewport)
    canvas.translate(-readingScroll, 0f)
    drawReadings(canvas, readingScroll, readingScroll + section)
    canvas.restoreToCount(checkpoint)
    if (readingScroll < readingMaxScroll - 0.5f) drawFade(canvas, readingViewport.right.toFloat())
    val drop = candidateDropDp() * density
    val x = readingViewport.right.toFloat()
    paint.color = palette.divider
    paint.strokeWidth = density
    canvas.drawLine(x, 12 * density + drop, x, height - 12 * density + drop, paint)
}

/** The inline readings: drawn like chips, applied choices selected. */
internal fun CandidateBarView.drawReadings(
    canvas: Canvas,
    visibleStart: Float,
    visibleEnd: Float,
) {
    if (readingCells.isEmpty()) return
    val radius = metrics.candidateChipRadiusDp * density
    val textSize = metrics.candidateTextSizeSp * textScale
    paint.textAlign = Paint.Align.CENTER
    paint.textSize = textSize
    val fontHeight = paint.descent() - paint.ascent()
    val drop = candidateDropDp() * density
    for (i in readingCells.indices) {
        val box = readingCells[i]
        if (box.right < visibleStart || box.left > visibleEnd) continue
        val item = readings[i]
        // The same pill as a candidate's, so a chosen reading and the highlight look alike.
        CandidatePillBounds.compute(
            boxLeft = box.left,
            boxTop = box.top,
            boxRight = box.right,
            boxBottom = box.bottom,
            dropPx = drop,
            density = density,
            chipGapPx = chipGapPx,
            chipPaddingPx = chipPaddingPx,
            textSizePx = textSize,
            fontHeightPx = fontHeight,
        ) { left, top, right, bottom ->
            chipBounds.set(left, top, right, bottom)
        }
        if (item.selected) {
            paint.color = palette.candidateSelectedBackground
            canvas.drawRoundRect(chipBounds, radius, radius, paint)
        } else if (i == downReading) {
            paint.color = palette.pressed
            canvas.drawRoundRect(chipBounds, radius, radius, paint)
        }
        paint.color = if (item.selected) palette.candidateSelectedText else palette.text
        // Readings share the candidates' baseline, so the row reads as one line of text.
        canvas.drawText(
            item.label,
            box.centerX(),
            BarContentLine.hanCentredBaseline(paint, box.centerY()) + drop,
            paint,
        )
    }
    paint.textAlign = Paint.Align.LEFT
}

internal fun CandidateBarView.drawChip(
    canvas: Canvas,
    index: Int,
) {
    val box = cells[index]
    val entry = entries[index]
    val highlighted = highlightedAbsolute >= 0 && entry.absoluteIndex == highlightedAbsolute
    val pressedNow = index == down
    val fading = index == fadeCell && fadeAlpha > 0f
    val radius = metrics.candidateChipRadiusDp * density
    val textSize = metrics.candidateTextSizeSp * textScale
    // Measure at the candidate text size (a previous cell's comment may have left paint smaller).
    paint.textSize = textSize
    val fontHeight = paint.descent() - paint.ascent()
    // One pill rule in both states, expanding vertically and horizontally to enclose extra-large text.
    CandidatePillBounds.compute(
        boxLeft = box.left,
        boxTop = box.top,
        boxRight = box.right,
        boxBottom = box.bottom,
        dropPx = candidateDropDp() * density,
        density = density,
        chipGapPx = chipGapPx,
        chipPaddingPx = chipPaddingPx,
        textSizePx = textSize,
        fontHeightPx = fontHeight,
    ) { left, top, right, bottom ->
        chipBounds.set(left, top, right, bottom)
    }
    if (highlighted) {
        paint.color = palette.candidateSelectedBackground
        canvas.drawRoundRect(chipBounds, radius, radius, paint)
    }
    if (pressedNow || fading) {
        paint.color = palette.pressed
        val base = paint.alpha
        // Pressed is on at once; it only fades out after the finger lifts.
        if (!pressedNow) paint.alpha = (base * fadeAlpha).toInt()
        canvas.drawRoundRect(chipBounds, radius, radius, paint)
        paint.alpha = base
    }
    val checkpoint = canvas.save()
    canvas.clipRect(box)
    drawCandidateText(canvas, box, entry, if (highlighted) palette.candidateSelectedText else palette.text)
    canvas.restoreToCount(checkpoint)
    paint.textAlign = Paint.Align.LEFT
}

/**
 * Computes the highlight/press capsule around a candidate or reading cell so normal text keeps the
 * classic inset while extra-large text (or narrow cell padding) expands the capsule to enclose the
 * font cleanly without overflowing the cell.
 */
internal object CandidatePillBounds {
    const val DEFAULT_INSET_Y_DP = 5f
    const val MIN_OUTER_Y_DP = 1f
    const val MIN_TEXT_PAD_Y_DP = 3f
    const val MIN_TEXT_PAD_X_DP = 6f
    const val TEXT_PAD_X_FRACTION = 0.25f

    inline fun compute(
        boxLeft: Float,
        boxTop: Float,
        boxRight: Float,
        boxBottom: Float,
        dropPx: Float,
        density: Float,
        chipGapPx: Float,
        chipPaddingPx: Float,
        textSizePx: Float,
        fontHeightPx: Float,
        accept: (left: Float, top: Float, right: Float, bottom: Float) -> Unit,
    ) {
        val minTextPadX = maxOf(MIN_TEXT_PAD_X_DP * density, textSizePx * TEXT_PAD_X_FRACTION)
        val insetX = minOf(chipGapPx / 2f, (chipPaddingPx - minTextPadX).coerceAtLeast(0f))
        val left = boxLeft + insetX
        val right = (boxRight - insetX).coerceAtLeast(left)
        computeVertical(
            boxTop = boxTop,
            boxBottom = boxBottom,
            dropPx = dropPx,
            density = density,
            fontHeightPx = fontHeightPx,
            defaultInsetYDp = DEFAULT_INSET_Y_DP,
        ) { top, bottom ->
            accept(left, top, right, bottom)
        }
    }

    inline fun computeVertical(
        boxTop: Float,
        boxBottom: Float,
        dropPx: Float,
        density: Float,
        fontHeightPx: Float,
        defaultInsetYDp: Float = DEFAULT_INSET_Y_DP,
        accept: (top: Float, bottom: Float) -> Unit,
    ) {
        val boxHeight = (boxBottom - boxTop).coerceAtLeast(0f)
        val minOuterY = MIN_OUTER_Y_DP * density
        val maxTop = boxTop + minOuterY
        val maxBottom = (boxBottom - minOuterY).coerceAtLeast(maxTop)
        val availableHeight = (maxBottom - maxTop).coerceAtLeast(0f)

        val defaultHeight = (boxHeight - 2f * defaultInsetYDp * density).coerceAtLeast(0f)
        val neededHeight = fontHeightPx + 2f * MIN_TEXT_PAD_Y_DP * density
        val height = maxOf(defaultHeight, neededHeight).coerceAtMost(availableHeight)

        val centerY = (boxTop + boxBottom) / 2f + dropPx
        var top = centerY - height / 2f
        var bottom = centerY + height / 2f
        if (bottom > maxBottom) {
            bottom = maxBottom
            top = (bottom - height).coerceAtLeast(maxTop)
        } else if (top < maxTop) {
            top = maxTop
            bottom = (top + height).coerceAtMost(maxBottom)
        }
        accept(top, bottom)
    }
}

/**
 * One candidate: its text with the reading comment right behind it, centred in the cell. A text
 * is cut only when the cell was capped to the row's width, and then at the cell's real edge; the
 * measure that sized the cell is the same one that draws the text, so a candidate that fits is
 * never ellipsized.
 */
internal fun CandidateBarView.drawCandidateText(
    canvas: Canvas,
    box: RectF,
    entry: Entry,
    textColor: Int,
) {
    paint.textAlign = Paint.Align.LEFT
    paint.textSize = metrics.candidateTextSizeSp * textScale
    paint.color = textColor
    // Measured once when the entry joined the list, with this size and the paint's metrics.
    val textWidth = entry.textWidth
    val available = box.width() - chipPaddingPx * 2
    val baseline = BarContentLine.hanCentredBaseline(paint, box.centerY()) + candidateDropDp() * density
    if (textWidth > available + 0.5f) {
        textPaint.textSize = paint.textSize
        val fitted = TextUtils.ellipsize(entry.text, textPaint, available, TextUtils.TruncateAt.END).toString()
        canvas.drawText(fitted, box.left + chipPaddingPx, baseline, paint)
        return
    }
    val commentSize = metrics.candidateCommentTextSizeSp * textScale
    val showComment = showsComment(entry)
    val commentWidth = if (showComment) entry.commentWidth else 0f
    val groupGap = if (showComment) chipGapPx / 2 else 0f
    val total = textWidth + groupGap + commentWidth
    val x = max(box.left + chipPaddingPx, box.centerX() - total / 2)
    paint.textSize = metrics.candidateTextSizeSp * textScale
    canvas.drawText(entry.text, x, baseline, paint)
    if (!showComment) return
    paint.textSize = commentSize
    paint.color = if (textColor == palette.candidateSelectedText) textColor else palette.muted
    val commentBaseline = BarContentLine.hanCentredBaseline(paint, box.centerY()) + candidateDropDp() * density
    canvas.drawText(entry.comment, x + textWidth + groupGap, commentBaseline, paint)
}

/** How far collapsed candidate text sits below its row's centre; see [BarContentLine]. */
internal fun CandidateBarView.candidateDropDp(): Float =
    // Expanded too, so the grid's first row keeps the collapsed row's baseline.
    BarContentBox.dropDp(underReadingRow && !expanded)

internal fun CandidateBarView.drawControls(canvas: Canvas) {
    if (expanded && controlCells.isNotEmpty()) {
        // A hairline sets the fixed column apart from the scrolling grid.
        paint.color = palette.divider
        paint.strokeWidth = density
        canvas.drawLine(viewport.right.toFloat(), 0f, viewport.right.toFloat(), height.toFloat(), paint)
    }
    // The controls drop with the candidate text so the expand control lines up with it.
    val checkpoint = canvas.save()
    canvas.translate(0f, candidateDropDp() * density)
    for ((i, control) in controls.withIndex()) {
        val box = controlCells.getOrNull(i) ?: continue
        val pressedNow = downControl == i
        val fading = fadeControl == i && fadeAlpha > 0f
        if (pressedNow || fading) {
            val radius = metrics.candidateChipRadiusDp * density
            chipBounds.set(
                box.left + 4 * density,
                box.top + 5 * density,
                box.right - 4 * density,
                box.bottom - 5 * density,
            )
            paint.color = palette.pressed
            val base = paint.alpha
            if (!pressedNow) paint.alpha = (base * fadeAlpha).toInt()
            canvas.drawRoundRect(chipBounds, radius, radius, paint)
            paint.alpha = base
        }
        drawControlIcon(canvas, box, control)
    }
    canvas.restoreToCount(checkpoint)
}

internal fun CandidateBarView.drawControlIcon(
    canvas: Canvas,
    box: Rect,
    control: Control,
) {
    if (control == Control.EXPAND) {
        paint.color = palette.muted
        drawPanelIcon(canvas, box)
        return
    }
    val drawable = icon(control.iconRes) ?: return
    drawable.setTint(palette.muted)
    val half = iconPx / 2
    drawable.setBounds(box.centerX() - half, box.centerY() - half, box.centerX() + half, box.centerY() + half)
    drawable.draw(canvas)
}

internal fun CandidateBarView.icon(res: Int): Drawable? =
    icons.getOrPut(res) { ContextCompat.getDrawable(context, res)?.mutate() ?: return null }

/** Three columns by two rows of dots: the whole candidate page. */
internal fun CandidateBarView.drawPanelIcon(
    canvas: Canvas,
    box: Rect,
) {
    val dot = 1.5f * density
    val gap = 4.5f * density
    for (row in 0..1) {
        for (column in 0..2) {
            canvas.drawCircle(
                box.exactCenterX() + (column - 1) * gap,
                box.exactCenterY() + (row - 0.5f) * gap,
                dot,
                paint,
            )
        }
    }
}

/**
 * While the strip continues past its viewport, its last [END_FADE_DP] fade into the keyboard colour.
 * The cells are clipped at the expand control's edge and never drawn under it; the fade makes a cut
 * candidate read as one that continues rather than as a glyph hidden behind the control.
 */
internal fun CandidateBarView.drawEndFade(canvas: Canvas) {
    if (expanded || entries.isEmpty() || scroll >= maxScroll() - 0.5f) return
    drawFade(canvas, viewport.right.toFloat())
}

/** Once the strip has scrolled, its first [END_FADE_DP] fade too, so a cut cell never abuts the hairline. */
internal fun CandidateBarView.drawStartFade(canvas: Canvas) {
    if (expanded || entries.isEmpty() || scroll <= 0.5f) return
    val edge = viewport.left.toFloat()
    val checkpoint = canvas.save()
    canvas.scale(-1f, 1f, edge, 0f)
    drawFade(canvas, edge)
    canvas.restoreToCount(checkpoint)
}

/**
 * A fade into the keyboard colour over the [END_FADE_DP] left of [edge], the full row height. Over a
 * skin's gradient or picture the fade erases the row inside the layer [CandidateBarView.onDraw] opened
 * instead, so the background shows through rather than a band of panel colour. The shader lives in the
 * fade's own coordinates, so it is rebuilt only when the colour or the density changes, never per
 * frame or per edge.
 */
internal fun CandidateBarView.drawFade(
    canvas: Canvas,
    edge: Float,
) {
    val fade = END_FADE_DP * density
    val erases = palette.surface == 0
    val colour = if (erases) ERASE_COLOUR else palette.background
    if (fade != endFadeWidth || colour != endFadeColor) {
        endFadeWidth = fade
        endFadeColor = colour
        endFadePaint.shader =
            LinearGradient(-fade, 0f, 0f, 0f, colour and 0x00FFFFFF, colour, Shader.TileMode.CLAMP)
    }
    endFadePaint.xfermode = if (erases) ERASE else null
    val checkpoint = canvas.save()
    canvas.translate(edge, 0f)
    canvas.drawRect(-fade, 0f, 0f, height.toFloat(), endFadePaint)
    canvas.restoreToCount(checkpoint)
}

/** Only the alpha of an erasing fade matters. */
private const val ERASE_COLOUR = 0xFF000000.toInt()

private val ERASE = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)

/** How much of a section's end fades out while more of it follows. */
private const val END_FADE_DP = 16f

internal fun CandidateBarView.drawEdgeEffects(canvas: Canvas) {
    if (startEdge.isFinished && endEdge.isFinished) return
    startEdge.color = palette.muted
    endEdge.color = palette.muted
    var more = false
    val checkpoint = canvas.save()
    canvas.clipRect(viewport)
    if (expanded) {
        val w = viewport.width()
        val h = viewport.height()
        if (!startEdge.isFinished) {
            startEdge.setSize(w, h)
            more = startEdge.draw(canvas) || more
        }
        if (!endEdge.isFinished) {
            val save = canvas.save()
            canvas.translate(-w.toFloat(), h.toFloat())
            canvas.rotate(180f, w.toFloat(), 0f)
            endEdge.setSize(w, h)
            more = endEdge.draw(canvas) || more
            canvas.restoreToCount(save)
        }
    } else {
        val w = viewport.width()
        val h = viewport.height()
        if (!startEdge.isFinished) {
            val save = canvas.save()
            canvas.rotate(270f)
            canvas.translate(-h.toFloat(), 0f)
            startEdge.setSize(h, w)
            more = startEdge.draw(canvas) || more
            canvas.restoreToCount(save)
        }
        if (!endEdge.isFinished) {
            val save = canvas.save()
            canvas.rotate(90f)
            canvas.translate(0f, -w.toFloat())
            endEdge.setSize(h, w)
            more = endEdge.draw(canvas) || more
            canvas.restoreToCount(save)
        }
    }
    canvas.restoreToCount(checkpoint)
    if (more) postInvalidateOnAnimation()
}

internal fun CandidateBarView.drawNotice(
    canvas: Canvas,
    text: String,
) {
    paint.textSize = metrics.pinyinTextSizeSp * textScale
    val width = min(paint.measureText(text) + startPaddingPx * 2, this.width.toFloat())
    val left = (this.width - width) / 2
    chipBounds.set(left, barPx * 0.15f, left + width, barPx * 0.85f)
    paint.color = palette.popupBackground
    paint.setShadowLayer(metrics.popupElevationDp * density / 2, 0f, density, palette.popupShadow)
    canvas.drawRoundRect(chipBounds, metrics.popupRadiusDp * density, metrics.popupRadiusDp * density, paint)
    paint.clearShadowLayer()
    paint.color = palette.text
    paint.textAlign = Paint.Align.CENTER
    canvas.drawText(text, this.width / 2f, barPx / 2 - (paint.ascent() + paint.descent()) / 2, paint)
    paint.textAlign = Paint.Align.LEFT
}

/** The pressed candidate's characters, floating over the chips it came from. */
internal fun CandidateBarView.drawStrip(canvas: Canvas) {
    val open = popup ?: return
    val cells = popupCells
    if (cells.isEmpty()) return
    val strip = RectF(cells.first())
    val last = cells.last()
    strip.set(
        cells.first().left - chipGapPx / 2,
        3 * density,
        last.right + chipGapPx / 2,
        barPx - 3 * density,
    )
    paint.color = palette.popupBackground
    paint.setShadowLayer(metrics.popupElevationDp * density, 0f, 2 * density, palette.popupShadow)
    canvas.drawRoundRect(strip, metrics.popupRadiusDp * density, metrics.popupRadiusDp * density, paint)
    paint.clearShadowLayer()
    for ((i, cell) in cells.withIndex()) {
        if (i == popupDown) {
            paint.color = palette.popupSelected
            chipBounds.set(
                cell.left + 2 * density,
                cell.top + 2 * density,
                cell.right - 2 * density,
                cell.bottom - 2 * density,
            )
            canvas.drawRoundRect(
                chipBounds,
                metrics.candidateChipRadiusDp * density,
                metrics.candidateChipRadiusDp * density,
                paint,
            )
        }
        paint.color = palette.text
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = metrics.candidateTextSizeSp * textScale
        canvas.drawText(
            open.chars[i],
            cell.exactCenterX(),
            cell.exactCenterY() - (paint.ascent() + paint.descent()) / 2,
            paint,
        )
    }
    paint.textAlign = Paint.Align.LEFT
}

/** The one-action menu a long press leaves where the candidate was. */
internal fun CandidateBarView.drawMenu(canvas: Canvas) {
    val open = menu ?: return
    paint.color = palette.popupBackground
    paint.setShadowLayer(metrics.popupElevationDp * density, 0f, 2 * density, palette.popupShadow)
    canvas.drawRoundRect(open.rect, metrics.popupRadiusDp * density, metrics.popupRadiusDp * density, paint)
    paint.clearShadowLayer()
    if (menuDown) {
        paint.color = palette.popupSelected
        chipBounds.set(open.rect)
        chipBounds.inset(2 * density, 2 * density)
        canvas.drawRoundRect(
            chipBounds,
            metrics.candidateChipRadiusDp * density,
            metrics.candidateChipRadiusDp * density,
            paint,
        )
    }
    paint.color = palette.text
    paint.textAlign = Paint.Align.CENTER
    paint.textSize = metrics.candidateTextSizeSp * textScale
    canvas.drawText(
        context.getString(R.string.ime_candidate_delete_word),
        open.rect.centerX(),
        open.rect.centerY() - (paint.ascent() + paint.descent()) / 2,
        paint,
    )
    paint.textAlign = Paint.Align.LEFT
}

// ---- press feedback ------------------------------------------------------------------------

/** The pressed fill of a released cell or control fades out over 150 ms. */
internal fun CandidateBarView.beginFade(
    cell: Int,
    control: Int,
) {
    if (cell < 0 && control < 0) return
    fadeAnimator?.cancel()
    fadeAnimator = null
    if (!ImeMotion.enabled || !isAttachedToWindow) {
        fadeCell = -1
        fadeControl = -1
        fadeAlpha = 0f
        return
    }
    fadeCell = cell
    fadeControl = control
    fadeAlpha = 1f
    fadeAnimator =
        ValueAnimator.ofFloat(1f, 0f).apply {
            // A platform animator already applies the system animator duration scale.
            duration = FADE_MS
            addUpdateListener {
                fadeAlpha = it.animatedValue as Float
                invalidate()
            }
            addListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        fadeCell = -1
                        fadeControl = -1
                        fadeAlpha = 0f
                        fadeAnimator = null
                        invalidate()
                    }
                },
            )
            start()
        }
}

internal val Control.iconRes: Int
    get() =
        when (this) {
            Control.EXPAND -> 0
            Control.BACK -> R.drawable.ic_candidate_collapse
            Control.BACKSPACE -> R.drawable.ic_candidate_delete
            Control.RETYPE -> R.drawable.ic_candidate_clear
        }

internal val Control.labelRes: Int
    get() =
        when (this) {
            Control.EXPAND -> R.string.ime_expand
            Control.BACK -> R.string.ime_candidate_back
            Control.BACKSPACE -> R.string.ime_delete
            Control.RETYPE -> R.string.ime_clear
        }
