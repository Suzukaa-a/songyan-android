package app.songyan.ime.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import app.songyan.ime.candidate.FloatingGeometry
import app.songyan.ime.candidate.FloatingKeyboardPolicy
import app.songyan.ime.candidate.FloatingSafeArea
import kotlin.math.roundToInt

/**
 * Full-screen overlay wrapper for floating keyboard mode, mounted inside the IME service's root
 * container.
 *
 * When [floating] is false, this view passes through [LayoutParams.WRAP_CONTENT] height and hides
 * all floating chrome so the standard bottom-docked keyboard layout is untouched.
 *
 * When [floating] is true, this view expands to match the display window, wraps [keyboardView] and
 * a compact bottom handle strip inside an elevated rounded card, and supports screen-space
 * `rawX`/`rawY` dragging, continuous real-layout width/height resizing from both bottom corners,
 * and a bottom snap-to-dock zone.
 */
@SuppressLint("ViewConstructor")
class FloatingKeyboardContainer(
    context: Context,
    private val keyboardView: View,
) : FrameLayout(context) {
    private val density get() = resources.displayMetrics.density

    /** Called when the user taps the dock button or releases a drag inside the bottom snap zone. */
    var onDockRequested: () -> Unit = {}

    /** Called during vertical corner resize or bucket restoration to apply key row height percent. */
    var onHeightPercentChanged: (Int) -> Unit = {}

    /** Called after a drag, resize, or accessibility step commits updated geometry for a width bucket. */
    var onGeometryCommitted: (bucketDp: Int, geometry: FloatingGeometry) -> Unit = { _, _ -> }

    /** Called when card bounds or popup touchable geometry may have changed so insets refresh. */
    var onCardBoundsChanged: () -> Unit = {}

    private var savedGeometries: Map<Int, FloatingGeometry> = emptyMap()
    private var currentGeometry: FloatingGeometry? = null
    private var currentBucketDp: Int = 0
    private var safeArea = FloatingSafeArea()
    private var palette = KeyboardPalette.from(context)
    private val cardLocation = IntArray(2)
    private var inSnapZone = false
    private var draggingCard = false

    private val cardBackground =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
        }

    private val handleStrip = HandleStrip(context)
    private val snapPreview = SnapDockPreview(context)

    private val card =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            outlineProvider =
                object : ViewOutlineProvider() {
                    override fun getOutline(
                        view: View,
                        outline: Outline,
                    ) {
                        val radius = if (floating) CARD_CORNER_RADIUS_DP * density else 0f
                        outline.setRoundRect(0, 0, view.width, view.height, radius)
                    }
                }
            // Keep clipToOutline = false so KeyPopupLayer bubbles above the top row are never clipped.
            clipToOutline = false
        }

    var floating: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            applyFloatingMode()
        }

    init {
        clipChildren = false
        clipToPadding = false
        handleStrip.visibility = GONE
        snapPreview.visibility = GONE

        card.addView(
            keyboardView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        card.addView(
            handleStrip,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (HANDLE_STRIP_HEIGHT_DP * density).roundToInt(),
            ),
        )

        addView(
            snapPreview,
            LayoutParams(
                LayoutParams.MATCH_PARENT,
                (SNAP_PREVIEW_HEIGHT_DP * density).roundToInt(),
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
            ),
        )
        addView(
            card,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START),
        )

        wireHandleCallbacks()
        refreshAppearance(palette)
    }

    private fun wireHandleCallbacks() {
        handleStrip.onDock = { onDockRequested() }
        handleStrip.onDragStart = { beginCardDrag() }
        handleStrip.onDragMove = { deltaRawX, deltaRawY, rawY -> moveCardDrag(deltaRawX, deltaRawY, rawY) }
        handleStrip.onDragEnd = { commitCardDrag() }
        handleStrip.onDragStep = { dxDp, dyDp -> stepCardPosition(dxDp, dyDp) }
        handleStrip.onResizeStart = { beginCornerResize() }
        handleStrip.onResizeMove = { deltaRawX, deltaRawY, fromLeft ->
            updateCornerResize(deltaRawX, deltaRawY, fromLeft)
        }
        handleStrip.onResizeEnd = { commitCornerResize() }
        handleStrip.onResizeStep = { dWidthDp, dHeightPct, fromLeft ->
            stepCornerResize(dWidthDp, dHeightPct, fromLeft)
        }
    }

    /** Updates saved per-width geometries from preferences and restores the current bucket if floating. */
    fun updateSavedGeometries(geometries: Map<Int, FloatingGeometry>) {
        savedGeometries = geometries
        if (floating && !draggingCard && resizeStartGeometry == null) {
            restoreForCurrentWidth(applyHeight = true)
        }
    }

    /** Updates system bar and display cutout safe insets (px) and re-clamps the floating card. */
    fun updateSafeInsets(
        leftPx: Int,
        topPx: Int,
        rightPx: Int,
        bottomPx: Int,
    ) {
        val next =
            FloatingSafeArea(
                leftDp = leftPx / density,
                topDp = topPx / density,
                rightDp = rightPx / density,
                bottomDp = bottomPx / density,
            )
        if (next == safeArea) return
        safeArea = next
        updateSnapPreviewMargins()
        if (floating) {
            clampAndApplyCurrent()
        }
    }

    /** Restores and clamps saved coordinates for the new display width bucket after rotation or fold/unfold. */
    fun onDisplayConfigurationChanged() {
        updateSnapPreviewMargins()
        if (floating) {
            restoreForCurrentWidth(applyHeight = true)
        }
    }

    /** Re-reads theme palette colors for the floating card, handle strip, and snap-to-dock outline. */
    fun refreshAppearance(newPalette: KeyboardPalette) {
        palette = newPalette
        val radius = CARD_CORNER_RADIUS_DP * density
        cardBackground.cornerRadius = radius
        cardBackground.setColor(palette.background)
        val strokeColor = ColorUtils.setAlphaComponent(palette.text, 28)
        cardBackground.setStroke((0.75f * density).roundToInt().coerceAtLeast(1), strokeColor)
        if (floating) {
            card.background = cardBackground
        }
        handleStrip.refreshAppearance(palette)
        snapPreview.refreshAppearance(palette)
    }

    /** Writes the floating card's current bounds in window coordinates into [out]. */
    fun cardBoundsInWindow(out: Rect): Boolean {
        if (!floating || !card.isShown || card.width <= 0 || card.height <= 0) return false
        card.getLocationInWindow(cardLocation)
        out.set(
            cardLocation[0],
            cardLocation[1],
            cardLocation[0] + card.width,
            cardLocation[1] + card.height,
        )
        return true
    }

    private fun applyFloatingMode() {
        draggingCard = false
        inSnapZone = false
        resizeStartGeometry = null
        snapPreview.visibility = GONE
        snapPreview.highlighted = false
        if (floating) {
            val padH = (CARD_PADDING_HORIZONTAL_DP * density).roundToInt()
            val padTop = (CARD_PADDING_TOP_DP * density).roundToInt()
            val padBottom = (CARD_PADDING_BOTTOM_DP * density).roundToInt()
            card.setPadding(padH, padTop, padH, padBottom)
            card.background = cardBackground
            card.elevation = CARD_ELEVATION_DP * density
            handleStrip.visibility = VISIBLE
            updateSnapPreviewMargins()
            restoreForCurrentWidth(applyHeight = true)
        } else {
            card.setPadding(0, 0, 0, 0)
            card.background = null
            card.elevation = 0f
            card.translationX = 0f
            card.translationY = 0f
            handleStrip.visibility = GONE
            val params = card.layoutParams as LayoutParams
            params.width = LayoutParams.MATCH_PARENT
            params.height = LayoutParams.WRAP_CONTENT
            card.layoutParams = params
            currentGeometry = null
        }
        requestLayout()
        onCardBoundsChanged()
    }

    private fun updateSnapPreviewMargins() {
        val params = snapPreview.layoutParams as LayoutParams
        val sideMargin = (SNAP_PREVIEW_SIDE_MARGIN_DP * density).roundToInt()
        val bottomMargin = (safeArea.bottomDp * density).roundToInt() + (6f * density).roundToInt()
        if (params.leftMargin != sideMargin ||
            params.rightMargin != sideMargin ||
            params.bottomMargin != bottomMargin
        ) {
            params.leftMargin = sideMargin
            params.rightMargin = sideMargin
            params.bottomMargin = bottomMargin
            snapPreview.layoutParams = params
        }
    }

    override fun onMeasure(
        widthMeasureSpec: Int,
        heightMeasureSpec: Int,
    ) {
        if (!floating) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val targetWidth =
            when (MeasureSpec.getMode(widthMeasureSpec)) {
                MeasureSpec.EXACTLY, MeasureSpec.AT_MOST -> MeasureSpec.getSize(widthMeasureSpec)
                else -> resources.displayMetrics.widthPixels
            }
        val targetHeight =
            when (MeasureSpec.getMode(heightMeasureSpec)) {
                MeasureSpec.EXACTLY, MeasureSpec.AT_MOST -> MeasureSpec.getSize(heightMeasureSpec)
                else -> resources.displayMetrics.heightPixels
            }
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(targetWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(targetHeight, MeasureSpec.EXACTLY),
        )
    }

    override fun onLayout(
        changed: Boolean,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
    ) {
        super.onLayout(changed, left, top, right, bottom)
        if (!floating) return
        val displayW = ((right - left) / density).takeIf { it > 0f } ?: displayWidthDp()
        val bucket = FloatingKeyboardPolicy.widthBucketDp(displayW.roundToInt())
        if (currentGeometry == null || bucket != currentBucketDp) {
            restoreForCurrentWidth(applyHeight = true)
        } else {
            clampAndApplyCurrent()
        }
        onCardBoundsChanged()
    }

    private fun displayWidthDp(): Float {
        val px = width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        return px / density
    }

    private fun displayHeightDp(): Float {
        val px = height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        return px / density
    }

    private fun estimatedCardHeightDp(): Float {
        val measured = card.height.takeIf { it > 0 } ?: card.measuredHeight
        return if (measured > 0) measured / density else DEFAULT_ESTIMATED_CARD_HEIGHT_DP
    }

    private fun restoreForCurrentWidth(applyHeight: Boolean) {
        val displayW = displayWidthDp()
        val displayH = displayHeightDp()
        val cardH = estimatedCardHeightDp()
        val bucket = FloatingKeyboardPolicy.widthBucketDp(displayW.roundToInt())
        currentBucketDp = bucket
        val base =
            savedGeometries[bucket]
                ?: FloatingKeyboardPolicy.defaultGeometry(displayW, displayH, cardH, safeArea)
        val clamped = FloatingKeyboardPolicy.clampGeometry(base, displayW, displayH, cardH, safeArea)
        currentGeometry = clamped
        if (applyHeight) {
            onHeightPercentChanged(clamped.heightPercent)
        }
        applyGeometryToCard(clamped)
    }

    private fun clampAndApplyCurrent() {
        val geom = currentGeometry ?: return
        val clamped =
            FloatingKeyboardPolicy.clampGeometry(
                geom,
                displayWidthDp(),
                displayHeightDp(),
                estimatedCardHeightDp(),
                safeArea,
            )
        currentGeometry = clamped
        applyGeometryToCard(clamped)
    }

    private fun applyGeometryToCard(geometry: FloatingGeometry) {
        val widthPx = (geometry.widthDp * density).roundToInt().coerceAtLeast(1)
        val params = card.layoutParams as LayoutParams
        if (params.width != widthPx) {
            params.width = widthPx
            card.layoutParams = params
        }
        card.translationX = geometry.xDp * density
        card.translationY = geometry.yDp * density
        onCardBoundsChanged()
    }

    // --- Drag handling -------------------------------------------------------------------------

    private var dragStartGeometry: FloatingGeometry? = null

    private fun beginCardDrag() {
        dragStartGeometry = currentGeometry ?: return
        draggingCard = true
        inSnapZone = false
        snapPreview.highlighted = false
        snapPreview.visibility = VISIBLE
    }

    private fun moveCardDrag(
        deltaRawX: Float,
        deltaRawY: Float,
        rawY: Float,
    ) {
        val start = dragStartGeometry ?: return
        val displayW = displayWidthDp()
        val displayH = displayHeightDp()
        val cardH = estimatedCardHeightDp()
        val moved =
            FloatingKeyboardPolicy.clampGeometry(
                start.copy(
                    xDp = start.xDp + deltaRawX / density,
                    yDp = start.yDp + deltaRawY / density,
                ),
                displayW,
                displayH,
                cardH,
                safeArea,
            )
        currentGeometry = moved
        applyGeometryToCard(moved)

        val windowLoc = IntArray(2)
        getLocationOnScreen(windowLoc)
        val pointerYDp = (rawY - windowLoc[1]) / density
        val nextSnap = FloatingKeyboardPolicy.isInSnapDockZone(pointerYDp, displayH, safeArea.bottomDp)
        if (nextSnap != inSnapZone) {
            inSnapZone = nextSnap
            snapPreview.highlighted = nextSnap
        }
    }

    private fun commitCardDrag() {
        val shouldDock = inSnapZone
        draggingCard = false
        inSnapZone = false
        dragStartGeometry = null
        snapPreview.highlighted = false
        snapPreview.visibility = GONE
        if (shouldDock) {
            onDockRequested()
            return
        }
        persistCurrentGeometry()
    }

    private fun stepCardPosition(
        dxDp: Float,
        dyDp: Float,
    ) {
        val current = currentGeometry ?: return
        val next =
            FloatingKeyboardPolicy.clampGeometry(
                current.copy(xDp = current.xDp + dxDp, yDp = current.yDp + dyDp),
                displayWidthDp(),
                displayHeightDp(),
                estimatedCardHeightDp(),
                safeArea,
            )
        currentGeometry = next
        applyGeometryToCard(next)
        persistCurrentGeometry()
    }

    // --- Corner resize handling ----------------------------------------------------------------

    private var resizeStartGeometry: FloatingGeometry? = null

    private fun beginCornerResize() {
        resizeStartGeometry = currentGeometry
    }

    private fun updateCornerResize(
        deltaRawX: Float,
        deltaRawY: Float,
        fromLeft: Boolean,
    ) {
        val start = resizeStartGeometry ?: return
        val next =
            FloatingKeyboardPolicy.applyCornerResize(
                start = start,
                deltaXDp = deltaRawX / density,
                deltaYDp = deltaRawY / density,
                fromLeft = fromLeft,
                displayWidthDp = displayWidthDp(),
                displayHeightDp = displayHeightDp(),
                cardHeightDp = estimatedCardHeightDp(),
                safeArea = safeArea,
            )
        val heightChanged = currentGeometry?.heightPercent != next.heightPercent
        currentGeometry = next
        if (heightChanged) {
            onHeightPercentChanged(next.heightPercent)
        }
        applyGeometryToCard(next)
    }

    private fun commitCornerResize() {
        resizeStartGeometry = null
        persistCurrentGeometry()
    }

    private fun stepCornerResize(
        dWidthDp: Float,
        dHeightPct: Int,
        fromLeft: Boolean,
    ) {
        val current = currentGeometry ?: return
        val next =
            FloatingKeyboardPolicy.applyCornerResize(
                start = current,
                deltaXDp = if (fromLeft) -dWidthDp else dWidthDp,
                deltaYDp = dHeightPct * FloatingKeyboardPolicy.DP_PER_HEIGHT_PERCENT,
                fromLeft = fromLeft,
                displayWidthDp = displayWidthDp(),
                displayHeightDp = displayHeightDp(),
                cardHeightDp = estimatedCardHeightDp(),
                safeArea = safeArea,
            )
        currentGeometry = next
        onHeightPercentChanged(next.heightPercent)
        applyGeometryToCard(next)
        persistCurrentGeometry()
    }

    private fun persistCurrentGeometry() {
        val geom = currentGeometry ?: return
        val bucket =
            currentBucketDp.takeIf { it > 0 } ?: FloatingKeyboardPolicy.widthBucketDp(displayWidthDp().roundToInt())
        currentBucketDp = bucket
        val updated = savedGeometries.toMutableMap().apply { put(bucket, geom) }
        savedGeometries = updated
        onGeometryCommitted(bucket, geom)
    }

    // --- Bottom Handle Strip -------------------------------------------------------------------

    private class HandleStrip(
        context: Context,
    ) : FrameLayout(context) {
        private val density = resources.displayMetrics.density
        var onDock: () -> Unit = {}
        var onDragStart: () -> Unit = {}
        var onDragMove: (deltaRawX: Float, deltaRawY: Float, rawY: Float) -> Unit = { _, _, _ -> }
        var onDragEnd: () -> Unit = {}
        var onDragStep: (dxDp: Float, dyDp: Float) -> Unit = { _, _ -> }
        var onResizeStart: () -> Unit = {}
        var onResizeMove: (deltaRawX: Float, deltaRawY: Float, fromLeft: Boolean) -> Unit = { _, _, _ -> }
        var onResizeEnd: () -> Unit = {}
        var onResizeStep: (dWidthDp: Float, dHeightPct: Int, fromLeft: Boolean) -> Unit = { _, _, _ -> }

        private val leftGrip = CornerResizeGrip(context, fromLeft = true)
        private val dragPill = DragPillHandle(context)
        private val dockButton = DockButton(context)
        private val rightGrip = CornerResizeGrip(context, fromLeft = false)

        init {
            val gripSize = (CORNER_TARGET_DP * density).roundToInt()
            val dockSize = (DOCK_TARGET_DP * density).roundToInt()
            val stripHeight = (HANDLE_STRIP_HEIGHT_DP * density).roundToInt()

            addView(
                dragPill,
                LayoutParams(LayoutParams.MATCH_PARENT, stripHeight, Gravity.CENTER).apply {
                    leftMargin = gripSize
                    rightMargin = gripSize + dockSize
                },
            )
            addView(
                leftGrip,
                LayoutParams(gripSize, stripHeight, Gravity.START or Gravity.BOTTOM),
            )
            addView(
                dockButton,
                LayoutParams(dockSize, stripHeight, Gravity.END or Gravity.CENTER_VERTICAL).apply {
                    rightMargin = gripSize
                },
            )
            addView(
                rightGrip,
                LayoutParams(gripSize, stripHeight, Gravity.END or Gravity.BOTTOM),
            )

            dockButton.setOnClickListener { onDock() }
            dragPill.onDragStart = { onDragStart() }
            dragPill.onDragMove = { dx, dy, rawY -> onDragMove(dx, dy, rawY) }
            dragPill.onDragEnd = { onDragEnd() }
            dragPill.onStep = { dx, dy -> onDragStep(dx, dy) }
            dragPill.onDock = { onDock() }

            leftGrip.onResizeStart = { onResizeStart() }
            leftGrip.onResizeMove = { dx, dy -> onResizeMove(dx, dy, true) }
            leftGrip.onResizeEnd = { onResizeEnd() }
            leftGrip.onStep = { dw, dh -> onResizeStep(dw, dh, true) }

            rightGrip.onResizeStart = { onResizeStart() }
            rightGrip.onResizeMove = { dx, dy -> onResizeMove(dx, dy, false) }
            rightGrip.onResizeEnd = { onResizeEnd() }
            rightGrip.onStep = { dw, dh -> onResizeStep(dw, dh, false) }
        }

        fun refreshAppearance(palette: KeyboardPalette) {
            leftGrip.palette = palette
            dragPill.palette = palette
            dockButton.palette = palette
            rightGrip.palette = palette
        }
    }

    /** Centered drag pill handle; drags the floating card smoothly along both axes. */
    private class DragPillHandle(
        context: Context,
    ) : View(context) {
        var onDragStart: () -> Unit = {}
        var onDragMove: (deltaRawX: Float, deltaRawY: Float, rawY: Float) -> Unit = { _, _, _ -> }
        var onDragEnd: () -> Unit = {}
        var onStep: (dxDp: Float, dyDp: Float) -> Unit = { _, _ -> }
        var onDock: () -> Unit = {}

        var palette: KeyboardPalette = KeyboardPalette.from(context)
            set(value) {
                field = value
                invalidate()
            }

        private val density = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val pill = RectF()
        private var startRawX = 0f
        private var startRawY = 0f
        private var active = false

        init {
            contentDescription = context.getString(R.string.ime_floating_drag_handle)
            isFocusable = true
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.addAction(
                AccessibilityNodeInfo.AccessibilityAction(
                    ACTION_MOVE_UP,
                    context.getString(R.string.ime_floating_action_move_up),
                ),
            )
            info.addAction(
                AccessibilityNodeInfo.AccessibilityAction(
                    ACTION_MOVE_DOWN,
                    context.getString(R.string.ime_floating_action_move_down),
                ),
            )
            info.addAction(
                AccessibilityNodeInfo.AccessibilityAction(
                    ACTION_MOVE_LEFT,
                    context.getString(R.string.ime_floating_action_move_left),
                ),
            )
            info.addAction(
                AccessibilityNodeInfo.AccessibilityAction(
                    ACTION_MOVE_RIGHT,
                    context.getString(R.string.ime_floating_action_move_right),
                ),
            )
            info.addAction(
                AccessibilityNodeInfo.AccessibilityAction(
                    ACTION_DOCK,
                    context.getString(R.string.ime_floating_dock),
                ),
            )
        }

        override fun performAccessibilityAction(
            action: Int,
            arguments: Bundle?,
        ): Boolean =
            when (action) {
                ACTION_MOVE_UP -> {
                    onStep(0f, -A11Y_MOVE_STEP_DP)
                    true
                }
                ACTION_MOVE_DOWN -> {
                    onStep(0f, A11Y_MOVE_STEP_DP)
                    true
                }
                ACTION_MOVE_LEFT -> {
                    onStep(-A11Y_MOVE_STEP_DP, 0f)
                    true
                }
                ACTION_MOVE_RIGHT -> {
                    onStep(A11Y_MOVE_STEP_DP, 0f)
                    true
                }
                ACTION_DOCK -> {
                    onDock()
                    true
                }
                else -> super.performAccessibilityAction(action, arguments)
            }

        override fun onDraw(canvas: Canvas) {
            paint.style = Paint.Style.FILL
            paint.color = if (active) palette.accent else palette.muted
            paint.alpha = if (active) 220 else 115
            val w = minOf(48f * density, width * 0.55f)
            val h = 5f * density
            if (w <= 0f) return
            val cx = width / 2f
            val cy = height / 2f
            pill.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
            canvas.drawRoundRect(pill, h / 2f, h / 2f, paint)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startRawX = event.rawX
                    startRawY = event.rawY
                    active = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    onDragStart()
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!active) return true
                    onDragMove(event.rawX - startRawX, event.rawY - startRawY, event.rawY)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (active) {
                        active = false
                        onDragEnd()
                        invalidate()
                    }
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }

    /** Bottom-left or bottom-right L-shaped corner grip for continuous width + height resizing. */
    private class CornerResizeGrip(
        context: Context,
        private val fromLeft: Boolean,
    ) : View(context) {
        var onResizeStart: () -> Unit = {}
        var onResizeMove: (deltaRawX: Float, deltaRawY: Float) -> Unit = { _, _ -> }
        var onResizeEnd: () -> Unit = {}
        var onStep: (dWidthDp: Float, dHeightPct: Int) -> Unit = { _, _ -> }

        var palette: KeyboardPalette = KeyboardPalette.from(context)
            set(value) {
                field = value
                invalidate()
            }

        private val density = resources.displayMetrics.density
        private val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
        private val path = Path()
        private var startRawX = 0f
        private var startRawY = 0f
        private var active = false

        init {
            contentDescription =
                context.getString(
                    if (fromLeft) R.string.ime_floating_resize_left else R.string.ime_floating_resize_right,
                )
            isFocusable = true
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.addAction(
                AccessibilityNodeInfo.AccessibilityAction(
                    ACTION_RESIZE_WIDER,
                    context.getString(R.string.ime_floating_action_wider),
                ),
            )
            info.addAction(
                AccessibilityNodeInfo.AccessibilityAction(
                    ACTION_RESIZE_NARROWER,
                    context.getString(R.string.ime_floating_action_narrower),
                ),
            )
            info.addAction(
                AccessibilityNodeInfo.AccessibilityAction(
                    ACTION_RESIZE_TALLER,
                    context.getString(R.string.ime_floating_action_taller),
                ),
            )
            info.addAction(
                AccessibilityNodeInfo.AccessibilityAction(
                    ACTION_RESIZE_SHORTER,
                    context.getString(R.string.ime_floating_action_shorter),
                ),
            )
        }

        override fun performAccessibilityAction(
            action: Int,
            arguments: Bundle?,
        ): Boolean =
            when (action) {
                ACTION_RESIZE_WIDER -> {
                    onStep(A11Y_RESIZE_WIDTH_STEP_DP, 0)
                    true
                }
                ACTION_RESIZE_NARROWER -> {
                    onStep(-A11Y_RESIZE_WIDTH_STEP_DP, 0)
                    true
                }
                ACTION_RESIZE_TALLER -> {
                    onStep(0f, A11Y_RESIZE_HEIGHT_STEP_PCT)
                    true
                }
                ACTION_RESIZE_SHORTER -> {
                    onStep(0f, -A11Y_RESIZE_HEIGHT_STEP_PCT)
                    true
                }
                else -> super.performAccessibilityAction(action, arguments)
            }

        override fun onDraw(canvas: Canvas) {
            paint.color = if (active) palette.accent else palette.muted
            paint.alpha = if (active) 235 else 150
            paint.strokeWidth = 2f * density
            val arm = 12f * density
            val corner = 4f * density
            val padH = 6f * density
            val padB = 6f * density
            path.reset()
            if (fromLeft) {
                val x = padH
                val y = height - padB
                path.moveTo(x, y - arm)
                path.lineTo(x, y - corner)
                path.quadTo(x, y, x + corner, y)
                path.lineTo(x + arm, y)
            } else {
                val x = width - padH
                val y = height - padB
                path.moveTo(x, y - arm)
                path.lineTo(x, y - corner)
                path.quadTo(x, y, x - corner, y)
                path.lineTo(x - arm, y)
            }
            canvas.drawPath(path, paint)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startRawX = event.rawX
                    startRawY = event.rawY
                    active = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    onResizeStart()
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!active) return true
                    onResizeMove(event.rawX - startRawX, event.rawY - startRawY)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (active) {
                        active = false
                        onResizeEnd()
                        invalidate()
                    }
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }

    /** Dock-to-bottom button (`vertical_align_bottom` icon) in the floating handle strip. */
    private class DockButton(
        context: Context,
    ) : View(context) {
        var palette: KeyboardPalette = KeyboardPalette.from(context)
            set(value) {
                field = value
                invalidate()
            }

        private val density = resources.displayMetrics.density
        private val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
        private val path = Path()

        init {
            contentDescription = context.getString(R.string.ime_floating_dock)
            isClickable = true
            isFocusable = true
            val attrs = intArrayOf(android.R.attr.selectableItemBackgroundBorderless)
            val styled = context.obtainStyledAttributes(attrs)
            try {
                background = styled.getDrawable(0)
            } finally {
                styled.recycle()
            }
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.className = Button::class.java.name
        }

        override fun onDraw(canvas: Canvas) {
            paint.color = palette.muted
            paint.strokeWidth = 1.8f * density
            val cx = width / 2f
            val cy = height / 2f
            val topY = cy - 6.5f * density
            val tipY = cy + 2.5f * density
            val barY = cy + 6.5f * density
            val wing = 4f * density
            val halfBar = 6.5f * density

            path.reset()
            // Downward arrow stem + arrowhead
            path.moveTo(cx, topY)
            path.lineTo(cx, tipY)
            path.moveTo(cx - wing, tipY - wing)
            path.lineTo(cx, tipY)
            path.lineTo(cx + wing, tipY - wing)
            // Bottom dock bar
            path.moveTo(cx - halfBar, barY)
            path.lineTo(cx + halfBar, barY)
            canvas.drawPath(path, paint)
        }
    }

    /** Subtle dashed outline at the bottom of the screen previewing the snap-to-dock zone while dragging. */
    private class SnapDockPreview(
        context: Context,
    ) : View(context) {
        private val density = resources.displayMetrics.density
        private var palette = KeyboardPalette.from(context)
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.5f * density
                pathEffect = DashPathEffect(floatArrayOf(6f * density, 5f * density), 0f)
            }
        private val rect = RectF()

        var highlighted: Boolean = false
            set(value) {
                if (field == value) return
                field = value
                invalidate()
            }

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            isClickable = false
            isFocusable = false
        }

        fun refreshAppearance(newPalette: KeyboardPalette) {
            palette = newPalette
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val inset = strokePaint.strokeWidth
            rect.set(inset, inset, width - inset, height - inset)
            val radius = 12f * density
            if (highlighted) {
                fillPaint.color = ColorUtils.setAlphaComponent(palette.accent, 38)
                strokePaint.color = ColorUtils.setAlphaComponent(palette.accent, 210)
            } else {
                fillPaint.color = ColorUtils.setAlphaComponent(palette.background, 96)
                strokePaint.color = ColorUtils.setAlphaComponent(palette.muted, 130)
            }
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
            canvas.drawRoundRect(rect, radius, radius, strokePaint)
        }
    }

    private companion object {
        const val CARD_CORNER_RADIUS_DP = 24f
        const val CARD_ELEVATION_DP = 10f
        const val CARD_PADDING_HORIZONTAL_DP = 8f
        const val CARD_PADDING_TOP_DP = 6f
        const val CARD_PADDING_BOTTOM_DP = 4f
        const val HANDLE_STRIP_HEIGHT_DP = 32f
        const val CORNER_TARGET_DP = 36f
        const val DOCK_TARGET_DP = 34f
        const val SNAP_PREVIEW_HEIGHT_DP = 24f
        const val SNAP_PREVIEW_SIDE_MARGIN_DP = 24f
        const val DEFAULT_ESTIMATED_CARD_HEIGHT_DP = 310f

        const val A11Y_MOVE_STEP_DP = 24f
        const val A11Y_RESIZE_WIDTH_STEP_DP = 24f
        const val A11Y_RESIZE_HEIGHT_STEP_PCT = 10

        const val ACTION_MOVE_UP = 0x1001
        const val ACTION_MOVE_DOWN = 0x1002
        const val ACTION_MOVE_LEFT = 0x1003
        const val ACTION_MOVE_RIGHT = 0x1004
        const val ACTION_DOCK = 0x1005
        const val ACTION_RESIZE_WIDER = 0x1006
        const val ACTION_RESIZE_NARROWER = 0x1007
        const val ACTION_RESIZE_TALLER = 0x1008
        const val ACTION_RESIZE_SHORTER = 0x1009
    }
}
