package app.songyan.ime.ime.panels

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.OverScroller
import app.songyan.ime.content.QuickContentPanelLayout
import app.songyan.ime.ime.AccessibleCanvasView
import app.songyan.ime.ime.FeedbackKind
import app.songyan.ime.ime.FloatingPanelChrome
import app.songyan.ime.ime.ImeText
import app.songyan.ime.ime.KeyNames
import app.songyan.ime.ime.KeyboardDesignTokens
import app.songyan.ime.ime.KeyboardPalette
import app.songyan.ime.ime.PanelIcon
import app.songyan.ime.ime.R
import kotlin.math.abs
import kotlin.math.min

/**
 * Shared chrome of the quick-content panels that replace the key area.
 *
 * Every panel is a title bar with a close button, an optional leading rail of choices (the way
 * the nine-key symbol page does it) and a scrolling content area. The vertical budget comes from
 * [QuickContentPanelLayout], the single place that decides how much room each band gets, so no
 * panel can overflow a short landscape window.
 *
 * Subclasses only supply the rail labels, the content cells and how a cell is drawn; measuring,
 * scrolling, hit testing and the accessibility node per item live here. The view never reads
 * files: the owner pushes data in and calls [invalidate].
 */
abstract class QuickContentPanelView(
    context: Context,
) : AccessibleCanvasView(context) {
    protected val density: Float = resources.displayMetrics.density

    /** Key names drawn on the panel's own keys; see [KeyNames]. */
    internal val keyNames = KeyNames(context)
    protected val textScale: Float = ImeText.scale(resources)

    /** Re-read by [refreshAppearance]: a day/night switch must reach a panel built earlier. */
    protected var palette: KeyboardPalette = KeyboardPalette.from(context)
    protected var metrics: KeyboardDesignTokens = palette.tokens
    protected val paint: Paint = Paint(Paint.ANTI_ALIAS_FLAG)
    protected val closeIcon = PanelIcon(context, R.drawable.ic_close)

    /** Shared drawing rectangle; subclasses own it inside their draw call. */
    protected val rect: RectF = RectF()
    private val bannerPath = Path()

    /** Whether this panel is hosted inside the floating keyboard card. */
    var floating: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /** The user asked to close the panel (title bar button, back navigation or TalkBack). */
    var onClose: () -> Unit = {}

    /** Key haptic and sound feedback for panel taps, holds and key repeats. */
    var onFeedback: (FeedbackKind) -> Unit = {}

    /** Rail choices; an empty list gives the content the full width. */
    protected var railLabels: List<String> = emptyList()
        private set

    /** Which rail choice is open. */
    protected var selectedRail: Int = 0
        private set

    /** The item under the finger, or -1; drawn as pressed so a tap answers before the commit. */
    private var pressedItem: Int = -1

    /** Fade masks that mark a scrollable rail or grid, rebuilt only when the panel resizes. */
    private var scrimTop: Shader? = null
    private var scrimBottom: Shader? = null
    private var scrimWidth: Int = -1
    private var scrimHeight: Int = -1
    private val scrimPaint: Paint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var railScrollDp: Double = 0.0
    private var contentScrollDp: Double = 0.0

    private var layoutCache: QuickContentPanelLayout? = null
    private var layoutForHeightDp: Double = -1.0
    private var layoutForRailCount: Int = -1

    private var downX = 0f
    private var downY = 0f
    private var downRailScrollDp = 0.0
    private var downContentScrollDp = 0.0
    private var dragging = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val minimumFlingVelocity = ViewConfiguration.get(context).scaledMinimumFlingVelocity

    /**
     * Owned per gesture: obtained on ACTION_DOWN and returned to the pool exactly once, because
     * the panel view outlives a single attachment and a pooled tracker must never be recycled twice.
     */
    private var velocityTracker: VelocityTracker? = null

    /** Fling physics of the vertical scroll: the finger's own velocity, then platform friction. */
    private val flingScroller = OverScroller(context)
    private var flingingRail = false
    private var longPressHandled = false

    /** The main looper directly, so a hold also fires for a view that is not attached to a window. */
    protected val ui: Handler = Handler(Looper.getMainLooper())
    private val longPress =
        Runnable {
            val item = pressedItem
            val cell = cellIndexForItem(item)
            if (dragging || item < 0 || cell !in 0 until cellCount() || isSecondaryCellItem(item)) return@Runnable
            if (onCellLongPressed(cell)) {
                longPressHandled = true
                pressedItem = -1
                onFeedback(FeedbackKind.HOLD)
                invalidate()
            }
        }

    /** The held cell whose repeat is running, or -1; its release or cancel stops it. */
    private var repeatingCell = -1

    /** The held bottom key whose repeat is running, or -1; its release or cancel stops it. */
    private var repeatingBottomKey = -1

    /** Bumped when a held cell ends: a step queued by that hold must not run for the next one. */
    private var repeatToken = 0

    private val repeatTick =
        object : Runnable {
            override fun run() {
                val bottom = repeatingBottomKey
                if (bottom >= 0) {
                    val item = pressedItem
                    val keys = bottomKeys()
                    if (item != bottom + bottomItemBase() || bottom !in keys.indices || !keys[bottom].repeatable) {
                        return
                    }
                    onFeedback(FeedbackKind.REPEAT)
                    keys[bottom].action()
                    ui.postDelayed(this, BACKSPACE_REPEAT_INTERVAL_MS)
                    return
                }
                val cell = repeatingCell
                val item = pressedItem
                if (cell < 0 || item != cell * itemsPerCell() + cellItemBase() || !cellEnabled(cell)) return
                val token = repeatToken
                onFeedback(FeedbackKind.REPEAT)
                onCellRepeated(cell) {
                    token == repeatToken && repeatingCell == cell && pressedItem == item
                }
                ui.postDelayed(this, cellRepeatIntervalMs())
            }
        }

    private fun stopRepeat() {
        ui.removeCallbacks(repeatTick)
        repeatToken++
        repeatingCell = -1
        repeatingBottomKey = -1
    }

    protected abstract val titleText: String

    /** Whether the top title + close bar is shown; false gives keyboard-style pages full room. */
    protected open val showTitleBar: Boolean = true

    /** Horizontal outer margin around rail, grid, and bottom bar, matching the keyboard frame. */
    protected open val horizontalMarginDp: Double = 0.0

    /** Top margin above the rail and grid when [showTitleBar] is false. */
    protected open val topMarginDp: Double = 0.0

    /** Extra bottom margin under the bottom bar, matching [KeyboardDesignTokens.keyAreaBottomGapDp]. */
    protected open val bottomMarginDp: Double = 0.0

    /** Draws the category rail as a rounded control card separated from the symbol grid. */
    protected open val cardStyleRail: Boolean = false

    /** Visual role of a key in the optional bottom bar. */
    protected enum class BottomKeyRole { CONTROL, KEY, ACCENT }

    /** One key of the optional bar along the panel's bottom edge. */
    protected class BottomKey(
        val label: String,
        val spokenLabel: String,
        val weight: Double,
        val role: BottomKeyRole = BottomKeyRole.CONTROL,
        val repeatable: Boolean = false,
        val action: () -> Unit,
    )

    /** Transient status bar (e.g. clipboard undo) shown along the panel's bottom edge. */
    protected class BottomBanner(
        val message: String,
        val actionLabel: String,
        val onAction: () -> Unit,
    )

    /** Optional transient banner along the bottom edge; when present it occupies the bottom bar slot. */
    protected open fun bottomBanner(): BottomBanner? = null

    /** The keys of the bottom bar, left to right; empty gives the content the whole height. */
    protected open fun bottomKeys(): List<BottomKey> = emptyList()

    /** The drawn names of the bottom keys, left to right. */
    internal fun bottomKeyLabels(): List<String> = bottomKeys().map { it.label }

    private fun hasBottomBar(): Boolean = bottomBanner() != null || bottomKeys().isNotEmpty()

    private fun bottomBarDp(): Double = (if (hasBottomBar()) BOTTOM_BAR_DP.toDouble() else 0.0) + bottomMarginDp

    /** The y (px) where the content ends and the optional bottom bar begins. */
    private fun contentBottomPx(): Float = height - px(bottomBarDp())

    private fun bottomBannerActionRect(banner: BottomBanner): RectF {
        val gap = BOTTOM_GAP_DP * density
        val margin = px(horizontalMarginDp).coerceAtLeast(BANNER_HORIZONTAL_INSET_DP * density)
        val top = contentBottomPx() + gap / 2
        val bottom = height - px(bottomMarginDp) - gap / 2
        paint.textSize = BANNER_ACTION_TEXT_SP * textScale
        paint.isFakeBoldText = true
        val measured = paint.measureText(banner.actionLabel)
        paint.isFakeBoldText = false
        val minWidth = maxOf(metrics.minTouchTargetDp * density, measured + BANNER_ACTION_PADDING_DP * 2 * density)
        val maxWidth = (width - margin * 2).coerceAtLeast(0f)
        val buttonWidth = minOf(minWidth, maxWidth)
        val right = width - margin
        return RectF((right - buttonWidth).coerceAtLeast(margin), top, right, bottom)
    }

    private fun bottomKeyRects(): List<RectF> {
        val keys = bottomKeys()
        if (keys.isEmpty()) return emptyList()
        val gap = BOTTOM_GAP_DP * density
        val margin = px(horizontalMarginDp).coerceAtLeast(gap)
        val total = keys.sumOf { it.weight }.toFloat()
        val unit = (width - margin * 2 - gap * (keys.size - 1)) / total
        val top = contentBottomPx() + gap / 2
        val bottom = height - px(bottomMarginDp) - gap / 2
        var x = margin
        return keys.map { key ->
            val box = RectF(x, top, x + key.weight.toFloat() * unit, bottom)
            x = box.right + gap
            box
        }
    }

    private fun drawBottomBanner(
        canvas: Canvas,
        banner: BottomBanner,
    ) {
        val barTop = contentBottomPx()
        val barBottom = height - px(bottomMarginDp)
        paint.style = Paint.Style.FILL
        paint.color = palette.key
        if (floating) {
            val r = FloatingPanelChrome.INNER_RADIUS_DP * density
            rect.set(0f, barTop, width.toFloat(), height.toFloat())
            bannerPath.reset()
            bannerPath.addRoundRect(rect, floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r), Path.Direction.CW)
            canvas.drawPath(bannerPath, paint)
        } else {
            canvas.drawRect(0f, barTop, width.toFloat(), height.toFloat(), paint)
        }
        paint.color = palette.divider
        canvas.drawRect(0f, barTop, width.toFloat(), barTop + 1f * density, paint)

        val actionBox = bottomBannerActionRect(banner)
        val radius = metrics.keyRadiusDp * density
        paint.style = Paint.Style.FILL
        paint.color = palette.accent
        canvas.drawRoundRect(actionBox, radius, radius, paint)
        paint.color = palette.accentText
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = BANNER_ACTION_TEXT_SP * textScale
        paint.isFakeBoldText = true
        val actionRoom = (actionBox.width() - BANNER_ACTION_LABEL_INSET_DP * 2 * density).coerceAtLeast(1f)
        val fittedAction =
            PanelText.ellipsize(banner.actionLabel, actionRoom) { measured -> paint.measureText(measured) }
        canvas.drawText(
            fittedAction,
            actionBox.centerX(),
            actionBox.centerY() - (paint.ascent() + paint.descent()) / 2f,
            paint,
        )
        paint.isFakeBoldText = false

        val messageLeft = px(horizontalMarginDp).coerceAtLeast(BANNER_HORIZONTAL_INSET_DP * density)
        val messageRoom = (actionBox.left - BANNER_MESSAGE_GAP_DP * density - messageLeft).coerceAtLeast(1f)
        paint.textAlign = Paint.Align.LEFT
        paint.textSize = BANNER_MESSAGE_TEXT_SP * textScale
        paint.color = palette.text
        val fittedMessage =
            PanelText.ellipsize(banner.message, messageRoom) { measured -> paint.measureText(measured) }
        val centerY = (barTop + barBottom) / 2f
        canvas.drawText(
            fittedMessage,
            messageLeft,
            centerY - (paint.ascent() + paint.descent()) / 2f,
            paint,
        )
    }

    private fun drawBottomBar(canvas: Canvas) {
        bottomBanner()?.let {
            drawBottomBanner(canvas, it)
            return
        }
        val keys = bottomKeys()
        if (keys.isEmpty()) return
        paint.style = Paint.Style.FILL
        if (!floating) {
            paint.color = palette.background
            canvas.drawRect(0f, contentBottomPx(), width.toFloat(), height.toFloat(), paint)
        }
        val radius = metrics.keyRadiusDp * density
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = BOTTOM_TEXT_SP * textScale
        val boxes = bottomKeyRects()
        for (index in keys.indices) {
            val key = keys[index]
            val box = boxes[index]
            val fill =
                when (key.role) {
                    BottomKeyRole.KEY -> palette.key
                    BottomKeyRole.ACCENT -> palette.accent
                    BottomKeyRole.CONTROL -> palette.control
                }
            val textColor =
                when (key.role) {
                    BottomKeyRole.ACCENT -> palette.accentText
                    else -> palette.text
                }
            val border =
                when (key.role) {
                    BottomKeyRole.KEY -> palette.keyBorder
                    BottomKeyRole.CONTROL -> palette.controlBorder
                    BottomKeyRole.ACCENT -> 0
                }
            paint.style = Paint.Style.FILL
            paint.color = fill
            canvas.drawRoundRect(box, radius, radius, paint)
            if (border != 0) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = metrics.keyBorderWidthDp * density
                paint.color = border
                val half = paint.strokeWidth / 2f
                rect.set(box.left + half, box.top + half, box.right - half, box.bottom - half)
                canvas.drawRoundRect(rect, (radius - half).coerceAtLeast(0f), (radius - half).coerceAtLeast(0f), paint)
                paint.style = Paint.Style.FILL
            }
            paint.color = textColor
            canvas.drawText(
                key.label,
                box.centerX(),
                box.centerY() - (paint.ascent() + paint.descent()) / 2,
                paint,
            )
        }
        paint.textAlign = Paint.Align.LEFT
    }

    protected abstract fun cellCount(): Int

    /** Equal content columns for the current panel width and budget. */
    protected abstract fun contentColumns(layout: QuickContentPanelLayout): Int

    /** Height of one content cell; the grid tiles downwards from the content top. */
    protected open fun cellHeightDp(layout: QuickContentPanelLayout): Double = layout.symbolCellMinHeight

    /** The first cell of a titled section that starts its own row; -1 when the grid has none. */
    protected open fun sectionStart(): Int = -1

    protected open fun sectionTitle(): String = ""

    /** Room the section's heading takes above its first row. */
    protected fun sectionTitleDp(): Double = if (sectionStart() in 1 until cellCount()) SECTION_TITLE_DP else 0.0

    protected abstract fun drawCell(
        canvas: Canvas,
        cell: PanelBox,
        index: Int,
    )

    /**
     * A symbol keycap with [text] fitted into it: the look of every panel that lists marks. A whole
     * phrase (a kaomoji) is set smaller and ellipsized rather than overflowing its neighbour.
     */
    protected fun drawSymbolCap(
        canvas: Canvas,
        cell: PanelBox,
        text: String,
    ) {
        // The same keycap radius as the keyboard, so a panel reads as the keyboard's own surface.
        val radius = metrics.keyRadiusDp * density
        paint.style = Paint.Style.FILL
        paint.color = palette.key
        rect.set(
            px(cell.left) + SYMBOL_CAP_INSET_DP * density,
            px(cell.top) + SYMBOL_CAP_INSET_DP * density,
            px(cell.right) - SYMBOL_CAP_INSET_DP * density,
            px(cell.bottom) - SYMBOL_CAP_INSET_DP * density,
        )
        canvas.drawRoundRect(rect, radius, radius, paint)
        if (palette.keyBorder != 0) {
            paint.style = Paint.Style.STROKE
            val stroke = metrics.keyBorderWidthDp * density
            paint.strokeWidth = stroke
            paint.color = palette.keyBorder
            val half = stroke / 2f
            canvas.drawRoundRect(
                rect.left + half,
                rect.top + half,
                rect.right - half,
                rect.bottom - half,
                (radius - half).coerceAtLeast(0f),
                (radius - half).coerceAtLeast(0f),
                paint,
            )
            paint.style = Paint.Style.FILL
        }
        paint.color = palette.text
        paint.textAlign = Paint.Align.CENTER
        val wholePhrase = text.codePointCount(0, text.length) > 2
        val natural = (if (wholePhrase) SYMBOL_PHRASE_TEXT_SP else SYMBOL_TEXT_SP) * textScale
        val room = rect.width() - SYMBOL_TEXT_PADDING_DP * density
        paint.textSize =
            PanelText.fitSize(natural, PanelText.MIN_FIT_SIZE_SP * textScale, room) { size ->
                paint.textSize = size
                paint.measureText(text)
            }
        val fitted = PanelText.ellipsize(text, room.coerceAtLeast(1f)) { measured -> paint.measureText(measured) }
        canvas.drawText(fitted, px(cell.centerX), px(cell.centerY) - (paint.ascent() + paint.descent()) / 2, paint)
        paint.textAlign = Paint.Align.LEFT
    }

    /** TalkBack label of one cell. */
    protected abstract fun cellAccessibilityLabel(index: Int): String

    protected open fun onCellActivated(index: Int) {}

    /** Virtual items per content cell (1 by default; 2 when each cell has a separate action button). */
    protected open fun itemsPerCell(): Int = 1

    /** Primary sub-box of a cell when [itemsPerCell] > 1; defaults to the whole cell. */
    protected open fun cellPrimaryBox(cell: PanelBox): PanelBox = cell

    /** Secondary action sub-box of a cell when [itemsPerCell] > 1; null when there is none. */
    protected open fun cellSecondaryBox(cell: PanelBox): PanelBox? = null

    /** TalkBack label of a cell's secondary action button when [itemsPerCell] > 1. */
    protected open fun cellSecondaryAccessibilityLabel(index: Int): String = ""

    /** Runs a cell's secondary action button when [itemsPerCell] > 1. */
    protected open fun onCellSecondaryActivated(index: Int) {}

    /**
     * One step of a held cell. [stillHeld] is asked when the step runs, so a hold that ended while
     * the step was queued does nothing; the default treats it as a fresh press.
     */
    protected open fun onCellRepeated(
        index: Int,
        stillHeld: () -> Boolean,
    ) = onCellActivated(index)

    /** A dimmed cell neither answers a touch nor shows the press layer. */
    protected open fun cellEnabled(index: Int): Boolean = true

    /** Whether content cell [index] is selected; announced to accessibility clients. */
    protected open fun cellSelected(index: Int): Boolean = false

    /** Named TalkBack actions of one cell, for what a held cell does that a screen reader cannot hold. */
    protected open fun cellCustomActions(index: Int): List<AccessibilityNodeInfo.AccessibilityAction> = emptyList()

    protected open fun performCellCustomAction(
        index: Int,
        actionId: Int,
    ): Boolean = false

    /** Drops what a hidden panel can rebuild when it is shown again; the layout is solved again on demand. */
    open fun releaseData() {
        releaseLayoutCache()
    }

    fun releaseLayoutCache() {
        layoutCache = null
    }

    /** A cell was held down; true when the panel handled it, which also swallows the tap that follows. */
    protected open fun onCellLongPressed(index: Int): Boolean = false

    protected open fun onRailSelected(index: Int) {}

    /** Copy shown instead of cells when the panel has nothing to show. */
    protected open fun emptyMessage(): String? = null

    /** One action offered with [emptyMessage]; null keeps the empty state informational only. */
    protected open fun emptyActionLabel(): String? = null

    /** Runs [emptyActionLabel]'s action; the owner routes it (e.g. to the settings screen). */
    protected open fun onEmptyAction() {}

    /**
     * What the user is browsing: the open rail choice and both scroll offsets. A data refresh pushes
     * new lists into an open panel, so it must not throw the user back to the first category.
     */
    protected class PanelBrowsingState(
        val rail: Int,
        val railScrollDp: Double,
        val contentScrollDp: Double,
    )

    protected fun captureBrowsingState(): PanelBrowsingState =
        PanelBrowsingState(selectedRail, railScrollDp, contentScrollDp)

    /** Replaces the rail choices and reopens [state]'s choice at the same scroll offsets. */
    protected fun updateRail(
        labels: List<String>,
        state: PanelBrowsingState,
    ) {
        railLabels = labels
        selectedRail = state.rail.coerceIn(0, maxOf(0, labels.lastIndex))
        railScrollDp = state.railScrollDp.coerceAtLeast(0.0)
        contentScrollDp = state.contentScrollDp.coerceAtLeast(0.0)
        layoutCache = null
        clampScrollOffsets()
        // A refresh can shift the open choice (a new first slot); keep it in view.
        if (height > 0) {
            railScrollDp =
                PanelGeometry
                    .railScrollRevealing(selectedRail, layoutNow().railSlotHeight, railScrollDp, contentHeightDp())
                    .coerceIn(0.0, maxRailScrollDp())
        }
        invalidate()
        announceItemsChanged()
    }

    /** Replaces the rail choices and returns to the first one. */
    protected fun updateRail(labels: List<String>) {
        if (labels == railLabels) return
        railLabels = labels
        selectedRail = 0
        railScrollDp = 0.0
        contentScrollDp = 0.0
        layoutCache = null
        invalidate()
    }

    /** Opens a rail choice and notifies the subclass, which may reload its cells. */
    protected fun selectRail(index: Int) {
        if (index !in railLabels.indices || index == selectedRail) return
        selectedRail = index
        contentScrollDp = 0.0
        invalidate()
        onRailSelected(index)
        announceItemsChanged()
    }

    /** Back to the top of the content. The rail stays where it is: the user just tapped something in it. */
    protected fun resetScroll() {
        contentScrollDp = 0.0
        invalidate()
    }

    protected fun px(dp: Double): Float = (dp * density).toFloat()

    protected fun titleBarHeightDp(): Double = if (showTitleBar) layoutNow().titleBarHeight else 0.0

    protected fun contentTopDp(): Double =
        if (showTitleBar) layoutNow().let { it.titleBarHeight + it.separatorHeight } else topMarginDp

    protected fun railWidthDp(): Double = if (railLabels.isEmpty()) 0.0 else layoutNow().railWidth

    private fun railLeftDp(): Double = horizontalMarginDp

    private fun railRightDp(): Double = horizontalMarginDp + railWidthDp()

    private fun contentLeftDp(): Double =
        if (railLabels.isEmpty()) horizontalMarginDp else railRightDp() + (if (cardStyleRail) 4.0 else 0.0)

    protected fun contentHeightDp(): Double =
        (height / density.toDouble() - contentTopDp() - bottomBarDp()).coerceAtLeast(0.0)

    protected fun contentWidthDp(): Double =
        (width / density.toDouble() - contentLeftDp() - horizontalMarginDp).coerceAtLeast(0.0)

    private fun layoutNow(): QuickContentPanelLayout {
        val heightDp = height / density.toDouble()
        val cached = layoutCache
        if (cached != null && layoutForHeightDp == heightDp && layoutForRailCount == railLabels.size) return cached
        val resolved = QuickContentPanelLayout.resolve(heightDp, railLabels.size)
        layoutCache = resolved
        layoutForHeightDp = heightDp
        layoutForRailCount = railLabels.size
        return resolved
    }

    private fun railBoxes(): List<PanelBox> {
        if (railLabels.isEmpty()) return emptyList()
        val slots = PanelGeometry.railSlots(railLabels.size, contentTopDp(), layoutNow().railSlotHeight, railScrollDp)
        val left = railLeftDp()
        val right = railRightDp()
        return slots.map { it.copy(left = left, right = right) }
    }

    /** Boxes of a panel whose keys do not tile a uniform grid (and never scroll); null uses the grid. */
    protected open fun fixedCellBoxes(): List<PanelBox>? = null

    /** Whether holding the cell repeats it, like the keyboard's Backspace; the first press fires at once. */
    protected open fun cellRepeatsWhenHeld(index: Int): Boolean = false

    /** Wait before a held cell's first repeat (ms). */
    protected open fun cellRepeatDelayMs(): Long = ViewConfiguration.getLongPressTimeout().toLong()

    /** Gap between repeats of a held cell (ms). */
    protected open fun cellRepeatIntervalMs(): Long = ViewConfiguration.getLongPressTimeout().toLong()

    private fun cellBoxes(): List<PanelBox> {
        fixedCellBoxes()?.let { return it }
        val layout = layoutNow()
        val left = contentLeftDp()
        return PanelGeometry.gridCells(
            itemCount = cellCount(),
            columns = contentColumns(layout).coerceAtLeast(1),
            contentWidthDp = contentWidthDp(),
            topDp = contentTopDp(),
            cellHeightDp = cellHeightDp(layout),
            scrollDp = contentScrollDp,
            leftDp = left,
            sectionStart = sectionStart(),
            sectionTitleDp = SECTION_TITLE_DP,
        )
    }

    private fun maxRailScrollDp(): Double {
        if (railLabels.isEmpty()) return 0.0
        val extent = railLabels.size * layoutNow().railSlotHeight
        return (extent - contentHeightDp()).coerceAtLeast(0.0)
    }

    /** The box of one content cell, including the current scroll offset. */
    protected fun cellBoxAt(index: Int): PanelBox? = cellBoxes().getOrNull(index)

    /** A refreshed list or removed banner can leave scroll offsets past the end; never leave a blank gap. */
    protected fun clampScrollOffsets() {
        railScrollDp = railScrollDp.coerceIn(0.0, maxRailScrollDp())
        contentScrollDp = contentScrollDp.coerceIn(0.0, maxContentScrollDp())
    }

    /** Notifies accessibility clients that the bottom banner appeared or updated. */
    protected fun announceBottomBanner() {
        if (bottomBanner() != null) announceItemChanged(bottomItemBase())
    }

    private fun maxContentScrollDp(): Double {
        if (fixedCellBoxes() != null) return 0.0
        val layout = layoutNow()
        return PanelGeometry.contentScrollRange(
            itemCount = cellCount(),
            columns = contentColumns(layout).coerceAtLeast(1),
            cellHeightDp = cellHeightDp(layout),
            contentHeightDp = contentHeightDp(),
            sectionStart = sectionStart(),
            sectionTitleDp = SECTION_TITLE_DP,
        )
    }

    override fun onMeasure(
        widthSpec: Int,
        heightSpec: Int,
    ) {
        val width = MeasureSpec.getSize(widthSpec)
        val fallback = (metrics.totalHeightDp * density).toInt()
        val height =
            when (MeasureSpec.getMode(heightSpec)) {
                MeasureSpec.EXACTLY -> MeasureSpec.getSize(heightSpec)
                MeasureSpec.AT_MOST -> min(MeasureSpec.getSize(heightSpec), fallback)
                else -> fallback
            }
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        if (!floating) {
            canvas.drawColor(palette.background)
        } else {
            val fill = FloatingPanelChrome.panelSurfaceColor(palette, floating = true)
            if (fill != Color.TRANSPARENT) {
                paint.style = Paint.Style.FILL
                paint.color = fill
                rect.set(0f, 0f, width.toFloat(), height.toFloat())
                val radius = FloatingPanelChrome.INNER_RADIUS_DP * density
                canvas.drawRoundRect(rect, radius, radius, paint)
            }
        }
        val layout = layoutNow()
        if (showTitleBar) drawTitleBar(canvas)
        drawRail(canvas, layout)
        if (railLabels.isNotEmpty() && !cardStyleRail) {
            paint.color = palette.divider
            canvas.drawRect(px(railRightDp()), px(contentTopDp()), px(railRightDp()) + 1f, contentBottomPx(), paint)
        }
        val cells = cellBoxes()
        if (cells.isEmpty()) {
            drawEmptyState(canvas)
            drawScrollMasks(canvas)
            drawBottomBar(canvas)
            drawPressed(canvas)
            return
        }
        canvas.save()
        canvas.clipRect(px(contentLeftDp()), px(contentTopDp()), width - px(horizontalMarginDp), contentBottomPx())
        val bottomDp = height / density.toDouble() - bottomBarDp()
        for (index in cells.indices) {
            val cell = cells[index]
            if (cell.bottom <= contentTopDp() || cell.top >= bottomDp) continue
            drawCell(canvas, cell, index)
        }
        cells
            .getOrNull(sectionStart())
            ?.takeIf { sectionTitleDp() > 0.0 && PanelGeometry.sectionTitleVisible(it.top, bottomDp) }
            ?.let { drawSectionTitle(canvas, it) }
        canvas.restore()
        drawScrollMasks(canvas)
        drawBottomBar(canvas)
        drawPressed(canvas)
    }

    /**
     * Fades the rail's own edges when the category list holds more than the panel shows.
     *
     * The content grid never needs this: its rows are sized to the viewport (whole rows only), so a
     * fade over it would only erase readable glyphs. The rail is text in narrow slots, where a short
     * edge fade is the standard "there is more" cue.
     */
    private fun drawScrollMasks(canvas: Canvas) {
        if (floating || maxRailScrollDp() <= 0.0) return
        ensureScrims()
        val railMask = RAIL_SCRIM_DP * density
        val top = px(contentTopDp())
        val bottom = contentBottomPx()
        if (top + railMask > bottom) return
        val railLeft = px(railLeftDp())
        val railRight = px(railRightDp())
        if (railScrollDp > 0.0) {
            scrimTop?.let { shader ->
                scrimPaint.shader = shader
                canvas.drawRect(railLeft, top, railRight, top + railMask, scrimPaint)
                scrimPaint.shader = null
            }
        }
        if (railScrollDp < maxRailScrollDp()) {
            scrimBottom?.let { shader ->
                scrimPaint.shader = shader
                canvas.drawRect(railLeft, bottom - railMask, railRight, bottom, scrimPaint)
                scrimPaint.shader = null
            }
        }
    }

    /**
     * Computes wrapped empty-state copy and optional action button bounds in one shared pass inside
     * the safe content region `[contentLeftDp(), width - horizontalMarginDp]` x
     * `[contentTopDp(), contentBottomPx()]`.
     */
    private fun computeEmptyStateLayout(): EmptyStateLayout {
        val contentLeft = px(contentLeftDp())
        val contentRight = width - px(horizontalMarginDp)
        val contentTop = px(contentTopDp())
        val contentBottom = contentBottomPx()
        if (contentRight <= contentLeft || contentBottom <= contentTop) {
            return EmptyStateLayout(emptyList(), emptyList(), null)
        }
        val maxTextWidth = (contentRight - contentLeft - EMPTY_TEXT_INSET_DP * 2 * density).coerceAtLeast(1f)
        paint.textSize = EMPTY_TEXT_SP * textScale
        val lineHeight = maxOf(EMPTY_TEXT_SP * textScale * 1.45f, paint.descent() - paint.ascent())
        val lines =
            emptyMessage()
                ?.let { message ->
                    PanelText.wrapLines(message, maxTextWidth) { measured -> paint.measureText(measured) }
                }.orEmpty()
        val actionLabel = if (emptyActionVisible()) emptyActionLabel() else null
        val wantedActionWidth =
            if (!actionLabel.isNullOrBlank()) {
                paint.textSize = EMPTY_ACTION_TEXT_SP * textScale
                paint.measureText(actionLabel) + EMPTY_ACTION_PADDING_DP * 2 * density
            } else {
                0f
            }
        paint.textSize = EMPTY_TEXT_SP * textScale
        return PanelGeometry.emptyStateLayout(
            contentLeftPx = contentLeft,
            contentTopPx = contentTop,
            contentRightPx = contentRight,
            contentBottomPx = contentBottom,
            lines = lines,
            lineHeightPx = lineHeight,
            hasAction = !actionLabel.isNullOrBlank(),
            actionWantedWidthPx = wantedActionWidth,
            actionHeightPx = EMPTY_ACTION_HEIGHT_DP * density,
            actionHorizontalInsetPx = EMPTY_ACTION_INSET_DP * density,
            actionGapPx = EMPTY_ACTION_GAP_DP * density,
            ellipsizeLine = { line ->
                paint.textSize = EMPTY_TEXT_SP * textScale
                PanelText.ellipsize(line, maxTextWidth) { measured -> paint.measureText(measured) }
            },
        )
    }

    /**
     * The empty state: wrapped copy and, when the owner offers one, a compact action button placed
     * below the last line of text, all centered within the safe content area above the bottom bar.
     */
    private fun drawEmptyState(canvas: Canvas) {
        val contentLeft = px(contentLeftDp())
        val contentRight = width - px(horizontalMarginDp)
        val contentTop = px(contentTopDp())
        val contentBottom = contentBottomPx()
        if (contentRight <= contentLeft || contentBottom <= contentTop) return
        val layout = computeEmptyStateLayout()
        val centreX = (contentLeft + contentRight) / 2f
        val actionLabel = if (emptyActionVisible()) emptyActionLabel() else null
        val button = layout.actionBox.toRect()

        canvas.save()
        canvas.clipRect(contentLeft, contentTop, contentRight, contentBottom)
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = EMPTY_TEXT_SP * textScale
        paint.color = palette.muted
        val lineHeight = maxOf(EMPTY_TEXT_SP * textScale * 1.45f, paint.descent() - paint.ascent())
        val textBaselineOffset = lineHeight / 2f - (paint.ascent() + paint.descent()) / 2f
        for (index in layout.lines.indices) {
            canvas.drawText(layout.lines[index], centreX, layout.lineTopsPx[index] + textBaselineOffset, paint)
        }
        if (!actionLabel.isNullOrBlank() && !button.isEmpty) {
            paint.style = Paint.Style.FILL
            paint.color = palette.accent
            canvas.drawRoundRect(rectOf(button), metrics.keyRadiusDp * density, metrics.keyRadiusDp * density, paint)
            paint.color = palette.accentText
            paint.textSize = EMPTY_ACTION_TEXT_SP * textScale
            val labelRoom = (button.width() - EMPTY_ACTION_LABEL_INSET_DP * 2 * density).coerceAtLeast(1f)
            val fittedLabel = PanelText.ellipsize(actionLabel, labelRoom) { measured -> paint.measureText(measured) }
            canvas.drawText(
                fittedLabel,
                button.exactCenterX(),
                button.exactCenterY() - (paint.ascent() + paint.descent()) / 2f,
                paint,
            )
        }
        paint.textAlign = Paint.Align.LEFT
        canvas.restore()
    }

    private fun EmptyActionBox?.toRect(): Rect =
        if (this == null) {
            Rect()
        } else {
            Rect(leftPx.toInt(), topPx.toInt(), rightPx.toInt(), bottomPx.toInt())
        }

    private fun rectOf(box: Rect): RectF {
        rect.set(box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat())
        return rect
    }

    /** Whether the empty state offers an action (only when there is nothing else to do in the panel). */
    private fun emptyActionVisible(): Boolean = cellCount() == 0 && !emptyActionLabel().isNullOrBlank()

    /** One compact button centred in the safe content area, directly below the wrapped empty copy. */
    private fun emptyActionRect(): Rect = computeEmptyStateLayout().actionBox.toRect()

    /** The item under the finger gets a state layer, so every panel answers a touch immediately. */
    private fun drawPressed(canvas: Canvas) {
        val index = pressedItem
        if (index !in 0 until itemCount || !itemEnabled(index)) return
        val box = itemBounds(index)
        if (box.isEmpty) return
        paint.color = palette.pressed
        paint.style = Paint.Style.FILL
        rect.set(
            box.left + PRESS_INSET_DP * density,
            box.top + PRESS_INSET_DP * density,
            box.right - PRESS_INSET_DP * density,
            box.bottom - PRESS_INSET_DP * density,
        )
        val radius = metrics.keyRadiusDp * density
        canvas.drawRoundRect(rect, radius, radius, paint)
    }

    /** Rebuilds the two edge fades for the current panel size and background colour. */
    private fun ensureScrims() {
        val w = width
        val h = height
        if (scrimWidth == w && scrimHeight == h && scrimTop != null) return
        scrimWidth = w
        scrimHeight = h
        val mask = RAIL_SCRIM_DP * density
        val top = px(contentTopDp())
        val opaque = palette.background
        val clear = opaque and 0x00FFFFFF
        scrimTop =
            LinearGradient(
                0f,
                top,
                0f,
                top + mask,
                intArrayOf(opaque, clear),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        scrimBottom =
            LinearGradient(
                0f,
                h - mask,
                0f,
                h.toFloat(),
                intArrayOf(clear, opaque),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
    }

    /** The heading in the gap above [first], the section's first cell, aligned with the tiles' edge. */
    private fun drawSectionTitle(
        canvas: Canvas,
        first: PanelBox,
    ) {
        paint.color = palette.muted
        paint.textAlign = Paint.Align.LEFT
        paint.textSize = SECTION_TEXT_SP * textScale
        val baseline = px(first.top) - px(SECTION_TITLE_DP) / 2 - (paint.ascent() + paint.descent()) / 2
        val left = px(first.left) + SECTION_INSET_DP * density
        val room = (width - left - SECTION_INSET_DP * density).coerceAtLeast(1f)
        canvas.drawText(PanelText.ellipsize(sectionTitle(), room) { paint.measureText(it) }, left, baseline, paint)
    }

    private fun drawTitleBar(canvas: Canvas) {
        val heightPx = px(titleBarHeightDp())
        if (!floating) {
            paint.color = palette.background
            canvas.drawRect(0f, 0f, width.toFloat(), heightPx, paint)
        }
        paint.color = palette.text
        paint.textAlign = Paint.Align.LEFT
        paint.textSize = TITLE_TEXT_SP * textScale
        paint.isFakeBoldText = true
        // The close button owns the right end; the title never runs under it.
        val titleRoom = width - CLOSE_HIT_WIDTH_DP * density - 16f * density
        val title =
            PanelText.ellipsize(titleText, titleRoom) { measured ->
                paint.measureText(measured)
            }
        canvas.drawText(title, 16f * density, heightPx / 2 - (paint.ascent() + paint.descent()) / 2, paint)
        paint.isFakeBoldText = false
        closeIcon.draw(canvas, width - CLOSE_HIT_WIDTH_DP / 2 * density, heightPx / 2, ICON_DP * density, palette.muted)
        paint.color = palette.divider
        canvas.drawRect(0f, heightPx, width.toFloat(), heightPx + px(layoutNow().separatorHeight), paint)
    }

    private fun drawRail(
        canvas: Canvas,
        layout: QuickContentPanelLayout,
    ) {
        if (railLabels.isEmpty()) return
        val leftPx = px(railLeftDp())
        val topPx = px(contentTopDp())
        val rightPx = px(railRightDp())
        val bottomPx = contentBottomPx() - (if (cardStyleRail) SYMBOL_CAP_INSET_DP * density else 0f)
        val radius = metrics.keyRadiusDp * density
        if (cardStyleRail) {
            paint.style = Paint.Style.FILL
            paint.color = palette.control
            rect.set(leftPx, topPx + SYMBOL_CAP_INSET_DP * density, rightPx, bottomPx)
            canvas.drawRoundRect(rect, radius, radius, paint)
            if (palette.controlBorder != 0) {
                paint.style = Paint.Style.STROKE
                val stroke = metrics.keyBorderWidthDp * density
                paint.strokeWidth = stroke
                paint.color = palette.controlBorder
                val half = stroke / 2f
                canvas.drawRoundRect(
                    rect.left + half,
                    rect.top + half,
                    rect.right - half,
                    rect.bottom - half,
                    (radius - half).coerceAtLeast(0f),
                    (radius - half).coerceAtLeast(0f),
                    paint,
                )
                paint.style = Paint.Style.FILL
            }
        }
        canvas.save()
        canvas.clipRect(leftPx, topPx, rightPx, bottomPx)
        val slots = railBoxes()
        paint.textAlign = Paint.Align.CENTER
        val labelRoom = (rightPx - leftPx) - RAIL_LABEL_PADDING_DP * density * 2
        for (index in slots.indices) {
            val slot = slots[index]
            val label = railLabels[index]
            if (index == selectedRail) {
                paint.color = palette.candidateSelectedBackground
                rect.set(
                    px(slot.left) + RAIL_PILL_INSET_DP * density,
                    px(slot.top) + RAIL_PILL_INSET_DP * density,
                    px(slot.right) - RAIL_PILL_INSET_DP * density,
                    px(slot.bottom) - RAIL_PILL_INSET_DP * density,
                )
                canvas.drawRoundRect(rect, radius, radius, paint)
            }
            paint.color = if (index == selectedRail) palette.candidateSelectedText else palette.muted
            // A long category name shrinks first and only then loses its tail, never the rail edge.
            paint.textSize =
                PanelText.fitSize(RAIL_TEXT_SP * textScale, PanelText.MIN_FIT_SIZE_SP * textScale, labelRoom) { size ->
                    paint.textSize = size
                    paint.measureText(label)
                }
            val fitted =
                PanelText.ellipsize(label, labelRoom.coerceAtLeast(1f)) { measured ->
                    paint.measureText(measured)
                }
            canvas.drawText(
                fitted,
                px(slot.centerX),
                px(slot.centerY) - (paint.ascent() + paint.descent()) / 2,
                paint,
            )
        }
        paint.textAlign = Paint.Align.LEFT
        canvas.restore()
    }

    override fun onSizeChanged(
        w: Int,
        h: Int,
        oldw: Int,
        oldh: Int,
    ) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutCache = null
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // A new touch stops a fling: direct manipulation always wins over physics.
                flingScroller.forceFinished(true)
                releaseVelocityTracker()
                velocityTracker = VelocityTracker.obtain().also { it.addMovement(event) }
                downX = event.x
                downY = event.y
                downRailScrollDp = railScrollDp
                downContentScrollDp = contentScrollDp
                dragging = false
                longPressHandled = false
                pressedItem = itemAt(event.x, event.y)
                ui.removeCallbacks(longPress)
                stopRepeat()
                val isPrimaryCell = !isSecondaryCellItem(pressedItem)
                val heldCell = if (isPrimaryCell) cellIndexForItem(pressedItem) else -1
                val heldBottom = if (bottomBanner() == null) pressedItem - bottomItemBase() else -1
                val bKeys = bottomKeys()
                if (heldCell in 0 until cellCount() && cellRepeatsWhenHeld(heldCell)) {
                    // Like Backspace: the press acts at once, the hold repeats it, the release does nothing more.
                    repeatingCell = heldCell
                    longPressHandled = true
                    activateTouchedItem(pressedItem)
                    ui.postDelayed(repeatTick, cellRepeatDelayMs())
                } else if (heldBottom in bKeys.indices && bKeys[heldBottom].repeatable) {
                    repeatingBottomKey = heldBottom
                    longPressHandled = true
                    activateTouchedItem(pressedItem)
                    ui.postDelayed(repeatTick, BACKSPACE_FIRST_DELAY_MS)
                } else if (heldCell in 0 until cellCount()) {
                    ui.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(event)
                val dy = event.y - downY
                if (!dragging && repeatingCell < 0 && repeatingBottomKey < 0 && abs(dy) > touchSlop) dragging = true
                if (dragging) {
                    ui.removeCallbacks(longPress)
                    if (pressedItem >= 0) {
                        pressedItem = -1
                        invalidate()
                    }
                    val previousRail = railScrollDp
                    val previousContent = contentScrollDp
                    if (railLabels.isNotEmpty() && downX < px(railRightDp())) {
                        railScrollDp = (downRailScrollDp - dy / density).coerceIn(0.0, maxRailScrollDp())
                    } else {
                        contentScrollDp = (downContentScrollDp - dy / density).coerceIn(0.0, maxContentScrollDp())
                    }
                    if (railScrollDp != previousRail || contentScrollDp != previousContent) announceItemsMoved()
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                ui.removeCallbacks(longPress)
                stopRepeat()
                if (longPressHandled) {
                    longPressHandled = false
                } else if (dragging) {
                    startFling(event)
                } else {
                    val index = itemAt(event.x, event.y)
                    if (index >= 0) activateTouchedItem(index)
                }
                releaseVelocityTracker()
                dragging = false
                pressedItem = -1
                invalidate()
                performClick()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                stopRepeat()
                releaseVelocityTracker()
                ui.removeCallbacks(longPress)
                longPressHandled = false
                dragging = false
                pressedItem = -1
                invalidate()
                return true
            }
        }
        return true
    }

    /** Continues the scroll with the finger's velocity and the platform's own friction. */
    private fun startFling(event: MotionEvent) {
        val tracker = velocityTracker ?: return
        tracker.addMovement(event)
        tracker.computeCurrentVelocity(1000)
        val velocity = -tracker.yVelocity
        if (abs(velocity) < minimumFlingVelocity) return
        flingingRail = railLabels.isNotEmpty() && downX < px(railRightDp())
        val maximum = if (flingingRail) maxRailScrollDp() else maxContentScrollDp()
        if (maximum <= 0.0) return
        val from = ((if (flingingRail) railScrollDp else contentScrollDp) * density).toInt()
        flingScroller.fling(
            0,
            from,
            0,
            velocity.toInt(),
            0,
            0,
            0,
            (maximum * density).toInt(),
        )
        postInvalidateOnAnimation()
    }

    override fun computeScroll() {
        if (!flingScroller.computeScrollOffset()) return
        val dp = flingScroller.currY / density.toDouble()
        val previousRail = railScrollDp
        val previousContent = contentScrollDp
        if (flingingRail) {
            railScrollDp = dp.coerceIn(0.0, maxRailScrollDp())
        } else {
            contentScrollDp = dp.coerceIn(0.0, maxContentScrollDp())
        }
        if (railScrollDp != previousRail || contentScrollDp != previousContent) announceItemsMoved()
        invalidate()
        postInvalidateOnAnimation()
    }

    /** Picks up a day/night or font-scale change without losing the open section. */
    open fun refreshAppearance() {
        palette = KeyboardPalette.from(context)
        metrics = palette.tokens
        scrimWidth = -1
        scrimHeight = -1
        scrimTop = null
        scrimBottom = null
        invalidate()
    }

    private fun releaseVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    override fun onDetachedFromWindow() {
        stopRepeat()
        releaseVelocityTracker()
        flingScroller.forceFinished(true)
        super.onDetachedFromWindow()
    }

    protected companion object {
        /** A section heading: a short muted line between rows, like a list's subheader. */
        private const val SECTION_TITLE_DP = 28.0
        private const val SECTION_TEXT_SP = 12f
        private const val SECTION_INSET_DP = 8f

        /** Height of the edge fade that marks a scrollable rail. */
        private const val RAIL_SCRIM_DP = 10f

        /** How far the pressed layer retreats inside an item so neighbours stay distinct. */
        private const val PRESS_INSET_DP = 2f

        /** Gap between a symbol cap and its grid box, so neighbours never touch; text never reaches the cap's edge. */
        private const val SYMBOL_CAP_INSET_DP = 2f
        private const val SYMBOL_TEXT_PADDING_DP = 6f
        private const val SYMBOL_TEXT_SP = 21f
        private const val SYMBOL_PHRASE_TEXT_SP = 13f

        /** Title size of the panel bar; larger than the rail so the two tiers read apart. */
        private const val TITLE_TEXT_SP = 16f

        /** The close button keeps a 48 dp touch target; the glyph is drawn inside it. */
        private const val CLOSE_HIT_WIDTH_DP = 48f

        private const val ICON_DP = 24f

        /** Above the key page and language labels (14 sp): the rail is the page's main navigation. */
        private const val RAIL_TEXT_SP = 15f

        /** The optional bottom bar: a 48 dp touch row with a small gutter between keys. */
        private const val BOTTOM_BAR_DP = 48f
        private const val BOTTOM_GAP_DP = 4f
        private const val BOTTOM_TEXT_SP = 16f
        private const val BANNER_HORIZONTAL_INSET_DP = 16f
        private const val BANNER_MESSAGE_TEXT_SP = 14f
        private const val BANNER_ACTION_TEXT_SP = 14f
        private const val BANNER_ACTION_PADDING_DP = 14f
        private const val BANNER_ACTION_LABEL_INSET_DP = 8f
        private const val BANNER_MESSAGE_GAP_DP = 12f

        /** A rail label never touches the pill's edge. */
        private const val RAIL_LABEL_PADDING_DP = 8f

        private const val RAIL_PILL_INSET_DP = 4f

        /** Empty-state copy size and the compact action button under it. */
        private const val EMPTY_TEXT_SP = 13f
        private const val EMPTY_TEXT_INSET_DP = 24f
        private const val EMPTY_ACTION_TEXT_SP = 14f
        private const val EMPTY_ACTION_HEIGHT_DP = 44f
        private const val EMPTY_ACTION_PADDING_DP = 20f
        private const val EMPTY_ACTION_INSET_DP = 16f
        private const val EMPTY_ACTION_LABEL_INSET_DP = 8f
        private const val EMPTY_ACTION_GAP_DP = 16f
        private const val BACKSPACE_FIRST_DELAY_MS = 350L
        private const val BACKSPACE_REPEAT_INTERVAL_MS = 65L
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override val itemCount: Int
        get() = bottomItemBase() + if (bottomBanner() != null) 1 else bottomKeys().size

    /** The item index of the empty-state action, or -1 when the panel has no such action. */
    private fun actionItemIndex(): Int = if (emptyActionVisible()) 1 else -1

    private fun railItemBase(): Int = 1 + (if (emptyActionVisible()) 1 else 0)

    protected fun cellItemBase(): Int = railItemBase() + railLabels.size

    private fun cellItemCount(): Int = cellCount() * itemsPerCell()

    private fun bottomItemBase(): Int = cellItemBase() + cellItemCount()

    private fun cellIndexForItem(index: Int): Int {
        val offset = index - cellItemBase()
        if (offset !in 0 until cellItemCount()) return -1
        return offset / itemsPerCell()
    }

    private fun isSecondaryCellItem(index: Int): Boolean {
        val perCell = itemsPerCell()
        if (perCell <= 1) return false
        val offset = index - cellItemBase()
        return offset in 0 until cellItemCount() && offset % perCell == 1
    }

    override fun itemBounds(index: Int): Rect {
        val banner = bottomBanner()
        if (banner != null) {
            if (index == bottomItemBase()) {
                val box = bottomBannerActionRect(banner)
                return Rect(box.left.toInt(), box.top.toInt(), box.right.toInt(), box.bottom.toInt())
            }
        } else {
            val bottomIndex = index - bottomItemBase()
            if (bottomIndex in bottomKeys().indices) {
                val box = bottomKeyRects()[bottomIndex]
                return Rect(box.left.toInt(), box.top.toInt(), box.right.toInt(), box.bottom.toInt())
            }
        }
        if (index == 0) {
            return if (showTitleBar) {
                Rect((width - 48f * density).toInt(), 0, width, px(titleBarHeightDp()).toInt())
            } else {
                Rect()
            }
        }
        if (index == actionItemIndex()) return emptyActionRect()
        val railIndex = index - railItemBase()
        if (railIndex in railLabels.indices) {
            return boxToRect(railBoxes()[railIndex], clipToContent = true)
        }
        val cellIndex = cellIndexForItem(index)
        val boxes = cellBoxes()
        if (cellIndex !in boxes.indices) return Rect()
        val cell = boxes[cellIndex]
        val target =
            if (isSecondaryCellItem(index)) {
                cellSecondaryBox(cell) ?: return Rect()
            } else {
                cellPrimaryBox(cell)
            }
        return boxToRect(target, clipToContent = true)
    }

    private fun boxToRect(
        box: PanelBox,
        clipToContent: Boolean,
    ): Rect {
        val topDp = if (clipToContent) maxOf(box.top, contentTopDp()) else box.top
        val bottomDp = maxOf(topDp, minOf(box.bottom, height / density.toDouble() - bottomBarDp()))
        rect.set(px(box.left), px(topDp), px(box.right), px(bottomDp))
        return Rect(rect.left.toInt(), rect.top.toInt(), rect.right.toInt(), rect.bottom.toInt())
    }

    override fun itemLabel(index: Int): String {
        val banner = bottomBanner()
        if (banner != null) {
            if (index == bottomItemBase()) return banner.actionLabel
        } else {
            val bottomIndex = index - bottomItemBase()
            if (bottomIndex in bottomKeys().indices) return bottomKeys()[bottomIndex].spokenLabel
        }
        if (index == 0) return context.getString(R.string.ime_panel_close)
        if (index == actionItemIndex()) return emptyActionLabel().orEmpty()
        val railIndex = index - railItemBase()
        if (railIndex in railLabels.indices) return railLabels[railIndex]
        val cellIndex = cellIndexForItem(index)
        if (cellIndex < 0) return ""
        return if (isSecondaryCellItem(index)) {
            cellSecondaryAccessibilityLabel(cellIndex)
        } else {
            cellAccessibilityLabel(cellIndex)
        }
    }

    override fun itemText(index: Int): String? {
        val banner = bottomBanner()
        return if (banner != null && index == bottomItemBase()) banner.message else super.itemText(index)
    }

    override fun itemLiveRegion(index: Int): Int =
        if (bottomBanner() != null && index == bottomItemBase()) {
            ACCESSIBILITY_LIVE_REGION_POLITE
        } else {
            super.itemLiveRegion(index)
        }

    override fun itemAt(
        x: Float,
        y: Float,
    ): Int {
        val banner = bottomBanner()
        if (banner != null) {
            if (y >= contentBottomPx()) {
                val box = bottomBannerActionRect(banner)
                return if (x >= box.left && x <= box.right && y >= box.top && y <= box.bottom) bottomItemBase() else -1
            }
        } else if (bottomKeys().isNotEmpty() && y >= contentBottomPx()) {
            val hit = bottomKeyRects().indexOfFirst { x >= it.left && x <= it.right }
            return if (hit >= 0) bottomItemBase() + hit else -1
        }
        if (showTitleBar && y < px(titleBarHeightDp()) && x >= width - 48f * density) return 0
        if (railLabels.isNotEmpty() && x >= px(railLeftDp()) && x < px(railRightDp()) && y >= px(contentTopDp())) {
            val hit = PanelGeometry.hitIndex(railBoxes(), x / density.toDouble(), y / density.toDouble())
            if (hit >= 0) return railItemBase() + hit
        }
        if (y < px(contentTopDp())) return -1
        val action = actionItemIndex()
        if (action >= 0 && emptyActionRect().contains(x.toInt(), y.toInt())) return action
        val xDp = x / density.toDouble()
        val yDp = y / density.toDouble()
        val boxes = cellBoxes()
        val hit = PanelGeometry.hitIndex(boxes, xDp, yDp)
        if (hit < 0) return -1
        val perCell = itemsPerCell()
        if (perCell == 1) return cellItemBase() + hit
        val cell = boxes[hit]
        return when {
            cellSecondaryBox(cell)?.contains(xDp, yDp) == true -> cellItemBase() + hit * perCell + 1
            cellPrimaryBox(cell).contains(xDp, yDp) -> cellItemBase() + hit * perCell
            else -> -1
        }
    }

    override fun itemCustomActions(index: Int): List<AccessibilityNodeInfo.AccessibilityAction> {
        if (isSecondaryCellItem(index)) return emptyList()
        val cellIndex = cellIndexForItem(index)
        return if (cellIndex >= 0) cellCustomActions(cellIndex) else emptyList()
    }

    override fun performItemCustomAction(
        index: Int,
        actionId: Int,
    ): Boolean {
        if (isSecondaryCellItem(index)) return false
        val cellIndex = cellIndexForItem(index)
        return cellIndex >= 0 && performCellCustomAction(cellIndex, actionId)
    }

    override fun itemEnabled(index: Int): Boolean {
        val cellIndex = cellIndexForItem(index)
        return cellIndex < 0 || cellEnabled(cellIndex)
    }

    override fun itemSelected(index: Int): Boolean {
        val railIndex = index - railItemBase()
        if (railIndex in railLabels.indices) return railIndex == selectedRail
        if (isSecondaryCellItem(index)) return false
        val cellIndex = cellIndexForItem(index)
        return cellIndex >= 0 && cellSelected(cellIndex)
    }

    private fun shouldScrollRail(
        maxContent: Double,
        maxRail: Double,
    ): Boolean {
        if (maxRail <= 0.0) return false
        val railFocused = (accessibilityFocusedItem - railItemBase()) in railLabels.indices
        return maxContent <= 0.0 || railFocused
    }

    override fun hostScrollActions(): List<AccessibilityNodeInfo.AccessibilityAction> {
        if (contentHeightDp() <= 0.0) return emptyList()
        val maxContent = maxContentScrollDp()
        val maxRail = maxRailScrollDp()
        val scrollRail = shouldScrollRail(maxContent, maxRail)
        val scroll = if (scrollRail) railScrollDp else contentScrollDp
        val max = if (scrollRail) maxRail else maxContent
        if (max <= 0.0) return emptyList()
        return buildList {
            if (scroll > 0.0) add(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
            if (scroll < max) add(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        }
    }

    override fun performHostAction(action: Int): Boolean {
        val forward =
            when (action) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> true
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> false
                else -> return false
            }
        if (hostScrollActions().none { it.id == action }) return false
        val viewportDp = contentHeightDp()
        val maxContent = maxContentScrollDp()
        val maxRail = maxRailScrollDp()
        val scrollRail = shouldScrollRail(maxContent, maxRail)
        flingScroller.forceFinished(true)
        if (scrollRail) {
            val target = PanelGeometry.scrollStep(railScrollDp, viewportDp, maxRail, forward)
            if (target == railScrollDp) return false
            railScrollDp = target
        } else {
            val target = PanelGeometry.scrollStep(contentScrollDp, viewportDp, maxContent, forward)
            if (target == contentScrollDp) return false
            contentScrollDp = target
        }
        announceItemsMoved()
        invalidate()
        return true
    }

    override fun onItemAccessibilityFocused(index: Int) {
        val viewportDp = contentHeightDp()
        if (viewportDp <= 0.0) return
        val railIndex = index - railItemBase()
        if (railIndex in railLabels.indices) {
            val target =
                PanelGeometry
                    .railScrollRevealing(railIndex, layoutNow().railSlotHeight, railScrollDp, viewportDp)
                    .coerceIn(0.0, maxRailScrollDp())
            if (target != railScrollDp) {
                flingScroller.forceFinished(true)
                railScrollDp = target
                announceItemsMoved()
                invalidate()
            }
            return
        }
        val cellIndex = cellIndexForItem(index)
        if (cellIndex >= 0 && fixedCellBoxes() == null) {
            val layout = layoutNow()
            val target =
                PanelGeometry
                    .contentScrollRevealing(
                        index = cellIndex,
                        itemCount = cellCount(),
                        columns = contentColumns(layout).coerceAtLeast(1),
                        cellHeightDp = cellHeightDp(layout),
                        scrollDp = contentScrollDp,
                        viewportDp = viewportDp,
                        sectionStart = sectionStart(),
                        sectionTitleDp = SECTION_TITLE_DP,
                    ).coerceIn(0.0, maxContentScrollDp())
            if (target != contentScrollDp) {
                flingScroller.forceFinished(true)
                contentScrollDp = target
                announceItemsMoved()
                invalidate()
            }
        }
    }

    override fun activateItem(index: Int) {
        activateTouchedItem(index)
    }

    private fun activateTouchedItem(index: Int) {
        if (!itemEnabled(index)) return
        onFeedback(FeedbackKind.PRESS)
        val banner = bottomBanner()
        if (banner != null) {
            if (index == bottomItemBase()) {
                banner.onAction()
                return
            }
        } else {
            val bottomIndex = index - bottomItemBase()
            if (bottomIndex in bottomKeys().indices) {
                bottomKeys()[bottomIndex].action()
                return
            }
        }
        if (index == 0) {
            onClose()
            return
        }
        if (index == actionItemIndex()) {
            onEmptyAction()
            return
        }
        val railIndex = index - railItemBase()
        if (railIndex in railLabels.indices) {
            selectRail(railIndex)
            return
        }
        val cellIndex = cellIndexForItem(index)
        if (cellIndex >= 0) {
            if (isSecondaryCellItem(index)) {
                onCellSecondaryActivated(cellIndex)
            } else {
                onCellActivated(cellIndex)
            }
        }
    }
}
