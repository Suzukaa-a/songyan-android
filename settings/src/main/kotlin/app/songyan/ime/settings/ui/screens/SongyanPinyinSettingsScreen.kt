package app.songyan.ime.settings.ui.screens

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.songyan.ime.packages.ModelLoadFailure
import app.songyan.ime.packages.SongyanPinyinPatchContract
import app.songyan.ime.packages.SongyanPinyinSettings.FeatureGroup
import app.songyan.ime.packages.SongyanPinyinSettings.ModelFileSpec
import app.songyan.ime.packages.SongyanPinyinSettings.PairedPunctuationStyle
import app.songyan.ime.packages.SongyanPinyinSettings.PerformanceTier
import app.songyan.ime.packages.SongyanPinyinSettings.PunctuationMode
import app.songyan.ime.packages.SongyanPinyinSettings.ScriptMode
import app.songyan.ime.settings.R
import app.songyan.ime.settings.state.DegradedModelNotice
import app.songyan.ime.settings.state.downloadSizeLabel
import app.songyan.ime.settings.ui.PendingRepairDownload
import app.songyan.ime.settings.ui.PendingTierDownload
import app.songyan.ime.settings.ui.SongyanPinyinUiState
import app.songyan.ime.settings.ui.SongyanPinyinViewModel
import app.songyan.ime.settings.ui.components.DetailRow
import app.songyan.ime.settings.ui.components.SectionHeader
import app.songyan.ime.settings.ui.components.SettingsRow
import app.songyan.ime.settings.ui.components.SettingsScaffold
import app.songyan.ime.settings.ui.components.SwitchRow
import app.songyan.ime.settings.ui.components.TransferIndicator
import kotlin.math.roundToInt

/**
 * Dedicated Material 3 settings screen for the `songyan-pinyin` scheme package.
 *
 * Only opened when the viewed scheme package passes [app.songyan.ime.packages.SongyanPinyinScheme.isSongyanPinyin].
 * Features the 4-tier on-device model performance slider (with on-demand download confirmation when
 * required files are missing) plus non-destructive toggles that leave hand-written `.custom.yaml`
 * rules untouched.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongyanPinyinSettingsScreen(
    sourceId: String,
    schemaIds: List<String>,
    sourceInUse: Boolean,
    onBack: (() -> Unit)?,
    onOpenDictionaries: (() -> Unit)? = null,
    onOpenModels: (() -> Unit)? = null,
    viewModel: SongyanPinyinViewModel = viewModel(factory = SongyanPinyinViewModel.Factory()),
) {
    LaunchedEffect(sourceId, schemaIds) { viewModel.load(sourceId, schemaIds) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var confirmClearModels by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val savedMessage =
        stringResource(
            if (sourceInUse) R.string.songyan_pinyin_saved_applied else R.string.songyan_pinyin_saved_pending,
        )
    LaunchedEffect(state.savedNotice) {
        if (state.savedNotice) {
            snackbarHostState.showSnackbar(savedMessage)
            viewModel.dismissSavedNotice()
        }
    }

    SettingsScaffold(
        title = stringResource(R.string.songyan_pinyin_title),
        onBack = onBack,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        actions = {
            if (state.available && !state.loading) {
                TextButton(
                    onClick = viewModel::save,
                    enabled = !state.saving && state.hasUnsavedChanges,
                ) {
                    Text(stringResource(R.string.features_save))
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 24.dp),
        ) {
            if (state.saving) {
                val downloading = state.cancellable && state.transfer?.finished != true
                if (state.transfer != null) {
                    TransferIndicator(state.transfer, Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                }
                Text(
                    text =
                        stringResource(
                            if (downloading) R.string.features_downloading else R.string.features_saving,
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
                if (downloading) {
                    TextButton(
                        onClick = viewModel::cancelTierDownload,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    ) {
                        Text(stringResource(R.string.features_stop))
                    }
                }
            }
            if (state.failure != null) {
                Text(
                    text = state.failure ?: stringResource(R.string.features_error_generic),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
                Row(modifier = Modifier.padding(horizontal = 8.dp)) {
                    if (state.failureRetryable) {
                        TextButton(onClick = viewModel::retryTierChange) {
                            Text(stringResource(R.string.features_retry))
                        }
                    }
                    TextButton(onClick = viewModel::dismissFailure) {
                        Text(stringResource(R.string.features_dismiss))
                    }
                }
            }
            when {
                state.loading -> DetailRow(title = stringResource(R.string.features_loading), body = "")
                !state.available ->
                    DetailRow(
                        title = stringResource(R.string.songyan_pinyin_title),
                        body = stringResource(R.string.songyan_pinyin_unavailable),
                    )
                else ->
                    SongyanPinyinSettingsBody(
                        state = state,
                        viewModel = viewModel,
                        onOpenDictionaries = onOpenDictionaries,
                        onOpenModels = onOpenModels,
                        onRequestClearModels = { confirmClearModels = true },
                    )
            }
        }
    }

    state.pendingTierDownload?.let { pending ->
        TierDownloadConfirmDialog(
            pending = pending,
            onConfirm = viewModel::confirmTierDownload,
            onDismiss = viewModel::dismissTierDownloadDialog,
        )
    }

    state.pendingRepairDownload?.let { pending ->
        RepairDownloadConfirmDialog(
            pending = pending,
            onConfirm = viewModel::confirmReDownloadDamagedModels,
            onDismiss = viewModel::dismissRepairDownloadDialog,
        )
    }

    if (confirmClearModels && state.downloadedManagedBytes > 0L) {
        val context = LocalContext.current
        val sizeText = Formatter.formatShortFileSize(context, state.downloadedManagedBytes)
        AlertDialog(
            onDismissRequest = { confirmClearModels = false },
            title = { Text(stringResource(R.string.songyan_pinyin_clear_models_dialog_title)) },
            text = { Text(stringResource(R.string.songyan_pinyin_clear_models_dialog_body, sizeText)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClearModels = false
                        viewModel.clearManagedModels()
                    },
                ) {
                    Text(
                        stringResource(R.string.songyan_pinyin_clear_models_confirm),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearModels = false }) {
                    Text(stringResource(R.string.features_cancel))
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SongyanPinyinSettingsBody(
    state: SongyanPinyinUiState,
    viewModel: SongyanPinyinViewModel,
    onOpenDictionaries: (() -> Unit)? = null,
    onOpenModels: (() -> Unit)? = null,
    onRequestClearModels: () -> Unit = {},
) {
    val editable = !state.saving
    val draft = state.draft
    val context = LocalContext.current
    val userManagedText = stringResource(R.string.songyan_pinyin_user_managed)

    // 0. 4-tier on-device model performance slider + LM prediction toggle + model storage/manual entry
    state.degradedModel?.let { notice ->
        ModelDegradedBanner(
            notice = notice,
            enabled = editable,
            onReDownload = viewModel::requestReDownloadDamagedModels,
            onReImport = onOpenModels,
            onRetry = viewModel::retryModelLoad,
        )
    }
    PerformanceTierSection(
        activeTier = state.activeTier,
        pendingTier = state.pendingTierDownload?.tier,
        neuralPrediction = state.saved.neuralPrediction,
        enabled = editable,
        onSelectTier = viewModel::selectPerformanceTier,
        onToggleNeuralPrediction = viewModel::setNeuralPrediction,
    )
    if (state.upgradePending && state.activeTier != PerformanceTier.OFF) {
        SettingsRow(
            title = stringResource(R.string.songyan_pinyin_upgrade_models_title),
            subtitle = stringResource(R.string.songyan_pinyin_upgrade_models_body),
            enabled = editable,
            onClick = viewModel::requestUpgradeCurrentTier,
        )
    }
    SettingsRow(
        title = stringResource(R.string.songyan_pinyin_clear_models_title),
        subtitle =
            if (state.downloadedManagedBytes > 0L) {
                stringResource(
                    R.string.songyan_pinyin_clear_models_size,
                    Formatter.formatShortFileSize(context, state.downloadedManagedBytes),
                )
            } else {
                stringResource(R.string.songyan_pinyin_clear_models_empty)
            },
        enabled = editable && state.downloadedManagedBytes > 0L,
        onClick = onRequestClearModels,
    )
    if (onOpenModels != null) {
        SettingsRow(
            title = stringResource(R.string.songyan_pinyin_manage_models_title),
            subtitle = stringResource(R.string.songyan_pinyin_manage_models_body),
            enabled = editable,
            onClick = onOpenModels,
        )
    }
    if (onOpenDictionaries != null) {
        SettingsRow(
            title = stringResource(R.string.row_dictionaries_title),
            subtitle = stringResource(R.string.songyan_pinyin_dictionaries_row),
            onClick = onOpenDictionaries,
        )
    }

    // 1. Simplified / Traditional output
    SectionHeader(stringResource(R.string.songyan_pinyin_script_section))
    val scriptOwned = FeatureGroup.SCRIPT_MODE in state.userOwned
    if (scriptOwned) {
        SupportingNote(userManagedText)
    } else {
        SingleChoiceChipGroup(
            options = ScriptMode.entries,
            selected = draft.scriptMode,
            enabled = editable,
            label = { mode ->
                stringResource(
                    when (mode) {
                        ScriptMode.SIMPLIFIED -> R.string.songyan_pinyin_script_simplified
                        ScriptMode.TRADITIONAL -> R.string.songyan_pinyin_script_traditional
                        ScriptMode.TRADITIONAL_TW -> R.string.songyan_pinyin_script_tw
                        ScriptMode.TRADITIONAL_HK -> R.string.songyan_pinyin_script_hk
                    },
                )
            },
            onSelect = viewModel::setScriptMode,
        )
        if (draft.scriptMode == ScriptMode.TRADITIONAL_TW) {
            SwitchRow(
                title = stringResource(R.string.songyan_pinyin_tw_phrases_title),
                subtitle = stringResource(R.string.songyan_pinyin_tw_phrases_body),
                checked = draft.taiwanPhrases,
                onCheckedChange = viewModel::setTaiwanPhrases,
                enabled = editable,
            )
        }
    }

    // 2. Mixed English & Emoji
    SectionHeader(stringResource(R.string.songyan_pinyin_candidates_section))
    val englishOwned = FeatureGroup.ENGLISH_MIXED in state.userOwned
    SwitchRow(
        title = stringResource(R.string.songyan_pinyin_english_title),
        subtitle =
            if (englishOwned) userManagedText else stringResource(R.string.songyan_pinyin_english_body),
        checked = draft.englishMixed,
        onCheckedChange = viewModel::setEnglishMixed,
        enabled = editable && !englishOwned,
    )
    val emojiOwned = FeatureGroup.EMOJI in state.userOwned
    SwitchRow(
        title = stringResource(R.string.songyan_pinyin_emoji_title),
        subtitle = if (emojiOwned) userManagedText else stringResource(R.string.songyan_pinyin_emoji_body),
        checked = draft.emojiEnabled,
        onCheckedChange = viewModel::setEmojiEnabled,
        enabled = editable && !emojiOwned,
    )
    val cantoneseOwned = FeatureGroup.CANTONESE_LEXICON in state.userOwned
    SwitchRow(
        title = stringResource(R.string.songyan_pinyin_cantonese_title),
        subtitle =
            when {
                cantoneseOwned -> userManagedText
                !state.cantoneseLexiconSupported -> stringResource(R.string.songyan_pinyin_cantonese_update_required)
                else -> stringResource(R.string.songyan_pinyin_cantonese_body)
            },
        checked = state.cantoneseLexiconSupported && draft.cantoneseLexicon,
        onCheckedChange = viewModel::setCantoneseLexicon,
        enabled = editable && !cantoneseOwned && state.cantoneseLexiconSupported,
    )

    // 4. Punctuation & Quick triggers
    SectionHeader(stringResource(R.string.songyan_pinyin_punctuation_section))
    val punctOwned = FeatureGroup.PUNCTUATION in state.userOwned
    if (punctOwned) {
        SupportingNote(userManagedText)
    } else {
        SingleChoiceChipGroup(
            options = PunctuationMode.entries,
            selected = draft.punctuationMode,
            enabled = editable,
            label = { mode ->
                stringResource(
                    when (mode) {
                        PunctuationMode.CHINESE_FULL -> R.string.songyan_pinyin_punct_chinese
                        PunctuationMode.ENGLISH_HALF -> R.string.songyan_pinyin_punct_english
                    },
                )
            },
            onSelect = viewModel::setPunctuationMode,
        )
        Text(
            text = stringResource(R.string.songyan_pinyin_paired_punct_title),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        SingleChoiceChipGroup(
            options = PairedPunctuationStyle.entries,
            selected = draft.pairedPunctuationStyle,
            enabled = editable,
            label = { style ->
                stringResource(
                    when (style) {
                        PairedPunctuationStyle.PAIRED -> R.string.songyan_pinyin_paired_style_paired
                        PairedPunctuationStyle.CORNER -> R.string.songyan_pinyin_paired_style_corner
                        PairedPunctuationStyle.STANDARD -> R.string.songyan_pinyin_paired_style_standard
                    },
                )
            },
            onSelect = viewModel::setPairedPunctuationStyle,
        )
        SwitchRow(
            title = stringResource(R.string.songyan_pinyin_full_shape_title),
            subtitle = stringResource(R.string.songyan_pinyin_full_shape_body),
            checked = draft.fullShape,
            onCheckedChange = viewModel::setFullShape,
            enabled = editable,
        )
    }
    val quickOwned = FeatureGroup.QUICK_TRIGGERS in state.userOwned
    SwitchRow(
        title = stringResource(R.string.songyan_pinyin_quick_datetime_title),
        subtitle =
            if (quickOwned) userManagedText else stringResource(R.string.songyan_pinyin_quick_datetime_body),
        checked = draft.quickDateTime,
        onCheckedChange = viewModel::setQuickDateTime,
        enabled = editable && !quickOwned,
    )

    // 5. Save & Reset actions
    SupportingNote(stringResource(R.string.songyan_pinyin_coexistence_note))
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Button(
            onClick = viewModel::save,
            enabled = editable && state.hasUnsavedChanges,
            modifier = Modifier.weight(1f),
        ) {
            Text(stringResource(R.string.features_save))
        }
        OutlinedButton(
            onClick = viewModel::resetDraftToDefaults,
            enabled = editable && state.canReset,
        ) {
            Text(stringResource(R.string.songyan_pinyin_reset))
        }
    }
}

@Composable
private fun ModelDegradedBanner(
    notice: DegradedModelNotice,
    enabled: Boolean,
    onReDownload: () -> Unit,
    onReImport: (() -> Unit)?,
    onRetry: () -> Unit,
) {
    val bodyText =
        when (notice.outcome) {
            ModelLoadFailure.DAMAGED ->
                stringResource(
                    if (notice.isUserImported) {
                        R.string.songyan_pinyin_model_degraded_corrupt_imported
                    } else {
                        R.string.songyan_pinyin_model_degraded_corrupt
                    },
                )
            ModelLoadFailure.RETRYABLE ->
                stringResource(R.string.songyan_pinyin_model_degraded_retry)
        }
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.songyan_pinyin_model_degraded_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Text(
                text = bodyText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (notice.outcome) {
                    ModelLoadFailure.DAMAGED -> {
                        if (notice.isUserImported) {
                            if (onReImport != null) {
                                OutlinedButton(onClick = onReImport, enabled = enabled) {
                                    Text(stringResource(R.string.songyan_pinyin_model_action_reimport))
                                }
                            }
                        } else {
                            OutlinedButton(onClick = onReDownload, enabled = enabled) {
                                Text(stringResource(R.string.songyan_pinyin_model_action_redownload))
                            }
                        }
                    }
                    ModelLoadFailure.RETRYABLE -> {
                        OutlinedButton(onClick = onRetry, enabled = enabled) {
                            Text(stringResource(R.string.features_retry))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PerformanceTierSection(
    activeTier: PerformanceTier,
    pendingTier: PerformanceTier?,
    neuralPrediction: Boolean,
    enabled: Boolean,
    onSelectTier: (PerformanceTier) -> Unit,
    onToggleNeuralPrediction: (Boolean) -> Unit,
) {
    // Keep thumb synchronized with activeTier whenever a confirmation dialog is dismissed or a save finishes.
    var sliderValue by remember(activeTier, pendingTier) {
        mutableFloatStateOf((pendingTier ?: activeTier).sliderIndex.toFloat())
    }
    val shownTier = PerformanceTier.fromSliderIndex(sliderValue.roundToInt())

    SectionHeader(stringResource(R.string.songyan_pinyin_perf_section))
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val perfTitle = stringResource(R.string.songyan_pinyin_perf_title)
            val shownTierLabel = tierLabel(shownTier)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = perfTitle,
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = shownTierLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Slider(
                value = sliderValue,
                onValueChange = { sliderValue = it },
                onValueChangeFinished = {
                    val chosen = PerformanceTier.fromSliderIndex(sliderValue.roundToInt())
                    sliderValue = chosen.sliderIndex.toFloat()
                    onSelectTier(chosen)
                },
                valueRange = 0f..(PerformanceTier.entries.lastIndex.toFloat()),
                steps = PerformanceTier.entries.size - 2,
                enabled = enabled,
                modifier =
                    Modifier.fillMaxWidth().semantics {
                        contentDescription = perfTitle
                        stateDescription = shownTierLabel
                    },
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                for (tier in PerformanceTier.entries) {
                    val selected = tier == shownTier
                    Text(
                        text = tierLabel(tier),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color =
                            if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        modifier =
                            Modifier
                                .clickable(enabled = enabled, role = Role.Button) {
                                    sliderValue = tier.sliderIndex.toFloat()
                                    onSelectTier(tier)
                                }.padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }
            }
            Text(
                text = tierCaption(shownTier),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    SwitchRow(
        title = stringResource(R.string.features_neural_prediction_title),
        subtitle = stringResource(R.string.features_neural_prediction_body),
        checked = activeTier != PerformanceTier.OFF && neuralPrediction,
        onCheckedChange = onToggleNeuralPrediction,
        enabled = enabled && activeTier != PerformanceTier.OFF,
    )
}

@Composable
private fun TierDownloadConfirmDialog(
    pending: PendingTierDownload,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val tierName = tierLabel(pending.tier)
    val sizeLabel = downloadSizeLabel(pending.approxTotalBytes)
    ModelDownloadConfirmDialog(
        title = stringResource(R.string.songyan_pinyin_perf_download_title, tierName),
        body = stringResource(R.string.songyan_pinyin_perf_download_body, sizeLabel),
        files = pending.missingFiles,
        confirmLabel = stringResource(R.string.songyan_pinyin_perf_download_confirm),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

@Composable
private fun RepairDownloadConfirmDialog(
    pending: PendingRepairDownload,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sizeLabel = downloadSizeLabel(pending.approxTotalBytes)
    ModelDownloadConfirmDialog(
        title = stringResource(R.string.songyan_pinyin_model_redownload_title),
        body = stringResource(R.string.songyan_pinyin_model_redownload_body, sizeLabel),
        files = pending.files,
        confirmLabel = stringResource(R.string.songyan_pinyin_model_action_redownload),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

@Composable
private fun ModelDownloadConfirmDialog(
    title: String,
    body: String,
    files: List<ModelFileSpec>,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(body)
                for (spec in files) {
                    Text(
                        text = "• ${modelSpecLabel(spec)} · ${downloadSizeLabel(spec.approxBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.features_cancel))
            }
        },
    )
}

@Composable
private fun tierLabel(tier: PerformanceTier): String =
    stringResource(
        when (tier) {
            PerformanceTier.OFF -> R.string.songyan_pinyin_perf_off
            PerformanceTier.LIGHT -> R.string.songyan_pinyin_perf_light
            PerformanceTier.BALANCE -> R.string.songyan_pinyin_perf_balance
            PerformanceTier.AGGRESSIVE -> R.string.songyan_pinyin_perf_aggressive
        },
    )

@Composable
private fun tierCaption(tier: PerformanceTier): String =
    stringResource(
        when (tier) {
            PerformanceTier.OFF -> R.string.songyan_pinyin_perf_off_caption
            PerformanceTier.LIGHT -> R.string.songyan_pinyin_perf_light_caption
            PerformanceTier.BALANCE -> R.string.songyan_pinyin_perf_balance_caption
            PerformanceTier.AGGRESSIVE -> R.string.songyan_pinyin_perf_aggressive_caption
        },
    )

@Composable
private fun modelSpecLabel(spec: ModelFileSpec): String =
    when (spec.fileName.lowercase()) {
        SongyanPinyinPatchContract.SONGYAN_GRAM_12M_FILE -> stringResource(R.string.models_name_songyan_gram_12m)
        SongyanPinyinPatchContract.SONGYAN_LM_18M_FILE -> stringResource(R.string.models_name_songyan_lm_18m)
        SongyanPinyinPatchContract.SONGYAN_LM_30M_FILE -> stringResource(R.string.models_name_songyan_lm_30m)
        SongyanPinyinPatchContract.SONGYAN_LM_50M_FILE -> stringResource(R.string.models_name_songyan_lm_50m)
        else -> spec.fileName
    }

/**
 * Flowing single-choice chips keep longer localized labels (such as English or Japanese script
 * names) on a single line with uniform pill height instead of wrapping unevenly inside narrow
 * segmented columns.
 */
@Composable
private fun <T> SingleChoiceChipGroup(
    options: List<T>,
    selected: T,
    enabled: Boolean,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (option in options) {
            val isSelected = option == selected
            FilterChip(
                selected = isSelected,
                onClick = { onSelect(option) },
                enabled = enabled,
                leadingIcon =
                    if (isSelected) {
                        {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = null,
                                modifier = Modifier.size(FilterChipDefaults.IconSize),
                            )
                        }
                    } else {
                        null
                    },
                label = { Text(label(option), maxLines = 1) },
            )
        }
    }
}

@Composable
private fun SupportingNote(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
    )
}
