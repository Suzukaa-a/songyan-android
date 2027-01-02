package app.songyan.ime.settings.ui

import android.content.Intent
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.songyan.ime.settings.state.RimeConfigEditResult
import app.songyan.ime.settings.state.RimeConfigFileResult
import app.songyan.ime.settings.state.RimeConfigGateway
import app.songyan.ime.settings.state.RimeConfigHolder
import app.songyan.ime.settings.state.RimeConfigSaveResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/** Why a save did not happen; the text stays as typed. */
data class RimeFileSaveError(
    val text: String?,
)

data class RimeFileEditorState(
    val loading: Boolean = true,
    /** The file could not be opened; [loadFailure] is already localized, null for generic copy. */
    val failed: Boolean = false,
    val loadFailure: String? = null,
    /** The input method's name; null for the settings every input method shares. */
    val title: String? = null,
    val fileName: String = "",
    val text: String = "",
    /** What the file holds on disk (or opened with); [text] differs by the unsaved edits. */
    val baseline: String = "",
    val saving: Boolean = false,
    val error: RimeFileSaveError? = null,
    /** The last save went through, until the next edit. */
    val saved: Boolean = false,
    /** Intents to open the file in another app, until the screen has tried them. */
    val externalIntents: List<Intent>? = null,
    /** Something said once: no app to open the file with, or why it could not be made ready. */
    val notice: EditorNotice? = null,
    val externalConflict: String? = null,
) {
    val dirty: Boolean get() = text != baseline
}

sealed interface EditorNotice {
    data object NoEditor : EditorNotice

    data class Failure(
        val text: String?,
    ) : EditorNotice
}

/**
 * The in-app editor for one of the user's configuration files (an input method's `xxx.custom.yaml`
 * or the shared `default.custom.yaml`). The file is read and saved by the app module off the main
 * thread; a refused save leaves the text as typed and preserves the original error.
 */
class RimeFileEditorViewModel(
    private val gateway: RimeConfigGateway,
    private val key: String,
    private val grammarExample: Boolean,
    private val savedState: SavedStateHandle = SavedStateHandle(),
    private val drafts: EditorDraftStore? = null,
) : ViewModel() {
    private val mutable = MutableStateFlow(RimeFileEditorState())
    val uiState: StateFlow<RimeFileEditorState> = mutable.asStateFlow()

    private var externalPending: Boolean
        get() = savedState["externalPending"] ?: false
        set(value) {
            savedState["externalPending"] = value
        }

    private var loadJob: Job? = null

    init {
        reload()
        viewModelScope.launch {
            mutable.distinctUntilChangedBy { Triple(it.loading, it.text, it.baseline) }.collectLatest { state ->
                if (!state.loading && !state.failed) {
                    delay(250)
                    writeDraft(state)
                }
            }
        }
    }

    fun reload() {
        loadJob?.cancel()
        mutable.update { it.copy(loading = true, failed = false, loadFailure = null) }
        loadJob =
            viewModelScope.launch {
                val restored = drafts?.restore { it.readConfigDraft() }
                when (val result = gateway.loadFile(key, grammarExample)) {
                    is RimeConfigFileResult.Loaded ->
                        mutable.update {
                            it.copy(
                                loading = false,
                                failed = false,
                                loadFailure = null,
                                title = result.title,
                                fileName = result.fileName,
                                text = restored ?: result.text,
                                baseline = result.text,
                            )
                        }
                    is RimeConfigFileResult.Failure ->
                        mutable.update { it.copy(loading = false, failed = true, loadFailure = result.message) }
                }
                onResume()
            }
    }

    fun edit(text: String) = mutable.update { it.copy(text = text, error = null, saved = false) }

    fun discardDraft() {
        mutable.update { it.copy(text = it.baseline) }
        persistDraft()
    }

    fun persistDraft() {
        val state = mutable.value
        if (!state.loading && !state.failed) writeDraft(state)
    }

    private fun writeDraft(state: RimeFileEditorState) {
        drafts?.persist { it.writeConfigDraft(state.text.takeIf { state.dirty }) }
    }

    override fun onCleared() {
        persistDraft()
        drafts?.close()
    }

    fun onResume() {
        if (!externalPending || mutable.value.loading) return
        externalPending = false
        viewModelScope.launch {
            when (val result = gateway.loadFile(key, false)) {
                is RimeConfigFileResult.Loaded ->
                    mutable.update {
                        if (it.dirty && result.text != it.baseline && result.text != it.text) {
                            it.copy(externalConflict = result.text, saved = false)
                        } else {
                            it.copy(
                                text = if (it.dirty) it.text else result.text,
                                baseline = result.text,
                                saved = false,
                            )
                        }
                    }
                is RimeConfigFileResult.Failure ->
                    mutable.update {
                        it.copy(
                            notice = EditorNotice.Failure(result.message),
                        )
                    }
            }
        }
    }

    fun resolveExternalConflict(loadFile: Boolean) {
        mutable.update { state ->
            val external = state.externalConflict ?: return@update state
            state.copy(
                text = if (loadFile) external else state.text,
                baseline = external,
                externalConflict = null,
                error = null,
                saved = false,
            )
        }
        persistDraft()
    }

    fun save() {
        val current = mutable.value
        if (current.externalConflict != null) return
        if (current.loading || current.failed || current.saving || !current.dirty) return
        mutable.update { it.copy(saving = true, error = null) }
        val text = current.text
        viewModelScope.launch {
            val result = gateway.saveFile(key, text)
            mutable.update {
                when (result) {
                    RimeConfigSaveResult.Saved -> it.copy(saving = false, baseline = text, saved = it.text == text)
                    is RimeConfigSaveResult.Failure ->
                        it.copy(saving = false, error = RimeFileSaveError(result.message))
                }
            }
        }
    }

    /** Opens the file in another app; the saved file is what opens, not the unsaved text. */
    fun openElsewhere() {
        if (mutable.value.dirty || mutable.value.saving || mutable.value.externalConflict != null) return
        viewModelScope.launch {
            when (val result = gateway.externalEditIntents(key)) {
                is RimeConfigEditResult.Ready -> mutable.update { it.copy(externalIntents = result.intents) }
                is RimeConfigEditResult.Failure ->
                    mutable.update { it.copy(notice = EditorNotice.Failure(result.message)) }
            }
        }
    }

    /** The screen tried the intents; [opened] says whether one worked. */
    fun externalLaunched(opened: Boolean) {
        externalPending = opened
        mutable.update {
            it.copy(externalIntents = null, notice = if (opened) it.notice else EditorNotice.NoEditor)
        }
    }

    fun noticeShown() = mutable.update { it.copy(notice = null) }

    companion object {
        fun factory(
            key: String,
            grammarExample: Boolean,
            gateway: RimeConfigGateway = RimeConfigHolder.current,
        ): ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    val application = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]
                    val savedState = createSavedStateHandle()
                    RimeFileEditorViewModel(
                        gateway,
                        key,
                        grammarExample,
                        savedState,
                        application?.let {
                            EditorDraftStore(File(it.applicationInfo.dataDir, "no_backup"), savedState)
                        },
                    )
                }
            }
    }
}
