package app.songyan.ime.settings.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.songyan.ime.appearance.SkinDefinition
import app.songyan.ime.settings.state.AppearanceFailure
import app.songyan.ime.settings.state.AppearanceSettingsHolder
import app.songyan.ime.settings.state.AppearanceSettingsSource
import app.songyan.ime.settings.state.AppearanceSettingsState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Draft and persistence state for the appearance editor. */
data class AppearanceEditorState(
    val initialSkin: SkinDefinition,
    val initialName: String = "",
    val draftSkin: SkinDefinition = initialSkin,
    val draftName: String = initialName,
    val saving: Boolean = false,
    val saved: Boolean = false,
) {
    val hasChanges: Boolean
        get() = draftSkin != initialSkin || draftName.trim() != initialName.trim()
}

/**
 * Owns the appearance editor's unsaved draft across configuration changes. Skins are kept in
 * memory on the [ViewModel] rather than in `SavedStateHandle` bundles because image-backed skins
 * can reach [SkinDefinition.MAX_BYTES_WITH_IMAGE] (2 MiB).
 */
class AppearanceEditorViewModel(
    private val source: AppearanceSettingsSource,
) : ViewModel() {
    val sourceState: StateFlow<AppearanceSettingsState> = source.state

    private val mutableUiState =
        MutableStateFlow(
            AppearanceEditorState(
                initialSkin =
                    source.state.value.skin
                        .normalized(),
            ),
        )
    val uiState: StateFlow<AppearanceEditorState> = mutableUiState.asStateFlow()

    private val mutableFailure = MutableStateFlow<AppearanceFailure?>(null)

    /** The failure to surface once, or null; the screen shows it and consumes it. */
    val failure: StateFlow<AppearanceFailure?> = mutableFailure.asStateFlow()

    private var initialized = false
    private var initializedThemeId: String? = null
    private var initializedAvailable = false

    fun refresh() {
        source.refresh()
    }

    /**
     * Seeds [AppearanceEditorState.initialSkin] and [AppearanceEditorState.initialName] once for
     * the active theme so subsequent [refresh] calls (for example after a configuration change) do
     * not overwrite unsaved edits.
     */
    fun initializeIfNeeded(
        themeId: String?,
        available: Boolean,
        baselineName: String,
        baselineSkin: SkinDefinition,
    ) {
        val current = mutableUiState.value
        val shouldInitialize =
            !initialized ||
                (!initializedAvailable && available && !current.hasChanges) ||
                (initializedAvailable && available && initializedThemeId != themeId && !current.hasChanges)
        if (!shouldInitialize) return

        val normalized = baselineSkin.normalized()
        initialized = true
        initializedThemeId = themeId
        initializedAvailable = available
        mutableUiState.update {
            it.copy(
                initialSkin = normalized,
                initialName = baselineName,
                draftSkin = normalized,
                draftName = baselineName,
            )
        }
    }

    fun updateName(name: String) {
        mutableUiState.update { it.copy(draftName = name) }
    }

    fun updateSkin(transform: (SkinDefinition) -> SkinDefinition) {
        mutableUiState.update { it.copy(draftSkin = transform(it.draftSkin)) }
    }

    fun updateVariant(
        dark: Boolean,
        transform: (SkinDefinition.Variant) -> SkinDefinition.Variant,
    ) {
        updateSkin { skin ->
            val current = (if (dark) skin.variants.dark else skin.variants.light) ?: SkinDefinition.Variant()
            val next = transform(current)
            if (dark) {
                skin.copy(variants = skin.variants.copy(dark = next))
            } else {
                skin.copy(variants = skin.variants.copy(light = next))
            }
        }
    }

    fun updateColor(
        dark: Boolean,
        key: String,
        hex: String,
    ) {
        updateVariant(dark) { variant ->
            val map = variant.colors.orEmpty().toMutableMap()
            map[key] = hex
            val nextBg =
                if (key == "panel" && (variant.background == null || variant.background?.type == "solid")) {
                    SkinDefinition.Background(type = "solid", color = hex)
                } else {
                    variant.background
                }
            variant.copy(colors = map, background = nextBg)
        }
    }

    fun reset() {
        mutableUiState.update { state ->
            if (state.saving) {
                state
            } else {
                state.copy(
                    draftSkin = state.initialSkin,
                    draftName = state.initialName,
                )
            }
        }
    }

    fun discard() {
        reset()
    }

    fun save() {
        val snapshot = mutableUiState.value
        if (snapshot.saving) return
        val normalized = snapshot.draftSkin.normalized()
        val nameOverride = snapshot.draftName.trim().takeIf { it.isNotEmpty() }
        mutableUiState.update { it.copy(saving = true, saved = false) }
        viewModelScope.launch {
            val ok =
                try {
                    source.updateSkin(normalized, nameOverride)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    false
                }
            if (ok) {
                mutableUiState.update {
                    it.copy(
                        initialSkin = normalized,
                        initialName = snapshot.draftName,
                        draftSkin = normalized,
                        saving = false,
                        saved = true,
                    )
                }
            } else {
                mutableUiState.update { it.copy(saving = false) }
                mutableFailure.value = AppearanceFailure.APPLY_FAILED
            }
        }
    }

    fun consumeSaved() {
        mutableUiState.update { it.copy(saved = false) }
    }

    fun consumeFailure() {
        mutableFailure.value = null
    }

    /** Builds the view model against the process-wide bridge holder. */
    class Factory : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(
            modelClass: Class<T>,
            extras: CreationExtras,
        ): T {
            @Suppress("UNCHECKED_CAST")
            return AppearanceEditorViewModel(AppearanceSettingsHolder.current) as T
        }
    }
}
