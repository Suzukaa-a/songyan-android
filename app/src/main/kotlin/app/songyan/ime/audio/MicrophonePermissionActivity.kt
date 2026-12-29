package app.songyan.ime.audio

import android.Manifest
import android.os.Bundle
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
    private var requestLaunched = false
    private var rationaleBeforeRequest = false
    private var lostWindowFocus = false

    private val requestMicrophone =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            val granted = results[Manifest.permission.RECORD_AUDIO]
            val rationaleAfter =
                ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.RECORD_AUDIO)
            val outcome =
                MicrophonePermission.classifyOutcome(
                    granted = granted,
                    rationaleBefore = rationaleBeforeRequest,
                    rationaleAfter = rationaleAfter,
                    lostWindowFocus = lostWindowFocus,
                )
            finishWith(outcome)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (MicrophonePermission.isGranted(this)) {
            finishWith(MicrophonePermission.Outcome.GRANTED)
            return
        }
        if (savedInstanceState != null) {
            requestLaunched = savedInstanceState.getBoolean(STATE_REQUEST_LAUNCHED, false)
            rationaleBeforeRequest = savedInstanceState.getBoolean(STATE_RATIONALE_BEFORE, false)
            lostWindowFocus = savedInstanceState.getBoolean(STATE_LOST_WINDOW_FOCUS, false)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            if (!requestLaunched && !isFinishing) {
                requestLaunched = true
                rationaleBeforeRequest =
                    ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.RECORD_AUDIO)
                requestMicrophone.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
            }
        } else if (requestLaunched) {
            lostWindowFocus = true
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_REQUEST_LAUNCHED, requestLaunched)
        outState.putBoolean(STATE_RATIONALE_BEFORE, rationaleBeforeRequest)
        outState.putBoolean(STATE_LOST_WINDOW_FOCUS, lostWindowFocus)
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
        const val STATE_REQUEST_LAUNCHED = "request_launched"
        const val STATE_RATIONALE_BEFORE = "rationale_before_request"
        const val STATE_LOST_WINDOW_FOCUS = "lost_window_focus"
    }
}
