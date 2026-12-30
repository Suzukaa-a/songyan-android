package app.songyan.ime.audio

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * RECORD_AUDIO as voice input needs it.
 *
 * The keyboard checks [isGranted] before every take. A service cannot ask for a runtime permission
 * itself, so a refusal starts [requestIntent]: the transparent [MicrophonePermissionActivity] shows
 * the system request over the keyboard, finishes at once, and publishes the answer here, where the
 * input method observes it without an activity result.
 */
object MicrophonePermission {
    /** What the user answered. */
    enum class Outcome {
        /** The user allowed the microphone, or it was already allowed. */
        GRANTED,

        /** The user refused the system permission dialog. */
        DENIED,

        /** Android denied the request without showing a system dialog (permanently denied). */
        BLOCKED,
    }

    private const val PREFERENCES = "microphone_permission"
    private const val KEY_REFUSED = "refused"

    private val latest = MutableStateFlow<Outcome?>(null)

    /** The answer to the last request in this process; null until the first request finished. */
    val latestOutcome: StateFlow<Outcome?> = latest.asStateFlow()

    /** Forgets the previous answer, so [awaitOutcome] waits for the request that is about to start. */
    internal fun forgetPreviousOutcome() {
        latest.value = null
    }

    /**
     * Waits for the next answer for at most [timeoutMs]; null means the request never produced one
     * (the system refused to show the dialog, or the user left it). The caller must call
     * [forgetPreviousOutcome] before starting the request, or an old answer is returned at once.
     */
    suspend fun awaitOutcome(timeoutMs: Long): Outcome? =
        withTimeoutOrNull(timeoutMs) { latest.filterNotNull().first() }

    fun isGranted(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * The intent that starts [MicrophonePermissionActivity]. NEW_TASK because the input method is a
     * service; the translucent activity still shows above the keyboard's task and finishes at once.
     * CLEAR_TASK because leaving with Home ends the activity but not the system dialog above it: brought
     * back, that dialog would have nobody to give its answer to.
     */
    fun requestIntent(context: Context): Intent =
        Intent(context, MicrophonePermissionActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)

    /**
     * Android never says that it answered without a dialog, and backing out of the first dialog gives the
     * same result: refused, with no rationale before or after. Window focus does not tell them apart
     * either, because the system's activity takes it even when it shows nothing. So the first such
     * answer counts as a plain refusal and only a repeated one, [refusedBefore], as [Outcome.BLOCKED].
     * A missing answer ([granted] is null) is an interrupted request.
     */
    internal fun classifyOutcome(
        granted: Boolean?,
        rationaleBefore: Boolean,
        rationaleAfter: Boolean,
        refusedBefore: Boolean,
    ): Outcome =
        when {
            granted == true -> Outcome.GRANTED
            granted == false && !rationaleBefore && !rationaleAfter && refusedBefore -> Outcome.BLOCKED
            else -> Outcome.DENIED
        }

    /** Remembers whether the last answer was a refusal and returns what was remembered. Reads the disk. */
    internal fun recordAnswer(
        context: Context,
        granted: Boolean?,
    ): Boolean {
        val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val before = preferences.getBoolean(KEY_REFUSED, false)
        if (granted != null) preferences.edit { putBoolean(KEY_REFUSED, !granted) }
        return before
    }

    internal fun publish(outcome: Outcome) {
        latest.value = outcome
    }
}
