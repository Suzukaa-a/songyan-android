package app.songyan.ime.ime

import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import app.songyan.ime.ime.KeyboardView.Companion.BACKSPACE_FIRST_DELAY_MS
import app.songyan.ime.ime.KeyboardView.Companion.BACKSPACE_REPEAT_MS
import app.songyan.ime.ime.KeyboardView.Companion.CURSOR_START_DP
import app.songyan.ime.ime.KeyboardView.Companion.DEFAULT_LONG_PRESS_DELAY_S
import app.songyan.ime.ime.KeyboardView.Companion.FLICK_DISTANCE_DP
import app.songyan.ime.ime.KeyboardView.Companion.FLICK_KEY_SHARE
import app.songyan.ime.ime.KeyboardView.Companion.FLICK_RETURN_DP
import app.songyan.ime.ime.KeyboardView.Companion.NO_POINTER
import app.songyan.ime.ime.KeyboardView.Companion.PREVIEW_GROW_DP
import app.songyan.ime.ime.KeyboardView.Companion.PREVIEW_MAX_CHARS
import app.songyan.ime.ime.KeyboardView.Companion.TOUCH_SLOP_DP
import app.songyan.ime.ime.KeyboardView.Press
import app.songyan.ime.keyboard.glide.GlideKeyCenter
import app.songyan.ime.layout.KeyboardCursorDragPolicy
import app.songyan.ime.layout.KeyboardPageKind
import app.songyan.ime.layout.LayoutAction
import app.songyan.ime.layout.LayoutActionKind
import app.songyan.ime.layout.LayoutKey
import app.songyan.ime.layout.LayoutOption
import app.songyan.ime.layout.LetterSwipeTracker
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Reports normalized signed touch offset (dx right, dy down, in [-75, 75]%) for a tapped letter. */
internal fun KeyboardView.reportTouchOffset(
    slot: Int,
    action: LayoutAction,
    touchX: Float,
    touchY: Float,
) {
    if (action.type != LayoutActionKind.CODE) return
    val code = action.value ?: return
    if (code.length != 1 || code[0] !in 'a'..'z') return
    val rect = bounds.getOrNull(slot) ?: return
    val w = rect.right - rect.left
    val h = rect.bottom - rect.top
    if (w <= 1f || h <= 1f) return
    val dxPct = (((touchX - (rect.left + rect.right) * 0.5f) / w) * 100f).roundToInt().coerceIn(-75, 75)
    val dyPct = (((touchY - (rect.top + rect.bottom) * 0.5f) / h) * 100f).roundToInt().coerceIn(-75, 75)
    onTouchOffset(code[0], dxPct, dyPct)
}

/** The key tick for a captured press; fired once when the press is accepted. */
internal fun KeyboardView.feedback(
    snapshot: KeyPressSnapshot,
    kind: FeedbackKind = FeedbackKind.PRESS,
) {
    onFeedback(PressFeedback.tick(snapshot), kind)
}

/**
 * Runs a captured press: the action is the one that was under the finger at ACTION_DOWN.
 * Feedback already fired at the accepted DOWN, so nothing here ticks again.
 */
internal fun KeyboardView.activate(snapshot: KeyPressSnapshot) {
    // The twelve-key surface reports intents instead of layout actions; every other page keeps the
    // ordinary dispatch below.
    if (activateKana12(snapshot.action)) return
    val rail = snapshot.railLabel
    if (rail != null) {
        // An engine-backed rail choice: a lock option or a candidate reading. One already applied
        // is shown for reference only; Delete undoes it.
        if (!snapshot.railApplied) onRailChoice(snapshot.railPosition, rail)
        return
    }
    val action = snapshot.action
    if (action.type == LayoutActionKind.SHIFT) {
        val now = SystemClock.uptimeMillis()
        if (now - lastShift < 350) {
            onDoubleShift()
            lastShift = 0
            return
        }
        lastShift = now
    } else {
        // An intervening key press breaks any Shift double-tap sequence (e.g. fast "Shift+O Shift+S").
        lastShift = 0
    }
    if (snapshot.t9FirstKey) onT9FirstKey(action) else onAction(action)
}

internal fun KeyboardView.handleDown(
    event: MotionEvent,
    pointerIndex: Int,
) {
    val x = event.getX(pointerIndex)
    val y = event.getY(pointerIndex)
    val interactionClaimed = popupKey >= 0 || !cursorDragIdle()
    // A new finger takes the surface over: an open popup is cancelled and its highlight dropped.
    if (popupKey >= 0) dismissPopup(animated = true)
    stopAccessibilityRepeat()
    val slot = KeyGeometry.hitCorrected(hitBounds, x, y, height.toFloat())
    if (slot < 0) return
    rollOver()
    ImePerf.keyDown()
    val pointerId = event.getPointerId(pointerIndex)
    val startLetter =
        if (glideTypingEnabled && isGlideSurfaceEligible() && !touchExploring && popupKey < 0 && pointers.size() == 0) {
            glideLetterOfSlot(slot)
        } else {
            null
        }
    val press =
        Press(
            pointerId = pointerId,
            snapshot = if (slot in railIndices) railSnapshot(slot, y) else keySnapshot(slot),
            startedAt = SystemClock.uptimeMillis(),
            startX = x,
            startY = y,
            key = slot,
            lastX = x,
            cursorDragBlocked = interactionClaimed,
            glideStartLetter = startLetter,
        )
    if (startLetter != null) glideTrail.arm(x, y)
    val codes = press.snapshot.swipeCodes
    if (codes != null && codes.size > 1) press.tracker = LetterSwipeTracker(codes.size)
    press.flickTarget = flickTarget(press.snapshot)
    pointers.put(pointerId, press)
    if (slot in railIndices) {
        press.railStartOffset = railOffset
        press.railSampleY = y
        press.railSampleAt = press.startedAt
        // A touch that stops a moving list only stops it, as in any scroll view.
        if (stopRailFling()) press.railDragged = true else railPressedItem = press.snapshot.railPosition
        invalidate()
    }
    // Accepted press: the tick is synchronous with the touch, not with the release.
    feedback(press.snapshot)
    if (press.snapshot.isBackspace) {
        // Delete acts on the press itself, as in AOSP LatinIME and Gboard: the tick and the deletion
        // arrive together, and nothing the finger does afterwards (a roll, a slide, a second
        // finger, a cancel) can take the deletion back. Holding repeats it; the release adds nothing.
        press.startedComposing = composing()
        BackspaceTrace.record(BackspaceTrace.Event.TOUCH_DOWN_DELETE, press.startedComposing)
        activate(press.snapshot)
    } else if (canTypeOnPress(press)) {
        reportTouchOffset(press.key, press.snapshot.action, x, y)
        press.typed = true
        onTypeOnPress(press.snapshot.action)
    }
    if (press.snapshot.action.type == LayoutActionKind.VOICE && beginVoice(press, held = false)) {
        invalidateKey(slot)
        return
    }
    showPreview(press)
    postLongPress(press)
    invalidateKey(slot)
}

/**
 * While something is being typed, a letter acts on the press: waiting for the release adds the whole
 * time the finger rests on the key to every letter. The first letter still waits, because a hold or a
 * flick on an idle keyboard types a digit and the letter would flash in the field. So do keys whose
 * press may start a glide or dictation, and touch exploration, which has no press of its own.
 */
private fun KeyboardView.canTypeOnPress(press: Press): Boolean =
    press.snapshot.action.type == LayoutActionKind.CODE &&
        press.snapshot.railLabel == null &&
        !press.snapshot.t9FirstKey &&
        !press.snapshot.holdsVoice &&
        press.glideStartLetter == null &&
        kana12 == null &&
        !touchExploring &&
        typesOnPress(press.snapshot.action)

/** The press became another gesture, or none: its letter goes before anything else is typed. */
private fun KeyboardView.takeBack(press: Press) {
    if (!press.typed) return
    press.typed = false
    onTakeBack()
}

/** Gives the finger to the microphone. False when dictation takes no hold here: the key is then tapped. */
private fun KeyboardView.beginVoice(
    press: Press,
    held: Boolean,
): Boolean {
    getLocationOnScreen(ownLocation)
    press.voice = voicePress?.begin(ownLocation[0] + press.startX, ownLocation[1] + press.startY, held) == true
    return press.voice
}

// getRawY(index) needs API 29.
private fun MotionEvent.screenY(index: Int): Float = rawY - y + getY(index)

/**
 * The magnified preview of a tapped character key, above the finger. Off in an editor that must
 * not echo what is typed, and for keys whose face is not a character (Shift, Return, rails).
 */
internal fun KeyboardView.showPreview(press: Press) {
    // A kana key previews its flick targets as a cross instead of magnifying its own face.
    if (isKana12FlickPress(press)) {
        if (keyPreviewEnabled && !previewSuppressed) invalidateKana12Cross(press)
        return
    }
    val layer = popupLayer ?: return
    if (!keyPreviewEnabled || previewSuppressed) return
    val index = press.key
    val key = keys.getOrNull(index) ?: return
    if (index in railIndices) return
    val type = key.action.type
    if (type != LayoutActionKind.CODE && type != LayoutActionKind.LITERAL) return
    val label = labels.getOrNull(index)?.takeIf { it.isNotEmpty() && it.length <= PREVIEW_MAX_CHARS } ?: return
    layer.showPreview(label, previewBubble(index) ?: return)
}

/** Where key [index]'s preview bubble sits, in the popup layer's coordinates. */
internal fun KeyboardView.previewBubble(index: Int): KeyBounds? {
    val layer = popupLayer ?: return null
    val slot = bounds.getOrNull(index) ?: return null
    updateLayerOffset()
    val cap = toLayer(capBounds(slot))
    val width = max(metrics.popupCellWidthDp * density, cap.right - cap.left + 2 * PREVIEW_GROW_DP * density)
    val height = metrics.popupCellHeightDp * density
    return PopupGeometry.preview(cap, width, height, layer.width.toFloat(), 0f, PopupGeometry.GAP_DP * density / 2)
}

/** The drawn keycap inside its slot, in this view's coordinates. */
internal fun KeyboardView.capBounds(slot: KeyBounds): KeyBounds =
    KeyBounds(slot.left + insetX, slot.top + insetY, slot.right - insetX, slot.bottom - insetY)

/** Where this view sits in the popup layer, so key bounds can be handed over in layer coordinates. */
internal fun KeyboardView.updateLayerOffset() {
    val layer = popupLayer
    if (layer == null) {
        layerOffset[0] = 0
        layerOffset[1] = 0
        return
    }
    getLocationInWindow(ownLocation)
    layer.getLocationInWindow(layerLocation)
    layerOffset[0] = ownLocation[0] - layerLocation[0]
    layerOffset[1] = ownLocation[1] - layerLocation[1]
}

internal fun KeyboardView.toLayer(bounds: KeyBounds): KeyBounds =
    KeyBounds(
        bounds.left + layerOffset[0],
        bounds.top + layerOffset[1],
        bounds.right + layerOffset[0],
        bounds.bottom + layerOffset[1],
    )

internal fun KeyboardView.fromLayer(bounds: KeyBounds): KeyBounds =
    KeyBounds(
        bounds.left - layerOffset[0],
        bounds.top - layerOffset[1],
        bounds.right - layerOffset[0],
        bounds.bottom - layerOffset[1],
    )

/**
 * Typing with two thumbs: a second finger landing commits the key the first finger still holds,
 * so fast overlapping taps (a letter then space, a letter then Return) type in the order they
 * were pressed. Keys already in a gesture (holding, sliding, choosing an alternate) are left to it.
 */
internal fun KeyboardView.rollOver() {
    for (i in pointers.size() - 1 downTo 0) {
        val press = pointers.valueAt(i)
        // What the second finger types ends the recording; the first finger has nothing to add.
        if (press.voice) continue
        if (press.gliding) {
            // A second finger landing while gliding finishes the swiped word immediately so rapid
            // "glide word -> tap space/punctuation" flows seamlessly without dropping either input.
            finishGlide(press)
            fadeOut(press, SystemClock.uptimeMillis())
            pointers.removeAt(i)
            invalidateKey(press.key)
            continue
        }
        if (press.deleteSwipe) {
            // A second finger ends the swipe without deleting: the selection is given back.
            BackspaceTrace.record(BackspaceTrace.Event.TOUCH_SWIPE_CANCELLED)
            onDeleteSwipeEnd(false)
            fadeOut(press, SystemClock.uptimeMillis())
            pointers.removeAt(i)
            invalidateKey(press.key)
            continue
        }
        val swipeChoice = press.tracker?.choice
        val swipeCodes = press.snapshot.swipeCodes
        if (swipeChoice != null && swipeCodes != null) {
            // A second finger landing after a merged-key swipe already picked its letter commits
            // that pick immediately so fast two-thumb typing never reverses letter order.
            press.task?.let { timers.removeCallbacks(it) }
            fadeOut(press, SystemClock.uptimeMillis())
            endFlick(press.key)
            pointers.removeAt(i)
            invalidateKey(press.key)
            takeBack(press)
            swipeCodes.getOrNull(swipeChoice)?.let { onAction(LayoutAction(LayoutActionKind.CODE, it)) }
            onReleaseFeedback()
            continue
        }
        if (press.held || press.moved) {
            // Its letter has to go now: after the second finger's key it would no longer be the last.
            takeBack(press)
            continue
        }
        if (popupKey >= 0 && popupOwner == press.pointerId) continue
        press.task?.let { timers.removeCallbacks(it) }
        fadeOut(press, SystemClock.uptimeMillis())
        endFlick(press.key)
        pointers.removeAt(i)
        invalidateKey(press.key)
        if (press.snapshot.isBackspace) {
            // Already deleted at its DOWN: the second finger only ends its hold.
            BackspaceTrace.record(BackspaceTrace.Event.TOUCH_ENDED_BY_SECOND_FINGER)
        } else if (!press.typed) {
            reportTouchOffset(press.key, press.snapshot.action, press.startX, press.startY)
            activate(press.snapshot)
        }
        onReleaseFeedback()
    }
}

internal fun KeyboardView.postLongPress(press: Press) {
    val delay =
        if (press.snapshot.isBackspace) {
            max(
                BACKSPACE_FIRST_DELAY_MS,
                systemLongPressMs(),
            )
        } else {
            longPressDelayMs()
        }
    val task =
        object : Runnable {
            override fun run() {
                if (press.moved || press.tracker?.choice != null) return
                if (pointers.get(press.pointerId) !== press) return
                beginLongPress(press)
            }
        }
    press.task = task
    timers.postDelayed(task, delay)
}

/**
 * The hold that opens alternates, caret mode or menus. Follows the system's touch & hold delay
 * unless the user picked their own, see [HoldDelay.resolve].
 */
internal fun KeyboardView.longPressDelayMs(): Long =
    HoldDelay.resolve(
        longPressOverrideMs,
        systemLongPressMs(),
        layout?.effectiveLongPressDelay ?: DEFAULT_LONG_PRESS_DELAY_S,
    )

/** The key hold delay the user can choose, and how it combines with the system's and the layout's. */
object HoldDelay {
    const val MIN_MS = 150
    const val MAX_MS = 1000
    const val STEP_MS = 50

    /** Snaps a stored value to the range and the step; null stays "follow the system". */
    fun clamp(value: Int?): Int? = value?.let { (it.coerceIn(MIN_MS, MAX_MS) - MIN_MS) / STEP_MS * STEP_MS + MIN_MS }

    /**
     * No choice: never shorter than the system's touch & hold delay, which users lengthen in the
     * accessibility settings; a layout may ask for longer. A choice replaces both, because it is
     * the user's explicit wish and may be shorter than either.
     */
    fun resolve(
        customMs: Int?,
        systemMs: Long,
        layoutSeconds: Double,
    ): Long = clamp(customMs)?.toLong() ?: max(systemMs, (layoutSeconds * 1000).toLong())
}

internal fun KeyboardView.systemLongPressMs(): Long = ViewConfiguration.getLongPressTimeout().toLong()

internal fun KeyboardView.beginLongPress(press: Press) {
    when {
        // While something is being typed the hold leaves the key to its ordinary use.
        press.snapshot.holdsVoice && !typing() -> {
            press.held = true
            popupLayer?.hidePreview(0)
            endFlick(press.key)
            if (!beginVoice(press, held = true)) {
                feedback(press.snapshot, FeedbackKind.HOLD)
                onAction(LayoutAction(LayoutActionKind.VOICE))
            }
        }
        press.snapshot.isBackspace -> {
            press.held = true
            // A hold that began on a composition stops once that composition is gone: the next
            // deletes would eat text that was already committed, which needs a new hold. The DOWN
            // may itself have deleted its last letter.
            if (press.startedComposing && !composing()) {
                BackspaceTrace.record(BackspaceTrace.Event.TOUCH_HOLD_STOPPED_COMPOSITION_GONE)
                return
            }
            // The DOWN deleted once; the hold's first repeat lands now, then one per tick.
            BackspaceTrace.record(BackspaceTrace.Event.TOUCH_HOLD_START, composing())
            feedback(press.snapshot, FeedbackKind.REPEAT)
            repeatStep(press)
            scheduleRepeat(press, press.startedComposing)
        }
        press.snapshot.choices.isNotEmpty() && !press.snapshot.holdsVoice -> {
            press.held = true
            feedback(press.snapshot, FeedbackKind.HOLD)
            openPopup(press)
        }
        press.snapshot.movesCursor -> {
            // The cue appears before the first step.
            press.held = true
            popupLayer?.hidePreview(0)
            endFlick(press.key)
            feedback(press.snapshot, FeedbackKind.HOLD)
            holdCursor(press)
        }
        press.snapshot.action.type == LayoutActionKind.LANGUAGE_SWITCH -> {
            press.held = true
            popupLayer?.hidePreview(0)
            feedback(press.snapshot, FeedbackKind.HOLD)
            onLanguageMenu()
        }
        press.snapshot.action.type == LayoutActionKind.GLOBE -> {
            // A tap goes to the next input method; a hold asks which one.
            press.held = true
            popupLayer?.hidePreview(0)
            feedback(press.snapshot, FeedbackKind.HOLD)
            onPickInputMethod()
        }
        press.snapshot.isSymbolPanelKey -> {
            press.held = true
            popupLayer?.hidePreview(0)
            feedback(press.snapshot, FeedbackKind.HOLD)
            onSymbolPanel()
        }
    }
}

/** From here the finger moves the cursor, wherever it slides. */
private fun KeyboardView.holdCursor(press: Press) {
    takeBack(press)
    // A merged key's sideways letter pick ended with the hold.
    press.tracker = null
    press.holdsCursor = true
    press.cursorEntered = true
    setCursorDragging(true)
}

/**
 * One step of a held Backspace: the delete is queued, and dropped if the hold ends (the finger
 * lifts, is cancelled, or the composition it was deleting ends) before the queue reaches it.
 */
internal fun KeyboardView.repeatStep(press: Press) {
    val startedComposing = press.startedComposing
    onRepeatAction(press.snapshot.action) {
        pointers.get(press.pointerId) === press && !press.deleteSwipe && !(startedComposing && !composing())
    }
}

/** One delete per repeat tick, bound to the same pointer and its captured action. */
internal fun KeyboardView.scheduleRepeat(
    press: Press,
    startedComposing: Boolean,
) {
    val repeat =
        object : Runnable {
            override fun run() {
                if (pointers.get(press.pointerId) !== press || press.deleteSwipe) return
                if (startedComposing && !composing()) {
                    BackspaceTrace.record(BackspaceTrace.Event.TOUCH_HOLD_STOPPED_COMPOSITION_GONE)
                    return
                }
                BackspaceTrace.record(BackspaceTrace.Event.TOUCH_REPEAT, startedComposing)
                feedback(press.snapshot, FeedbackKind.REPEAT)
                repeatStep(press)
                timers.postDelayed(this, BACKSPACE_REPEAT_MS)
            }
        }
    press.task = repeat
    timers.postDelayed(repeat, BACKSPACE_REPEAT_MS)
}

internal fun KeyboardView.openPopup(press: Press) {
    val options = press.snapshot.choices
    if (options.isEmpty()) return
    val slot = bounds.getOrNull(press.key) ?: return
    takeBack(press)
    // From here a slide picks from the popup, not one of a merged key's letters.
    press.tracker = null
    endFlick(press.key)
    popupKey = press.key
    popupOwner = press.pointerId
    showPopup(slot, options, press.snapshot.firstChoice)
    if (press.snapshot.firstChoice < 0) setCursorDragging(true)
    onPopupChanged()
}

/**
 * Fixes the popup's geometry (it never moves while open, so the finger does not chase it) and
 * hands it to the layer. The first alternate sits right above the key, so resting on the key
 * and lifting commits it.
 */
internal fun KeyboardView.showPopup(
    slot: KeyBounds,
    options: List<LayoutOption>,
    selected: Int = 0,
) {
    popupOptions = options
    popupIndex = selected
    updateLayerOffset()
    val layer = popupLayer
    val layerWidth = layer?.width?.toFloat()?.takeIf { it > 0f } ?: (width.toFloat() + layerOffset[0])
    // A bubble as wide as the space bar would hide what it says; that key gets an ordinary cell.
    val wide = keys.getOrNull(popupKey)?.action?.type == LayoutActionKind.SPACE
    val singleBubble = if (options.size == 1 && !wide) previewBubble(popupKey) else null
    val geometry =
        if (singleBubble != null) {
            PopupGeometry.Alternates(singleBubble, false)
        } else {
            PopupGeometry.alternates(
                anchor = toLayer(capBounds(slot)),
                count = options.size,
                cellWidth = metrics.popupCellWidthDp * density,
                cellHeight = metrics.popupCellHeightDp * density,
                layerWidth = layerWidth,
                layerTop = 0f,
                gap = PopupGeometry.GAP_DP * density,
            )
        }
    popupBounds = fromLayer(geometry.bounds)
    popupMirrored = geometry.mirrored
    layer?.open(options.map { it.label }, geometry, selected)
    invalidateKey(popupKey)
}

internal fun KeyboardView.handleMove(event: MotionEvent) {
    for (i in 0 until event.pointerCount) {
        val press = pointers.get(event.getPointerId(i)) ?: continue
        if (press.voice) {
            voicePress?.move(event.screenY(i))
            continue
        }
        val x = event.getX(i)
        val y = event.getY(i)
        if (press.glideStartLetter != null) {
            // A letter press records its path before it is recognised as a glide, and the batched
            // samples between frames carry the corners of a fast glide; the decoder needs both.
            val now = SystemClock.uptimeMillis()
            for (h in 0 until event.historySize) {
                glideTrail.add(event.getHistoricalX(i, h), event.getHistoricalY(i, h), now)
            }
            glideTrail.add(x, y, now)
        }
        if (press.gliding) {
            val now = SystemClock.uptimeMillis()
            if (now - lastGlidePreviewAt >= 120L && activeGlideCenters.size >= 20) {
                val snap = glideTrail.snapshot()
                if (snap.size >= 4) {
                    lastGlidePreviewAt = now
                    onGlideUpdate(snap, activeGlideCenters)
                }
            }
            invalidate()
            continue
        }
        if (!cursorDragIdle() || popupKey >= 0 || press.held) press.cursorDragBlocked = true
        // A kana press follows its own cross preview; no other gesture route sees it.
        if (trackKana12Flick(press, x, y)) continue
        val tracker = press.tracker
        if (tracker != null) {
            if (glideTypingEnabled && press.glideStartLetter != null && startsGlide(press, x, y)) {
                press.tracker = null
                enterGlideMode(press, x, y)
            } else {
                mergedMove(press, tracker, x, y)
            }
            continue
        }
        if (press.key in railIndices) {
            dragRail(press, y)
            continue
        }
        if (popupKey < 0 && !press.held && !press.cursorEntered) flickMove(press, y)
        if (press.flickArmed || press.flickVoid) press.cursorDragBlocked = true
        when {
            popupKey >= 0 && popupOwner == press.pointerId && slidesCursor(press, x, y) -> {
                dismissPopup(animated = true)
                holdCursor(press)
                dragCursor(press, x, y, event.eventTime)
            }
            popupKey >= 0 && popupOwner == press.pointerId -> {
                val next = popupPick(press, x, y)
                if (next != popupIndex) {
                    // Moving onto another alternate ticks, so a thumb covering the popup can count cells.
                    if (next >= 0) feedback(press.snapshot, FeedbackKind.TICK)
                    popupIndex = next
                    popupLayer?.select(next)
                }
            }
            press.deleteSwipe || startsDeleteSwipe(press, x, y) -> dragDeleteSwipe(press, x, event.eventTime)
            startsDeleteClearUp(press, x, y) -> triggerDeleteClearUp(press)
            press.snapshot.isSpace || press.holdsCursor -> dragCursor(press, x, y, event.eventTime)
            press.cursorEntered -> {
                if (!press.cursorDragBlocked) dragCursor(press, x, y, event.eventTime)
            }
            else -> {
                val slop = TOUCH_SLOP_DP * density
                val past = abs(x - press.startX) > slop || abs(y - press.startY) > slop
                // A thumb held on a key rolls and flattens past the touch slop while still on that
                // key. As with a View's long click, only leaving the key ends the hold; otherwise a
                // held switch key never asks for the input method and its release switches instead.
                val hitBox = hitBounds.getOrNull(press.key)
                val offKey = hitBox == null || !KeyGeometry.near(hitBox, x, y, slop)
                if (!press.held && !press.moved && past && offKey) {
                    press.moved = true
                    // Off Delete before the hold began: no repeat. The DOWN's delete stands.
                    if (press.snapshot.isBackspace) BackspaceTrace.record(BackspaceTrace.Event.TOUCH_LEFT_KEY)
                }
                if (startsGlide(press, x, y)) {
                    enterGlideMode(press, x, y)
                } else if (startsCursorSwipe(press, x, y)) {
                    // Taking over must suppress the key's release and preview for the rest of the drag.
                    press.task?.let { timers.removeCallbacks(it) }
                    popupLayer?.hidePreview(0)
                    endFlick(press.key)
                    invalidateKey(press.key)
                    dragCursor(press, x, y, event.eventTime)
                }
            }
        }
    }
}

/**
 * A held or pressed Delete slid left far enough: the swipe selects instead of repeating. Not while
 * anything is composed or was at the press (the engine owns that text), not when another gesture owns
 * the press, and not under touch exploration, which delivers hovers instead of a continuous drag.
 */
internal fun KeyboardView.startsDeleteSwipe(
    press: Press,
    x: Float,
    y: Float,
): Boolean =
    deleteSwipeEnabled &&
        press.snapshot.isBackspace &&
        !press.deleteSwipe &&
        !press.startedComposing &&
        !typing() &&
        !press.flickArmed &&
        !press.flickVoid &&
        popupKey < 0 &&
        !touchExploring &&
        DeleteSwipe.starts((x - press.startX) / density, (y - press.startY) / density) &&
        deleteSwipeAvailable()

/**
 * One move of a Delete swipe: the first takes the press over (no repeat, no key release), then the
 * finger's travel in [CursorDrag] steps sets how many characters are selected; every changed step
 * ticks, at most once per 30 ms.
 */
internal fun KeyboardView.dragDeleteSwipe(
    press: Press,
    x: Float,
    eventTime: Long,
) {
    if (!press.deleteSwipe) {
        press.deleteSwipe = true
        press.moved = true
        press.lastX = press.startX
        press.deleteSwipeAnchorX = press.startX
        press.cursorSampleX = x
        press.cursorSampleAt = eventTime
        press.task?.let { timers.removeCallbacks(it) }
        popupLayer?.hidePreview(0)
        endFlick(press.key)
        BackspaceTrace.record(BackspaceTrace.Event.TOUCH_SWIPE_SELECT)
        feedback(press.snapshot, FeedbackKind.HOLD)
        onDeleteSwipeBegin()
    }
    // Speed comes from the events' own times, with progressive acceleration by speed and distance.
    // On the initial transition frame or zero-elapsed synthetic moves, treat speed as 0 so slow
    // single-step drags keep full precision instead of jumping straight to max acceleration.
    val elapsedMs = eventTime - press.cursorSampleAt
    val deltaX = x - press.cursorSampleX
    val speedDpPerMs = if (elapsedMs > 0L) (abs(deltaX) / density) / elapsedMs else 0f
    val movingLeft = deltaX <= 0f
    val totalLeftTravelDp = ((press.startX - x) / density).coerceAtLeast(0f)
    press.cursorSampleX = x
    press.cursorSampleAt = eventTime
    val stepPx = DeleteSwipe.stepDp(speedDpPerMs, totalLeftTravelDp, movingLeft) * density
    val next =
        DeleteSwipe.move(
            DeleteSwipe.State(press.deleteSwipeCount, press.deleteSwipeAnchorX),
            x,
            press.startX,
            CURSOR_START_DP * density,
            stepPx,
            deleteSwipeReach(),
        )
    press.deleteSwipeAnchorX = next.anchorX
    if (next.count == press.deleteSwipeCount) return
    press.deleteSwipeCount = next.count
    onDeleteSwipe(next.count)
    val now = SystemClock.uptimeMillis()
    if (CursorDrag.tickDue(now, lastTick)) {
        lastTick = now
        feedback(press.snapshot, FeedbackKind.TICK)
    }
}

/** Optional gesture: swipe up on Delete while composing clears all uncommitted preedit text. */
internal fun KeyboardView.startsDeleteClearUp(
    press: Press,
    x: Float,
    y: Float,
): Boolean {
    if (!swipeUpDeleteClearsPreedit ||
        !press.snapshot.isBackspace ||
        !press.startedComposing ||
        press.deleteSwipe ||
        press.deleteSwipeUpTriggered ||
        popupKey >= 0 ||
        touchExploring
    ) {
        return false
    }
    val dxDp = (x - press.startX) / density
    val dyDp = (y - press.startY) / density
    return dyDp <= -KeyboardView.BACKSPACE_CLEAR_UP_DP && abs(dyDp) > abs(dxDp)
}

internal fun KeyboardView.triggerDeleteClearUp(press: Press) {
    press.deleteSwipeUpTriggered = true
    press.moved = true
    press.task?.let { timers.removeCallbacks(it) }
    popupLayer?.hidePreview(0)
    endFlick(press.key)
    feedback(press.snapshot, FeedbackKind.HOLD)
    if (composing()) {
        onAction(LayoutAction(LayoutActionKind.CLEAR_INPUT))
    }
}

internal fun KeyboardView.startsCursorSwipe(
    press: Press,
    x: Float,
    y: Float,
): Boolean {
    // A glide owns sideways moves from its letter keys; other keys keep the cursor swipe.
    if (press.gliding ||
        (glideTypingEnabled && isGlideSurfaceEligible() && glideLettersOfSlot(press.key).isNotEmpty()) ||
        press.cursorEntered ||
        press.held ||
        press.flickArmed ||
        press.flickVoid ||
        popupKey >= 0
    ) {
        return false
    }
    return KeyboardCursorDragPolicy.starts(
        settingOn = cursorSwipeAnywhere,
        isComposing = typing(),
        isIdle = cursorDragIdle() && !press.cursorDragBlocked,
        ownsSidewaysGesture = press.tracker != null || isKana12FlickPress(press) || press.key in railIndices,
        isSpace = press.snapshot.isSpace,
        isDelete = press.snapshot.isBackspace,
        dxDp = (x - press.startX) / density,
        dyDp = (y - press.startY) / density,
    )
}

/**
 * A vertical drag on the nine-key rail scrolls its readings with the finger, as a scroll view does
 * (the finger moving up reveals later readings); a press that scrolled never selects on release.
 */
internal fun KeyboardView.dragRail(
    press: Press,
    y: Float,
) {
    val rise = press.startY - y
    if (!press.railDragged && abs(rise) <= TOUCH_SLOP_DP * density) return
    if (!press.railDragged) {
        press.railDragged = true
        press.moved = true
        railPressedItem = -1
        // The list follows the travel past the slop, so it does not jump by the slop itself.
        val slop = TOUCH_SLOP_DP * density
        press.railStartOffset = railOffset - (if (rise > 0) slop else -slop)
    }
    val now = SystemClock.uptimeMillis()
    val elapsed = now - press.railSampleAt
    if (elapsed > 0) {
        val speed = (y - press.railSampleY) * 1000f / elapsed
        // Smoothed, so one late touch sample does not decide the fling.
        press.railVelocity = press.railVelocity * RAIL_VELOCITY_KEEP + speed * (1f - RAIL_VELOCITY_KEEP)
        press.railSampleY = y
        press.railSampleAt = now
    }
    setRailOffset(press.railStartOffset + rise)
}

/** Ends a rail press: a drag flings the list on; a tap leaves the selection to [activate]. */
internal fun KeyboardView.releaseRail(press: Press) {
    railPressedItem = -1
    if (!press.railDragged) return
    // The slots name what the drag left in view now; a fling renames them again where it rests.
    relabelRail()
    // A finger that rested before lifting throws nothing.
    val stale = SystemClock.uptimeMillis() - press.railSampleAt > RAIL_REST_MS
    if (!stale && abs(press.railVelocity) >= RAIL_MIN_FLING_DP_S * density) flingRail(press.railVelocity)
    invalidate()
}

private const val RAIL_VELOCITY_KEEP = 0.4f
private const val RAIL_REST_MS = 80L
private const val RAIL_MIN_FLING_DP_S = 300f

/** The digit a nine-key digit key shows in its corner and types on a flick (its long press types it too), else null. */
internal fun KeyboardView.flickDigit(snapshot: KeyPressSnapshot): String? {
    if (!faces.phone || snapshot.action.type != LayoutActionKind.CODE) return null
    val digit = snapshot.action.value ?: return null
    return digit.takeIf { it.length == 1 && it[0] in '2'..'9' }
}

/** What a flick on this key types under the current setting: its drawn hint, or nothing. */
internal fun KeyboardView.flickTarget(snapshot: KeyPressSnapshot): LayoutOption? =
    KeyFlick.target(snapshot, flickDirection, flickDigit(snapshot))

/**
 * The vertical flick of a character key, the configured way only. Past the touch slop the key
 * turns into its hint as the finger travels ([FlickMorph]); reaching [FLICK_DISTANCE_DP] or 40% of
 * the key arms it, and coming back within [FLICK_RETURN_DP] disarms it so the release is a tap.
 */
internal fun KeyboardView.flickMove(
    press: Press,
    y: Float,
) {
    val rise = press.startY - y
    val box = bounds.getOrNull(press.key)
    val threshold = max(FLICK_DISTANCE_DP * density, (box?.let { it.bottom - it.top } ?: 0f) * FLICK_KEY_SHARE)
    val target = press.flickTarget
    if (target != null) {
        val up = flickDirection != FlickDirection.DOWN
        val travel = if (up) rise else -rise
        if (!press.flickArmed && travel >= threshold) {
            press.flickArmed = true
            press.flickVoid = false
            press.moved = true
        } else if (press.flickArmed && travel < FLICK_RETURN_DP * density) {
            press.flickArmed = false
            press.moved = false
        }
        val progress = if (press.flickArmed) 1f else KeyFlick.progress(travel, TOUCH_SLOP_DP * density, threshold)
        showFlick(press, target.label, 0, if (up) -1 else 1, progress)
        if (press.flickArmed) return
    }
    flickVoid(press, rise, threshold, KeyFlick.eligible(press.snapshot, flickDirection))
}

/**
 * A flick-capable key dragged up or down past [threshold] with nothing to type that way voids the
 * press, so the key under the lifted finger is not typed instead; coming back near the key undoes it.
 */
internal fun KeyboardView.flickVoid(
    press: Press,
    rise: Float,
    threshold: Float,
    eligible: Boolean,
) {
    when {
        eligible && abs(rise) >= threshold -> {
            press.flickVoid = true
            press.moved = true
        }
        press.flickVoid && abs(rise) < FLICK_RETURN_DP * density -> {
            press.flickVoid = false
            press.moved = false
        }
    }
}

/**
 * A merged key picks a letter sideways and flicks vertically, whichever way the finger first goes
 * clearly: a swipe that locked ignores vertical travel, and a flick that armed or voided the press
 * ignores sideways travel, as on any other key.
 */
internal fun KeyboardView.mergedMove(
    press: Press,
    tracker: LetterSwipeTracker,
    x: Float,
    y: Float,
) {
    val dx = (x - press.startX) / density
    val dy = (y - press.startY) / density
    if (!press.flickArmed && !press.flickVoid) {
        tracker.update(dx.toDouble(), dy.toDouble())
        if (tracker.choice != null) press.moved = true
        if (tracker.isLocked || abs(dx) > abs(dy)) {
            swipeMove(press, dx, dy)
            return
        }
    }
    if (popupKey < 0 && !press.held) flickMove(press, y)
}

/**
 * A merged key's sideways swipe turns the key into the letter it will type, as a flick does: once
 * the drag is mostly sideways it grows from the return distance to the lock distance, and is whole
 * while a letter is picked. [dx] and [dy] are the finger's offset in dp.
 */
internal fun KeyboardView.swipeMove(
    press: Press,
    dx: Float,
    dy: Float,
) {
    val tracker = press.tracker ?: return
    val letters = swipeLetters.getOrNull(press.key) ?: return
    val left = dx < 0
    val label = letters.getOrNull(if (left) 0 else letters.lastIndex) ?: return
    val progress =
        when {
            tracker.choice != null -> 1f
            !tracker.isLocked && abs(dx) <= abs(dy) -> 0f
            else ->
                KeyFlick.progress(
                    abs(dx),
                    LetterSwipeTracker.RETURN_DISTANCE.toFloat(),
                    LetterSwipeTracker.LOCK_DISTANCE.toFloat(),
                )
        }
    showFlick(press, label, if (left) -1 else 1, 0, progress)
}

/**
 * Moves [press]'s key toward [target], what the gesture will type; the finger goes ([towardX],
 * [towardY]). The bubble above the finger follows the same progress; it is left out in an editor
 * that must not echo what is typed.
 */
internal fun KeyboardView.showFlick(
    press: Press,
    target: String,
    towardX: Int,
    towardY: Int,
    progress: Float,
) {
    val started = flickMorph.key == press.key
    if (!started && progress <= 0f) return
    flickMorph.set(press.key, towardX, towardY, progress, SystemClock.uptimeMillis(), ImeMotion.scale)
    invalidateKey(press.key)
    val layer = popupLayer ?: return
    if (previewSuppressed) return
    val bubble = previewBubble(press.key) ?: return
    val from = if (keyPreviewEnabled) labels.getOrNull(press.key)?.takeIf { it.length <= PREVIEW_MAX_CHARS } else null
    // A swipe that crosses to the other letter changes the target; the layer keeps its own label.
    layer.showFlick(flickMorph, from, target, bubble)
}

/** Drops the flick drawing of [key], if it is the key being flicked. */
internal fun KeyboardView.endFlick(key: Int) {
    if (flickMorph.key != key) return
    flickMorph.clear()
    popupLayer?.hideFlick()
    invalidateKey(key)
}

/**
 * Space-bar caret drag: [CursorDrag] decides how far the finger must travel per character, less
 * while the drag is fast. The first move of a drag that did not start as a hold gives the
 * same "entered caret mode" haptic a hold gives; every moved character ticks, at most once per 30 ms.
 */
internal fun KeyboardView.dragCursor(
    press: Press,
    x: Float,
    y: Float,
    eventTime: Long,
) {
    // A hold that only jitters is still a space: the drag starts after a deliberate sideways move.
    // Only leaving the bar cancels the tap: a quick thumb tap rolls past the touch slop up or down
    // while still on the bar, and dropping that space left the composition waiting for a second one.
    val travelPx = abs(x - press.startX)
    val startPx = CURSOR_START_DP * density
    val sideways = if (press.snapshot.isSpace) travelPx > startPx else travelPx >= startPx
    if (!sideways) {
        val slop = TOUCH_SLOP_DP * density
        val hitBox = hitBounds.getOrNull(press.key)
        val offKey = hitBox == null || !KeyGeometry.near(hitBox, x, y, slop)
        if (!press.held && offKey) press.moved = true
        return
    }
    press.moved = true
    if (!press.cursorEntered) {
        press.cursorEntered = true
        press.lastX = press.startX
        feedback(press.snapshot, FeedbackKind.HOLD)
    }
    setCursorDragging(true)
    // Speed comes from the events' own times: when they were handled says nothing about the finger.
    if (press.cursorSampleAt == 0L) {
        press.cursorSampleX = press.lastX
        press.cursorSampleAt = eventTime
    }
    press.cursorFast =
        CursorDrag.fast(press.cursorFast, abs(x - press.cursorSampleX) / density, eventTime - press.cursorSampleAt)
    press.cursorSampleX = x
    press.cursorSampleAt = eventTime
    val now = SystemClock.uptimeMillis()
    val stepPx = (if (press.cursorFast) CursorDrag.FAST_STEP_DP else CursorDrag.STEP_DP) * density
    val travel = x - press.lastX
    val steps = CursorDrag.wholeSteps(travel, stepPx)
    if (steps == 0) return
    onCursor(steps)
    press.lastX += steps * stepPx
    if (CursorDrag.tickDue(now, lastTick)) {
        lastTick = now
        feedback(press.snapshot, FeedbackKind.TICK)
    }
}

internal fun KeyboardView.handleUp(
    event: MotionEvent,
    pointerIndex: Int,
) {
    val pointerId = event.getPointerId(pointerIndex)
    val press = pointers.get(pointerId)
    if (press != null) {
        press.task?.let { timers.removeCallbacks(it) }
        val x = event.getX(pointerIndex)
        val y = event.getY(pointerIndex)
        val now = SystemClock.uptimeMillis()
        if (press.typed && !keepsTypedLetter(press, x, y)) takeBack(press)
        when {
            // The press typed this key's own letter, and the release confirms it.
            press.typed -> Unit
            press.voice -> voicePress?.release(event.screenY(pointerIndex))
            press.gliding -> {
                glideTrail.add(x, y, now)
                finishGlide(press)
            }
            // The selection the swipe made goes in one edit; the key itself adds nothing.
            press.deleteSwipe -> onDeleteSwipeEnd(true)
            // An overlay appearing after takeover must not turn the consumed release into a key or alternate.
            press.cursorEntered && !press.snapshot.isSpace -> Unit
            popupKey >= 0 && popupOwner == pointerId -> finishPopup(press, x, y)
            // A kana press types the direction its cross preview resolved to; it types nothing else.
            // The release point is the last sample, even when no MOVE announced it.
            isKana12FlickPress(press) -> {
                trackKana12Flick(press, x, y)
                releaseKana12Flick(press)
            }
            else -> {
                val choice = press.tracker?.choice
                val codes = press.snapshot.swipeCodes
                when {
                    choice != null && codes != null -> {
                        codes.getOrNull(choice)?.let { onAction(LayoutAction(LayoutActionKind.CODE, it)) }
                    }
                    press.flickArmed -> press.flickTarget?.let { onAction(it.action) }
                    press.railDragged -> Unit
                    press.flickVoid -> Unit
                    // Delete already acted at its DOWN (and on every repeat); the release adds nothing.
                    press.snapshot.isBackspace -> Unit
                    !press.held && !press.moved -> {
                        reportTouchOffset(press.key, press.snapshot.action, press.startX, press.startY)
                        activate(press.snapshot)
                    }
                    // Holding space only arms caret mode; a hold that never moved the caret is
                    // still a space.
                    press.held && !press.moved && press.snapshot.isSpace -> activate(press.snapshot)
                    !press.held && !press.snapshot.isSpace -> {
                        val target = KeyGeometry.hitCorrected(hitBounds, x, y, height.toFloat())
                        when {
                            // Lifted on the key it pressed: that key was meant, whatever it does, as a
                            // View's click survives drift that stays inside it. Without this a function
                            // key (Shift, Return, a page key) ticked on the press and then did nothing.
                            target >= 0 && target == press.key -> {
                                reportTouchOffset(press.key, press.snapshot.action, x, y)
                                activate(press.snapshot)
                            }
                            // A drifted finger still activates the key it is over, whatever it types.
                            target >= 0 && SlideRecovery.accepts(keys[target].action) -> {
                                val recovered = keySnapshot(target)
                                reportTouchOffset(target, recovered.action, x, y)
                                activate(recovered)
                            }
                        }
                    }
                }
            }
        }
        fadeOut(press, now)
        endFlick(press.key)
        if (press.snapshot.isSpace || press.cursorEntered) setCursorDragging(false)
        if (press.held || !press.moved || press.tracker?.choice != null || isKana12FlickPress(press)) {
            onReleaseFeedback()
        }
        if (press.key in railIndices) releaseRail(press)
        pointers.remove(pointerId)
        popupLayer?.hidePreview(KeyMotion.PREVIEW_HOLD_MS)
        invalidateKey(press.key)
    }
    performClick()
}

/** Whether lifting at ([x], [y]) types the key that was pressed, as in the release rules of [handleUp]. */
private fun KeyboardView.keepsTypedLetter(
    press: Press,
    x: Float,
    y: Float,
): Boolean =
    !press.held &&
        press.tracker?.choice == null &&
        !press.flickArmed &&
        !press.flickVoid &&
        !press.cursorEntered &&
        (!press.moved || KeyGeometry.hitCorrected(hitBounds, x, y, height.toFloat()) == press.key)

internal fun KeyboardView.popupSelection(
    press: Press,
    x: Float,
    y: Float,
): Int =
    PopupSelection.index(
        popupBounds,
        popupOptions.size,
        press.startX,
        press.startY,
        x,
        y,
        popupIndex,
        density,
        popupMirrored,
    )

/**
 * On a key whose hold also moves the cursor, a slide along the key is the cursor's and a rise towards
 * the popup is a choice, whichever the finger does first; back at the key it may do either again.
 */
private fun KeyboardView.slidesCursor(
    press: Press,
    x: Float,
    y: Float,
): Boolean {
    if (!press.snapshot.movesCursor) return false
    val start = CURSOR_START_DP * density
    val rise = press.startY - y
    val sideways = abs(x - press.startX)
    if (press.choosing) {
        press.choosing = rise >= FLICK_RETURN_DP * density
    } else if (rise >= start && rise > sideways) {
        press.choosing = true
    }
    if (press.snapshot.firstChoice < 0) setCursorDragging(!press.choosing)
    return !press.choosing && sideways >= start
}

/** The option under the finger; until it rises, a key that also moves the cursor keeps its first choice. */
private fun KeyboardView.popupPick(
    press: Press,
    x: Float,
    y: Float,
): Int =
    if (press.snapshot.movesCursor && !press.choosing && !pulledDown(press, y)) {
        press.snapshot.firstChoice
    } else {
        popupSelection(press, x, y)
    }

/** The downward pull that cancels a popup, on every key alike. */
private fun KeyboardView.pulledDown(
    press: Press,
    y: Float,
): Boolean = y - press.startY >= PopupSelection.CANCEL_DROP_DP * density

/** Commits the selected alternate; a release after a slide-out or a pull down cancels. */
internal fun KeyboardView.finishPopup(
    press: Press,
    x: Float,
    y: Float,
) {
    val option = popupOptions.getOrNull(popupPick(press, x, y))
    dismissPopup(animated = true)
    if (press.snapshot.movesCursor) setCursorDragging(false)
    if (option != null) {
        onAction(option.action)
    } else if (press.snapshot.isSpace && press.snapshot.movesCursor && !press.choosing && !pulledDown(press, y)) {
        // As without options: a hold that neither moved the cursor nor chose is still a space.
        activate(press.snapshot)
    }
    press.held = true
}

/** Ends the popup: the view forgets it at once, the layer fades it out (or drops it) on its own. */
internal fun KeyboardView.dismissPopup(animated: Boolean) {
    if (popupKey < 0) return
    val wasAccessible = popupOwner == NO_POINTER
    popupLayer?.close(animated)
    clearPopupState()
    if (wasAccessible) {
        // The node loses its per-alternate custom actions; services must re-read it.
        sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    }
    onPopupChanged()
}

internal fun KeyboardView.clearPopupState() {
    popupKey = -1
    popupOwner = NO_POINTER
    popupIndex = -1
    popupMirrored = false
    if (popupOptions.isNotEmpty()) popupOptions = emptyList()
}

internal fun KeyboardView.clearPopup() {
    val wasOpen = popupKey >= 0
    popupLayer?.close(false)
    clearPopupState()
    if (wasOpen) onPopupChanged()
}

internal fun KeyboardView.cancelTouches() {
    val now = SystemClock.uptimeMillis()
    for (i in 0 until pointers.size()) {
        val press = pointers.valueAt(i)
        press.task?.let { timers.removeCallbacks(it) }
        fadeOut(press, now)
        if (press.voice) voicePress?.cancel()
        takeBack(press)
        if (press.deleteSwipe) {
            BackspaceTrace.record(BackspaceTrace.Event.TOUCH_SWIPE_CANCELLED)
            onDeleteSwipeEnd(false)
        } else if (press.snapshot.isBackspace) {
            BackspaceTrace.record(BackspaceTrace.Event.TOUCH_CANCELLED)
        }
    }
    val hadGliding = (0 until pointers.size()).any { pointers.valueAt(it).gliding }
    pointers.clear()
    glideTrail.cancel()
    activeGlideCenters = emptyList()
    lastGlidePreviewAt = 0L
    if (hadGliding) onGlideCancel()
    railPressedItem = -1
    clearPopup()
    flickMorph.clear()
    popupLayer?.hidePreview(0)
    popupLayer?.hideFlick()
    setCursorDragging(false)
    stopAccessibilityRepeat()
    invalidate()
}

/**
 * Starts the release fade of [press]'s key. A page key switches the page as it fires, before this
 * runs: its slot then holds a key of the new page, which must not light up.
 */
internal fun KeyboardView.fadeOut(
    press: KeyboardView.Press,
    at: Long,
) {
    if (press.key in releases.indices && identities.getOrNull(press.key) == press.snapshot.identity) {
        releases[press.key] = at
    }
    // The cross preview belongs to the press: the area it covered is repainted once it is gone.
    if (isKana12FlickPress(press)) invalidateKana12Cross(press)
}

/**
 * Glide typing works on non-9-key letter pages (26-key, 18-key, 14-key, custom letter layouts,
 * and the 26-key English page of 9-key), excluding the 9-key shell, kana-12, and 123/symbol pages.
 */
internal fun KeyboardView.isGlideSurfaceEligible(): Boolean =
    kana12 == null &&
        shell == null &&
        (faces.page == null || faces.page == KeyboardPageKind.ENGLISH)

/** Returns all lowercase glide letters (`a`..`z` or `;` for MSPY `ing`) hosted by [slot]. */
internal fun KeyboardView.glideLettersOfSlot(slot: Int): List<Char> {
    if (glideLettersKeys !== keys) {
        glideSlotLetters = Array(keys.size) { readGlideLetters(keys[it]) }
        glideLettersKeys = keys
    }
    if (slot in railIndices) return emptyList()
    return glideSlotLetters.getOrNull(slot).orEmpty()
}

private fun readGlideLetters(key: LayoutKey): List<Char> {
    val action = key.action
    val value = action.value
    if (action.type == LayoutActionKind.CODE && value != null && value.length == 1 && value[0] in '2'..'9') {
        return emptyList()
    }
    val explicitCodes = key.codes
    if (!explicitCodes.isNullOrEmpty()) {
        val letters = explicitCodes.map { it.lowercaseChar() }.filter { it in 'a'..'z' || it == ';' }.distinct()
        if (letters.isNotEmpty()) return letters
    }
    if (action.type != LayoutActionKind.CODE && action.type != LayoutActionKind.LITERAL) return emptyList()
    if (value == null) return emptyList()
    if (value.length == 1) {
        val ch = value[0].lowercaseChar()
        if (ch in 'a'..'z' || ch == ';') {
            // Built-in 14-key / 18-key layouts set action.value to the first letter and label to
            // the grouped letters (e.g. "QW", "ER") when explicit codes are omitted.
            val labelLetters =
                key.label
                    .filter { it in 'a'..'z' || it in 'A'..'Z' }
                    .map { it.lowercaseChar() }
                    .distinct()
            if (labelLetters.size in 2..4 && ch in labelLetters) return labelLetters
            return listOf(ch)
        }
    }
    return emptyList()
}

/** Returns the representative lowercase glide letter for [slot], else null. */
internal fun KeyboardView.glideLetterOfSlot(slot: Int): Char? = glideLettersOfSlot(slot).firstOrNull()

internal fun KeyboardView.startsGlide(
    press: Press,
    x: Float,
    y: Float,
): Boolean {
    if (!glideTypingEnabled || press.gliding || press.held || press.cursorEntered || popupKey >= 0 || touchExploring) {
        return false
    }
    val startLetter = press.glideStartLetter ?: return false
    val currentSlot = KeyGeometry.hitCorrected(hitBounds, x, y, height.toFloat())
    val currentLetter = if (currentSlot >= 0) glideLetterOfSlot(currentSlot) else null
    val enteredSecondLetter = GlideArbitration.entersSecondLetter(press.preGlideOtherLetter, startLetter, currentLetter)
    press.preGlideOtherLetter = GlideArbitration.firstOtherLetter(press.preGlideOtherLetter, startLetter, currentLetter)
    val enteredDifferentLetter = press.preGlideOtherLetter != null
    // On 14/18-key merged keys with a sideways letter-pick tracker, protect horizontal sideways
    // picks by requiring a second neighbor key unless the drag is predominantly vertical and
    // sideways pick has not locked onto a choice yet.
    val tracker = press.tracker
    if (tracker != null &&
        !enteredSecondLetter &&
        (tracker.choice != null || abs(y - press.startY) <= abs(x - press.startX))
    ) {
        return false
    }
    val flickEnabled = flickDirection != FlickDirection.OFF && press.flickTarget != null
    return GlideArbitration.shouldStart(
        glideEnabled = glideTypingEnabled,
        startedOnLetter = true,
        enteredDifferentLetter = enteredDifferentLetter,
        enteredSecondLetter = enteredSecondLetter,
        flickEnabled = flickEnabled,
        flickArmed = press.flickArmed,
        flickVoid = press.flickVoid,
        dxDp = (x - press.startX) / density,
        dyDp = (y - press.startY) / density,
    )
}

private fun KeyboardView.enterGlideMode(
    press: Press,
    x: Float,
    y: Float,
) {
    press.gliding = true
    press.moved = true
    press.flickArmed = false
    press.flickVoid = false
    press.cursorDragBlocked = true
    press.task?.let { timers.removeCallbacks(it) }
    popupLayer?.hidePreview(0)
    endFlick(press.key)
    invalidateKey(press.key)
    val now = SystemClock.uptimeMillis()
    lastGlidePreviewAt = 0L
    activeGlideCenters = buildGlideKeyCenters()
    glideTrail.begin(x, y, now)
    onGlideBegin()
    invalidate()
}

internal fun KeyboardView.finishGlide(press: Press) {
    press.gliding = false
    val points = glideTrail.finish()
    val centers = activeGlideCenters.ifEmpty { buildGlideKeyCenters() }
    activeGlideCenters = emptyList()
    if (points.size >= 2 && centers.size >= 20) {
        onGlideFinish(points, centers)
        onReleaseFeedback()
    } else {
        onGlideCancel()
    }
    invalidate()
}

internal fun KeyboardView.buildGlideKeyCenters(): List<GlideKeyCenter> {
    val centers = ArrayList<GlideKeyCenter>(27)
    for (i in keys.indices) {
        val letters = glideLettersOfSlot(i)
        if (letters.isEmpty()) continue
        val box = bounds.getOrNull(i) ?: continue
        val cx = (box.left + box.right) * 0.5f
        val cy = (box.top + box.bottom) * 0.5f
        val w = (box.right - box.left).coerceAtLeast(1f)
        val h = (box.bottom - box.top).coerceAtLeast(1f)
        val rawValue = keys[i].action.value
        val keyTransport = if (rawValue != null && rawValue.length == 1) rawValue[0].lowercaseChar() else null
        for (ch in letters) {
            centers.add(GlideKeyCenter(ch = ch, x = cx, y = cy, width = w, height = h, transport = keyTransport ?: ch))
        }
    }
    return centers
}
