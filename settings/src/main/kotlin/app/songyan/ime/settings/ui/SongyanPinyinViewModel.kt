package app.songyan.ime.settings.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.songyan.ime.packages.EngineFeatureReport.Availability
import app.songyan.ime.packages.SongyanPinyinScheme
import app.songyan.ime.packages.SongyanPinyinSettings
import app.songyan.ime.packages.SongyanPinyinSettings.ModelFileSpec
import app.songyan.ime.packages.SongyanPinyinSettings.PerformanceTier
import app.songyan.ime.settings.state.EngineFeaturesGateway
import app.songyan.ime.settings.state.EngineFeaturesHolder
import app.songyan.ime.settings.state.FeatureChangeResult
import app.songyan.ime.settings.state.SongyanPinyinGateway
import app.songyan.ime.settings.state.SongyanPinyinHolder
import app.songyan.ime.settings.state.TransferProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Missing model files that require user confirmation before downloading for [tier]. */
data class PendingTierDownload(
    val tier: PerformanceTier,
    val missingFiles: List<ModelFileSpec>,
) {
    val approxTotalBytes: Long get() = missingFiles.sumOf { it.approxBytes }
}

data class SongyanPinyinUiState(
    val loading: Boolean = true,
    val available: Boolean = false,
    val saving: Boolean = false,
    val saved: SongyanPinyinSettings = SongyanPinyinSettings.DEFAULT,
    val draft: SongyanPinyinSettings = SongyanPinyinSettings.DEFAULT,
    val userOwned: Set<SongyanPinyinSettings.FeatureGroup> = emptySet(),
    val installedGrammarFiles: Set<String> = emptySet(),
    val installedNeuralFiles: Set<String> = emptySet(),
    val downloadedManagedBytes: Long = 0L,
    val upgradePending: Boolean = false,
    val pendingTierDownload: PendingTierDownload? = null,
    val transfer: TransferProgress? = null,
    val cancellable: Boolean = false,
    val failure: String? = null,
    val failureRetryable: Boolean = false,
    val savedNotice: Boolean = false,
    val typoCorrection: Availability = Availability.UNSUPPORTED,
    val typoCorrectionOn: Boolean = false,
    val cantoneseLexiconSupported: Boolean = false,
) {
    val activeTier: PerformanceTier get() = saved.performanceTier

    val hasUnsavedChanges: Boolean
        get() = draft.normalized() != saved.normalized()

    val canReset: Boolean
        get() {
            val base =
                SongyanPinyinSettings.DEFAULT.copy(
                    performanceTier = saved.performanceTier,
                    neuralPrediction = saved.neuralPrediction,
                )
            return draft.normalized() != base || saved.normalized() != base
        }
}

/**
 * Edits and saves app-managed settings for `songyan-pinyin`.
 *
 * Non-tier toggles update visible state optimistically and coalesce consecutive edits within a
 * 600 ms debounce window into a single deployment, flushing any pending edits immediately when
 * leaving the screen. Performance tier changes check local model files first, ask for confirmation
 * before any download, and serialize with debounced saves so two deployments never run concurrently.
 */
class SongyanPinyinViewModel(
    private val gateway: SongyanPinyinGateway = SongyanPinyinHolder.current,
    private val featuresGateway: EngineFeaturesGateway = EngineFeaturesHolder.current,
    private val flushScope: CoroutineScope = defaultFlushScope,
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
) : ViewModel() {
    private val mutable = MutableStateFlow(SongyanPinyinUiState(loading = gateway.available))
    val uiState: StateFlow<SongyanPinyinUiState> = mutable.asStateFlow()

    private val operationMutex = Mutex()
    private var debounceJob: Job? = null
    private var currentSourceId: String? = null
    private var currentSchemaIds: List<String> = emptyList()
    private var lastRetryTier: PerformanceTier? = null
    private var lastFailedSettings: SongyanPinyinSettings? = null
    private var queuedFlushTarget: SongyanPinyinSettings? = null
    private var tierOperationActive: Boolean = false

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
        mutable.update { it.copy(loading = true, failure = null, failureRetryable = false) }
        viewModelScope.launch {
            val snapshot = gateway.load(sourceId, schemaIds)
            val featureSnapshot = featuresGateway.load(SongyanPinyinScheme.PRIMARY_SCHEMA_ID)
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
                        installedGrammarFiles = snapshot.installedGrammarFiles,
                        installedNeuralFiles = snapshot.installedNeuralFiles,
                        downloadedManagedBytes = snapshot.downloadedManagedBytes,
                        upgradePending = snapshot.upgradePending,
                        typoCorrection = featureSnapshot?.typoCorrection ?: Availability.UNSUPPORTED,
                        typoCorrectionOn = featureSnapshot?.typoCorrectionOn == true,
                        cantoneseLexiconSupported = snapshot.cantoneseLexiconSupported,
                    )
            }
        }
    }

    /** Silently refreshes installed model info after returning from manual model management. */
    fun refresh() {
        val sourceId = currentSourceId ?: return
        val state = mutable.value
        if (!gateway.available || !state.available || state.loading || state.saving) return
        viewModelScope.launch {
            val snapshot = gateway.load(sourceId, currentSchemaIds) ?: return@launch
            val normalized = snapshot.settings.normalized()
            mutable.update { current ->
                if (current.saving) {
                    current
                } else {
                    current.copy(
                        saved = normalized,
                        draft =
                            current.draft
                                .copy(
                                    performanceTier = normalized.performanceTier,
                                    neuralPrediction = normalized.neuralPrediction,
                                ).normalized(),
                        userOwned = snapshot.userOwned,
                        installedGrammarFiles = snapshot.installedGrammarFiles,
                        installedNeuralFiles = snapshot.installedNeuralFiles,
                        downloadedManagedBytes = snapshot.downloadedManagedBytes,
                        upgradePending = snapshot.upgradePending,
                        cantoneseLexiconSupported = snapshot.cantoneseLexiconSupported,
                    )
                }
            }
        }
    }

    /** Clears all downloaded app-managed models for Songyan Pinyin and resets tier to OFF. */
    fun clearManagedModels() {
        val sourceId = currentSourceId ?: return
        val state = mutable.value
        if (!state.available || tierOperationActive) return
        debounceJob?.cancel()
        debounceJob = null
        lastRetryTier = null
        lastFailedSettings = null
        tierOperationActive = true
        viewModelScope.launch {
            try {
                operationMutex.withLock {
                    flushPendingBeforeTierOpLocked(sourceId)
                    mutable.update {
                        it.copy(
                            saving = true,
                            cancellable = false,
                            transfer = null,
                            pendingTierDownload = null,
                            failure = null,
                            failureRetryable = false,
                            savedNotice = false,
                        )
                    }
                    val result = gateway.clearManagedModels(sourceId)
                    val refreshed = gateway.load(sourceId, currentSchemaIds)
                    when (result) {
                        FeatureChangeResult.Success -> {
                            val persisted =
                                refreshed?.settings?.normalized()
                                    ?: mutable.value.saved
                                        .copy(performanceTier = PerformanceTier.OFF)
                                        .normalized()
                            mutable.update { current ->
                                current.copy(
                                    saving = false,
                                    saved = persisted,
                                    draft =
                                        current.draft
                                            .copy(
                                                performanceTier = persisted.performanceTier,
                                            ).normalized(),
                                    userOwned = refreshed?.userOwned ?: current.userOwned,
                                    installedGrammarFiles = refreshed?.installedGrammarFiles ?: emptySet(),
                                    installedNeuralFiles = refreshed?.installedNeuralFiles ?: emptySet(),
                                    downloadedManagedBytes = refreshed?.downloadedManagedBytes ?: 0L,
                                    upgradePending = refreshed?.upgradePending ?: false,
                                    savedNotice = true,
                                )
                            }
                        }
                        is FeatureChangeResult.Failure -> {
                            mutable.update { current ->
                                val persisted = refreshed?.settings?.normalized() ?: current.saved
                                current.copy(
                                    saving = false,
                                    saved = persisted,
                                    draft =
                                        current.draft
                                            .copy(
                                                performanceTier = persisted.performanceTier,
                                            ).normalized(),
                                    installedGrammarFiles =
                                        refreshed?.installedGrammarFiles ?: current.installedGrammarFiles,
                                    installedNeuralFiles =
                                        refreshed?.installedNeuralFiles ?: current.installedNeuralFiles,
                                    downloadedManagedBytes =
                                        refreshed?.downloadedManagedBytes ?: current.downloadedManagedBytes,
                                    upgradePending = refreshed?.upgradePending ?: current.upgradePending,
                                    failure = result.message,
                                    failureRetryable = false,
                                    savedNotice = false,
                                )
                            }
                        }
                    }
                }
            } finally {
                tierOperationActive = false
            }
        }
    }

    /** Toggles adjacent-key typo correction (26-key) exclusively for Songyan Pinyin. */
    fun setTypoCorrection(enabled: Boolean) {
        val state = mutable.value
        if (!state.available || tierOperationActive || state.typoCorrection != Availability.AVAILABLE) return
        if (enabled == state.typoCorrectionOn) return
        val sourceId = currentSourceId
        debounceJob?.cancel()
        debounceJob = null
        tierOperationActive = true
        viewModelScope.launch {
            try {
                operationMutex.withLock {
                    if (sourceId != null) {
                        flushPendingBeforeTierOpLocked(sourceId)
                    }
                    mutable.update {
                        it.copy(
                            saving = true,
                            cancellable = false,
                            transfer = null,
                            failure = null,
                            failureRetryable = false,
                            savedNotice = false,
                        )
                    }
                    val result = featuresGateway.setTypoCorrection(enabled)
                    val refreshed = featuresGateway.load(SongyanPinyinScheme.PRIMARY_SCHEMA_ID)
                    when (result) {
                        FeatureChangeResult.Success ->
                            mutable.update { current ->
                                current.copy(
                                    saving = false,
                                    typoCorrection = refreshed?.typoCorrection ?: current.typoCorrection,
                                    typoCorrectionOn = refreshed?.typoCorrectionOn ?: enabled,
                                    savedNotice = true,
                                )
                            }
                        is FeatureChangeResult.Failure ->
                            mutable.update { current ->
                                current.copy(
                                    saving = false,
                                    typoCorrection = refreshed?.typoCorrection ?: current.typoCorrection,
                                    typoCorrectionOn = refreshed?.typoCorrectionOn ?: current.typoCorrectionOn,
                                    failure = result.message,
                                    failureRetryable = false,
                                    savedNotice = false,
                                )
                            }
                    }
                }
            } finally {
                tierOperationActive = false
            }
        }
    }

    /**
     * Handles a user selection of [tier] on the 4-tier slider:
     * - If all required model files are already on disk (or [tier] is [PerformanceTier.OFF]),
     *   applies immediately with zero network prompt.
     * - Otherwise opens a confirmation dialog listing the missing files and approximate size.
     */
    fun selectPerformanceTier(tier: PerformanceTier) {
        val state = mutable.value
        if (!state.available || tierOperationActive) return
        if (tier == state.activeTier) {
            mutable.update { it.copy(pendingTierDownload = null) }
            return
        }
        val missing =
            tier.missingFiles(
                state.installedGrammarFiles,
                state.installedNeuralFiles,
            )
        if (missing.isEmpty()) {
            applyPerformanceTier(tier, downloadsNeeded = false)
        } else {
            mutable.update {
                it.copy(
                    pendingTierDownload = PendingTierDownload(tier = tier, missingFiles = missing),
                    failure = null,
                    failureRetryable = false,
                    savedNotice = false,
                )
            }
        }
    }

    /**
     * Upgrades or repairs the currently active non-OFF tier in place when [SongyanPinyinUiState.upgradePending]
     * is true.
     */
    fun requestUpgradeCurrentTier() {
        val state = mutable.value
        if (!state.available || tierOperationActive || !state.upgradePending) return
        val tier = state.activeTier
        if (tier == PerformanceTier.OFF) return
        val missing =
            tier.missingFiles(
                state.installedGrammarFiles,
                state.installedNeuralFiles,
            )
        if (missing.isEmpty()) {
            applyPerformanceTier(tier, downloadsNeeded = false)
        } else {
            mutable.update {
                it.copy(
                    pendingTierDownload = PendingTierDownload(tier = tier, missingFiles = missing),
                    failure = null,
                    failureRetryable = false,
                    savedNotice = false,
                )
            }
        }
    }

    fun dismissTierDownloadDialog() {
        mutable.update { it.copy(pendingTierDownload = null) }
    }

    fun confirmTierDownload() {
        val pending = mutable.value.pendingTierDownload ?: return
        mutable.update { it.copy(pendingTierDownload = null) }
        applyPerformanceTier(pending.tier, downloadsNeeded = true)
    }

    fun retryFailure() {
        if (lastRetryTier != null) {
            retryTierChange()
            return
        }
        val failed = lastFailedSettings ?: return
        val sourceId = currentSourceId ?: return
        val state = mutable.value
        if (!state.available || state.saving || tierOperationActive) return
        val target =
            failed
                .copy(
                    performanceTier = state.saved.performanceTier,
                    neuralPrediction = state.saved.neuralPrediction,
                ).normalized()
        debounceJob?.cancel()
        debounceJob = null
        mutable.update {
            it.copy(
                draft = target,
                failure = null,
                failureRetryable = false,
                savedNotice = false,
            )
        }
        enqueueDebouncedSave(sourceId, target)
    }

    fun retryTierChange() {
        val tier = lastRetryTier ?: return
        val state = mutable.value
        if (!state.available || tierOperationActive) return
        val missing =
            tier.missingFiles(
                state.installedGrammarFiles,
                state.installedNeuralFiles,
            )
        applyPerformanceTier(tier, downloadsNeeded = missing.isNotEmpty())
    }

    fun cancelTierDownload() {
        gateway.cancelDownload()
    }

    /** Toggles language-model next-word prediction immediately when a model tier is active. */
    fun setNeuralPrediction(enabled: Boolean) {
        val sourceId = currentSourceId ?: return
        val state = mutable.value
        if (!state.available || tierOperationActive) return
        if (enabled == state.saved.neuralPrediction) return
        debounceJob?.cancel()
        debounceJob = null
        lastFailedSettings = null
        tierOperationActive = true
        viewModelScope.launch {
            try {
                operationMutex.withLock {
                    flushPendingBeforeTierOpLocked(sourceId)
                    mutable.update {
                        it.copy(
                            saving = true,
                            cancellable = false,
                            transfer = null,
                            failure = null,
                            failureRetryable = false,
                            savedNotice = false,
                        )
                    }
                    val result = gateway.setNeuralPrediction(sourceId, enabled)
                    val refreshed = gateway.load(sourceId, currentSchemaIds)
                    when (result) {
                        FeatureChangeResult.Success -> {
                            val persisted =
                                refreshed?.settings?.normalized()
                                    ?: mutable.value.saved
                                        .copy(neuralPrediction = enabled)
                                        .normalized()
                            mutable.update { current ->
                                current.copy(
                                    saving = false,
                                    saved = persisted,
                                    draft =
                                        current.draft
                                            .copy(
                                                neuralPrediction = persisted.neuralPrediction,
                                            ).normalized(),
                                    userOwned = refreshed?.userOwned ?: current.userOwned,
                                    installedGrammarFiles =
                                        refreshed?.installedGrammarFiles ?: current.installedGrammarFiles,
                                    installedNeuralFiles =
                                        refreshed?.installedNeuralFiles ?: current.installedNeuralFiles,
                                    downloadedManagedBytes =
                                        refreshed?.downloadedManagedBytes ?: current.downloadedManagedBytes,
                                    upgradePending = refreshed?.upgradePending ?: current.upgradePending,
                                    savedNotice = true,
                                )
                            }
                        }
                        is FeatureChangeResult.Failure -> {
                            mutable.update { current ->
                                val persisted = refreshed?.settings?.normalized() ?: current.saved
                                current.copy(
                                    saving = false,
                                    saved = persisted,
                                    draft =
                                        current.draft
                                            .copy(
                                                neuralPrediction = persisted.neuralPrediction,
                                            ).normalized(),
                                    failure = result.message,
                                    failureRetryable = false,
                                    savedNotice = false,
                                )
                            }
                        }
                    }
                }
            } finally {
                tierOperationActive = false
            }
        }
    }

    private fun applyPerformanceTier(
        tier: PerformanceTier,
        downloadsNeeded: Boolean,
    ) {
        val sourceId = currentSourceId ?: return
        val state = mutable.value
        if (!state.available || tierOperationActive) return
        debounceJob?.cancel()
        debounceJob = null
        lastRetryTier = null
        lastFailedSettings = null
        tierOperationActive = true
        viewModelScope.launch {
            try {
                operationMutex.withLock {
                    flushPendingBeforeTierOpLocked(sourceId)
                    mutable.update {
                        it.copy(
                            saving = true,
                            cancellable = downloadsNeeded,
                            transfer = if (downloadsNeeded) TransferProgress(0L, null) else null,
                            pendingTierDownload = null,
                            failure = null,
                            failureRetryable = false,
                            savedNotice = false,
                        )
                    }
                    val result =
                        gateway.applyPerformanceTier(sourceId, tier) { progress ->
                            mutable.update { current ->
                                if (current.saving) current.copy(transfer = progress) else current
                            }
                        }
                    val refreshed = gateway.load(sourceId, currentSchemaIds)
                    when (result) {
                        FeatureChangeResult.Success -> {
                            val persisted =
                                refreshed?.settings?.normalized()
                                    ?: mutable.value.saved
                                        .copy(performanceTier = tier)
                                        .normalized()
                            mutable.update { current ->
                                current.copy(
                                    saving = false,
                                    cancellable = false,
                                    transfer = null,
                                    saved = persisted,
                                    draft =
                                        current.draft
                                            .copy(
                                                performanceTier = persisted.performanceTier,
                                            ).normalized(),
                                    userOwned = refreshed?.userOwned ?: current.userOwned,
                                    installedGrammarFiles =
                                        refreshed?.installedGrammarFiles ?: current.installedGrammarFiles,
                                    installedNeuralFiles =
                                        refreshed?.installedNeuralFiles ?: current.installedNeuralFiles,
                                    downloadedManagedBytes =
                                        refreshed?.downloadedManagedBytes ?: current.downloadedManagedBytes,
                                    upgradePending = refreshed?.upgradePending ?: current.upgradePending,
                                    savedNotice = true,
                                )
                            }
                        }
                        is FeatureChangeResult.Failure -> {
                            if (result.retryable) lastRetryTier = tier
                            mutable.update { current ->
                                val persisted = refreshed?.settings?.normalized() ?: current.saved
                                current.copy(
                                    saving = false,
                                    cancellable = false,
                                    transfer = null,
                                    saved = persisted,
                                    draft =
                                        current.draft
                                            .copy(
                                                performanceTier = persisted.performanceTier,
                                            ).normalized(),
                                    installedGrammarFiles =
                                        refreshed?.installedGrammarFiles ?: current.installedGrammarFiles,
                                    installedNeuralFiles =
                                        refreshed?.installedNeuralFiles ?: current.installedNeuralFiles,
                                    downloadedManagedBytes =
                                        refreshed?.downloadedManagedBytes ?: current.downloadedManagedBytes,
                                    upgradePending = refreshed?.upgradePending ?: current.upgradePending,
                                    failure = result.message,
                                    failureRetryable = result.retryable,
                                    savedNotice = false,
                                )
                            }
                        }
                    }
                }
            } finally {
                tierOperationActive = false
            }
        }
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

    fun setCantoneseLexicon(enabled: Boolean) {
        if (!mutable.value.cantoneseLexiconSupported && enabled) return
        updateDraft { it.copy(cantoneseLexicon = enabled) }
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

    /**
     * Immediately resets all non-tier preferences to defaults and persists/deploys them while
     * preserving the active performance tier and neural prediction state.
     */
    fun resetToDefaults() {
        val sourceId = currentSourceId ?: return
        val state = mutable.value
        if (!state.available || state.saving || tierOperationActive || !state.canReset) return
        debounceJob?.cancel()
        debounceJob = null
        lastRetryTier = null
        lastFailedSettings = null
        val target =
            SongyanPinyinSettings.DEFAULT
                .copy(
                    performanceTier = state.saved.performanceTier,
                    neuralPrediction = state.saved.neuralPrediction,
                ).normalized()
        mutable.update {
            it.copy(
                draft = target,
                failure = null,
                failureRetryable = false,
                savedNotice = false,
            )
        }
        enqueueDebouncedSave(sourceId, target)
    }

    /** Immediately flushes any pending debounced save on the non-cancellable [flushScope]. */
    fun flushPendingSave() {
        debounceJob?.cancel()
        debounceJob = null
        val sourceId = currentSourceId ?: return
        val state = mutable.value
        if (!state.available || !state.hasUnsavedChanges) return
        val target =
            state.draft
                .copy(
                    performanceTier = state.saved.performanceTier,
                    neuralPrediction = state.saved.neuralPrediction,
                ).normalized()
        if (queuedFlushTarget == target) return
        queuedFlushTarget = target
        enqueueDebouncedSave(sourceId, target)
    }

    override fun onCleared() {
        flushPendingSave()
        super.onCleared()
    }

    fun dismissFailure() {
        lastRetryTier = null
        lastFailedSettings = null
        mutable.update { it.copy(failure = null, failureRetryable = false) }
    }

    fun dismissSavedNotice() {
        mutable.update { it.copy(savedNotice = false) }
    }

    private fun updateDraft(transform: (SongyanPinyinSettings) -> SongyanPinyinSettings) {
        val current = mutable.value
        if (current.saving || tierOperationActive || !current.available) return
        val nextDraft = transform(current.draft).normalized()
        lastRetryTier = null
        lastFailedSettings = null
        queuedFlushTarget = null
        mutable.update { state ->
            if (state.saving || !state.available) {
                state
            } else {
                state.copy(
                    draft = nextDraft,
                    failure = null,
                    failureRetryable = false,
                    savedNotice = false,
                )
            }
        }
        scheduleDebouncedSave()
    }

    private fun scheduleDebouncedSave() {
        debounceJob?.cancel()
        debounceJob = null
        val sourceId = currentSourceId ?: return
        val state = mutable.value
        if (!state.available || !state.hasUnsavedChanges) return
        debounceJob =
            viewModelScope.launch {
                delay(debounceMs)
                debounceJob = null
                enqueueDebouncedSave(sourceId, requestedTarget = null)
            }
    }

    private fun enqueueDebouncedSave(
        sourceId: String,
        requestedTarget: SongyanPinyinSettings?,
    ) {
        flushScope.launch {
            operationMutex.withLock {
                performSaveLocked(sourceId, requestedTarget)
            }
        }
    }

    private suspend fun flushPendingBeforeTierOpLocked(sourceId: String) {
        debounceJob?.cancel()
        debounceJob = null
        val state = mutable.value
        if (!state.available || !state.hasUnsavedChanges) return
        performSaveLocked(sourceId, requestedTarget = null)
    }

    private suspend fun performSaveLocked(
        sourceId: String,
        requestedTarget: SongyanPinyinSettings?,
    ) {
        val state = mutable.value
        if (!state.available) {
            queuedFlushTarget = null
            return
        }
        val target =
            (requestedTarget ?: state.draft)
                .copy(
                    performanceTier = state.saved.performanceTier,
                    neuralPrediction = state.saved.neuralPrediction,
                ).normalized()
        queuedFlushTarget = null
        if (target == state.saved.normalized()) return
        mutable.update { it.copy(saving = true, failure = null, failureRetryable = false, savedNotice = false) }
        when (val result = gateway.save(sourceId, target)) {
            FeatureChangeResult.Success -> {
                val refreshed = gateway.load(sourceId, currentSchemaIds)
                val persisted = refreshed?.settings?.normalized() ?: target
                lastFailedSettings = null
                mutable.update {
                    it.copy(
                        saving = false,
                        saved = persisted,
                        draft = persisted,
                        userOwned = refreshed?.userOwned ?: it.userOwned,
                        installedGrammarFiles = refreshed?.installedGrammarFiles ?: it.installedGrammarFiles,
                        installedNeuralFiles = refreshed?.installedNeuralFiles ?: it.installedNeuralFiles,
                        downloadedManagedBytes = refreshed?.downloadedManagedBytes ?: it.downloadedManagedBytes,
                        upgradePending = refreshed?.upgradePending ?: it.upgradePending,
                        savedNotice = true,
                    )
                }
            }
            is FeatureChangeResult.Failure -> {
                lastFailedSettings = target
                lastRetryTier = null
                mutable.update {
                    it.copy(
                        saving = false,
                        draft = it.saved,
                        failure = result.message,
                        failureRetryable = true,
                        savedNotice = false,
                    )
                }
            }
        }
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 600L
        private val defaultFlushScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }

    class Factory(
        private val gateway: SongyanPinyinGateway = SongyanPinyinHolder.current,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = SongyanPinyinViewModel(gateway) as T
    }
}
