package app.songyan.ime.content

import app.songyan.ime.settings.state.TransferProgress
import app.songyan.ime.settings.state.VoiceDownloadException
import app.songyan.ime.settings.state.VoiceModelDownloadState
import app.songyan.ime.voice.VoiceModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceModelDownloadCoordinatorTest {
    private val model = VoiceModel(hasPolish = true)

    @Test
    fun retainsBackgroundFailureAfterCallerLeavesUntilRetryOrDismiss() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val gatewayScope = CoroutineScope(SupervisorJob() + dispatcher)
            var current = CompletableDeferred<VoiceModel>()
            var installedCount = 0
            val coordinator =
                VoiceModelDownloadCoordinator(
                    scope = gatewayScope,
                    execute = { onProgress ->
                        onProgress(TransferProgress(100, 694))
                        current.await()
                    },
                    onCancel = { current.cancel() },
                )

            val screenJob =
                launch(dispatcher) {
                    coordinator.download(onInstalled = { installedCount++ })
                }
            advanceUntilIdle()
            assertEquals(VoiceModelDownloadState.Running(TransferProgress(100, 694)), coordinator.state.value)
            assertTrue(coordinator.running)

            // User leaves VoiceInputScreen: screen coroutine is cancelled, download keeps running.
            screenJob.cancel()
            advanceUntilIdle()
            assertTrue(coordinator.running)

            // Download fails in the background.
            current.completeExceptionally(VoiceDownloadException("Network lost"))
            advanceUntilIdle()
            assertFalse(coordinator.running)
            assertEquals(
                VoiceModelDownloadState.Failed(reason = "Network lost", retryable = true),
                coordinator.state.value,
            )

            // Retry clears the failure and starts a fresh download using the remembered onInstalled.
            current = CompletableDeferred()
            coordinator.retry()
            advanceUntilIdle()
            assertEquals(VoiceModelDownloadState.Running(TransferProgress(100, 694)), coordinator.state.value)

            current.complete(model)
            advanceUntilIdle()
            assertEquals(VoiceModelDownloadState.Succeeded(model), coordinator.state.value)
            assertEquals(1, installedCount)

            // Dismiss resets terminal state to Idle.
            coordinator.dismiss()
            assertEquals(VoiceModelDownloadState.Idle, coordinator.state.value)
        }

    @Test
    fun manualCancellationTransitionsCleanlyToIdleWithoutError() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val gatewayScope = CoroutineScope(SupervisorJob() + dispatcher)
            val current = CompletableDeferred<VoiceModel>()
            val coordinator =
                VoiceModelDownloadCoordinator(
                    scope = gatewayScope,
                    execute = { current.await() },
                    onCancel = { current.cancel(CancellationException("cancelled")) },
                )

            var caughtCancel = false
            val job =
                launch(dispatcher) {
                    try {
                        coordinator.download(onInstalled = {})
                    } catch (_: CancellationException) {
                        caughtCancel = true
                    }
                }
            advanceUntilIdle()
            assertTrue(coordinator.running)

            coordinator.cancel()
            advanceUntilIdle()
            assertTrue(caughtCancel)
            assertFalse(coordinator.running)
            assertEquals(VoiceModelDownloadState.Idle, coordinator.state.value)
            job.cancel()
        }

    @Test
    fun dismissClearsFailureStateAndIgnoresRunningState() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val gatewayScope = CoroutineScope(SupervisorJob() + dispatcher)
            val current = CompletableDeferred<VoiceModel>()
            val coordinator =
                VoiceModelDownloadCoordinator(
                    scope = gatewayScope,
                    execute = { current.await() },
                    onCancel = { current.cancel() },
                )

            val job =
                launch(dispatcher) {
                    runCatching { coordinator.download(onInstalled = {}) }
                }
            advanceUntilIdle()

            // Dismiss while running does not wipe active state.
            coordinator.dismiss()
            assertTrue(coordinator.state.value is VoiceModelDownloadState.Running)

            current.completeExceptionally(VoiceDownloadException("Low storage"))
            advanceUntilIdle()
            assertEquals(
                VoiceModelDownloadState.Failed(reason = "Low storage", retryable = true),
                coordinator.state.value,
            )

            coordinator.dismiss()
            assertEquals(VoiceModelDownloadState.Idle, coordinator.state.value)
            job.cancel()
        }
}
