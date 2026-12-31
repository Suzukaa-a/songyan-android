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
 * Dragging vertically anywhere outside the action/step buttons resizes the real keyboard in place.
 * Deltas are computed from screen-space [MotionEvent.getRawY] so window resizing under the user's
 * finger never causes feedback jitter. Discrete `-`/`+` step buttons and adjustable accessibility
 * actions let TalkBack and Switch Access users resize in 5% steps without dragging.
 */
@SuppressLint("ViewConstructor")
internal class KeyboardHeightResizeOverlay(
    context: Context,
    private val onLivePercent: (Int) -> Unit,
    private val onCommit: (Int) -> Unit,
    /** Fires after the overlay appears or goes away, so Back ownership follows it like any popup. */
    private val onShownChanged: () -> Unit,
) : FrameLayout(context) {
    private val density = context.resources.displayMetrics.density
    private val minTargetPx = (MIN_TARGET_DP * density).roundToInt()
    private var initialPercent: Int = KeyHeight.DEFAULT_PERCENT
    private var currentPercent: Int = KeyHeight.DEFAULT_PERCENT
    private var dragStartRawY: Float = 0f
    private var dragStartPercent: Int = KeyHeight.DEFAULT_PERCENT
    private var dragging: Boolean = false

    private val borderPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f * density
        }
    private val borderRect = RectF()

    private val contentColumn =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

    private val topBar =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val padH = (8 * density).roundToInt()
            val padV = (4 * density).roundToInt()
            setPadding(padH, padV, padH, padV)
        }

    internal val cancelButton =
        TextView(context).apply {
            setText(R.string.ime_height_resize_cancel)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            minWidth = minTargetPx
            minHeight = minTargetPx
            val padH = (12 * density).roundToInt()
            setPadding(padH, 0, padH, 0)
            accessibilityDelegate = buttonRoleDelegate()
            setOnClickListener {
                cancel()
            }
        }

    internal val resetButton =
        TextView(context).apply {
            setText(R.string.ime_height_resize_reset)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            minWidth = minTargetPx
            minHeight = minTargetPx
            val padH = (12 * density).roundToInt()
            setPadding(padH, 0, padH, 0)
            accessibilityDelegate = buttonRoleDelegate()
            setOnClickListener {
                updatePercent(KeyHeight.DEFAULT_PERCENT, notify = true)
            }
        }

    internal val doneButton =
        TextView(context).apply {
            setText(R.string.ime_height_resize_done)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            minWidth = minTargetPx
            minHeight = minTargetPx
            val padH = (18 * density).roundToInt()
            setPadding(padH, 0, padH, 0)
            accessibilityDelegate = buttonRoleDelegate()
            setOnClickListener {
                finish()
            }
        }

    private val stepperPill =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val pad = (4 * density).roundToInt()
            setPadding(pad, pad, pad, pad)
        }

    internal val decreaseButton =
        TextView(context).apply {
            text = "\u2212"
            contentDescription = context.getString(R.string.ime_height_resize_decrease)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            minWidth = minTargetPx
            minHeight = minTargetPx
            accessibilityDelegate = buttonRoleDelegate()
            setOnClickListener {
                stepPercent(-STEP_PERCENT)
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

    internal val percentLabel =
        TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
            fontFeatureSettings = "tnum"
            gravity = Gravity.CENTER
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

    internal val stepperReadout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isFocusable = true
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
            contentDescription = context.getString(R.string.ime_height_resize_label)
            minimumWidth = (68 * density).roundToInt()
            minimumHeight = minTargetPx
            val padH = (8 * density).roundToInt()
            setPadding(padH, 0, padH, 0)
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

    internal val increaseButton =
        TextView(context).apply {
            text = "+"
            contentDescription = context.getString(R.string.ime_height_resize_increase)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            minWidth = minTargetPx
            minHeight = minTargetPx
            accessibilityDelegate = buttonRoleDelegate()
            setOnClickListener {
                stepPercent(STEP_PERCENT)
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

        topBar.addView(
            cancelButton,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                minTargetPx,
            ),
        )
        topBar.addView(
            resetButton,
            LinearLayout
                .LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    minTargetPx,
                ).apply {
                    marginStart = (4 * density).roundToInt()
                },
        )
        topBar.addView(
            View(context).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO },
            LinearLayout.LayoutParams(0, 0, 1f),
        )
        topBar.addView(
            doneButton,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                minTargetPx,
            ),
        )

        stepperReadout.addView(
            handlePill,
            LinearLayout.LayoutParams((28 * density).roundToInt(), (4 * density).roundToInt()).apply {
                bottomMargin = (4 * density).roundToInt()
            },
        )
        stepperReadout.addView(
            percentLabel,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        val stepperGap = (8 * density).roundToInt()
        stepperPill.addView(decreaseButton, LinearLayout.LayoutParams(minTargetPx, minTargetPx))
        stepperPill.addView(
            stepperReadout,
            LinearLayout
                .LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    minTargetPx,
                ).apply {
                    marginStart = stepperGap
                    marginEnd = stepperGap
                },
        )
        stepperPill.addView(increaseButton, LinearLayout.LayoutParams(minTargetPx, minTargetPx))

        val centerArea =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                addView(
                    stepperPill,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ),
                )
                addView(
                    hintLabel,
                    LinearLayout
                        .LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply {
                            topMargin = (10 * density).roundToInt()
                        },
                )
            }

        contentColumn.addView(
            topBar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        contentColumn.addView(
            centerArea,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ),
        )
        addView(contentColumn, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        applyPalette(KeyboardPalette.from(context))
    }

    fun applyPalette(palette: KeyboardPalette) {
        setBackgroundColor((palette.background and 0x00FFFFFF) or 0xBF000000.toInt())
        topBar.setBackgroundColor(palette.background)
        borderPaint.color = palette.accent
        cancelButton.setTextColor(palette.muted)
        resetButton.setTextColor(palette.accent)
        doneButton.setTextColor(palette.accentText)
        doneButton.background =
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = minTargetPx / 2f
                setColor(palette.accent)
            }
        stepperPill.background =
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 999f * density
                setColor(palette.key)
                setStroke((1 * density).roundToInt().coerceAtLeast(1), palette.divider)
            }
        val stepButtonBackground = {
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(palette.control)
            }
        }
        decreaseButton.setTextColor(palette.text)
        decreaseButton.background = stepButtonBackground()
        increaseButton.setTextColor(palette.text)
        increaseButton.background = stepButtonBackground()
        percentLabel.setTextColor(palette.text)
        (handlePill.background as? GradientDrawable)?.setColor(palette.muted)
        hintLabel.setTextColor(palette.muted)
        hintLabel.background =
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 16f * density
                setColor((palette.key and 0x00FFFFFF) or 0xE6000000.toInt())
                setStroke((1 * density).roundToInt().coerceAtLeast(1), palette.divider)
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
            stepperReadout.sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_FOCUSED)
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
        stepperReadout.stateDescription = label
        decreaseButton.isEnabled = clamped > KeyHeight.MIN_PERCENT
        decreaseButton.alpha = if (decreaseButton.isEnabled) 1f else 0.4f
        increaseButton.isEnabled = clamped < KeyHeight.MAX_PERCENT
        increaseButton.alpha = if (increaseButton.isEnabled) 1f else 0.4f
        if (notify) {
            onLivePercent(clamped)
            stepperReadout.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        // Let taps on action and step buttons pass through to those views; intercept drags anywhere else.
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            if (
                isInsideView(cancelButton, ev) ||
                isInsideView(resetButton, ev) ||
                isInsideView(doneButton, ev) ||
                isInsideView(decreaseButton, ev) ||
                isInsideView(increaseButton, ev)
            ) {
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
        canvas.drawRect(borderRect, borderPaint)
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
        const val MIN_TARGET_DP = 48f
    }
}
