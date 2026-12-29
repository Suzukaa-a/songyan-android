package app.songyan.ime.ime.voice

import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import app.songyan.ime.ime.R
import app.songyan.ime.ime.ToolbarView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Minimal view surface [VoiceButton] drives, allowing pure JVM unit tests alongside [ToolbarView]. */
internal interface VoiceButtonSurface {
    var voiceDraft: String?
    var voiceStatus: String?
    val density: Float
    val touchSlop: Int
    val left: Int

    fun string(resId: Int): String

    fun onPressFeedback()

    fun locationOnScreen(out: IntArray)

    fun invalidate()
}

private class ToolbarVoiceSurface(
    private val view: ToolbarView,
) : VoiceButtonSurface {
    override var voiceDraft: String?
        get() = view.voiceDraft
        set(value) {
            view.voiceDraft = value
        }
    override var voiceStatus: String?
        get() = view.voiceStatus
        set(value) {
            view.voiceStatus = value
        }
    override val density: Float get() = view.resources.displayMetrics.density
    override val touchSlop: Int get() = ViewConfiguration.get(view.context).scaledTouchSlop
    override val left: Int get() = view.left

    override fun string(resId: Int): String = view.context.getString(resId)

    override fun onPressFeedback() = view.onPressFeedback()

    override fun locationOnScreen(out: IntArray) = view.getLocationOnScreen(out)

    override fun invalidate() = view.invalidate()
}

/** A finger on a keyboard key that dictates; positions are on the screen. */
internal interface VoicePress {
    /** [held] skips the hold delay: a long press already waited. False when only a tap works here. */
    fun begin(
        x: Float,
        y: Float,
        held: Boolean,
    ): Boolean

    fun move(y: Float)

    fun release(y: Float)

    fun cancel()
}

/** Only the microphone owns the pointer. The rest of the toolbar still uses ordinary taps. */
internal class VoiceButton(
    private val surface: VoiceButtonSurface,
    private val scope: CoroutineScope,
    private val voice: VoiceInputController,
    private val holdDelay: () -> Long,
    private val settings: () -> Unit,
    private val feedback: () -> Unit,
    private val clock: () -> Long = SystemClock::uptimeMillis,
) : VoicePress {
    constructor(
        view: ToolbarView,
        scope: CoroutineScope,
        voice: VoiceInputController,
        holdDelay: () -> Long,
        settings: () -> Unit,
        feedback: () -> Unit,
    ) : this(
        surface = ToolbarVoiceSurface(view),
        scope = scope,
        voice = voice,
        holdDelay = holdDelay,
        settings = settings,
        feedback = feedback,
    )

    private enum class Intent { FINISH, CANCEL, LOCK }

    private val threshold = 36 * surface.density
    private val slop = surface.touchSlop
    private var pointer = MotionEvent.INVALID_POINTER_ID
    private val location = IntArray(2)
    private var x = 0f
    private var y = 0f
    private var held = false
    private var wasListening = false
    private var wasUndo = false
    private var undoMoved = false
    private var intent = Intent.FINISH
    private var holdStart = 0L
    private var holdDuration = 0L
    private var pending: Job? = null
    private var hint: Job? = null

    val offline: Boolean get() = voice.onDevice()
    val recordedSeconds: Int get() = voice.recordedSeconds
    val inputLevel: Float get() = voice.inputLevel
    val pressed: Boolean get() = pointer != MotionEvent.INVALID_POINTER_ID

    val opening: Boolean get() = offline && voice.isOpening()
    val listening: Boolean get() = offline && voice.isRecording()
    val preparing: Boolean get() = opening || (pending != null && !held)

    /** A dictation key started this: the row shows it even without a microphone of its own. */
    var fromKey = false
        private set

    /** Where the press landed in the row the button expands across. */
    var origin = 0f
        private set
    val active: Boolean get() =
        offline && (voice.isRecording() || voice.state == VoiceInputController.State.TRANSCRIBING)

    // The ring follows the actual hold threshold, including a custom long-press delay.
    fun holdProgress(now: Long): Float? {
        if (pending == null || held || holdDuration <= 0) return null
        return ((now - holdStart).toFloat() / holdDuration).coerceIn(0f, 1f)
    }

    fun icon(): Int? =
        when {
            !active -> null
            intent == Intent.CANCEL -> R.drawable.ic_close
            intent == Intent.LOCK -> R.drawable.ic_edit_up
            !voice.isRecording() -> R.drawable.ic_toolbar_voice_busy
            held -> R.drawable.ic_toolbar_mic
            else -> R.drawable.ic_toolbar_voice_stop
        }

    // Only the button expands; the keyboard and the editor keep their height.
    fun refresh() {
        surface.voiceDraft = if (active && intent == Intent.FINISH) voice.draft else null
        if (!active && !preparing) {
            if (hint == null) surface.voiceStatus = null
            return
        }
        clearHint()
        surface.voiceStatus = surface.string(gestureLabel)
    }

    private val gestureLabel: Int
        get() =
            when {
                intent == Intent.CANCEL -> R.string.ime_voice_release_cancel
                intent == Intent.LOCK -> R.string.ime_voice_release_lock
                preparing -> R.string.ime_voice_prepare_gestures
                voice.state == VoiceInputController.State.TRANSCRIBING -> R.string.ime_voice_cancel_recognition
                held && voice.review != null -> R.string.ime_voice_replace_hold
                held && voice.reviewBeforeCommit -> R.string.ime_voice_review_hold
                held -> R.string.ime_voice_hold
                else -> R.string.ime_voice_locked
            }

    /** What holding the button does while it rests, when that is not simply dictation. */
    val restingLabel: Int?
        get() = if (voice.review?.selectedIndex != null) R.string.ime_voice_replace_word else null

    fun compactHint(): String? {
        if (!active && !preparing) return null
        val brief =
            when (gestureLabel) {
                R.string.ime_voice_prepare_gestures,
                R.string.ime_voice_hold,
                R.string.ime_voice_review_hold,
                R.string.ime_voice_replace_hold,
                -> R.string.ime_voice_gestures_short
                R.string.ime_voice_locked -> R.string.ime_voice_locked_short
                R.string.ime_voice_cancel_recognition -> R.string.ime_voice_busy_short
                else -> return null
            }
        return surface.string(brief)
    }

    fun showHint(message: String) {
        if (active) return
        hint?.cancel()
        surface.voiceStatus = message
        hint =
            scope.launch {
                delay(2_000)
                hint = null
                refresh()
            }
    }

    private fun clearHint() {
        if (hint == null) return
        hint?.cancel()
        hint = null
        surface.voiceStatus = null
    }

    fun begin(
        event: MotionEvent,
        action: ToolbarView.Action?,
    ): Boolean = beginTouch(event.getPointerId(0), event.x, event.rawX, event.rawY, action)

    internal fun beginTouch(
        pointerId: Int,
        eventX: Float,
        rawX: Float,
        rawY: Float,
        action: ToolbarView.Action?,
    ): Boolean {
        if (!voice.onDevice() ||
            (action != ToolbarView.Action.VOICE_INPUT && action != ToolbarView.Action.VOICE_UNDO)
        ) {
            return false
        }
        if (voice.review != null && voice.review?.selectedIndex == null) return true
        fromKey = false
        surface.onPressFeedback()
        if (claim()) return true
        pointer = pointerId
        // The view changes place in its row as it expands, so the drag is measured on the screen.
        x = rawX
        y = rawY
        origin = surface.left + eventX
        wasUndo = action == ToolbarView.Action.VOICE_UNDO
        arm(holdDelay())
        return true
    }

    override fun begin(
        x: Float,
        y: Float,
        held: Boolean,
    ): Boolean {
        if (!voice.canHold()) return false
        fromKey = true
        if (claim()) return true
        pointer = KEY_POINTER
        this.y = y
        surface.locationOnScreen(location)
        origin = x - location[0]
        wasUndo = false
        arm(if (held) 0L else holdDelay())
        return true
    }

    /** A press while another is down, or while a take opens or is transcribed, only stops it. */
    private fun claim(): Boolean {
        clearHint()
        if (pressed) {
            cancel()
            return true
        }
        // A tap to stop a pending hands-free take stays a cancellation even
        // if the first microphone packet arrives before the finger lifts.
        if (voice.isOpening() || voice.state == VoiceInputController.State.TRANSCRIBING) {
            voice.discard()
            return true
        }
        return false
    }

    private fun arm(delayMs: Long) {
        wasListening = voice.isRecording()
        undoMoved = false
        surface.invalidate()
        if (wasListening) return
        if (delayMs <= 0L) {
            startListening()
        } else {
            holdStart = clock()
            holdDuration = delayMs
            voice.prepareHold()
            pending =
                scope.launch {
                    delay(holdStart + holdDuration - clock())
                    if (!undoMoved || intent == Intent.LOCK) startListening()
                }
            refresh()
        }
    }

    /** Starts or ends a hands-free take: a tap from TalkBack, or dictation chosen from a list of options. */
    fun toggle() {
        fromKey = true
        clearHint()
        voice.onPressed(onListening = feedback, onPermissionBlocked = settings, cancelAtLimit = { false })
    }

    private fun startListening() {
        if (!voice.onDevice() || !voice.available()) {
            reset()
            return
        }
        if (!voice.hasPermission()) {
            reset()
            voice.onPressed(
                onListening = feedback,
                onPermissionBlocked = settings,
                cancelAtLimit = { intent == Intent.CANCEL },
            )
            return
        }
        held = true
        voice.onPressed(onListening = feedback, cancelAtLimit = { intent == Intent.CANCEL })
        surface.invalidate()
    }

    fun follow(event: MotionEvent): Boolean {
        if (pointer == MotionEvent.INVALID_POINTER_ID) return false
        val index = event.findPointerIndex(pointer)
        if (index < 0 ||
            event.actionMasked == MotionEvent.ACTION_CANCEL ||
            event.actionMasked == MotionEvent.ACTION_POINTER_DOWN
        ) {
            cancel()
            return true
        }
        return followTouch(
            actionMasked = event.actionMasked,
            rawX = event.rawX + event.getX(index) - event.x,
            rawY = event.rawY + event.getY(index) - event.y,
        )
    }

    internal fun followTouch(
        actionMasked: Int,
        rawX: Float,
        rawY: Float,
    ): Boolean {
        if (pointer == MotionEvent.INVALID_POINTER_ID) return false
        if (actionMasked == MotionEvent.ACTION_CANCEL ||
            actionMasked == MotionEvent.ACTION_POINTER_DOWN
        ) {
            cancel()
            return true
        }
        val dx = rawX - x
        val dy = rawY - y
        // A drag is never an undo tap. Keep tracking it past touch slop so
        // an upward swipe can still reach the hands-free threshold.
        if (wasUndo && !held && (abs(dx) > slop || abs(dy) > slop)) {
            undoMoved = true
        }
        track(dy)
        if (actionMasked == MotionEvent.ACTION_UP) lift()
        return true
    }

    override fun move(y: Float) {
        if (pointer == KEY_POINTER) track(y - this.y)
    }

    override fun release(y: Float) {
        if (pointer != KEY_POINTER) return
        track(y - this.y)
        lift()
    }

    private fun track(dy: Float) {
        val next =
            when {
                dy <= -threshold -> Intent.LOCK
                dy >= threshold -> Intent.CANCEL
                else -> Intent.FINISH
            }
        if (intent != next) {
            intent = next
            if (voice.isRecording()) feedback()
            refresh()
        }
    }

    private fun lift() {
        val choice = intent
        // Sliding up explicitly requests hands-free input, even before the hold timer fires.
        if (choice == Intent.LOCK && pending != null && !held) startListening()
        val finishTake = wasListening || held
        // A second take can already have auto-committed while the finger is still down.
        val tap = pending != null && !held
        reset()
        when {
            !voice.onDevice() -> Unit
            finishTake && voice.isOpening() -> if (choice != Intent.LOCK) voice.discard()
            finishTake && voice.isRecording() ->
                when (choice) {
                    Intent.CANCEL -> voice.discard()
                    Intent.LOCK -> Unit
                    Intent.FINISH -> voice.onPressed()
                }
            tap && wasUndo && !undoMoved && choice == Intent.FINISH -> voice.undo()
            tap && !wasUndo && choice == Intent.FINISH -> showHint(surface.string(R.string.ime_voice_tap_hint))
            tap -> Unit
            choice == Intent.CANCEL && active -> voice.discard()
        }
    }

    // The same field can move without a new startInput. End even a hands-free
    // take so a delayed result cannot land at a different insertion point.
    fun onEdit() {
        clearHint()
        if (pointer != MotionEvent.INVALID_POINTER_ID) cancel()
        if (voice.state != VoiceInputController.State.IDLE && voice.onDevice()) voice.onEditorChanged()
    }

    override fun cancel() {
        clearHint()
        val started = held
        reset()
        if (started) voice.discard()
    }

    private fun reset() {
        voice.abandonHold()
        pending?.cancel()
        pending = null
        pointer = MotionEvent.INVALID_POINTER_ID
        held = false
        intent = Intent.FINISH
        refresh()
        surface.invalidate()
    }

    private companion object {
        const val KEY_POINTER = -2
    }
}
