package app.songyan.ime.settings.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.songyan.ime.packages.SongyanPinyinSettings
import app.songyan.ime.settings.state.FeatureChangeResult
import app.songyan.ime.settings.state.SongyanPinyinGateway
import app.songyan.ime.settings.state.SongyanPinyinHolder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SongyanPinyinUiState(
    val loading: Boolean = true,
    val available: Boolean = false,
    val saving: Boolean = false,
    val saved: SongyanPinyinSettings = SongyanPinyinSettings.DEFAULT,
    val draft: SongyanPinyinSettings = SongyanPinyinSettings.DEFAULT,
    val userOwned: Set<SongyanPinyinSettings.FeatureGroup> = emptySet(),
    val failure: String? = null,
    val savedNotice: Boolean = false,
) {
    val hasUnsavedChanges: Boolean
        get() = draft.normalized() != saved.normalized()

    val canReset: Boolean
        get() = !draft.isDefault || !saved.isDefault
}

/**
 * Edits and saves app-managed settings for `songyan-pinyin`.
 *
 * Multiple toggles are batched into one draft and saved in a single deployment so switching
 * several fuzzy pairs or switches never triggers redundant recompilations.
 */
class SongyanPinyinViewModel(
    private val gateway: SongyanPinyinGateway = SongyanPinyinHolder.current,
) : ViewModel() {
    private val mutable = MutableStateFlow(SongyanPinyinUiState(loading = gateway.available))
    val uiState: StateFlow<SongyanPinyinUiState> = mutable.asStateFlow()

    private var currentSourceId: String? = null
    private var currentSchemaIds: List<String> = emptyList()

    fun load(
        sourceId: String,
        schemaIds: List<String>,
    ) {
        currentSourceId = sourceId
        currentSchemaIds = schemaIds
        if (!gateway.available) {
            mutable.value = SongyanPinyinUiState(loading = false, available = false)
            return
        }
        mutable.update { it.copy(loading = true, failure = null) }
        viewModelScope.launch {
            val snapshot = gateway.load(sourceId, schemaIds)
            if (snapshot == null) {
                mutable.value = SongyanPinyinUiState(loading = false, available = false)
            } else {
                val normalized = snapshot.settings.normalized()
                mutable.value =
                    SongyanPinyinUiState(
                        loading = false,
                        available = true,
                        saved = normalized,
                        draft = normalized,
                        userOwned = snapshot.userOwned,
                    )
            }
        }
    }

    fun toggleFuzzyPair(pairId: String) {
        if (SongyanPinyinSettings.FuzzyPair.byId(pairId) == null) return
        updateDraft { current ->
            val next = current.fuzzyPairs.toMutableSet()
            if (!next.add(pairId)) next.remove(pairId)
            current.copy(fuzzyPairs = next.toList()).normalized()
        }
    }

    fun applyCommonFuzzyPreset() {
        updateDraft { current ->
            current.copy(fuzzyPairs = SongyanPinyinSettings.FuzzyPair.COMMON_IDS.toList()).normalized()
        }
    }

    fun clearFuzzyPairs() {
        updateDraft { current -> current.copy(fuzzyPairs = emptyList()) }
    }

    fun setScriptMode(mode: SongyanPinyinSettings.ScriptMode) {
        updateDraft { it.copy(scriptMode = mode) }
    }

    fun setTaiwanPhrases(enabled: Boolean) {
        updateDraft { it.copy(taiwanPhrases = enabled) }
    }

    fun setFullShape(enabled: Boolean) {
        updateDraft { it.copy(fullShape = enabled) }
    }

    fun setEnglishMixed(enabled: Boolean) {
        updateDraft { it.copy(englishMixed = enabled) }
    }

    fun setEmojiEnabled(enabled: Boolean) {
        updateDraft { it.copy(emojiEnabled = enabled) }
    }

    fun setPunctuationMode(mode: SongyanPinyinSettings.PunctuationMode) {
        updateDraft { it.copy(punctuationMode = mode) }
    }

    fun setPairedPunctuationStyle(style: SongyanPinyinSettings.PairedPunctuationStyle) {
        updateDraft { it.copy(pairedPunctuationStyle = style) }
    }

    fun setQuickDateTime(enabled: Boolean) {
        updateDraft { it.copy(quickDateTime = enabled) }
    }

    fun resetDraftToDefaults() {
        updateDraft { SongyanPinyinSettings.DEFAULT }
    }

    fun save() {
        val sourceId = currentSourceId ?: return
        val state = mutable.value
        if (!state.available || state.saving || !state.hasUnsavedChanges) return
        val target = state.draft.normalized()
        mutable.update { it.copy(saving = true, failure = null, savedNotice = false) }
        viewModelScope.launch {
            when (val result = gateway.save(sourceId, target)) {
                FeatureChangeResult.Success -> {
                    val refreshed = gateway.load(sourceId, currentSchemaIds)
                    val persisted = refreshed?.settings?.normalized() ?: target
                    mutable.update {
                        it.copy(
                            saving = false,
                            saved = persisted,
                            draft = persisted,
                            userOwned = refreshed?.userOwned ?: it.userOwned,
                            savedNotice = true,
                        )
                    }
                }
                is FeatureChangeResult.Failure -> {
                    mutable.update {
                        it.copy(
                            saving = false,
                            failure = result.message,
                            savedNotice = false,
                        )
                    }
                }
            }
        }
    }

    fun dismissFailure() {
        mutable.update { it.copy(failure = null) }
    }

    fun dismissSavedNotice() {
        mutable.update { it.copy(savedNotice = false) }
    }

    private fun updateDraft(transform: (SongyanPinyinSettings) -> SongyanPinyinSettings) {
        mutable.update { state ->
            if (state.saving || !state.available) {
                state
            } else {
                state.copy(draft = transform(state.draft).normalized(), savedNotice = false)
            }
        }
    }

    class Factory(
        private val gateway: SongyanPinyinGateway = SongyanPinyinHolder.current,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = SongyanPinyinViewModel(gateway) as T
    }
}
