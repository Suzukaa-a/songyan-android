package app.songyan.ime.settings.ui

import android.net.Uri
import app.songyan.ime.packages.EngineFeatureReport.Availability
import app.songyan.ime.settings.state.EngineFeaturesGateway
import app.songyan.ime.settings.state.EngineFeaturesSnapshot
import app.songyan.ime.settings.state.FeatureChangeResult
import app.songyan.ime.settings.state.GrammarSelection
import app.songyan.ime.settings.state.LuaComponentInfo
import app.songyan.ime.settings.state.TransferProgress
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class EngineFeaturesViewModelTest {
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
    fun showingAnInputMethodLoadsWhatTheBuildRuns() =
        runTest(dispatcher) {
            val gateway = FakeGateway()
            val viewModel = EngineFeaturesViewModel(gateway)
            viewModel.show("quanpin")
            advanceUntilIdle()
            val state = viewModel.uiState.value
            assertFalse(state.loading)
            assertEquals("quanpin", state.snapshot?.schemaId)
            assertTrue(
                state.snapshot!!
                    .luaComponents
                    .first()
                    .enabled,
            )
        }

    @Test
    fun reopeningTheSameInputMethodReadsOwnershipAfterConfigurationWasAppliedElsewhere() =
        runTest(dispatcher) {
            val gateway = FakeGateway()
            gateway.grammar = Availability.SCHEME
            val viewModel = EngineFeaturesViewModel(gateway)
            viewModel.show("quanpin")
            advanceUntilIdle()
            assertEquals(
                Availability.SCHEME,
                viewModel.uiState.value.snapshot
                    ?.grammar,
            )

            gateway.grammar = Availability.AVAILABLE
            viewModel.show("quanpin")
            advanceUntilIdle()

            assertEquals(
                Availability.AVAILABLE,
                viewModel.uiState.value.snapshot
                    ?.grammar,
            )
        }

    @Test
    fun anEarlierReadCannotReplaceTheOwnershipReadWhenThePageReopens() =
        runTest(dispatcher) {
            val first = CompletableDeferred<EngineFeaturesSnapshot>()
            var waitingForFirst = true
            val gateway =
                object : EngineFeaturesGateway by FakeGateway() {
                    override suspend fun load(schemaId: String): EngineFeaturesSnapshot {
                        if (waitingForFirst) {
                            waitingForFirst = false
                            return first.await()
                        }
                        return EngineFeaturesSnapshot(schemaId = schemaId, grammar = Availability.AVAILABLE)
                    }
                }
            val viewModel = EngineFeaturesViewModel(gateway)
            viewModel.show("quanpin")
            advanceUntilIdle()
            viewModel.show("quanpin")
            advanceUntilIdle()
            first.complete(EngineFeaturesSnapshot(schemaId = "quanpin", grammar = Availability.SCHEME))
            advanceUntilIdle()

            assertEquals(
                Availability.AVAILABLE,
                viewModel.uiState.value.snapshot
                    ?.grammar,
            )
        }

    @Test
    fun aChangeShowsTheRepublishedBuildAfterwards() =
        runTest(dispatcher) {
            val gateway = FakeGateway()
            val viewModel = EngineFeaturesViewModel(gateway)
            viewModel.show("quanpin")
            advanceUntilIdle()
            viewModel.setLuaComponent("lua_translator@date", false)
            advanceUntilIdle()
            assertEquals(listOf("lua lua_translator@date false"), gateway.calls)
            val state = viewModel.uiState.value
            assertFalse(state.saving)
            assertFalse(state.failed)
            val lua = state.snapshot!!.luaComponents.single()
            assertFalse(lua.enabled)
        }

    @Test
    fun aFailedChangeKeepsTheBuildAndSurfacesTheMessageOnce() =
        runTest(dispatcher) {
            val gateway = FakeGateway(result = FeatureChangeResult.Failure("no"))
            val viewModel = EngineFeaturesViewModel(gateway)
            viewModel.show("quanpin")
            advanceUntilIdle()
            viewModel.setLuaComponent("lua_translator@date", false)
            advanceUntilIdle()
            val state = viewModel.uiState.value
            assertTrue(state.failed)
            assertEquals("no", state.failure)
            val lua = state.snapshot!!.luaComponents.single()
            assertTrue("the build did not change", lua.enabled)
            viewModel.consumeFailure()
            assertFalse(viewModel.uiState.value.failed)
            assertNull(viewModel.uiState.value.failure)
        }

    @Test
    fun aSecondChangeWhileOneIsSavingIsDropped() =
        runTest(dispatcher) {
            val gate = CompletableDeferred<Unit>()
            val gateway = FakeGateway(gate = gate)
            val viewModel = EngineFeaturesViewModel(gateway)
            viewModel.show("quanpin")
            advanceUntilIdle()
            viewModel.setLuaComponent("lua_translator@date", false)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.saving)
            viewModel.setGrammar(GrammarSelection.Off)
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf("lua lua_translator@date false"), gateway.calls)
            assertFalse(viewModel.uiState.value.saving)
        }

    @Test
    fun aLinkImportIsCancellableWhileItRunsAndStopsBeingSoAfterwards() =
        runTest(dispatcher) {
            val gate = CompletableDeferred<Unit>()
            val gateway = FakeGateway(gate = gate)
            val viewModel = EngineFeaturesViewModel(gateway)
            viewModel.show("quanpin")
            advanceUntilIdle()
            viewModel.importGrammarModelFromUrl("https://example.com/m.gram")
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.cancellable)
            viewModel.show("quanpin")
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.saving)
            assertTrue(viewModel.uiState.value.cancellable)
            viewModel.cancelDownload()
            assertEquals(1, gateway.cancels)
            gate.complete(Unit)
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.cancellable)
            assertEquals(listOf("download grammar https://example.com/m.gram"), gateway.calls)
        }

    @Test
    fun aFileChangeIsNeverOfferedACancel() =
        runTest(dispatcher) {
            val gate = CompletableDeferred<Unit>()
            val viewModel = EngineFeaturesViewModel(FakeGateway(gate = gate))
            viewModel.show("quanpin")
            advanceUntilIdle()
            viewModel.setLuaComponent("lua_translator@date", false)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.saving)
            assertFalse(viewModel.uiState.value.cancellable)
            gate.complete(Unit)
            advanceUntilIdle()
        }

    @Test
    fun aFailedDownloadKeepsItsReasonAndRetryRunsTheSameLinkAgain() =
        runTest(dispatcher) {
            val gateway = FakeGateway(result = FeatureChangeResult.Failure("No network.", retryable = true))
            val viewModel = EngineFeaturesViewModel(gateway)
            viewModel.show("quanpin")
            advanceUntilIdle()
            viewModel.importNeuralModelFromUrl("https://example.com/m.sylm")
            advanceUntilIdle()
            var state = viewModel.uiState.value
            assertTrue(state.failed && state.retryable)
            assertEquals("No network.", state.failure)
            viewModel.show("quanpin")
            advanceUntilIdle()
            assertEquals("No network.", viewModel.uiState.value.failure)
            assertTrue(viewModel.uiState.value.retryable)

            viewModel.retry()
            advanceUntilIdle()
            assertEquals(
                listOf("download neural https://example.com/m.sylm", "download neural https://example.com/m.sylm"),
                gateway.calls,
            )
            state = viewModel.uiState.value
            assertTrue("the reason is shown again, it does not vanish", state.failed)
        }

    @Test
    fun aFailureThatRetryCannotFixOffersNoRetry() =
        runTest(dispatcher) {
            val gateway = FakeGateway(result = FeatureChangeResult.Failure("Not a model.", retryable = false))
            val viewModel = EngineFeaturesViewModel(gateway)
            viewModel.show("quanpin")
            advanceUntilIdle()
            viewModel.importNeuralModelFromUrl("https://example.com/m.sylm")
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.failed)
            assertFalse(viewModel.uiState.value.retryable)
        }

    @Test
    fun aStoredGrammarModelIsReportedUntilTheNextChangeOrTheCardIsClosed() =
        runTest(dispatcher) {
            val viewModel = EngineFeaturesViewModel(FakeGateway())
            viewModel.show("quanpin")
            advanceUntilIdle()
            viewModel.importGrammarModelFromUrl("https://example.com/m.gram")
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.grammarModelImported)

            viewModel.setLuaComponent("lua_translator@date", false)
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.grammarModelImported)

            viewModel.importGrammarModelFromUrl("https://example.com/n.gram")
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.grammarModelImported)
            viewModel.consumeGrammarModelImported()
            assertFalse(viewModel.uiState.value.grammarModelImported)
        }

    @Test
    fun aGrammarModelThatFailedToStoreIsNotReportedAsImported() =
        runTest(dispatcher) {
            val viewModel = EngineFeaturesViewModel(FakeGateway(result = FeatureChangeResult.Failure("no")))
            viewModel.importGrammarModelFromUrl("https://example.com/m.gram")
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.grammarModelImported)
            assertTrue(viewModel.uiState.value.failed)
        }

    @Test
    fun otherFeatureFilesAreNeverReportedAsAGrammarModel() =
        runTest(dispatcher) {
            val viewModel = EngineFeaturesViewModel(FakeGateway())
            viewModel.show("quanpin")
            advanceUntilIdle()
            viewModel.importNeuralModelFromUrl("https://example.com/m.sylm")
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.grammarModelImported)
        }

    @Test
    fun applyingCurrentModelsToAllSendsOneBatchUpdate() =
        runTest(dispatcher) {
            val gateway = FakeGateway()
            val viewModel = EngineFeaturesViewModel(gateway)
            viewModel.show("quanpin")
            advanceUntilIdle()
            viewModel.applyModelsToAll(listOf("quanpin", "flypy"))
            advanceUntilIdle()
            assertEquals(listOf("applyAll [quanpin, flypy] [quanpin, flypy]"), gateway.calls)
        }

    @Test
    fun reloadEmitsLoadingWhenSnapshotIsNullAndRecoversOnRetry() =
        runTest(dispatcher) {
            var nextSnapshot: EngineFeaturesSnapshot? = null
            var loadGate: CompletableDeferred<Unit>? = null
            val gateway =
                object : EngineFeaturesGateway by FakeGateway() {
                    override suspend fun load(schemaId: String): EngineFeaturesSnapshot? {
                        loadGate?.await()
                        return nextSnapshot
                    }
                }
            val viewModel = EngineFeaturesViewModel(gateway)
            viewModel.show("quanpin")
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.loading)
            assertNull(viewModel.uiState.value.snapshot)

            val gate = CompletableDeferred<Unit>()
            loadGate = gate
            nextSnapshot = EngineFeaturesSnapshot(schemaId = "quanpin", grammar = Availability.AVAILABLE)
            viewModel.reload()
            assertTrue("retrying from null snapshot shows loading", viewModel.uiState.value.loading)

            gate.complete(Unit)
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.loading)
            assertEquals(
                "quanpin",
                viewModel.uiState.value.snapshot
                    ?.schemaId,
            )
        }

    @Test
    fun reloadKeepsLoadingFalseWhenRefreshingAnExistingSnapshot() =
        runTest(dispatcher) {
            val gate = CompletableDeferred<Unit>()
            var holdNext = false
            val delegate = FakeGateway()
            val gateway =
                object : EngineFeaturesGateway by delegate {
                    override suspend fun load(schemaId: String): EngineFeaturesSnapshot {
                        if (holdNext) gate.await()
                        return delegate.load(schemaId)
                    }
                }
            val viewModel = EngineFeaturesViewModel(gateway)
            viewModel.show("quanpin")
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.loading)

            holdNext = true
            viewModel.reload()
            runCurrent()
            assertFalse("refreshing an existing snapshot does not flash loading", viewModel.uiState.value.loading)
            gate.complete(Unit)
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.loading)
        }

    private class FakeGateway(
        private val result: FeatureChangeResult = FeatureChangeResult.Success,
        private val gate: CompletableDeferred<Unit>? = null,
    ) : EngineFeaturesGateway {
        val calls = mutableListOf<String>()
        private var luaEnabled = true
        var grammar = Availability.AVAILABLE

        override val available = true

        override suspend fun load(schemaId: String) =
            EngineFeaturesSnapshot(
                schemaId = schemaId,
                grammar = grammar,
                lua = Availability.AVAILABLE,
                luaComponents =
                    listOf(
                        LuaComponentInfo(
                            prescription = "lua_translator@date",
                            list = "translators",
                            displayName = "date",
                            enabled = luaEnabled,
                        ),
                    ),
            )

        private suspend fun record(
            call: String,
            apply: () -> Unit,
        ): FeatureChangeResult {
            calls += call
            gate?.await()
            if (result == FeatureChangeResult.Success) apply()
            return result
        }

        override suspend fun setLuaComponent(
            schemaId: String,
            prescription: String,
            enabled: Boolean,
        ) = record("lua $prescription $enabled") { luaEnabled = enabled }

        override suspend fun importGrammarModel(uri: Uri) = record("import grammar") {}

        override suspend fun importGrammarModelFromUrl(
            url: String,
            progress: (TransferProgress) -> Unit,
        ) = record("download grammar $url") {}

        override suspend fun importNeuralModelFromUrl(
            schemaId: String,
            url: String,
            progress: (TransferProgress) -> Unit,
        ) = record("download neural $url") {}

        var cancels = 0

        override fun cancelRunning() {
            cancels++
        }

        override suspend fun setGrammar(
            schemaId: String,
            selection: GrammarSelection,
        ) = record("grammar $selection") {}

        override suspend fun applyModelsToAll(
            grammarSchemaIds: List<String>,
            grammarSelection: GrammarSelection?,
            neuralSchemaIds: List<String>,
            neuralModel: String?,
            neuralPrediction: Boolean,
        ) = record("applyAll $grammarSchemaIds $neuralSchemaIds") {}
    }
}
