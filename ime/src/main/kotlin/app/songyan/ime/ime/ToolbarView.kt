package app.songyan.ime.ime

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.MotionEvent
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import app.songyan.ime.candidate.KeyboardOneHandMode
import app.songyan.ime.candidate.ToolbarCapacity
import app.songyan.ime.candidate.ToolbarItem
import app.songyan.ime.candidate.ToolbarLayout
import app.songyan.ime.ime.voice.VoiceButton
import app.songyan.ime.ime.voice.VoiceInputController

/**
 * The idle row of the keyboard's top band: while nothing is being composed the candidate row shows
 * these shortcuts instead, so the band keeps its height and the keyboard never jumps when the first
 * key starts a composition. Each entry is a 24 dp icon in a 48 dp-tall touch area; the entries share
 * the remaining width after the local microphone.
 */
class ToolbarView(
    context: Context,
) : AccessibleCanvasView(context),
    BarContent {
    /** What a toolbar entry does; the owner decides how each is carried out. */
    enum class Action(
        val iconRes: Int,
        val labelRes: Int,
    ) {
        CLIPBOARD(R.drawable.ic_toolbar_clipboard, R.string.ime_panel_clipboard),
        INPUT_METHODS(R.drawable.ic_toolbar_keyboard, R.string.ime_toolbar_input_methods),
        EMOJI(R.drawable.ic_toolbar_emoji, R.string.ime_toolbar_emoji),
        EDIT(R.drawable.ic_toolbar_edit, R.string.ime_toolbar_edit),
        TOOLS(R.drawable.ic_toolbar_tools, R.string.ime_toolbar_tools),
        ONE_HAND(R.drawable.ic_qs_one_hand_off, R.string.ime_qs_one_hand),
        SETTINGS(R.drawable.ic_toolbar_settings, R.string.ime_menu_keyboard_settings),
        HIDE(R.drawable.ic_toolbar_hide, R.string.ime_toolbar_hide),
        SWITCH_INPUT_METHOD(R.drawable.ic_toolbar_globe, R.string.ime_toolbar_switch_input_method),
        VOICE_INPUT(R.drawable.ic_toolbar_mic, R.string.ime_toolbar_voice_input),
        VOICE_UNDO(R.drawable.ic_edit_undo, R.string.ime_toolbar_voice_undo),
        ;

        /** The user-chosen item this action stands for; null for the collapse button and system-driven entries. */
        val item: ToolbarItem?
            get() =
                if (this ==
                    VOICE_UNDO
                ) {
                    ToolbarItem.VOICE_INPUT
                } else {
                    ToolbarItem.entries.firstOrNull { it.name == name }
                }

        /** Whether overflow may drop it: only the user's own choices, never the system-driven ones. */
        val chosen: Boolean get() = item != null
    }

    /** An entry at the right end of the engine notice: a text button or one of the icon actions. */
    enum class NoticeItem(
        val labelRes: Int,
        val icon: Action?,
    ) {
        RETRY(R.string.ime_engine_retry, null),
        SETTINGS(R.string.ime_engine_settings, null),
        SWITCH_INPUT_METHOD(R.string.ime_toolbar_switch_input_method, Action.SWITCH_INPUT_METHOD),
    }

    /** The engine's state in the row's place: [text] on the left, [items] at the right end. */
    data class Notice(
        val text: String,
        val items: List<NoticeItem>,
    )

    var onNoticeItem: (NoticeItem) -> Unit = {}

    /**
     * While set, the notice takes the whole row, like the chip: same height, so nothing moves when the
     * engine comes back. A notice outranks a chip.
     */
    var notice: Notice? = null
        set(value) {
            if (field == value) return
            field = value
            down = -1
            noticeLayout = null
            requestLayout()
            invalidate()
            if (value != null) contentDescription = value.text else contentDescription = null
        }

    var onAction: (Action) -> Unit = {}
    internal var voiceButton: VoiceButton? = null
    internal var onVoiceStatusChanged: () -> Unit = {}

    /** The microphone alone: beside predictions, and in the row above the words of a review. */
    internal var microphoneOnly = false
        set(value) {
            if (field == value) return
            field = value
            resetSlots()
            announceItemsChanged()
            invalidate()
        }

    private var voiceRevealStart = 0L
    private var voiceReadyStart = 0L
    private val voiceClip = Path()

    // Captions change during a hold. Preserve hit targets and gesture
    // instructions without rebuilding the toolbar or moving focus.
    internal var voiceDraft: String? = null
        set(value) {
            if (field == value) return
            if (field == null || value == null) captionWidth = 0f
            field = value
            voiceCaption = null
            invalidate()
        }

    internal var voiceRecovery: VoiceInputController.Recovery? = null
        set(value) {
            if (field == value) return
            val needsLayout = (field == null) != (value == null)
            field = value
            down = -1
            voiceRecoveryLayout = null
            resetSlots()
            announceItemsChanged()
            invalidate()
            contentDescription =
                value?.let {
                    if (it.draft.isNullOrBlank()) it.message else "${it.message} ${it.draft}"
                }
            if (needsLayout) onVoiceStatusChanged()
        }

    internal var voiceStatus: String? = null
        set(value) {
            if (field == value) return
            val needsLayout = (field == null) != (value == null)
            field = value
            resetSlots()
            announceItemsChanged()
            invalidate()
            if (needsLayout) {
                voiceRevealStart =
                    if (value != null && voiceButton?.preparing == true) SystemClock.uptimeMillis() else 0L
                onVoiceStatusChanged()
            }
        }

    /** A finger landed on an entry: the same tick a key gives at touch-down. */
    var onPressFeedback: () -> Unit = {}

    /** A tap on the chip pastes it; its close button dismisses it. */
    var onChipPaste: (ToolbarChip) -> Unit = {}
    var onChipDismiss: (ToolbarChip) -> Unit = {}

    /**
     * A suggestion to paste. While one is set it takes the whole row, so the row does not jump:
     * the chip and its close button replace the shortcuts until it is used, closed or expires.
     */
    var chip: ToolbarChip? = null
        set(value) {
            if (field == value) return
            field = value
            down = -1
            chipLayout = null
            requestLayout()
            invalidate()
        }

    /** The one-handed state the [Action.ONE_HAND] icon shows: the side it hugs, in the accent while on. */
    var oneHand: KeyboardOneHandMode = KeyboardOneHandMode.OFF
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /** The entries in order; the owner may leave out what it cannot do. */
    var actions: List<Action> = DEFAULT_ACTIONS
        set(value) {
            if (field == value) return
            field = value
            resetSlots()
            requestLayout()
            invalidate()
        }

    /**
     * The entries from left to right. What does not fit the width is dropped from the end of the
     * user's order, so the first choices stay.
     */
    private fun entries(): List<Action> {
        if (showingVoice || microphoneOnly) return VOICE_ENTRY
        val cached = entryCache
        if (cached != null && entryCacheWidth == width) return cached
        val kept =
            if (width <= 0) {
                actions
            } else {
                val slots =
                    actions.map { action ->
                        ToolbarCapacity.Slot(ToolbarCapacity.MIN_ICON_SLOT_DP, droppable = action.chosen)
                    }
                val keep = ToolbarCapacity.keep(width / density, slots)
                actions.filterIndexed { index, _ -> keep[index] }
            }
        entryCache = kept
        entryCacheWidth = width
        return kept
    }

    private var entryCache: List<Action>? = null
    private var entryCacheWidth = -1

    private fun resetSlots() {
        slotCache = null
        entryCache = null
        voiceCaption = null
    }

    internal val offlineMicrophone: Boolean
        get() = Action.VOICE_INPUT in actions && voiceButton?.offline == true

    private var slotCache: List<Rect>? = null
    private var slotCacheWidth = -1
    private var slotCacheHeight = -1

    private fun slots(): List<Rect> {
        val cached = slotCache
        if (cached != null && slotCacheWidth == width && slotCacheHeight == height) return cached
        val entries = entries()
        if (entries.isEmpty() || width <= 0) return emptyList()
        val result = ArrayList<Rect>(entries.size)
        var left = 0
        for (index in entries.indices) {
            val right = left + (width - left) / (entries.size - index)
            result += Rect(left, 0, right, height)
            left = right
        }
        slotCache = result
        slotCacheWidth = width
        slotCacheHeight = height
        return result
    }

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val drawables = HashMap<Int, Drawable>()
    private var palette = KeyboardPalette.from(context)
    private var metrics = palette.tokens
    private val bounds = RectF()
    private var down = -1
    private var fadeIndex = -1
    private var fadeAlpha = 0f
    private var fadeAnimator: ValueAnimator? = null
    private var chipLayout: ChipLayout? = null
    private var noticeLayout: NoticeLayout? = null
    private var voiceRecoveryLayout: VoiceRecoveryLayout? = null
    private val textPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).also {
            it.typeface =
                KeyboardTypefaces.candidates(palette.tokens.fontFamily, palette.tokens.fontWeight)
        }

    /** The entries currently drawn; the keyboard's render tests read this instead of private state. */
    @androidx.annotation.VisibleForTesting
    internal fun actionsForTest(): List<Action> = entries()

    override val itemCount: Int
        get() =
            notice?.items?.size
                ?: if (chip != null) {
                    CHIP_ITEMS
                } else if (voiceRecovery != null) {
                    voiceRecoveryLayout(requireNotNull(voiceRecovery)).actions.size
                } else {
                    entries().size
                }

    /** The reading row's height while one sits above; the toolbar then shrinks to it ([ReadingRowBudget.bandDp]). */
    var readingRowDp: Float? = null
        set(value) {
            if (field == value) return
            field = value
            chipLayout = null
            noticeLayout = null
            resetSlots()
            requestLayout()
            invalidate()
        }

    fun refreshAppearance() {
        palette = KeyboardPalette.from(context)
        metrics = palette.tokens
        textPaint.typeface = KeyboardTypefaces.candidates(palette.tokens.fontFamily, palette.tokens.fontWeight)
        drawables.clear()
        chipLayout = null
        noticeLayout = null
        voiceRecoveryLayout = null
        resetSlots()
        requestLayout()
        invalidate()
    }

    override fun onSizeChanged(
        w: Int,
        h: Int,
        oldw: Int,
        oldh: Int,
    ) {
        chipLayout = null
        noticeLayout = null
        voiceRecoveryLayout = null
        resetSlots()
        super.onSizeChanged(w, h, oldw, oldh)
    }

    /** Icons, chip and notice centre here: the bar's centre plus the shared drop ([BarContentBox]). */
    private val dropPx: Float get() = BarContentBox.dropDp(readingRowDp != null) * density

    override fun contentCentreY(): Float = height / 2f + dropPx

    override fun onMeasure(
        widthSpec: Int,
        heightSpec: Int,
    ) {
        val heightDp = ReadingRowBudget.bandDp(metrics.candidateBarHeightDp, readingRowDp)
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), (heightDp * density).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(palette.surface)
        notice?.let {
            drawNotice(canvas, it)
            return
        }
        chip?.let {
            drawChip(canvas, it)
            return
        }
        // Icons, chip and notice share the candidates' content line (BarContentLine).
        val drop = dropPx
        val entries = entries()
        voiceRecovery?.let {
            drawVoiceRecovery(canvas, it)
            return
        }
        if (showingVoice) {
            drawVoiceButton(canvas, voiceDraft ?: requireNotNull(voiceStatus))
            return
        }
        val boxes = slots()
        for ((index, entry) in entries.withIndex()) {
            val slot = boxes.getOrNull(index) ?: break
            val isMicrophone = entry == Action.VOICE_INPUT || entry == Action.VOICE_UNDO
            val pressedNow = index == down || (isMicrophone && voiceButton?.pressed == true)
            val fading = index == fadeIndex && fadeAlpha > 0f
            if (pressedNow || fading) {
                val radius = metrics.candidateChipRadiusDp * density
                bounds.set(
                    slot.left + 4 * density,
                    slot.top + 5 * density,
                    slot.right - 4 * density,
                    slot.bottom - 5 * density,
                )
                bounds.offset(0f, drop)
                paint.color = palette.pressed
                val base = paint.alpha
                if (!pressedNow) paint.alpha = (base * fadeAlpha).toInt()
                canvas.drawRoundRect(bounds, radius, radius, paint)
                paint.alpha = base
            }
            val icon = drawable(iconOf(entry)) ?: continue
            icon.setTint(
                if (entry == Action.ONE_HAND &&
                    oneHand != KeyboardOneHandMode.OFF
                ) {
                    palette.accent
                } else {
                    palette.muted
                },
            )
            val half = (ICON_DP * density / 2).toInt()
            val cy = (slot.exactCenterY() + drop).toInt()
            icon.setBounds(slot.centerX() - half, cy - half, slot.centerX() + half, cy + half)
            icon.draw(canvas)
            if (isMicrophone && pressedNow && ImeMotion.enabled) {
                val progress = voiceButton?.holdProgress(drawingTime)
                if (progress != null) {
                    val cx = slot.exactCenterX()
                    val radius = half + 2 * density
                    voiceRing.color = palette.accent
                    bounds.set(cx - radius, cy - radius, cx + radius, cy + radius)
                    canvas.drawArc(bounds, -90f, 360f * progress, false, voiceRing)
                    if (progress < 1f) postInvalidateOnAnimation()
                }
            }
        }
    }

    private val voiceRing =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 1.5f * density
        }

    private val showingVoice: Boolean
        get() =
            voiceStatus != null &&
                (Action.VOICE_INPUT in actions || (Action.VOICE_UNDO in actions && voiceButton?.preparing == true))
    private var voiceCaption: String? = null
    private var voiceTextSize = 0f
    private var captionWidth = 0f
    private var advance = 0f
    private var advanceStart = 0L
    private var voiceAccent = 0
    private var captionRoom = 0f
    private var tailFade: Shader? = null
    private var shownSecond = -1
    private var elapsed = ""
    private val wave = floatArrayOf(3f, 9f, 14f, 8f, 4f)
    private val clockPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.RIGHT
            fontFeatureSettings = "tnum"
            textSize = 12f * density
        }

    private fun drawVoiceButton(
        canvas: Canvas,
        message: String,
    ) {
        val cy = contentCentreY()
        val margin = CHIP_MARGIN_DP * density
        val radius = minOf(18f * density, cy - 3 * density, height - cy - 3 * density).coerceAtLeast(0f)
        val now = SystemClock.uptimeMillis()
        val button = voiceButton
        val neutral = ColorUtils.blendARGB(palette.background, palette.key, 0.83f)
        paint.color = neutral
        if (button?.listening == true) {
            if (voiceReadyStart == 0L) voiceReadyStart = now
            val mix =
                if (ImeMotion.enabled) {
                    (
                        (now - voiceReadyStart).toFloat() /
                            ImeMotion.duration(
                                140,
                            )
                    ).coerceAtMost(1f)
                } else {
                    1f
                }
            paint.color = ColorUtils.blendARGB(neutral, palette.accent, 0.2f * mix)
            if (mix < 1f) postInvalidateOnAnimation()
        } else {
            voiceReadyStart = 0L
        }
        val backing = ColorUtils.setAlphaComponent(paint.color, 255)
        voiceAccent = if (ColorUtils.calculateContrast(palette.accent, backing) >= 3) palette.accent else palette.text
        val saved = canvas.save()
        if (ImeMotion.enabled && voiceRevealStart > 0 && button != null && width > 2 * (margin + radius)) {
            // Reveal in place from the actual press. Text and icons retain their natural size.
            val progress =
                (
                    (now - voiceRevealStart).toFloat() /
                        ImeMotion.duration(
                            ImeMotion.PANEL_MS,
                        )
                ).coerceIn(0f, 1f)
            val remain = (1f - progress) * (1f - progress)
            val origin = button.origin.coerceIn(margin + radius, width - margin - radius)
            val left = margin + (origin - radius - margin) * remain
            val right = width - margin - (width - margin - origin - radius) * remain
            voiceClip.rewind()
            voiceClip.addRoundRect(left, cy - radius, right, cy + radius, radius, radius, Path.Direction.CW)
            canvas.clipPath(voiceClip)
        }
        canvas.drawRoundRect(margin, cy - radius, width - margin, cy + radius, radius, radius, paint)
        drawVoiceContents(canvas, message, cy, margin)
        canvas.restoreToCount(saved)
    }

    private fun drawVoiceContents(
        canvas: Canvas,
        message: String,
        cy: Float,
        margin: Float,
    ) {
        val preparing = voiceButton?.preparing == true
        val resource = if (preparing) R.drawable.ic_toolbar_voice_preparing else iconOf(Action.VOICE_INPUT)
        val locked = resource == R.drawable.ic_toolbar_voice_stop
        val live = voiceButton?.active == true && resource == R.drawable.ic_toolbar_mic
        val timed = (live || locked) && voiceButton?.listening == true
        val x = margin + 40 * density
        val inset =
            when {
                locked && timed -> 96
                locked -> 42
                timed -> 58
                else -> 14
            }
        val right = width - margin - inset * density
        drawVoiceCaption(canvas, message, x, cy, (right - x).coerceAtLeast(0f))
        val leading = margin + 21 * density
        if (live || locked) drawMeter(canvas, leading, cy, timed, locked)
        if (live) return
        val cx = if (locked) width - leading else leading
        val icon = drawable(resource) ?: return
        val half = (10 * density).toInt()
        icon.setTint(if (preparing) palette.muted else voiceAccent)
        icon.setBounds(cx.toInt() - half, cy.toInt() - half, cx.toInt() + half, cy.toInt() + half)
        if (preparing && ImeMotion.enabled) {
            val radius = 14f * density
            voiceRing.color = palette.muted
            bounds.set(cx - radius, cy - radius, cx + radius, cy + radius)
            val progress = voiceButton?.holdProgress(drawingTime)
            val rotation = if (progress == null) (drawingTime % 850) * 360f / 850 else 0f
            canvas.drawArc(bounds, rotation - 90f, 360f * (progress ?: 0.7f), false, voiceRing)
            postInvalidateOnAnimation()
        }
        if (resource == R.drawable.ic_toolbar_voice_busy && ImeMotion.enabled) {
            val period = (900 * ImeMotion.scale).toLong().coerceAtLeast(1)
            val phase = (drawingTime % period).toFloat() / period
            icon.alpha = 255 - (220 * kotlin.math.abs(phase - 0.5f)).toInt()
            postInvalidateOnAnimation()
        }
        icon.draw(canvas)
        icon.alpha = 255
    }

    private fun drawMeter(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        timed: Boolean,
        locked: Boolean,
    ) {
        val button = voiceButton ?: return
        val level = if (ImeMotion.enabled) button.inputLevel else 0.65f
        paint.color = voiceAccent
        for (i in wave.indices) {
            val bar = cx + (i - 2) * 4 * density
            val half = (4 + level * wave[i]) * density / 2
            canvas.drawRoundRect(bar - density, cy - half, bar + density, cy + half, density, density, paint)
        }
        if (timed) {
            val second = button.recordedSeconds
            if (shownSecond != second) {
                elapsed = DateUtils.formatElapsedTime(second.toLong()).removePrefix("0")
                shownSecond = second
            }
            val approaching = second >= VoiceButton.APPROACHING_LIMIT_SECONDS
            val margin = CHIP_MARGIN_DP * density
            val rightEdge = if (locked) width - margin - 42 * density else width - margin - 14 * density
            clockPaint.isFakeBoldText = approaching
            if (approaching) {
                val warnColor = if (palette.isLight) WARNING_INK_LIGHT else WARNING_INK_DARK
                val textWidth = clockPaint.measureText(elapsed)
                val padX = 6 * density
                val pillHalfH = 10 * density
                paint.color = ColorUtils.setAlphaComponent(warnColor, 42)
                bounds.set(
                    rightEdge - textWidth - 2 * padX,
                    cy - pillHalfH,
                    rightEdge,
                    cy + pillHalfH,
                )
                canvas.drawRoundRect(bounds, pillHalfH, pillHalfH, paint)
                clockPaint.color = warnColor
                val baseline = BarContentLine.hanCentredBaseline(clockPaint, cy)
                canvas.drawText(elapsed, rightEdge - padX, baseline, clockPaint)
            } else {
                clockPaint.color = palette.muted
                val baseline = BarContentLine.hanCentredBaseline(clockPaint, cy)
                canvas.drawText(elapsed, rightEdge, baseline, clockPaint)
            }
        }
        if (ImeMotion.enabled) {
            postInvalidateDelayed(60L)
        } else if (timed) {
            postInvalidateDelayed(1_000L)
        }
    }

    private enum class VoiceRecoveryAction {
        RETRY,
        KEEP_DRAFT,
        DISMISS,
    }

    private class VoiceRecoveryLayout(
        val text: String,
        val textLeft: Float,
        val actions: List<VoiceRecoveryAction>,
        val slots: List<Rect>,
    )

    private fun voiceRecoveryLayout(recovery: VoiceInputController.Recovery): VoiceRecoveryLayout {
        voiceRecoveryLayout?.let { return it }
        val margin = (CHIP_MARGIN_DP * density).toInt()
        val pad = (8 * density).toInt()
        val gap = (4 * density).toInt()
        val dismissWidth = (30 * density).toInt()
        textPaint.textSize = minOf(13f * resources.configuration.fontScale * density, height * 0.44f)
        val hasDraft = !recovery.draft.isNullOrBlank()
        val ordered =
            buildList {
                add(VoiceRecoveryAction.RETRY)
                if (hasDraft) add(VoiceRecoveryAction.KEEP_DRAFT)
                add(VoiceRecoveryAction.DISMISS)
            }
        var right = width - margin - (4 * density).toInt()
        val slots = ArrayList<Rect>(ordered.size)
        for (action in ordered.asReversed()) {
            val wide =
                when (action) {
                    VoiceRecoveryAction.DISMISS -> dismissWidth
                    VoiceRecoveryAction.KEEP_DRAFT ->
                        (textPaint.measureText(context.getString(R.string.ime_voice_keep_draft)).toInt() + 2 * pad)
                            .coerceAtLeast((44 * density).toInt())
                    VoiceRecoveryAction.RETRY ->
                        (textPaint.measureText(context.getString(R.string.ime_voice_retry)).toInt() + 2 * pad)
                            .coerceAtLeast((40 * density).toInt())
                }
            slots.add(0, Rect(right - wide, 0, right, height))
            right -= wide + gap
        }
        val textLeft = margin + 28 * density
        val room = (right - textLeft - 4 * density).coerceAtLeast(0f)
        val combined =
            if (hasDraft) {
                "${recovery.message} · ${recovery.draft}"
            } else {
                recovery.message
            }
        val shown = TextUtils.ellipsize(combined, TextPaint(textPaint), room, TextUtils.TruncateAt.END).toString()
        return VoiceRecoveryLayout(shown, textLeft, ordered, slots).also { voiceRecoveryLayout = it }
    }

    private fun drawVoiceRecovery(
        canvas: Canvas,
        recovery: VoiceInputController.Recovery,
    ) {
        val cy = contentCentreY()
        val margin = CHIP_MARGIN_DP * density
        val radius = minOf(18f * density, cy - 3 * density, height - cy - 3 * density).coerceAtLeast(0f)
        val neutral = ColorUtils.blendARGB(palette.background, palette.key, 0.88f)
        paint.style = Paint.Style.FILL
        paint.color = neutral
        canvas.drawRoundRect(margin, cy - radius, width - margin, cy + radius, radius, radius, paint)

        val warnColor = if (palette.isLight) WARNING_INK_LIGHT else WARNING_INK_DARK
        // Warning triangle badge on the left edge of the recovery bar.
        val iconCx = margin + 15 * density
        val triHalf = 6 * density
        voiceClip.rewind()
        voiceClip.moveTo(iconCx, cy - triHalf)
        voiceClip.lineTo(iconCx + triHalf, cy + triHalf * 0.85f)
        voiceClip.lineTo(iconCx - triHalf, cy + triHalf * 0.85f)
        voiceClip.close()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.5f * density
        paint.strokeJoin = Paint.Join.ROUND
        paint.color = warnColor
        canvas.drawPath(voiceClip, paint)
        paint.style = Paint.Style.FILL
        canvas.drawCircle(iconCx, cy + triHalf * 0.35f, 1.1f * density, paint)
        paint.strokeWidth = 1.5f * density
        canvas.drawLine(iconCx, cy - triHalf * 0.35f, iconCx, cy + triHalf * 0.05f, paint)

        val layout = voiceRecoveryLayout(recovery)
        textPaint.textSize = minOf(13f * resources.configuration.fontScale * density, height * 0.44f)
        textPaint.color = palette.text
        val baseline = BarContentLine.hanCentredBaseline(textPaint, cy)
        canvas.drawText(layout.text, layout.textLeft, baseline, textPaint)

        val pillHalfH = (radius - 4 * density).coerceAtLeast(10 * density)
        for ((index, action) in layout.actions.withIndex()) {
            val slot = layout.slots[index]
            when (action) {
                VoiceRecoveryAction.DISMISS -> {
                    if (index == down) {
                        paint.style = Paint.Style.FILL
                        paint.color = palette.pressed
                        canvas.drawCircle(slot.exactCenterX(), cy, pillHalfH, paint)
                    }
                    val cx = slot.exactCenterX()
                    val arm = 4.5f * density
                    paint.style = Paint.Style.STROKE
                    paint.color = if (index == down) palette.text else palette.muted
                    paint.strokeWidth = 1.5f * density
                    paint.strokeCap = Paint.Cap.ROUND
                    canvas.drawLine(cx - arm, cy - arm, cx + arm, cy + arm, paint)
                    canvas.drawLine(cx - arm, cy + arm, cx + arm, cy - arm, paint)
                    paint.style = Paint.Style.FILL
                }
                VoiceRecoveryAction.KEEP_DRAFT -> {
                    bounds.set(slot.left.toFloat(), cy - pillHalfH, slot.right.toFloat(), cy + pillHalfH)
                    paint.style = Paint.Style.FILL
                    paint.color = if (index == down) palette.pressed else palette.accent
                    canvas.drawRoundRect(bounds, pillHalfH, pillHalfH, paint)
                    textPaint.color = if (index == down) palette.text else palette.accentText
                    val label = context.getString(R.string.ime_voice_keep_draft)
                    canvas.drawText(label, slot.centerX() - textPaint.measureText(label) / 2f, baseline, textPaint)
                }
                VoiceRecoveryAction.RETRY -> {
                    bounds.set(slot.left.toFloat(), cy - pillHalfH, slot.right.toFloat(), cy + pillHalfH)
                    paint.style = Paint.Style.FILL
                    paint.color = if (index == down) palette.pressed else palette.key
                    canvas.drawRoundRect(bounds, pillHalfH, pillHalfH, paint)
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 1f * density
                    paint.color = palette.divider
                    canvas.drawRoundRect(bounds, pillHalfH, pillHalfH, paint)
                    paint.style = Paint.Style.FILL
                    textPaint.color = palette.text
                    val label = context.getString(R.string.ime_voice_retry)
                    canvas.drawText(label, slot.centerX() - textPaint.measureText(label) / 2f, baseline, textPaint)
                }
            }
        }
    }

    private fun drawVoiceCaption(
        canvas: Canvas,
        message: String,
        x: Float,
        cy: Float,
        room: Float,
    ) {
        val now = SystemClock.uptimeMillis()
        val liveText = voiceDraft != null
        if (voiceCaption == null || captionRoom != room) {
            val follow = liveText && captionWidth > 0f && captionRoom == room && ImeMotion.enabled
            captionRoom = room
            val size = metrics.candidateTextSizeSp * resources.configuration.fontScale * density
            val measuring = TextPaint(textPaint)
            measuring.textSize = minOf(size, height * 0.56f)
            var caption = message
            var wanted = measuring.measureText(caption)
            // Keep both directions visible. TalkBack still gets the full instruction.
            if (!liveText && wanted * 0.8f > room) {
                voiceButton?.compactHint()?.let {
                    caption = it
                    wanted = measuring.measureText(it)
                }
            }
            if (!liveText && wanted > room) measuring.textSize *= ((room - 1f) / wanted).coerceAtLeast(0.8f)
            voiceTextSize = measuring.textSize
            voiceCaption =
                if (liveText) {
                    message
                } else {
                    TextUtils.ellipsize(caption, measuring, room, TextUtils.TruncateAt.END).toString()
                }
            advance = if (follow) minOf(wanted - captionWidth, wanted - room, 54 * density) else 0f
            advanceStart = now
            captionWidth = if (liveText) wanted else measuring.measureText(requireNotNull(voiceCaption))
            tailFade =
                if (liveText && captionWidth > room) {
                    LinearGradient(
                        x,
                        0f,
                        x + 16 * density,
                        0f,
                        ColorUtils.setAlphaComponent(palette.text, 0),
                        palette.text,
                        Shader.TileMode.CLAMP,
                    )
                } else {
                    null
                }
        }
        textPaint.textSize = voiceTextSize
        textPaint.color = palette.text
        if (ImeMotion.enabled && voiceRevealStart != 0L) {
            val elapsed = now - voiceRevealStart
            val duration = ImeMotion.duration(ImeMotion.PANEL_MS)
            if (elapsed < duration) {
                textPaint.alpha = (textPaint.alpha * (0.5f + 0.5f * elapsed / duration)).toInt()
                postInvalidateOnAnimation()
            } else {
                voiceRevealStart = 0L
            }
        }
        canvas.save()
        canvas.clipRect(x, 0f, x + room, height.toFloat())
        textPaint.shader = tailFade
        var left = x - (captionWidth - room).coerceAtLeast(0f)
        if (advance > 0f && ImeMotion.enabled) {
            val remain = 1f - (now - advanceStart).toFloat() / ImeMotion.duration(ImeMotion.PANEL_MS)
            if (remain > 0) {
                left += advance * remain * remain
                postInvalidateOnAnimation()
            } else {
                advance = 0f
            }
        }
        canvas.drawText(requireNotNull(voiceCaption), left, BarContentLine.hanCentredBaseline(textPaint, cy), textPaint)
        textPaint.shader = null
        canvas.restore()
    }

    private fun iconOf(action: Action): Int =
        when {
            action == Action.VOICE_INPUT -> voiceButton?.icon() ?: action.iconRes
            action != Action.ONE_HAND -> action.iconRes
            oneHand == KeyboardOneHandMode.LEFT -> R.drawable.ic_qs_one_hand_left
            oneHand == KeyboardOneHandMode.RIGHT -> R.drawable.ic_qs_one_hand_right
            else -> action.iconRes
        }

    private fun drawable(action: Action): Drawable? = drawable(action.iconRes)

    private fun drawable(iconRes: Int): Drawable? =
        drawables.getOrPut(iconRes) { ContextCompat.getDrawable(context, iconRes)?.mutate() ?: return null }

    private class ChipLayout(
        val geometry: ToolbarChipGeometry,
        val text: String,
        val textLeft: Float,
    )

    /** The chip's text is cut to the room; the geometry follows the cut text's width. */
    private fun chipLayout(chip: ToolbarChip): ChipLayout {
        chipLayout?.let { if (it.geometry.height == height) return it }
        val margin = (CHIP_MARGIN_DP * density).toInt()
        val dismiss = (metrics.minTouchTargetDp * density).toInt()
        val pad = (metrics.candidateChipPaddingDp * density).toInt()
        val hasIcon =
            chip.kind == ToolbarChipKind.COPIED ||
                chip.kind == ToolbarChipKind.MEDIA ||
                chip.kind == ToolbarChipKind.UNDO_COMMIT
        val icon = if (hasIcon) ((ICON_SMALL_DP + ICON_GAP_DP) * density).toInt() else 0
        textPaint.textSize = metrics.candidateTextSizeSp * resources.configuration.fontScale * density
        val room = (ToolbarChipGeometry.maxWidth(width, margin, dismiss) - 2 * pad - icon).coerceAtLeast(0)
        val label = chipDisplayText(chip)
        val text = TextUtils.ellipsize(label, TextPaint(textPaint), room.toFloat(), TextUtils.TruncateAt.END).toString()
        val content = pad + icon + textPaint.measureText(text).toInt() + pad
        val geometry = ToolbarChipGeometry.of(width, height, content, margin, dismiss)
        return ChipLayout(geometry, text, geometry.chipLeft + pad + icon.toFloat()).also { chipLayout = it }
    }

    internal fun chipDisplayText(chip: ToolbarChip): String =
        when (chip.kind) {
            ToolbarChipKind.CODE -> context.getString(R.string.ime_chip_code_label, chip.label())
            ToolbarChipKind.MEDIA -> mediaChipLabel(chip.mediaMimeType)
            ToolbarChipKind.COPIED -> chip.label()
            ToolbarChipKind.UNDO_COMMIT -> "${context.getString(R.string.ime_tool_panel_undo)}「${chip.label(8)}」"
        }

    private fun mediaChipLabel(mimeType: String?): String {
        val lower = mimeType?.lowercase().orEmpty()
        return when {
            lower == "image/gif" -> context.getString(R.string.ime_chip_media_gif)
            lower.startsWith("image/") -> context.getString(R.string.ime_chip_media_image)
            lower.startsWith("video/") -> context.getString(R.string.ime_chip_media_video)
            else -> context.getString(R.string.ime_chip_media_generic)
        }
    }

    private fun chipLabel(chip: ToolbarChip): String =
        when (chip.kind) {
            ToolbarChipKind.CODE -> context.getString(R.string.ime_chip_code_paste, chip.text)
            ToolbarChipKind.MEDIA -> mediaChipLabel(chip.mediaMimeType)
            ToolbarChipKind.COPIED -> context.getString(R.string.ime_chip_copied_paste, chip.text)
            ToolbarChipKind.UNDO_COMMIT -> "${context.getString(R.string.ime_tool_panel_undo)} ${chip.text}"
        }

    private fun drawChip(
        canvas: Canvas,
        chip: ToolbarChip,
    ) {
        val layout = chipLayout(chip)
        val g = layout.geometry
        val radius = metrics.candidateChipRadiusDp * density
        val inset = CHIP_INSET_DP * density
        val drop = dropPx
        val centerY = height / 2f + drop
        bounds.set(g.chipLeft.toFloat(), inset + drop, g.chipRight.toFloat(), height - inset + drop)
        paint.style = Paint.Style.FILL
        paint.color = if (down == 0) palette.pressed else palette.candidateSelectedBackground
        canvas.drawRoundRect(bounds, radius, radius, paint)
        textPaint.color = palette.candidateSelectedText
        val iconDrawable =
            when (chip.kind) {
                ToolbarChipKind.COPIED -> drawable(Action.CLIPBOARD)
                ToolbarChipKind.MEDIA -> drawable(R.drawable.ic_toolbar_image)
                ToolbarChipKind.UNDO_COMMIT -> drawable(R.drawable.ic_edit_undo)
                ToolbarChipKind.CODE -> null
            }
        if (iconDrawable != null) {
            iconDrawable.setTint(palette.candidateSelectedText)
            val half = (ICON_SMALL_DP * density / 2).toInt()
            val x = (g.chipLeft + metrics.candidateChipPaddingDp * density).toInt() + half
            val y = centerY.toInt()
            iconDrawable.setBounds(x - half, y - half, x + half, y + half)
            iconDrawable.draw(canvas)
        }
        canvas.drawText(layout.text, layout.textLeft, BarContentLine.hanCentredBaseline(textPaint, centerY), textPaint)
        // The close button: a thin cross in a full touch target.
        val cx = (g.dismissLeft + g.dismissRight) / 2f
        val cy = centerY
        val arm = CROSS_DP * density / 2
        paint.color = if (down == 1) palette.text else palette.muted
        paint.strokeWidth = 1.5f * density
        paint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(cx - arm, cy - arm, cx + arm, cy + arm, paint)
        canvas.drawLine(cx - arm, cy + arm, cx + arm, cy - arm, paint)
        paint.style = Paint.Style.FILL
    }

    private class NoticeLayout(
        val text: String,
        val textLeft: Float,
        val slots: List<Rect>,
    )

    /** Items are laid out from the right edge, each at least one touch target wide; the text gets what is left. */
    private fun noticeLayout(notice: Notice): NoticeLayout {
        noticeLayout?.let { if (it.slots.size == notice.items.size) return it }
        val margin = (CHIP_MARGIN_DP * density).toInt()
        val target = (metrics.minTouchTargetDp * density).toInt()
        val pad = (metrics.candidateChipPaddingDp * density).toInt()
        textPaint.textSize = metrics.candidateTextSizeSp * resources.configuration.fontScale * density
        var right = width - margin
        val slots = ArrayList<Rect>(notice.items.size)
        for (item in notice.items.asReversed()) {
            val wide =
                if (item.icon != null) {
                    target
                } else {
                    maxOf(target, textPaint.measureText(context.getString(item.labelRes)).toInt() + 2 * pad)
                }
            slots.add(0, Rect(right - wide, 0, right, height))
            right -= wide
        }
        val room = (right - margin - pad).coerceAtLeast(0)
        val text =
            TextUtils.ellipsize(notice.text, TextPaint(textPaint), room.toFloat(), TextUtils.TruncateAt.END).toString()
        return NoticeLayout(text, (margin + pad).toFloat(), slots).also { noticeLayout = it }
    }

    private fun drawNotice(
        canvas: Canvas,
        notice: Notice,
    ) {
        val layout = noticeLayout(notice)
        textPaint.color = palette.text
        val drop = dropPx
        val baseline = BarContentLine.hanCentredBaseline(textPaint, height / 2f + drop)
        canvas.drawText(layout.text, layout.textLeft, baseline, textPaint)
        val radius = metrics.candidateChipRadiusDp * density
        for ((index, item) in notice.items.withIndex()) {
            val slot = layout.slots[index]
            if (index == down) {
                bounds.set(
                    slot.left + 2 * density,
                    slot.top + 5 * density,
                    slot.right - 2 * density,
                    slot.bottom - 5 * density,
                )
                bounds.offset(0f, drop)
                paint.color = palette.pressed
                canvas.drawRoundRect(bounds, radius, radius, paint)
            }
            val icon = item.icon
            if (icon != null) {
                val drawable = drawable(icon) ?: continue
                drawable.setTint(palette.muted)
                val half = (ICON_DP * density / 2).toInt()
                val cy = (slot.exactCenterY() + drop).toInt()
                drawable.setBounds(slot.centerX() - half, cy - half, slot.centerX() + half, cy + half)
                drawable.draw(canvas)
            } else {
                textPaint.color = palette.accent
                val label = context.getString(item.labelRes)
                canvas.drawText(label, slot.centerX() - textPaint.measureText(label) / 2f, baseline, textPaint)
            }
        }
    }

    override fun itemBounds(index: Int): Rect {
        notice?.let { return noticeLayout(it).slots.getOrNull(index) ?: Rect() }
        chip?.let { shown ->
            val g = chipLayout(shown).geometry
            return if (index ==
                0
            ) {
                Rect(g.chipLeft, 0, g.chipRight, height)
            } else {
                Rect(g.dismissLeft, 0, g.dismissRight, height)
            }
        }
        voiceRecovery?.let { return voiceRecoveryLayout(it).slots.getOrNull(index) ?: Rect() }
        return slots().getOrNull(index) ?: Rect()
    }

    override fun itemText(index: Int): String? =
        voiceDraft?.takeIf { showingVoice && entries().getOrNull(index) == Action.VOICE_INPUT }

    override fun itemLabel(index: Int): String {
        notice?.let { return context.getString(it.items[index].labelRes) }
        chip?.let { shown ->
            return if (index == 0) chipLabel(shown) else context.getString(R.string.ime_chip_dismiss)
        }
        voiceRecovery?.let { pending ->
            val action = voiceRecoveryLayout(pending).actions.getOrNull(index) ?: return ""
            return when (action) {
                VoiceRecoveryAction.KEEP_DRAFT -> context.getString(R.string.ime_voice_keep_draft)
                VoiceRecoveryAction.RETRY -> context.getString(R.string.ime_voice_retry)
                VoiceRecoveryAction.DISMISS -> context.getString(R.string.ime_voice_dismiss_recovery)
            }
        }
        return entries().getOrNull(index)?.let(::actionLabel) ?: ""
    }

    /** The one-handed button says its state, the way the settings panel's tile does. */
    private fun actionLabel(action: Action): String {
        if (action == Action.VOICE_INPUT) {
            if (voiceButton?.preparing == true) return context.getString(R.string.ime_voice_opening)
            voiceStatus?.let { return it }
            voiceButton?.restingLabel?.let { return context.getString(it) }
        }
        val label = context.getString(action.labelRes)
        if (action != Action.ONE_HAND) return label
        val value =
            when (oneHand) {
                KeyboardOneHandMode.LEFT -> R.string.ime_qs_left
                KeyboardOneHandMode.RIGHT -> R.string.ime_qs_right
                KeyboardOneHandMode.OFF -> R.string.ime_qs_off
            }
        return context.getString(R.string.ime_qs_label_value, label, context.getString(value))
    }

    override fun activateItem(index: Int) {
        notice?.let { shown ->
            shown.items.getOrNull(index)?.let(onNoticeItem)
            return
        }
        val shown = chip
        if (shown != null) {
            if (index == 0) {
                onChipPaste(shown)
            } else if (index == 1) {
                onChipDismiss(shown)
            }
            return
        }
        voiceRecovery?.let { pending ->
            val action = voiceRecoveryLayout(pending).actions.getOrNull(index) ?: return
            when (action) {
                VoiceRecoveryAction.KEEP_DRAFT -> voiceButton?.keepDraft()
                VoiceRecoveryAction.RETRY -> voiceButton?.retry()
                VoiceRecoveryAction.DISMISS -> voiceButton?.dismissRecovery()
            }
            return
        }
        entries().getOrNull(index)?.let(onAction)
    }

    override fun itemAt(
        x: Float,
        y: Float,
    ): Int {
        notice?.let { shown ->
            if (y < 0f || y >= height) return -1
            return noticeLayout(shown).slots.indexOfFirst { x >= it.left && x < it.right }
        }
        chip?.let { return chipLayout(it).geometry.hit(x, y) }
        voiceRecovery?.let { pending ->
            if (y < 0f || y >= height) return -1
            return voiceRecoveryLayout(pending).slots.indexOfFirst { x >= it.left && x < it.right }
        }
        if (x < 0f || x >= width || y < 0f || y >= height) return -1
        return slots().indexOfFirst { x >= it.left && x < it.right }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_DOWN && voiceButton?.follow(event) == true) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                down = itemAt(event.x, event.y)
                if (notice == null &&
                    chip == null &&
                    voiceRecovery == null &&
                    voiceButton?.begin(event, entries().getOrNull(down)) == true
                ) {
                    down = -1
                    return true
                }
                if (down >= 0) onPressFeedback()
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                // Sliding off the entry cancels it, like any button.
                if (down >= 0 && itemAt(event.x, event.y) != down) release()
            }
            MotionEvent.ACTION_UP -> {
                val pressedIndex = down
                val hit = itemAt(event.x, event.y)
                release()
                if (pressedIndex >= 0 && hit == pressedIndex) {
                    activateItem(pressedIndex)
                    performClick()
                }
            }
            MotionEvent.ACTION_CANCEL -> release()
        }
        return true
    }

    /** The pressed fill is on at touch-down; after the finger leaves it fades out over 150 ms. */
    private fun release() {
        val index = down
        down = -1
        fadeAnimator?.cancel()
        fadeAnimator = null
        if (index < 0 || !ImeMotion.enabled || !isAttachedToWindow) {
            fadeIndex = -1
            fadeAlpha = 0f
            invalidate()
            return
        }
        fadeIndex = index
        fadeAlpha = 1f
        fadeAnimator =
            ValueAnimator.ofFloat(1f, 0f).apply {
                duration = FADE_MS
                addUpdateListener {
                    fadeAlpha = it.animatedValue as Float
                    invalidate()
                }
                addListener(
                    object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            fadeIndex = -1
                            fadeAlpha = 0f
                            fadeAnimator = null
                            invalidate()
                        }
                    },
                )
                start()
            }
    }

    override fun onDetachedFromWindow() {
        voiceButton?.cancel()
        fadeAnimator?.cancel()
        fadeAnimator = null
        super.onDetachedFromWindow()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    companion object {
        private val VOICE_ENTRY = listOf(Action.VOICE_INPUT)
        val DEFAULT_ACTIONS: List<Action> =
            ToolbarLayout.DEFAULT
                .shownFor(voiceInputEnabled = false)
                .map { Action.valueOf(it.name) } + Action.HIDE

        private const val ICON_DP = 24f
        private const val ICON_SMALL_DP = 18f
        private const val ICON_GAP_DP = 6f

        private const val CHIP_MARGIN_DP = 8f
        private const val CHIP_INSET_DP = 6f
        private const val CROSS_DP = 12f
        private const val CHIP_ITEMS = 2
        private const val FADE_MS = 150L
        private const val WARNING_INK_LIGHT = 0xFF825100.toInt()
        private const val WARNING_INK_DARK = 0xFFFFB95F.toInt()
    }
}
