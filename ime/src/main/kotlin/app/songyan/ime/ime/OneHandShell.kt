package app.songyan.ime.ime

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import app.songyan.ime.candidate.KeyboardOneHandLayoutPolicy
import app.songyan.ime.candidate.KeyboardOneHandMode
import app.songyan.ime.layout.KeyboardSurfaceWidth
import kotlin.math.roundToInt

/**
 * The keyboard's outer frame: the content column plus, in one-handed mode, a gutter on the free
 * side with the two controls that leave the mode. On wide surfaces it also applies the user's
 * symmetric side margins to the whole content column (bar, keys, switcher menu and panels).
 *
 * Only the laid-out width of the content shrinks (no scale transform), so every key keeps its real
 * touch geometry. The width plan comes from [KeyboardOneHandLayoutPolicy], which switches itself off
 * on tablets, in landscape and in narrow panes.
 */
internal class OneHandShell(
    context: Context,
    private val content: View,
) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private val gutter = Gutter(context)

    var mode: KeyboardOneHandMode = KeyboardOneHandMode.OFF
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    /** While floating, the one-handed gutter and wide side margins are disabled. */
    var floating: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            clipChildren = !value
            clipToPadding = !value
            requestLayout()
        }

    /** The narrowed keyboard's width in percent of the panel, as the user chose it. */
    var widthPercent: Int = KeyboardOneHandLayoutPolicy.DEFAULT_WIDTH_PERCENT
        set(value) {
            val clamped = KeyboardOneHandLayoutPolicy.clampedWidthPercent(value)
            if (field == clamped) return
            field = clamped
            gutter.widthPercent = clamped
            requestLayout()
        }

    /** The surface width (dp) above which the global side margins show. */
    var marginWidthDp: Int = KeyboardGeometry.SPLIT_WIDTH_DEFAULT_DP
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    /** The blank margin kept on each side of a large surface, in per mille of its width. */
    var sideMarginPerMille: Int = KeyboardGeometry.SIDE_MARGIN_DEFAULT_PER_MILLE
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    /** Side margin currently applied to each edge of [content] in px. */
    var appliedSideMarginPx: Int = 0
        private set

    /** Side margin currently applied to each edge of [content] in dp. */
    val appliedSideMarginDp: Double
        get() = appliedSideMarginPx / density.toDouble()

    /** Called when [appliedSideMarginPx] changes during measure, before children lay out. */
    var onSideMarginApplied: (Double) -> Unit = {}

    /** Called when the narrowed content ratio changes so key labels scale proportionally. */
    var onNarrowScaleChanged: (Float) -> Unit = {}

    /** Called when the user finishes dragging the gutter handle to a new width percent. */
    var onWidthPercentCommit: (Int) -> Unit = {}

    /** Called after a width change, once laid out; whether narrowing is possible may have changed. */
    var onWidthChanged: () -> Unit = {}

    /** The gutter's two actions: move the content to the other side, or restore the full width. */
    var onSwapSide: () -> Unit = {}
    var onRestore: () -> Unit = {}

    private var appliedNarrowScale: Float = 1f

    init {
        orientation = HORIZONTAL
        gutter.visibility = GONE
        gutter.widthPercent = widthPercent
        gutter.onSwap = { onSwapSide() }
        gutter.onRestore = { onRestore() }
        gutter.onDragWidth = { deltaPx, commit -> handleWidthDrag(deltaPx, commit) }
        gutter.onStepWidth = { deltaPercent -> stepWidthPercent(deltaPercent) }
        addView(content, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(gutter, LayoutParams(0, LayoutParams.MATCH_PARENT))
    }

    private var dragStartPercent: Int? = null

    private fun handleWidthDrag(
        deltaPx: Float,
        commit: Boolean,
    ) {
        val totalPx = width.takeIf { it > 0 } ?: return
        val start = dragStartPercent ?: widthPercent.also { dragStartPercent = it }
        // Gutter on left (RIGHT one-hand mode): dragging left widens the keyboard; gutter on right: dragging right widens it.
        val sign = if (mode == KeyboardOneHandMode.RIGHT) -1f else 1f
        val deltaPct = ((sign * deltaPx / totalPx) * 100f).roundToInt()
        val next = KeyboardOneHandLayoutPolicy.clampedWidthPercent(start + deltaPct)
        if (next != widthPercent) {
            widthPercent = next
        }
        if (commit) {
            dragStartPercent = null
            onWidthPercentCommit(widthPercent)
        }
    }

    internal fun stepWidthPercent(deltaPercent: Int) {
        val next = KeyboardOneHandLayoutPolicy.clampedWidthPercent(widthPercent + deltaPercent)
        if (next != widthPercent) {
            widthPercent = next
            onWidthPercentCommit(next)
            gutter.announceWidthPercent()
        }
    }

    /** Re-reads the colours after a theme change. */
    fun refreshAppearance(palette: KeyboardPalette) {
        gutter.palette = palette
        gutter.invalidate()
    }

    override fun onMeasure(
        widthSpec: Int,
        heightSpec: Int,
    ) {
        val totalWidthPx = MeasureSpec.getSize(widthSpec)
        val plan = if (floating) planFor(totalWidthPx, KeyboardOneHandMode.OFF) else planFor(totalWidthPx)
        if (plan.active) {
            val params = gutter.layoutParams as LayoutParams
            params.width = (plan.gutterWidth * density).toInt()
            gutter.layoutParams = params
            gutter.visibility = VISIBLE
            // The content keeps its place beside the gutter: gutter first when it sits on the left.
            val gutterFirst = plan.gutterOnLeft
            if ((indexOfChild(gutter) == 0) != gutterFirst) {
                removeView(gutter)
                addView(gutter, if (gutterFirst) 0 else 1, params)
            }
        } else {
            gutter.visibility = GONE
        }
        val totalWidthDp = totalWidthPx / density.toDouble()
        val narrowScale =
            if (plan.active && totalWidthDp > 0.0) {
                (plan.contentWidth / totalWidthDp).toFloat().coerceIn(0.74f, 1f)
            } else {
                1f
            }
        if (kotlin.math.abs(appliedNarrowScale - narrowScale) >= 0.005f) {
            appliedNarrowScale = narrowScale
            onNarrowScaleChanged(narrowScale)
        }
        val columnWidthDp = if (plan.active) plan.contentWidth else totalWidthDp
        val marginDp =
            if (floating) {
                0.0
            } else {
                WideSurface.sideMargin(columnWidthDp, sideMarginPerMille, marginWidthDp.toDouble())
            }
        val marginPx = (marginDp * density).roundToInt()
        val contentParams = content.layoutParams as LayoutParams
        if (contentParams.leftMargin != marginPx || contentParams.rightMargin != marginPx) {
            contentParams.leftMargin = marginPx
            contentParams.rightMargin = marginPx
            content.layoutParams = contentParams
        }
        if (appliedSideMarginPx != marginPx) {
            appliedSideMarginPx = marginPx
            onSideMarginApplied(appliedSideMarginDp)
        }
        super.onMeasure(widthSpec, heightSpec)
    }

    override fun onSizeChanged(
        w: Int,
        h: Int,
        oldw: Int,
        oldh: Int,
    ) {
        super.onSizeChanged(w, h, oldw, oldh)
        // Posted: listeners change other views, which must not happen inside this layout pass.
        if (w != oldw) post { onWidthChanged() }
    }

    /** Whether narrowing can happen on this surface at all (phone portrait); the stored mode is irrelevant. */
    fun isAvailable(): Boolean {
        val widthPx = width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        return planFor(widthPx, KeyboardOneHandMode.LEFT).active
    }

    private fun planFor(
        widthPx: Int,
        mode: KeyboardOneHandMode = this.mode,
    ) = KeyboardOneHandLayoutPolicy.plan(
        mode = mode,
        panelWidth = widthPx / density.toDouble(),
        isPhonePortrait =
            resources.configuration.smallestScreenWidthDp < TABLET_DP &&
                resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT,
        widthPercent = widthPercent,
    )

    /** The restore column: a drag-to-resize grip above the side-swap and expand buttons. */
    private class Gutter(
        context: Context,
    ) : LinearLayout(context) {
        var onSwap: () -> Unit = {}
        var onRestore: () -> Unit = {}
        var onDragWidth: (deltaPx: Float, commit: Boolean) -> Unit = { _, _ -> }
        var onStepWidth: (deltaPercent: Int) -> Unit = {}
        var widthPercent: Int = KeyboardOneHandLayoutPolicy.DEFAULT_WIDTH_PERCENT
            set(value) {
                field = value
                grip.widthPercent = value
            }
        var palette: KeyboardPalette = KeyboardPalette.from(context)
            set(value) {
                field = value
                setBackgroundColor(value.surface)
                grip.palette = value
                swap.palette = value
                restore.palette = value
            }
        private val grip = ResizeGrip(context)
        private val swap = IconButton(context, swapSide = true, label = R.string.ime_one_hand_swap)
        private val restore = IconButton(context, swapSide = false, label = R.string.ime_one_hand_restore)

        init {
            orientation = VERTICAL
            gravity = Gravity.BOTTOM
            setBackgroundColor(palette.surface)
            val target = (TARGET_DP * resources.displayMetrics.density).toInt()
            grip.onDrag = { delta, commit -> onDragWidth(delta, commit) }
            grip.onStep = { deltaPercent -> onStepWidth(deltaPercent) }
            addView(grip, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
            addView(swap, LayoutParams(LayoutParams.MATCH_PARENT, target))
            addView(restore, LayoutParams(LayoutParams.MATCH_PARENT, target))
            swap.setOnClickListener { onSwap() }
            restore.setOnClickListener { onRestore() }
        }

        fun announceWidthPercent() {
            grip.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        }
    }

    /** Vertical grip pill in the upper gutter area: drag horizontally or use a11y scroll to resize one-handed width. */
    private class ResizeGrip(
        context: Context,
    ) : View(context) {
        var onDrag: (deltaPx: Float, commit: Boolean) -> Unit = { _, _ -> }
        var onStep: (deltaPercent: Int) -> Unit = {}
        var widthPercent: Int = KeyboardOneHandLayoutPolicy.DEFAULT_WIDTH_PERCENT
            set(value) {
                field = value
                stateDescription = "$value%"
            }
        var palette: KeyboardPalette = KeyboardPalette.from(context)
            set(value) {
                field = value
                invalidate()
            }
        private val density = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val pill = RectF()
        private var startRawX = 0f
        private var active = false

        init {
            contentDescription = context.getString(R.string.ime_one_hand_width_drag)
            stateDescription = "$widthPercent%"
            isFocusable = true
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
            accessibilityDelegate =
                object : AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(
                        host: View,
                        info: AccessibilityNodeInfo,
                    ) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = SeekBar::class.java.name
                        info.contentDescription = context.getString(R.string.ime_one_hand_width_drag)
                        info.stateDescription = "$widthPercent%"
                        info.isScrollable = true
                        if (widthPercent < KeyboardOneHandLayoutPolicy.MAXIMUM_WIDTH_PERCENT) {
                            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
                        }
                        if (widthPercent > KeyboardOneHandLayoutPolicy.MINIMUM_WIDTH_PERCENT) {
                            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
                        }
                    }

                    override fun performAccessibilityAction(
                        host: View,
                        action: Int,
                        args: Bundle?,
                    ): Boolean =
                        when (action) {
                            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> {
                                onStep(WIDTH_STEP_PERCENT)
                                true
                            }
                            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> {
                                onStep(-WIDTH_STEP_PERCENT)
                                true
                            }
                            else -> super.performAccessibilityAction(host, action, args)
                        }
                }
        }

        override fun onDraw(canvas: Canvas) {
            paint.style = Paint.Style.FILL
            paint.color = if (active) palette.accent else palette.muted
            paint.alpha = if (active) 220 else 110
            val w = 4f * density
            val h = minOf(36f * density, height * 0.45f)
            if (h <= 0f) return
            val cx = width / 2f
            val cy = height / 2f
            pill.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
            canvas.drawRoundRect(pill, w / 2f, w / 2f, paint)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startRawX = event.rawX
                    active = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    onDrag(event.rawX - startRawX, false)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    onDrag(event.rawX - startRawX, true)
                    active = false
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }

    /** A 48 dp button drawing the side-swap arrows (or the restore mark); the 9-key side column uses it too. */
    internal class IconButton(
        context: Context,
        private val swapSide: Boolean,
        label: Int,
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
            contentDescription = context.getString(label)
            isClickable = true
            isFocusable = true
            accessibilityDelegate =
                object : AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(
                        host: View,
                        info: AccessibilityNodeInfo,
                    ) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = Button::class.java.name
                    }
                }
            // A platform ripple keeps the touch feedback Android users expect from a button.
            val attrs = intArrayOf(android.R.attr.selectableItemBackgroundBorderless)
            val styled = context.obtainStyledAttributes(attrs)
            try {
                background = styled.getDrawable(0)
            } finally {
                styled.recycle()
            }
        }

        override fun onDraw(canvas: Canvas) {
            paint.color = palette.muted
            paint.strokeWidth = 2f * density
            val cx = width / 2f
            val cy = height / 2f
            val half = 8f * density
            val tip = 4f * density
            path.reset()
            if (swapSide) {
                path.moveTo(cx - half, cy - 3 * density)
                path.lineTo(cx + half, cy - 3 * density)
                path.moveTo(cx + half - tip, cy - 7 * density)
                path.lineTo(cx + half, cy - 3 * density)
                path.lineTo(cx + half - tip, cy + density)
                path.moveTo(cx + half, cy + 4 * density)
                path.lineTo(cx - half, cy + 4 * density)
                path.moveTo(cx - half + tip, cy)
                path.lineTo(cx - half, cy + 4 * density)
                path.lineTo(cx - half + tip, cy + 8 * density)
            } else {
                // Diagonal expand icon (⤢): clearly communicates returning to full keyboard width
                // without colliding visually with the `<>` Scripts icon.
                val span = 6.5f * density
                val arm = 4.5f * density
                path.moveTo(cx - span, cy + span)
                path.lineTo(cx + span, cy - span)
                // Top-right arrowhead
                path.moveTo(cx + span - arm, cy - span)
                path.lineTo(cx + span, cy - span)
                path.lineTo(cx + span, cy - span + arm)
                // Bottom-left arrowhead
                path.moveTo(cx - span + arm, cy + span)
                path.lineTo(cx - span, cy + span)
                path.lineTo(cx - span, cy + span - arm)
            }
            canvas.drawPath(path, paint)
        }
    }

    private companion object {
        const val TABLET_DP = KeyboardSurfaceWidth.PHONE_MAXIMUM_DP.toInt()
        const val TARGET_DP = 48f
        const val WIDTH_STEP_PERCENT = 5
    }
}
