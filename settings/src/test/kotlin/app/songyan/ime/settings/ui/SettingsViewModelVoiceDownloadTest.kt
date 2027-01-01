package app.songyan.ime.settings.ui

import android.app.Application
import app.songyan.ime.settings.state.ImeStatus
import app.songyan.ime.settings.state.ImeStatusSource
import app.songyan.ime.settings.state.InMemorySettingsPreferences
import app.songyan.ime.settings.state.SettingsAppState
import app.songyan.ime.settings.state.SettingsAppStateSource
import app.songyan.ime.settings.state.TransferProgress
import app.songyan.ime.settings.state.VoiceModelDownloadGateway
import app.songyan.ime.settings.state.VoiceModelDownloadState
import app.songyan.ime.voice.VoiceModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelVoiceDownloadTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun exposesVoiceDownloadStateAndDelegatesCancelRetryAndDismiss() =
        runTest(dispatcher) {
            val gateway = FakeVoiceDownloadGateway()
            val viewModel =
                SettingsViewModel(
                    application = Application(),
                    appStateSource = FakeAppStateSource(),
                    imeStatusSource = ImeStatusSource { ImeStatus(enabled = true, selected = true) },
                    preferences = InMemorySettingsPreferences(),
                    ioDispatcher = dispatcher,
                    voiceDownload = gateway,
                )
            advanceUntilIdle()
            assertEquals(VoiceModelDownloadState.Idle, viewModel.uiState.value.voiceModelDownload)

            val running = VoiceModelDownloadState.Running(TransferProgress(120, 694))
            gateway.emit(running)
            advanceUntilIdle()
            assertEquals(running, viewModel.uiState.value.voiceModelDownload)

            viewModel.cancelVoiceModelDownload()
            advanceUntilIdle()
            assertEquals(1, gateway.cancelCalls)
            assertEquals(VoiceModelDownloadState.Idle, viewModel.uiState.value.voiceModelDownload)

            val failed = VoiceModelDownloadState.Failed(reason = "Network connection lost", retryable = true)
            gateway.emit(failed)
            advanceUntilIdle()
            assertEquals(failed, viewModel.uiState.value.voiceModelDownload)

            viewModel.retryVoiceModelDownload()
            advanceUntilIdle()
            assertEquals(1, gateway.retryCalls)
            assertEquals(VoiceModelDownloadState.Running(null), viewModel.uiState.value.voiceModelDownload)

            gateway.emit(failed)
            advanceUntilIdle()
            viewModel.dismissVoiceModelDownload()
            advanceUntilIdle()
            assertEquals(1, gateway.dismissCalls)
            assertEquals(VoiceModelDownloadState.Idle, viewModel.uiState.value.voiceModelDownload)
        }

    private class FakeAppStateSource : SettingsAppStateSource {
        private val mutable = MutableStateFlow(SettingsAppState(sourcesLoaded = true))
        override val state: StateFlow<SettingsAppState> = mutable.asStateFlow()

        override fun refresh() = Unit
    }

    private class FakeVoiceDownloadGateway : VoiceModelDownloadGateway {
        private val mutable = MutableStateFlow<VoiceModelDownloadState>(VoiceModelDownloadState.Idle)
        override val state: StateFlow<VoiceModelDownloadState> = mutable.asStateFlow()

        var cancelCalls = 0
        var retryCalls = 0
        var dismissCalls = 0

        fun emit(next: VoiceModelDownloadState) {
            mutable.value = next
        }

        override suspend fun download(
            onInstalled: suspend (VoiceModel) -> Unit,
            onProgress: (TransferProgress) -> Unit,
        ): VoiceModel = VoiceModel(hasPolish = true)

        override fun cancel() {
            cancelCalls++
            mutable.value = VoiceModelDownloadState.Idle
        }

        override fun retry() {
            retryCalls++
            mutable.value = VoiceModelDownloadState.Running(null)
        }

        override fun dismiss() {
            dismissCalls++
            mutable.value = VoiceModelDownloadState.Idle
        }
    }
}
