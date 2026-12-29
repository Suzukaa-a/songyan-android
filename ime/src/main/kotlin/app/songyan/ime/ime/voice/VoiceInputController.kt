package app.songyan.ime.ime.voice

import android.content.Context
import app.songyan.ime.ime.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/** A take this long after the recorder's own cap is collected: the recorder already stopped it. */
private const val AUTO_STOP_SLACK_MS = 500L

// An audio driver can report RECORDING before it returns a single sample.
private const val FIRST_PACKET_TIMEOUT_MS = 3_000L

/** Belt for a host that never answers the permission request; the host owns its own shorter wait. */
private const val PERMISSION_WAIT_MS = 45_000L

/** The stored voice choice names an extension instead of a script when it has this prefix. */
private const val ADDON_VOICE_PREFIX = "addon:"

/**
 * Owns one take and its editor. Offline dictation may prepare a model on touch-down;
 * scripts and extensions keep their explicit start and stop actions. Only the active
 * take can insert text, and undo verifies the text immediately before the caret.
 */
class VoiceInputController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val host: VoiceInputHost,
    /** False in a password field or without an editor: the toolbar then shows no microphone. */
    private val canWrite: () -> Boolean,
    /** A live composition is never written into; the press is answered with a hint instead. */
    private val isComposing: () -> Boolean,
    /** Commits [text] at the caret; false when the editor took nothing. */
    private val insert: (String) -> Boolean,
    private val captureDestination: () -> Destination?,
    /** Something the toolbar shows changed (availability, undo offer). */
    private val onChanged: () -> Unit,
    /** A one-off line for the candidate row. */
    private val onMessage: (String) -> Unit,
    private val onPreviewChanged: () -> Unit = {},
) {
    /** Keep the original selection only while this take can replace it or undo that replacement. */
    class Destination(
        val undo: (inserted: String) -> Boolean,
        val valid: suspend () -> Boolean = { true },
    )

    private class Undo(
        val text: String,
        val target: Destination,
    )

    /** What the microphone button stands for right now. */
    enum class State {
        IDLE,
        OPENING,
        RECORDING,
        TRANSCRIBING,
        REVIEWING,

        /** The script's text is committed; [undoAvailable] offers to take it back. */
        UNDOABLE,
    }

    var state: State = State.IDLE
        private set
    internal var reviewBeforeCommit = false
    internal var review: VoiceReview? = null
        private set

    private var enabled = false
    private var scriptId: String? = null

    /** True while the running state belongs to an extension flow rather than to a local take. */
    private var addonTake = false

    private var destination: Destination? = null
    private var lastEdit: Undo? = null

    private class Transcript(
        val text: String,
        val review: VoiceReview?,
    )

    private class LocalTake(
        val audio: Channel<ByteArray>,
        val text: Deferred<Transcript?>,
        val previewActive: AtomicBoolean,
        private val receivedBytes: AtomicInteger,
    ) {
        var draft: String? = null
        private val firstPacket = CompletableDeferred<Unit>()

        val seconds: Int get() = receivedBytes.get() / 32_000

        @Volatile
        var level = 0f

        suspend fun awaitInput(): Boolean = withTimeoutOrNull(FIRST_PACKET_TIMEOUT_MS) { firstPacket.await() } != null

        // 16 kHz mono PCM16. A meter only needs the high byte of each sample.
        fun accept(packet: ByteArray) {
            if (packet.isEmpty()) return
            var peak = 0
            for (i in 1 until packet.size step 2) peak = maxOf(peak, abs(packet[i].toInt()))
            level = maxOf(level * 0.68f, (peak / 24f).coerceAtMost(1f))
            if (receivedBytes.getAndAdd(packet.size) == 0) firstPacket.complete(Unit)
            audio.trySend(packet)
        }
    }

    internal val draft: String? get() = local?.draft
    internal val recordedSeconds: Int get() = local?.seconds ?: 0
    internal val inputLevel: Float get() = local?.level ?: 0f

    private var local: LocalTake? = null
    private var work: Job? = null
    private var permissionRequest: Job? = null
    private var pendingPermissionResult: VoicePermissionResult? = null
    private var windowHidden = false
    private var pendingInsert: Job? = null
    private var autoStop: Job? = null

    /** Applies the stored settings; both values arrive from the same preference source. */
    fun configure(
        enabled: Boolean,
        scriptId: String?,
    ) {
        if (this.enabled == enabled && this.scriptId == scriptId) return
        dropTake()
        pendingPermissionResult = null
        if (!enabled) {
            permissionRequest?.cancel()
            permissionRequest = null
        }
        review = null
        this.enabled = enabled
        this.scriptId = scriptId
        destination = null
        lastEdit = null
        state = State.IDLE
        onChanged()
    }

    fun onDevice(): Boolean = enabled && scriptId?.let(host::isOnDevice) == true

    fun available(): Boolean =
        enabled && canWrite() && (onDevice() || selectedScript() != null || selectedAddon() != null)

    /** Whether a hold can record now; a live composition is never written into. */
    internal fun canHold(): Boolean = onDevice() && available() && !isComposing()

    /** A finger may already have left when a permission dialog closes. Never start a held take later. */
    fun hasPermission(): Boolean = host.hasMicrophonePermission()

    /** Open the selected model during the hold gesture. Recording starts only in startTake. */
    internal fun prepareHold() {
        if (state != State.IDLE && state != State.UNDOABLE && state != State.REVIEWING) return
        if (local != null || !onDevice() || !available() || isComposing() || !hasPermission()) return
        val id = scriptId ?: return
        // One minute of mono PCM16 is bounded at capture (1.92 MB). Never
        // block the microphone while the decoder is finishing a phrase.
        val samples = Channel<ByteArray>(Channel.UNLIMITED)
        val previewActive = AtomicBoolean(true)
        val receivedBytes = AtomicInteger()
        val singleWord = review != null
        val collect = reviewBeforeCommit && !singleWord
        val text =
            scope.async(Dispatchers.IO) {
                try {
                    var choices = emptyList<VoiceReview.Choice>()
                    val alternatives: ((String) -> Unit)? = if (collect) ({ choices = parseChoices(it) }) else null
                    val result =
                        host
                            .transcribeOnDevice(
                                id,
                                singleWord,
                                samples.receiveAsFlow(),
                                previewActive::get,
                                receivedBytes::get,
                                alternatives,
                            ) { words ->
                                withContext(Dispatchers.Main.immediate) {
                                    val current = local ?: return@withContext
                                    if (current.audio === samples && isRecording() && current.draft != words) {
                                        current.draft = words
                                        onPreviewChanged()
                                    }
                                }
                            }?.trim() ?: return@async null
                    val draft =
                        if (collect &&
                            result.isNotEmpty()
                        ) {
                            VoiceReview(result, choices, host.spacesEnglish(id))
                        } else {
                            null
                        }
                    Transcript(result, draft)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    null
                }
            }
        local = LocalTake(samples, text, previewActive, receivedBytes)
        // Until release the audio channel is open. A recognizer that already
        // returned cannot consume any more audio, even on a hands-free take.
        text.invokeOnCompletion { cause ->
            if (cause == null && previewActive.get()) {
                scope.launch {
                    if (local?.audio === samples) failLiveTake(context.getString(R.string.ime_voice_model_failed))
                }
            }
        }
    }

    // After release stopRecording owns the outcome. A late failure from a
    // discarded take must never stop a microphone that has since reopened.
    private fun failLiveTake(message: String) {
        if (!isOpening() && !isRecording()) return
        dropTake()
        finishWith(message)
    }

    internal fun abandonHold() {
        if (state == State.IDLE || state == State.UNDOABLE || state == State.REVIEWING) releaseLocal()
    }

    private fun parseChoices(json: String): List<VoiceReview.Choice> =
        try {
            val entries = JSONArray(json)
            List(entries.length()) { index ->
                val entry = entries.getJSONObject(index)
                VoiceReview.Choice(
                    entry.getInt("start"),
                    entry.getInt("end"),
                    entry.getString("replacement"),
                    secondary = entry.optBoolean("secondary"),
                )
            }
        } catch (_: JSONException) {
            // Missing alternatives must never cost the user the transcript.
            emptyList()
        }

    private fun releaseLocal() {
        local?.previewActive?.set(false)
        local?.text?.cancel()
        local?.audio?.cancel()
        local = null
    }

    fun discard() {
        if (state != State.OPENING && state != State.RECORDING && state != State.TRANSCRIBING) return
        dropTake()
        if (review == null) destination = null
        state = if (review == null) State.IDLE else State.REVIEWING
        onChanged()
    }

    internal fun confirmReview() {
        val draft = review ?: return
        if (state != State.REVIEWING) return
        commit(draft.text)
    }

    internal fun cancelReview() {
        if (review != null) onEditorChanged()
    }

    /** The toolbar offers undo instead of the microphone after a committed result. */
    fun undoAvailable(): Boolean = state == State.UNDOABLE && lastEdit != null && canWrite()

    fun isOpening(): Boolean = state == State.OPENING

    fun isRecording(): Boolean = state == State.RECORDING

    /** The microphone button: start a take, or end the running one and run the script. */
    fun onPressed(onListening: () -> Unit = {}) = onPressed(onListening) { false }

    internal fun onPressed(
        onListening: () -> Unit,
        cancelAtLimit: () -> Boolean,
    ) {
        windowHidden = false
        when (state) {
            State.OPENING -> discard()
            State.RECORDING -> if (addonTake) stopAddonTake() else stopAndRun()
            State.TRANSCRIBING -> if (onDevice()) discard()
            State.IDLE, State.UNDOABLE, State.REVIEWING -> {
                if (state == State.REVIEWING && review?.selectedIndex == null) return
                if (!canWrite()) return
                if (!available()) {
                    onMessage(context.getString(R.string.ime_voice_no_script))
                    return
                }
                if (isComposing()) {
                    onMessage(context.getString(R.string.ime_voice_finish_input))
                    return
                }
                val addon = selectedAddon()
                if (addon != null) {
                    // The extension records and recognizes itself: no microphone take here, and the
                    // permission question belongs to the extension.
                    startAddonTake(addon.id)
                    return
                }
                if (!host.hasMicrophonePermission()) {
                    requestPermissionThenStart()
                    return
                }
                startTake(onListening, cancelAtLimit)
            }
        }
    }

    /** The undo button: takes back exactly the text this controller committed, when it is still there. */
    fun undo() {
        val edit = lastEdit ?: return
        if (!canWrite() || isComposing()) {
            onMessage(context.getString(R.string.ime_voice_undo_unavailable))
            return
        }
        val restored =
            try {
                edit.target.undo(edit.text)
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                false
            }
        // Once the text or caret no longer matches, a later tap could target a different copy.
        lastEdit = null
        state = State.IDLE
        onMessage(context.getString(if (restored) R.string.ime_voice_undone else R.string.ime_voice_undo_unavailable))
        onChanged()
    }

    /** The editor changed: nothing of the old field may be written or taken back any more. */
    fun onEditorChanged() {
        dropTake()
        destination = null
        lastEdit = null
        review = null
        if (state != State.IDLE) state = State.IDLE
        onChanged()
    }

    /**
     * The keyboard window returned: deliver a queued answer. An open request stays open, because the
     * window also returns for a moment while the system dialog is still coming up.
     */
    fun onWindowShown() {
        windowHidden = false
        val result = pendingPermissionResult ?: return
        pendingPermissionResult = null
        // Do not surprise-start a script recording after the keyboard was dismissed and reopened.
        if (result == VoicePermissionResult.GRANTED && !onDevice()) return
        applyPermissionResult(result)
    }

    /** The keyboard window is going away: stop the take and drop the offer, but keep waiting for a permission answer. */
    fun onWindowHidden() {
        windowHidden = true
        onEditorChanged()
    }

    /** The keyboard view is being destroyed. */
    fun dispose() {
        dropTake()
        destination = null
        lastEdit = null
        review = null
        work?.cancel()
        work = null
        permissionRequest?.cancel()
        permissionRequest = null
        pendingPermissionResult = null
    }

    private fun selectedScript(): VoiceScript? =
        scriptId
            ?.takeUnless {
                it.startsWith(ADDON_VOICE_PREFIX)
            }?.let(host::script)

    private fun selectedAddon(): AddonVoiceProvider? =
        scriptId?.takeIf { it.startsWith(ADDON_VOICE_PREFIX) }?.let(host::addonProvider)

    private val addonListener =
        object : AddonVoiceListener {
            override fun onText(
                text: String,
                isFinal: Boolean,
            ) {
                if (!isFinal) return
                if (!addonTake || (state != State.RECORDING && state != State.TRANSCRIBING)) return
                commit(text)
            }

            override fun onFailed(problem: VoiceInputProblem) {
                if (!addonTake || (state != State.RECORDING && state != State.TRANSCRIBING)) return
                addonTake = false
                finishWith(problemMessage(problem))
            }
        }

    private fun bindDestination(): Boolean {
        // Re-dictating a word edits the draft, not the editor selection.
        if (review != null) return true
        destination =
            try {
                captureDestination()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                null
            }
        if (destination == null) {
            releaseLocal()
            onMessage(context.getString(R.string.ime_voice_selection_unavailable))
            return false
        }
        lastEdit = null
        return true
    }

    /** Starts the extension's own flow; the toolbar shows the same recording state as a local take. */
    private fun startAddonTake(providerId: String) {
        if (!bindDestination()) return
        if (state == State.UNDOABLE) state = State.IDLE
        val problem =
            try {
                host.startAddonVoice(providerId, addonListener)
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                VoiceInputProblem.SCRIPT_FAILED
            }
        if (problem != null) {
            finishWith(problemMessage(problem))
            return
        }
        addonTake = true
        state = State.RECORDING
        onMessage(context.getString(R.string.ime_voice_recording))
        onChanged()
    }

    private fun stopAddonTake() {
        state = State.TRANSCRIBING
        onMessage(context.getString(R.string.ime_voice_transcribing))
        onChanged()
        runCatching { host.stopAddonVoice() }
    }

    /**
     * Asks the host for the microphone and delivers the answer even if the permission dialog
     * temporarily hid the keyboard. The host owns the wait (it bounds it, so a system that silently
     * refuses the activity cannot leave this stuck); the outer timeout is only a belt for a host
     * that never answers. A press while a request is still open means its dialog was left unanswered,
     * so the new request replaces it.
     */
    private fun requestPermissionThenStart() {
        permissionRequest?.cancel()
        pendingPermissionResult = null
        permissionRequest =
            scope.launch {
                val result =
                    try {
                        // Without an answer there is nothing to say, least of all this much later.
                        withTimeoutOrNull(PERMISSION_WAIT_MS) { host.requestMicrophonePermission() }
                            ?: return@launch
                    } catch (error: Throwable) {
                        if (error is CancellationException) throw error
                        VoicePermissionResult.DENIED
                    }
                if (windowHidden) {
                    // When BLOCKED, MicrophonePermissionActivity opens settings directly; only
                    // queue answers meant for the keyboard when it returns.
                    if (result != VoicePermissionResult.BLOCKED) pendingPermissionResult = result
                    return@launch
                }
                applyPermissionResult(result)
            }
    }

    private fun applyPermissionResult(result: VoicePermissionResult) {
        // The editor may have changed while the dialog was up: then nothing starts.
        if (!canWrite() || isComposing()) return
        if (state != State.IDLE && state != State.UNDOABLE && state != State.REVIEWING) return
        when (result) {
            VoicePermissionResult.GRANTED ->
                if (onDevice()) {
                    // The finger left the button while answering the dialog; wait for the next hold.
                    onMessage(context.getString(R.string.ime_voice_tap_hint))
                } else {
                    startTake()
                }
            VoicePermissionResult.BLOCKED,
            VoicePermissionResult.DENIED,
            ->
                if (!host.hasMicrophonePermission()) {
                    onMessage(context.getString(R.string.ime_voice_permission_needed))
                }
        }
    }

    private fun startTake(
        onListening: () -> Unit = {},
        cancelAtLimit: () -> Boolean = { false },
    ) {
        if (!bindDestination()) return
        // Accessibility actions can start a recording without a touch-down.
        if (onDevice()) prepareHold()
        state = State.OPENING
        onChanged()
        work =
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                val stream = local
                // Opening the model may have failed before the hold was confirmed.
                if (stream?.text?.isCompleted == true) {
                    finishWith(context.getString(R.string.ime_voice_model_failed))
                    return@launch
                }
                val problem =
                    try {
                        if (stream == null) {
                            host.startRecording()
                        } else {
                            host.startRecording(stream::accept)
                        }
                    } catch (error: Exception) {
                        if (error is CancellationException) throw error
                        VoiceInputProblem.RECORDING_FAILED
                    }
                ensureActive()
                if (problem != null) {
                    finishWith(problemMessage(problem))
                    return@launch
                }
                val take = coroutineContext.job
                val failed =
                    host.monitorRecording { reason ->
                        scope.launch {
                            if (work === take) failLiveTake(problemMessage(reason))
                        }
                    }
                if (failed != null) {
                    failLiveTake(problemMessage(failed))
                    return@launch
                }
                if (stream != null && !stream.awaitInput()) {
                    host.cancelRecording()
                    finishWith(problemMessage(VoiceInputProblem.RECORDING_FAILED))
                    return@launch
                }
                if (!canWrite() || isComposing()) {
                    discard()
                    return@launch
                }
                state = State.RECORDING
                onListening()
                val message =
                    when {
                        !onDevice() -> R.string.ime_voice_recording
                        review != null -> R.string.ime_voice_replace_hold
                        reviewBeforeCommit -> R.string.ime_voice_review_hold
                        else -> R.string.ime_voice_hold
                    }
                onMessage(context.getString(message))
                scheduleAutoStop(cancelAtLimit)
                onChanged()
            }
    }

    /**
     * The recorder stops a take by itself at the host's cap. This collects it on the same path as a
     * second press, so the toolbar never stays on "recording" and the text still lands.
     */
    private fun scheduleAutoStop(cancelAtLimit: () -> Boolean) {
        autoStop?.cancel()
        autoStop =
            scope.launch {
                delay(host.maxTakeMillis + AUTO_STOP_SLACK_MS)
                if (state != State.RECORDING) return@launch
                // The recording limit can arrive while the finger is still in the cancel zone.
                if (cancelAtLimit()) discard() else stopAndRun()
            }
    }

    private fun stopAndRun() {
        // Finish owns the last packet. A speculative pass must yield even
        // while AudioRecord is flushing and the main job is still active.
        local?.previewActive?.set(false)
        val device = scriptId?.takeIf(host::isOnDevice)
        val script = if (device == null) selectedScript() else null
        if (device == null && script == null) {
            finishWith(context.getString(R.string.ime_voice_no_script))
            runCatching { host.cancelRecording() }
            return
        }
        autoStop?.cancel()
        autoStop = null
        state = State.TRANSCRIBING
        val message = if (device == null) R.string.ime_voice_transcribing else R.string.ime_voice_cancel_recognition
        onMessage(context.getString(message))
        onChanged()
        work =
            scope.launch {
                try {
                    val recording = host.stopRecording()
                    ensureActive()
                    if (recording is VoiceRecordingResult.Failed) {
                        finishWith(problemMessage(recording.problem))
                        return@launch
                    }
                    if (recording == VoiceRecordingResult.Streamed) {
                        val pending = requireNotNull(local)
                        pending.audio.close()
                        val text = pending.text.await()
                        ensureActive()
                        local = null
                        if (text == null) {
                            finishWith(context.getString(R.string.ime_voice_model_failed))
                        } else {
                            receive(text)
                        }
                        return@launch
                    }
                    val take = recording as VoiceRecordingResult.Recorded
                    val result = host.runAudio(requireNotNull(script).id, take.wav)
                    ensureActive()
                    if (result is VoiceScriptResult.Failed) {
                        finishWith(scriptFailureMessage(script.name, result))
                        return@launch
                    }
                    commit((result as VoiceScriptResult.Text).text)
                } catch (error: Throwable) {
                    if (error is CancellationException) throw error
                    // A slow recorder or script can still fail after switching editors.
                    // Its exception must not close the next take's microphone stream.
                    ensureActive()
                    // The registry may be missing or its process may have died; the user still gets copy.
                    finishWith(context.getString(R.string.ime_voice_failed))
                }
            }
    }

    private fun receive(result: Transcript) {
        val current = review
        when {
            result.text.isEmpty() -> finishWith(context.getString(R.string.ime_voice_nothing_heard))
            !canWrite() || isComposing() -> onEditorChanged()
            current != null -> {
                current.replaceSelected(result.text)
                state = State.REVIEWING
                onChanged()
            }
            result.review != null -> {
                review = result.review
                state = State.REVIEWING
                onChanged()
            }
            else -> commit(result.text)
        }
    }

    /** Commits once and keeps the undo offer in the same editor. */
    private fun commit(text: String) {
        val target = destination ?: return
        if (pendingInsert?.isActive == true) return
        addonTake = false
        val value = if (review == null) text.trim() else text
        if (value.isBlank()) {
            finishWith(context.getString(R.string.ime_voice_nothing_heard))
            return
        }
        if (!canWrite() || isComposing()) {
            finishWith(context.getString(R.string.ime_voice_finish_input))
            return
        }
        // Most editors can verify the range synchronously. Only a missing live
        // position needs to keep the draft locked while we await the editor.
        val check = scope.launch(start = CoroutineStart.UNDISPATCHED) { insertAt(target, value) }
        if (check.isActive) {
            pendingInsert = check
            state = State.TRANSCRIBING
            onChanged()
        }
    }

    private suspend fun insertAt(
        target: Destination,
        value: String,
    ) {
        val inserted =
            try {
                val valid = target.valid()
                if (destination !== target) return
                if (!valid || !canWrite() || isComposing()) {
                    review = null
                    finishWith(context.getString(R.string.ime_voice_selection_changed))
                    return
                }
                insert(value)
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                false
            }
        if (!inserted) {
            finishWith(context.getString(R.string.ime_voice_failed))
            return
        }
        destination = null
        lastEdit = Undo(value, target)
        review = null
        state = State.UNDOABLE
        onChanged()
    }

    private fun finishWith(message: String) {
        releaseLocal()
        if (review == null) destination = null
        addonTake = false
        state = if (review == null) State.IDLE else State.REVIEWING
        onMessage(message)
        onChanged()
    }

    /** Ends whatever is running and throws the take away: an editor/window change cancels it all. */
    private fun dropTake() {
        releaseLocal()
        pendingInsert?.cancel()
        pendingInsert = null
        work?.cancel()
        work = null
        autoStop?.cancel()
        autoStop = null
        if (state == State.OPENING || state == State.RECORDING || state == State.TRANSCRIBING) {
            runCatching { if (addonTake) host.cancelAddonVoice() else host.cancelRecording() }
        }
        addonTake = false
    }

    /** A voice script's failure in the words the tool panel uses: the script's own message under
     *  its name, fixed wording for the reasons the runtime classifies, the generic line otherwise. */
    private fun scriptFailureMessage(
        name: String,
        failure: VoiceScriptResult.Failed,
    ): String {
        val reason =
            when (failure.code) {
                "script" ->
                    failure.detail?.trim()?.takeIf { it.isNotEmpty() }?.let { words ->
                        if (failure.line >
                            0
                        ) {
                            context.getString(R.string.ime_tool_error_at_line, words, failure.line)
                        } else {
                            words
                        }
                    }
                "timeout" -> context.getString(R.string.ime_tool_error_timeout)
                "outOfMemory" -> context.getString(R.string.ime_tool_error_out_of_memory)
                "addressNotAllowed" -> context.getString(R.string.ime_tool_error_address)
                "networkFailure" -> context.getString(R.string.ime_tool_error_network)
                else -> null
            } ?: return problemMessage(failure.problem)
        return context.getString(R.string.ime_tool_panel_error_with_tool, name, reason)
    }

    private fun problemMessage(problem: VoiceInputProblem): String =
        context.getString(
            when (problem) {
                VoiceInputProblem.NO_PERMISSION -> R.string.ime_voice_permission_needed
                VoiceInputProblem.NO_MICROPHONE -> R.string.ime_voice_no_microphone
                VoiceInputProblem.DEVICE_BUSY -> R.string.ime_voice_device_busy
                VoiceInputProblem.RECORDING_FAILED -> R.string.ime_voice_failed
                VoiceInputProblem.SCRIPT_FAILED -> R.string.ime_voice_script_failed
            },
        )
}
