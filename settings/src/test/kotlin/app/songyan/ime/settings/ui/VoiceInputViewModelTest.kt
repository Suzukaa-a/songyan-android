package app.songyan.ime.settings.ui

import app.songyan.ime.script.ScriptEntry
import app.songyan.ime.script.ScriptHeader
import app.songyan.ime.script.ScriptRegistry
import app.songyan.ime.script.ScriptRegistryUnavailable
import app.songyan.ime.script.ScriptRunOutcome
import app.songyan.ime.script.ScriptSourceOrigin
import app.songyan.ime.settings.state.AddonCompatibility
import app.songyan.ime.settings.state.AddonInfo
import app.songyan.ime.settings.state.AddonSettingsGateway
import app.songyan.ime.settings.state.InMemorySettingsPreferences
import app.songyan.ime.settings.state.TransferProgress
import app.songyan.ime.settings.state.VoiceDownloadException
import app.songyan.ime.settings.state.VoiceDownloadIntent
import app.songyan.ime.settings.state.VoiceModelDownloadGateway
import app.songyan.ime.voice.VoiceModel
import app.songyan.ime.voice.VoicePackageException
import app.songyan.ime.voice.VoicePackageProblem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.zip.ZipException

/**
 * 设置 → 语音输入: only stored scripts that declare audio input and can run on this host are offered,
 * and the switch and the pick go through the preferences the keyboard reads.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VoiceInputViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val registry = FakeRegistry()
    private val preferences = InMemorySettingsPreferences()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun script(
        id: String,
        needsAudio: Boolean = true,
        enabled: Boolean = true,
        pending: Boolean = false,
        available: Boolean = true,
        order: Int = 0,
        origin: ScriptSourceOrigin = ScriptSourceOrigin.Pasted,
    ): ScriptEntry =
        ScriptEntry(
            id = id,
            name = id,
            description = null,
            enabled = enabled,
            order = order,
            apiVersion = 1,
            connects = emptyList(),
            needsAudio = needsAudio,
            availableOnThisHost = available,
            confirmationPending = pending,
            settings = emptyList(),
            sourceOrigin = origin,
        )

    @Test
    fun onlyEnabledConfirmedAudioScriptsThatCanRunHereAreOffered() =
        runTest(dispatcher) {
            registry.store(
                script("keep", order = 2),
                script("first", order = 1),
                script("text-only", needsAudio = false),
                script("disabled", enabled = false),
                script("pending", pending = true),
                script("unavailable", available = false),
            )
            val model = VoiceInputViewModel(registry, preferences)

            advanceUntilIdle()

            assertEquals(
                listOf("first", "keep"),
                model.uiState.value.scripts
                    .map { it.id },
            )
        }

    @Test
    fun theRowKeepsWhereTheScriptCameFromAndThatItIsEnabled() =
        runTest(dispatcher) {
            registry.store(
                script(
                    "link",
                    origin =
                        ScriptSourceOrigin.Link(
                            url = "https://example.test/a.js",
                            updateUrl = "https://example.test/a.js",
                        ),
                ),
            )
            val model = VoiceInputViewModel(registry, preferences)

            advanceUntilIdle()

            val option =
                model.uiState.value.scripts
                    .single()
            assertEquals(VoiceSourceOrigin.Link, option.origin)
            assertEquals(true, option.enabled)
            assertEquals(false, option.isAddon)
        }

    @Test
    fun aCatalogThatCannotBeReadShowsTheFailureAndRetryClearsIt() =
        runTest(dispatcher) {
            registry.store(script("keep"))
            registry.failReload = true
            val model = VoiceInputViewModel(registry, preferences)

            advanceUntilIdle()
            assertTrue("an unreadable catalog must say so", model.uiState.value.failed)

            registry.failReload = false
            model.refresh()
            advanceUntilIdle()
            assertFalse(model.uiState.value.failed)
            assertEquals(
                listOf("keep"),
                model.uiState.value.scripts
                    .map { it.id },
            )
        }

    @Test
    fun onlyEnabledCompatibleVoiceAddonsAreOfferedNextToTheScripts() =
        runTest(dispatcher) {
            registry.store(script("script"))
            val addons =
                FakeAddons(
                    listOf(
                        addon("com.example.voice", enabled = true),
                        addon("com.example.off", enabled = false),
                        addon(
                            "com.example.old",
                            compatibility = AddonCompatibility.INCOMPATIBLE,
                        ),
                        addon("com.example.text", supportsVoice = false),
                    ),
                )
            val model = VoiceInputViewModel(registry, preferences, addons)

            advanceUntilIdle()

            val options = model.uiState.value.scripts
            assertEquals(listOf("script", "addon:com.example.voice"), options.map { it.id })
            val addon = options.last()
            assertEquals(true, addon.isAddon)
            assertEquals(VoiceSourceOrigin.Addon, addon.origin)
        }

    @Test
    fun theSwitchAndThePickReachTheSharedPreferences() =
        runTest(dispatcher) {
            registry.store(script("keep"))
            val model = VoiceInputViewModel(registry, preferences)
            advanceUntilIdle()

            model.setEnabled(true)
            model.selectScript("keep")
            advanceUntilIdle()

            assertEquals(true, preferences.voiceInputEnabled.first())
            assertEquals("keep", preferences.voiceInputScriptId.first())
            assertTrue(model.uiState.value.enabled)
            assertEquals("keep", model.uiState.value.selectedScriptId)
        }

    @Test
    fun turningRecognitionOffKeepsPolishAndReviewChoices() =
        runTest(dispatcher) {
            val model = VoiceInputViewModel(registry, preferences)
            advanceUntilIdle()
            assertFalse(model.uiState.value.reviewBeforeCommit)
            model.enableDevice({ installed }) { error("installed") }
            advanceUntilIdle()
            assertTrue(model.uiState.value.deviceEnabled)
            assertEquals("device", preferences.voiceInputScriptId.first())
            model.selectScript("device:polish:spaced:ending-off")
            model.setReviewBeforeCommit(true)
            model.setEnabled(false)
            advanceUntilIdle()
            assertFalse(model.uiState.value.deviceEnabled)

            model.enableDevice({ installed }) { error("installed") }
            advanceUntilIdle()
            assertEquals("device:polish:spaced:ending-off", preferences.voiceInputScriptId.first())
            assertTrue(model.uiState.value.reviewBeforeCommit)
        }

    @Test
    fun turningOnWithoutAModelAsksForOneAndKeepsTheActiveSource() =
        runTest(dispatcher) {
            registry.store(script("keep"))
            val model = VoiceInputViewModel(registry, preferences)
            model.selectScript("keep", enable = true)
            advanceUntilIdle()
            var asked = 0

            model.enableDevice({ null }) { asked++ }
            advanceUntilIdle()

            assertEquals(1, asked)
            assertEquals("keep", preferences.voiceInputScriptId.first())
            assertTrue(preferences.voiceInputEnabled.first())
        }

    @Test
    fun aMissingModelTurnsRecognitionOffButNotAnotherSource() =
        runTest(dispatcher) {
            preferences.setVoiceInputScriptId("device:polish")
            preferences.setVoiceInputEnabled(true)
            val model = VoiceInputViewModel(registry, preferences)
            model.checkInstalled { null }
            advanceUntilIdle()
            assertFalse(preferences.voiceInputEnabled.first())

            model.selectScript("keep", enable = true)
            advanceUntilIdle()
            model.checkInstalled { null }
            advanceUntilIdle()
            assertTrue(preferences.voiceInputEnabled.first())
        }

    @Test
    fun aStoredPickIsShownWithoutTouchingTheSwitch() =
        runTest(dispatcher) {
            registry.store(script("keep"))
            preferences.setVoiceInputScriptId("keep")
            val model = VoiceInputViewModel(registry, preferences)

            advanceUntilIdle()

            assertFalse("voice input stays off until the user turns it on", model.uiState.value.enabled)
            assertEquals("keep", model.uiState.value.selectedScriptId)
        }

    private fun addon(
        packageName: String,
        enabled: Boolean = true,
        compatibility: AddonCompatibility = AddonCompatibility.COMPATIBLE,
        supportsVoice: Boolean = true,
    ): AddonInfo =
        AddonInfo(
            packageName = packageName,
            label = packageName,
            versionName = "1.0",
            signerSha256 = null,
            enabled = enabled,
            compatibility = compatibility,
            supportsVoice = supportsVoice,
        )

    private class FakeAddons(
        private val installed: List<AddonInfo>,
    ) : AddonSettingsGateway {
        override val available: Boolean = true

        override suspend fun list(): List<AddonInfo> = installed

        override suspend fun rescan(): List<AddonInfo> = installed

        override suspend fun setEnabled(
            packageName: String,
            enabled: Boolean,
        ): Boolean = true
    }

    /** The catalog stands in for the proxy: the page only reads entries and reloads them. */
    private class FakeRegistry : ScriptRegistry {
        private var stored: List<ScriptEntry> = emptyList()
        private var reloadCount = 0

        var failReload: Boolean = false

        val reloads: Int get() = reloadCount

        fun store(vararg entries: ScriptEntry) {
            stored = entries.toList()
        }

        override val entries: List<ScriptEntry> get() = stored

        override val refreshing: Boolean = false

        override suspend fun reload() {
            reloadCount += 1
            if (failReload) error("the catalog is unavailable")
        }

        override suspend fun inspect(source: ByteArray): ScriptHeader = throw ScriptRegistryUnavailable()

        override suspend fun add(
            source: ByteArray,
            origin: ScriptSourceOrigin,
        ): ScriptEntry = throw ScriptRegistryUnavailable()

        override suspend fun addFromLink(url: String): ScriptEntry = throw ScriptRegistryUnavailable()

        override suspend fun confirm(
            id: String,
            settings: Map<String, String>,
            clearSecrets: Set<String>,
        ): ScriptEntry = throw ScriptRegistryUnavailable()

        override suspend fun updateSettings(
            id: String,
            settings: Map<String, String>,
            clearSecrets: Set<String>,
        ): ScriptEntry = throw ScriptRegistryUnavailable()

        override suspend fun settings(id: String): Map<String, String> = emptyMap()

        override suspend fun setEnabled(
            id: String,
            enabled: Boolean,
        ): ScriptEntry = throw ScriptRegistryUnavailable()

        override suspend fun reorder(orderedIds: List<String>) = throw ScriptRegistryUnavailable()

        override suspend fun source(id: String): ByteArray? = null

        override suspend fun export(id: String): ByteArray? = null

        override suspend fun checkUpdate(id: String): ScriptEntry = throw ScriptRegistryUnavailable()

        override suspend fun replaceSource(
            id: String,
            source: ByteArray,
        ): ScriptEntry = throw ScriptRegistryUnavailable()

        override suspend fun delete(id: String) = throw ScriptRegistryUnavailable()

        override suspend fun runTrial(
            id: String,
            text: String,
        ): ScriptRunOutcome = ScriptRunOutcome.Failed("unavailable", "", 0)

        override suspend fun run(
            id: String,
            text: String,
        ): ScriptRunOutcome = ScriptRunOutcome.Failed("unavailable", "", 0)

        override suspend fun runAudio(
            id: String,
            wav: ByteArray,
        ): ScriptRunOutcome = ScriptRunOutcome.Failed("unavailable", "", 0)

        override suspend fun cancel(id: String) = Unit
    }

    private class FakeDownload : VoiceModelDownloadGateway {
        var result = CompletableDeferred<VoiceModel>()
        var cancelled = 0
        var calls = 0
        var lastIntent: VoiceDownloadIntent? = null
        override var running = false
        override var pendingIntent: VoiceDownloadIntent? = null
        override var hasMicrophonePermission = true

        override suspend fun download(
            onInstalled: suspend (VoiceModel) -> Unit,
            onProgress: (TransferProgress) -> Unit,
            intent: VoiceDownloadIntent,
        ): VoiceModel {
            calls += 1
            lastIntent = intent
            if (!running) pendingIntent = intent
            onProgress(TransferProgress(3, 10))
            return result.await().also { onInstalled(it) }
        }

        override fun cancel() {
            cancelled++
            result.cancel()
        }
    }

    private val installed = VoiceModel(hasPolish = true)

    @Test
    fun aDownloadShowsItsProgressAndTurnsTheModelOn() =
        runTest(dispatcher) {
            val gateway = FakeDownload()
            val model = VoiceInputViewModel(registry, preferences, voiceDownload = gateway)
            advanceUntilIdle()
            model.download(use = true)
            advanceUntilIdle()
            assertTrue(model.uiState.value.downloading)
            assertFalse("the rest of the page stays usable", model.uiState.value.busy)
            assertEquals(TransferProgress(3, 10), model.uiState.value.transfer)

            gateway.result.complete(installed)
            advanceUntilIdle()
            assertFalse(model.uiState.value.downloading)
            assertEquals(installed, model.uiState.value.model)
            assertTrue(model.uiState.value.deviceEnabled)
        }

    @Test
    fun aDownloadReplacesAnotherSourceOnlyWhenRecognitionWasTurnedOn() =
        runTest(dispatcher) {
            registry.store(script("keep"), script("later"))
            val gateway = FakeDownload()
            val model = VoiceInputViewModel(registry, preferences, voiceDownload = gateway)
            model.selectScript("keep", enable = true)
            advanceUntilIdle()

            suspend fun finish(
                replace: Boolean,
                meanwhile: () -> Unit = {},
            ): String? {
                gateway.result = CompletableDeferred()
                model.download(use = true, replace = replace)
                advanceUntilIdle()
                meanwhile()
                advanceUntilIdle()
                gateway.result.complete(installed)
                advanceUntilIdle()
                assertEquals(installed, model.uiState.value.model)
                return preferences.voiceInputScriptId.first()
            }

            assertEquals("keep", finish(replace = false))
            assertEquals("later", finish(replace = true) { model.selectScript("later", enable = true) })
            assertEquals("device", finish(replace = true))
        }

    @Test
    fun aCancelledDownloadIsNotAnErrorAndAFailedOneSaysWhy() =
        runTest(dispatcher) {
            val gateway = FakeDownload()
            val model = VoiceInputViewModel(registry, preferences, voiceDownload = gateway)
            model.download(use = true)
            advanceUntilIdle()
            model.cancelDownload()
            advanceUntilIdle()
            assertEquals(1, gateway.cancelled)
            assertFalse(model.uiState.value.downloading)
            assertEquals(null, model.uiState.value.modelError)

            gateway.result = CompletableDeferred()
            model.download(use = true)
            advanceUntilIdle()
            gateway.result.completeExceptionally(VoiceDownloadException("offline"))
            advanceUntilIdle()
            assertEquals(VoiceModelError.DOWNLOAD, model.uiState.value.modelError)
            assertEquals("offline", model.uiState.value.downloadProblem)
            assertFalse(preferences.voiceInputEnabled.first())
        }

    @Test
    fun returningToThePageShowsTheDownloadStillRunning() =
        runTest(dispatcher) {
            val gateway = FakeDownload().apply { running = true }
            val model = VoiceInputViewModel(registry, preferences, voiceDownload = gateway)
            advanceUntilIdle()
            assertEquals(TransferProgress(3, 10), model.uiState.value.transfer)
        }

    @Test
    fun reattachingToARunningDownloadPreservesActivationIntent() =
        runTest(dispatcher) {
            registry.store(script("keep"))
            preferences.setVoiceInputScriptId("keep")
            preferences.setVoiceInputEnabled(true)
            val gateway =
                FakeDownload().apply {
                    running = true
                    pendingIntent = VoiceDownloadIntent(use = true, replace = true)
                    hasMicrophonePermission = true
                }
            val model = VoiceInputViewModel(registry, preferences, voiceDownload = gateway)
            advanceUntilIdle()
            assertEquals(VoiceDownloadIntent(use = true, replace = true), gateway.lastIntent)

            gateway.result.complete(installed)
            advanceUntilIdle()

            assertEquals(installed, model.uiState.value.model)
            assertEquals("device", preferences.voiceInputScriptId.first())
            assertTrue(preferences.voiceInputEnabled.first())
            assertTrue(model.uiState.value.deviceEnabled)
        }

    @Test
    fun completedDownloadDoesNotActivateWithoutMicrophonePermission() =
        runTest(dispatcher) {
            val gateway =
                FakeDownload().apply {
                    hasMicrophonePermission = false
                }
            val model = VoiceInputViewModel(registry, preferences, voiceDownload = gateway)
            model.download(use = true, replace = true)
            advanceUntilIdle()

            gateway.result.complete(installed)
            advanceUntilIdle()

            assertEquals(installed, model.uiState.value.model)
            assertFalse(preferences.voiceInputEnabled.first())
            assertFalse(model.uiState.value.deviceEnabled)
        }

    @Test
    fun failedDownloadCanBeRetriedAndDismissed() =
        runTest(dispatcher) {
            val gateway = FakeDownload()
            val model = VoiceInputViewModel(registry, preferences, voiceDownload = gateway)
            model.download(use = true, replace = true)
            advanceUntilIdle()
            gateway.result.completeExceptionally(VoiceDownloadException("Not enough free storage"))
            advanceUntilIdle()

            assertEquals(VoiceModelError.DOWNLOAD, model.uiState.value.modelError)
            assertEquals("Not enough free storage", model.uiState.value.downloadProblem)

            model.dismissModelError()
            assertNull(model.uiState.value.modelError)
            assertNull(model.uiState.value.downloadProblem)

            gateway.result = CompletableDeferred()
            model.retryDownload()
            advanceUntilIdle()
            assertEquals(2, gateway.calls)
            assertEquals(VoiceDownloadIntent(use = true, replace = true), gateway.lastIntent)
            gateway.result.complete(installed)
            advanceUntilIdle()
            assertTrue(model.uiState.value.deviceEnabled)
        }

    @Test
    fun packageValidationExceptionsMapToSpecificModelErrors() =
        runTest(dispatcher) {
            val model = VoiceInputViewModel(registry, preferences)
            assertEquals(
                VoiceModelError.UNREADABLE_PACKAGE,
                model.mapModelError(VoicePackageException(VoicePackageProblem.UNREADABLE, "cannot open")),
            )
            assertEquals(
                VoiceModelError.UNEXPECTED_FILE,
                model.mapModelError(VoicePackageException(VoicePackageProblem.UNEXPECTED_FILE, "unexpected")),
            )
            assertEquals(
                VoiceModelError.DUPLICATE_FILE,
                model.mapModelError(VoicePackageException(VoicePackageProblem.DUPLICATE_FILE, "dup")),
            )
            assertEquals(
                VoiceModelError.EMPTY_FILE,
                model.mapModelError(VoicePackageException(VoicePackageProblem.EMPTY_FILE, "empty")),
            )
            assertEquals(
                VoiceModelError.MODEL_TOO_LARGE,
                model.mapModelError(VoicePackageException(VoicePackageProblem.TOO_LARGE, "big")),
            )
            assertEquals(
                VoiceModelError.INCOMPLETE_PACKAGE,
                model.mapModelError(VoicePackageException(VoicePackageProblem.INCOMPLETE, "missing")),
            )
            assertEquals(
                VoiceModelError.UNSUPPORTED_EDITOR,
                model.mapModelError(VoicePackageException(VoicePackageProblem.UNSUPPORTED_EDITOR, "editor")),
            )
            assertEquals(
                VoiceModelError.UNSUPPORTED_MODEL,
                model.mapModelError(VoicePackageException(VoicePackageProblem.UNSUPPORTED_MODEL, "model")),
            )
            assertEquals(VoiceModelError.UNREADABLE_PACKAGE, model.mapModelError(ZipException("corrupt")))
            assertEquals(
                VoiceModelError.INCOMPLETE_PACKAGE,
                model.mapModelError(IOException("Incomplete voice package")),
            )
            assertEquals(VoiceModelError.UNAVAILABLE, model.mapModelError(IllegalStateException("other")))
        }
}
