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

/** Only the microphone owns the pointer. The rest of the toolbar still uses ordinary taps. */
internal class VoiceButton(
    private val view: ToolbarView,
    private val scope: CoroutineScope,
    private val voice: VoiceInputController,
    private val holdDelay: () -> Long,
    private val settings: () -> Unit,
    private val feedback: () -> Unit,
) {
    private enum class Intent { FINISH, CANCEL, LOCK }

    private val threshold = 36 * view.resources.displayMetrics.density
    private val slop = ViewConfiguration.get(view.context).scaledTouchSlop
    private var pointer = MotionEvent.INVALID_POINTER_ID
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
    val recovery: VoiceInputController.Recovery? get() = voice.recovery
    val approachingLimit: Boolean get() = listening && recordedSeconds >= APPROACHING_LIMIT_SECONDS

    val opening: Boolean get() = offline && voice.isOpening()
    val listening: Boolean get() = offline && voice.isRecording()
    val preparing: Boolean get() = opening || (pending != null && !held)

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
        val pendingRecovery = voice.recovery
        view.voiceRecovery = pendingRecovery
        if (pendingRecovery != null) {
            clearHint()
            view.voiceDraft = pendingRecovery.draft
            view.voiceStatus = pendingRecovery.message
            return
        }
        view.voiceDraft = if (active && intent == Intent.FINISH) voice.draft else null
        if (!active && !preparing) {
            if (hint == null) view.voiceStatus = null
            return
        }
        clearHint()
        view.voiceStatus = view.context.getString(gestureLabel)
    }

    fun keepDraft() {
        clearHint()
        voice.keepRecoveredDraft()
    }

    fun retry() {
        clearHint()
        voice.retryRecovery()
    }

    fun dismissRecovery() {
        clearHint()
        voice.dismissRecovery()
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
        return view.context.getString(brief)
    }

    fun showHint(message: String) {
        if (active || voice.recovery != null) return
        hint?.cancel()
        view.voiceStatus = message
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
        view.voiceStatus = null
    }

    fun begin(
        event: MotionEvent,
        action: ToolbarView.Action?,
    ): Boolean {
        if (!voice.onDevice() ||
            (action != ToolbarView.Action.VOICE_INPUT && action != ToolbarView.Action.VOICE_UNDO)
        ) {
            return false
        }
        clearHint()
        // A tap to stop a pending hands-free take stays a cancellation even
        // if the first microphone packet arrives before the finger lifts.
        if (voice.isOpening() || voice.state == VoiceInputController.State.TRANSCRIBING) {
            view.onPressFeedback()
            voice.discard()
            return true
        }
        if (voice.review != null && voice.review?.selectedIndex == null) return true
        pointer = event.getPointerId(0)
        // The view changes place in its row as it expands, so the drag is measured on the screen.
        x = event.rawX
        y = event.rawY
        origin = view.left + event.x
        wasListening = voice.isRecording()
        wasUndo = action == ToolbarView.Action.VOICE_UNDO
        undoMoved = false
        view.onPressFeedback()
        view.invalidate()
        if (!wasListening) {
            holdStart = SystemClock.uptimeMillis()
            holdDuration = holdDelay()
            voice.prepareHold()
            pending =
                scope.launch {
                    delay(holdStart + holdDuration - SystemClock.uptimeMillis())
                    if (!undoMoved || intent == Intent.LOCK) startListening()
                }
            refresh()
        }
        return true
    }

    private fun startListening() {
        if (!voice.onDevice() || !voice.available()) {
            reset()
            return
        }
        if (!voice.hasPermission()) {
            reset()
            settings()
            return
        }
        held = true
        voice.onPressed(onListening = feedback, cancelAtLimit = { intent == Intent.CANCEL })
        view.invalidate()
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
        val dx = event.rawX + event.getX(index) - event.x - x
        val dy = event.rawY + event.getY(index) - event.y - y
        // A drag is never an undo tap. Keep tracking it past touch slop so
        // an upward swipe can still reach the hands-free threshold.
        if (wasUndo && !held && (abs(dx) > slop || abs(dy) > slop)) {
            undoMoved = true
        }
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
        if (event.actionMasked == MotionEvent.ACTION_UP) {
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
                tap -> Unit
                choice == Intent.CANCEL && active -> voice.discard()
            }
        }
        return true
    }

    // The same field can move without a new startInput. End even a hands-free
    // take so a delayed result cannot land at a different insertion point.
    fun onEdit() {
        clearHint()
        if (pointer != MotionEvent.INVALID_POINTER_ID) cancel()
        if (voice.state != VoiceInputController.State.IDLE && voice.onDevice()) voice.onEditorChanged()
    }

    fun cancel() {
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
        view.invalidate()
    }

    companion object {
        const val APPROACHING_LIMIT_SECONDS = 50
    }
}
