package app.songyan.ime.settings.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.songyan.ime.packages.SongyanPinyinSettings.FeatureGroup
import app.songyan.ime.packages.SongyanPinyinSettings.FuzzyPair
import app.songyan.ime.packages.SongyanPinyinSettings.PairedPunctuationStyle
import app.songyan.ime.packages.SongyanPinyinSettings.PunctuationMode
import app.songyan.ime.packages.SongyanPinyinSettings.ScriptMode
import app.songyan.ime.settings.R
import app.songyan.ime.settings.ui.SongyanPinyinUiState
import app.songyan.ime.settings.ui.SongyanPinyinViewModel
import app.songyan.ime.settings.ui.components.DetailRow
import app.songyan.ime.settings.ui.components.SectionHeader
import app.songyan.ime.settings.ui.components.SettingsRow
import app.songyan.ime.settings.ui.components.SettingsScaffold
import app.songyan.ime.settings.ui.components.SwitchRow

/**
 * Dedicated Material 3 settings screen for the `songyan-pinyin` scheme package.
 *
 * Only opened when the viewed scheme package passes [app.songyan.ime.packages.SongyanPinyinScheme.isSongyanPinyin].
 * Any feature group already customized by the user in their own `.custom.yaml` is clearly marked
 * and left untouched so hand-written rules are never overwritten.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SongyanPinyinSettingsScreen(
    sourceId: String,
    schemaIds: List<String>,
    sourceInUse: Boolean,
    onOpenModels: (() -> Unit)?,
    onBack: (() -> Unit)?,
    viewModel: SongyanPinyinViewModel = viewModel(factory = SongyanPinyinViewModel.Factory()),
) {
    LaunchedEffect(sourceId, schemaIds) { viewModel.load(sourceId, schemaIds) }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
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
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                Text(
                    text = stringResource(R.string.features_saving),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            if (state.failure != null) {
                Text(
                    text = state.failure ?: stringResource(R.string.features_error_generic),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
                TextButton(
                    onClick = viewModel::dismissFailure,
                    modifier = Modifier.padding(horizontal = 8.dp),
                ) {
                    Text(stringResource(R.string.features_dismiss))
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
                        sourceInUse = sourceInUse,
                        viewModel = viewModel,
                        onOpenModels = onOpenModels,
                    )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun SongyanPinyinSettingsBody(
    state: SongyanPinyinUiState,
    sourceInUse: Boolean,
    viewModel: SongyanPinyinViewModel,
    onOpenModels: (() -> Unit)?,
) {
    val editable = !state.saving
    val draft = state.draft
    val userManagedText = stringResource(R.string.songyan_pinyin_user_managed)

    // 1. Simplified / Traditional output
    SectionHeader(stringResource(R.string.songyan_pinyin_script_section))
    val scriptOwned = FeatureGroup.SCRIPT_MODE in state.userOwned
    if (scriptOwned) {
        SupportingNote(userManagedText)
    } else {
        val modes = ScriptMode.entries
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            modes.forEachIndexed { index, mode ->
                SegmentedButton(
                    selected = draft.scriptMode == mode,
                    onClick = { viewModel.setScriptMode(mode) },
                    enabled = editable,
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
                ) {
                    Text(
                        stringResource(
                            when (mode) {
                                ScriptMode.SIMPLIFIED -> R.string.songyan_pinyin_script_simplified
                                ScriptMode.TRADITIONAL -> R.string.songyan_pinyin_script_traditional
                                ScriptMode.TRADITIONAL_TW -> R.string.songyan_pinyin_script_tw
                                ScriptMode.TRADITIONAL_HK -> R.string.songyan_pinyin_script_hk
                            },
                        ),
                    )
                }
            }
        }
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

    // 2. Fuzzy pinyin
    SectionHeader(stringResource(R.string.songyan_pinyin_fuzzy_section))
    val fuzzyOwned = FeatureGroup.FUZZY_PINYIN in state.userOwned
    if (fuzzyOwned) {
        SupportingNote(userManagedText)
    } else {
        val selectedPairs = draft.normalizedFuzzyPairs
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TextButton(onClick = viewModel::applyCommonFuzzyPreset, enabled = editable) {
                Text(stringResource(R.string.songyan_pinyin_fuzzy_common))
            }
            if (selectedPairs.isNotEmpty()) {
                TextButton(onClick = viewModel::clearFuzzyPairs, enabled = editable) {
                    Text(stringResource(R.string.songyan_pinyin_fuzzy_clear))
                }
            }
        }
        FuzzyChipGroup(
            title = stringResource(R.string.songyan_pinyin_fuzzy_initials),
            pairs = FuzzyPair.ALL.filter { it.isInitial },
            selected = selectedPairs,
            enabled = editable,
            onToggle = viewModel::toggleFuzzyPair,
        )
        FuzzyChipGroup(
            title = stringResource(R.string.songyan_pinyin_fuzzy_finals),
            pairs = FuzzyPair.ALL.filter { !it.isInitial },
            selected = selectedPairs,
            enabled = editable,
            onToggle = viewModel::toggleFuzzyPair,
        )
    }

    // 3. Mixed English & Emoji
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

    // 4. Punctuation & Quick triggers
    SectionHeader(stringResource(R.string.songyan_pinyin_punctuation_section))
    val punctOwned = FeatureGroup.PUNCTUATION in state.userOwned
    if (punctOwned) {
        SupportingNote(userManagedText)
    } else {
        val punctModes = PunctuationMode.entries
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            punctModes.forEachIndexed { index, mode ->
                SegmentedButton(
                    selected = draft.punctuationMode == mode,
                    onClick = { viewModel.setPunctuationMode(mode) },
                    enabled = editable,
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = punctModes.size),
                ) {
                    Text(
                        stringResource(
                            when (mode) {
                                PunctuationMode.CHINESE_FULL -> R.string.songyan_pinyin_punct_chinese
                                PunctuationMode.ENGLISH_HALF -> R.string.songyan_pinyin_punct_english
                            },
                        ),
                    )
                }
            }
        }
        Text(
            text = stringResource(R.string.songyan_pinyin_paired_punct_title),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        val styles = PairedPunctuationStyle.entries
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            styles.forEachIndexed { index, style ->
                SegmentedButton(
                    selected = draft.pairedPunctuationStyle == style,
                    onClick = { viewModel.setPairedPunctuationStyle(style) },
                    enabled = editable,
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = styles.size),
                ) {
                    Text(
                        stringResource(
                            when (style) {
                                PairedPunctuationStyle.PAIRED -> R.string.songyan_pinyin_paired_style_paired
                                PairedPunctuationStyle.CORNER -> R.string.songyan_pinyin_paired_style_corner
                                PairedPunctuationStyle.STANDARD -> R.string.songyan_pinyin_paired_style_standard
                            },
                        ),
                    )
                }
            }
        }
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

    // 5. Grammar & Language Models shortcut
    if (onOpenModels != null && sourceInUse) {
        SectionHeader(stringResource(R.string.models_section))
        SettingsRow(
            title = stringResource(R.string.models_title),
            subtitle = stringResource(R.string.songyan_pinyin_models_body),
            onClick = { if (editable) onOpenModels() },
        )
    }

    // 6. Save & Reset actions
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FuzzyChipGroup(
    title: String,
    pairs: List<FuzzyPair>,
    selected: Set<String>,
    enabled: Boolean,
    onToggle: (String) -> Unit,
) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (pair in pairs) {
            FilterChip(
                selected = pair.id in selected,
                onClick = { onToggle(pair.id) },
                enabled = enabled,
                label = { Text(pair.label) },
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
