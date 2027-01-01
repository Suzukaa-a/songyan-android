package app.songyan.ime.ime

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import app.songyan.ime.candidate.FloatingGeometry
import app.songyan.ime.candidate.FloatingKeyboardPolicy
import app.songyan.ime.candidate.FloatingPositions
import app.songyan.ime.candidate.FloatingSafeArea
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Full-screen overlay wrapper for floating keyboard mode. When docked it passes through
 * [LayoutParams.WRAP_CONTENT] and hides all floating chrome; when floating it hosts [panelContainer]
 * (keyboard + extension panels) and a bottom handle strip inside an elevated rounded card.
 */
@SuppressLint("ViewConstructor", "RtlHardcoded")
class FloatingKeyboardContainer(
    context: Context,
    keyboardView: View,
) : FrameLayout(context) {
    private val density get() = resources.displayMetrics.density

    var onDockRequested: () -> Unit = {}
    var onGeometryCommitted: (landscape: Boolean, geometry: FloatingGeometry) -> Unit = { _, _ -> }
    var onCardBoundsChanged: () -> Unit = {}

    private var savedPositions = FloatingPositions()
    private var currentGeometry: FloatingGeometry? = null
    private var currentLandscape: Boolean? = null
    private var needsRestore = false
    private var safeArea = FloatingSafeArea()
    private var palette = KeyboardPalette.from(context)
    private val cardLocation = IntArray(2)
    private val dragStartCardRect = Rect()
    private var gestureStart: FloatingGeometry? = null
    private var draggingCard = false
    private var inSnapZone = false

    private val cardBackground = KeyboardBackgroundDrawable(palette)
    private val snapPreviewDrawable = GradientDrawable().apply { shape = GradientDrawable.RECTANGLE }
    internal val snapPreview =
        View(context).apply {
            background = snapPreviewDrawable
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = GONE
        }

    /** Hosts the keyboard view and any extension panel inside the card (docked or floating). */
    val panelContainer: FrameLayout =
        FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
        }

    internal val dragGrip: GripView
    internal val resizeGrip: GripView
    internal val dockButton: ImageButton
    internal val handleStrip: LinearLayout
    internal val card =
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
                        outline.setRoundRect(0, 0, view.width, view.height, if (floating) 24f * density else 0f)
                    }
                }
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
        val controlPx = dp(HANDLE_TARGET_DP)

        val pillRect = RectF()
        dragGrip =
            GripView(
                context,
                context.getString(R.string.ime_floating_drag_handle),
                ::beginDrag,
                ::moveDrag,
                ::endDrag,
            ) {
                canvas,
                paint,
                active,
                ->
                paint.style = Paint.Style.FILL
                paint.color = if (active) palette.accent else palette.muted
                paint.alpha = if (active) 220 else 115
                val w = minOf(48f * density, width * 0.55f)
                val h = 5f * density
                if (w > 0f) {
                    val stripW = (parent as? View)?.width?.takeIf { it > 0 }?.toFloat() ?: width.toFloat()
                    val centerX = dragPillCenterX(stripW, left.toFloat(), width.toFloat(), w)
                    pillRect.set(centerX - w / 2f, (height - h) / 2f, centerX + w / 2f, (height + h) / 2f)
                    canvas.drawRoundRect(pillRect, h / 2f, h / 2f, paint)
                }
            }
        addAction(dragGrip, R.string.ime_floating_action_move_up) { step(0f, -24f, 0f) }
        addAction(dragGrip, R.string.ime_floating_action_move_down) { step(0f, 24f, 0f) }
        addAction(dragGrip, R.string.ime_floating_action_move_left) { step(-24f, 0f, 0f) }
        addAction(dragGrip, R.string.ime_floating_action_move_right) { step(24f, 0f, 0f) }
        addAction(dragGrip, R.string.ime_floating_dock) { onDockRequested() }

        val cornerPath = Path()
        resizeGrip =
            GripView(
                context,
                context.getString(R.string.ime_floating_resize),
                { gestureStart = currentGeometry },
                {
                    dx,
                    _,
                    ->
                    gestureStart?.let { start ->
                        applyGeometry(
                            FloatingKeyboardPolicy.resizeGeometry(
                                start = start,
                                deltaXDp = dx / density,
                                isRtl = isLayoutRtl(),
                                displayWidthDp = displayWDp(),
                                displayHeightDp = displayHDp(),
                                cardHeightDp = cardHDp(),
                                safeArea = safeArea,
                            ),
                            notifyBounds = true,
                        )
                    }
                },
                ::endResize,
            ) { canvas, paint, active ->
                paint.style = Paint.Style.STROKE
                paint.strokeCap = Paint.Cap.ROUND
                paint.strokeJoin = Paint.Join.ROUND
                paint.strokeWidth = 2f * density
                paint.color = if (active) palette.accent else palette.muted
                paint.alpha = if (active) 235 else 150
                val bracket =
                    cornerBracket(
                        width = width.toFloat(),
                        height = height.toFloat(),
                        inset = 12f * density,
                        arm = 12f * density,
                        radius = 4f * density,
                        isRtl = layoutDirection == LAYOUT_DIRECTION_RTL,
                    )
                cornerPath.reset()
                cornerPath.moveTo(bracket.startX, bracket.startY)
                cornerPath.lineTo(bracket.cornerX, bracket.beforeCornerY)
                cornerPath.quadTo(bracket.cornerX, bracket.cornerY, bracket.afterCornerX, bracket.cornerY)
                cornerPath.lineTo(bracket.endX, bracket.endY)
                canvas.drawPath(cornerPath, paint)
            }
        addAction(resizeGrip, R.string.ime_floating_action_wider) { step(0f, 0f, 24f) }
        addAction(resizeGrip, R.string.ime_floating_action_narrower) { step(0f, 0f, -24f) }

        dockButton =
            ImageButton(context).apply {
                contentDescription = context.getString(R.string.ime_floating_dock)
                setImageResource(R.drawable.ic_floating_dock)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                dp(12f).let { setPadding(it, it, it, it) }
                val a = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackgroundBorderless))
                background = a.getDrawable(0)
                a.recycle()
                setOnClickListener { onDockRequested() }
            }

        handleStrip =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                visibility = GONE
                addView(dragGrip, LinearLayout.LayoutParams(0, controlPx, 1f))
                addView(dockButton, LinearLayout.LayoutParams(controlPx, controlPx))
                addView(resizeGrip, LinearLayout.LayoutParams(controlPx, controlPx))
            }

        panelContainer.addView(keyboardView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        card.addView(panelContainer, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        card.addView(handleStrip, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, controlPx))
        addView(
            snapPreview,
            LayoutParams(
                LayoutParams.MATCH_PARENT,
                dp(FloatingKeyboardPolicy.SNAP_DOCK_ZONE_DP),
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
            ),
        )
        addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.LEFT))
        refreshAppearance(palette)
    }

    fun updateSavedPositions(positions: FloatingPositions) {
        savedPositions = positions
        if (floating && !draggingCard && gestureStart == null && width > 0 && height > 0) restoreForOrientation()
    }

    fun updateSafeInsets(
        leftPx: Int,
        topPx: Int,
        rightPx: Int,
        bottomPx: Int,
    ) {
        val next = FloatingSafeArea(leftPx / density, topPx / density, rightPx / density, bottomPx / density)
        if (next == safeArea) return
        safeArea = next
        updateSnapPreviewMargins()
        if (floating && !needsRestore) currentGeometry?.let { applyGeometry(clamp(it), !draggingCard) }
    }

    fun refreshAppearance(newPalette: KeyboardPalette) {
        palette = newPalette
        cardBackground.palette = palette
        cardBackground.cornerRadiusPx = 24f * density
        if (floating) card.background = cardBackground
        dockButton.imageTintList = ColorStateList.valueOf(palette.muted)
        dragGrip.invalidate()
        resizeGrip.invalidate()
        styleSnapPreview()
    }

    fun cardBoundsInWindow(out: Rect): Boolean {
        if (!floating || !card.isShown || card.width <= 0 || card.height <= 0) return false
        if (draggingCard && !dragStartCardRect.isEmpty) {
            out.set(dragStartCardRect)
            return true
        }
        card.getLocationInWindow(cardLocation)
        out.set(cardLocation[0], cardLocation[1], cardLocation[0] + card.width, cardLocation[1] + card.height)
        return true
    }

    private fun applyFloatingMode() {
        draggingCard = false
        inSnapZone = false
        gestureStart = null
        snapPreview.visibility = GONE
        currentGeometry = null
        currentLandscape = null
        needsRestore = floating
        if (floating) {
            card.setPadding(0, 0, 0, 0)
            panelContainer.setPadding(dp(8f), dp(6f), dp(8f), 0)
            cardBackground.cornerRadiusPx = 24f * density
            card.background = cardBackground
            card.elevation = 10f * density
            handleStrip.visibility = VISIBLE
            updateSnapPreviewMargins()
        } else {
            card.setPadding(0, 0, 0, 0)
            panelContainer.setPadding(0, 0, 0, 0)
            card.background = null
            card.elevation = 0f
            card.translationX = 0f
            card.translationY = 0f
            handleStrip.visibility = GONE
            (card.layoutParams as LayoutParams).apply {
                width = LayoutParams.MATCH_PARENT
                height = LayoutParams.WRAP_CONTENT
                card.layoutParams = this
            }
        }
        requestLayout()
        onCardBoundsChanged()
    }

    private fun styleSnapPreview() {
        snapPreviewDrawable.cornerRadius = 12f * density
        val strokePx = dp(1.5f).coerceAtLeast(1)
        val fill =
            ColorUtils.setAlphaComponent(
                if (inSnapZone) palette.accent else palette.background,
                if (inSnapZone) 38 else 96,
            )
        val stroke =
            ColorUtils.setAlphaComponent(
                if (inSnapZone) palette.accent else palette.muted,
                if (inSnapZone) 210 else 130,
            )
        snapPreviewDrawable.setColor(fill)
        snapPreviewDrawable.setStroke(strokePx, stroke, 6f * density, 5f * density)
    }

    private fun updateSnapPreviewMargins() {
        val params = snapPreview.layoutParams as LayoutParams
        val left = dp(safeArea.leftDp + 16f)
        val right = dp(safeArea.rightDp + 16f)
        val bottom = dp(safeArea.bottomDp)
        if (params.leftMargin != left || params.rightMargin != right || params.bottomMargin != bottom) {
            params.setMargins(left, 0, right, bottom)
            snapPreview.layoutParams = params
        }
    }

    override fun onRtlPropertiesChanged(layoutDirection: Int) {
        super.onRtlPropertiesChanged(layoutDirection)
        dragGrip.invalidate()
        resizeGrip.invalidate()
    }

    override fun onMeasure(
        widthMeasureSpec: Int,
        heightMeasureSpec: Int,
    ) {
        if (!floating) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val w =
            if (MeasureSpec.getMode(widthMeasureSpec) ==
                MeasureSpec.UNSPECIFIED
            ) {
                resources.displayMetrics.widthPixels
            } else {
                MeasureSpec.getSize(widthMeasureSpec)
            }
        val h =
            if (MeasureSpec.getMode(heightMeasureSpec) ==
                MeasureSpec.UNSPECIFIED
            ) {
                resources.displayMetrics.heightPixels
            } else {
                MeasureSpec.getSize(heightMeasureSpec)
            }
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY),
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
        if (!floating || right <= left || bottom <= top) return
        val landscape = (right - left) > (bottom - top)
        if (needsRestore || currentGeometry == null || currentLandscape != landscape) {
            needsRestore = false
            updateSnapPreviewMargins()
            restoreForOrientation()
        } else {
            currentGeometry?.let { applyGeometry(clamp(it), !draggingCard) }
        }
        if (!draggingCard) onCardBoundsChanged()
    }

    private fun displayWDp() = (width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) / density

    private fun displayHDp() = (height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels) / density

    private fun cardHDp() = (card.height.takeIf { it > 0 } ?: card.measuredHeight) / density

    private fun clamp(g: FloatingGeometry) =
        FloatingKeyboardPolicy.clampGeometry(g, displayWDp(), displayHDp(), cardHDp(), safeArea)

    private fun restoreForOrientation() {
        val landscape = displayWDp() > displayHDp()
        currentLandscape = landscape
        val base =
            savedPositions.get(landscape)
                ?: FloatingKeyboardPolicy.defaultGeometry(displayWDp(), displayHDp(), cardHDp(), safeArea)
        applyGeometry(clamp(base), notifyBounds = true)
    }

    private fun applyGeometry(
        geometry: FloatingGeometry,
        notifyBounds: Boolean,
    ) {
        currentGeometry = geometry
        val widthPx = dp(geometry.widthDp).coerceAtLeast(1)
        val params = card.layoutParams as LayoutParams
        if (params.width != widthPx) {
            params.width = widthPx
            card.layoutParams = params
        }
        card.translationX = geometry.xDp * density
        card.translationY = geometry.yDp * density
        if (notifyBounds) onCardBoundsChanged()
    }

    private fun beginDrag() {
        gestureStart = currentGeometry ?: return
        card.getLocationInWindow(cardLocation)
        dragStartCardRect.set(
            cardLocation[0],
            cardLocation[1],
            cardLocation[0] + card.width,
            cardLocation[1] + card.height,
        )
        draggingCard = true
        inSnapZone = false
        styleSnapPreview()
        snapPreview.visibility = VISIBLE
    }

    private fun moveDrag(
        dx: Float,
        dy: Float,
    ) {
        val start = gestureStart ?: return
        val unclampedY = start.yDp + dy / density
        applyGeometry(clamp(start.copy(xDp = start.xDp + dx / density, yDp = unclampedY)), notifyBounds = false)
        val nextSnap = FloatingKeyboardPolicy.shouldDock(unclampedY + cardHDp(), displayHDp(), safeArea.bottomDp)
        if (nextSnap != inSnapZone) {
            inSnapZone = nextSnap
            styleSnapPreview()
        }
    }

    private fun endDrag(cancelled: Boolean) {
        val dock = !cancelled && inSnapZone
        val start = gestureStart
        draggingCard = false
        inSnapZone = false
        gestureStart = null
        dragStartCardRect.setEmpty()
        snapPreview.visibility = GONE
        when {
            cancelled -> start?.let { applyGeometry(it, notifyBounds = true) }
            dock -> onDockRequested()
            else -> {
                onCardBoundsChanged()
                persistGeometry()
            }
        }
    }

    private fun endResize(cancelled: Boolean) {
        val start = gestureStart
        gestureStart = null
        if (cancelled) start?.let { applyGeometry(it, notifyBounds = true) } else persistGeometry()
    }

    private fun isLayoutRtl(): Boolean = layoutDirection == LAYOUT_DIRECTION_RTL

    private fun step(
        dxDp: Float,
        dyDp: Float,
        dwDp: Float,
    ) {
        val current = currentGeometry ?: return
        val next =
            if (dwDp != 0f) {
                val rtl = isLayoutRtl()
                FloatingKeyboardPolicy.resizeGeometry(
                    start = current,
                    deltaXDp = if (rtl) -dwDp else dwDp,
                    isRtl = rtl,
                    displayWidthDp = displayWDp(),
                    displayHeightDp = displayHDp(),
                    cardHeightDp = cardHDp(),
                    safeArea = safeArea,
                )
            } else {
                clamp(FloatingGeometry(current.xDp + dxDp, current.yDp + dyDp, current.widthDp))
            }
        applyGeometry(next, notifyBounds = true)
        persistGeometry()
    }

    private fun persistGeometry() {
        val geom = currentGeometry ?: return
        val landscape = currentLandscape ?: (displayWDp() > displayHDp())
        currentLandscape = landscape
        savedPositions = savedPositions.with(landscape, geom)
        onGeometryCommitted(landscape, geom)
    }

    private fun addAction(
        view: View,
        labelRes: Int,
        action: () -> Unit,
    ) {
        ViewCompat.addAccessibilityAction(view, context.getString(labelRes)) { _, _ ->
            action()
            true
        }
    }

    private fun dp(value: Float): Int = (value * density).roundToInt()

    internal class GripView(
        context: Context,
        description: String,
        private val onStart: () -> Unit,
        private val onMove: (dx: Float, dy: Float) -> Unit,
        private val onEnd: (cancelled: Boolean) -> Unit,
        private val drawGrip: View.(Canvas, Paint, Boolean) -> Unit,
    ) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private var startX = 0f
        private var startY = 0f
        private var down = false
        private var dragging = false

        init {
            contentDescription = description
            isFocusable = true
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        }

        override fun onDraw(canvas: Canvas) = drawGrip(canvas, paint, dragging)

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                    down = true
                    dragging = false
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!down) return true
                    val dx = event.rawX - startX
                    val dy = event.rawY - startY
                    if (!dragging) {
                        if (hypot(dx, dy) < touchSlop) return true
                        dragging = true
                        onStart()
                        invalidate()
                    }
                    onMove(dx, dy)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (down) {
                        val wasDragging = dragging
                        down = false
                        dragging = false
                        if (wasDragging) {
                            onEnd(event.actionMasked == MotionEvent.ACTION_CANCEL)
                            invalidate()
                        }
                    }
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }

    internal data class CornerBracket(
        val startX: Float,
        val startY: Float,
        val cornerX: Float,
        val beforeCornerY: Float,
        val cornerY: Float,
        val afterCornerX: Float,
        val endX: Float,
        val endY: Float,
    )

    companion object {
        internal const val HANDLE_TARGET_DP = 48f

        internal fun dragPillCenterX(
            stripWidth: Float,
            gripLeft: Float,
            gripWidth: Float,
            pillWidth: Float,
        ): Float {
            val desired = stripWidth / 2f - gripLeft
            val half = pillWidth / 2f
            return desired.coerceIn(half, (gripWidth - half).coerceAtLeast(half))
        }

        internal fun cornerBracket(
            width: Float,
            height: Float,
            inset: Float,
            arm: Float,
            radius: Float,
            isRtl: Boolean,
        ): CornerBracket {
            val cornerX = if (isRtl) inset else width - inset
            val cornerY = height - inset
            val dir = if (isRtl) 1f else -1f
            return CornerBracket(
                startX = cornerX,
                startY = cornerY - arm,
                cornerX = cornerX,
                beforeCornerY = cornerY - radius,
                cornerY = cornerY,
                afterCornerX = cornerX + dir * radius,
                endX = cornerX + dir * arm,
                endY = cornerY,
            )
        }
    }
}
