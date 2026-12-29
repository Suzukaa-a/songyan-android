package app.songyan.ime.ime.voice

import android.view.MotionEvent
import app.songyan.ime.ime.R
import app.songyan.ime.ime.ToolbarView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceButtonTest {
    private val strings =
        mapOf(
            R.string.ime_voice_tap_hint to "Hold to speak, or slide up to lock",
            R.string.ime_voice_prepare_gestures to "Slide down to cancel or up to lock",
            R.string.ime_voice_hold to "Release to insert. Slide down to cancel or up to lock.",
            R.string.ime_voice_locked to "Tap to finish or slide down to cancel.",
            R.string.ime_voice_permission_needed to "Microphone permission needed",
            R.string.ime_voice_release_cancel to "Release to cancel",
            R.string.ime_voice_release_lock to "Release to lock recording",
        )

    private class FakeSurface(
        private val strings: Map<Int, String>,
    ) : VoiceButtonSurface {
        override var voiceDraft: String? = null
        override var voiceStatus: String? = null
        override val density: Float = 1f
        override val touchSlop: Int = 8
        override val left: Int = 0
        var feedbackCount: Int = 0
        var invalidations: Int = 0

        override fun string(resId: Int): String = strings[resId] ?: "res:$resId"

        override fun onPressFeedback() {
            feedbackCount += 1
        }

        override fun locationOnScreen(out: IntArray) {
            out[0] = 0
            out[1] = 0
        }

        override fun invalidate() {
            invalidations += 1
        }
    }

    private class FakeHost(
        var permission: Boolean = true,
        var permissionResult: VoicePermissionResult = VoicePermissionResult.GRANTED,
        var permissionDeferred: CompletableDeferred<VoicePermissionResult>? = null,
    ) : VoiceInputHost {
        var permissionRequests = 0
        var starts = 0
        var recording = false

        override fun script(id: String): VoiceScript? = null

        override fun isOnDevice(id: String): Boolean = id == "device"

        override suspend fun transcribeOnDevice(
            id: String,
            singleWord: Boolean,
            audio: Flow<ByteArray>,
            previewActive: () -> Boolean,
            receivedBytes: () -> Int,
            onAlternatives: ((String) -> Unit)?,
            onPreview: suspend (String) -> Unit,
        ): String {
            audio.collect {}
            return "hello"
        }

        override fun hasMicrophonePermission(): Boolean = permission

        override suspend fun requestMicrophonePermission(): VoicePermissionResult {
            permissionRequests += 1
            val result = permissionDeferred?.await() ?: permissionResult
            if (result == VoicePermissionResult.GRANTED) permission = true
            return result
        }

        override suspend fun startRecording(onPcm: ((ByteArray) -> Unit)?): VoiceInputProblem? {
            starts += 1
            recording = true
            onPcm?.invoke(ByteArray(320))
            return null
        }

        override suspend fun stopRecording(): VoiceRecordingResult {
            recording = false
            return VoiceRecordingResult.Streamed
        }

        override fun cancelRecording() {
            recording = false
        }

        override suspend fun runAudio(
            scriptId: String,
            wav: ByteArray,
        ): VoiceScriptResult = VoiceScriptResult.Text("hello")
    }

    private fun TestScope.harness(
        host: FakeHost,
        canWrite: () -> Boolean = { true },
    ): Triple<FakeSurface, VoiceInputController, VoiceButton> {
        val surface = FakeSurface(strings)
        val messages = mutableListOf<String>()
        lateinit var button: VoiceButton
        val controller =
            VoiceInputController(
                scope = backgroundScope,
                host = host,
                canWrite = canWrite,
                isComposing = { false },
                insert = { true },
                captureDestination = { VoiceInputController.Destination(undo = { true }) },
                onChanged = { button.refresh() },
                onMessage = {
                    messages += it
                    button.showHint(it)
                },
                onPreviewChanged = { button.refresh() },
                onPermissionBlocked = {},
                stringOf = { surface.string(it) },
                formatOf = { id, _ -> surface.string(id) },
            )
        button =
            VoiceButton(
                surface = surface,
                scope = backgroundScope,
                voice = controller,
                holdDelay = { 300L },
                settings = { settingsOpened += 1 },
                feedback = {},
                clock = { testScheduler.currentTime },
            )
        controller.configure(enabled = true, scriptId = "device")
        return Triple(surface, controller, button)
    }

    private var settingsOpened = 0

    @Test
    fun quickTapBeforeHoldDurationShowsHoldHintForTwoSeconds() =
        runTest(StandardTestDispatcher()) {
            settingsOpened = 0
            val host = FakeHost(permission = true)
            val (surface, _, button) = harness(host)

            assertTrue(button.beginTouch(0, 10f, 10f, 10f, ToolbarView.Action.VOICE_INPUT))
            advanceTimeBy(100)
            runCurrent()
            assertTrue(button.followTouch(MotionEvent.ACTION_UP, 10f, 10f))
            runCurrent()

            assertEquals("Hold to speak, or slide up to lock", surface.voiceStatus)
            assertEquals(0, host.starts)
            assertFalse(host.recording)

            advanceTimeBy(1_999)
            runCurrent()
            assertEquals("Hold to speak, or slide up to lock", surface.voiceStatus)

            advanceTimeBy(1)
            runCurrent()
            assertNull(surface.voiceStatus)
        }

    @Test
    fun holdingWithoutPermissionPromptsInPlaceAndStartsWhenGranted() =
        runTest(StandardTestDispatcher()) {
            settingsOpened = 0
            val host = FakeHost(permission = false, permissionResult = VoicePermissionResult.GRANTED)
            val (_, controller, button) = harness(host)

            assertTrue(button.beginTouch(0, 10f, 10f, 10f, ToolbarView.Action.VOICE_INPUT))
            advanceTimeBy(300)
            runCurrent()

            assertEquals(1, host.permissionRequests)
            assertEquals(0, settingsOpened)
            assertEquals(1, host.starts)
            assertEquals(VoiceInputController.State.RECORDING, controller.state)
            controller.discard()
        }

    @Test
    fun holdingWithoutPermissionDoesNotOpenSettingsOnNormalDenial() =
        runTest(StandardTestDispatcher()) {
            settingsOpened = 0
            val host = FakeHost(permission = false, permissionResult = VoicePermissionResult.DENIED)
            val (surface, controller, button) = harness(host)

            assertTrue(button.beginTouch(0, 10f, 10f, 10f, ToolbarView.Action.VOICE_INPUT))
            advanceTimeBy(300)
            runCurrent()

            assertEquals(1, host.permissionRequests)
            assertEquals(0, settingsOpened)
            assertEquals(0, host.starts)
            assertEquals(VoiceInputController.State.IDLE, controller.state)
            assertEquals("Microphone permission needed", surface.voiceStatus)
        }

    @Test
    fun holdingWithoutPermissionOpensSettingsOnlyWhenDeniedWithoutDialog() =
        runTest(StandardTestDispatcher()) {
            settingsOpened = 0
            val host = FakeHost(permission = false, permissionResult = VoicePermissionResult.BLOCKED)
            val (_, controller, button) = harness(host)

            assertTrue(button.beginTouch(0, 10f, 10f, 10f, ToolbarView.Action.VOICE_INPUT))
            advanceTimeBy(300)
            runCurrent()

            assertEquals(1, host.permissionRequests)
            assertEquals(1, settingsOpened)
            assertEquals(0, host.starts)
            assertEquals(VoiceInputController.State.IDLE, controller.state)
        }

    @Test
    fun grantingPermissionAfterEditorChangedDoesNotAutoStartRecording() =
        runTest(StandardTestDispatcher()) {
            settingsOpened = 0
            val deferred = CompletableDeferred<VoicePermissionResult>()
            val host = FakeHost(permission = false, permissionDeferred = deferred)
            val (_, controller, button) = harness(host)

            assertTrue(button.beginTouch(0, 10f, 10f, 10f, ToolbarView.Action.VOICE_INPUT))
            advanceTimeBy(300)
            runCurrent()
            assertEquals(1, host.permissionRequests)

            // Active input field changes while the system permission dialog is open.
            controller.onEditorChanged()
            deferred.complete(VoicePermissionResult.GRANTED)
            advanceUntilIdle()

            assertEquals(0, host.starts)
            assertFalse(host.recording)
            assertEquals(VoiceInputController.State.IDLE, controller.state)
        }
}
