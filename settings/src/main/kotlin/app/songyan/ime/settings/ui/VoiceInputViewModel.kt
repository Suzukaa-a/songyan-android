package app.songyan.ime.settings.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.songyan.ime.script.ScriptRegistry
import app.songyan.ime.script.ScriptRegistryHolder
import app.songyan.ime.script.ScriptSourceOrigin
import app.songyan.ime.settings.state.AddonCompatibility
import app.songyan.ime.settings.state.AddonSettingsGateway
import app.songyan.ime.settings.state.AddonSettingsHolder
import app.songyan.ime.settings.state.SettingsPreferences
import app.songyan.ime.settings.state.SettingsPreferencesHolder
import app.songyan.ime.settings.state.TransferProgress
import app.songyan.ime.settings.state.VoiceDownloadException
import app.songyan.ime.settings.state.VoiceModelDownloadGateway
import app.songyan.ime.settings.state.VoiceModelDownloadHolder
import app.songyan.ime.settings.state.VoiceModelDownloadState
import app.songyan.ime.voice.DeviceSpeech
import app.songyan.ime.voice.VoiceChoice
import app.songyan.ime.voice.VoiceInstallError
import app.songyan.ime.voice.VoiceInstallException
import app.songyan.ime.voice.VoiceModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.zip.ZipException

/** Where a voice source came from, shown under its name; addons are installed APKs, not files. */
sealed interface VoiceSourceOrigin {
    data object Pasted : VoiceSourceOrigin

    data class File(
        val displayName: String,
    ) : VoiceSourceOrigin

    data object Link : VoiceSourceOrigin

    data object Edited : VoiceSourceOrigin

    /** An installed extension that records and recognizes speech in its own process. */
    data object Addon : VoiceSourceOrigin
}

/** One voice source the page can pick: an audio script or an extension that recognizes speech itself. */
data class VoiceScriptOption(
    val id: String,
    val name: String,
    val isAddon: Boolean = false,
    /** Where it came from; the list shows it under the name. */
    val origin: VoiceSourceOrigin = VoiceSourceOrigin.Pasted,
    /** Stored scripts are only listed when enabled; the row still states it. */
    val enabled: Boolean = true,
)

enum class VoiceModelError {
    UNAVAILABLE,
    DOWNLOAD,
    INVALID_PACKAGE,
    UNSUPPORTED_MODEL,
    STORAGE_OR_READ,
}

/** Everything the Voice input page renders. */
data class VoiceInputUiState(
    /** The catalog could not be read; the page offers a retry instead of an empty list. */
    val failed: Boolean = false,
    val enabled: Boolean = false,
    /** An explicit choice prevents falling through to another provider after a removal. */
    val selectedScriptId: String? = null,
    /** Stored scripts that declare `@input audio` and can run on this host, then voice addons. */
    val scripts: List<VoiceScriptOption> = emptyList(),
    val model: VoiceModel? = null,
    val busy: Boolean = false,
    /** A download leaves everything but the model itself usable: it may take a long time. */
    val downloading: Boolean = false,
    val transfer: TransferProgress? = null,
    val modelError: VoiceModelError? = null,
    /** What went wrong with the download, already localized; null when only general advice applies. */
    val downloadProblem: String? = null,
    val downloadRetryable: Boolean = true,
    val reviewBeforeCommit: Boolean = false,
) {
    /** The choice stored for the installed model; null while a script or an extension is chosen. */
    val deviceChoice: VoiceChoice? get() = VoiceChoice.fromId(selectedScriptId)

    val deviceEnabled: Boolean get() = enabled && deviceChoice != null

    val modelBusy: Boolean get() = busy || downloading
}

/**
 * State of the Settings → Voice input page: the keyboard's own voice input switch and the audio script it
 * runs. The script list is the same catalog the Scripts page manages ([ScriptRegistryHolder]); only
 * entries that declare audio input and that this host can run are offered
 * ([app.songyan.ime.script.ScriptEntry.availableOnThisHost]), followed by installed extensions that
 * support voice.
 *
 * The choice lives in the shared preferences, so the keyboard reads it from the same DataStore.
 */
class VoiceInputViewModel(
    private val registry: ScriptRegistry = ScriptRegistryHolder.current,
    private val preferences: SettingsPreferences = SettingsPreferencesHolder.current,
    /** Installed extensions; one that supports voice is offered next to the audio scripts. */
    private val addons: AddonSettingsGateway = AddonSettingsHolder.current,
    private val voiceDownload: VoiceModelDownloadGateway = VoiceModelDownloadHolder.current,
) : ViewModel() {
    private val mutable = MutableStateFlow(VoiceInputUiState())
    val uiState: StateFlow<VoiceInputUiState> = mutable.asStateFlow()

    init {
        viewModelScope.launch {
            combine(
                preferences.voiceInputEnabled,
                preferences.voiceInputScriptId,
                preferences.voiceInputReviewBeforeCommit,
            ) { enabled, id, review -> Triple(enabled, id, review) }.collect { (enabled, id, review) ->
                mutable.update { it.copy(enabled = enabled, selectedScriptId = id, reviewBeforeCommit = review) }
            }
        }
        viewModelScope.launch {
            voiceDownload.state.collect { downloadState ->
                when (downloadState) {
                    VoiceModelDownloadState.Idle ->
                        mutable.update { current ->
                            current.copy(
                                downloading = false,
                                transfer = null,
                                modelError = current.modelError.takeUnless { it == VoiceModelError.DOWNLOAD },
                                downloadProblem =
                                    current.downloadProblem.takeUnless {
                                        current.modelError == VoiceModelError.DOWNLOAD
                                    },
                                downloadRetryable = true,
                            )
                        }

                    is VoiceModelDownloadState.Running ->
                        mutable.update { current ->
                            current.copy(
                                downloading = true,
                                transfer = downloadState.transfer,
                                modelError = null,
                                downloadProblem = null,
                                downloadRetryable = true,
                            )
                        }

                    is VoiceModelDownloadState.Failed ->
                        mutable.update { current ->
                            current.copy(
                                downloading = false,
                                transfer = null,
                                modelError = VoiceModelError.DOWNLOAD,
                                downloadProblem = downloadState.reason,
                                downloadRetryable = downloadState.retryable,
                            )
                        }

                    is VoiceModelDownloadState.Succeeded ->
                        mutable.update { current ->
                            current.copy(
                                downloading = false,
                                transfer = null,
                                model = downloadState.model,
                                modelError = current.modelError.takeUnless { it == VoiceModelError.DOWNLOAD },
                                downloadProblem = null,
                                downloadRetryable = true,
                            )
                        }
                }
            }
        }
        refresh()
    }

    /** Reads which model is installed; without one, recognition on the device cannot stay on. */
    fun checkInstalled(installed: suspend () -> VoiceModel?) {
        viewModelScope.launch {
            val model = runCatching { installed() }.getOrElse { return@launch }
            if (uiState.value.modelBusy) return@launch
            mutable.update { it.copy(model = model) }
            if (model == null && VoiceChoice.fromId(activeSource()) != null) preferences.setVoiceInputEnabled(false)
        }
    }

    /** Re-reads the catalog: the Scripts page may have changed it while this page was away. */
    fun refresh() {
        viewModelScope.launch {
            mutable.update { it.copy(failed = false) }
            val reloaded = runCatching { registry.reload() }
            if (reloaded.isFailure) {
                mutable.update { it.copy(failed = true) }
                return@launch
            }
            val scripts =
                registry.entries
                    .filter { it.enabled && !it.confirmationPending && it.needsAudio && it.availableOnThisHost }
                    .sortedBy { it.order }
                    .map {
                        VoiceScriptOption(
                            id = it.id,
                            name = it.name.ifBlank { it.id },
                            origin = it.sourceOrigin.toVoiceOrigin(),
                            enabled = it.enabled,
                        )
                    }
            // An enabled extension that offers voice records and recognizes in its own process; it
            // is offered in the same list, and its stored id carries the "addon:" prefix.
            val addonOptions =
                runCatching {
                    addons
                        .list()
                        .filter {
                            it.enabled &&
                                it.compatibility == AddonCompatibility.COMPATIBLE &&
                                it.supportsVoice
                        }.map {
                            VoiceScriptOption(
                                id = ADDON_VOICE_PREFIX + it.packageName,
                                name = it.label.ifBlank { it.packageName },
                                isAddon = true,
                                origin = VoiceSourceOrigin.Addon,
                                enabled = it.enabled,
                            )
                        }.sortedBy { it.name.lowercase() }
                }.getOrDefault(emptyList())
            mutable.update { it.copy(failed = false, scripts = scripts + addonOptions) }
        }
    }

    /** Turns recognition on the device on; [onMissing] runs instead when no model is installed. */
    fun enableDevice(
        installed: suspend () -> VoiceModel?,
        onMissing: () -> Unit,
    ) {
        updateModel {
            val model = installed()
            if (model != null) adopt(model, use = true) else onMissing()
            model
        }
    }

    /**
     * Makes [model] the device choice. Without [use] it only replaces a device model already in use:
     * another source stays selected, and recognition stays off. Reads the stored choice itself,
     * because a download may finish after this page is gone.
     */
    private suspend fun adopt(
        model: VoiceModel,
        use: Boolean,
    ) {
        val id = preferences.voiceInputScriptId.first()
        val enabled = preferences.voiceInputEnabled.first()
        val previous = VoiceChoice.fromId(id)
        if (use || id == null || previous != null) {
            val choice =
                (previous ?: VoiceChoice()).let { it.copy(polish = model.hasPolish && it.polish) }
            if (previous != choice) preferences.setVoiceInputScriptId(choice.id)
            if (use && !enabled) preferences.setVoiceInputEnabled(true)
        }
    }

    /** With [use] the model starts serving the microphone, unless another source already does. */
    fun install(
        context: Context,
        uri: Uri,
        use: Boolean,
    ) {
        val app = context.applicationContext
        installWith(use = use) { DeviceSpeech.install(app, uri) }
    }

    internal fun installWith(
        use: Boolean,
        installer: suspend () -> VoiceModel,
    ) {
        updateModel(onError = ::classifyVoiceInstallError) {
            installer().also {
                voiceDownload.dismiss()
                adopt(it, use = use && activeSource() == null)
            }
        }
    }

    /**
     * With [use] the model starts serving the microphone once installed, unless another source
     * already does. [replace] overrides that source too, for a download the user started by turning
     * recognition on the device on; a source chosen while it runs still wins.
     */
    fun download(
        use: Boolean,
        replace: Boolean = false,
    ) {
        if (uiState.value.modelBusy) return
        mutable.update { it.copy(downloading = true, transfer = null, modelError = null, downloadProblem = null) }
        viewModelScope.launch {
            try {
                val before = activeSource()
                val prefs = preferences
                val model =
                    voiceDownload.download(
                        onInstalled = { installedModel ->
                            adoptVoiceModel(
                                preferences = prefs,
                                model = installedModel,
                                use = use && (replace || before == null) && activeVoiceSource(prefs) == before,
                            )
                        },
                        onProgress = { progress -> mutable.update { it.copy(transfer = progress) } },
                    )
                mutable.update { it.copy(model = model) }
            } catch (cancelled: CancellationException) {
                if (voiceDownload.state.value is VoiceModelDownloadState.Idle) {
                    mutable.update { it.copy(downloading = false, transfer = null) }
                }
                throw cancelled
            } catch (error: Exception) {
                val problem = (error as? VoiceDownloadException)?.reason
                mutable.update {
                    it.copy(
                        downloading = false,
                        transfer = null,
                        modelError = VoiceModelError.DOWNLOAD,
                        downloadProblem = problem,
                        downloadRetryable = true,
                    )
                }
            } finally {
                if (voiceDownload.state.value !is VoiceModelDownloadState.Running) {
                    mutable.update { it.copy(downloading = false, transfer = null) }
                }
            }
        }
    }

    fun retryDownload() {
        if (uiState.value.modelBusy) return
        mutable.update { it.copy(modelError = null, downloadProblem = null) }
        voiceDownload.retry()
    }

    fun dismissError() {
        if (uiState.value.modelError == VoiceModelError.DOWNLOAD) {
            voiceDownload.dismiss()
        }
        mutable.update { it.copy(modelError = null, downloadProblem = null) }
    }

    private suspend fun activeSource(): String? = activeVoiceSource(preferences)

    fun cancelDownload() = voiceDownload.cancel()

    fun remove(context: Context) {
        val app = context.applicationContext
        updateModel {
            DeviceSpeech.remove(app)
            if (voiceDownload.state.value is VoiceModelDownloadState.Succeeded) {
                voiceDownload.dismiss()
            }
            if (VoiceChoice.fromId(uiState.value.selectedScriptId) != null) {
                preferences.setVoiceInputEnabled(false)
                preferences.setVoiceInputScriptId(null)
            }
            null
        }
    }

    private fun updateModel(
        onError: (Throwable) -> VoiceModelError = { VoiceModelError.UNAVAILABLE },
        change: suspend () -> VoiceModel?,
    ) {
        if (uiState.value.modelBusy) return
        mutable.update { it.copy(busy = true, modelError = null, downloadProblem = null) }
        viewModelScope.launch {
            try {
                val model = change()
                mutable.update { it.copy(model = model, busy = false) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutable.update { it.copy(modelError = onError(error), busy = false) }
            }
        }
    }

    fun setEnabled(value: Boolean) {
        viewModelScope.launch { preferences.setVoiceInputEnabled(value) }
    }

    fun selectScript(
        id: String,
        enable: Boolean = false,
    ) {
        viewModelScope.launch {
            preferences.setVoiceInputScriptId(id)
            if (enable) preferences.setVoiceInputEnabled(true)
        }
    }

    fun setReviewBeforeCommit(value: Boolean) {
        viewModelScope.launch { preferences.setVoiceInputReviewBeforeCommit(value) }
    }

    private fun ScriptSourceOrigin.toVoiceOrigin(): VoiceSourceOrigin =
        when (this) {
            ScriptSourceOrigin.Pasted -> VoiceSourceOrigin.Pasted
            is ScriptSourceOrigin.File -> VoiceSourceOrigin.File(displayName)
            is ScriptSourceOrigin.Link -> VoiceSourceOrigin.Link
            ScriptSourceOrigin.Edited -> VoiceSourceOrigin.Edited
        }

    private companion object {
        const val ADDON_VOICE_PREFIX = "addon:"
    }

    class Factory(
        private val registry: ScriptRegistry = ScriptRegistryHolder.current,
        private val preferences: SettingsPreferences = SettingsPreferencesHolder.current,
        private val addons: AddonSettingsGateway = AddonSettingsHolder.current,
        private val voiceDownload: VoiceModelDownloadGateway = VoiceModelDownloadHolder.current,
    ) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(
            modelClass: Class<T>,
            extras: CreationExtras,
        ): T {
            @Suppress("UNCHECKED_CAST")
            return VoiceInputViewModel(registry, preferences, addons, voiceDownload) as T
        }
    }
}

private suspend fun activeVoiceSource(preferences: SettingsPreferences): String? =
    if (preferences.voiceInputEnabled.first()) preferences.voiceInputScriptId.first() else null

private suspend fun adoptVoiceModel(
    preferences: SettingsPreferences,
    model: VoiceModel,
    use: Boolean,
) {
    val id = preferences.voiceInputScriptId.first()
    val enabled = preferences.voiceInputEnabled.first()
    val previous = VoiceChoice.fromId(id)
    if (use || id == null || previous != null) {
        val choice =
            (previous ?: VoiceChoice()).let { it.copy(polish = model.hasPolish && it.polish) }
        if (previous != choice) preferences.setVoiceInputScriptId(choice.id)
        if (use && !enabled) preferences.setVoiceInputEnabled(true)
    }
}

internal fun classifyVoiceInstallError(error: Throwable): VoiceModelError =
    when (error) {
        is VoiceInstallException ->
            when (error.error) {
                VoiceInstallError.INVALID_PACKAGE -> VoiceModelError.INVALID_PACKAGE
                VoiceInstallError.UNSUPPORTED_MODEL -> VoiceModelError.UNSUPPORTED_MODEL
                VoiceInstallError.STORAGE_OR_READ -> VoiceModelError.STORAGE_OR_READ
            }

        is ZipException -> VoiceModelError.INVALID_PACKAGE
        is SecurityException, is IOException -> VoiceModelError.STORAGE_OR_READ
        else -> VoiceModelError.UNAVAILABLE
    }
