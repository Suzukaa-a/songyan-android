package app.songyan.ime.content

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class ClipboardHistoryRecorderTest {
    private fun observation(
        available: Boolean = true,
        textMimeType: Boolean = true,
        sensitive: Boolean = false,
        timestamp: Long = 100L,
    ) = ClipboardObservation(
        available = available,
        textMimeType = textMimeType,
        sensitive = sensitive,
        timestamp = timestamp,
    )

    @Test
    fun catchUpAndOnPrimaryClipChangedSkipDiskReadsForRejectedEvents() =
        runTest(UnconfinedTestDispatcher()) {
            var currentObservation: ClipboardObservation? = observation(timestamp = 1L)
            var historyEnabledChecks = 0
            var textReads = 0
            val recordedTexts = mutableListOf<String>()
            var handledLoads = 0

            val recorder =
                ClipboardHistoryRecorder(
                    scope = this,
                    observeClipboard = { currentObservation },
                    readClipboardText = {
                        textReads++
                        "clip"
                    },
                    loadHandledTimestamp = {
                        handledLoads++
                        42L
                    },
                    saveHandledTimestamp = {},
                    isHistoryEnabled = {
                        historyEnabledChecks++
                        true
                    },
                    recordCapturedText = { text ->
                        recordedTexts.add(text)
                        true
                    },
                )
            recorder.start()

            // NOT_ALLOWED: captureAllowed is false by default.
            recorder.catchUp()
            recorder.onPrimaryClipChanged()
            assertEquals(0, historyEnabledChecks)
            assertEquals(0, textReads)
            assertEquals(1, handledLoads)

            // Allow capture, then test UNAVAILABLE, SENSITIVE, NOT_TEXT, and ALREADY_HANDLED.
            recorder.setCaptureAllowed(true)

            currentObservation = observation(available = false, timestamp = 2L)
            recorder.catchUp()
            recorder.onPrimaryClipChanged()

            currentObservation = observation(sensitive = true, timestamp = 3L)
            recorder.catchUp()
            recorder.onPrimaryClipChanged()

            currentObservation = observation(textMimeType = false, timestamp = 4L)
            recorder.catchUp()
            recorder.onPrimaryClipChanged()

            currentObservation = observation(timestamp = 42L)
            recorder.catchUp()
            recorder.onPrimaryClipChanged()

            assertEquals(0, historyEnabledChecks)
            assertEquals(0, textReads)
            assertEquals(emptyList<String>(), recordedTexts)
            assertEquals(1, handledLoads)
        }

    @Test
    fun disabledHistoryNeverReadsClipboardTextOrPerformsFullRepositoryRefresh() =
        runTest(UnconfinedTestDispatcher()) {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val repository = QuickContentRepository(Files.createTempDirectory("recorder-disabled").toFile(), dispatcher)
            var textReads = 0

            val recorder =
                ClipboardHistoryRecorder(
                    scope = this,
                    observeClipboard = { observation(timestamp = 7L) },
                    readClipboardText = {
                        textReads++
                        "secret"
                    },
                    loadHandledTimestamp = { ClipboardCapturePolicy.NO_TIMESTAMP },
                    saveHandledTimestamp = {},
                    isHistoryEnabled = { repository.readClipboardEnabled() },
                    recordCapturedText = { text -> repository.recordCapturedClipboardText(text) },
                )
            recorder.start()
            recorder.setCaptureAllowed(true)

            recorder.catchUp()
            recorder.onPrimaryClipChanged()

            assertEquals(0, repository.fullReadCount)
            assertEquals(0, textReads)
            assertEquals(emptyList<String>(), repository.state.value.clipboard)
        }

    @Test
    fun enabledNewClipIsCapturedOnceWithoutFullRefreshAndSubsequentCatchUpIsSkipped() =
        runTest(UnconfinedTestDispatcher()) {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val repository = QuickContentRepository(Files.createTempDirectory("recorder-enabled").toFile(), dispatcher)
            repository.setClipboardEnabled(true)
            val readsBefore = repository.fullReadCount

            var currentObservation = observation(timestamp = 55L)
            var currentText = "copied text"
            var textReads = 0
            var enabledChecks = 0
            var savedTimestamp = ClipboardCapturePolicy.NO_TIMESTAMP

            val recorder =
                ClipboardHistoryRecorder(
                    scope = this,
                    observeClipboard = { currentObservation },
                    readClipboardText = {
                        textReads++
                        currentText
                    },
                    loadHandledTimestamp = { ClipboardCapturePolicy.NO_TIMESTAMP },
                    saveHandledTimestamp = { savedTimestamp = it },
                    isHistoryEnabled = {
                        enabledChecks++
                        repository.readClipboardEnabled()
                    },
                    recordCapturedText = { text -> repository.recordCapturedClipboardText(text) },
                )
            recorder.start()
            recorder.setCaptureAllowed(true)

            recorder.onPrimaryClipChanged()
            assertEquals(1, enabledChecks)
            assertEquals(1, textReads)
            assertEquals(55L, savedTimestamp)
            assertEquals(listOf("copied text"), repository.state.value.clipboard)
            assertEquals(readsBefore, repository.fullReadCount)

            // Repeated catchUp for the same clip timestamp performs zero disk/enabled checks.
            recorder.catchUp()
            recorder.onPrimaryClipChanged()
            assertEquals(1, enabledChecks)
            assertEquals(1, textReads)
            assertEquals(readsBefore, repository.fullReadCount)
        }
}
