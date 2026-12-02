package app.songyan.ime.settings.ui.screens

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.songyan.ime.packages.EngineFeatureReport.Availability
import app.songyan.ime.settings.R
import app.songyan.ime.settings.state.EngineFeaturesSnapshot
import app.songyan.ime.settings.state.GrammarSelection
import app.songyan.ime.settings.state.InstalledScheme
import app.songyan.ime.settings.state.StoredFeatureFile
import app.songyan.ime.settings.ui.EngineFeaturesViewModel
import app.songyan.ime.settings.ui.components.DetailRow
import app.songyan.ime.settings.ui.components.SectionHeader
import app.songyan.ime.settings.ui.components.SettingsRow
import app.songyan.ime.settings.ui.components.SettingsScaffold
import app.songyan.ime.settings.ui.components.SwitchRow

/**
 * Unified grammar (.sygr / .gram) and language (.sylm) model settings for the input scheme in use.
 * Shows installed models inline for one-tap switching, lets the user switch between input methods
 * of the active scheme without leaving the screen, and supports applying the current choices to
 * every input method in the scheme in a single deploy.
 */
@Composable
fun MethodModelsScreen(
    schemaId: String,
    methodName: String?,
    onBack: (() -> Unit)?,
    viewModel: EngineFeaturesViewModel,
    schemeName: String? = null,
    schemeMethods: List<InstalledScheme> = emptyList(),
) {
    var activeSchemaId by rememberSaveable(schemaId) { mutableStateOf(schemaId) }
    LaunchedEffect(activeSchemaId) {
        if (activeSchemaId.isNotEmpty()) viewModel.show(activeSchemaId)
    }
    LaunchedEffect(schemeMethods) {
        if (schemeMethods.isNotEmpty()) viewModel.showMethods(schemeMethods.map { it.id })
    }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val grammarPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let(viewModel::importGrammarModelForCurrent)
        }
    val neuralPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let(viewModel::importNeuralModel)
        }
    var linkTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingModel by rememberSaveable { mutableStateOf<PendingDelete?>(null) }

    val screenTitle =
        when {
            schemeMethods.size > 1 -> stringResource(R.string.row_models_title)
            !methodName.isNullOrEmpty() -> methodName
            else -> stringResource(R.string.models_title)
        }

    SettingsScaffold(
        title = screenTitle,
        onBack = onBack,
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 16.dp),
        ) {
            if (activeSchemaId.isEmpty()) {
                DetailRow(
                    title = stringResource(R.string.row_models_title),
                    body = stringResource(R.string.models_no_active_scheme),
                )
                return@Column
            }

            if (schemeMethods.size > 1) {
                MethodChipBar(
                    methods = schemeMethods,
                    selectedId = activeSchemaId,
                    enabled = !state.saving,
                    onSelect = { activeSchemaId = it },
                )
            }

            FeatureChangeStatus(state, viewModel)

            // The shared view model may still hold another input method's features for a moment.
            val snapshot = state.snapshot?.takeIf { it.schemaId == activeSchemaId }
            when {
                state.loading || (state.snapshot != null && snapshot == null) ->
                    DetailRow(title = stringResource(R.string.features_loading), body = "")
                snapshot == null ->
                    DetailRow(
                        title = stringResource(R.string.models_title),
                        body = stringResource(R.string.features_unavailable),
                    )
                else ->
                    ModelRows(
                        snapshot = snapshot,
                        enabled = !state.saving,
                        schemeName = schemeName,
                        schemeMethods = schemeMethods,
                        onSelectGrammar = viewModel::setGrammar,
                        onDeleteGrammar = { model ->
                            deletingModel = PendingDelete(kind = KIND_GRAMMAR, name = model.name)
                        },
                        onDownloadSongyanGrammar6m = {
                            viewModel.importGrammarModelFromUrlForCurrent(SONGYAN_GRAM_6M_URL)
                        },
                        onDownloadSongyanGrammar2m = {
                            viewModel.importGrammarModelFromUrlForCurrent(SONGYAN_GRAM_2M_URL)
                        },
                        onImportGrammar = { grammarPicker.launch(arrayOf("*/*")) },
                        onImportGrammarFromLink = { linkTarget = LINK_GRAMMAR },
                        onSelectNeural = viewModel::setNeuralModel,
                        onDeleteNeural = { model ->
                            deletingModel = PendingDelete(kind = KIND_NEURAL, name = model.name)
                        },
                        onNeuralPrediction = viewModel::setNeuralPrediction,
                        onDownloadSongyanNeural = { viewModel.importNeuralModelFromUrl(SONGYAN_LM_18M_URL) },
                        onImportNeural = { neuralPicker.launch(arrayOf("*/*")) },
                        onImportNeuralFromLink = { linkTarget = LINK_NEURAL },
                        onApplyToAll = { viewModel.applyModelsToAll(schemeMethods.map { it.id }) },
                    )
            }
        }
    }

    linkTarget?.let { target ->
        FeatureLinkDialog(
            onDismiss = { linkTarget = null },
            onConfirm = { url ->
                linkTarget = null
                if (target == LINK_NEURAL) {
                    viewModel.importNeuralModelFromUrl(url)
                } else {
                    viewModel.importGrammarModelFromUrlForCurrent(url)
                }
            },
        )
    }

    val snapshot = state.snapshot?.takeIf { it.schemaId == activeSchemaId }
    deletingModel?.let { pending ->
        if (snapshot != null) {
            val isGrammar = pending.kind == KIND_GRAMMAR
            val model =
                if (isGrammar) {
                    snapshot.grammarModels.firstOrNull { it.name == pending.name }
                } else {
                    snapshot.neuralModels.firstOrNull { it.name == pending.name }
                }
            if (model != null) {
                val label = friendlyModelLabel(model.displayName)
                AlertDialog(
                    onDismissRequest = { deletingModel = null },
                    title = { Text(stringResource(R.string.models_delete_title, label)) },
                    text = {
                        val bodyRes =
                            if (isGrammar) {
                                R.string.models_delete_grammar_body
                            } else {
                                R.string.models_delete_neural_body
                            }
                        Text(stringResource(bodyRes))
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                deletingModel = null
                                if (isGrammar) {
                                    viewModel.deleteGrammarModel(model.name)
                                } else {
                                    viewModel.deleteNeuralModel(model.name)
                                }
                            },
                        ) {
                            Text(
                                stringResource(R.string.models_delete_confirm),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { deletingModel = null }) {
                            Text(stringResource(R.string.features_cancel))
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun MethodChipBar(
    methods: List<InstalledScheme>,
    selectedId: String,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (method in methods) {
            FilterChip(
                selected = method.id == selectedId,
                onClick = { if (enabled) onSelect(method.id) },
                enabled = enabled,
                label = { Text(method.name) },
            )
        }
    }
}

@Composable
private fun ModelRows(
    snapshot: EngineFeaturesSnapshot,
    enabled: Boolean,
    schemeName: String?,
    schemeMethods: List<InstalledScheme>,
    onSelectGrammar: (GrammarSelection) -> Unit,
    onDeleteGrammar: (StoredFeatureFile) -> Unit,
    onDownloadSongyanGrammar6m: () -> Unit,
    onDownloadSongyanGrammar2m: () -> Unit,
    onImportGrammar: () -> Unit,
    onImportGrammarFromLink: () -> Unit,
    onSelectNeural: (String?) -> Unit,
    onDeleteNeural: (StoredFeatureFile) -> Unit,
    onNeuralPrediction: (Boolean) -> Unit,
    onDownloadSongyanNeural: () -> Unit,
    onImportNeural: () -> Unit,
    onImportNeuralFromLink: () -> Unit,
    onApplyToAll: () -> Unit,
) {
    val context = LocalContext.current
    val hasGram6m = snapshot.grammarModels.any { it.displayName.equals(SONGYAN_GRAM_6M_FILE, ignoreCase = true) }
    val hasGram2m = snapshot.grammarModels.any { it.displayName.equals(SONGYAN_GRAM_2M_FILE, ignoreCase = true) }
    val hasLm18m = snapshot.neuralModels.any { it.displayName.equals(SONGYAN_LM_18M_FILE, ignoreCase = true) }

    if (schemeMethods.size > 1 && !schemeName.isNullOrEmpty()) {
        SettingsRow(
            title = stringResource(R.string.models_apply_all),
            subtitle = stringResource(R.string.models_apply_all_body, schemeName, schemeMethods.size),
            icon = Icons.Outlined.DoneAll,
            onClick = { if (enabled) onApplyToAll() },
        )
        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
    }

    SectionHeader(stringResource(R.string.features_grammar_section))
    when (snapshot.grammar) {
        Availability.UNSUPPORTED ->
            DetailRow(
                title = stringResource(R.string.features_grammar_title),
                body = stringResource(R.string.features_grammar_unsupported),
            )
        Availability.SCHEME ->
            DetailRow(
                title = stringResource(R.string.features_grammar_title),
                body = stringResource(R.string.features_scheme_managed),
            )
        Availability.AVAILABLE -> {
            InlineModelOption(
                label = stringResource(R.string.features_grammar_default),
                detail = null,
                selected = snapshot.grammarChoice == GrammarSelection.SchemeDefault,
                enabled = enabled,
                onClick = {
                    if (snapshot.grammarChoice != GrammarSelection.SchemeDefault) {
                        onSelectGrammar(GrammarSelection.SchemeDefault)
                    }
                },
            )
            InlineModelOption(
                label = stringResource(R.string.features_grammar_off),
                detail = null,
                selected = snapshot.grammarChoice == GrammarSelection.Off,
                enabled = enabled,
                onClick = {
                    if (snapshot.grammarChoice != GrammarSelection.Off) {
                        onSelectGrammar(GrammarSelection.Off)
                    }
                },
            )
            for (model in snapshot.grammarModels) {
                val selection = GrammarSelection.Model(model.name)
                val friendly = friendlyModelLabel(model.displayName)
                val sizeText = Formatter.formatShortFileSize(context, model.size)
                val detail =
                    if (friendly == model.displayName) {
                        sizeText
                    } else {
                        "${model.displayName} · $sizeText"
                    }
                InlineModelOption(
                    label = friendly,
                    detail = detail,
                    selected = snapshot.grammarChoice == selection,
                    enabled = enabled,
                    onClick = { if (snapshot.grammarChoice != selection) onSelectGrammar(selection) },
                    trailing = {
                        IconButton(
                            onClick = { if (enabled) onDeleteGrammar(model) },
                            enabled = enabled,
                        ) {
                            Icon(
                                Icons.Outlined.Delete,
                                contentDescription = stringResource(R.string.models_delete, model.displayName),
                            )
                        }
                    },
                )
            }
            SettingsRow(
                title = stringResource(R.string.features_grammar_download_songyan_6m),
                subtitle =
                    if (hasGram6m) {
                        stringResource(R.string.models_downloaded)
                    } else {
                        stringResource(R.string.features_grammar_download_songyan_6m_body)
                    },
                onClick = { if (enabled) onDownloadSongyanGrammar6m() },
            )
            SettingsRow(
                title = stringResource(R.string.features_grammar_download_songyan_2m),
                subtitle =
                    if (hasGram2m) {
                        stringResource(R.string.models_downloaded)
                    } else {
                        stringResource(R.string.features_grammar_download_songyan_2m_body)
                    },
                onClick = { if (enabled) onDownloadSongyanGrammar2m() },
            )
            SettingsRow(
                title = stringResource(R.string.features_grammar_import),
                subtitle = null,
                onClick = { if (enabled) onImportGrammar() },
            )
            SettingsRow(
                title = stringResource(R.string.features_link_import),
                subtitle = null,
                onClick = { if (enabled) onImportGrammarFromLink() },
            )
        }
    }

    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))

    SectionHeader(stringResource(R.string.features_neural_section))
    InlineModelOption(
        label = stringResource(R.string.features_neural_off),
        detail = null,
        selected = snapshot.neuralModel == null,
        enabled = enabled,
        onClick = { if (snapshot.neuralModel != null) onSelectNeural(null) },
    )
    for (model in snapshot.neuralModels) {
        val friendly = friendlyModelLabel(model.displayName)
        val sizeText = Formatter.formatShortFileSize(context, model.size)
        val detail =
            if (friendly == model.displayName) {
                sizeText
            } else {
                "${model.displayName} · $sizeText"
            }
        InlineModelOption(
            label = friendly,
            detail = detail,
            selected = snapshot.neuralModel == model.name,
            enabled = enabled,
            onClick = { if (snapshot.neuralModel != model.name) onSelectNeural(model.name) },
            trailing = {
                IconButton(
                    onClick = { if (enabled) onDeleteNeural(model) },
                    enabled = enabled,
                ) {
                    Icon(
                        Icons.Outlined.Delete,
                        contentDescription = stringResource(R.string.models_delete, model.displayName),
                    )
                }
            },
        )
    }
    SwitchRow(
        title = stringResource(R.string.features_neural_prediction_title),
        subtitle = stringResource(R.string.features_neural_prediction_body),
        checked = snapshot.neuralModel != null && snapshot.neuralPrediction,
        onCheckedChange = onNeuralPrediction,
        enabled = enabled && snapshot.neuralModel != null,
    )
    SettingsRow(
        title = stringResource(R.string.features_neural_download_songyan),
        subtitle =
            if (hasLm18m) {
                stringResource(R.string.models_downloaded)
            } else {
                stringResource(R.string.features_neural_download_songyan_body)
            },
        onClick = { if (enabled) onDownloadSongyanNeural() },
    )
    SettingsRow(
        title = stringResource(R.string.features_neural_import),
        subtitle = null,
        onClick = { if (enabled) onImportNeural() },
    )
    SettingsRow(
        title = stringResource(R.string.features_link_import),
        subtitle = null,
        onClick = { if (enabled) onImportNeuralFromLink() },
    )
}

@Composable
internal fun friendlyModelLabel(displayName: String): String =
    when (displayName.lowercase()) {
        SONGYAN_GRAM_6M_FILE -> stringResource(R.string.models_name_songyan_gram_6m)
        SONGYAN_GRAM_2M_FILE -> stringResource(R.string.models_name_songyan_gram_2m)
        SONGYAN_LM_18M_FILE -> stringResource(R.string.models_name_songyan_lm_18m)
        SONGYAN_LM_30M_FILE -> stringResource(R.string.models_name_songyan_lm_30m)
        else -> displayName
    }

/** What the input method's grammar row says; also the scheme page's summary. */
@Composable
internal fun grammarLabel(snapshot: EngineFeaturesSnapshot): String =
    when (snapshot.grammar) {
        Availability.UNSUPPORTED -> stringResource(R.string.features_grammar_off)
        Availability.SCHEME -> stringResource(R.string.features_grammar_default)
        Availability.AVAILABLE ->
            when (val choice = snapshot.grammarChoice) {
                GrammarSelection.SchemeDefault -> stringResource(R.string.features_grammar_default)
                GrammarSelection.Off -> stringResource(R.string.features_grammar_off)
                is GrammarSelection.Model ->
                    snapshot.grammarModels
                        .firstOrNull { it.name == choice.name }
                        ?.displayName
                        ?.let { friendlyModelLabel(it) }
                        ?: stringResource(R.string.features_grammar_default)
            }
    }

@Composable
internal fun neuralLabel(snapshot: EngineFeaturesSnapshot): String {
    val active = snapshot.neuralModel ?: return stringResource(R.string.features_neural_off)
    return snapshot.neuralModels
        .firstOrNull { it.name == active }
        ?.displayName
        ?.let { friendlyModelLabel(it) }
        ?: stringResource(R.string.features_neural_off)
}

@Composable
private fun InlineModelOption(
    label: String,
    detail: String?,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (detail != null) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        trailing?.invoke()
    }
}

private data class PendingDelete(
    val kind: String,
    val name: String,
) : java.io.Serializable

private const val KIND_GRAMMAR = "grammar"
private const val KIND_NEURAL = "neural"
private const val LINK_GRAMMAR = "grammar"
private const val LINK_NEURAL = "neural"
private const val SONGYAN_GRAM_6M_FILE = "songyan_gram_6m.sygr"
private const val SONGYAN_GRAM_2M_FILE = "songyan_gram_2m.sygr"
private const val SONGYAN_LM_18M_FILE = "songyan_lm_18m_q4.sylm"
private const val SONGYAN_LM_30M_FILE = "songyan_lm_30m_q4.sylm"
private const val SONGYAN_GRAM_6M_URL =
    "https://huggingface.co/Suzukaa-a/songyan-lm/resolve/main/models/songyan_gram_6m.sygr"
private const val SONGYAN_GRAM_2M_URL =
    "https://huggingface.co/Suzukaa-a/songyan-lm/resolve/main/models/songyan_gram_2m.sygr"
private const val SONGYAN_LM_18M_URL =
    "https://huggingface.co/Suzukaa-a/songyan-lm/resolve/main/models/songyan_lm_18m_q4.sylm"
