package app.songyan.ime.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * In-keyboard live height resize overlay mounted over the real keyboard inside [KeyboardController.frame].
 *
 * Dragging the top handle bar (or anywhere on the dimmed key overlay) vertically resizes the real
 * keyboard in place. Deltas are computed from screen-space [MotionEvent.getRawY] so window resizing
 * under the user's finger never causes feedback jitter. Adjustable accessibility actions on the
 * height readout let TalkBack and Switch Access users resize in 5% steps without dragging.
 */
@SuppressLint("ViewConstructor")
internal class KeyboardHeightResizeOverlay(
    context: Context,
    private val onLivePercent: (Int) -> Unit,
    private val onCommit: (Int) -> Unit,
    /** Fires after the overlay appears or goes away, so Back ownership follows it like any popup. */
    private val onShownChanged: () -> Unit,
    private val onCancel: () -> Unit = {},
) : FrameLayout(context) {
    private val density = context.resources.displayMetrics.density
    private var initialPercent: Int = KeyHeight.DEFAULT_PERCENT
    private var currentPercent: Int = KeyHeight.DEFAULT_PERCENT
    private var dragStartRawY: Float = 0f
    private var dragStartPercent: Int = KeyHeight.DEFAULT_PERCENT
    private var dragging: Boolean = false
    private var floating: Boolean = false

    private val borderPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f * density
        }
    private val borderRect = RectF()

    private val topBar =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val padH = (12 * density).roundToInt()
            setPadding(padH, 0, padH, 0)
        }

    private val resetButton =
        TextView(context).apply {
            setText(R.string.ime_height_resize_reset)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            val padH = (10 * density).roundToInt()
            val padV = (6 * density).roundToInt()
            setPadding(padH, padV, padH, padV)
            accessibilityDelegate = buttonRoleDelegate()
            setOnClickListener {
                updatePercent(KeyHeight.DEFAULT_PERCENT, notify = true)
            }
        }

    private val handlePill =
        View(context).apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            background =
                GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 2f * density
                }
        }

    private val percentLabel =
        TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            fontFeatureSettings = "tnum"
            gravity = Gravity.CENTER
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

    internal val heightReadout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isFocusable = true
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
            contentDescription = context.getString(R.string.ime_height_resize_label)
            accessibilityDelegate =
                object : AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(
                        host: View,
                        info: AccessibilityNodeInfo,
                    ) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = SeekBar::class.java.name
                        info.contentDescription = context.getString(R.string.ime_height_resize_label)
                        info.stateDescription = "$currentPercent%"
                        info.isScrollable = true
                        if (currentPercent < KeyHeight.MAX_PERCENT) {
                            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
                        }
                        if (currentPercent > KeyHeight.MIN_PERCENT) {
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
                                stepPercent(STEP_PERCENT)
                                true
                            }
                            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> {
                                stepPercent(-STEP_PERCENT)
                                true
                            }
                            else -> super.performAccessibilityAction(host, action, args)
                        }
                }
        }

    private val doneButton =
        TextView(context).apply {
            setText(R.string.ime_height_resize_done)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            val padH = (12 * density).roundToInt()
            val padV = (6 * density).roundToInt()
            setPadding(padH, padV, padH, padV)
            accessibilityDelegate = buttonRoleDelegate()
            setOnClickListener {
                finish()
            }
        }

    private val hintLabel =
        TextView(context).apply {
            setText(R.string.ime_height_resize_hint)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            val padH = (14 * density).roundToInt()
            val padV = (6 * density).roundToInt()
            setPadding(padH, padV, padH, padV)
        }

    init {
        visibility = GONE
        setWillNotDraw(false)
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO

        heightReadout.addView(
            handlePill,
            LinearLayout.LayoutParams((36 * density).roundToInt(), (4 * density).roundToInt()).apply {
                bottomMargin = (3 * density).roundToInt()
            },
        )
        heightReadout.addView(
            percentLabel,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        topBar.addView(
            resetButton,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        topBar.addView(
            heightReadout,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f),
        )
        topBar.addView(
            doneButton,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        val barHeight = (44 * density).roundToInt()
        addView(topBar, LayoutParams(LayoutParams.MATCH_PARENT, barHeight, Gravity.TOP))
        addView(
            hintLabel,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply {
                topMargin = barHeight / 2
            },
        )
        applyPalette(KeyboardPalette.from(context))
    }

    fun applyPalette(
        palette: KeyboardPalette,
        floating: Boolean = this.floating,
    ) {
        this.floating = floating
        val cornerRadiusPx = if (floating) FloatingPanelChrome.INNER_RADIUS_DP * density else 0f
        background =
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = cornerRadiusPx
                setColor((palette.background and 0x00FFFFFF) or BACKDROP_ALPHA_MASK)
            }
        topBar.background =
            if (floating) {
                GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = cornerRadiusPx
                    setColor((palette.background and 0x00FFFFFF) or FLOATING_TOP_BAR_ALPHA_MASK)
                }
            } else {
                GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    setColor(palette.background)
                }
            }
        borderPaint.color = palette.accent
        resetButton.setTextColor(palette.text)
        percentLabel.setTextColor(palette.accent)
        (handlePill.background as? GradientDrawable)?.setColor(palette.accent)
        doneButton.setTextColor(palette.accentText)
        doneButton.background =
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 14f * density
                setColor(palette.accent)
            }
        hintLabel.setTextColor(palette.text)
        hintLabel.background =
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 16f * density
                setColor((palette.key and 0x00FFFFFF) or 0xE6000000.toInt())
            }
        invalidate()
    }

    fun show(initialPercent: Int) {
        dragging = false
        val clamped = initialPercent.coerceIn(KeyHeight.MIN_PERCENT, KeyHeight.MAX_PERCENT)
        this.initialPercent = clamped
        updatePercent(clamped, notify = false)
        visibility = VISIBLE
        bringToFront()
        onShownChanged()
        post {
            heightReadout.sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_FOCUSED)
        }
    }

    fun finish() {
        if (visibility != VISIBLE) return
        dragging = false
        visibility = GONE
        onCommit(currentPercent)
        onShownChanged()
    }

    fun cancel() {
        if (visibility != VISIBLE) return
        dragging = false
        visibility = GONE
        if (currentPercent != initialPercent) {
            updatePercent(initialPercent, notify = true)
        }
        onCancel()
        onShownChanged()
    }

    internal fun stepPercent(delta: Int) {
        val next = (currentPercent + delta).coerceIn(KeyHeight.MIN_PERCENT, KeyHeight.MAX_PERCENT)
        if (next != currentPercent) {
            updatePercent(next, notify = true)
        }
    }

    private fun updatePercent(
        percent: Int,
        notify: Boolean,
    ) {
        val clamped = percent.coerceIn(KeyHeight.MIN_PERCENT, KeyHeight.MAX_PERCENT)
        currentPercent = clamped
        val label = "$clamped%"
        percentLabel.text = label
        heightReadout.stateDescription = label
        if (notify) {
            onLivePercent(clamped)
            heightReadout.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        // Let taps on Reset / Done buttons pass through to those views; intercept drags anywhere else.
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            if (isInsideView(resetButton, ev) || isInsideView(doneButton, ev)) {
                return false
            }
            dragStartRawY = ev.rawY
            dragStartPercent = currentPercent
            dragging = true
            return true
        }
        return dragging
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragStartRawY = event.rawY
                dragStartPercent = currentPercent
                dragging = true
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) return true
                val deltaDp = (dragStartRawY - event.rawY) / density
                val next =
                    (dragStartPercent + (deltaDp / DP_PER_PERCENT).roundToInt())
                        .coerceIn(KeyHeight.MIN_PERCENT, KeyHeight.MAX_PERCENT)
                if (next != currentPercent) {
                    updatePercent(next, notify = true)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                return true
            }
        }
        return true
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val inset = borderPaint.strokeWidth * 0.5f
        borderRect.set(inset, inset, width - inset, height - inset)
        if (floating) {
            val radius = (FloatingPanelChrome.INNER_RADIUS_DP * density - inset).coerceAtLeast(0f)
            canvas.drawRoundRect(borderRect, radius, radius, borderPaint)
        } else {
            canvas.drawRect(borderRect, borderPaint)
        }
    }

    private fun isInsideView(
        target: View,
        ev: MotionEvent,
    ): Boolean {
        val loc = IntArray(2)
        val selfLoc = IntArray(2)
        target.getLocationInWindow(loc)
        getLocationInWindow(selfLoc)
        val x = ev.x + selfLoc[0] - loc[0]
        val y = ev.y + selfLoc[1] - loc[1]
        return x >= 0f && x <= target.width && y >= 0f && y <= target.height
    }

    private fun buttonRoleDelegate(): AccessibilityDelegate =
        object : AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(
                host: View,
                info: AccessibilityNodeInfo,
            ) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
            }
        }

    internal companion object {
        const val DP_PER_PERCENT = 2.4f
        const val STEP_PERCENT = 5
        private const val BACKDROP_ALPHA_MASK = 0x4D000000
        private const val FLOATING_TOP_BAR_ALPHA_MASK = 0xCC000000.toInt()
    }
}
