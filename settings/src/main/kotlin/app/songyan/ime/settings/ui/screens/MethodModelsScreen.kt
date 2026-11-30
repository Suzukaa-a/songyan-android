package app.songyan.ime.settings.ui.screens

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.AlertDialog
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
import app.songyan.ime.settings.state.StoredFeatureFile
import app.songyan.ime.settings.ui.EngineFeaturesViewModel
import app.songyan.ime.settings.ui.components.DetailRow
import app.songyan.ime.settings.ui.components.SectionHeader
import app.songyan.ime.settings.ui.components.SettingsRow
import app.songyan.ime.settings.ui.components.SettingsScaffold
import app.songyan.ime.settings.ui.components.SwitchRow

/**
 * The grammar model and the language model of one input method of the input scheme in use. The
 * choice belongs to the input method, so it is made from its input scheme; the imported model
 * files are shared by every input method and can be deleted from the pickers.
 */
@Composable
fun MethodModelsScreen(
    schemaId: String,
    methodName: String?,
    onBack: (() -> Unit)?,
    viewModel: EngineFeaturesViewModel,
) {
    LaunchedEffect(schemaId) { viewModel.show(schemaId) }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val grammarPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let(viewModel::importGrammarModel)
        }
    val neuralPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let(viewModel::importNeuralModel)
        }
    var linkTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var grammarDialog by rememberSaveable { mutableStateOf(false) }
    var neuralDialog by rememberSaveable { mutableStateOf(false) }

    SettingsScaffold(
        title = methodName ?: stringResource(R.string.models_title),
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
            FeatureChangeStatus(state, viewModel)
            // The shared view model may still hold another input method's features for a moment.
            val snapshot = state.snapshot?.takeIf { it.schemaId == schemaId }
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
                        onOpenGrammar = { grammarDialog = true },
                        onDownloadSongyanGrammar = { viewModel.importGrammarModelFromUrl(SONGYAN_GRAM_2M_URL) },
                        onImportGrammar = { grammarPicker.launch(arrayOf("*/*")) },
                        onImportGrammarFromLink = { linkTarget = LINK_GRAMMAR },
                        onOpenNeural = { neuralDialog = true },
                        onNeuralPrediction = viewModel::setNeuralPrediction,
                        onDownloadSongyanNeural = { viewModel.importNeuralModelFromUrl(SONGYAN_LM_18M_URL) },
                        onImportNeural = { neuralPicker.launch(arrayOf("*/*")) },
                        onImportNeuralFromLink = { linkTarget = LINK_NEURAL },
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
                    viewModel.importGrammarModelFromUrl(url)
                }
            },
        )
    }

    val snapshot = state.snapshot?.takeIf { it.schemaId == schemaId }
    if (grammarDialog && snapshot != null) {
        val options =
            listOf(
                GrammarSelection.SchemeDefault to stringResource(R.string.features_grammar_default),
                GrammarSelection.Off to stringResource(R.string.features_grammar_off),
            )
        ModelDialog(
            title = stringResource(R.string.features_grammar_dialog_title),
            fixed = options,
            models = snapshot.grammarModels,
            selected = snapshot.grammarChoice,
            selectionOf = { GrammarSelection.Model(it.name) },
            deleteBody = stringResource(R.string.models_delete_grammar_body),
            onDismiss = { grammarDialog = false },
            onSelect = { selection ->
                grammarDialog = false
                viewModel.setGrammar(selection)
            },
            onDelete = { model ->
                grammarDialog = false
                viewModel.deleteGrammarModel(model.name)
            },
        )
    }
    if (neuralDialog && snapshot != null) {
        ModelDialog<String?>(
            title = stringResource(R.string.features_neural_dialog_title),
            fixed = listOf(null to stringResource(R.string.features_neural_off)),
            models = snapshot.neuralModels,
            selected = snapshot.neuralModel,
            selectionOf = { it.name },
            deleteBody = stringResource(R.string.models_delete_neural_body),
            onDismiss = { neuralDialog = false },
            onSelect = { name ->
                neuralDialog = false
                viewModel.setNeuralModel(name)
            },
            onDelete = { model ->
                neuralDialog = false
                viewModel.deleteNeuralModel(model.name)
            },
        )
    }
}

@Composable
private fun ModelRows(
    snapshot: EngineFeaturesSnapshot,
    enabled: Boolean,
    onOpenGrammar: () -> Unit,
    onDownloadSongyanGrammar: () -> Unit,
    onImportGrammar: () -> Unit,
    onImportGrammarFromLink: () -> Unit,
    onOpenNeural: () -> Unit,
    onNeuralPrediction: (Boolean) -> Unit,
    onDownloadSongyanNeural: () -> Unit,
    onImportNeural: () -> Unit,
    onImportNeuralFromLink: () -> Unit,
) {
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
            SettingsRow(
                title = stringResource(R.string.features_grammar_title),
                subtitle = grammarLabel(snapshot),
                onClick = { if (enabled) onOpenGrammar() },
            )
            SettingsRow(
                title = stringResource(R.string.features_grammar_download_songyan),
                subtitle = null,
                onClick = { if (enabled) onDownloadSongyanGrammar() },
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

    SectionHeader(stringResource(R.string.features_neural_section))
    SettingsRow(
        title = stringResource(R.string.features_neural_title),
        subtitle = neuralLabel(snapshot),
        onClick = { if (enabled) onOpenNeural() },
    )
    SwitchRow(
        title = stringResource(R.string.features_neural_prediction_title),
        subtitle = stringResource(R.string.features_neural_prediction_body),
        checked = snapshot.neuralModel != null && snapshot.neuralPrediction,
        onCheckedChange = onNeuralPrediction,
        enabled = enabled && snapshot.neuralModel != null,
    )
    SettingsRow(
        title = stringResource(R.string.features_neural_download_songyan),
        subtitle = null,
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
                    snapshot.grammarModels.firstOrNull { it.name == choice.name }?.displayName
                        ?: stringResource(R.string.features_grammar_default)
            }
    }

@Composable
internal fun neuralLabel(snapshot: EngineFeaturesSnapshot): String {
    val active = snapshot.neuralModel ?: return stringResource(R.string.features_neural_off)
    return snapshot.neuralModels.firstOrNull { it.name == active }?.displayName
        ?: stringResource(R.string.features_neural_off)
}

/**
 * Single choice among [fixed] options and the imported [models]; each model has a delete button
 * that asks first, since the file is gone for every input method.
 */
@Composable
private fun <T> ModelDialog(
    title: String,
    fixed: List<Pair<T, String>>,
    models: List<StoredFeatureFile>,
    selected: T,
    selectionOf: (StoredFeatureFile) -> T,
    deleteBody: String,
    onDismiss: () -> Unit,
    onSelect: (T) -> Unit,
    onDelete: (StoredFeatureFile) -> Unit,
) {
    val context = LocalContext.current
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                for ((selection, label) in fixed) {
                    OptionRow(label, null, selection == selected, onClick = {
                        if (selection == selected) onDismiss() else onSelect(selection)
                    })
                }
                for (model in models) {
                    val selection = selectionOf(model)
                    OptionRow(
                        label = model.displayName,
                        detail = Formatter.formatShortFileSize(context, model.size),
                        selected = selection == selected,
                        onClick = { if (selection == selected) onDismiss() else onSelect(selection) },
                        trailing = {
                            IconButton(onClick = { deleting = model.name }) {
                                Icon(
                                    Icons.Outlined.Delete,
                                    contentDescription = stringResource(R.string.models_delete, model.displayName),
                                )
                            }
                        },
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.features_cancel)) } },
    )
    models.firstOrNull { it.name == deleting }?.let { model ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.models_delete_title, model.displayName)) },
            text = { Text(deleteBody) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    onDelete(model)
                }) {
                    Text(stringResource(R.string.models_delete_confirm), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.features_cancel)) }
            },
        )
    }
}

@Composable
private fun OptionRow(
    label: String,
    detail: String?,
    selected: Boolean,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
                .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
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

private const val LINK_GRAMMAR = "grammar"
private const val LINK_NEURAL = "neural"
private const val SONGYAN_GRAM_2M_URL =
    "https://huggingface.co/Suzukaa-a/songyan-lm/resolve/main/models/songyan_gram_2m.sygr"
private const val SONGYAN_LM_18M_URL =
    "https://huggingface.co/Suzukaa-a/songyan-lm/resolve/main/models/songyan_lm_18m_q4.sylm"
