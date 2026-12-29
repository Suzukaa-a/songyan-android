package app.songyan.ime.audio

import android.Manifest
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import app.songyan.ime.SongyanSettingsActivity
import app.songyan.ime.keyboard.support.SettingsTarget

/**
 * Asks for RECORD_AUDIO over the keyboard and disappears.
 *
 * An `InputMethodService` cannot request a runtime permission itself, so it starts this activity
 * through [MicrophonePermission.requestIntent]. The activity has no content and a translucent
 * theme, so the keyboard stays visible below it; it asks the system (or only checks when the
 * permission is already there) and finishes in the same pass, publishing the answer to
 * [MicrophonePermission] for the service that launched it. When Android denies without showing a
 * dialog (permanently refused), this activity opens voice input settings directly so the fallback
 * still works even if the keyboard window was hidden while the request was active.
 */
class MicrophonePermissionActivity : ComponentActivity() {
    private var rationaleBeforeRequest = false
    private var requestedAtMs = 0L

    private val requestMicrophone =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            val granted = results[Manifest.permission.RECORD_AUDIO]
            val rationaleAfter =
                ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.RECORD_AUDIO)
            val elapsedMs = if (requestedAtMs > 0L) SystemClock.elapsedRealtime() - requestedAtMs else -1L
            val outcome =
                MicrophonePermission.classifyOutcome(
                    granted = granted,
                    rationaleBefore = rationaleBeforeRequest,
                    rationaleAfter = rationaleAfter,
                    elapsedMs = elapsedMs,
                )
            finishWith(outcome)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (MicrophonePermission.isGranted(this)) {
            finishWith(MicrophonePermission.Outcome.GRANTED)
            return
        }
        if (savedInstanceState == null) {
            rationaleBeforeRequest =
                ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.RECORD_AUDIO)
            requestedAtMs = SystemClock.elapsedRealtime()
            requestMicrophone.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
        } else {
            rationaleBeforeRequest = savedInstanceState.getBoolean(STATE_RATIONALE_BEFORE, false)
            requestedAtMs = savedInstanceState.getLong(STATE_REQUESTED_AT_MS, 0L)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_RATIONALE_BEFORE, rationaleBeforeRequest)
        outState.putLong(STATE_REQUESTED_AT_MS, requestedAtMs)
    }

    /** The activity result is for anyone launching this for the answer; the flow is for the service. */
    private fun finishWith(outcome: MicrophonePermission.Outcome) {
        if (outcome == MicrophonePermission.Outcome.BLOCKED) {
            startActivity(SongyanSettingsActivity.intent(this, SettingsTarget.VOICE_INPUT))
        }
        setResult(if (outcome == MicrophonePermission.Outcome.GRANTED) RESULT_OK else RESULT_CANCELED)
        MicrophonePermission.publish(outcome)
        finish()
    }

    private companion object {
        const val STATE_RATIONALE_BEFORE = "rationale_before_request"
        const val STATE_REQUESTED_AT_MS = "requested_at_ms"
    }
}
